package com.nendo.argosy.data.local.migrations

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

class Migration238To239Test {

    private fun statements(): List<String> {
        val captured = mutableListOf<String>()
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        every { db.execSQL(any<String>()) } answers { captured += firstArg<String>() }
        Migration_238_239.migrate(db)
        return captured
    }

    @Test
    fun `creates the ES-DE media table and its game index`() {
        assertEquals(
            listOf(
                "CREATE TABLE IF NOT EXISTS `esde_media` (`path` TEXT NOT NULL, `gameId` INTEGER NOT NULL, " +
                    "`kind` TEXT NOT NULL, `sizeBytes` INTEGER, `writtenAt` INTEGER NOT NULL, PRIMARY KEY(`path`))",
                "CREATE INDEX IF NOT EXISTS `index_esde_media_gameId` ON `esde_media` (`gameId`)"
            ),
            statements()
        )
    }

    @Test
    fun `the migration is registered`() {
        assertEquals(Migration_238_239, MigrationRegistry.byKey(238, 239))
    }
}
