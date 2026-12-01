package com.nendo.argosy.data.local.migrations

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class TempSchema238CheckTest {
    @Test
    fun `generated schema matches the committed one`() {
        val roots = listOf(File("schemas"), File("app/schemas"))
        val generated = roots.map { File(it, "com.nendo.argosy.data.local.ALauncherDatabase/238.json") }
            .first { it.isFile }
        val expected = listOf(File("src/test/resources"), File("app/src/test/resources"))
            .map { File(it, "temp-schema-238.json") }
            .first { it.isFile }
        val generatedText = generated.readText().replace("\r\n", "\n").trimEnd()
        val expectedText = expected.readText().replace("\r\n", "\n").trimEnd()
        val hash = Regex("\"identityHash\": \"([0-9a-f]+)\"").find(generatedText)?.groupValues?.get(1)
        println("SCHEMA238_HASH $hash")
        val generatedLines = generatedText.lines()
        val expectedLines = expectedText.lines()
        val diffs = generatedLines.indices.filter { generatedLines[it] != expectedLines.getOrNull(it) }
        diffs.take(12).forEach {
            println("SCHEMA238_DIFF line ${it + 1}: generated=${generatedLines[it]} expected=${expectedLines.getOrNull(it)}")
        }
        println("SCHEMA238_LINES generated=${generatedLines.size} expected=${expectedLines.size}")
        assertEquals("SCHEMA238_HASH $hash", expectedLines.size, generatedLines.size)
        assertEquals("SCHEMA238_HASH $hash diffs=${diffs.take(12)}", emptyList<Int>(), diffs)
    }
}
