package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.snapshots.Snapshot
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The one-time code row of the item view, drawn over the fake with a fixed clock: hidden until asked for. Show and Copy
 * ask for the current code (never the stored key); the code is drawn or copied only after a yes, and a cancel or a lock
 * gives nothing.
 */
class TotpRowDrawnTest {
    private val rfcKey = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    private val copyWords = UiText.ph(Placeholder.ITEM_COPY).shown()
    private val showWords = UiText.ph(Placeholder.ITEM_REVEAL).shown()
    private val labelWords = UiText.ph(Placeholder.ITEM_CODE).shown()

    private class World(val api: FakeDesktopAppApi, val c: FakeVaultContent, val id: String)

    private fun world(totp: String): World {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(api.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seed(vault, ItemDoc(type = "login", name = "T", login = LoginData(password = "pw", totp = totp)))
        c.nowMs = 1_111_111_111_000
        return World(api, c, id)
    }

    private fun World.draw(copied: MutableList<String>) = RestoreTestKit.Drawn { OneTimeCodeRow(c, id, api) { copied += it } }

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    private fun World.yes() = api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())

    private fun RestoreTestKit.Drawn.drawnLines(): List<String> {
        Snapshot.sendApplyNotifications()
        return lines()
    }

    @Test
    fun theCodeIsHiddenUntilShowIsAnsweredYes() {
        val w = world("otpauth://totp/x?secret=$rfcKey")
        val row = w.draw(ArrayList())
        try {
            val before = row.drawnLines()
            assertTrue(before.contains(labelWords), before.toString())
            assertTrue(before.contains(MASK), "the stand-in is drawn: $before")
            assertFalse(before.contains("050 471"), "no code before the ask: $before")
            assertTrue(row.press(showWords), "Show takes the press")
            assertEquals(SecretUse.SHOW, w.asking().use)
            assertFalse(row.drawnLines().contains("050 471"), "no code while asking")
            w.yes()
            val after = row.drawnLines()
            assertTrue(after.contains("050 471"), "the six digits in two groups after the yes: $after")
            assertTrue(after.contains("29s"), "the seconds left: $after")
            assertFalse(after.contains(TOTP_URI_UNREADABLE), "a working key draws no repair line: $after")
        } finally {
            row.close()
        }
    }

    @Test
    fun copyAsksAndHandsOverTheDigitsWithNoSpacesOnlyAfterAYes() {
        val w = world("otpauth://totp/x?secret=$rfcKey&digits=8")
        val code = assertNotNull(w.c.oneTimeCode(w.id)).code
        val copied = ArrayList<String>()
        val row = w.draw(copied)
        try {
            assertTrue(row.press(copyWords), "Copy takes the press")
            assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
            assertTrue(copied.isEmpty(), "nothing is copied before the yes")
            w.yes()
            assertEquals(listOf(code), copied)
            assertTrue(code.length == 8 && code.all { it.isDigit() }, code)
        } finally {
            row.close()
        }
    }

    @Test
    fun aCancelOrALockWhileAskingGivesNothing() {
        val w = world("otpauth://totp/x?secret=$rfcKey")
        val copied = ArrayList<String>()
        val row = w.draw(copied)
        try {
            assertTrue(row.press(showWords))
            w.api.cancelAsk()
            assertNull(w.api.snapshot.ask)
            assertFalse(row.drawnLines().contains("050 471"), "a cancel draws nothing")
            assertTrue(row.press(copyWords))
            w.asking()
            w.api.lock()
            assertTrue(copied.isEmpty(), "a lock while asking copies nothing")
            assertFalse(row.drawnLines().contains("050 471"), "a lock while asking draws nothing")
        } finally {
            row.close()
        }
    }

    @Test
    fun whereTheKeyCannotBeReadTheRepairLineComesOnlyAfterAYes() {
        val w = world("otpauth://totp/x?secret=")
        assertNull(w.c.oneTimeCode(w.id))
        val copied = ArrayList<String>()
        val row = w.draw(copied)
        try {
            val before = row.drawnLines()
            assertTrue(before.contains(MASK), "before the ask: the stand-in, as for any key: $before")
            assertFalse(before.contains(TOTP_URI_UNREADABLE), "nothing is said of the key before the ask: $before")
            assertTrue(row.press(showWords))
            w.asking()
            assertFalse(row.drawnLines().contains(TOTP_URI_UNREADABLE), "nothing is said of the key while asking")
            w.yes()
            val lines = row.drawnLines()
            assertTrue(lines.contains(TOTP_URI_UNREADABLE), "after the yes the key is said to need a repair: $lines")
            assertFalse(lines.contains(MASK), "no stand-in for a code that cannot be made: $lines")
            assertFalse(lines.contains(copyWords), "no Copy after the yes: $lines")
            assertFalse(row.press(copyWords))
            assertTrue(lines.none { l -> l.endsWith("s") && l.dropLast(1).all { it.isDigit() } }, "no seconds: $lines")
            assertTrue(copied.isEmpty())
        } finally {
            row.close()
        }
    }

    @Test
    fun whereTheKeyCannotBeReadACancelSaysNothing() {
        val w = world("otpauth://totp/x?secret=")
        val row = w.draw(ArrayList())
        try {
            assertTrue(row.press(copyWords))
            w.asking()
            w.api.cancelAsk()
            val lines = row.drawnLines()
            assertFalse(lines.contains(TOTP_URI_UNREADABLE), "a cancel is not an answer: $lines")
            assertTrue(lines.contains(MASK), "still the stand-in: $lines")
        } finally {
            row.close()
        }
    }
}
