package com.nendo.argosy.data.nsw

import com.nendo.argosy.data.download.DownloadManager
import com.nendo.argosy.data.download.ZipExtractor
import com.nendo.argosy.data.frontend.EsdeCoverWriter
import com.nendo.argosy.data.local.dao.GameArtDao
import com.nendo.argosy.data.local.dao.GameDao
import com.nendo.argosy.data.local.dao.GameFileDao
import com.nendo.argosy.data.local.dao.resolved
import com.nendo.argosy.data.local.entity.GameEntity
import com.nendo.argosy.data.local.entity.GameFileEntity
import com.nendo.argosy.data.model.VariantCategory
import com.nendo.argosy.data.preferences.UserPreferencesRepository
import com.nendo.argosy.data.remote.romm.RomMApiClient
import com.nendo.argosy.data.remote.romm.RomMResult
import com.nendo.argosy.data.remote.romm.RomMRom
import com.nendo.argosy.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "SwitchAddonPuller"
private const val SEARCH_PAGE_SIZE = 100
private const val PLATFORM_PAGE_SIZE = 250
private const val MAX_PAGES = 200
private const val STATUSES_PARAM = "statuses"
private const val HIDDEN_STATUS = "hidden"
private const val ROM_ID_INDEX_PARAM = "with_rom_id_index"

sealed interface SwitchAddonPullResult {
    data class Queued(val fileCount: Int) : SwitchAddonPullResult
    data object UpToDate : SwitchAddonPullResult
    data object NoneFound : SwitchAddonPullResult
    data object NotApplicable : SwitchAddonPullResult
    data object LookupFailed : SwitchAddonPullResult
}

/**
 * Downloads an installed Switch base game's newest update and all of its DLC when RomM lists them
 * as separate roms. Each one becomes an update or DLC file row of the base game and goes through
 * the download queue like any other add-on file, so it lands where the base game's add-ons belong
 * and is deleted with the game.
 */
