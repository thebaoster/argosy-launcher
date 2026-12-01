package com.nendo.argosy.data.nsw

import com.nendo.argosy.data.download.ZipExtractor
import com.nendo.argosy.data.download.nsz.NszDecompressor
import com.nendo.argosy.data.local.dao.GameDao
import com.nendo.argosy.data.local.dao.GameFileDao
import com.nendo.argosy.util.Logger
import kotlinx.coroutines.CancellationException
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "SwitchAddonUnpacker"

/**
 * Unpacks a Switch game's update and DLC files from NSZ/XCZ to NSP/XCI, as Argosy already does for
 * the base game: Android Switch emulators either cannot read NSZ at all or only the block-compressed
 * kind, and an unreadable update is silently ignored.
 */
@Singleton
class SwitchAddonUnpacker internal constructor(
    private val gameDao: GameDao,
    private val gameFileDao: GameFileDao,
    private val decompress: (File) -> File
) {
    @Inject
    constructor(gameDao: GameDao, gameFileDao: GameFileDao) :
        this(gameDao, gameFileDao, { file -> NszDecompressor.decompress(file, null) })

    /**
     * Unpacks the add-on file at [localPath] of game [gameId] when it is a compressed Switch
     * container. Returns the unpacked path, or null when nothing was unpacked.
     */
    suspend fun unpack(gameId: Long, localPath: String): String? {
        val file = File(localPath)
        if (!file.isFile || !NszDecompressor.isCompressedNsw(file)) return null
        val game = gameDao.getById(gameId) ?: return null
        if (!ZipExtractor.isNswPlatform(game.platformSlug)) return null
        val unpacked = try {
            decompress(file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.warn(TAG, "Add-on not unpacked, left compressed | game=${game.title} file=${file.name}: ${e.message}")
            return null
        }
        gameFileDao.updateLocalPathByOldPath(file.absolutePath, unpacked.absolutePath)
        Logger.info(TAG, "Unpacked add-on | game=${game.title} ${file.name} -> ${unpacked.name}")
        return unpacked.absolutePath
    }

    /**
     * Unpacks every compressed add-on of [gameId] already on the device. Returns how many it unpacked.
     */
    suspend fun unpackDownloaded(gameId: Long): Int =
        gameFileDao.getFilesForGame(gameId)
            .mapNotNull { it.localPath }
            .count { unpack(gameId, it) != null }
}
