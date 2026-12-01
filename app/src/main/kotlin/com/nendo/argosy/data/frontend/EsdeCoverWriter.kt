package com.nendo.argosy.data.frontend

import com.nendo.argosy.data.local.dao.EsdeCoverDao
import com.nendo.argosy.data.local.dao.GameDao
import com.nendo.argosy.data.local.entity.EsdeCoverEntity
import com.nendo.argosy.data.local.entity.GameEntity
import com.nendo.argosy.data.model.GameSource
import com.nendo.argosy.data.platform.PlatformFolderResolver
import com.nendo.argosy.data.preferences.UserPreferencesRepository
import com.nendo.argosy.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "EsdeCoverWriter"
private const val HEADER_BYTES = 12

sealed interface EsdeCoverResult {
    data class Written(val path: String) : EsdeCoverResult
    data class KeptExisting(val path: String) : EsdeCoverResult
    data object NoCover : EsdeCoverResult
    data object NotPlaceable : EsdeCoverResult
    data class Unwritable(val dir: String) : EsdeCoverResult
    data object NoMediaDir : EsdeCoverResult
    data object Disabled : EsdeCoverResult
}

sealed interface EsdeBackfillResult {
    data class Done(val written: Int, val keptExisting: Int, val noCover: Int, val notPlaceable: Int) :
        EsdeBackfillResult
    data object NothingInstalled : EsdeBackfillResult
    data class Unwritable(val dir: String) : EsdeBackfillResult
    data object NoMediaDir : EsdeBackfillResult
    data object Disabled : EsdeBackfillResult
}

/**
 * Copies a game's cover into ES-DE's media folder under the name ES-DE looks it up by, and removes
 * it again when the game is uninstalled. A file Argosy did not write is never replaced or deleted:
 * ownership is the [EsdeCoverEntity] row plus an unchanged file length.
 */
