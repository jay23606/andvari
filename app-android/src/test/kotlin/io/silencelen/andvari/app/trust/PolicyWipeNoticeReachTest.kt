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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.silencelen.andvari.R
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The policy's notice at its longest (five lines: what was lost, one sent with no answer, a move left half-done, the held
 * copies kept and the changes parked with them) on a small phone (360 × 640 dp) at the largest text (font scale 2.0),
 * over the open vault: the notice is taller than the screen, so its column scrolls, and its one press, Close, can be
 * scrolled to and pressed. Close stays where it was, after the notice's last line. Every line, the first too, is drawn in
 * the plain ink: the notice is information, never a fault. Drawn with real text measurement, so the lines wrap as on a
 * phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PolicyWipeNoticeReachTest {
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

    /**
     * The shared code's fake with [notice] laid over every snapshot until the person dismisses that very notice, as the
     * engine does (the fake's own script cannot hand a notice held copies). Counts the dismissals it is asked for.
     */
    private class NoticeOver(private val inner: AppApi, notice: PolicyWipeNotice) : AppApi by inner {
        var notice: PolicyWipeNotice? = notice
            private set

        val dismissed = mutableListOf<PolicyWipeNotice>()

        private val flow = MutableStateFlow(over(inner.snapshot))

        init {
            inner.observe { flow.value = over(inner.snapshot) }
        }

        private fun over(s: AppSnapshot): AppSnapshot = StandIns.rebuilt(s, "policyWipe" to notice)

        override val snapshot: AppSnapshot get() = over(inner.snapshot)

        override val snapshots: StateFlow<AppSnapshot> get() = flow

        override fun dismissPolicyWipe(notice: PolicyWipeNotice) {
            dismissed += notice
            if (this.notice === notice) this.notice = null
            flow.value = over(inner.snapshot)
        }
    }

    /** The open vault under the longest notice there is: five lines. */
    private fun openUnderTheLongestNotice(): Pair<NoticeOver, TrustModel> {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        fake.script.policyCopyRemoved(notSent = 2, unsure = 1, serverName = "Home", unfinishedMoves = 1)
        val notice = StandIns.rebuilt(assertNotNull(fake.snapshot.policyWipe, "the fake's notice"), "held" to 2, "parked" to 2)
        assertEquals(5, notice.lines.size, "the longest notice says five lines")
        val api = NoticeOver(fake, notice)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "over the open vault")
        return api to m
    }

    /** The app on show: the activity, the theme's colours, and a way to read what is drawn now. */
    private class OnShow(val activity: ComponentActivity, val scheme: ColorScheme) {
        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        private fun root(): RootForTest = roots(activity.window.decorView).single()

        /**
         * Lets the frames run (a recomposition, a scroll's animation), then lays the drawing out, as the phone does before
         * it draws: a scroll moves what is placed, and only a layout pass places it anew.
         */
        @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
        fun settle() {
            repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            root().measureAndLayoutForTest()
        }

        /** Every node drawn now, unmerged (a press's words are a node of their own under the press). */
        fun nodes(): List<SemanticsNode> = root().semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)

        /** The height of the app's drawing, in pixels: the screen it has. */
        fun height(): Int = root().semanticsOwner.rootSemanticsNode.size.height

        /** The one node that draws [line]. */
        fun node(line: String): SemanticsNode {
            val found = nodes().filter { textOf(it) == line }
            assertEquals(1, found.size, "one node draws \"$line\"; drawn: ${nodes().mapNotNull { textOf(it) }}")
            return found.single()
        }

        fun colorOf(line: String) = run {
            val results = ArrayList<TextLayoutResult>()
            val get = assertNotNull(node(line).config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "\"$line\" is laid out text")
            assertTrue(get(results), "\"$line\" has its layout")
            results.first().layoutInput.style.color
        }
    }

    /** The app as it runs over [m], at the largest text (font scale 2.0). */
    private fun draw(m: TrustModel): OnShow {
        var scheme: ColorScheme? = null
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity), LocalDensity provides Density(density.density, 2f)) {
                AndvariTheme {
                    scheme = MaterialTheme.colorScheme
                    TrustApp(m)
                }
            }
        }
        repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        return OnShow(activity, assertNotNull(scheme, "the theme composed")).also { it.settle() }
    }

    /** Wholly on screen: not cut by anything around it, and inside the app's drawing. */
    private fun wholeOnScreen(n: SemanticsNode, height: Int): Boolean {
        val b = n.boundsInRoot
        return b.top >= 0f && b.bottom <= height.toFloat() && b.height >= n.size.height - 0.5f && n.size.height > 0
    }

    /** The nearest node above [n] that scrolls up and down. */
    private fun scrollerOf(n: SemanticsNode): SemanticsNode? =
        generateSequence(n.parent) { it.parent }.firstOrNull {
            it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null && it.config.getOrNull(SemanticsActions.ScrollBy) != null
        }

    /** The press whose words [words] are: the nearest node above them that takes a click. */
    private fun pressOf(words: SemanticsNode): SemanticsNode =
        assertNotNull(generateSequence(words) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null }, "a press")

    @Test
    fun onASmallPhoneAtTheLargestTextTheLongestNoticeScrollsToItsCloseWhichCloses() {
        val (api, m) = openUnderTheLongestNotice()
        val notice = assertNotNull(api.notice)
        val lines = policyWipeLines(notice).map { it.shown() }
        val close = UiText.ph(Placeholder.DISMISS).shown()
        val shown = draw(m)
        val height = shown.height()
        assertTrue(height > 0, "the app has a screen")

        // At the first frame the notice is taller than the screen: its first line shows, Close lies below.
        assertTrue(wholeOnScreen(shown.node(lines.first()), height), "the notice's first line is on screen")
        assertFalse(wholeOnScreen(shown.node(close), height), "at the largest text on a small phone Close starts below the screen")

        // The notice's own column scrolls: every line and Close are inside it.
        val scroller = assertNotNull(scrollerOf(shown.node(close)), "the notice's column scrolls, so Close can be reached")
        for (line in lines) assertEquals(scroller.id, scrollerOf(shown.node(line))?.id, "\"$line\" scrolls with the notice")
        val range = scroller.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(range.maxValue() > 0f, "there is something to scroll")

        // Scrolled to its end, Close is wholly on screen, still after the notice's last line.
        assertTrue(scroller.config[SemanticsActions.ScrollBy].action!!(0f, range.maxValue() - range.value()))
        shown.settle()
        val closeNode = shown.node(close)
        val scrolled = assertNotNull(scrollerOf(closeNode)).config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(
            wholeOnScreen(closeNode, height),
            "scrolled to the end, Close is on screen: ${closeNode.boundsInRoot} (at ${closeNode.positionInRoot}, ${closeNode.size}) in $height, " +
                "scrolled ${scrolled.value()} of ${scrolled.maxValue()}",
        )
        assertTrue(closeNode.boundsInRoot.top >= shown.node(lines.last()).boundsInRoot.bottom, "Close keeps its place after the last line")
        val tops = lines.map { shown.node(it).unclippedTop() }
        assertEquals(tops.sorted(), tops, "the lines in the shared code's order")

        // And pressed, it closes the notice: that very notice is dismissed, once, and is no longer drawn.
        assertTrue(pressOf(closeNode).config[SemanticsActions.OnClick].action!!())
        shown.settle()
        assertEquals(listOf(notice), api.dismissed, "Close dismissed the notice on show")
        m.onSnapshot(api.snapshot)
        shown.settle()
        assertFalse(shown.nodes().any { textOf(it) == lines.first() }, "the notice is gone")
    }

    /** Every line of the notice in the plain ink, the first too: it says what happened, it is not a fault. */
    @Test
    fun everyLineOfTheNoticeIsInThePlainInkTheFirstToo() {
        val (api, m) = openUnderTheLongestNotice()
        val lines = policyWipeLines(assertNotNull(api.notice)).map { it.shown() }
        val shown = draw(m)
        for (line in lines) {
            val color = shown.colorOf(line)
            assertEquals(shown.scheme.onSurface, color, "\"$line\" in the plain ink")
            assertTrue(color != shown.scheme.error, "\"$line\" not in the error colour")
        }
    }

    private companion object {
        fun textOf(n: SemanticsNode): String? =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
                .replace(ZERO_WIDTH_SPACE.toString(), "").takeIf { it.isNotBlank() }

        /** Where the node's top lies, uncut: its position in the drawing. */
        fun SemanticsNode.unclippedTop(): Float = positionInRoot.y

        /** The passkey switch as this debug build generated it (its resource values file, which the test task names). */
        fun buildsPasskeySwitch(): Boolean {
            val path = assertNotNull(System.getProperty("andvari.debugResValues"), "the test task names the debug build's resource values")
            val value = Regex("""<bool name="passkeys_switch">(true|false)</bool>""").find(File(path).readText())?.groupValues?.get(1)
            return assertNotNull(value, "the debug build's resource values hold the passkey switch").toBooleanStrict()
        }
    }
}
