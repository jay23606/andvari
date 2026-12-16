package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An item's Show and Copy, and the health check's Copy, open the value only through the ask: outside the grace a press
 * puts the ask on show and the value is shown or copied only after a yes; a cancel shows and copies nothing; inside the
 * grace a press passes with no ask. The presses here are the ones the drawn rows make.
 */
class AskBeforeShowOrCopyTest {
    private class World(val api: FakeAppApi, val itemId: String, val value: String)

    private fun world(): World {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(api.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seedLogin(vault, "Asked", "ana", "pw-a1", "https://asked.example")
        return World(api, id, assertNotNull(c.revealSecret(id, SecretField.PASSWORD)))
    }

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    /** A yes as the drawn dialog gives it: through the model, which moves a fingerprint ask to the master password first. */
    private fun World.yes() {
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        m.answerAsk(FakeScenes.PASSWORD.toCharArray())
    }

    @Test
    fun aShowOutsideTheGraceAsksAndShowsOnlyAfterAYes() {
        val w = world()
        val shown = mutableMapOf<SecretField, String>()
        showAsked(w.api, w.itemId, SecretField.PASSWORD, shown)
        assertEquals(SecretUse.SHOW, w.asking().use)
        assertEquals(w.itemId, w.asking().itemId)
        assertEquals(emptyMap(), shown, "nothing is shown before the yes")
        w.yes()
        assertNull(w.api.snapshot.ask)
        assertEquals(mapOf(SecretField.PASSWORD to w.value), shown)
    }

    @Test
    fun aCopyOutsideTheGraceAsksAndCopiesOnlyAfterAYes() {
        val w = world()
        val copied = mutableListOf<String>()
        copyAsked(w.api, w.itemId, SecretField.PASSWORD) { copied += it }
        assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
        assertEquals(emptyList(), copied, "nothing is copied before the yes")
        w.yes()
        assertEquals(listOf(w.value), copied)
    }

    @Test
    fun aCancelShowsAndCopiesNothing() {
        val w = world()
        val shown = mutableMapOf<SecretField, String>()
        val copied = mutableListOf<String>()
        showAsked(w.api, w.itemId, SecretField.PASSWORD, shown)
        w.api.cancelAsk()
        copyAsked(w.api, w.itemId, SecretField.PASSWORD) { copied += it }
        w.asking()
        w.api.cancelAsk()
        assertNull(w.api.snapshot.ask)
        assertEquals(emptyMap(), shown)
        assertEquals(emptyList(), copied)
    }

    @Test
    fun insideTheGraceShowAndCopyPassWithNoAsk() {
        val w = world()
        val shown = mutableMapOf<SecretField, String>()
        val copied = mutableListOf<String>()
        showAsked(w.api, w.itemId, SecretField.PASSWORD, shown)
        w.yes()
        shown.clear()
        showAsked(w.api, w.itemId, SecretField.PASSWORD, shown)
        assertNull(w.api.snapshot.ask, "no ask inside the grace")
        assertEquals(mapOf(SecretField.PASSWORD to w.value), shown)
        copyAsked(w.api, w.itemId, SecretField.PASSWORD) { copied += it }
        assertNull(w.api.snapshot.ask, "no ask inside the grace")
        assertEquals(listOf(w.value), copied)
    }

    @Test
    fun withoutTheAskNothingIsShownOrCopied() {
        val w = world()
        val shown = mutableMapOf<SecretField, String>()
        val copied = mutableListOf<String>()
        showAsked(null, w.itemId, SecretField.PASSWORD, shown)
        copyAsked(null, w.itemId, SecretField.PASSWORD) { copied += it }
        assertEquals(emptyMap(), shown)
        assertEquals(emptyList(), copied)
    }

    @Test
    fun theItemPageAndTheHealthCheckHandTheAsk() {
        val dir = "src/main/kotlin/io/silencelen/andvari/app/trust"
        val items = File("$dir/VaultItemsScreens.kt").readText()
        // The row's own eye and Copy are pressed where they are drawn (AskBeforeShowOrCopyDrawnTest); here, the item's page hands the row the ask.
        assertTrue("SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c, d, shown, clearSeconds, model.askAgain, ::copy)" in items)
        val health = File("$dir/VaultHealthScreens.kt").readText()
        assertTrue("copyAsked(model.askAgain, r.itemId, SecretField.PASSWORD)" in health, "the health check's Copy asks")
    }
}
