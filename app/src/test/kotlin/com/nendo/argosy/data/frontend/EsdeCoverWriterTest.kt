package com.nendo.argosy.data.frontend

import com.nendo.argosy.data.local.dao.EsdeCoverDao
import com.nendo.argosy.data.local.dao.GameDao
import com.nendo.argosy.data.local.entity.EsdeCoverEntity
import com.nendo.argosy.data.local.entity.GameEntity
import com.nendo.argosy.data.model.FileOrigin
import com.nendo.argosy.data.model.GameSource
import com.nendo.argosy.data.platform.PlatformFolderResolver
import com.nendo.argosy.data.preferences.UserPreferences
import com.nendo.argosy.data.preferences.UserPreferencesRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EsdeCoverWriterTest {

    @get:Rule
    val storage = TemporaryFolder()

    private val games = mutableMapOf<Long, GameEntity>()
    private val records = FakeEsdeCoverDao(games)
    private val gameDao = mockk<GameDao>(relaxed = true)
    private val resolver = mockk<PlatformFolderResolver>(relaxed = true)
    private val coverArt = mockk<EsdeCoverArt>(relaxed = true)
    private val extras = mockk<EsdeExtrasWriter>(relaxed = true)
    private val prefs = MutableStateFlow(UserPreferences())

    private lateinit var roms: File
    private lateinit var psx: File
    private lateinit var media: File
    private lateinit var pngCover: File
    private lateinit var writer: EsdeCoverWriter

    @Before
    fun setup() {
        roms = storage.newFolder("Emulation", "roms")
        psx = File(roms, "psx").apply { mkdirs() }
        media = File(storage.root, "ES-DE/downloaded_media")
        pngCover = File(storage.newFolder("cache"), "cover_1.png").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3))
        }
        prefs.value = UserPreferences(
            romStoragePath = roms.absolutePath,
            esdeCoversEnabled = true,
            esdeMediaPath = media.absolutePath
        )
        val preferences = mockk<UserPreferencesRepository>(relaxed = true)
        every { preferences.userPreferences } returns prefs

        coEvery { gameDao.getById(any()) } answers { games[firstArg()] }
        coEvery { gameDao.getGamesWithLocalPath() } answers { games.values.filter { it.localPath != null } }
        coEvery { resolver.romRootsForPlatform(any(), any()) } returns listOf(psx)
        coEvery { resolver.storageBase() } returns roms
        coEvery { coverArt.coverFileFor(any()) } returns pngCover

        writer = EsdeCoverWriter(gameDao, records, resolver, preferences, coverArt, extras)
    }

    private fun rom(vararg names: String): File =
        names.fold(psx) { dir, name -> File(dir, name) }.apply {
            parentFile?.mkdirs()
            writeText("rom")
        }

    private fun install(id: Long, launch: File, source: GameSource = GameSource.ROMM_SYNCED) {
        games[id] = GameEntity(
            id = id,
            platformId = 1,
            platformSlug = "psx",
            title = "Game $id",
            sortTitle = "game $id",
            localPath = launch.absolutePath,
            fileOrigin = FileOrigin.ROMM_DOWNLOAD,
            rommId = id,
            igdbId = null,
            source = source
        )
    }

    private fun covers(): File = File(media, "psx/covers")

    @Test
    fun `a downloaded rom gets its cover under the rom stem`() = runTest {
        install(1, rom("Crash Bandicoot (USA).chd"))

        val result = writer.writeForGame(1)

        val expected = File(covers(), "Crash Bandicoot (USA).png")
        assertEquals(EsdeCoverResult.Written(expected.absolutePath), result)
        assertTrue(expected.readBytes().contentEquals(pngCover.readBytes()))
        assertEquals(expected.absolutePath, records.getForGame(1)?.path)
    }

    @Test
    fun `a jpeg cover keeps its format`() = runTest {
        pngCover.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9))
        install(1, rom("Game.chd"))

        writer.writeForGame(1)

        assertTrue(File(covers(), "Game.jpg").isFile)
        assertFalse(File(covers(), "Game.png").exists())
    }

    @Test
    fun `an unknown image format is converted to png`() = runTest {
        pngCover.writeText("GIF89a not really")
        every { coverArt.writePng(any(), any()) } answers { secondArg<File>().writeText("png"); true }
        install(1, rom("Game.chd"))

        writer.writeForGame(1)

        assertEquals("png", File(covers(), "Game.png").readText())
    }

    @Test
    fun `a multi-disc m3u folder gets a cover named after the folder`() = runTest {
        val playlist = rom("Final Fantasy VII.m3u", "Final Fantasy VII.m3u")
        rom("Final Fantasy VII.m3u", "Final Fantasy VII (Disc 1).chd")
        install(1, playlist)

        writer.writeForGame(1)

        assertTrue(File(covers(), "Final Fantasy VII.m3u.png").isFile)
    }

    @Test
    fun `a rom in a game folder gets a cover in the matching media subfolder`() = runTest {
        install(1, rom("Tomba", "Tomba.cue"))

        writer.writeForGame(1)

        assertTrue(File(covers(), "Tomba/Tomba.png").isFile)
    }

    @Test
    fun `a cover argosy did not write is never overwritten`() = runTest {
        install(1, rom("Game.chd"))
        val scraped = File(covers(), "Game.png").apply { parentFile?.mkdirs(); writeText("scraped") }

        val result = writer.writeForGame(1)

        assertEquals(EsdeCoverResult.KeptExisting(scraped.path), result)
        assertEquals("scraped", scraped.readText())
        assertNull(records.getForGame(1))
    }

    @Test
    fun `a cover of another image type is also left alone`() = runTest {
        install(1, rom("Game.chd"))
        val scraped = File(covers(), "Game.jpg").apply { parentFile?.mkdirs(); writeText("scraped") }

        val result = writer.writeForGame(1)

        assertTrue(result is EsdeCoverResult.KeptExisting)
        assertFalse(File(covers(), "Game.png").exists())
        assertEquals("scraped", scraped.readText())
    }

    @Test
    fun `argosy's own cover is replaced on a later download`() = runTest {
        install(1, rom("Game.chd"))
        writer.writeForGame(1)
        pngCover.appendBytes(byteArrayOf(4, 5, 6))

        val result = writer.writeForGame(1)

        assertTrue(result is EsdeCoverResult.Written)
        assertEquals(pngCover.length(), File(covers(), "Game.png").length())
    }

    @Test
    fun `argosy's cover steps aside once a scraped one appears`() = runTest {
        install(1, rom("Game.chd"))
        writer.writeForGame(1)
        File(covers(), "Game.jpg").writeText("scraped")

        writer.writeForGame(1)

        assertFalse(File(covers(), "Game.png").exists())
        assertTrue(File(covers(), "Game.jpg").isFile)
        assertNull(records.getForGame(1))
    }

    @Test
    fun `uninstalling removes only the cover argosy wrote`() = runTest {
        install(1, rom("Game.chd"))
        writer.writeForGame(1)

        assertTrue(writer.removeForGame(1))

        assertFalse(File(covers(), "Game.png").exists())
        assertNull(records.getForGame(1))
    }

    @Test
    fun `a cover the user replaced is kept on uninstall`() = runTest {
        install(1, rom("Game.chd"))
        writer.writeForGame(1)
        val cover = File(covers(), "Game.png").apply { writeText("user art, different size") }

        assertFalse(writer.removeForGame(1))

        assertTrue(cover.isFile)
        assertNull(records.getForGame(1))
    }

    @Test
    fun `nothing is written while the setting is off`() = runTest {
        prefs.value = prefs.value.copy(esdeCoversEnabled = false)
        install(1, rom("Game.chd"))

        assertEquals(EsdeCoverResult.Disabled, writer.writeForGame(1))
        assertFalse(covers().exists())
    }

    @Test
    fun `the media folder defaults to es-de on the rom volume`() = runTest {
        prefs.value = UserPreferences(romStoragePath = "/storage/3837-3064/Emulation/roms", esdeCoversEnabled = true)

        assertEquals(File("/storage/3837-3064/ES-DE/downloaded_media"), writer.mediaDir())
    }

    @Test
    fun `a game with no cover writes nothing`() = runTest {
        coEvery { coverArt.coverFileFor(any()) } returns null
        install(1, rom("Game.chd"))

        assertEquals(EsdeCoverResult.NoCover, writer.writeForGame(1))
        assertNull(records.getForGame(1))
    }

    @Test
    fun `a game outside the rom folders is not placed`() = runTest {
        install(1, File(storage.newFolder("elsewhere"), "Game.chd").apply { writeText("rom") })

        assertEquals(EsdeCoverResult.NotPlaceable, writer.writeForGame(1))
    }

    @Test
    fun `backfill covers every installed rom and skips other sources`() = runTest {
        install(1, rom("One.chd"))
        install(2, rom("Two.chd"))
        install(3, rom("Steam.chd"), source = GameSource.STEAM)
        val progress = mutableListOf<Pair<Int, Int>>()

        val result = writer.writeAllInstalled { done, total -> progress += done to total }

        assertEquals(EsdeBackfillResult.Done(written = 2, keptExisting = 0, noCover = 0, notPlaceable = 0), result)
        assertEquals(listOf(1 to 2, 2 to 2), progress)
        assertFalse(File(covers(), "Steam.png").exists())
    }

    @Test
    fun `backfill with nothing installed says so`() = runTest {
        assertEquals(EsdeBackfillResult.NothingInstalled, writer.writeAllInstalled())
    }

    @Test
    fun `backfill drops covers of games no longer installed`() = runTest {
        install(1, rom("Gone.chd"))
        writer.writeForGame(1)
        games[1] = games.getValue(1).copy(localPath = null)

        writer.writeAllInstalled()

        assertFalse(File(covers(), "Gone.png").exists())
        assertNull(records.getForGame(1))
    }

    @Test
    fun `a failing screenshot or gamelist write leaves the cover written`() = runTest {
        coEvery { extras.place(any(), any(), any(), any()) } throws IllegalStateException("gamelist locked")
        install(1, rom("Crash.cue"))

        assertTrue(writer.writeForGame(1) is EsdeCoverResult.Written)
    }

    @Test
    fun `uninstall also removes the extras when Argosy wrote no cover`() = runTest {
        coEvery { extras.removeForGame(5) } returns true

        assertTrue(writer.removeForGame(5))
    }

    private class FakeEsdeCoverDao(private val games: Map<Long, GameEntity>) : EsdeCoverDao {
        private val rows = mutableMapOf<Long, EsdeCoverEntity>()

        override suspend fun upsert(entity: EsdeCoverEntity) {
            rows[entity.gameId] = entity
        }

        override suspend fun getForGame(gameId: Long): EsdeCoverEntity? = rows[gameId]

        override suspend fun getForUninstalledGames(): List<EsdeCoverEntity> =
            rows.values.filter { games[it.gameId]?.localPath == null }

        override suspend fun deleteForGame(gameId: Long) {
            rows.remove(gameId)
        }
    }
}
