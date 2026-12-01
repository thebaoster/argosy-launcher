package com.nendo.argosy.data.frontend

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.nendo.argosy.data.cache.ImageCacheManager
import com.nendo.argosy.data.local.entity.GameEntity
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The cover image Argosy holds for a game, as a local file.
 */
@Singleton
class EsdeCoverArt @Inject constructor(
    private val imageCacheManager: ImageCacheManager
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
