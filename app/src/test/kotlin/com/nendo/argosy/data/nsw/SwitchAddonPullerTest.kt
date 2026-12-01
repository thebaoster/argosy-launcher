package com.nendo.argosy.data.nsw

import com.nendo.argosy.data.download.DownloadManager
import com.nendo.argosy.data.frontend.EsdeCoverResult
import com.nendo.argosy.data.frontend.EsdeCoverWriter
import com.nendo.argosy.data.local.dao.GameArtDao
import com.nendo.argosy.data.local.dao.GameDao
import com.nendo.argosy.data.local.dao.GameFileDao
import com.nendo.argosy.data.local.entity.GameEntity
import com.nendo.argosy.data.local.entity.GameFileEntity
import com.nendo.argosy.data.model.GameSource
import com.nendo.argosy.data.model.VariantCategory
import com.nendo.argosy.data.preferences.UserPreferencesRepository
import com.nendo.argosy.data.remote.romm.RomMApiClient
import com.nendo.argosy.data.remote.romm.RomMResult
import com.nendo.argosy.data.remote.romm.RomMRom
import com.nendo.argosy.data.remote.romm.RomMRomFile
import com.nendo.argosy.data.remote.romm.RomMRomPage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SwitchAddonPullerTest {

    @get:Rule
    val storage = TemporaryFolder()

    private val base = "Pokemon Scarlet [0100A3D008C5C000][v0].nsp"
    private val oldUpdate = "Pokemon Scarlet [0100A3D008C5C800][v65536].nsp"
    private val newUpdate = "Pokemon Scarlet [0100A3D008C5C800][v786432].nsp"
    private val dlc = "Pokemon Scarlet [DLC The Indigo Disk] [0100A3D008C5D001][v0].nsp"

    private val gameDao = mockk<GameDao>(relaxed = true)
    private val gameFileDao = mockk<GameFileDao>(relaxed = true)
    private val apiClient = mockk<RomMApiClient>(relaxed = true)
    private val downloadManager = mockk<DownloadManager>(relaxed = true)

    private val rows = mutableListOf<GameFileEntity>()
    private val requests = mutableListOf<Map<String, String>>()
    private var shownSearch = listOf<RomMRom>()
    private var hiddenSearch = listOf<RomMRom>()
    private var shownPlatform = listOf<RomMRom>()
    private var game = game(base)

    private lateinit var puller: SwitchAddonPuller

    private fun game(fileName: String) = GameEntity(
        id = 1L,
        platformId = 20L,
        platformSlug = "switch",
        title = "Pokemon Scarlet",
        sortTitle = "pokemon scarlet",
        localPath = "/roms/switch/$base",
        rommId = 100L,
        rommFileName = fileName,
        igdbId = null,
        source = GameSource.ROMM_SYNCED
    )

    private fun rom(id: Long, fileName: String) = RomMRom(
        id = id,
        platformId = 7L,
        platformSlug = "switch",
        name = "Pokemon Scarlet",
        fileName = fileName,
        files = listOf(
            RomMRomFile(
                id = id + 1,
                romId = id,
                fileName = fileName,
                filePath = "switch",
                fileSizeBytes = 1_000L + id,
                fullPath = "switch/$fileName"
            )
        )
    )

    @Before
    fun setup() {
        val preferences = mockk<UserPreferencesRepository>(relaxed = true)
        val coverWriter = mockk<EsdeCoverWriter>(relaxed = true)
        coEvery { coverWriter.writeForGame(any()) } returns EsdeCoverResult.Disabled
        puller = SwitchAddonPuller(
            gameDao, gameFileDao, mockk<GameArtDao>(relaxed = true), apiClient, downloadManager,
            coverWriter, preferences, mockk<SwitchAddonUnpacker>(relaxed = true)
        )
        coEvery { gameDao.getById(1L) } answers { game }
        coEvery { apiClient.getRom(100L) } answers { RomMResult.Success(rom(100L, game.rommFileName!!)) }
        every {
            apiClient.buildRomsQueryParams(any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            buildMap {
                put("platform_ids", firstArg<Long?>().toString())
                secondArg<String?>()?.let { put("search_term", it) }
                put("offset", arg<Int>(5).toString())
            }
        }
        coEvery { apiClient.getRomPage(any()) } answers {
            val params = firstArg<Map<String, String>>()
            requests += params
            val hidden = params["statuses"] == "hidden"
            val items = when {
                params["offset"] != "0" -> emptyList()
                params.containsKey("search_term") -> if (hidden) hiddenSearch else shownSearch
                hidden -> emptyList()
                else -> shownPlatform
            }
            RomMResult.Success(RomMRomPage(items = items))
        }
        coEvery { gameFileDao.getFilesForGame(1L) } answers { rows.toList() }
        coEvery { gameFileDao.insert(any()) } answers {
            val id = 500L + rows.size
            rows += firstArg<GameFileEntity>().copy(id = id)
            id
        }
        coEvery { gameFileDao.deleteById(any()) } answers {
            val id = firstArg<Long>()
            rows.removeAll { it.id == id }
        }
    }

    private fun verifyQueued(rommFileId: Long, category: VariantCategory) {
        coVerify(exactly = 1) {
            downloadManager.enqueueGameFileDownload(
                any(), any(), rommFileId, any(), category.key, any(), any(), any(), any(), any(), any()
            )
        }
    }

    @Test
    fun `queues the newest update and every dlc, hidden ones included, as add-ons of the base`() = runTest {
        shownSearch = listOf(rom(100L, base), rom(200L, oldUpdate))
        hiddenSearch = listOf(rom(300L, newUpdate), rom(400L, dlc))

        val result = puller.pull(1L)

        assertEquals(SwitchAddonPullResult.Queued(2), result)
        assertEquals(
            listOf(300L to VariantCategory.UPDATE.key, 400L to VariantCategory.DLC.key),
            rows.map { it.romId to it.category }
        )
        assertTrue(rows.all { it.gameId == 1L && !it.isLaunchTarget })
        verifyQueued(301L, VariantCategory.UPDATE)
        verifyQueued(401L, VariantCategory.DLC)
        assertTrue(requests.all { it["search_term"] == "0100A3D008C5" })
        assertTrue(requests.any { it["statuses"] == "hidden" })
    }

    @Test
    fun `lists the whole platform when the search does not find the base`() = runTest {
        shownPlatform = listOf(rom(100L, base), rom(300L, newUpdate))

        val result = puller.pull(1L)

        assertEquals(SwitchAddonPullResult.Queued(1), result)
        verifyQueued(301L, VariantCategory.UPDATE)
        assertTrue(requests.any { !it.containsKey("search_term") })
    }

    @Test
    fun `a pulled update the family no longer names is dropped while it is not on disk`() = runTest {
        rows += GameFileEntity(
            id = 9L, gameId = 1L, rommFileId = 201L, romId = 200L, fileName = oldUpdate,
            filePath = "switch", category = VariantCategory.UPDATE.key, fileSize = 1_200L
        )
        shownSearch = listOf(rom(100L, base), rom(300L, newUpdate))

        puller.pull(1L)

        assertEquals(listOf(301L), rows.map { it.rommFileId })
        coVerify(exactly = 1) { gameFileDao.deleteById(9L) }
    }

    @Test
    fun `family files already on disk are not queued again`() = runTest {
        val onDisk = storage.newFile("update.nsp").absolutePath
        rows += GameFileEntity(
            id = 9L, gameId = 1L, rommFileId = 301L, romId = 300L, fileName = newUpdate,
            filePath = "switch", category = VariantCategory.UPDATE.key, fileSize = 1_300L, localPath = onDisk
        )
        shownSearch = listOf(rom(100L, base), rom(300L, newUpdate))

        assertEquals(SwitchAddonPullResult.UpToDate, puller.pull(1L))
        coVerify(exactly = 0) {
            downloadManager.enqueueGameFileDownload(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `a base with no update or dlc on the server queues nothing`() = runTest {
        shownSearch = listOf(rom(100L, base))

        assertEquals(SwitchAddonPullResult.NoneFound, puller.pull(1L))
    }

    @Test
    fun `an unreachable server is reported without touching the game`() = runTest {
        coEvery { apiClient.getRom(100L) } returns RomMResult.Error("offline")

        assertEquals(SwitchAddonPullResult.LookupFailed, puller.pull(1L))
        coVerify(exactly = 0) { gameFileDao.insert(any()) }
    }

    @Test
    fun `an update or dlc entry and a non-switch game are not looked up`() = runTest {
        game = game(newUpdate)
        assertEquals(SwitchAddonPullResult.NotApplicable, puller.pull(1L))

        game = game(base).copy(platformSlug = "snes")
        assertEquals(SwitchAddonPullResult.NotApplicable, puller.pull(1L))

        coVerify(exactly = 0) { apiClient.getRom(any()) }
    }
}
