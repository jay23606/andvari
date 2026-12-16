package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An item's Show and Copy, drawn and pressed, open the value only through the ask: outside the grace a press puts the
 * ask on show and the value is drawn or copied only after a yes; a cancel draws and copies nothing; inside the grace a
 * press passes with no ask. The health check's Copy and the item view take the same road, and no screen of the desktop
 * opens a value any other way.
 */
class AskBeforeShowOrCopyDrawnTest {
    private class World(val api: FakeDesktopAppApi, val d: ItemDetail, val value: String)

    private fun world(): World {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(api.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seedLogin(vault, "Asked", "ana", "pw-a1", "https://asked.example")
        val d = assertNotNull(c.itemDetail(id))
        return World(api, d, assertNotNull(c.revealSecret(id, SecretField.PASSWORD)))
    }

    private val showName = eyeButtonName(shown = false, UiText.ph(Placeholder.ITEM_PASSWORD)).shown()
    private val hideName = eyeButtonName(shown = true, UiText.ph(Placeholder.ITEM_PASSWORD)).shown()
    private val copyWord = UiText.ph(Placeholder.ITEM_COPY).shown()

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    private fun World.yes() = api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())

    private fun RestoreTestKit.Drawn.drawnLines(): List<String> {
        Snapshot.sendApplyNotifications()
        return lines()
    }

    private fun World.row(copied: MutableList<String>): RestoreTestKit.Drawn {
        val shown = mutableStateMapOf<SecretField, String>()
        val c = assertNotNull(api.content)
        return RestoreTestKit.Drawn { SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c, d, shown, { copied += it }, api) }
    }

    @Test
    fun aShowOutsideTheGraceAsksAndDrawsTheValueOnlyAfterAYes() {
        val w = world()
        val row = w.row(mutableListOf())
        assertTrue(row.pressNamed(showName), "Show is drawn")
        assertEquals(SecretUse.SHOW, w.asking().use)
        assertEquals(w.d.itemId, w.asking().itemId)
        assertFalse(row.drawnLines().any { w.value in it }, "nothing is drawn before the yes")
        w.yes()
        assertNull(w.api.snapshot.ask, "the yes ends the ask")
        assertTrue(row.drawnLines().any { w.value in it }, "the value is drawn after the yes")
        row.close()
    }

    @Test
    fun aCopyOutsideTheGraceAsksAndCopiesOnlyAfterAYes() {
        val w = world()
        val copied = mutableListOf<String>()
        val row = w.row(copied)
        assertTrue(row.press(copyWord), "Copy is drawn")
        assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
        assertEquals(emptyList(), copied, "nothing is copied before the yes")
        w.yes()
        assertEquals(listOf(w.value), copied, "the value is copied once after the yes")
        assertFalse(row.drawnLines().any { w.value in it }, "a copy draws nothing")
        row.close()
    }

    @Test
    fun aCancelDrawsAndCopiesNothing() {
        val w = world()
        val copied = mutableListOf<String>()
        val row = w.row(copied)
        assertTrue(row.pressNamed(showName))
        w.asking()
        w.api.cancelAsk()
        assertTrue(row.press(copyWord))
        assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
        w.api.cancelAsk()
        assertNull(w.api.snapshot.ask)
        assertEquals(emptyList(), copied, "nothing is copied")
        assertFalse(row.drawnLines().any { w.value in it }, "nothing is drawn")
        row.close()
    }

    @Test
    fun insideTheGraceShowAndCopyPassWithNoAsk() {
        val w = world()
        val copied = mutableListOf<String>()
        val row = w.row(copied)
        assertTrue(row.pressNamed(showName))
        w.yes()
        assertTrue(row.drawnLines().any { w.value in it })
        assertTrue(row.pressNamed(hideName), "Hide is drawn while the value shows")
        assertFalse(row.drawnLines().any { w.value in it }, "Hide takes the value away")
        assertTrue(row.pressNamed(showName))
        assertNull(w.api.snapshot.ask, "no ask inside the grace")
        assertTrue(row.drawnLines().any { w.value in it }, "the value is drawn at once")
        assertTrue(row.press(copyWord))
        assertNull(w.api.snapshot.ask, "no ask inside the grace")
        assertEquals(listOf(w.value), copied, "copied at once")
        row.close()
    }

    @Test
    fun withoutTheAskNothingIsShownOrCopied() {
        val w = world()
        val copied = mutableListOf<String>()
        val shown = mutableStateMapOf<SecretField, String>()
        val c = assertNotNull(w.api.content)
        val row = RestoreTestKit.Drawn { SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c, w.d, shown, { copied += it }, null) }
        assertTrue(row.pressNamed(showName))
        assertTrue(row.press(copyWord))
        assertEquals(emptyList(), copied)
        assertFalse(row.drawnLines().any { w.value in it })
        row.close()
    }

    @Test
    fun aLockWhileAskingDrawsAndCopiesNothing() {
        val w = world()
        val copied = mutableListOf<String>()
        val shown = mutableStateMapOf<SecretField, String>()
        val c = assertNotNull(w.api.content)
        val row = RestoreTestKit.Drawn { SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c, w.d, shown, { copied += it }, w.api) }
        assertTrue(row.pressNamed(showName))
        w.asking()
        w.api.lock()
        assertNull(w.api.snapshot.ask, "the lock ends the ask")
        assertEquals(emptyMap(), shown.toMap(), "nothing is kept")
        assertFalse(row.drawnLines().any { w.value in it }, "nothing is drawn")
        row.close()

        val v = world()
        val again = v.row(copied)
        assertTrue(again.press(copyWord))
        v.asking()
        v.api.lock()
        assertNull(v.api.snapshot.ask, "the lock ends the ask")
        assertEquals(emptyList(), copied, "nothing is copied")
        again.close()
    }

    @Test
    fun aYesAfterTheRowLeftKeepsAndCopiesNothing() {
        val w = world()
        val copied = mutableListOf<String>()
        val shown = mutableStateMapOf<SecretField, String>()
        val onScreen = mutableStateOf(true)
        val c = assertNotNull(w.api.content)
        val row = RestoreTestKit.Drawn {
            if (onScreen.value) SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c, w.d, shown, { copied += it }, w.api)
        }
        assertTrue(row.pressNamed(showName))
        w.asking()
        onScreen.value = false
        row.drawnLines()
        w.yes()
        assertEquals(emptyMap(), shown.toMap(), "a row no longer on screen keeps nothing")
        row.close()

        val v = world()
        val back = mutableStateOf(true)
        val c2 = assertNotNull(v.api.content)
        val again = RestoreTestKit.Drawn {
            if (back.value) SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c2, v.d, mutableStateMapOf(), { copied += it }, v.api)
        }
        assertTrue(again.press(copyWord))
        v.asking()
        back.value = false
        again.drawnLines()
        v.yes()
        assertEquals(emptyList(), copied, "a row no longer on screen copies nothing")
        again.close()
    }

    @Test
    fun theHealthChecksCopyAndTheItemViewTakeTheAsk() {
        val dir = "src/main/kotlin/io/silencelen/andvari/desktop/trust"
        val health = File("$dir/VaultHealthScreens.kt").readText()
        assertTrue("copyAsked(model.askAgain, r.itemId, SecretField.PASSWORD)" in health, "the health check's Copy asks")
        val items = File("$dir/VaultItemsScreens.kt").readText()
        assertTrue("SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c, d, shown, ::copy, model.askAgain)" in items)
    }
}
