package com.nendo.argosy.data.frontend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EsdeGamelistFileTest {

    @get:Rule
    val storage = TemporaryFolder()

    private val scraped = """
        <?xml version="1.0"?>
        <gameList>
        	<folder>
        		<path>./Balatro</path>
        		<name>Balatro</name>
        		<desc>The poker roguelike &amp; more.</desc>
        		<folderlink>Balatro [0100CD801CE5E000].nsp</folderlink>
        	</folder>
        	<game>
        		<path>./Balatro/Balatro [0100CD801CE5E000].nsp</path>
        		<name>Balatro</name>
        		<playcount>4</playcount>
        	</game>
        </gameList>
    """.trimIndent() + "\n"

    private val quest = EsdeGameInfo(
        name = "Pokémon Quest",
        description = "Cubes & Pokémon <3",
        rating = 0.65f,
        releaseYear = 2018,
        developer = "Game Freak",
        publisher = "Nintendo",
        genre = "Adventure",
        players = "1"
    )

    private fun gamelist(text: String? = scraped): File =
        File(storage.root, "ES-DE/gamelists/switch/gamelist.xml").apply {
            parentFile?.mkdirs()
            if (text != null) writeText(text)
        }

    private fun questEntries() = listOf(
        EsdeGamelistEntry(EsdeGamelistKind.GAME, "./Pokémon Quest/Pokémon Quest.nsp", quest),
        EsdeGamelistEntry(EsdeGamelistKind.FOLDER, "./Pokémon Quest", quest, folderLink = "Pokémon Quest.nsp")
    )

    @Test
    fun `adds missing game and folder entries with their metadata`() {
        val file = gamelist()

        val added = EsdeGamelistFile.addMissing(file, questEntries())

        assertEquals(listOf("./Pokémon Quest/Pokémon Quest.nsp", "./Pokémon Quest"), added)
        val text = file.readText()
        assertTrue(text.contains("<name>Pokémon Quest</name>"))
        assertTrue(text.contains("<desc>Cubes &amp; Pokémon &lt;3</desc>"))
        assertTrue(text.contains("<rating>0.65</rating>"))
        assertTrue(text.contains("<releasedate>20180101T000000</releasedate>"))
        assertTrue(text.contains("<folderlink>Pokémon Quest.nsp</folderlink>"))
        assertEquals(
            setOf(
                EsdeGamelistKind.FOLDER to "./Balatro",
                EsdeGamelistKind.GAME to "./Balatro/Balatro [0100CD801CE5E000].nsp",
                EsdeGamelistKind.GAME to "./Pokémon Quest/Pokémon Quest.nsp",
                EsdeGamelistKind.FOLDER to "./Pokémon Quest"
            ),
            EsdeGamelistFile.listedPaths(file)
        )
    }

    @Test
    fun `keeps every existing node and its contents`() {
        val file = gamelist()

        EsdeGamelistFile.addMissing(file, questEntries())

        val text = file.readText()
        assertTrue(text.contains("<desc>The poker roguelike &amp; more.</desc>"))
        assertTrue(text.contains("<playcount>4</playcount>"))
        assertTrue(text.contains("<folderlink>Balatro [0100CD801CE5E000].nsp</folderlink>"))
        assertTrue(text.trimEnd().endsWith("</gameList>"))
    }

    @Test
    fun `never adds an entry that is already listed, in any path form`() {
        val file = gamelist()
        val before = file.readText()

        val added = EsdeGamelistFile.addMissing(
            file,
            listOf(
                EsdeGamelistEntry(EsdeGamelistKind.FOLDER, "Balatro", quest, folderLink = "x.nsp"),
                EsdeGamelistEntry(EsdeGamelistKind.GAME, ".\\Balatro\\Balatro [0100CD801CE5E000].nsp", quest)
            )
        )

        assertTrue(added.isEmpty())
        assertEquals(before, file.readText())
    }

    @Test
    fun `a game and a folder with the same path are different entries`() {
        val file = gamelist()

        val added = EsdeGamelistFile.addMissing(
            file,
            listOf(EsdeGamelistEntry(EsdeGamelistKind.GAME, "./Balatro", quest))
        )

        assertEquals(listOf("./Balatro"), added)
    }

    @Test
    fun `creates the gamelist when the system has none yet`() {
        val file = gamelist(text = null)
        assertFalse(file.exists())

        EsdeGamelistFile.addMissing(file, questEntries())

        assertTrue(file.readText().startsWith("<?xml"))
        assertEquals(2, EsdeGamelistFile.listedPaths(file).size)
    }

    @Test
    fun `leaves out empty metadata fields and the folder link of a game`() {
        val file = gamelist(text = null)

        EsdeGamelistFile.addMissing(
            file,
            listOf(EsdeGamelistEntry(EsdeGamelistKind.GAME, "./Tetris.gb", EsdeGameInfo("Tetris"), folderLink = "x"))
        )

        val text = file.readText()
        assertTrue(text.contains("<name>Tetris</name>"))
        assertFalse(text.contains("<desc>"))
        assertFalse(text.contains("<rating>"))
        assertFalse(text.contains("<folderlink>"))
    }

    @Test
    fun `removes only the named entries`() {
        val file = gamelist()
        EsdeGamelistFile.addMissing(file, questEntries())

        val removed = EsdeGamelistFile.remove(file, listOf("./Pokémon Quest", "./Pokémon Quest/Pokémon Quest.nsp"))

        assertEquals(2, removed)
        assertEquals(
            setOf(
                EsdeGamelistKind.FOLDER to "./Balatro",
                EsdeGamelistKind.GAME to "./Balatro/Balatro [0100CD801CE5E000].nsp"
            ),
            EsdeGamelistFile.listedPaths(file)
        )
        assertTrue(file.readText().contains("<playcount>4</playcount>"))
    }

    @Test
    fun `keeps ES-DE's alternative emulator block beside the game list`() {
        val file = gamelist(
            """
            <?xml version="1.0"?>
            <alternativeEmulator>
            	<label>ARMSX2 (Standalone)</label>
            </alternativeEmulator>
            <gameList>
            	<game>
            		<path>./Midnight Club 3 - DUB Edition Remix (Europe).iso</path>
            		<name>Midnight Club 3: DUB Edition Remix</name>
            	</game>
            </gameList>
            """.trimIndent() + "\n"
        )

        val added = EsdeGamelistFile.addMissing(
            file,
            listOf(EsdeGamelistEntry(EsdeGamelistKind.GAME, "./Shadow of the Colossus (USA).chd", quest))
        )

        assertEquals(listOf("./Shadow of the Colossus (USA).chd"), added)
        val text = file.readText()
        assertTrue(text.startsWith("<?xml version=\"1.0\"?>\n<alternativeEmulator>\n\t<label>ARMSX2 (Standalone)</label>"))
        assertTrue(text.contains("<name>Midnight Club 3: DUB Edition Remix</name>"))
        assertFalse(text.contains("argosy-esde-gamelist"))
        assertEquals(1, Regex("<gameList>").findAll(text).count())
        assertEquals(
            setOf(
                EsdeGamelistKind.GAME to "./Midnight Club 3 - DUB Edition Remix (Europe).iso",
                EsdeGamelistKind.GAME to "./Shadow of the Colossus (USA).chd"
            ),
            EsdeGamelistFile.listedPaths(file)
        )

        assertEquals(1, EsdeGamelistFile.remove(file, listOf("./Shadow of the Colossus (USA).chd")))
        assertTrue(file.readText().contains("<label>ARMSX2 (Standalone)</label>"))
    }

    @Test
    fun `adds a game list to a file that only has an alternative emulator block`() {
        val file = gamelist("<?xml version=\"1.0\"?>\n<alternativeEmulator>\n\t<label>PPSSPP</label>\n</alternativeEmulator>\n")

        EsdeGamelistFile.addMissing(file, questEntries())

        val text = file.readText()
        assertTrue(text.contains("<label>PPSSPP</label>"))
        assertEquals(2, EsdeGamelistFile.listedPaths(file).size)
    }

    @Test
    fun `a gamelist with windows line breaks keeps them`() {
        val original = scraped.replace("\n", "\r\n")
        val file = gamelist(original)

        EsdeGamelistFile.addMissing(file, questEntries())
        val text = file.readText()
        assertFalse(Regex("(?<!\r)\n").containsMatchIn(text))

        EsdeGamelistFile.remove(file, listOf("./Pokémon Quest", "./Pokémon Quest/Pokémon Quest.nsp"))
        assertEquals(original, file.readText())
    }

    @Test
    fun `adding then removing an entry leaves the file byte for byte as it was`() {
        val file = gamelist()

        EsdeGamelistFile.addMissing(file, questEntries())
        EsdeGamelistFile.remove(file, listOf("./Pokémon Quest", "./Pokémon Quest/Pokémon Quest.nsp"))

        assertEquals(scraped, file.readText())
    }

    @Test
    fun `removing from a missing gamelist does nothing`() {
        assertEquals(0, EsdeGamelistFile.remove(gamelist(text = null), listOf("./Game.nsp")))
    }

    @Test
    fun `ratings are clamped to ES-DE's 0 to 1 range`() {
        assertEquals("1.00", EsdeGamelistFile.ratingText(3f))
        assertEquals("0.00", EsdeGamelistFile.ratingText(-1f))
        assertEquals("0.70", EsdeGamelistFile.ratingText(0.7f))
    }
}
