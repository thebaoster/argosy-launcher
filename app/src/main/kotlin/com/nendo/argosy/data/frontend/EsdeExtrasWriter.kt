package com.nendo.argosy.data.frontend

import com.nendo.argosy.data.local.dao.EsdeMediaDao
import com.nendo.argosy.data.local.entity.EsdeMediaEntity
import com.nendo.argosy.data.local.entity.GameEntity
import com.nendo.argosy.data.model.GameSource
import com.nendo.argosy.util.Logger
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "EsdeExtrasWriter"

data class EsdeExtrasResult(val filesWritten: Int, val gamelistAdded: Int) {
    companion object {
        val NONE = EsdeExtrasResult(0, 0)
    }
}

/**
 * Everything ES-DE needs for a downloaded game besides its cover: a screenshot, the game's
 * metadata in ES-DE's gamelist, and, for a game in its own folder, a folder entry that launches
 * the game and the folder's cover and screenshot, so ES-DE lists the folder as one game.
 *
 * Nothing already there is replaced: an existing image or gamelist entry wins. What Argosy adds is
 * recorded in [EsdeMediaDao] so uninstalling removes exactly that and nothing else.
 */
@Singleton
class EsdeExtrasWriter @Inject constructor(
    private val esdeMediaDao: EsdeMediaDao,
    private val coverArt: EsdeCoverArt
) {
    /**
     * Places [game]'s extras for the launch file [launchPath] under the system folder [systemRoot].
     * Runs on the caller's IO context and lock.
     */
    suspend fun place(game: GameEntity, mediaDir: File, systemRoot: File, launchPath: File): EsdeExtrasResult {
        val entry = EsdeMediaLayout.entryFor(systemRoot, launchPath) ?: return EsdeExtrasResult.NONE
        val gamePath = EsdeMediaLayout.gamelistPathFor(systemRoot, launchPath) ?: return EsdeExtrasResult.NONE
        val folder = folderGameFor(game, entry, gamePath)
        val records = esdeMediaDao.getForGame(game.id).associateBy { it.path }

        var files = 0
        val screenshot = coverArt.screenshotFileFor(game)
        if (screenshot != null && placeImage(game, mediaDir, entry, EsdeMediaType.SCREENSHOTS, screenshot, records)) {
            files++
        }
        if (folder != null) {
            val cover = coverArt.coverFileFor(game)
            if (cover != null && placeImage(game, mediaDir, folder.entry, EsdeMediaType.COVERS, cover, records)) files++
            if (screenshot != null &&
                placeImage(game, mediaDir, folder.entry, EsdeMediaType.SCREENSHOTS, screenshot, records)
            ) {
                files++
            }
        }
        val added = placeGamelist(game, mediaDir, entry.system, gamePath, folder)
        if (files > 0 || added > 0) {
            Logger.info(TAG, "ES-DE extras for ${game.title} | images=$files gamelistEntries=$added")
        }
        return EsdeExtrasResult(files, added)
    }

    /**
     * Removes what Argosy added for [gameId]: images still at the length it wrote, and its
     * gamelist entries. Returns whether anything was removed.
     */
    suspend fun removeForGame(gameId: Long): Boolean {
        val records = esdeMediaDao.getForGame(gameId)
        if (records.isEmpty()) return false
        var removed = false
        records.filter { it.kind == EsdeMediaEntity.KIND_FILE }.forEach { record ->
            val file = File(record.path)
            if (file.isFile && file.length() == record.sizeBytes && file.delete()) {
                removed = true
                Logger.info(TAG, "Removed ES-DE image ${record.path}")
            }
        }
        records.filter { it.kind == EsdeMediaEntity.KIND_GAMELIST }
            .groupBy(
                { it.path.substringBeforeLast(EsdeMediaEntity.GAMELIST_SEPARATOR) },
                { it.path.substringAfterLast(EsdeMediaEntity.GAMELIST_SEPARATOR) }
            )
            .forEach { (gamelist, paths) ->
                val count = runCatching { EsdeGamelistFile.remove(File(gamelist), paths) }
                    .onFailure { Logger.warn(TAG, "Gamelist entries not removed from $gamelist: ${it.message}") }
                    .getOrDefault(0)
                if (count > 0) {
                    removed = true
                    Logger.info(TAG, "Removed $count ES-DE gamelist entries from $gamelist")
                }
            }
        esdeMediaDao.deleteForGame(gameId)
        return removed
    }

    suspend fun pruneUninstalled(): Int = esdeMediaDao.getUninstalledGameIds().count { removeForGame(it) }

    /**
     * A game Argosy put in its own folder directly under the system folder. ES-DE lists such a
     * folder as a folder unless the gamelist links it to the game file inside.
     */
    private fun folderGameFor(game: GameEntity, entry: EsdeEntry, gamePath: String): FolderGame? {
        if (game.source == GameSource.LOCAL_ONLY) return null
        val segments = gamePath.removePrefix("./").split('/')
        if (segments.size != 2 || entry.subfolders.size != 1) return null
        val folderName = segments[0]
        return FolderGame(
            entry = EsdeEntry(entry.system, emptyList(), folderName),
            path = "./$folderName",
            link = segments[1]
        )
    }

    private suspend fun placeImage(
        game: GameEntity,
        mediaDir: File,
        entry: EsdeEntry,
        type: EsdeMediaType,
        source: File,
        records: Map<String, EsdeMediaEntity>
    ): Boolean {
        val existing = EsdeMediaLayout.existingMedia(mediaDir, entry, type)
        if (existing.isNotEmpty()) return false

        val sourceFormat = EsdeMediaLayout.formatOf(EsdeFiles.readHeader(source))
        val target = EsdeMediaLayout.mediaFile(mediaDir, entry, type, sourceFormat ?: EsdeCoverFormat.PNG)
        val dir = target.parentFile ?: return false
        if (!EsdeFiles.ensureDir(dir)) {
            Logger.warn(TAG, "ES-DE ${type.folder} folder not writable: ${dir.path}")
            return false
        }
        val staged = EsdeFiles.stagedFor(target)
        val ready = try {
            if (sourceFormat != null) {
                source.copyTo(staged, overwrite = true)
                true
            } else {
                coverArt.writePng(source, staged)
            }
        } catch (e: IOException) {
            Logger.warn(TAG, "ES-DE image not written to ${dir.path}: ${e.message}")
            false
        }
        if (!ready || !EsdeFiles.moveInto(staged, target)) {
            staged.delete()
            return false
        }
        records[target.absolutePath]?.let { esdeMediaDao.delete(it.path) }
        esdeMediaDao.upsert(
            EsdeMediaEntity(target.absolutePath, game.id, EsdeMediaEntity.KIND_FILE, target.length(), Instant.now())
        )
        return true
    }

    private suspend fun placeGamelist(
        game: GameEntity,
        mediaDir: File,
        system: String,
        gamePath: String,
        folder: FolderGame?
    ): Int {
        val home = EsdeMediaLayout.esdeHomeFor(mediaDir) ?: return 0
        val gamelist = EsdeGamelistFile.gamelistFile(home, system)
        val info = infoFor(game)
        val entries = buildList {
            add(EsdeGamelistEntry(EsdeGamelistKind.GAME, gamePath, info))
            if (folder != null) add(EsdeGamelistEntry(EsdeGamelistKind.FOLDER, folder.path, info, folder.link))
        }
        val added = try {
            EsdeGamelistFile.addMissing(gamelist, entries)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.warn(TAG, "ES-DE gamelist not updated: ${gamelist.path}: ${e.message}")
            return 0
        }
        added.forEach { path ->
            esdeMediaDao.upsert(
                EsdeMediaEntity(
                    EsdeMediaEntity.gamelistKey(gamelist.absolutePath, path),
                    game.id,
                    EsdeMediaEntity.KIND_GAMELIST,
                    null,
                    Instant.now()
                )
            )
        }
        return added.size
    }

    private data class FolderGame(val entry: EsdeEntry, val path: String, val link: String)

    companion object {
        /**
         * [game]'s metadata as ES-DE stores it. RomM ratings are 0-100; ES-DE's are 0-1.
         */
        fun infoFor(game: GameEntity): EsdeGameInfo = EsdeGameInfo(
            name = game.title,
            description = game.description,
            rating = game.rating?.let { if (it > 1f) it / 100f else it },
            releaseYear = game.releaseYear,
            developer = game.developer,
            publisher = game.publisher,
            genre = game.genre,
            players = game.players
        )
    }
}
