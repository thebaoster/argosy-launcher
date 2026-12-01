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
 * Copies a game's cover into ES-DE's media folder under the name ES-DE looks it up by, has
 * [EsdeExtrasWriter] add its screenshot and gamelist entries, and removes all of it again when the
 * game is uninstalled. A file Argosy did not write is never replaced or deleted: ownership is the
 * [EsdeCoverEntity] row plus an unchanged file length.
 */
@Singleton
class EsdeCoverWriter @Inject constructor(
    private val gameDao: GameDao,
    private val esdeCoverDao: EsdeCoverDao,
    private val platformFolderResolver: PlatformFolderResolver,
    private val preferencesRepository: UserPreferencesRepository,
    private val coverArt: EsdeCoverArt,
    private val extrasWriter: EsdeExtrasWriter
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
        if (!withContext(Dispatchers.IO) { EsdeFiles.ensureDir(mediaDir) }) {
            return EsdeBackfillResult.Unwritable(mediaDir.path)
        }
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

    suspend fun removeForGame(gameId: Long): Boolean = writeLock.withLock {
        withContext(Dispatchers.IO) {
            val cover = esdeCoverDao.getForGame(gameId)?.let { removeRecord(it) } ?: false
            val extras = extrasWriter.removeForGame(gameId)
            cover || extras
        }
    }

    suspend fun pruneUninstalled(): Int {
        val records = esdeCoverDao.getForUninstalledGames()
        return writeLock.withLock {
            withContext(Dispatchers.IO) { records.count { removeRecord(it) } + extrasWriter.pruneUninstalled() }
        }
    }

    private suspend fun write(game: GameEntity, mediaDir: File): EsdeCoverResult = try {
        withContext(Dispatchers.IO) {
            val located = locate(game) ?: return@withContext EsdeCoverResult.NotPlaceable
            val result = place(game, mediaDir, located.entry)
            if (result !is EsdeCoverResult.Unwritable) placeExtras(game, mediaDir, located)
            result
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.warn(TAG, "Cover not written | game=${game.title}: ${e.message}", e)
        EsdeCoverResult.Unwritable(mediaDir.path)
    }

    /**
     * A failed screenshot or gamelist write is logged and leaves the cover result as it was.
     */
    private suspend fun placeExtras(game: GameEntity, mediaDir: File, located: Located) {
        try {
            extrasWriter.place(game, mediaDir, located.systemRoot, located.launchPath)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.warn(TAG, "ES-DE extras not written | game=${game.title}: ${e.message}", e)
        }
    }

    private suspend fun locate(game: GameEntity): Located? {
        if (game.source !in PLACEABLE_SOURCES) return null
        val launchPath = game.localPath?.let(::File) ?: return null
        return locate(game, launchPath) ?: run {
            Logger.debug(TAG, "No ES-DE system folder for ${game.title} at ${launchPath.path}")
            null
        }
    }

    private suspend fun place(game: GameEntity, mediaDir: File, entry: EsdeEntry): EsdeCoverResult {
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
        val sourceFormat = EsdeMediaLayout.formatOf(EsdeFiles.readHeader(source))
        val target = EsdeMediaLayout.coverFile(mediaDir, entry, sourceFormat ?: EsdeCoverFormat.PNG)
        val dir = target.parentFile ?: return EsdeCoverResult.Unwritable(mediaDir.path)
        if (!EsdeFiles.ensureDir(dir)) return EsdeCoverResult.Unwritable(dir.path)

        val staged = EsdeFiles.stagedFor(target)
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
        if (!EsdeFiles.moveInto(staged, target)) {
            staged.delete()
            Logger.warn(TAG, "Could not move cover into ${target.path}")
            return EsdeCoverResult.Unwritable(dir.path)
        }
        esdeCoverDao.upsert(EsdeCoverEntity(game.id, target.absolutePath, target.length(), Instant.now()))
        Logger.info(TAG, "Wrote ES-DE cover for ${game.title}: ${target.path}")
        return EsdeCoverResult.Written(target.absolutePath)
    }

    private suspend fun locate(game: GameEntity, launchPath: File): Located? {
        val roots = platformFolderResolver.romRootsForPlatform(game.platformId, game.platformSlug)
        roots.firstNotNullOfOrNull { root ->
            EsdeMediaLayout.entryFor(root, launchPath)?.let { Located(root, launchPath, it) }
        }?.let { return it }
        val base = platformFolderResolver.storageBase()?.absoluteFile?.normalize() ?: return null
        val path = launchPath.absoluteFile.normalize()
        if (!path.startsWith(base) || path == base) return null
        val systemRoot = File(base, path.relativeTo(base).invariantSeparatorsPath.substringBefore('/'))
        return EsdeMediaLayout.entryFor(systemRoot, path)?.let { Located(systemRoot, path, it) }
    }

    private data class Located(val systemRoot: File, val launchPath: File, val entry: EsdeEntry)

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

    private companion object {
        val PLACEABLE_SOURCES = setOf(GameSource.ROMM_SYNCED, GameSource.ROMM_REMOTE, GameSource.LOCAL_ONLY)
    }
}
