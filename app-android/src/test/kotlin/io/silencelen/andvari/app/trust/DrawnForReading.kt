package io.silencelen.andvari.app.trust

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import io.silencelen.andvari.app.AndvariTheme
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A piece of the app drawn in a Robolectric activity at a chosen font scale, read as a screen reader reads it: every
 * node, merged (what is one stop) or not, its words, and its laid-out text. For tests run with real text measurement
 * (`@GraphicsMode(NATIVE)`), so lines wrap as on a phone.
 */
internal class DrawnForReading(fontScale: Float, content: @Composable () -> Unit) {
    val pxPerDp: Float
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

    init {
        var density = 0f
        activity.setContent {
            val d = LocalDensity.current
            density = d.density
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { AndvariTheme { content() } }
        }
        settle()
        pxPerDp = density
    }

    fun settle() {
        repeat(30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
    }

    private fun roots(v: View): List<RootForTest> = buildList {
        if (v is RootForTest) add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
    }

    fun nodes(merged: Boolean): List<SemanticsNode> =
        roots(activity.window.decorView).flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = merged) }

    /** The one unmerged node that draws [line]. */
    fun node(line: String): SemanticsNode {
        val found = nodes(merged = false).filter { textOf(it) == line }
        assertEquals(1, found.size, "one node draws \"$line\"; drawn: ${nodes(merged = false).mapNotNull { textOf(it) }}")
        return found.single()
    }

    /** How [line] is laid out where it is drawn. */
    fun layout(line: String): TextLayoutResult {
        val results = ArrayList<TextLayoutResult>()
        val get = assertNotNull(node(line).config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "\"$line\" is laid out text")
        assertTrue(get(results), "\"$line\" has its layout")
        return results.first()
    }

    companion object {
        fun textOf(n: SemanticsNode): String? =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
    }
}
