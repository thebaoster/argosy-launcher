package com.nendo.argosy.data.frontend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EsdeMediaLayoutTest {

    @get:Rule
    val storage = TemporaryFolder()

    private lateinit var psx: File
    private lateinit var media: File

    @Before
    fun setup() {
        psx = storage.newFolder("roms", "psx")
        media = storage.newFolder("ES-DE", "downloaded_media")
    }

    private fun file(parent: File, vararg names: String): File =
        names.fold(parent) { dir, name -> File(dir, name) }.apply {
            parentFile?.mkdirs()
            writeText("rom")
        }

    @Test
    fun `a rom file in the system folder is named after its stem`() {
        val rom = file(psx, "Crash Bandicoot (USA).chd")

        assertEquals(
            EsdeEntry("psx", emptyList(), "Crash Bandicoot (USA)"),
            EsdeMediaLayout.entryFor(psx, rom)
        )
    }

    @Test
    fun `only the last extension is dropped`() {
        val rom = file(psx, "Game.v1.1.chd")

        assertEquals("Game.v1.1", EsdeMediaLayout.entryFor(psx, rom)?.mediaName)
    }

    @Test
    fun `a multi-disc m3u folder is one entry named with its extension`() {
        val playlist = file(psx, "Final Fantasy VII.m3u", "Final Fantasy VII.m3u")
        file(psx, "Final Fantasy VII.m3u", "Final Fantasy VII (Disc 1).chd")

        val entry = EsdeMediaLayout.entryFor(psx, playlist)

        assertEquals(EsdeEntry("psx", emptyList(), "Final Fantasy VII.m3u"), entry)
        assertEquals(
            File(media, "psx/covers/Final Fantasy VII.m3u.png"),
            EsdeMediaLayout.coverFile(media, entry!!, EsdeCoverFormat.PNG)
        )
    }

    @Test
    fun `a disc inside an m3u folder still resolves to the folder entry`() {
        file(psx, "Final Fantasy VII.m3u", "Final Fantasy VII.m3u")
        val disc = file(psx, "Final Fantasy VII.m3u", "Final Fantasy VII (Disc 2).chd")

        assertEquals("Final Fantasy VII.m3u", EsdeMediaLayout.entryFor(psx, disc)?.mediaName)
    }

    @Test
    fun `a folder named after the file inside it is one entry`() {
        val dreamcast = storage.newFolder("roms", "dreamcast")
        val cue = file(dreamcast, "Jet Grind Radio.cue", "Jet Grind Radio.cue")
        file(dreamcast, "Jet Grind Radio.cue", "Jet Grind Radio (Track 1).bin")

        assertEquals(
            EsdeEntry("dreamcast", emptyList(), "Jet Grind Radio.cue"),
            EsdeMediaLayout.entryFor(dreamcast, cue)
        )
    }

    @Test
    fun `a rom inside a plain game folder keeps the folder as a media subfolder`() {
        val rom = file(psx, "Multidisk", "Last Ninja 2", "Last Ninja 2.m3u")

        val entry = EsdeMediaLayout.entryFor(psx, rom)!!

        assertEquals(EsdeEntry("psx", listOf("Multidisk", "Last Ninja 2"), "Last Ninja 2"), entry)
        assertEquals(
            File(media, "psx/covers/Multidisk/Last Ninja 2/Last Ninja 2.jpg"),
            EsdeMediaLayout.coverFile(media, entry, EsdeCoverFormat.JPEG)
        )
    }

    @Test
    fun `a folder game keeps its full folder name`() {
        val ps3 = storage.newFolder("roms", "ps3")
        val game = File(ps3, "Gran Turismo 5.ps3").apply { mkdirs() }

        assertEquals("Gran Turismo 5.ps3", EsdeMediaLayout.entryFor(ps3, game)?.mediaName)
    }

    @Test
    fun `a path outside the system folder has no entry`() {
        val elsewhere = file(storage.root, "Downloads", "Game.chd")

        assertNull(EsdeMediaLayout.entryFor(psx, elsewhere))
        assertNull(EsdeMediaLayout.entryFor(psx, psx))
    }

    @Test
    fun `existing covers match any image extension in any case`() {
        val entry = EsdeEntry("psx", emptyList(), "Game")
        val covers = File(media, "psx/covers").apply { mkdirs() }
        File(covers, "Game.JPG").writeText("x")
        File(covers, "Game (Japan).png").writeText("x")
        File(covers, "Game.txt").writeText("x")

        assertEquals(listOf("Game.JPG"), EsdeMediaLayout.existingCovers(media, entry).map { it.name })
    }

    @Test
    fun `the default media folder sits on the rom root volume`() {
        assertEquals(
            "/storage/3837-3064/ES-DE/downloaded_media",
            EsdeMediaLayout.defaultMediaDir("/storage/3837-3064/Emulation/roms")
        )
        assertEquals(
            "/storage/emulated/0/ES-DE/downloaded_media",
            EsdeMediaLayout.defaultMediaDir("/storage/emulated/0/ROMs/")
        )
        assertNull(EsdeMediaLayout.defaultMediaDir("/data/user/0/com.nendo.argosy/files"))
        assertNull(EsdeMediaLayout.defaultMediaDir("/storage/emulated"))
        assertNull(EsdeMediaLayout.defaultMediaDir(null))
    }

    @Test
    fun `image formats are read from the file header`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val webp = "RIFF".toByteArray() + byteArrayOf(0, 0, 0, 0) + "WEBP".toByteArray()

        assertEquals(EsdeCoverFormat.PNG, EsdeMediaLayout.formatOf(png))
        assertEquals(EsdeCoverFormat.JPEG, EsdeMediaLayout.formatOf(jpeg))
        assertEquals(EsdeCoverFormat.WEBP, EsdeMediaLayout.formatOf(webp))
        assertNull(EsdeMediaLayout.formatOf("GIF89a".toByteArray()))
    }
}
