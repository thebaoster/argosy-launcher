package com.nendo.argosy.data.local.migrations

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

class Migration237To238Test {

    private fun statements(): List<String> {
        val captured = mutableListOf<String>()
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        every { db.execSQL(any<String>()) } answers { captured += firstArg<String>() }
        Migration_237_238.migrate(db)
        return captured
    }

    @Test
    fun `adds the switch add-on flag to games, off for every existing row`() {
        assertEquals(
            "ALTER TABLE `games` ADD COLUMN `isSwitchAddon` INTEGER NOT NULL DEFAULT 0",
            statements().single()
        )
    }

    @Test
    fun `the migration is registered`() {
        assertEquals(Migration_237_238, MigrationRegistry.byKey(237, 238))
    }
}
