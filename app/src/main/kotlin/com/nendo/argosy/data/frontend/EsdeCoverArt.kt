package com.nendo.argosy.data.frontend

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.nendo.argosy.data.cache.ImageCacheManager
import com.nendo.argosy.data.local.dao.GameScreenshotDao
import com.nendo.argosy.data.local.entity.GameEntity
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The cover and screenshot images Argosy holds for a game, as local files.
 */
@Singleton
class EsdeCoverArt @Inject constructor(
    private val imageCacheManager: ImageCacheManager,
    private val gameScreenshotDao: GameScreenshotDao
) {
    /**
     * The cached cover file for [game], fetching it from RomM first when only its remote url is
     * known. Null when the game has no cover or the fetch fails.
     */
    suspend fun coverFileFor(game: GameEntity): File? {
        val resolved = imageCacheManager.loadArt(game.id).coverPath ?: return null
        localFile(resolved)?.let { return it }
        val rommId = game.rommId ?: return null
        val cached = imageCacheManager.cacheGameImagesNow(
            rommId = rommId,
            gameTitle = game.title,
            coverUrls = listOf(resolved),
            backgroundUrls = emptyList()
        ).coverPath ?: imageCacheManager.loadArt(game.id).coverPath
        return cached?.let(::localFile)
    }

    /**
     * The first official screenshot of [game] as a cached file, caching the game's screenshots
     * from their source first when none is cached. Null when the game has no screenshot.
     */
    suspend fun screenshotFileFor(game: GameEntity): File? {
        firstCachedScreenshot(game.id)?.let { return it }
        if (gameScreenshotDao.getForGame(game.id).none { it.isOfficial }) return null
        imageCacheManager.cacheScreenshotsNow(game.id)
        return firstCachedScreenshot(game.id)
    }

    private suspend fun firstCachedScreenshot(gameId: Long): File? =
        gameScreenshotDao.getForGame(gameId)
            .filter { it.isOfficial }
            .sortedBy { it.position }
            .firstNotNullOfOrNull { row -> row.cachedPath?.let(::localFile) }

    fun writePng(source: File, target: File): Boolean {
        val bitmap = BitmapFactory.decodeFile(source.absolutePath) ?: return false
        return try {
            FileOutputStream(target).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun localFile(path: String): File? {
        if (path.startsWith("http://") || path.startsWith("https://")) return null
        return File(path.removePrefix("file://")).takeIf { it.isFile && it.length() > 0 }
    }
}
