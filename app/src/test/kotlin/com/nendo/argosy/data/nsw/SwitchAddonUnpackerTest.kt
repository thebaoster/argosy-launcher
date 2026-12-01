package com.nendo.argosy.data.nsw

import com.nendo.argosy.data.local.dao.GameDao
import com.nendo.argosy.data.local.dao.GameFileDao
import com.nendo.argosy.data.local.entity.GameEntity
import com.nendo.argosy.data.local.entity.GameFileEntity
import com.nendo.argosy.data.model.GameSource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SwitchAddonUnpackerTest {

    @get:Rule
    val storage = TemporaryFolder()

    private val gameDao = mockk<GameDao>()
    private val gameFileDao = mockk<GameFileDao>(relaxed = true)
    private val decompressed = mutableListOf<File>()
    private var failDecompression = false
    private lateinit var extcontent: File
    private lateinit var unpacker: SwitchAddonUnpacker

    @Before
    fun setup() {
        extcontent = storage.newFolder("roms", "switch", "Punch-Out", "extcontent")
        coEvery { gameDao.getById(1L) } returns game(1L, "switch")
        coEvery { gameDao.getById(2L) } returns game(2L, "psx")
        unpacker = SwitchAddonUnpacker(gameDao, gameFileDao) { input ->
            if (failDecompression) throw IOException("bad container")
            decompressed += input
            val output = File(input.parentFile, input.nameWithoutExtension + if (input.extension == "xcz") ".xci" else ".nsp")
            output.writeText("unpacked")
            input.delete()
            output
        }
    }

    private fun game(id: Long, slug: String) = GameEntity(
        id = id,
        platformId = 1,
        platformSlug = slug,
        title = "Punch-Out!!",
        sortTitle = "punch-out",
        localPath = null,
        rommId = 10,
        igdbId = null,
        source = GameSource.ROMM_SYNCED
    )

    private fun addon(name: String): File = File(extcontent, name).apply { writeText("compressed") }

    @Test
    fun `a compressed switch update is unpacked and its stored path moves to the nsp`() = runTest {
        val update = addon("Punch-Out [01001530097F8800][v65536].nsz")

        val result = unpacker.unpack(1L, update.absolutePath)

        val expected = File(extcontent, "Punch-Out [01001530097F8800][v65536].nsp").absolutePath
        assertEquals(expected, result)
        coVerify { gameFileDao.updateLocalPathByOldPath(update.absolutePath, expected) }
    }

    @Test
    fun `an xcz add-on becomes an xci`() = runTest {
        val dlc = addon("Game [DLC] [0100000000001001][v0].xcz")

        assertEquals(File(extcontent, "Game [DLC] [0100000000001001][v0].xci").absolutePath, unpacker.unpack(1L, dlc.absolutePath))
    }

    @Test
    fun `an uncompressed add-on is left alone`() = runTest {
        val update = addon("Punch-Out [01001530097F8800][v65536].nsp")

        assertNull(unpacker.unpack(1L, update.absolutePath))
        assertEquals(emptyList<File>(), decompressed)
    }

    @Test
    fun `files of a game on another platform are left alone`() = runTest {
        val file = addon("Disc 2.nsz")

        assertNull(unpacker.unpack(2L, file.absolutePath))
        assertEquals(emptyList<File>(), decompressed)
    }

    @Test
    fun `a failed unpack keeps the compressed file and its path`() = runTest {
        failDecompression = true
        val update = addon("Punch-Out [01001530097F8800][v65536].nsz")

        assertNull(unpacker.unpack(1L, update.absolutePath))
        assertEquals(true, update.isFile)
        coVerify(exactly = 0) { gameFileDao.updateLocalPathByOldPath(any(), any()) }
    }

    @Test
    fun `a missing file is skipped`() = runTest {
        assertNull(unpacker.unpack(1L, File(extcontent, "gone.nsz").absolutePath))
    }

    @Test
    fun `unpacking a game's downloaded add-ons handles only its compressed ones`() = runTest {
        val compressed = addon("Punch-Out [01001530097F8800][v65536].nsz")
        val plain = addon("Punch-Out [DLC] [01001530097F9001][v0].nsp")
        coEvery { gameFileDao.getFilesForGame(1L) } returns listOf(
            fileRow(1, compressed.absolutePath),
            fileRow(2, plain.absolutePath),
            fileRow(3, null)
        )

        assertEquals(1, unpacker.unpackDownloaded(1L))
        assertEquals(listOf(compressed), decompressed)
    }

    private fun fileRow(id: Long, path: String?) = mockk<GameFileEntity>(relaxed = true).also {
        coEvery { it.id } returns id
        coEvery { it.localPath } returns path
    }
}
