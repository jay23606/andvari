package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An item's hidden value, drawn and pressed at its real eye and Copy: outside the grace a press puts the ask on show and
 * the value is drawn or copied only after a yes; a cancel or a lock while asking draws and copies nothing; a yes that
 * comes after the row left the screen keeps and copies nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class AskBeforeShowOrCopyDrawnTest {
    /** The module's unit tests carry no compiled resources: a lookup a control makes answers an empty text here. */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
        }

        override fun getResources(): Resources = words
    }

    private class World(val api: FakeAppApi, val d: ItemDetail, val value: String) {
        val shown = mutableStateMapOf<SecretField, String>()
        val copied = mutableListOf<String>()
        val onScreen = mutableStateOf(true)
        lateinit var activity: ComponentActivity
    }

    private fun world(): World {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(api.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seedLogin(vault, "Asked", "ana", "pw-a1", "https://asked.example")
        val w = World(api, assertNotNull(c.itemDetail(id)), assertNotNull(c.revealSecret(id, SecretField.PASSWORD)))
        val drawn = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        opened += drawn
        w.activity = drawn.get()
        w.activity.setContent {
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(w.activity)) {
                MaterialTheme {
                    if (w.onScreen.value) {
                        SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c, w.d, w.shown, 30, api) { _, v -> w.copied += v }
                    }
                }
            }
        }
        idle()
        return w
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Every window this test drew. */
    private val opened = mutableListOf<ActivityController<ComponentActivity>>()

    /**
     * Each window is closed before the test ends, so its rows' effects end with it. A copy's line waits on a clock of
     * its own (not the test's main thread); left drawn, that wait ends during a later test of the same process, after
     * the main thread's queue was emptied between tests, and the shared main-thread dispatcher of the drawn screens then
     * runs nothing more there.
     */
    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        idle()
    }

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

    private fun World.drawnTexts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    /** Presses the control that holds [node], as a tap on it does; false when none takes a tap. */
    private fun World.pressAt(node: SemanticsNode?): Boolean {
        var n = node
        while (n != null) {
            val click = n.config.getOrNull(SemanticsActions.OnClick)
            if (click != null) return (click.action?.invoke() ?: false).also { idle() }
            n = n.parent
        }
        return false
    }

    /** The eye, found as a screen reader names it. */
    private fun World.pressNamed(name: String): Boolean =
        pressAt(nodes().firstOrNull { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })

    /** A button found by the words drawn on it. */
    private fun World.press(text: String): Boolean =
        pressAt(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } })

    private val showName = UiText.ph(Placeholder.ITEM_REVEAL).shown()
    private val copyWord = UiText.ph(Placeholder.ITEM_COPY).shown()

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    /** A yes as the drawn dialog gives it: through the model, which moves a fingerprint ask to the master password first. */
    private fun World.yes() {
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        m.answerAsk(FakeScenes.PASSWORD.toCharArray())
        idle()
    }

    @Test
    fun theEyeAsksAndDrawsTheValueOnlyAfterAYes() {
        val w = world()
        assertTrue(w.pressNamed(showName), "the eye is drawn")
        assertEquals(SecretUse.SHOW, w.asking().use)
        assertEquals(w.d.itemId, w.asking().itemId)
        assertFalse(w.value in w.drawnTexts(), "nothing is drawn before the yes")
        w.yes()
        assertNull(w.api.snapshot.ask, "the yes ends the ask")
        assertTrue(w.value in w.drawnTexts(), "the value is drawn after the yes")
    }

    @Test
    fun copyAsksAndCopiesOnlyAfterAYes() {
        val w = world()
        assertTrue(w.press(copyWord), "Copy is drawn")
        assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
        assertEquals(emptyList(), w.copied, "nothing is copied before the yes")
        w.yes()
        assertEquals(listOf(w.value), w.copied, "the value is copied once after the yes")
        assertFalse(w.value in w.drawnTexts(), "a copy draws nothing")
    }

    @Test
    fun aCancelDrawsAndCopiesNothing() {
        val w = world()
        assertTrue(w.pressNamed(showName))
        w.asking()
        w.api.cancelAsk()
        assertTrue(w.press(copyWord))
        assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
        w.api.cancelAsk()
        assertNull(w.api.snapshot.ask)
        assertEquals(emptyList(), w.copied, "nothing is copied")
        assertEquals(emptyMap(), w.shown.toMap(), "nothing is kept")
        assertFalse(w.value in w.drawnTexts(), "nothing is drawn")
    }

    @Test
    fun aLockWhileAskingDrawsAndCopiesNothing() {
        val w = world()
        assertTrue(w.pressNamed(showName))
        w.asking()
        w.api.lock()
        idle()
        assertNull(w.api.snapshot.ask, "the lock ends the ask")
        assertEquals(emptyMap(), w.shown.toMap(), "nothing is kept")
        assertFalse(w.value in w.drawnTexts(), "nothing is drawn")

        val v = world()
        assertTrue(v.press(copyWord))
        v.asking()
        v.api.lock()
        idle()
        assertNull(v.api.snapshot.ask, "the lock ends the ask")
        assertEquals(emptyList(), v.copied, "nothing is copied")
    }

    @Test
    fun aYesAfterTheRowLeftKeepsAndCopiesNothing() {
        val w = world()
        assertTrue(w.pressNamed(showName))
        w.asking()
        w.onScreen.value = false
        idle()
        w.yes()
        assertEquals(emptyMap(), w.shown.toMap(), "a row no longer on screen keeps nothing")

        val v = world()
        assertTrue(v.press(copyWord))
        v.asking()
        v.onScreen.value = false
        idle()
        v.yes()
        assertEquals(emptyList(), v.copied, "a row no longer on screen copies nothing")
    }
}
