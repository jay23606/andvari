package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.snapshots.Snapshot
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An earlier password in an item's history, drawn and pressed at its Show and Copy: each asks first, the password is
 * drawn only after a yes, and a cancel or a lock while asking draws nothing.
 */
class HistoryAskDrawnTest {
    private val older = "pw-old1"
    private val newer = "pw-new1"
    private val showWords = UiText.ph(Placeholder.ITEM_REVEAL).shown()
    private val copyWords = UiText.ph(Placeholder.ITEM_COPY).shown()

    private class World(val api: FakeDesktopAppApi, val row: RestoreTestKit.Drawn)

    private fun world(): World {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(api.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seed(vault, ItemDoc(type = "login", name = "H", login = LoginData(username = "me", password = older, uris = listOf("https://h.example"))))
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(id, LoginInput("H", "me", newer, listOf("https://h.example"), "", "", false), null) })
        assertEquals(ActionResult.Ok, runBlocking { c.openItemHistory(id) })
        val h = assertNotNull(c.state.history, "the history is open")
        val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        return World(api, RestoreTestKit.Drawn { HistoryView(model, c, c.state, h) })
    }

    private fun World.lines(): List<String> {
        Snapshot.sendApplyNotifications()
        return row.lines()
    }

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    @Test
    fun anEarlierPasswordIsDrawnOnlyAfterAYes() {
        val w = world()
        try {
            assertFalse(w.lines().contains(older), "hidden before the ask")
            assertTrue(w.row.press(showWords), "Show takes the press")
            assertEquals(SecretUse.SHOW, w.asking().use)
            assertFalse(w.lines().contains(older), "hidden while asking")
            w.api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
            assertNull(w.api.snapshot.ask, "the yes ends the ask")
            assertTrue(w.lines().contains(older), "drawn after the yes: ${w.lines()}")
        } finally {
            w.row.close()
        }
    }

    @Test
    fun copyAsksFirstAndDrawsNothing() {
        val w = world()
        try {
            assertTrue(w.row.press(copyWords), "Copy takes the press")
            assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
            assertFalse(w.lines().contains(older), "a copy's ask draws nothing")
        } finally {
            w.row.close()
        }
    }

    @Test
    fun aCancelOrALockWhileAskingDrawsNothing() {
        val w = world()
        try {
            assertTrue(w.row.press(showWords))
            w.asking()
            w.api.cancelAsk()
            assertNull(w.api.snapshot.ask)
            assertFalse(w.lines().contains(older), "a cancel draws nothing")
        } finally {
            w.row.close()
        }
        val v = world()
        try {
            assertTrue(v.row.press(showWords))
            v.asking()
            v.api.lock()
            assertNull(v.api.snapshot.ask, "the lock ends the ask")
            assertFalse(v.lines().contains(older), "a lock draws nothing")
        } finally {
            v.row.close()
        }
    }
}
