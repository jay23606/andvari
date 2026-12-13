package io.silencelen.andvari.app.trust

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import com.silencelen.andvari.R
import io.silencelen.andvari.app.autofill.DatasetBuilder
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ItemSummary
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * At the large text sizes a name is not cut to its first words: a vault row, the vault's own names on the autofill sheets and the
 * autofill dropdown row wrap from font scale 1.5 (a bounded number of lines, still ending in an ellipsis past it), and
 * stay one line at the ordinary sizes. Health's three tabs scroll there, so a word is never split across two lines, and
 * "Turn on" in the quick unlock offer grows with its words instead of clipping them at 2.0. The labels an app gives
 * itself and its installer stay on one line at every size ([AutofillAppNameOneLineTest]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LargeTextRoomTest {
    private fun src(path: String) = File("src/main/kotlin/io/silencelen/andvari/app/$path").readText()

    @Test
    fun aVaultRowsLongNameWrapsFromTheLargeSizesAndStaysOneLineBelow() {
        val row = ItemSummary("l1", LONG_NAME, "login", "jordan", "club.example", false, false, false)
        val large = DrawnForReading(1.5f) { ItemCard(row) {} }.layout(LONG_NAME)
        assertTrue(large.lineCount > 1, "at 1.5 the name wraps: ${large.lineCount} line(s)")
        assertFalse(large.hasVisualOverflow, "and is not cut")
        val ordinary = DrawnForReading(1f) { ItemCard(row) {} }.layout(LONG_NAME)
        assertEquals(1, ordinary.lineCount, "at the ordinary size the row keeps its one line")
    }

    @Test
    fun turnOnGrowsWithItsWordsAtTheLargestText() {
        val words = UiText.ph(Placeholder.TURN_ON).shown()
        for (scale in listOf(1f, 2f)) {
            val drawn = DrawnForReading(scale) { QuickUnlockOfferBody(onTurnOn = {}, onNotNow = {}) }
            val text = drawn.node(words)
            val press = assertNotNull(generateSequence(text) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null }, "a press")
            val laid = drawn.layout(words)
            assertFalse(laid.didOverflowHeight, "at $scale the press holds its words' whole height (${laid.size.height} px of text in a ${press.size.height} px press)")
            assertTrue(press.size.height >= 48 * drawn.pxPerDp - 0.5f, "at $scale the press is at least 48 dp tall")
        }
        assertTrue("heightIn(min = 48.dp)" in src("trust/QuickUnlockOfferSheet.kt"))
        assertFalse(".height(48.dp)" in src("trust/QuickUnlockOfferSheet.kt"), "no fixed height")
    }

    /** A declared field of [o] or of a class above it, by the first of [names] it has; null where it has none. */
    private fun field(o: Any, vararg names: String): Any? {
        var c: Class<*>? = o.javaClass
        while (c != null) {
            for (n in names) {
                val f = runCatching { c.getDeclaredField(n) }.getOrNull() ?: continue
                f.isAccessible = true
                return f.get(o)
            }
            c = c.superclass
        }
        return null
    }

    /**
     * The line limit the row's views are given for [id] on top of their layout, or null where none: read from the
     * remote views' own list of what they set (the layout itself is a compiled resource this module's unit tests do not
     * carry, so the row cannot be inflated here).
     */
    private fun maxLinesSet(rv: android.widget.RemoteViews, id: Int): Int? =
        (field(rv, "mActions") as? List<*>).orEmpty().filterNotNull().mapNotNull { a ->
            if (field(a, "mMethodName", "methodName") == "setMaxLines" && field(a, "mViewId", "viewId") == id) field(a, "mValue", "value") as? Int else null
        }.lastOrNull()

    @Test
    fun theDropdownRowWrapsFromTheLargeSizes() {
        val app = RuntimeEnvironment.getApplication()
        fun lines(scale: Float, id: Int): Int? {
            RuntimeEnvironment.setFontScale(scale)
            assertEquals(scale, app.resources.configuration.fontScale)
            return maxLinesSet(DatasetBuilder.lockedPresentation(app, LONG_NAME), id)
        }
        for (id in listOf(R.id.andvari_autofill_title, R.id.andvari_autofill_subtitle)) {
            assertTrue((lines(1.5f, id) ?: 1) > 1, "at 1.5 the dropdown row's lines wrap")
            assertTrue((lines(2f, id) ?: 1) > 1)
            assertEquals(1, lines(1f, id) ?: 1, "at the ordinary size each keeps one line")
        }
    }

    @Test
    fun theAutofillSheetsVaultNamesWrapFromTheLargeSizesAndTheAppsLabelsDoNot() {
        // Per sheet: the app's and the installer's labels, one line at every size; the vault's own names, wrapping from 1.5.
        val expected = mapOf(
            "AppFillConfirmActivity.kt" to (2 to 2),
            "CardFillConfirmActivity.kt" to (2 to 1),
            "TrustBrowserActivity.kt" to (2 to 0),
            "FillChooserActivity.kt" to (1 to 2),
        )
        for ((f, counts) in expected) {
            val text = src("autofill/$f")
            assertEquals(counts.first, Regex("maxLines = 1, overflow = TextOverflow.Ellipsis").findAll(text).count(), "$f: the app's labels, one line at every size")
            assertEquals(counts.second, Regex("maxLines = nameLines\\(\\), overflow = TextOverflow.Ellipsis").findAll(text).count(), "$f: the vault's names, wrapping from the large sizes")
            assertEquals(counts.first + counts.second, Regex("maxLines = [^ ,)]+[,)]").findAll(text).count(), "$f: no other line limit")
        }
        val row = src("trust/VaultHome.kt").substringAfter("internal fun ItemCard(").substringBefore("\n}\n")
        assertFalse("maxLines = 1, overflow" in row, "the vault row's name and second line")
    }

    @Test
    fun healthsTabsScrollAtTheLargeSizesSoNoWordIsSplit() {
        val panel = src("trust/VaultHealthScreens.kt").substringAfter("internal fun HealthPanel(").substringBefore("\n}\n")
        assertTrue("if (largeFont()) ScrollableTabRow(" in panel, "from the large sizes each tab takes its words' width and the row scrolls")
        assertTrue("TabRow(selectedTabIndex = tab.ordinal)" in panel, "below them the fixed row stays")
    }

    private companion object {
        const val LONG_NAME = "The family streaming service account for the living room"
    }
}
