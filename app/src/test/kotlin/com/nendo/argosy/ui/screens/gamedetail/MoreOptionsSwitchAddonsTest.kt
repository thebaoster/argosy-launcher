package com.nendo.argosy.ui.screens.gamedetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoreOptionsSwitchAddonsTest {

    private val installedSwitchBase = MoreOptionsContext(
        isRommGame = true,
        isDownloaded = true,
        platformSlug = "switch",
        isSwitchBase = true
    )

    @Test
    fun `an installed switch base game from romm offers the update and dlc pull once`() {
        val options = buildMoreOptions(installedSwitchBase)

        assertEquals(1, options.count { it == MoreOptionAction.GetSwitchAddons })
    }

    @Test
    fun `the pull is not offered before the game is installed, off romm, or for a non-base game`() {
        listOf(
            installedSwitchBase.copy(isDownloaded = false),
            installedSwitchBase.copy(isRommGame = false),
            installedSwitchBase.copy(isSwitchBase = false)
        ).forEach { ctx ->
            assertFalse(ctx.toString(), buildMoreOptions(ctx).contains(MoreOptionAction.GetSwitchAddons))
        }
    }

    @Test
    fun `the pull sits with the file actions above the destructive tail`() {
        val options = buildMoreOptions(installedSwitchBase)

        assertTrue(options.indexOf(MoreOptionAction.GetSwitchAddons) < options.indexOf(MoreOptionAction.Delete))
    }
}
