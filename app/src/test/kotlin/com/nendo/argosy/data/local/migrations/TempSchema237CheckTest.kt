package com.nendo.argosy.data.local.migrations

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class TempSchema237CheckTest {
    @Test
    fun `generated schema matches the committed hash`() {
        val roots = listOf(File("schemas"), File("app/schemas"))
        val file = roots.map { File(it, "com.nendo.argosy.data.local.ALauncherDatabase/237.json") }.first { it.isFile }
        val text = file.readText()
        println("SCHEMA237_HASH " + Regex("\"identityHash\": \"([0-9a-f]+)\"").find(text)?.groupValues?.get(1))
        assertEquals(true, text.contains("\"identityHash\": \"846a16fa1c5a42de7ae6884aa3ec57e1\""))
    }
}
