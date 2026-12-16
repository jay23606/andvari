package io.silencelen.andvari.app.trust

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.UpdateDrawing.Companion.press
import io.silencelen.andvari.app.trust.UpdateDrawing.Companion.pressOf
import io.silencelen.andvari.app.trust.UpdateDrawing.Companion.scrollerOf
import io.silencelen.andvari.app.trust.UpdateDrawing.Companion.wholeOnScreen
import io.silencelen.andvari.app.trust.UpdateNoticeScreenSeam.Line
import io.silencelen.andvari.app.update.AndroidUpdateNotice
import io.silencelen.andvari.app.update.AndroidUpdateState
import io.silencelen.andvari.app.update.AndroidUpdateStore
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.fake.FakeScene
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The new-version notice at the top of the vault's list, drawn over the app's fake scenes on a small phone (360 x 640
 * dp) with real text measurement: one sentence in the plain ink with two presses, only for an offer; nothing for any
 * other state; set aside for that one version only; beside "this server needs a newer andvari" and beside the fork card,
 * never hiding them or hidden by them; wrapping whole at the largest text with both presses reachable.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UpdateNoticeOnTheVaultTest {
    private val seam = UpdateNoticeScreenSeam

    /** Nothing a test drew outlives it (see [UpdateDrawing.closeAll]). */
    @After fun closeTheDrawings() = UpdateDrawing.closeAll()

    private fun sentence(version: String, page: String = OFFER_PAGE) = seam.said(Line.SENTENCE, version, page)

    /** The words of every update line, each split at its slots: a drawn text holding all of one line's parts says it. */
    private fun saysAnUpdateLine(text: String): Boolean = Line.entries.any { line ->
        val parts = assertNotNull(seam.words(line), "$line has its words").split(Regex("""\{\d+\}""")).map { it.trim() }.filter { it.length >= 4 }
        parts.isNotEmpty() && parts.all { it in text }
    }

    private fun quietAtTheList(state: AndroidUpdateState) {
        assertNotNull(seam.words(Line.SENTENCE), "the notice's words exist, so their absence means something")
        val (api, m) = updateScene()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        val updates = FakeUpdates(state)
        val shown = UpdateDrawing(m, updates, MemorySetAside())
        // The list is on show: its search field's label is drawn.
        assertTrue(shown.texts().any { it == UiText.ph(Placeholder.VAULT_SEARCH).shown() }, "the vault's list is on show: ${shown.texts()}")
        assertEquals(emptyList(), shown.texts().filter { saysAnUpdateLine(it) }, "$state says nothing at the top of the vault")
        assertEquals(0, updates.openCalls)
    }

    @Test fun nothingAskedSaysNothingAtTheList() = quietAtTheList(AndroidUpdateState.NotAsked)

    @Test fun aCheckThatIsOffSaysNothingAtTheList() = quietAtTheList(AndroidUpdateState.Disabled)

    @Test fun upToDateSaysNothingAtTheList() = quietAtTheList(AndroidUpdateState.UpToDate("2026-12-01T00:00:00Z"))

    @Test fun anOldListSaysNothingAtTheList() = quietAtTheList(AndroidUpdateState.Stale("2025-01-01T00:00:00Z"))

    @Test fun anUnverifiedListSaysNothingAtTheList() = quietAtTheList(AndroidUpdateState.Unverified)

    @Test fun noAnswerSaysNothingAtTheList() = quietAtTheList(AndroidUpdateState.Unreachable)

    @Test
    fun anOfferIsOneCalmSentenceWithItsTwoPressesAboveTheListsSearch() {
        val (_, m) = updateScene()
        val updates = FakeUpdates(offer("1.4.0"))
        val shown = UpdateDrawing(m, updates, MemorySetAside())
        val body = shown.node(sentence("1.4.0"))
        val open = shown.node(seam.said(Line.OPEN_PAGE))
        val skip = shown.node(seam.said(Line.SKIP))
        // Above the content it is about: the list's search field stands under it, and the presses under the sentence.
        val search = shown.node(UiText.ph(Placeholder.VAULT_SEARCH).shown())
        assertTrue(body.positionInRoot.y < search.positionInRoot.y, "the notice stands above the list's search")
        assertTrue(open.positionInRoot.y >= body.boundsInRoot.bottom - 1f && skip.positionInRoot.y >= body.boundsInRoot.bottom - 1f, "its presses under it")
        // The set-aside press says what it sets aside to a screen reader.
        val spoken = pressOf(skip).config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals(listOf(seam.said(Line.SKIP_SPOKEN, "1.4.0")), spoken, "the set-aside press's spoken label")
        // Polite, never assertive: it arrives after the unlock, it is no alarm.
        val region = generateSequence(body) { it.parent }.mapNotNull { it.config.getOrNull(SemanticsProperties.LiveRegion) }.firstOrNull()
        assertEquals(LiveRegionMode.Polite, region, "a polite live region")
        assertEquals(0, updates.openCalls, "nothing opens by itself")
    }

    @Test
    fun theDownloadPressCallsTheNoticesActionOnceAndARefusedBrowserGivesTheQuietLine() {
        val (_, m) = updateScene()
        val updates = FakeUpdates(offer("1.4.0"), opens = false)
        val shown = UpdateDrawing(m, updates, MemorySetAside())
        assertTrue(shown.all(seam.said(Line.NO_BROWSER)).isEmpty(), "no such line before the press")
        press(shown.node(seam.said(Line.OPEN_PAGE)))
        shown.settle()
        assertEquals(1, updates.openCalls, "one press, one call")
        val line = shown.node(seam.said(Line.NO_BROWSER))
        assertEquals(shown.scheme.onSurfaceVariant, shown.colorOf(seam.said(Line.NO_BROWSER)), "a quiet line, never the error colour")
        assertTrue(line.positionInRoot.y >= shown.node(seam.said(Line.OPEN_PAGE)).boundsInRoot.bottom - 1f, "under the presses")
        shown.node(sentence("1.4.0"))
        // A browser that takes the address on the next press: the line goes.
        updates.opens = true
        press(shown.node(seam.said(Line.OPEN_PAGE)))
        shown.settle()
        assertEquals(2, updates.openCalls)
        assertTrue(shown.all(seam.said(Line.NO_BROWSER)).isEmpty(), "the line goes once a browser took it")
    }

    @Test
    fun theShownAddressIsSelectableAndIsTheOneTheNoticeOpens() {
        val (_, m) = updateScene()
        val page = "https://andvaripass.com/downloads/android"
        val opened = mutableListOf<String>()
        val store = object : AndroidUpdateStore {
            override val floor = 0L
            override fun keepFloor(seq: Long) {}
            override val lastCheckMs: Long? = null
            override fun keepLastCheck(atMs: Long) {}
        }
        val notice = AndroidUpdateNotice(store, { offer("1.4.0", page) }, { opened += it; false })
        assertTrue(notice.checkIfDue("https://vault.example"))
        val shown = UpdateDrawing(m, notice, MemorySetAside())
        // Drawn exactly: the address's own characters, nothing put between them (a copy must open as it is).
        val body = shown.node(sentence("1.4.0", page))
        assertTrue(page in assertNotNull(UpdateDrawing.textOf(body)), "the address as the notice holds it")
        // Selectable: the sentence stands in a selection container (the container takes the focus, it is no press).
        val container = generateSequence(body.parent) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) != null }
        assertNotNull(container, "the sentence can be selected and copied")
        assertTrue(container.config.getOrNull(SemanticsActions.OnClick) == null, "the container is not a press")
        val code = java.io.File("src/main/kotlin/io/silencelen/andvari/app/trust/${seam.SCREEN_FILE}").readText()
        assertTrue("SelectionContainer {" in code, "a selection container, as the server's address in Settings")
        // The press opens that same address, and a refused browser says to copy it from above.
        press(shown.node(seam.said(Line.OPEN_PAGE)))
        shown.settle()
        assertEquals(listOf(page), opened, "the address opened is the address shown")
        assertTrue(shown.node(seam.said(Line.NO_BROWSER)).positionInRoot.y > body.positionInRoot.y, "the address is above the line that points at it")
    }

    @Test
    fun aSetAsideHidesThatVersionAgainAndAStrictlyNewerOneShows() {
        val (_, m) = updateScene()
        val kept = MemorySetAside()
        val updates = FakeUpdates(offer("1.4.0"))
        val first = UpdateDrawing(m, updates, kept)
        press(first.node(seam.said(Line.SKIP)))
        first.settle()
        assertEquals("1.4.0", kept.version, "that one version is set aside")
        assertTrue(first.all(sentence("1.4.0")).isEmpty(), "the notice goes at once")
        // Drawn again (a new start of the screen over the same kept set-aside): the same version stays hidden.
        val again = UpdateDrawing(m, updates, kept)
        assertTrue(again.all(sentence("1.4.0")).isEmpty(), "the same version is not offered again")
        assertTrue(again.all(seam.said(Line.SKIP)).isEmpty())
        // A strictly newer version comes: shown, with its own set-aside press.
        updates.flow.value = offer("1.4.1")
        again.settle()
        again.node(sentence("1.4.1"))
        again.node(seam.said(Line.SKIP))
        assertEquals("1.4.0", kept.version, "nothing was set aside by showing it")
    }

    /** The open vault with "this server needs a newer andvari" standing, as the desktop's twin test raises it. */
    private fun requiredScene(): Pair<io.silencelen.andvari.core.app.fake.FakeAppApi, TrustModel> {
        val (api, m) = updateScene()
        val server = assertNotNull(api.script.server(assertNotNull(api.snapshot.instance).label.origin))
        server.tooNewForThisBuild = true
        m.run({ vaults.createVault("Trips") })
        m.onSnapshot(api.snapshot)
        assertTrue(m.updateNoticeOn(api.snapshot), "the requirement stands")
        return api to m
    }

    @Test
    fun besideTheServersRequirementBothStandTheRequirementFirstAndNoSetAside() {
        val (api, m) = requiredScene()
        assertTrue(seam.required(m, api.snapshot), "the screen reads the requirement")
        // Set aside earlier: shown again while the requirement stands, with no set-aside press.
        val shown = UpdateDrawing(m, FakeUpdates(offer("1.4.0")), MemorySetAside("1.4.0"))
        val required = shown.node(UiText.ph(Placeholder.UPDATE_REQUIRED).shown())
        val body = shown.node(sentence("1.4.0"))
        assertTrue(required.positionInRoot.y < body.positionInRoot.y, "the requirement first")
        shown.node(seam.said(Line.OPEN_PAGE))
        assertTrue(shown.all(seam.said(Line.SKIP)).isEmpty(), "no set-aside press while the requirement stands")
        assertEquals(shown.scheme.onSurface, shown.colorOf(sentence("1.4.0")), "the offer stays in the plain ink")
    }

    @Test
    fun besideTheStoreBuildsUpdateCardBothStandTheCardFirstAndNoSetAside() {
        val (api, m) = updateScene(FakeScene.CARD_UPDATE_ANDVARI)
        val card = assertIs<InstanceCardState.UpdateAndvari>(assertNotNull(api.snapshot.instance).card)
        assertTrue(seam.required(m, api.snapshot), "the store build's card says the same fact")
        val shown = UpdateDrawing(m, FakeUpdates(offer("1.4.0")), MemorySetAside("1.4.0"))
        val cardLine = shown.node(UiText.of(card.sentence).shown())
        val body = shown.node(sentence("1.4.0"))
        assertTrue(cardLine.positionInRoot.y < body.positionInRoot.y, "the card first")
        assertTrue(shown.all(seam.said(Line.SKIP)).isEmpty(), "no set-aside press while the card stands")
    }

    @Test
    fun besideTheForkCardBothStandTheWarningFirst() {
        val (api, m) = updateScene(FakeScene.CARD_STOPPED)
        assertIs<InstanceCardState.Stopped>(assertNotNull(api.snapshot.instance).card)
        val shown = UpdateDrawing(m, FakeUpdates(offer("1.4.0")), MemorySetAside())
        val fork = shown.node(UiText.of(CopyKey.CARD_FORK).shown())
        val body = shown.node(sentence("1.4.0"))
        assertTrue(fork.positionInRoot.y < body.positionInRoot.y, "the safety warning first, never hidden")
        assertEquals(shown.scheme.error, shown.colorOf(UiText.of(CopyKey.CARD_FORK).shown()), "the warning keeps its colour")
        assertEquals(shown.scheme.onSurface, shown.colorOf(sentence("1.4.0")), "the offer stays calm beside it")
    }

    @Test
    fun atTheLargestTextTheSentenceWrapsWholeAndBothPressesCanBeReachedAndPressed() {
        val (_, m) = updateScene()
        val page = "https://andvaripass.com/downloads/android/andvari-for-android"
        val updates = FakeUpdates(offer("1.40.12", page))
        val shown = UpdateDrawing(m, updates, MemorySetAside(), fontScale = 2f)
        val text = sentence("1.40.12", page)
        val layout = shown.layout(text)
        assertTrue(layout.lineCount > 1, "it wraps at this size")
        for (i in 0 until layout.lineCount) assertFalse(layout.isLineEllipsized(i), "line $i is whole")
        assertFalse(layout.hasVisualOverflow, "nothing of it is cut")
        val height = shown.height()
        val minTap = 48f * shown.pxPerDp - 0.5f
        for (words in listOf(seam.said(Line.OPEN_PAGE), seam.said(Line.SKIP))) {
            var n = shown.node(words)
            var tries = 0
            while (!wholeOnScreen(pressOf(n), height) && tries < 20) {
                val scroller = assertNotNull(scrollerOf(n), "\"$words\" scrolls with the list")
                assertTrue(scroller.config[SemanticsActions.ScrollBy].action!!(0f, height / 4f))
                shown.settle()
                n = shown.node(words)
                tries++
            }
            val p = pressOf(n)
            assertTrue(wholeOnScreen(p, height), "\"$words\" can be scrolled to: ${p.boundsInRoot} in $height")
            assertTrue(p.size.width >= minTap && p.size.height >= minTap, "\"$words\" is at least 48 x 48 dp: ${p.size}")
        }
        press(shown.node(seam.said(Line.OPEN_PAGE)))
        shown.settle()
        assertEquals(1, updates.openCalls, "and pressed, it calls the notice's action")
    }

    private fun inkOf(dark: Boolean): Pair<UpdateDrawing, String> {
        val (_, m) = updateScene()
        val shown = UpdateDrawing(m, FakeUpdates(offer("1.4.0")), MemorySetAside(), dark = dark)
        return shown to sentence("1.4.0")
    }

    @Test
    fun theSentenceIsInThePlainInkInTheLightTheme() {
        val (shown, text) = inkOf(dark = false)
        assertEquals(shown.scheme.onSurface, shown.colorOf(text), "plain ink")
        assertTrue(shown.colorOf(text) != shown.scheme.error && shown.colorOf(text) != shown.scheme.onErrorContainer, "never red")
    }

    @Test
    fun theSentenceIsInThePlainInkInTheDarkTheme() {
        val light = inkOf(dark = false).first.scheme.onSurface
        val (shown, text) = inkOf(dark = true)
        assertTrue(light != shown.scheme.onSurface, "the dark theme was drawn")
        assertEquals(shown.scheme.onSurface, shown.colorOf(text), "plain ink")
        assertTrue(shown.colorOf(text) != shown.scheme.error && shown.colorOf(text) != shown.scheme.onErrorContainer, "never red")
    }

    @Test
    fun theNoticeStandsOnTheListOnlyNotOnAnItemNorOnSharing() {
        assertNotNull(seam.words(Line.SENTENCE), "the notice's words exist, so their absence means something")
        val (_, m) = updateScene()
        val onEditor = UpdateDrawing(m, FakeUpdates(offer("1.4.0")), MemorySetAside(), view = FirstVaultView(editKind = "login"))
        assertTrue(onEditor.texts().none { it == UiText.ph(Placeholder.VAULT_SEARCH).shown() }, "the editor is on show, not the list")
        assertTrue(onEditor.all(sentence("1.4.0")).isEmpty(), "not on an item's editor: ${onEditor.texts()}")
        val (_, m2) = updateScene()
        val onSharing = UpdateDrawing(m2, FakeUpdates(offer("1.4.0")), MemorySetAside(), page = SignedInPage.SHARING)
        assertTrue(onSharing.all(sentence("1.4.0")).isEmpty(), "not on Sharing")
        // On the list it is drawn (so the two above are absences of a drawn notice, not of a notice at all).
        val (_, m3) = updateScene()
        UpdateDrawing(m3, FakeUpdates(offer("1.4.0")), MemorySetAside()).node(sentence("1.4.0"))
    }
}