@Singleton
class EsdeCoverWriter @Inject constructor(
    private val gameDao: GameDao,
    private val esdeCoverDao: EsdeCoverDao,
    private val platformFolderResolver: PlatformFolderResolver,
    private val preferencesRepository: UserPreferencesRepository,
    private val coverArt: EsdeCoverArt
) {
    private val writeLock = Mutex()

    suspend fun mediaDir(): File? {
        val prefs = preferencesRepository.userPreferences.first()
        return (prefs.esdeMediaPath ?: EsdeMediaLayout.defaultMediaDir(prefs.romStoragePath))?.let(::File)
    }

    suspend fun writeForGame(gameId: Long): EsdeCoverResult {
        if (!preferencesRepository.userPreferences.first().esdeCoversEnabled) return EsdeCoverResult.Disabled
        val mediaDir = mediaDir() ?: return EsdeCoverResult.NoMediaDir
        val game = gameDao.getById(gameId) ?: return EsdeCoverResult.NotPlaceable
        return writeLock.withLock { write(game, mediaDir) }
    }

    suspend fun writeAllInstalled(onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): EsdeBackfillResult {
        if (!preferencesRepository.userPreferences.first().esdeCoversEnabled) return EsdeBackfillResult.Disabled
        val mediaDir = mediaDir() ?: return EsdeBackfillResult.NoMediaDir
        if (!withContext(Dispatchers.IO) { ensureDir(mediaDir) }) return EsdeBackfillResult.Unwritable(mediaDir.path)
        pruneUninstalled()
        val games = gameDao.getGamesWithLocalPath().filter { it.source in PLACEABLE_SOURCES }
        if (games.isEmpty()) return EsdeBackfillResult.NothingInstalled

        var written = 0
        var kept = 0
        var noCover = 0
        var notPlaceable = 0
        games.forEachIndexed { index, game ->
            when (val result = writeLock.withLock { write(game, mediaDir) }) {
                is EsdeCoverResult.Written -> written++
                is EsdeCoverResult.KeptExisting -> kept++
                EsdeCoverResult.NoCover -> noCover++
                is EsdeCoverResult.Unwritable -> return EsdeBackfillResult.Unwritable(result.dir)
                else -> notPlaceable++
            }
            onProgress(index + 1, games.size)
        }
        Logger.info(
            TAG,
            "Backfill done | written=$written kept=$kept noCover=$noCover notPlaceable=$notPlaceable"
        )
        return EsdeBackfillResult.Done(written, kept, noCover, notPlaceable)
    }

    suspend fun removeForGame(gameId: Long): Boolean {
        val record = esdeCoverDao.getForGame(gameId) ?: return false
        return writeLock.withLock { removeRecord(record) }
    }

    suspend fun pruneUninstalled(): Int {
        val records = esdeCoverDao.getForUninstalledGames()
        return writeLock.withLock { records.count { removeRecord(it) } }
    }

    private suspend fun write(game: GameEntity, mediaDir: File): EsdeCoverResult = try {
        withContext(Dispatchers.IO) { place(game, mediaDir) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.warn(TAG, "Cover not written | game=${game.title}: ${e.message}", e)
        EsdeCoverResult.Unwritable(mediaDir.path)
    }

    private suspend fun place(game: GameEntity, mediaDir: File): EsdeCoverResult {
        if (game.source !in PLACEABLE_SOURCES) return EsdeCoverResult.NotPlaceable
        val launchPath = game.localPath?.let(::File) ?: return EsdeCoverResult.NotPlaceable
        val entry = entryFor(game, launchPath) ?: run {
            Logger.debug(TAG, "No ES-DE system folder for ${game.title} at ${launchPath.path}")
            return EsdeCoverResult.NotPlaceable
        }
        val previous = esdeCoverDao.getForGame(game.id)
        val owned = previous?.takeIf(::isOwned)?.let { File(it.path) }
        val foreign = EsdeMediaLayout.existingCovers(mediaDir, entry)
            .filterNot { it.absolutePath == owned?.absolutePath }
        if (foreign.isNotEmpty()) {
            owned?.let { discard(game.id, it) }
            Logger.info(TAG, "Kept existing ES-DE cover for ${game.title}: ${foreign.first().path}")
            return EsdeCoverResult.KeptExisting(foreign.first().path)
        }

        val source = coverArt.coverFileFor(game) ?: run {
            Logger.debug(TAG, "No cover to write for ${game.title}")
            return EsdeCoverResult.NoCover
        }
        val sourceFormat = EsdeMediaLayout.formatOf(readHeader(source))
        val target = EsdeMediaLayout.coverFile(mediaDir, entry, sourceFormat ?: EsdeCoverFormat.PNG)
        val dir = target.parentFile ?: return EsdeCoverResult.Unwritable(mediaDir.path)
        if (!ensureDir(dir)) return EsdeCoverResult.Unwritable(dir.path)

        val staged = File(dir, ".${target.name}.argosy")
        val staging = try {
            if (sourceFormat != null) {
                source.copyTo(staged, overwrite = true)
                true
            } else {
                coverArt.writePng(source, staged)
            }
        } catch (e: IOException) {
            staged.delete()
            Logger.warn(TAG, "Cover not written to ${dir.path}: ${e.message}")
            return EsdeCoverResult.Unwritable(dir.path)
        }
        if (!staging) {
            staged.delete()
            return EsdeCoverResult.NoCover
        }
        if (owned != null && owned.absolutePath != target.absolutePath) owned.delete()
        if (!moveInto(staged, target)) {
            staged.delete()
            return EsdeCoverResult.Unwritable(dir.path)
        }
        esdeCoverDao.upsert(EsdeCoverEntity(game.id, target.absolutePath, target.length(), Instant.now()))
        Logger.info(TAG, "Wrote ES-DE cover for ${game.title}: ${target.path}")
        return EsdeCoverResult.Written(target.absolutePath)
    }

    private suspend fun entryFor(game: GameEntity, launchPath: File): EsdeEntry? {
        val roots = platformFolderResolver.romRootsForPlatform(game.platformId, game.platformSlug)
        roots.firstNotNullOfOrNull { EsdeMediaLayout.entryFor(it, launchPath) }?.let { return it }
        val base = platformFolderResolver.storageBase()?.absoluteFile?.normalize() ?: return null
        val path = launchPath.absoluteFile.normalize()
        if (!path.startsWith(base) || path == base) return null
        val system = path.relativeTo(base).invariantSeparatorsPath.substringBefore('/')
        return EsdeMediaLayout.entryFor(File(base, system), path)
    }

    private suspend fun removeRecord(record: EsdeCoverEntity): Boolean = withContext(Dispatchers.IO) {
        val file = File(record.path)
        val removed = isOwned(record) && file.delete()
        esdeCoverDao.deleteForGame(record.gameId)
        if (removed) Logger.info(TAG, "Removed ES-DE cover ${record.path}")
        removed
    }

    private suspend fun discard(gameId: Long, file: File) {
        file.delete()
        esdeCoverDao.deleteForGame(gameId)
    }

    private fun isOwned(record: EsdeCoverEntity): Boolean {
        val file = File(record.path)
        return file.isFile && file.length() == record.sizeBytes
    }

    private fun ensureDir(dir: File): Boolean = (dir.isDirectory || dir.mkdirs()) && dir.canWrite()

    private fun moveInto(staged: File, target: File): Boolean {
        if (target.exists() && !target.delete()) return false
        if (staged.renameTo(target)) return true
        return try {
            staged.copyTo(target, overwrite = true)
            staged.delete()
            true
        } catch (e: IOException) {
            Logger.warn(TAG, "Could not move cover into ${target.path}: ${e.message}")
            false
        }
    }

    private fun readHeader(file: File): ByteArray =
        file.inputStream().use { input -> ByteArray(HEADER_BYTES).let { it.copyOf(input.read(it).coerceAtLeast(0)) } }

    private companion object {
        val PLACEABLE_SOURCES = setOf(GameSource.ROMM_SYNCED, GameSource.ROMM_REMOTE, GameSource.LOCAL_ONLY)
    }
}
