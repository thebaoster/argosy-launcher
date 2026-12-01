package com.nendo.argosy.data.frontend

import com.nendo.argosy.data.local.dao.EsdeMediaDao
import com.nendo.argosy.data.local.entity.EsdeMediaEntity
import com.nendo.argosy.data.local.entity.GameEntity
import com.nendo.argosy.data.model.GameSource
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EsdeExtrasWriterTest {

    @get:Rule
    val storage = TemporaryFolder()

    private val dao = FakeEsdeMediaDao()
    private val coverArt = mockk<EsdeCoverArt>(relaxed = true)

    private lateinit var switch: File
    private lateinit var ps2: File
    private lateinit var media: File
    private lateinit var gamelists: File
    private lateinit var cover: File
    private lateinit var screenshot: File
    private lateinit var writer: EsdeExtrasWriter

    @Before
    fun setup() {
        val roms = storage.newFolder("Emulation", "roms")
        switch = File(roms, "switch").apply { mkdirs() }
        ps2 = File(roms, "ps2").apply { mkdirs() }
        media = File(storage.root, "ES-DE/downloaded_media").apply { mkdirs() }
        gamelists = File(storage.root, "ES-DE/gamelists").apply { mkdirs() }
        val cache = storage.newFolder("cache")
        cover = File(cache, "cover.png").apply { writeBytes(PNG + byteArrayOf(1, 2, 3)) }
        screenshot = File(cache, "shot.jpg").apply { writeBytes(JPEG + byteArrayOf(4, 5, 6, 7)) }
        coEvery { coverArt.coverFileFor(any()) } returns cover
        coEvery { coverArt.screenshotFileFor(any()) } returns screenshot
        writer = EsdeExtrasWriter(dao, coverArt)
    }

    private fun game(id: Long, launch: File, source: GameSource = GameSource.ROMM_SYNCED) = GameEntity(
        id = id,
        platformId = 1,
        platformSlug = launch.parentFile!!.name,
        title = "Pokémon Quest",
        sortTitle = "pokemon quest",
        localPath = launch.absolutePath,
        rommId = 3108,
        igdbId = null,
        source = source,
        description = "Cube adventure",
        rating = 65f,
        releaseYear = 2018,
        developer = "Game Freak",
        publisher = "Nintendo",
        genre = "Adventure",
        players = "1"
    )

    private fun file(parent: File, vararg names: String): File =
        names.fold(parent) { dir, name -> File(dir, name) }.apply {
            parentFile?.mkdirs()
            writeText("rom")
        }

    private fun switchGamelist() = File(gamelists, "switch/gamelist.xml")

    @Test
    fun `a switch game in its own folder gets folder art, a folder link and both gamelist entries`() = runTest {
        val launch = file(switch, "Pokémon Quest", "Pokémon Quest.nsp")
        file(switch, "Pokémon Quest", "extcontent", "Pokemon Quest [01005D100807A800][v65536].nsp")

        val result = writer.place(game(1, launch), media, switch, launch)

        assertEquals(EsdeExtrasResult(filesWritten = 3, gamelistAdded = 2), result)
        assertTrue(File(media, "switch/covers/Pokémon Quest.png").isFile)
        assertTrue(File(media, "switch/screenshots/Pokémon Quest.jpg").isFile)
        assertTrue(File(media, "switch/screenshots/Pokémon Quest/Pokémon Quest.jpg").isFile)
        assertEquals(
            setOf(
                EsdeGamelistKind.GAME to "./Pokémon Quest/Pokémon Quest.nsp",
                EsdeGamelistKind.FOLDER to "./Pokémon Quest"
            ),
            EsdeGamelistFile.listedPaths(switchGamelist())
        )
        val text = switchGamelist().readText()
        assertTrue(text.contains("<folderlink>Pokémon Quest.nsp</folderlink>"))
        assertTrue(text.contains("<rating>0.65</rating>"))
    }

    @Test
    fun `a single-file game gets a screenshot and a game entry only`() = runTest {
        val launch = file(ps2, "Shadow of the Colossus (USA).chd")

        val result = writer.place(game(2, launch), media, ps2, launch)

        assertEquals(EsdeExtrasResult(filesWritten = 1, gamelistAdded = 1), result)
        assertTrue(File(media, "ps2/screenshots/Shadow of the Colossus (USA).jpg").isFile)
        assertFalse(File(media, "ps2/covers").exists())
        assertEquals(
            setOf(EsdeGamelistKind.GAME to "./Shadow of the Colossus (USA).chd"),
            EsdeGamelistFile.listedPaths(File(gamelists, "ps2/gamelist.xml"))
        )
    }

    @Test
    fun `existing images and gamelist entries are kept`() = runTest {
        val launch = file(switch, "Pokémon Quest", "Pokémon Quest.nsp")
        val scrapedCover = File(media, "switch/covers/Pokémon Quest.jpg").apply {
            parentFile?.mkdirs()
            writeText("scraped")
        }
        EsdeGamelistFile.addMissing(
            switchGamelist(),
            listOf(EsdeGamelistEntry(EsdeGamelistKind.FOLDER, "./Pokémon Quest", EsdeGameInfo("Scraped"), "x.nsp"))
        )

        val result = writer.place(game(1, launch), media, switch, launch)

        assertEquals("scraped", scrapedCover.readText())
        assertFalse(File(media, "switch/covers/Pokémon Quest.png").exists())
        assertEquals(1, result.gamelistAdded)
        assertTrue(switchGamelist().readText().contains("<name>Scraped</name>"))
    }

    @Test
    fun `a local-only game in a folder gets no folder entry`() = runTest {
        val launch = file(switch, "My Dumps", "Game.nsp")

        writer.place(game(3, launch, GameSource.LOCAL_ONLY), media, switch, launch)

        assertEquals(
            setOf(EsdeGamelistKind.GAME to "./My Dumps/Game.nsp"),
            EsdeGamelistFile.listedPaths(switchGamelist())
        )
        assertFalse(File(media, "switch/covers/My Dumps.png").exists())
    }

    @Test
    fun `no gamelist is written when the media folder is not ES-DE's own`() = runTest {
        val custom = storage.newFolder("custom-media")
        val launch = file(ps2, "Game.chd")

        val result = writer.place(game(4, launch), custom, ps2, launch)

        assertEquals(0, result.gamelistAdded)
        assertFalse(File(gamelists, "ps2/gamelist.xml").exists())
    }

    @Test
    fun `uninstall removes what Argosy added and nothing else`() = runTest {
        val launch = file(switch, "Pokémon Quest", "Pokémon Quest.nsp")
        EsdeGamelistFile.addMissing(
            switchGamelist(),
            listOf(EsdeGamelistEntry(EsdeGamelistKind.GAME, "./Balatro/Balatro.nsp", EsdeGameInfo("Balatro")))
        )
        writer.place(game(1, launch), media, switch, launch)
        val edited = File(media, "switch/screenshots/Pokémon Quest.jpg").apply { appendText("edited by the user") }

        assertTrue(writer.removeForGame(1))

        assertFalse(File(media, "switch/covers/Pokémon Quest.png").exists())
        assertFalse(File(media, "switch/screenshots/Pokémon Quest/Pokémon Quest.jpg").exists())
        assertTrue(edited.isFile)
        assertEquals(
            setOf(EsdeGamelistKind.GAME to "./Balatro/Balatro.nsp"),
            EsdeGamelistFile.listedPaths(switchGamelist())
        )
        assertTrue(dao.getForGame(1).isEmpty())
    }

    @Test
    fun `removing a game Argosy added nothing for reports false`() = runTest {
        assertFalse(writer.removeForGame(99))
    }

    @Test
    fun `game metadata converts RomM ratings to ES-DE's scale`() {
        val launch = File(ps2, "Game.chd")
        assertEquals(0.65f, EsdeExtrasWriter.infoFor(game(1, launch)).rating!!, 0.0001f)
        assertEquals(0.8f, EsdeExtrasWriter.infoFor(game(1, launch).copy(rating = 0.8f)).rating!!, 0.0001f)
    }

    private class FakeEsdeMediaDao : EsdeMediaDao {
        val rows = mutableMapOf<String, EsdeMediaEntity>()
        val installed = mutableSetOf<Long>()

        override suspend fun upsert(entity: EsdeMediaEntity) {
            rows[entity.path] = entity
        }

        override suspend fun getForGame(gameId: Long) = rows.values.filter { it.gameId == gameId }

        override suspend fun getUninstalledGameIds() =
            rows.values.map { it.gameId }.distinct().filterNot { it in installed }

        override suspend fun delete(path: String) {
            rows.remove(path)
        }

        override suspend fun deleteForGame(gameId: Long) {
            rows.values.removeAll { it.gameId == gameId }
        }
    }

    private companion object {
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
    }
}
