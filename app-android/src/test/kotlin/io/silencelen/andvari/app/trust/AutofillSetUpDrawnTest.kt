package io.silencelen.andvari.app.trust

import android.content.ClipDescription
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.AutofillServiceState
import io.silencelen.andvari.app.AutofillSetUp
import io.silencelen.andvari.app.AutofillStatusScreen
import io.silencelen.andvari.app.LockClock
import io.silencelen.andvari.app.VaultStateRows
import io.silencelen.andvari.app.autofill.AutofillDebugLog
import io.silencelen.andvari.app.autofill.BrowserTrustRig
import io.silencelen.andvari.app.autofillRowLine
import io.silencelen.andvari.app.autofillStateLine
import io.silencelen.andvari.app.copiedLine
import io.silencelen.andvari.app.lockClockHere
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The whole autofill page, drawn in a window of its own as Settings opens it, read and pressed as a person does. The
 * module's unit tests carry no compiled resources: a lookup a control makes answers an empty text here, and a drawing a
 * one-dot picture.
 */
internal class AutofillPageDrawn {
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

    private val controller: ActivityController<ComponentActivity> = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private val activity: ComponentActivity = controller.get()
    private val words: Context = LibraryWordsStandIn(activity)

    init {
        activity.setContent {
            CompositionLocalProvider(LocalContext provides words) { AndvariTheme { AutofillStatusScreen(onBack = {}) } }
        }
        idle()
    }

    fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun rootOf(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) rootOf(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun nodes(): List<SemanticsNode> {
        idle()
        val root = assertNotNull(rootOf(activity.window.decorView), "the page is drawn")
        return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    /** Every line drawn, in order. */
    fun texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    /** Presses what draws [text], as a tap on it does (its nearest node that takes a tap); false when none does. */
    fun press(text: String): Boolean {
        var n: SemanticsNode? = nodes().firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
        while (n != null) {
            val click = n.config.getOrNull(SemanticsActions.OnClick)
            if (click != null) return (click.action?.invoke() ?: false).also { idle() }
            n = n.parent
        }
        return false
    }

    /** Another window of the app came over the page and closed again: the page is in front once more. */
    fun backFromAnotherWindow() {
        controller.pause().resume()
        idle()
    }

    fun close() {
        controller.pause().stop().destroy()
        idle()
    }
}

/**
 * The autofill set-up reached from Settings, drawn as a person meets it. Settings' row says the state on its second
 * line, plainly; the page opens with the state in plain words and ONE main press, only while andvari isn't the service
 * on a phone that has autofill; the line when Android's picker did not open is said once, politely. Off is never red.
 * Every line is the approved wording, byte for byte.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutofillSetUpDrawnTest {
    private val use = "Use andvari for autofill"

    private fun presses(d: DrawnForReading): List<String> =
        d.nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.OnClick) != null }.mapNotNull { DrawnForReading.textOf(it) }

    @Test
    fun onTheStateLineSaysSoAndThereIsNoPress() {
        val d = DrawnForReading(1f) { AutofillSetUp(AutofillServiceState.ON, pickerFailed = false) {} }
        d.node("andvari is your autofill service.")
        assertEquals(emptyList(), presses(d))
    }

    @Test
    fun offTheStateLineAndTheOneMainPress() {
        var used = 0
        val d = DrawnForReading(1f) { AutofillSetUp(AutofillServiceState.OFF, pickerFailed = false) { used++ } }
        d.node("andvari isn't your autofill service.")
        assertEquals(listOf(use), presses(d), "one main press")
        val press = d.nodes(merged = true).single { it.config.getOrNull(SemanticsActions.OnClick) != null }
        assertTrue(assertNotNull(press.config[SemanticsActions.OnClick].action).invoke())
        assertEquals(1, used, "the press opens Android's picker")
        assertTrue(d.nodes(merged = false).none { DrawnForReading.textOf(it)?.startsWith("Couldn't open") == true }, "no failure line before a failure")
    }

    @Test
    fun aPhoneWithoutAutofillGetsItsLineAndNoPress() {
        val d = DrawnForReading(1f) { AutofillSetUp(AutofillServiceState.NOT_SUPPORTED, pickerFailed = false) {} }
        d.node("This phone doesn't support autofill.")
        assertEquals(emptyList(), presses(d))
    }

    @Test
    fun whenThePickerDoesNotOpenItsLineIsSaidOncePolitely() {
        val d = DrawnForReading(1f) { AutofillSetUp(AutofillServiceState.OFF, pickerFailed = true) {} }
        val line = d.node("Couldn't open the setting. Open Android's settings and choose andvari for autofill.")
        assertEquals(LiveRegionMode.Polite, line.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun settingsRowSaysTheStateOnItsSecondLineAndOpensThePage() {
        for ((state, second) in listOf(AutofillServiceState.ON to "On", AutofillServiceState.OFF to "Off", AutofillServiceState.NOT_SUPPORTED to "This phone doesn't support autofill")) {
            var opened = 0
            val d = DrawnForReading(1f) { AutofillServiceRow(state) { opened++ } }
            val rows = d.nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertEquals(1, rows.size, "one row, one stop")
            assertEquals("Autofill $second", DrawnForReading.textOf(rows.single()), "the row is read with its state")
            assertTrue(assertNotNull(rows.single().config[SemanticsActions.OnClick].action).invoke())
            assertEquals(1, opened, "the row opens the page")
        }
    }

    @Test
    fun theLockReadoutsAreThisAppsOwnModels() {
        var now = 1_000L
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { now }).also { it.onSnapshot(api.snapshot) }
        model.touched()
        now += 42_000L
        val lock = lockClockHere(model)
        assertEquals(LockClock(autoLockSeconds = model.autoLockMs() / 1000L, idleSeconds = 42L), lock, "the window and the idle time the model counts")
        // Each readout is one merged stop, "label value".
        fun stops(d: DrawnForReading) = d.nodes(merged = true).mapNotNull { DrawnForReading.textOf(it) }
        val window = "Auto-lock window ${model.autoLockMs() / 1000L}s"
        val open = stops(DrawnForReading(1f) { VaultStateRows(signedIn = true, unlocked = true, census = null, lock = lock) })
        assertTrue(window in open && "Idle for 42s" in open, "the readouts drawn: $open")
        val locked = stops(DrawnForReading(1f) { VaultStateRows(signedIn = true, unlocked = false, census = null, lock = lock) })
        assertTrue(window in locked, "the window, locked too: $locked")
        assertTrue(locked.none { it.startsWith("Idle for") }, "no idle time while the vault is locked: $locked")
    }

    /**
     * Copy log puts the recorded events on the clipboard the way a secret goes there, since they name apps and the
     * hosts of visited sites: marked sensitive, so the phone shows no preview of it, and cleared after the account's
     * clipboard time.
     */
    @Test
    fun copyLogIsMarkedSensitiveAndClearedAfterTheClipboardTime() {
        val rig = BrowserTrustRig()
        rig.setUp()
        var page: AutofillPageDrawn? = null
        try {
            val vault = rig.openVault()
            AutofillDebugLog.setDebugUntil(rig.ctx, System.currentTimeMillis() + AutofillDebugLog.DEBUG_WINDOW_MS)
            val field = AutofillDebugLog.FieldSummary("USERNAME", host = "login.example.com")
            AutofillDebugLog.record(rig.ctx, AutofillDebugLog.FillEvent(ts = 1_000L, origin = "service", reason = "NO_URI_MATCH", pkg = "org.mozilla.firefox", fields = listOf(field)))
            AutofillDebugLog.awaitWrites()
            val cm = rig.ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.clearPrimaryClip()
            page = AutofillPageDrawn()
            assertTrue(page.press("Copy log"), "Copy log is drawn: ${page.texts()}")
            val clip = assertNotNull(cm.primaryClip, "the log is on the clipboard")
            assertTrue("login.example.com" in clip.getItemAt(0).text.toString(), "the recorded events are what is copied")
            assertEquals(true, clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE), "the clip is marked sensitive")
            val clearMs = maxOf(1_000L, vault.model.clipboardClearMs())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(clearMs - 500L))
            assertNotNull(cm.primaryClip, "still there before the clipboard time")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000L))
            assertTrue(cm.primaryClip.let { it == null || it.itemCount == 0 }, "cleared after the clipboard time")
        } finally {
            page?.close()
            AutofillDebugLog.forget(rig.ctx)
            AutofillDebugLog.awaitWrites()
            rig.tearDown()
        }
    }

    @Test
    fun copyLogGoesOnlyThroughTheAutoClearingCopy() {
        val screen = File("src/main/kotlin/io/silencelen/andvari/app/AutofillStatusScreen.kt").readText()
        assertFalse("setPrimaryClip" in screen, "the page writes the clipboard only through the auto-clearing copy")
        assertTrue("copyToClipboard(" in screen && "clipboardClearMs()" in screen, "with the account's clipboard time")
    }

    @Test
    fun offIsNeverRed() {
        val screen = File("src/main/kotlin/io/silencelen/andvari/app/AutofillStatusScreen.kt").readText()
        val setUp = screen.substringAfter("internal fun AutofillSetUp(").substringBefore("    if (pickerFailed)")
        assertFalse("colorScheme.error" in setUp || "onErrorContainer" in setUp, "the state and the press are in plain ink: $setUp")
        val row = File("src/main/kotlin/io/silencelen/andvari/app/trust/SettingsScreens.kt").readText().substringAfter("internal fun AutofillServiceRow(").substringBefore("\n}\n")
        assertFalse("error" in row, "the row's state is never red: $row")
    }

    @Test
    fun theWordsAreTheApprovedOnesByteForByte() {
        val expected = mapOf(
            Placeholder.AUTOFILL_ROW to "Autofill",
            Placeholder.AUTOFILL_ROW_ON to "On",
            Placeholder.AUTOFILL_ROW_OFF to "Off",
            Placeholder.AUTOFILL_ROW_NOT_SUPPORTED to "This phone doesn't support autofill",
            Placeholder.AUTOFILL_PAGE_TITLE to "Autofill",
            Placeholder.AUTOFILL_STATE_ON to "andvari is your autofill service.",
            Placeholder.AUTOFILL_STATE_OFF to "andvari isn't your autofill service.",
            Placeholder.AUTOFILL_STATE_NOT_SUPPORTED to "This phone doesn't support autofill.",
            Placeholder.AUTOFILL_USE to "Use andvari for autofill",
            Placeholder.AUTOFILL_NO_SETTING to "Couldn't open the setting. Open Android's settings and choose andvari for autofill.",
            Placeholder.AUTOFILL_DETAILS to "Details for troubleshooting",
            Placeholder.AUTOFILL_DIAG_UNLOCK_FOR_COUNTS to "Unlock andvari to see how many items it has.",
            Placeholder.AUTOFILL_DIAG_NO_REQUEST to "No autofill request yet. Open a sign-in form in your browser or another app, then come back here.",
            Placeholder.AUTOFILL_DIAG_ADD_ADDRESS to "To fill there, add the site's address, or androidapp:// and the app's package name, to the login.",
            Placeholder.AUTOFILL_DIAG_EXCEPTION to "The fill failed with an internal error (shown above). Turn on the debug log below, try the fill again, then copy the log for support.",
            Placeholder.AUTOFILL_DIAG_UNKNOWN to "The fill ended before andvari could tell why. Turn on the debug log below, try the fill again, then copy the log for support.",
            Placeholder.AUTOFILL_DIAG_TRUSTED to "You trust {0} on this device. Open your sign-in form again and try autofill.",
            Placeholder.AUTOFILL_DIAG_NOT_RECOGNIZED to "andvari doesn't recognize {0}'s app signature, so it won't fill web logins there. If this is your own browser, trust it on this device:",
            Placeholder.AUTOFILL_DIAG_TRUST to "Trust {0} on this device",
            Placeholder.AUTOFILL_DIAG_TRUSTED_LIST to "These browsers are trusted to fill web logins on this device. Remove one, and andvari stops filling there until you trust it again.",
            Placeholder.AUTOFILL_REVOKE to "Remove",
            Placeholder.AUTOFILL_DIAG_BROWSERS to "How each browser passes sign-in forms to andvari. Every browser andvari knows is listed, installed or not. If \"Last fill request\" stays empty after you try to fill, the fix for that browser is here.",
            Placeholder.AUTOFILL_DIAG_BRAVE to "Works as it is. Trust it the first time you fill there.",
            Placeholder.AUTOFILL_DIAG_CHROME to "Needs one Chrome setting, once: in Chrome, open Settings, then Autofill services, choose \"Autofill using another service\", then restart Chrome.",
            Placeholder.AUTOFILL_DIAG_COMPAT to "Works in compatibility mode: suggestions show in a list under the field, not above the keyboard. Trust it the first time you fill there.",
            Placeholder.AUTOFILL_DIAG_OTHER_BROWSER to "Uses Android's autofill. Trust it the first time you fill there.",
            Placeholder.AUTOFILL_DIAG_LOG_LINE to "Keeps the last {0} fill events on this device: why each one ended, counts, and which apps and sites, never passwords, user names or item names. It turns itself off after 24 hours, and turning it off deletes the log.",
            Placeholder.AUTOFILL_DIAG_LOG_SWITCH to "Record autofill events for 24 hours",
            Placeholder.AUTOFILL_DIAG_COPY to "Copy log",
            Placeholder.AUTOFILL_DIAG_LOG_EMPTY to "The log is empty. Turn on the switch above, try the fill again, then copy the log.",
            Placeholder.AUTOFILL_DIAG_COPIED to "Copied {0} events to the clipboard.",
            Placeholder.AUTOFILL_DIAG_COPIED_ONE to "Copied 1 event to the clipboard.",
            Placeholder.AUTOFILL_DIAG_NOT_READ to "andvari couldn't read the log.",
        )
        for ((p, words) in expected) {
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(assertNotNull(p.words, p.name).toByteArray(Charsets.UTF_8)), p.name)
        }
        assertEquals("andvari is your autofill service.", autofillStateLine(AutofillServiceState.ON).shown())
        assertEquals("Off", autofillRowLine(AutofillServiceState.OFF).shown())
        assertEquals("Copied 1 event to the clipboard.", copiedLine(1).shown())
        assertEquals("Copied 3 events to the clipboard.", copiedLine(3).shown())
        assertEquals("Copied 0 events to the clipboard.", copiedLine(0).shown())
    }
}
