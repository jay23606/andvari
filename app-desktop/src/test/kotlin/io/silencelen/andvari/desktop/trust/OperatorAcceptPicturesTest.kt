package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.OperatorAcceptance
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pictures of the card where an account that is not the operator accepts becoming the operator: the whole window on the
 * Settings page, scrolled so the card stands at the top, at the desktop's smallest window (480 by 600) and a usual one
 * (1000 by 760), light and dark. Before the press and with the acceptance made (both over the shared code's real engine,
 * so the acceptance is a real one, at its real length), one refusal (an owner of shared vaults on a public server), and
 * a change of the server's kind (the question in the server's card at the head of the page, the card's line and its
 * dimmed press), that last one also as the whole page in one frame, and the frame just after the press that found such
 * a change, with the question brought into view.
 *
 * Written to `app-desktop/build/desktop-screens/operator-accept/<theme>-<size>-<name>.png`, each with `.lines.tsv` beside
 * it listing the lines inside the frame (top, left, right, words). Nothing here compares images.
 */
class OperatorAcceptPicturesTest {
    private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "operator-accept")
    private val modes = listOf(ThemeMode.Light, ThemeMode.Dark)
    private val sizes = listOf(
        Triple("small", AcceptPageScene.SMALL_W, AcceptPageScene.SMALL_H),
        Triple("usual", AcceptPageScene.USUAL_W, AcceptPageScene.USUAL_H),
    )
    private val settings = UiText.ph(Placeholder.SETTINGS).shown()
    private val title = UiText.ph(Placeholder.OP_ACCEPT_TITLE).shown()
    private val make = UiText.ph(Placeholder.OP_ACCEPT_MAKE).shown()

    /** Each theme and size: the window over [m] on the Settings page, scrolled to the card, given to [shoot]. */
    private fun everyFrame(m: TrustModel, shoot: (AcceptPageScene, String) -> Unit) {
        for (mode in modes) for ((size, w, h) in sizes) {
            AcceptPageScene(m, mode, w, h).use { page ->
                page.press(settings)
                page.scrollTo(title)
                shoot(page, "${mode.storeValue}-$size")
            }
        }
    }

    private fun file(name: String) = File(outDir, "$name.png")

    @Test
    fun beforeAndMadeOverTheRealEngine() {
        val crashes = ArrayList<Throwable>()
        val e = AcceptPageScene.engineWithAnAccount(crashes)
        try {
            everyFrame(e.model) { page, at ->
                assertEquals(false, page.dimmed(make), "the press is lit before")
                page.picture(file("$at-before"))
            }
            runBlocking { assertNotNull(e.model.operator.makeAcceptance()).join() }
            e.model.onSnapshot(e.api.snapshot)
            val made = assertIs<OperatorAcceptance.Made>(e.model.operator.acceptance.value, "${e.model.operator.acceptance.value}")
            assertTrue(made.text.length > 400, "a real acceptance: ${made.text.length} characters")
            everyFrame(e.model) { page, at ->
                val text = assertNotNull(page.bounds(made.text), "the acceptance is drawn: ${page.lines()}")
                assertTrue(text.left >= 0f && text.right <= page.width, "drawn inside the window, never cut: $text")
                page.picture(file("$at-made"))
                // Where the card is taller than the window, the rest of it too: the acceptance's last line and the presses.
                val last = page.at(assertNotNull(page.presses(make).singleOrNull()))
                if (last.bottom > page.height) {
                    page.scrollTo(acceptanceMadeLine(made).shown())
                    page.picture(file("$at-made-rest"))
                }
            }
            assertTrue(crashes.isEmpty(), "$crashes")
        } finally {
            e.api.close()
        }
    }

    @Test
    fun oneRefusalAnOwnerOfSharedVaultsOnAPublicServer() {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        assertNotNull(m.operator.makeAcceptance())
        assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
        val owns = UiText.ph(Placeholder.OP_ACCEPT_OWNS_SHARED).shown()
        everyFrame(m) { page, at ->
            assertTrue(page.seen().any { it.second == owns }, "the refusal is in the frame: ${page.seen()}")
            page.picture(file("$at-owns-shared"))
        }
    }

    @Test
    fun aChangeOfKindTheQuestionAboveTheCardsLineAndItsDimmedPress() {
        val api = FakeScenes.desktopAt(FakeScene.CARD_KIND_CHANGED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        // A press made before this computer knew of the change, as on the real engine, where the press's own check
        // finds it: nothing made, and the card's line says so.
        assertNotNull(m.operator.makeAcceptance())
        assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
        val goOn = UiText.approved("GATE_TITLE_KIND_CHANGE.button0").shown()
        val none = UiText.ph(Placeholder.OP_ACCEPT_NONE_MADE).shown()
        for (mode in modes) for ((size, w, h) in sizes) {
            val at = "${mode.storeValue}-$size"
            val tall = AcceptPageScene(m, mode, w, h).use { page ->
                page.press(settings)
                assertEquals(true, page.dimmed(make))
                assertEquals(1, page.presses(goOn).size, "${page.lines()}")
                page.scrollTo(title)
                page.picture(file("$at-kind-changed"))
                h + page.overflow().toInt()
            }
            // The whole page in one frame: the question at its head, the card's line and its dimmed press below.
            AcceptPageScene(m, mode, w, tall).use { page ->
                page.press(settings)
                val seen = page.seen().map { it.second }
                assertTrue(seen.contains(goOn) && seen.contains(none) && seen.contains(make), "all in one frame: $seen")
                assertEquals(true, page.dimmed(make))
                page.picture(file("$at-kind-changed-whole"))
            }
        }
    }

    /**
     * The frame just after "Make my acceptance" is pressed, where the press itself found a change of the server's kind
     * (as on the real engine): the page, scrolled down to the card before the press, has brought the question at its
     * head into view.
     */
    @Test
    fun aChangeOfKindFoundAtThePressTheFrameJustAfterThePress() {
        val goOn = UiText.approved("GATE_TITLE_KIND_CHANGE.button0").shown()
        for (mode in modes) for ((size, w, h) in sizes) {
            val api = AcceptPageScene.kindChangeFoundAtThePress()
            val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
            AcceptPageScene(m, mode, w, h).use { page ->
                page.press(settings)
                page.scrollTo(title)
                assertEquals(false, page.dimmed(make))
                page.press(make)
                m.onSnapshot(api.snapshot)
                page.render(frames = 40)
                assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
                assertTrue(page.seen().any { it.second == goOn }, "the question is in the frame: ${page.seen()}")
                page.picture(file("${mode.storeValue}-$size-kind-changed-after-make"))
            }
        }
    }
}