@Singleton
class SwitchAddonPuller @Inject constructor(
    private val gameDao: GameDao,
    private val gameFileDao: GameFileDao,
    private val gameArtDao: GameArtDao,
    private val apiClient: RomMApiClient,
    private val downloadManager: DownloadManager,
    private val coverWriter: EsdeCoverWriter,
    private val preferencesRepository: UserPreferencesRepository
) {
    private val lock = Mutex()

    suspend fun isEnabled(): Boolean = preferencesRepository.userPreferences.first().switchAddonsEnabled

    suspend fun pull(gameId: Long): SwitchAddonPullResult = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                pullLocked(gameId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.warn(TAG, "Update and DLC pull failed | gameId=$gameId: ${e.message}", e)
                SwitchAddonPullResult.LookupFailed
            }
        }
    }

    private suspend fun pullLocked(gameId: Long): SwitchAddonPullResult {
        val game = gameDao.getById(gameId) ?: return SwitchAddonPullResult.NotApplicable
        val rommId = game.rommId?.takeIf { it > 0 } ?: return SwitchAddonPullResult.NotApplicable
        if (game.localPath == null || !ZipExtractor.isNswPlatform(game.platformSlug)) {
            return SwitchAddonPullResult.NotApplicable
        }
        if (SwitchTitleFamily.titleIdOf(game.rommFileName.orEmpty())?.let(SwitchTitleFamily::isBaseId) == false) {
            return SwitchAddonPullResult.NotApplicable
        }
        val baseRom = when (val fetched = apiClient.getRom(rommId)) {
            is RomMResult.Success -> fetched.data
            is RomMResult.Error -> {
                Logger.warn(TAG, "Base rom $rommId unavailable for ${game.title}: ${fetched.message}")
                return SwitchAddonPullResult.LookupFailed
            }
        }
        val baseId = SwitchTitleFamily.baseIdOf(baseRom.fileName)
            ?: SwitchTitleFamily.baseIdOf(game.rommFileName)
            ?: return SwitchAddonPullResult.NotApplicable

        val candidates = familyCandidates(baseRom, baseId) ?: return SwitchAddonPullResult.LookupFailed
        val family = SwitchTitleFamily.select(baseId, candidates)
        Logger.info(
            TAG,
            "Family of ${game.title} [${SwitchTitleFamily.format(baseId)}] | " +
                "update=${family.update?.fileName} dlc=${family.dlc.size} candidates=${candidates.size}"
        )

        val rows = reconcileRows(game, family)
        if (family.files.isEmpty()) return SwitchAddonPullResult.NoneFound
        val missing = rows.filterNot { it.isLocallyPresent() }
        if (missing.isEmpty()) return SwitchAddonPullResult.UpToDate
        enqueue(game, missing)
        coverWriter.writeForGame(game.id)
        return SwitchAddonPullResult.Queued(missing.size)
    }

    private suspend fun familyCandidates(baseRom: RomMRom, baseId: ULong): List<SwitchAddonCandidate>? {
        val prefix = SwitchTitleFamily.searchPrefix(baseId)
        val searched = listRoms(baseRom.platformId, prefix, SEARCH_PAGE_SIZE) ?: return null
        val roms = if (searched.any { it.id == baseRom.id }) {
            searched
        } else {
            Logger.info(TAG, "Search for $prefix did not list rom ${baseRom.id}; listing platform ${baseRom.platformId}")
            listRoms(baseRom.platformId, null, PLATFORM_PAGE_SIZE) ?: return null
        }
        return roms.filter { it.id != baseRom.id }.flatMap { rom ->
            rom.files.orEmpty().filter { it.isGameContent }.map { file ->
                SwitchAddonCandidate(
                    romId = rom.id,
                    fileId = file.id,
                    fileName = file.fileName,
                    filePath = file.filePath,
                    sizeBytes = file.fileSizeBytes
                )
            }
        }
    }

    /**
     * Every rom RomM lists for [platformId] and [searchTerm], the ones this account has hidden
     * included: one listing of the shown roms and one of the hidden ones.
     */
    private suspend fun listRoms(platformId: Long, searchTerm: String?, pageSize: Int): List<RomMRom>? {
        val shown = listPages(platformId, searchTerm, pageSize, hidden = false) ?: return null
        val hidden = listPages(platformId, searchTerm, pageSize, hidden = true) ?: run {
            Logger.warn(TAG, "Hidden roms not listed for platform $platformId; using shown roms only")
            emptyList()
        }
        return (shown + hidden).distinctBy { it.id }
    }

    private suspend fun listPages(
        platformId: Long,
        searchTerm: String?,
        pageSize: Int,
        hidden: Boolean
    ): List<RomMRom>? {
        val roms = mutableListOf<RomMRom>()
        var offset = 0
        repeat(MAX_PAGES) {
            val params = apiClient.buildRomsQueryParams(
                platformId = platformId,
                searchTerm = searchTerm,
                limit = pageSize,
                offset = offset,
                includeFiles = true
            ) + buildMap {
                put(ROM_ID_INDEX_PARAM, "false")
                if (hidden) put(STATUSES_PARAM, HIDDEN_STATUS)
            }
            val page = when (val result = apiClient.getRomPage(params)) {
                is RomMResult.Success -> result.data
                is RomMResult.Error -> {
                    Logger.warn(TAG, "Rom list failed | platform=$platformId hidden=$hidden: ${result.message}")
                    return null
                }
            }
            roms += page.items
            val total = page.total
            if (page.items.size < pageSize || (total != null && offset + page.items.size >= total)) return roms
            offset += pageSize
        }
        return roms
    }

    /**
     * Makes [family] the base game's pulled update and DLC rows and returns them. A pulled row the
     * family no longer names is dropped while it is not on disk. A file the base rom already carries
     * under the same name and size is not added twice.
     */
    private suspend fun reconcileRows(game: GameEntity, family: SwitchFamily): List<GameFileEntity> {
        val existing = gameFileDao.getFilesForGame(game.id)
        val chosenFileIds = family.files.mapTo(HashSet()) { it.fileId }
        existing.filter { it.isPulledAddon(game) && it.rommFileId !in chosenFileIds }.forEach { row ->
            if (row.localPath == null) {
                gameFileDao.deleteById(row.id)
            } else {
                Logger.info(TAG, "Kept superseded ${row.category} ${row.fileName} for ${game.title}: already on disk")
            }
        }

        val byFileId = existing.associateBy { it.rommFileId }
        return family.files.mapNotNull { candidate ->
            byFileId[candidate.fileId]?.let { return@mapNotNull it }
            val carried = existing.any {
                it.romId == game.rommId && it.fileName.equals(candidate.fileName, ignoreCase = true) &&
                    it.fileSize == candidate.sizeBytes
            }
            if (carried) return@mapNotNull null
            val category = if (candidate == family.update) VariantCategory.UPDATE else VariantCategory.DLC
            val row = GameFileEntity(
                gameId = game.id,
                rommFileId = candidate.fileId,
                romId = candidate.romId,
                fileName = candidate.fileName,
                filePath = candidate.filePath,
                category = category.key,
                fileSize = candidate.sizeBytes,
                isLaunchTarget = false
            )
            row.copy(id = gameFileDao.insert(row))
        }
    }

    private suspend fun enqueue(game: GameEntity, rows: List<GameFileEntity>) {
        val coverPath = gameArtDao.resolved(game.id).coverPath
        rows.forEach { row ->
            val rommFileId = row.rommFileId ?: return@forEach
            if (row.localPath != null) gameFileDao.clearLocalPath(row.id)
            downloadManager.enqueueGameFileDownload(
                gameId = game.id,
                gameFileId = row.id,
                rommFileId = rommFileId,
                fileName = row.fileName,
                category = row.category,
                gameTitle = game.title,
                platformSlug = game.platformSlug,
                coverPath = coverPath,
                expectedSizeBytes = row.fileSize,
                gameFolderName = game.rommFileName
            )
        }
    }

    private fun GameFileEntity.isPulledAddon(game: GameEntity): Boolean =
        romId != 0L && romId != game.rommId &&
            VariantCategory.fromKey(category) in setOf(VariantCategory.UPDATE, VariantCategory.DLC)
}
