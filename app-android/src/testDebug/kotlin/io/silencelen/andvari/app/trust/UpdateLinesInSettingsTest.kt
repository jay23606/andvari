package io.silencelen.andvari.app.trust

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.UpdateDrawing.Companion.press
import io.silencelen.andvari.app.trust.UpdateNoticeScreenSeam.Line
import io.silencelen.andvari.app.update.AndroidUpdateState
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Settings' update lines, drawn over the open account: at its foot, above Lock, one quiet line per state that has one
 * (an old list, a list that did not verify, no answer), nothing for the others, never "up to date"; and while a version
 * is offered, set aside or not, the notice's own sentence as a quiet line with its quiet download press.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UpdateLinesInSettingsTest {
    private val seam = UpdateNoticeScreenSeam

    /** Nothing a test drew outlives it (see [UpdateDrawing.closeAll]). */
    @After fun closeTheDrawings() = UpdateDrawing.closeAll()

    /** Every update line's words, filled where they have slots as the tests' offers fill them. */
    private fun allLines(version: String = "1.4.0"): List<String> = listOf(
        seam.said(Line.SENTENCE, version, OFFER_PAGE), seam.said(Line.OPEN_PAGE), seam.said(Line.SKIP),
        seam.said(Line.NO_BROWSER), seam.said(Line.NOT_VERIFIED), seam.said(Line.COULD_NOT_CHECK), seam.said(Line.LIST_OLD),
    )

    private fun settings(state: AndroidUpdateState, setAside: SetAside = MemorySetAside(), opens: Boolean = true): Pair<UpdateDrawing, FakeUpdates> {
        val (_, m) = updateScene()
        val updates = FakeUpdates(state, opens)
        val shown = UpdateDrawing(m, updates, setAside, page = SignedInPage.SETTINGS)
        assertTrue(shown.texts().any { it == UiText.ph(Placeholder.LOCK).shown() }, "Settings is on show: ${shown.texts()}")
        return shown to updates
    }

    /** [line] drawn once, quiet, at the foot of Settings (above Lock), and no other update line. */
    private fun oneQuietLine(state: AndroidUpdateState, line: Line, setAside: SetAside = MemorySetAside()) {
        val words = seam.said(line)
        assertNotNull(seam.words(line), "$line has its words")
        val (shown, _) = settings(state, setAside)
        val node = shown.node(words)
        assertEquals(shown.scheme.onSurfaceVariant, shown.colorOf(words), "muted, never the error colour")
        assertTrue(node.positionInRoot.y < shown.node(UiText.ph(Placeholder.LOCK).shown()).positionInRoot.y, "at the foot of Settings, above Lock")
        assertEquals(listOf(words), shown.texts().filter { it in allLines() }, "one update line, no other")
    }

    @Test fun anOldListIsOneQuietLine() = oneQuietLine(AndroidUpdateState.Stale("2025-01-01T00:00:00Z"), Line.LIST_OLD)

    @Test fun anUnverifiedListIsOneQuietLine() = oneQuietLine(AndroidUpdateState.Unverified, Line.NOT_VERIFIED)

    @Test fun noAnswerIsOneQuietLine() = oneQuietLine(AndroidUpdateState.Unreachable, Line.COULD_NOT_CHECK)

    @Test
    fun aSetAsideNeverHidesTheQuietLines() {
        // A version set aside, far ahead of anything: the lines about the check still stand.
        oneQuietLine(AndroidUpdateState.Stale("2025-01-01T00:00:00Z"), Line.LIST_OLD, MemorySetAside("99.0.0"))
        oneQuietLine(AndroidUpdateState.Unverified, Line.NOT_VERIFIED, MemorySetAside("99.0.0"))
        oneQuietLine(AndroidUpdateState.Unreachable, Line.COULD_NOT_CHECK, MemorySetAside("99.0.0"))
    }

    private fun noLine(state: AndroidUpdateState) {
        for (line in Line.entries) assertNotNull(seam.words(line), "$line has its words, so their absence means something")
        val (shown, _) = settings(state)
        assertEquals(emptyList(), shown.texts().filter { it in allLines() }, "$state: Settings says nothing of updates")
    }

    @Test fun nothingAskedSaysNothingInSettings() = noLine(AndroidUpdateState.NotAsked)

    @Test fun aCheckThatIsOffSaysNothingInSettings() = noLine(AndroidUpdateState.Disabled)

    @Test fun upToDateSaysNothingInSettings() = noLine(AndroidUpdateState.UpToDate("2026-12-01T00:00:00Z"))

    private fun offerInSettings(setAside: SetAside) {
        val text = seam.said(Line.SENTENCE, "1.4.0", OFFER_PAGE)
        val (shown, updates) = settings(offer("1.4.0"), setAside)
        val body = shown.node(text)
        assertEquals(shown.scheme.onSurfaceVariant, shown.colorOf(text), "the notice's sentence, as a quiet line")
        assertTrue(body.positionInRoot.y < shown.node(UiText.ph(Placeholder.LOCK).shown()).positionInRoot.y, "at the foot of Settings, above Lock")
        val open = shown.node(seam.said(Line.OPEN_PAGE))
        assertTrue(open.positionInRoot.y >= body.boundsInRoot.bottom - 1f, "its press under it")
        assertTrue(shown.all(seam.said(Line.SKIP)).isEmpty(), "no set-aside press in Settings")
        val focusable = generateSequence(body.parent) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) != null }
        assertNotNull(focusable, "the address can be selected here too")
        press(open)
        shown.settle()
        assertEquals(1, updates.openCalls, "the same action as the notice's press")
    }

    @Test
    fun anOfferIsTheNoticesSentenceWithItsQuietPress() {
        val kept = MemorySetAside()
        offerInSettings(kept)
        assertEquals(null, kept.version, "Settings sets nothing aside")
    }

    @Test
    fun anOfferSetAsideStillStandsInSettings() {
        val kept = MemorySetAside("1.4.0")
        offerInSettings(kept)
        assertEquals("1.4.0", kept.version, "Settings never changes the set-aside")
    }

    @Test
    fun aRefusedBrowserInSettingsGivesTheQuietLine() {
        val (shown, updates) = settings(offer("1.4.0"), opens = false)
        val line = seam.said(Line.NO_BROWSER)
        press(shown.node(seam.said(Line.OPEN_PAGE)))
        shown.settle()
        assertEquals(1, updates.openCalls)
        shown.node(line)
        assertEquals(shown.scheme.onSurfaceVariant, shown.colorOf(line), "quiet, never the error colour")
        assertTrue(shown.node(line).positionInRoot.y > shown.node(seam.said(Line.SENTENCE, "1.4.0", OFFER_PAGE)).positionInRoot.y, "under the address it points at")
    }
}
