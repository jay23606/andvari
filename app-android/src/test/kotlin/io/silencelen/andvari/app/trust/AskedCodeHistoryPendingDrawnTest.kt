package io.silencelen.andvari.app.trust

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The one-time code row, an earlier password in the history and a caught login's password, drawn and pressed at their
 * real controls: outside the grace a press puts the ask on show, and the value is drawn or copied only after a yes; a
 * cancel or a lock while asking draws and copies nothing. A key that makes no code says so only after a yes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class AskedCodeHistoryPendingDrawnTest {
    /** The module's unit tests carry no compiled resources: a lookup a control makes answers an empty text here. */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
        }

        override fun getResources(): Resources = words
    }

    private val rfcKey = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    private val older = "pw-old1"
    private val newer = "pw-new1"
    private val caught = "pw-cau1"
    private val codeShown = "050 471"

    private val showName = UiText.ph(Placeholder.ITEM_REVEAL).shown()
    private val showWord = UiText.ph(Placeholder.ITEM_REVEAL).shown()
    private val copyWord = UiText.ph(Placeholder.ITEM_COPY).shown()
    private val pendingShowWord = UiText.ph(Placeholder.PENDING_SAVE_SHOW).shown()
    private val codeHidden = UiText.ph(Placeholder.ITEM_HIDDEN_SPOKEN, UiText.ph(Placeholder.ITEM_CODE).shown()).shown()

    private class World(val api: FakeAppApi, val c: FakeVaultContent, val id: String) {
        val copied = mutableListOf<String>()
        lateinit var activity: ComponentActivity
    }

    /** Every window this test drew. */
    private val opened = mutableListOf<ActivityController<ComponentActivity>>()

    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun world(totp: String = "otpauth://totp/x?secret=$rfcKey"): World {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(api.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seed(vault, ItemDoc(type = "login", name = "T", login = LoginData(username = "me", password = older, uris = listOf("https://t.example"), totp = totp)))
        c.nowMs = 1_111_111_111_000
        return World(api, c, id)
    }

    private fun World.draw(content: @Composable () -> Unit): World {
        val drawn = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        opened += drawn
        activity = drawn.get()
        activity.setContent { CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) { MaterialTheme { content() } } }
        idle()
        return this
    }

    private fun World.codeRow(): World = draw { OneTimeCodeRow(c, id, 30, api) { _, v -> copied += v } }

    private fun rootOf(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) rootOf(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun World.nodes(): List<SemanticsNode> {
        idle()
        val root = assertNotNull(rootOf(activity.window.decorView), "the row is drawn")
        return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    private fun World.texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun World.spoken(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    private fun World.pressAt(node: SemanticsNode?): Boolean {
        var n = node
        while (n != null) {
            val click = n.config.getOrNull(SemanticsActions.OnClick)
            if (click != null) return (click.action?.invoke() ?: false).also { idle() }
            n = n.parent
        }
        return false
    }

    private fun World.pressNamed(name: String): Boolean =
        pressAt(nodes().firstOrNull { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })

    private fun World.press(text: String): Boolean =
        pressAt(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } })

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    /** A yes as the drawn dialog gives it, through the model. */
    private fun World.yes() {
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        m.answerAsk(FakeScenes.PASSWORD.toCharArray())
        idle()
    }

    private fun World.clip(): String? =
        (activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    // The one-time code.

    @Test
    fun theCodeIsHiddenUntilTheEyeIsAnsweredYes() {
        val w = world().codeRow()
        assertTrue(codeHidden in w.spoken(), "the stand-in is drawn: ${w.spoken()}")
        assertFalse(codeShown in w.texts(), "no code before the ask")
        assertTrue(w.pressNamed(showName), "the eye is drawn")
        assertEquals(SecretUse.SHOW, w.asking().use)
        assertEquals(w.id, w.asking().itemId)
        assertFalse(codeShown in w.texts(), "no code while asking")
        w.yes()
        assertNull(w.api.snapshot.ask, "the yes ends the ask")
        assertTrue(codeShown in w.texts(), "the code after the yes: ${w.texts()}")
        assertFalse(codeHidden in w.spoken(), "the stand-in goes")
    }

    @Test
    fun copyAsksAndCopiesTheCodeOnlyAfterAYes() {
        val w = world().codeRow()
        assertTrue(w.press(copyWord), "Copy is drawn")
        assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
        assertEquals(emptyList(), w.copied, "nothing is copied before the yes")
        w.yes()
        assertEquals(listOf("050471"), w.copied, "the code, once, with no space")
        assertFalse(codeShown in w.texts(), "a copy draws nothing")
    }

    @Test
    fun aCancelOrALockWhileAskingForTheCodeGivesNothing() {
        val w = world().codeRow()
        assertTrue(w.pressNamed(showName))
        w.asking()
        w.api.cancelAsk()
        assertTrue(w.press(copyWord))
        w.asking()
        w.api.cancelAsk()
        assertNull(w.api.snapshot.ask)
        assertEquals(emptyList(), w.copied, "a cancel copies nothing")
        assertFalse(codeShown in w.texts(), "a cancel draws nothing")

        val v = world().codeRow()
        assertTrue(v.press(copyWord))
        v.asking()
        v.api.lock()
        idle()
        assertNull(v.api.snapshot.ask, "the lock ends the ask")
        assertEquals(emptyList(), v.copied, "a lock copies nothing")
        assertFalse(codeShown in v.texts(), "a lock draws nothing")
    }

    @Test
    fun aKeyThatMakesNoCodeIsSaidOnlyAfterAYes() {
        val w = world("otpauth://totp/x?secret=").codeRow()
        assertNull(w.c.oneTimeCode(w.id), "the stored key makes no code")
        assertTrue(codeHidden in w.spoken(), "before the ask: the stand-in, as for any key")
        assertTrue(w.pressNamed(showName))
        w.asking()
        assertTrue(codeHidden in w.spoken(), "while asking: still the stand-in, nothing said of the key")
        w.yes()
        assertFalse(codeHidden in w.spoken(), "after the yes the stand-in goes: there is no code to show")
        assertFalse(w.pressNamed(showName), "and no eye to ask again with")
        assertTrue(w.texts().none { t -> t.any { it.isDigit() } }, "no code: ${w.texts()}")
        assertEquals(emptyList(), w.copied)
    }

    // An earlier password.

    private fun World.history(): World {
        val edit = LoginInput("T", "me", newer, listOf("https://t.example"), "", "", false)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(id, edit, null) })
        assertEquals(ActionResult.Ok, runBlocking { c.openItemHistory(id) })
        val h = assertNotNull(c.state.history, "the history is open")
        val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        return draw { HistoryView(model, c, c.state, h) }
    }

    @Test
    fun anEarlierPasswordIsDrawnOnlyAfterAYes() {
        val w = world().history()
        assertFalse(older in w.texts(), "hidden before the ask")
        assertTrue(w.press(showWord), "Show is drawn")
        assertEquals(SecretUse.SHOW, w.asking().use)
        assertFalse(older in w.texts(), "hidden while asking")
        w.yes()
        assertTrue(older in w.texts(), "drawn after the yes: ${w.texts()}")
    }

    @Test
    fun anEarlierPasswordIsCopiedOnlyAfterAYes() {
        val w = world().history()
        assertTrue(w.press(copyWord), "Copy is drawn")
        assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
        assertFalse(w.clip() == older, "nothing is copied before the yes")
        w.yes()
        assertEquals(older, w.clip(), "copied after the yes")
        assertFalse(older in w.texts(), "a copy draws nothing")
    }

    @Test
    fun aCancelOrALockWhileAskingForAnEarlierPasswordGivesNothing() {
        val w = world().history()
        assertTrue(w.press(showWord))
        w.asking()
        w.api.cancelAsk()
        assertTrue(w.press(copyWord))
        w.asking()
        w.api.cancelAsk()
        assertNull(w.api.snapshot.ask)
        assertFalse(older in w.texts(), "a cancel draws nothing")
        assertFalse(w.clip() == older, "a cancel copies nothing")

        val v = world().history()
        assertTrue(v.press(showWord))
        v.asking()
        v.api.lock()
        idle()
        assertNull(v.api.snapshot.ask, "the lock ends the ask")
        assertFalse(older in v.texts(), "a lock draws nothing")
    }

    // A caught login's password.

    /**
     * The fake behind the app keeps no caught logins, so the ask stands in: it goes through the app's own ask gate (over
     * the seeded login) and answers, after a yes, with the caught password read from the list's own content.
     */
    private class PendingAsk(val api: FakeAppApi, val itemId: String, val saves: FakeVaultContent) : AskAgainApi by api {
        val asked = mutableListOf<Pair<String, SecretUse>>()
        override fun requestPendingSavePassword(saveId: String, use: SecretUse, onResult: (String?) -> Unit) {
            asked += saveId to use
            api.requestSecret(itemId, SecretField.PASSWORD, use) { v -> onResult(v?.let { saves.pendingSavePassword(saveId) }) }
        }
    }

    private fun World.pending(): Pair<World, PendingAsk> {
        val crypto = createCryptoProvider()
        val queue = InMemorySaveQueue()
        val saves = FakeVaultContent(crypto, queue)
        runBlocking { saves.syncQuietly() }
        // Dated an hour ahead: the list keeps it for a check instead of saving it by itself.
        ContentCapture.queue(queue, crypto, assertNotNull(ContentCapture.webSite("caught.example", "https")), "ana", caught, saves.nowMs + 3_600_000)
        assertEquals(ActionResult.Ok, runBlocking { saves.readSaveQueue() })
        assertEquals(1, saves.state.pendingSaves.size, "one caught login waits")
        val ask = PendingAsk(api, id, saves)
        return draw { AutofillSavesSectionAlone(saves, saves.state, ask) } to ask
    }

    @Test
    fun aCaughtPasswordIsDrawnOnlyAfterAYes() {
        val (w, ask) = world().pending()
        assertFalse(caught in w.texts(), "hidden before the ask")
        assertTrue(w.press(pendingShowWord), "Show is drawn")
        assertEquals(SecretUse.SHOW, ask.asked.single().second)
        w.asking()
        assertFalse(caught in w.texts(), "hidden while asking")
        w.yes()
        assertTrue(caught in w.texts(), "drawn after the yes: ${w.texts()}")
    }

    @Test
    fun aCancelOrALockWhileAskingForACaughtPasswordGivesNothing() {
        val (w, _) = world().pending()
        assertTrue(w.press(pendingShowWord))
        w.asking()
        w.api.cancelAsk()
        assertNull(w.api.snapshot.ask)
        assertFalse(caught in w.texts(), "a cancel draws nothing")

        val (v, _) = world().pending()
        assertTrue(v.press(pendingShowWord))
        v.asking()
        v.api.lock()
        idle()
        assertNull(v.api.snapshot.ask, "the lock ends the ask")
        assertFalse(caught in v.texts(), "a lock draws nothing")
    }
}
