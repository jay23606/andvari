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
import io.silencelen.andvari.app.update.AndroidUpdateState
import io.silencelen.andvari.app.update.AndroidUpdates
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The tests' set-aside: the one version the person set aside, or null. */
internal interface SetAside {
    val version: String?

    fun setAside(version: String)
}

/** A set-aside held in memory, as long as the test holds it. */
internal class MemorySetAside(override var version: String? = null) : SetAside {
    override fun setAside(version: String) {
        this.version = version
    }
}

/** The update notice's interface over a state the test sets, its one action counted; [opens] is what a browser answers. */
internal class FakeUpdates(start: AndroidUpdateState, var opens: Boolean = true) : AndroidUpdates {
    val flow = MutableStateFlow(start)
    override val state: StateFlow<AndroidUpdateState> get() = flow
    var openCalls = 0
        private set

    override fun openDownload(): Boolean {
        openCalls++
        return opens && flow.value is AndroidUpdateState.Available
    }
}

/** The address the tests' offers name: a page on the publisher's site, as the signed list gives it. */
internal const val OFFER_PAGE = "https://andvaripass.com/downloads"

internal fun offer(version: String, page: String = OFFER_PAGE) = AndroidUpdateState.Available(version, page, "2026-12-01T00:00:00Z")

/** Every state but [AndroidUpdateState.Available], each once. */
internal val QUIET_STATES: List<AndroidUpdateState> = listOf(
    AndroidUpdateState.NotAsked,
    AndroidUpdateState.Disabled,
    AndroidUpdateState.UpToDate("2026-12-01T00:00:00Z"),
    AndroidUpdateState.Stale("2025-01-01T00:00:00Z"),
    AndroidUpdateState.Unverified,
    AndroidUpdateState.Unreachable,
)

/** The open account over a fake scene, and the app's model over it, as the other drawn tests make them. */
internal fun updateScene(scene: FakeScene = FakeScene.VAULTS): Pair<FakeAppApi, TrustModel> {
    val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
    val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
    return api to m
}

/**
 * The app drawn over [m] with the notice's parts provided through the seam, on a small phone (the test class's own
 * qualifiers) at [fontScale], light or [dark], opening on [page] and [view] where given. Read as a screen reader reads it.
 */
internal class UpdateDrawing(
    m: TrustModel,
    updates: AndroidUpdates,
    setAside: SetAside,
    fontScale: Float = 1f,
    dark: Boolean = false,
    page: SignedInPage? = null,
    view: FirstVaultView? = null,
) {
    val scheme: ColorScheme
    val pxPerDp: Float
    private val activity: ComponentActivity

    init {
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        drawnInThisTest += controller
        activity = controller.get()
        var drawnScheme: ColorScheme? = null
        var density = 0f
        activity.setContent {
            val d = LocalDensity.current
            density = d.density
            CompositionLocalProvider(
                LocalContext provides UpdateDrawingWords(activity),
                LocalDensity provides Density(d.density, fontScale),
                LocalFirstPage provides page,
                LocalFirstVaultView provides view,
            ) {
                AndvariTheme {
                    drawnScheme = MaterialTheme.colorScheme
                    UpdateNoticeScreenSeam.Provide(updates, setAside, m) { TrustApp(m) }
                }
            }
        }
        repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        scheme = assertNotNull(drawnScheme, "the theme composed")
        pxPerDp = density
        settle()
    }

    private fun roots(v: View): List<RootForTest> = buildList {
        if (v is RootForTest) add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
    }

    private fun root(): RootForTest = roots(activity.window.decorView).single()

    /** Lets the frames run, then lays the drawing out, as the phone does before it draws. */
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    fun settle() {
        repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        root().measureAndLayoutForTest()
    }

    /** Every node drawn now, unmerged (a press's words are a node of their own under the press). */
    fun nodes(): List<SemanticsNode> = root().semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)

    /** Every text drawn now, exactly as drawn. */
    fun texts(): List<String> = nodes().mapNotNull { textOf(it) }

    /** The height of the app's drawing, in pixels. */
    fun height(): Int = root().semanticsOwner.rootSemanticsNode.size.height

    /** The nodes that draw exactly [line]. */
    fun all(line: String): List<SemanticsNode> = nodes().filter { textOf(it) == line }

    /** The one node that draws exactly [line]. */
    fun node(line: String): SemanticsNode {
        val found = all(line)
        assertEquals(1, found.size, "one node draws \"$line\"; drawn: ${texts()}")
        return found.single()
    }

    /** How [line] is laid out where it is drawn. */
    fun layout(line: String): TextLayoutResult {
        val results = ArrayList<TextLayoutResult>()
        val get = assertNotNull(node(line).config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "\"$line\" is laid out text")
        assertTrue(get(results), "\"$line\" has its layout")
        return results.first()
    }

    /** The colour [line] is drawn in. */
    fun colorOf(line: String) = layout(line).layoutInput.style.color

    companion object {
        /** The drawings made in the running test, until [closeAll]. */
        private val drawnInThisTest = mutableListOf<ActivityController<ComponentActivity>>()

        /**
         * Ends every drawing of the running test: its window destroyed (its composition and recomposer go with it), then
         * the frames run, so nothing posted to Compose's main-thread dispatcher is left waiting when the test ends. That
         * dispatcher is one per test process: a test that ended with a dispatch pending (its message and frame callback
         * dropped between tests) would leave it waiting for good, and no later test's drawing would redraw. Each drawn
         * test class calls this after every test.
         */
        fun closeAll() {
            try {
                drawnInThisTest.forEach { it.pause().stop().destroy() }
            } finally {
                drawnInThisTest.clear()
                repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            }
        }

        fun textOf(n: SemanticsNode): String? =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.takeIf { it.isNotBlank() }

        /** The press whose words [words] are: the nearest node above them that takes a click. */
        fun pressOf(words: SemanticsNode): SemanticsNode =
            assertNotNull(generateSequence(words) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null }, "a press")

        /** Presses [words]' press once. */
        fun press(words: SemanticsNode) = assertTrue(pressOf(words).config[SemanticsActions.OnClick].action!!(), "the press took the click")

        /** The nearest node above [n] that scrolls up and down. */
        fun scrollerOf(n: SemanticsNode): SemanticsNode? =
            generateSequence(n.parent) { it.parent }.firstOrNull {
                it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null && it.config.getOrNull(SemanticsActions.ScrollBy) != null
            }

        /** Wholly on screen: not cut by anything around it, and inside the app's drawing. */
        fun wholeOnScreen(n: SemanticsNode, height: Int): Boolean {
            val b = n.boundsInRoot
            return b.top >= 0f && b.bottom <= height.toFloat() && b.height >= n.size.height - 0.5f && n.size.height > 0
        }
    }
}

/**
 * The words the Material library looks up are not compiled into this module's unit tests: an empty text here. Nor is
 * the drawn name of the vault's top bar: a blank picture of one pixel stands in for it. Nor are the build's own resource
 * values: the passkey switch reads as the value this debug build generated for it. As the other drawn tests of the app.
 */
internal class UpdateDrawingWords(base: Context) : ContextWrapper(base) {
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

    private companion object {
        /** The passkey switch as this debug build generated it (its resource values file, which the test task names). */
        fun buildsPasskeySwitch(): Boolean {
            val path = assertNotNull(System.getProperty("andvari.debugResValues"), "the test task names the debug build's resource values")
            val value = Regex("""<bool name="passkeys_switch">(true|false)</bool>""").find(File(path).readText())?.groupValues?.get(1)
            return assertNotNull(value, "the debug build's resource values hold the passkey switch").toBooleanStrict()
        }
    }
}
