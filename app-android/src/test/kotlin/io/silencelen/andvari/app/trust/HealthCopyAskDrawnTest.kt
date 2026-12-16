package io.silencelen.andvari.app.trust

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Vault health's check run on one login, drawn over the fake as the vault's section draws it and pressed at its real
 * Copy: outside the grace the press puts the ask on show and the login's password reaches the clipboard only after a
 * yes; a cancel or a lock while asking copies nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class HealthCopyAskDrawnTest {
    /**
     * The module's unit tests carry no compiled resources: a lookup a control makes answers an empty text here, and a
     * drawing (the top bar's name) a one-dot picture.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                try { super.getValue(id, outValue, resolveRefs) } catch (_: NotFoundException) {
                    outValue.type = TypedValue.TYPE_STRING
                    outValue.string = "res/drawable/stand_in.png"
                }
            }
            override fun getDrawable(id: Int, theme: Theme?): Drawable =
                try { super.getDrawable(id, theme) } catch (_: NotFoundException) { BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }
        }

        override fun getResources(): Resources = words
    }

    /** The login's password: none other in the vault is the same. */
    private val stored = "Bank-pass-c7"
    private val copyWord = UiText.ph(Placeholder.ITEM_COPY).shown()

    private class World(val api: FakeAppApi, val m: TrustModel, val id: String) {
        lateinit var activity: ComponentActivity
    }

    /** Every window this test drew. */
    private val opened = mutableListOf<ActivityController<ComponentActivity>>()

    /** Each window is closed before the test ends, so a copy's clear and every effect of its screen end with it. */
    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun clipboard(ctx: Context): ClipboardManager = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /** The vault open over the fake with "Bank" in it, vault health open and its check run on "Bank", drawn. */
    private fun world(): World {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(api.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seedLogin(vault, "Bank", "me", stored, "https://bank.example")
        c.openHealth()
        c.checkLogin(id)
        assertEquals(id, assertNotNull(c.state.health?.run, "the check run is open").itemId)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        val w = World(api, m, id)
        val drawn = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        opened += drawn
        w.activity = drawn.get()
        clipboard(w.activity).clearPrimaryClip()
        w.activity.setContent {
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(w.activity)) {
                MaterialTheme { VaultItemsSection(m, header = {}, go = {}) }
            }
        }
        idle()
        return w
    }

    private fun rootOf(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) rootOf(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun World.nodes(): List<SemanticsNode> {
        idle()
        val root = assertNotNull(rootOf(activity.window.decorView), "the page is drawn")
        return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    private fun World.texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    /** Presses what draws [text], as a tap on it does (its nearest node that takes a tap); false when none does. */
    private fun World.press(text: String): Boolean {
        var n: SemanticsNode? = nodes().firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
        while (n != null) {
            val click = n.config.getOrNull(SemanticsActions.OnClick)
            if (click != null) return (click.action?.invoke() ?: false).also { idle() }
            n = n.parent
        }
        return false
    }

    /** What the clipboard holds as text; null when it holds nothing. */
    private fun World.copied(): String? {
        idle()
        val clip = clipboard(activity).primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).text?.toString()
    }

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    /** A yes as the drawn dialog gives it: through the model, with the master password. */
    private fun World.yes() {
        m.answerAsk(FakeScenes.PASSWORD.toCharArray())
        idle()
    }

    @Test
    fun copyAsksFirstAndThePasswordReachesTheClipboardOnlyAfterAYes() {
        val w = world()
        assertTrue(w.press(copyWord), "the check run's Copy is drawn: ${w.texts()}")
        val asked = w.asking()
        assertEquals(SecretUse.CLIPBOARD_COPY, asked.use)
        assertEquals(w.id, asked.itemId)
        assertNull(w.copied(), "nothing is copied before the yes")
        w.yes()
        assertNull(w.api.snapshot.ask, "the yes ends the ask")
        assertEquals(stored, w.copied(), "the password is copied after the yes")
    }

    @Test
    fun aCancelCopiesNothing() {
        val w = world()
        assertTrue(w.press(copyWord), "the check run's Copy is drawn: ${w.texts()}")
        assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
        w.m.cancelAsk()
        idle()
        assertNull(w.api.snapshot.ask, "the cancel ends the ask")
        assertNull(w.copied(), "nothing is copied")
    }

    @Test
    fun aLockWhileAskingCopiesNothing() {
        val w = world()
        assertTrue(w.press(copyWord), "the check run's Copy is drawn: ${w.texts()}")
        assertEquals(SecretUse.CLIPBOARD_COPY, w.asking().use)
        w.api.lock()
        w.m.onSnapshot(w.api.snapshot)
        idle()
        assertEquals(AppPhase.LOCKED, w.api.snapshot.phase)
        assertNull(w.api.snapshot.ask, "the lock ends the ask")
        assertNull(w.copied(), "nothing is copied")
    }
}
