package com.nendo.argosy.data.nsw

import com.nendo.argosy.data.download.ZipExtractor
import com.nendo.argosy.data.local.dao.GameDao
import com.nendo.argosy.data.preferences.UserPreferencesRepository
import com.nendo.argosy.util.Logger
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "SwitchAddonLinker"
private const val UPDATE_CHUNK = 500

/**
 * Keeps [com.nendo.argosy.data.local.entity.GameEntity.isSwitchAddon] in step with the library:
 * a Switch entry whose file is an update or DLC of a base game on the same platform is flagged,
 * every other entry is not. With Pull Switch Updates and DLC off, no entry is flagged.
 */
@Singleton
class SwitchAddonLinker @Inject constructor(
    private val gameDao: GameDao,
    private val preferencesRepository: UserPreferencesRepository
) {

    suspend fun refreshFlags() {
        if (!preferencesRepository.userPreferences.first().switchAddonsEnabled) {
            val cleared = gameDao.clearSwitchAddons()
            if (cleared > 0) Logger.info(TAG, "Switch add-on entries shown again: $cleared")
            return
        }
        val slugs = gameDao.getDistinctPlatformSlugs().filter(ZipExtractor::isNswPlatform)
        if (slugs.isEmpty()) {
            gameDao.clearSwitchAddons()
            return
        }
        val rows = gameDao.getSwitchTitleRows(slugs)
        val addonIds = SwitchTitleFamily.addonGameIds(
            rows.map { SwitchLibraryEntry(it.id, it.platformId, it.rommFileName) }
        )
        val flag = rows.filter { !it.isSwitchAddon && it.id in addonIds }.map { it.id }
        val unflag = rows.filter { it.isSwitchAddon && it.id !in addonIds }.map { it.id }
        flag.chunked(UPDATE_CHUNK).forEach { gameDao.setSwitchAddon(it, true) }
        unflag.chunked(UPDATE_CHUNK).forEach { gameDao.setSwitchAddon(it, false) }
        if (flag.isNotEmpty() || unflag.isNotEmpty()) {
            Logger.info(TAG, "Switch add-on entries: flagged ${flag.size}, unflagged ${unflag.size}")
        }
    }
}
