package io.silencelen.andvari.app.trust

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
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import com.silencelen.andvari.R
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The lock screen after the server ends a session, as drawn: the line that says the session ended is a state, not a
 * fault, so it is drawn in the quiet colour and centred, on the lock screen and above the copy it leaves open to read;
 * the line for a wrong master password stays in the error colour. The end is the most specific notice, so the policy's
 * keys line is not drawn beside it; the ask's lock after five wrong answers is a security notice and is never hidden:
 * it stands directly under the end's line, in the plain colour. Nothing of the vault stays on screen once the lock
 * screen shows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class ServerEndQuietTest {
    /**
     * The words the Material library looks up are not compiled into this module's unit tests: an empty text here. Nor is
     * the drawn name of the vault's top bar: a blank picture of one pixel stands in for it, so the open vault can be drawn.
     * Nor are the build's own resource values: the passkey switch reads as the value this debug build generated for it.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()

            override fun getBoolean(id: Int): Boolean =
                if (id == R.bool.passkeys_switch) buildsPasskeySwitch() else super.getBoolean(id)

            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                if (id != R.drawable.andvari_wordmark) return super.getValue(id, outValue, resolveRefs)
                outValue.type = TypedValue.TYPE_STRING
                outValue.string = "res/drawable/andvari_wordmark.png"
            }

            override fun getDrawable(id: Int, theme: Resources.Theme?): Drawable =
                if (id == R.drawable.andvari_wordmark) BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) else super.getDrawable(id, theme)
        }

        override fun getResources(): Resources = words
    }

    private fun model(api: FakeAppApi) =
        TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }

    /** A vault open with one login in it, named [ITEM]. */
    private fun openWithItem(): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val m = model(api)
        val c = assertNotNull(m.content.value, "the vault is open")
        val personal = c.vaultsForNewItems().first { it.personal }.vaultId
        runBlocking { assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput(ITEM, "jordan", "pw-a1", listOf("https://club.example"), "", "", false), personal)) }
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** What one drawing of the app shows: every text node, the theme's colours it was drawn with, and pixels per dp. */
    private class Shown(val nodes: List<SemanticsNode>, val scheme: ColorScheme, val pxPerDp: Float) {
        fun texts(): List<String> = nodes.mapNotNull { textOf(it) }

        /** The one node that draws [line]. */
        fun node(line: String): SemanticsNode {
            val found = nodes.filter { textOf(it) == line }
            assertEquals(1, found.size, "one node draws \"$line\"; drawn: ${texts()}")
            return found.single()
        }

        fun style(line: String): TextStyle {
            val results = ArrayList<TextLayoutResult>()
            val get = assertNotNull(node(line).config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "\"$line\" is laid out text")
            assertTrue(get(results), "\"$line\" has its layout")
            return results.first().layoutInput.style
        }
    }

    private fun settle() = repeat(30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    /**
     * The app as it runs over [m]; with [lockOver], the lock screen alone, drawn over that snapshot. At the largest text
     * unless [fontScale] says otherwise.
     */
    private fun draw(m: TrustModel, lockOver: AppSnapshot? = null, fontScale: Float = 2f): Shown {
        var scheme: ColorScheme? = null
        var pxPerDp = 0f
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            // At the largest text (font scale 2.0), where the lock screen draws the mark alone: the wordmark's drawing is
            // a compiled resource, which this module's unit tests do not carry.
            val density = LocalDensity.current
            pxPerDp = density.density
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity), LocalDensity provides Density(density.density, fontScale)) {
                AndvariTheme {
                    scheme = MaterialTheme.colorScheme
                    if (lockOver != null) LockScreen(m, lockOver, assertNotNull(lockOver.locked)) else TrustApp(m)
                }
            }
        }
        settle()
        fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }
        val nodes = roots(activity.window.decorView).flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
        return Shown(nodes, assertNotNull(scheme, "the theme composed"), pxPerDp)
    }

    /** In the quiet colour, and start-aligned like the lock screen's title and the list it stands over. */
    private fun assertQuietAndStartAligned(shown: Shown, line: String) {
        val style = shown.style(line)
        assertEquals(shown.scheme.onSurfaceVariant, style.color, "\"$line\" in the quiet colour")
        assertTrue(style.color != shown.scheme.error, "\"$line\" not in the error colour")
        assertEquals(TextAlign.Start, style.textAlign, "\"$line\" start-aligned")
    }

    @Test
    fun theEndLineOnTheLockScreenIsQuietAndStartAlignedAndAWrongPasswordStaysRed() {
        val (api, m) = openWithItem()
        api.script.sessionEndedByServer()
        m.onSnapshot(api.snapshot)
        val locked = assertNotNull(api.snapshot.locked)
        assertTrue(locked.signedOutByServer)
        m.runSaying({ unlock(locked, "pw-bad") }, { unlockWords(it, 0) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        val wrong = assertNotNull(m.saidOn(api.snapshot), "a wrong master password is answered").text.shown()

        val shown = draw(m)
        assertQuietAndStartAligned(shown, assertNotNull(lockEndLine(locked)).shown())
        assertEquals(shown.scheme.error, shown.style(wrong).color, "the wrong master password's line stays in the error colour")
        assertTrue(shown.scheme.error != shown.scheme.onSurfaceVariant)
        // Nothing of the vault stays on screen behind the lock.
        assertFalse(shown.texts().any { ITEM in it }, "no item behind the lock: ${shown.texts()}")
    }

    /**
     * The open vault's top bar draws the wordmark, a compiled resource this module's unit tests do not carry, so the copy
     * left open to read is drawn in the screen images; here its line is shown to go through the lock screen's own
     * drawing of the end ([EndLine], drawn above), and a fork's line to keep the error colour.
     */
    @Test
    fun theLineAboveTheCopyLeftOpenToReadIsDrawnAsTheLockScreensEndLine() {
        val (api, m) = openWithItem()
        api.script.sessionEndedByServer()
        m.onSnapshot(api.snapshot)
        m.runSaying({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) }, { unlockWords(it, 0) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertNotNull(stoppedLine(m, api.snapshot, assertNotNull(api.snapshot.account)), "the copy says it is read-only")

        val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/AccountScreens.kt").readText()
        val lines = screens.substringAfter("private fun AccountLines(").substringBefore("\n}\n")
        val drawn = lines.lines().filter { "stoppedLine(model, s, account)" in it }
        assertEquals(1, drawn.size, "one line draws it")
        assertTrue("if (model.openedSignedOutByServer(s)) EndLine(it)" in drawn.single(), "the server's end as the lock screen draws it: ${drawn.single()}")
        assertTrue("else Say(it, color = MaterialTheme.colorScheme.error)" in drawn.single(), "a fork's line stays in the error colour")
        val lock = screens.substringAfter("internal fun LockScreen(").substringBefore("\n}\n")
        assertTrue("lockEndLine(locked, signOutWayOutStands(s))?.let { EndLine(it) }" in lock, "the lock screen draws its end line the same way")
    }

    /**
     * Over the copy left open to read, the end's line is the one notice: the list's own line that the server is no longer
     * used here (read-only, nothing saved) says nothing the end's line does not, so it is not drawn while that line stands.
     */
    @Test
    fun overTheCopyLeftOpenToReadTheListsStoppedLineIsNotDrawnBesideTheEndsLine() {
        val (api, m) = openWithItem()
        api.script.sessionEndedByServer()
        m.onSnapshot(api.snapshot)
        m.runSaying({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) }, { unlockWords(it, 0) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertTrue(m.openedSignedOutByServer(api.snapshot), "the copy is open to read after the server's end")
        val state = assertNotNull(m.content.value, "the copy is open").states.value
        assertEquals(Placeholder.SYNC_STOPPED, (syncLine(state) as? UiText.Ph)?.placeholder, "the list's own line would say the server is not used")
        val end = assertNotNull(stoppedLine(m, api.snapshot, assertNotNull(api.snapshot.account)), "the end's line over the copy").shown()

        val shown = draw(m, fontScale = 1f)
        assertEquals(1, shown.texts().count { it == end }, "the end's line over the copy: ${shown.texts()}")
        assertFalse(UiText.ph(Placeholder.SYNC_STOPPED).shown() in shown.texts(), "no second notice beside the end's line: ${shown.texts()}")
    }

    /**
     * Where no end's line stands (a copy whose server stopped while the session holds), the list's own line is the one
     * that says the server is no longer used here: it is drawn, once.
     */
    @Test
    fun aStoppedCopyWithNoEndsLineSaysItsOwnStoppedLine() {
        val (api, m) = openWithItem()
        assertNotNull(api.fakeContent, "the vault is open").stopServer()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertFalse(m.openedSignedOutByServer(api.snapshot), "no end of the session stands")
        val state = assertNotNull(m.content.value, "the copy is open").states.value
        assertTrue(state.serverStopped, "the copy's server is stopped: it is only read")
        assertEquals(Placeholder.SYNC_STOPPED, (syncLine(state) as? UiText.Ph)?.placeholder, "the list's own line says the server is not used")

        val shown = draw(m, fontScale = 1f)
        val stopped = UiText.ph(Placeholder.SYNC_STOPPED).shown()
        assertEquals(1, shown.texts().count { it == stopped }, "the list's stopped line, once: ${shown.texts()}")
    }

    /**
     * The ask's lock after five wrong answers says someone tried the master password: it is never hidden behind the end's
     * line. It stands directly under it, after the usual gap between two lines, start-aligned like it, in the plain
     * colour (neither quiet nor red).
     */
    @Test
    fun afterTheServersEndTheFiveWrongAnswersLineStandsDirectlyUnderTheEndsLine() {
        val (api, m) = openWithItem()
        api.script.sessionEndedByServer()
        m.onSnapshot(api.snapshot)
        val ended = StandIns.rebuilt(api.snapshot, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
        assertTrue(assertNotNull(ended.locked).signedOutByServer)
        val askLine = assertNotNull(askNoticeLine(ended.askNotice)).shown()
        assertEquals(ASK_LOCKED_WORDS, askLine, "the ask's lock in its approved words")
        val endLine = assertNotNull(lockEndLine(assertNotNull(ended.locked))).shown()
        for (fontScale in listOf(1f, 2f)) {
            val shown = draw(m, lockOver = ended, fontScale = fontScale)
            assertEquals(1, shown.texts().count { it == endLine }, "the end's line: ${shown.texts()}")
            assertEquals(1, shown.texts().count { it == askLine }, "the ask's lock beside the end's line: ${shown.texts()}")
            assertQuietAndStartAligned(shown, endLine)
            val ask = shown.style(askLine)
            assertEquals(shown.scheme.onSurface, ask.color, "the ask's lock in the plain colour")
            assertEquals(TextAlign.Start, ask.textAlign, "the ask's lock start-aligned like the end's line")
            val byTop = shown.nodes.filter { textOf(it) != null }.sortedBy { it.boundsInRoot.top }.map { textOf(it) }
            assertEquals(byTop.indexOf(endLine) + 1, byTop.indexOf(askLine), "the ask's lock directly under the end's line: $byTop")
            // The usual gap between two lines parts them, so they do not read as one paragraph.
            assertTrue(shown.pxPerDp > 0f, "the drawing's density is known")
            val gap = shown.node(askLine).boundsInRoot.top - shown.node(endLine).boundsInRoot.bottom
            assertTrue(gap >= LINE_GAP_DP * shown.pxPerDp - 0.5f, "a gap of at least $LINE_GAP_DP dp between the two lines, not ${gap / shown.pxPerDp} dp")
        }

        // Without the end, the ask's lock is said as before.
        val plain = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val pm = model(plain)
        val asked = StandIns.rebuilt(plain.snapshot, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
        assertTrue(askLine in draw(pm, lockOver = asked).texts(), "the ask's lock is said where nothing ended")
    }

    @Test
    fun underAPolicyThatKeepsTheKeysAtTheServerTheEndsLineStandsAloneToo() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        api.script.publicInstance.offlineCacheAllowed = false
        api.script.sessionEndedByServer()
        val m = model(api)
        val locked = assertNotNull(api.snapshot.locked)
        val keys = assertNotNull(lockKeysAtServerLine(locked), "the shared code hands the policy's line").shown()
        val end = assertNotNull(lockEndLine(locked), "and the end's line").shown()
        assertTrue(keys != end)
        val shown = draw(m)
        assertEquals(1, shown.texts().count { it == end }, "the end's line: ${shown.texts()}")
        assertFalse(keys in shown.texts(), "no second notice beside the end's line: ${shown.texts()}")
    }

    /**
     * Under a policy that keeps the keys at the server, after the server's end and five wrong answers: the policy's line
     * stays hidden beside the end's line, and the ask's lock is still said under it.
     */
    @Test
    fun underAPolicyThatKeepsTheKeysAtTheServerTheFiveWrongAnswersLineStillStandsUnderTheEndsLine() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        api.script.publicInstance.offlineCacheAllowed = false
        api.script.sessionEndedByServer()
        val m = model(api)
        val ended = StandIns.rebuilt(api.snapshot, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
        val locked = assertNotNull(ended.locked)
        val keys = assertNotNull(lockKeysAtServerLine(locked), "the shared code hands the policy's line").shown()
        val end = assertNotNull(lockEndLine(locked), "and the end's line").shown()
        val ask = assertNotNull(askNoticeLine(ended.askNotice)).shown()
        assertEquals(ASK_LOCKED_WORDS, ask, "the ask's lock in its approved words")
        val shown = draw(m, lockOver = ended)
        assertEquals(1, shown.texts().count { it == end }, "the end's line: ${shown.texts()}")
        assertFalse(keys in shown.texts(), "the policy's line stays hidden: ${shown.texts()}")
        assertEquals(1, shown.texts().count { it == ask }, "the ask's lock is said: ${shown.texts()}")
    }

    /**
     * The ask's lock after five wrong answers comes up on its own when the lock screen opens, so a screen reader says it
     * once when it appears, politely (a polite live region: said when it comes and when its words change, never again on
     * a redraw), where nothing ended and under the end's line alike.
     */
    @Test
    fun theFiveWrongAnswersLineIsSaidPolitelyWhenItAppears() {
        val plain = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val asked = StandIns.rebuilt(plain.snapshot, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
        val (api, m) = openWithItem()
        api.script.sessionEndedByServer()
        m.onSnapshot(api.snapshot)
        val ended = StandIns.rebuilt(api.snapshot, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
        for ((model, over) in listOf(model(plain) to asked, m to ended)) {
            val shown = draw(model, lockOver = over, fontScale = 1f)
            val line = shown.node(ASK_LOCKED_WORDS)
            assertEquals(LiveRegionMode.Polite, line.config.getOrNull(SemanticsProperties.LiveRegion), "the ask's lock is a polite live region")
        }
    }

    private companion object {
        const val ITEM = "Book club"

        /** The usual gap between two said lines, in dp. */
        const val LINE_GAP_DP = 8

        /** The approved words of the ask's lock after five wrong answers. */
        const val ASK_LOCKED_WORDS = "andvari locked because the master password was wrong 5 times. Unlock with your master password to carry on."

        fun textOf(n: SemanticsNode): String? =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
                .replace(ZERO_WIDTH_SPACE.toString(), "").takeIf { it.isNotBlank() }

        /** The passkey switch as this debug build generated it (its resource values file, which the test task names). */
        fun buildsPasskeySwitch(): Boolean {
            val path = assertNotNull(System.getProperty("andvari.debugResValues"), "the test task names the debug build's resource values")
            val value = Regex("""<bool name="passkeys_switch">(true|false)</bool>""").find(File(path).readText())?.groupValues?.get(1)
            return assertNotNull(value, "the debug build's resource values hold the passkey switch").toBooleanStrict()
        }
    }
}
