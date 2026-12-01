package com.nendo.argosy.data.nsw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwitchTitleFamilyTest {

    private val scarlet = 0x0100A3D008C5C000UL

    private var nextId = 1L

    private fun file(name: String, size: Long = 1_000L, romId: Long = nextId) = SwitchAddonCandidate(
        romId = romId,
        fileId = nextId++,
        fileName = name,
        filePath = "switch",
        sizeBytes = size
    )

    @Test
    fun `parses the bracketed title id and version case-insensitively`() {
        assertEquals(scarlet, SwitchTitleFamily.titleIdOf("Pokemon Scarlet [0100A3D008C5C000][v0].nsp"))
        assertEquals(scarlet, SwitchTitleFamily.titleIdOf("pokemon scarlet [0100a3d008c5c000][v0].nsp"))
        assertEquals(786432L, SwitchTitleFamily.versionOf("Pokemon Scarlet [0100A3D008C5C800][v786432].nsp"))
        assertEquals(65536L, SwitchTitleFamily.versionOf("Game [0100AAAA0000A800][V65536].nsz"))
        assertEquals(0L, SwitchTitleFamily.versionOf("Game [0100AAAA0000A800].nsp"))
        assertNull(SwitchTitleFamily.titleIdOf("Super Mario Odyssey (USA).xci"))
        assertNull(SwitchTitleFamily.titleIdOf("Game [0100A3D008C5C00].nsp"))
    }

    @Test
    fun `base update and dlc id math`() {
        val update = 0x0100A3D008C5C800UL
        val dlc = 0x0100A3D008C5D001UL
        assertTrue(SwitchTitleFamily.isBaseId(scarlet))
        assertFalse(SwitchTitleFamily.isBaseId(update))
        assertFalse(SwitchTitleFamily.isBaseId(dlc))
        assertTrue(SwitchTitleFamily.isUpdateOf(scarlet, update))
        assertFalse(SwitchTitleFamily.isUpdateOf(scarlet, dlc))
        assertTrue(SwitchTitleFamily.isDlcOf(scarlet, dlc))
        assertTrue(SwitchTitleFamily.isDlcOf(scarlet, 0x0100A3D008C5DFFFUL))
        assertFalse(SwitchTitleFamily.isDlcOf(scarlet, update))
        assertFalse(SwitchTitleFamily.isDlcOf(scarlet, 0x0100A3D008C5E001UL))
        assertFalse(SwitchTitleFamily.isDlcOf(scarlet, 0x0100A3D008C4D001UL))
        assertEquals("0100A3D008C5", SwitchTitleFamily.searchPrefix(scarlet))
        assertEquals("0100A3D008C5C000", SwitchTitleFamily.format(scarlet))
    }

    @Test
    fun `base id comes only from a base file name`() {
        assertEquals(scarlet, SwitchTitleFamily.baseIdOf("Pokemon Scarlet [0100A3D008C5C000][v0].nsp"))
        assertNull(SwitchTitleFamily.baseIdOf("Pokemon Scarlet [0100A3D008C5C800][v786432].nsp"))
        assertNull(SwitchTitleFamily.baseIdOf("Pokemon Scarlet [DLC] [0100A3D008C5D001][v0].nsp"))
        assertNull(SwitchTitleFamily.baseIdOf("Pokemon Scarlet.nsp"))
        assertNull(SwitchTitleFamily.baseIdOf(null))
    }

    @Test
    fun `selects the newest update and every dlc of the family`() {
        val old = file("Pokemon Scarlet [0100A3D008C5C800][v65536].nsp")
        val newest = file("Pokemon Scarlet [0100A3D008C5C800][v786432].nsp")
        val dlc = file("Pokemon Scarlet [DLC The Indigo Disk, The Teal Mask + New Uniform Set] [0100A3D008C5D001][v0].nsp")
        val base = file("Pokemon Scarlet [0100A3D008C5C000][v0].nsp")
        val other = file("Pokemon Violet [01008F6008C5E000][v0].nsp")
        val otherUpdate = file("Pokemon Violet [01008F6008C5E800][v786432].nsp")

        val family = SwitchTitleFamily.select(scarlet, listOf(old, base, dlc, newest, other, otherUpdate))

        assertEquals(newest, family.update)
        assertEquals(listOf(dlc), family.dlc)
        assertEquals(listOf(newest, dlc), family.files)
    }

    @Test
    fun `a same-version update tie prefers nsz then the shortest name`() {
        val nsp = file("Game [0100AAAA0000A800][v131072].nsp")
        val xci = file("Game [0100AAAA0000A800][v131072].xci")
        val nszCopy = file("Game [0100AAAA0000A800][v131072] - Copy.nsz")
        val nsz = file("Game [0100AAAA0000A800][v131072].nsz")
        val nszSized = file("Game [0100AAAA0000A800][v131072] (0.10 GB).nsz")

        val family = SwitchTitleFamily.select(0x0100AAAA0000A000UL, listOf(nsp, nszCopy, xci, nszSized, nsz))

        assertEquals(nsz, family.update)
    }

    @Test
    fun `a newer version beats a preferred extension`() {
        val oldNsz = file("Game [0100AAAA0000A800][v65536].nsz")
        val newNsp = file("Game [0100AAAA0000A800][v131072] (0.10 GB).nsp")

        assertEquals(newNsp, SwitchTitleFamily.select(0x0100AAAA0000A000UL, listOf(oldNsz, newNsp)).update)
    }

    @Test
    fun `keeps every dlc file sharing one title id and drops only exact duplicates`() {
        val base = 0x0100B7D0122E2000UL
        val dlcs = (1..7).map { file("Trinity Trigger [DLC Pack $it] [0100B7D0122E3001][v0].nsp", size = it * 100L) }
        val duplicate = file("Trinity Trigger [DLC Pack 1] [0100B7D0122E3001][v0].nsp", size = 100L)
        val copy = file("Trinity Trigger [DLC Pack 1] [0100B7D0122E3001][v0] - Copy.nsp", size = 100L)

        val family = SwitchTitleFamily.select(base, dlcs + duplicate + copy)

        assertNull(family.update)
        assertEquals(8, family.dlc.size)
        assertTrue(family.dlc.containsAll(dlcs))
        assertTrue(copy in family.dlc)
        assertFalse(duplicate in family.dlc)
    }

    @Test
    fun `lowercase hex names belong to the family`() {
        val update = file("game [0100aaaa0000a800][v65536].nsp")
        val dlc = file("game [0100aaaa0000b00f][v0].nsz")

        val family = SwitchTitleFamily.select(0x0100AAAA0000A000UL, listOf(update, dlc))

        assertEquals(update, family.update)
        assertEquals(listOf(dlc), family.dlc)
    }

    @Test
    fun `files that are not switch content are ignored`() {
        val readme = file("Game [0100AAAA0000A800][v65536].txt")
        val zip = file("Game [0100AAAA0000B001][v0].zip")

        val family = SwitchTitleFamily.select(0x0100AAAA0000A000UL, listOf(readme, zip))

        assertNull(family.update)
        assertTrue(family.dlc.isEmpty())
    }

    @Test
    fun `the same file listed twice is chosen once`() {
        val update = file("Game [0100AAAA0000A800][v65536].nsp")

        val family = SwitchTitleFamily.select(0x0100AAAA0000A000UL, listOf(update, update))

        assertEquals(update, family.update)
        assertEquals(listOf(update), family.files)
    }

    @Test
    fun `library add-ons are the update and dlc entries whose base is on the same platform`() {
        val entries = listOf(
            SwitchLibraryEntry(1, 10, "Pokemon Scarlet [0100A3D008C5C000][v0].nsp"),
            SwitchLibraryEntry(2, 10, "Pokemon Scarlet [0100A3D008C5C800][v786432].nsp"),
            SwitchLibraryEntry(3, 10, "Pokemon Scarlet [DLC] [0100A3D008C5D001][v0].nsp"),
            SwitchLibraryEntry(4, 10, "Orphan DLC [0100BBBB0000B001][v0].nsp"),
            SwitchLibraryEntry(5, 10, "Orphan Update [0100CCCC0000C800][v65536].nsp"),
            SwitchLibraryEntry(6, 20, "Pokemon Scarlet [0100A3D008C5C800][v786432].nsp"),
            SwitchLibraryEntry(7, 10, "Next Game [0100A3D008C5E000][v0].nsp"),
            SwitchLibraryEntry(8, 10, "Super Mario Odyssey (USA).xci")
        )

        assertEquals(setOf(2L, 3L), SwitchTitleFamily.addonGameIds(entries))
    }

    @Test
    fun `a base entry is never an add-on even when it sits in another base's dlc range`() {
        val entries = listOf(
            SwitchLibraryEntry(1, 10, "Game [0100AAAA0000A000][v0].nsp"),
            SwitchLibraryEntry(2, 10, "Odd Base [0100AAAA0000B000][v0].nsp")
        )

        assertTrue(SwitchTitleFamily.addonGameIds(entries).isEmpty())
    }
}
