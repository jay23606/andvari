package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The lock screen after the server ends a session, as drawn in the desktop's window: the line that says the session
 * ended is a state, not a fault, so it is drawn in the quiet colour and centred, on the lock screen and above the copy it
 * leaves open to read; the line for a wrong master password stays in the error colour. The end is the most specific
 * notice, so the policy's keys line is not drawn beside it; the ask's lock after five wrong answers is a security notice
 * and is never hidden: it stands directly under the end's line, centred like it, in the plain colour. Nothing of the
 * vault stays on screen once the lock screen shows.
 *
 * Every run draws the window at its smallest size and at a usual one, light and dark, under
 * `app-desktop/build/desktop-screens/server-end/`, named `<scene>-<size>-<theme>.png`, each with `<name>.lines.tsv`
 * beside it listing every line of text in the picture (its top, its colour, its alignment, then its text).
 */
class ServerEndQuietTest {
    private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "server-end")

    /** One line of text as drawn: where, in which colour and alignment. */
    private class Line(val top: Int, val text: String, val color: Color?, val align: TextAlign?)

    /** One drawing: its lines and the theme's colours it was drawn with. */
    private class Shown(val lines: List<Line>, val scheme: ColorScheme) {
        fun texts(): List<String> = lines.map { it.text }

        fun line(text: String): Line {
            val found = lines.filter { it.text == text }
            assertEquals(1, found.size, "one line draws \"$text\"; drawn: ${texts()}")
            return found.single()
        }
    }

    /** A window over [m] (the app as it runs, or [content] in its place), at [width] × [height], in [mode]. */
    @OptIn(InternalComposeUiApi::class)
    private inner class Window(
        val width: Int,
        val height: Int,
        val mode: ThemeMode,
        content: @Composable () -> Unit,
    ) : AutoCloseable {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private var scheme: ColorScheme? = null
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
                    override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                        override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                            owners += semanticsOwner
                        }

                        override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                            owners -= semanticsOwner
                        }

                        override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                        override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
                    }
                }
            },
            {},
        )
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L

        init {
            scene.setContent {
                AndvariDesktopTheme(mode) {
                    scheme = MaterialTheme.colorScheme
                    Surface { Column(Modifier.fillMaxSize()) { content() } }
                }
            }
        }

        fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

        /** Draws the window, writes `<name>-<size>-<theme>.png` and its lines, and gives what it shows. */
        fun draw(name: String): Shown {
            render()
            val file = "$name-${width}x$height-${mode.storeValue}"
            outDir.mkdirs()
            File(outDir, "$file.png").writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
            val lines = linesNow()
            File(outDir, "$file.lines.tsv").writeText(lines.joinToString("") { "${it.top}\t${it.color}\t${it.align}\t${it.text.replace('\n', ' ')}\n" })
            return Shown(lines, assertNotNull(scheme, "the theme composed"))
        }

        /** Every line of text the window shows now, top to bottom. */
        private fun linesNow(): List<Line> = nodes(merged = false)
            .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < height && b.bottom > 0f } }
            .mapNotNull { n ->
                val text = textOf(n) ?: return@mapNotNull null
                val results = ArrayList<TextLayoutResult>()
                val style = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { get -> if (get(results)) results.firstOrNull()?.layoutInput?.style else null }
                Line(n.boundsInRoot.top.toInt(), text, style?.color, style?.textAlign)
            }
            .sortedBy { it.top }

        /**
         * Waits for the screen to settle after a change made outside it (the model's snapshot, a script call, a press).
         * A change made on this thread reaches the drawing through Compose's global snapshot manager, which hands it on
         * from the window's thread; under load that thread can have taken the change and not yet told the drawing, and
         * the frames then draw the page as it was. So, as RestoreTestKit.Drawn.lines does, it first waits until the
         * window's thread has done all it was given so far; then it draws frames until [ready] holds of the texts on
         * show, for at most [Settle.SETTLE_MS], and fails with what was drawn if it never does; then a few more frames
         * while the scene still has work waiting. The shared [Settle.screen] does it, as for the picture tests.
         */
        fun settle(what: String, ready: (List<String>) -> Boolean) =
            Settle.screen(what, ::render, { linesNow().map { it.text } }, { scene.hasInvalidations() }, ready)

        /** Lets the window compose and lay out a few frames. */
        private fun render() {
            repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
        }

        /** Types [text] into the first field of the window, as a person would, and lets the screen take it. */
        fun type(text: String) {
            val field = nodes(merged = true).firstOrNull { it.config.getOrNull(SemanticsActions.SetText) != null }
            assertNotNull(assertNotNull(field, "a field to type in").config[SemanticsActions.SetText].action).invoke(AnnotatedString(text))
            render()
        }

        /** Presses the first pressable thing that reads [words]. */
        fun press(words: String) {
            val node = nodes(merged = true).firstOrNull { n ->
                n.config.getOrNull(SemanticsActions.OnClick) != null && n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == words }
            }
            assertNotNull(assertNotNull(node, "a press reads \"$words\"").config[SemanticsActions.OnClick].action).invoke()
        }

        override fun close() = scene.close()
    }

    private fun model(api: FakeDesktopAppApi) = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }

    /** A vault open with one login in it, named [ITEM]. */
    private fun openWithItem(): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val c = assertNotNull(api.fakeContent)
        runBlocking {
            c.saveLogin(null, LoginInput(ITEM, "jordan", "pw-a1", listOf("https://club.example"), "", "", false), FakeVaultContent.PERSONAL_VAULT_ID)
            c.syncQuietly()
        }
        return api to model(api)
    }

    /** What a drawing showed wrong: gathered, so that every picture is drawn before the test says so. */
    private val faults = ArrayList<String>()

    private fun expect(ok: Boolean, what: String) {
        if (!ok) faults += what
    }

    private fun expectQuietAndCentred(shown: Shown, text: String, where: String) {
        val line = shown.line(text)
        expect(line.color == shown.scheme.onSurfaceVariant, "$where: \"$text\" in the quiet colour, not ${line.color}")
        expect(line.align == TextAlign.Center, "$where: \"$text\" centred, not ${line.align}")
    }

    /** Above the open copy the line takes the list's alignment: start-aligned, in the quiet colour. */
    private fun expectQuietAndStartAligned(shown: Shown, text: String, where: String) {
        val line = shown.line(text)
        expect(line.color == shown.scheme.onSurfaceVariant, "$where: \"$text\" in the quiet colour, not ${line.color}")
        expect(line.align == TextAlign.Start, "$where: \"$text\" start-aligned, not ${line.align}")
    }

    /** The lock screen's presses after the server's end, top to bottom: the field, Unlock, Sign in again, Sign out. */
    private fun expectPressesInOrder(shown: Shown, where: String) {
        val order = listOf(Placeholder.PASSWORD_FIELD, Placeholder.UNLOCK_BUTTON, Placeholder.SIGN_IN_AGAIN, Placeholder.SIGN_OUT)
            .map { UiText.ph(it).shown() }
        val tops = order.map { words -> shown.lines.filter { it.text == words }.map { it.top } }
        expect(tops.all { it.size == 1 }, "$where: each of $order drawn once: ${shown.texts()}")
        if (tops.all { it.size == 1 }) expect(tops.map { it.single() }.zipWithNext().all { (a, b) -> a < b }, "$where: presses in the order $order, drawn at ${tops.map { it.single() }}")
    }

    /**
     * What an unlock answered, said once in the slot under Unlock (above the presses under it), in the error colour: the
     * desktop says a failure in its error bar, the error container's words.
     */
    private fun expectSaidUnderUnlock(shown: Shown, said: String, where: String) {
        val found = shown.lines.filter { it.text == said }
        expect(found.size == 1, "$where: \"$said\" said once: ${shown.texts()}")
        val line = found.singleOrNull() ?: return
        expect(line.color == shown.scheme.error || line.color == shown.scheme.onErrorContainer, "$where: \"$said\" in the error colour, not ${line.color}")
        val unlock = shown.lines.filter { it.text == UiText.ph(Placeholder.UNLOCK_BUTTON).shown() }.map { it.top }
        val under = listOf(Placeholder.SIGN_IN_AGAIN, Placeholder.SIGN_OUT).map { UiText.ph(it).shown() }
        val next = shown.lines.filter { it.text in under }.minOfOrNull { it.top }
        expect(unlock.size == 1 && line.top > unlock.single() && (next == null || line.top < next), "$where: \"$said\" under Unlock (${unlock}) and above the next press ($next), drawn at ${line.top}")
    }

    /** Types [typed] on the lock screen in [w] and presses Unlock. */
    private fun unlockOnScreen(w: Window, typed: String) {
        w.type(typed)
        w.press(UiText.ph(Placeholder.UNLOCK_BUTTON).shown())
    }

    @Test
    fun anItemOpenThenTheServersEndThenAWrongPasswordThenTheCopyToReadAtTwoSizesLightAndDark() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) for ((width, height) in SIZES) {
            val (api, m) = openWithItem()
            Window(width, height, mode) { TrustApp(m, null, "log") }.use { w ->
                w.draw("1-list")
                w.press(ITEM)
                w.settle("the item open") { ITEM_USERNAME_WORDS in it }
                assertTrue(ITEM in w.draw("2-item-open").texts(), "the item is open")

                api.script.sessionEndedByServer()
                m.onSnapshot(api.snapshot)
                val locked = assertNotNull(api.snapshot.locked)
                assertTrue(locked.signedOutByServer)
                val end = serverEndText(api.snapshot).shown()
                val at = "${width}x$height ${mode.storeValue}"
                w.settle("$at: the lock screen with the end's line") { end in it }
                val lock = w.draw("3-locked-server-ended")
                expectQuietAndCentred(lock, end, at)
                expectPressesInOrder(lock, at)
                assertFalse(lock.texts().any { ITEM in it }, "nothing of the vault behind the lock: ${lock.texts()}")

                // Typed and pressed on the screen, as a person would: the lock screen's own words for a wrong password.
                unlockOnScreen(w, "pw-bad")
                m.onSnapshot(api.snapshot)
                assertEquals(AppPhase.LOCKED, api.snapshot.phase)
                assertNotNull(m.saidOn(api.snapshot), "a wrong master password is answered")
                w.settle("$at: the wrong password said on the lock screen") { WRONG_PASSWORD_WORDS in it }
                val wrongShown = w.draw("4-locked-server-ended-wrong-password")
                expectQuietAndCentred(wrongShown, serverEndText(api.snapshot).shown(), "$at, after a wrong password")
                expectSaidUnderUnlock(wrongShown, WRONG_PASSWORD_WORDS, "$at, after a wrong password")
                assertFalse(wrongShown.texts().any { ITEM in it })

                m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
                m.onSnapshot(api.snapshot)
                assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
                w.settle("$at: the copy to read, the lock screen gone") { serverEndText(api.snapshot).shown() in it && UNLOCK_WORDS !in it }
                val copy = w.draw("5-copy-to-read")
                expectQuietAndStartAligned(copy, serverEndText(api.snapshot).shown(), "$at, the copy to read")
                // One notice over the copy: the list's own line that the server is no longer used here is not drawn beside it.
                val stopped = UiText.ph(Placeholder.SYNC_STOPPED).shown()
                expect(stopped !in copy.texts(), "$at, the copy to read: no second notice beside the end's line: ${copy.texts()}")
            }
        }
        assertEquals(emptyList<String>(), faults, "what the drawings showed wrong")
    }

    /**
     * The list's own line that the server is no longer used here is the one notice over a stopped copy where no end's line
     * stands (the server stopped while the session holds), and is not drawn over the copy the server's end left open.
     */
    @Test
    fun aStoppedCopySaysItsOwnStoppedLineUnlessTheEndsLineStands() {
        val stopped = UiText.ph(Placeholder.SYNC_STOPPED).shown()
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val (api, m) = openWithItem()
            assertNotNull(api.fakeContent, "the vault is open").stopServer()
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
            assertFalse(assertNotNull(api.snapshot.account).signedOutByServer, "no end of the session stands")
            assertTrue(assertNotNull(m.content.value).states.value.serverStopped, "the copy's server is stopped: it is only read")
            val alone = Window(SIZES[0].first, SIZES[0].second, mode) { TrustApp(m, null, "log") }.use { it.draw("9-stopped-copy-no-end") }
            expect(alone.texts().count { it == stopped } == 1, "${mode.storeValue}: the list's stopped line, once: ${alone.texts()}")

            val (ended, em) = openWithItem()
            ended.script.sessionEndedByServer()
            em.onSnapshot(ended.snapshot)
            em.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            em.onSnapshot(ended.snapshot)
            assertEquals(AppPhase.UNLOCKED, ended.snapshot.phase)
            assertTrue(assertNotNull(em.content.value).states.value.serverStopped, "the copy left open is stopped too")
            val end = serverEndText(ended.snapshot).shown()
            val copy = Window(SIZES[0].first, SIZES[0].second, mode) { TrustApp(em, null, "log") }.use { it.draw("10-copy-to-read-stopped") }
            expect(copy.texts().count { it == end } == 1, "${mode.storeValue}: the end's line over the copy: ${copy.texts()}")
            expect(stopped !in copy.texts(), "${mode.storeValue}: no second notice beside the end's line: ${copy.texts()}")
        }
        assertEquals(emptyList<String>(), faults, "what the drawings showed wrong")
    }

    /**
     * The ask's lock after five wrong answers says someone tried the master password: it is never hidden behind the end's
     * line. It stands directly under it on the lock card, centred like it, in the plain colour (neither quiet nor red).
     */
    @Test
    fun afterTheServersEndTheFiveWrongAnswersLineStandsDirectlyUnderTheEndsLine() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val (api, m) = openWithItem()
            api.script.sessionEndedByServer()
            m.onSnapshot(api.snapshot)
            val ended: AppSnapshot = rebuilt(api.snapshot, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
            assertTrue(assertNotNull(ended.locked).signedOutByServer)
            val ask = assertNotNull(askNoticeLine(ended.askNotice)).shown()
            assertEquals(ASK_LOCKED_WORDS, ask, "the ask's lock in its approved words")
            val end = serverEndText(ended).shown()
            val shown = Window(SIZES[0].first, SIZES[0].second, mode) { LockScreen(m, ended, assertNotNull(ended.locked)) }.use { it.draw("6-locked-server-ended-after-ask-lock") }
            val where = mode.storeValue
            expect(shown.texts().count { it == end } == 1, "$where: the end's line once: ${shown.texts()}")
            expect(shown.texts().count { it == ask } == 1, "$where: the ask's lock beside the end's line: ${shown.texts()}")
            if (shown.texts().count { it == end } == 1 && shown.texts().count { it == ask } == 1) {
                expectQuietAndCentred(shown, end, where)
                val line = shown.line(ask)
                expect(line.color == shown.scheme.onSurface, "$where: the ask's lock in the plain colour, not ${line.color}")
                expect(line.align == TextAlign.Center, "$where: the ask's lock centred like the end's line, not ${line.align}")
                val texts = shown.texts()
                expect(texts.indexOf(ask) == texts.indexOf(end) + 1, "$where: the ask's lock directly under the end's line: $texts")
            }

            // Without the end, the ask's lock is said as before.
            val plain = FakeScenes.desktopAt(FakeScene.LOCKED)
            val pm = model(plain)
            val asked: AppSnapshot = rebuilt(plain.snapshot, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
            val before = Window(SIZES[0].first, SIZES[0].second, mode) { LockScreen(pm, asked, assertNotNull(asked.locked)) }.use { it.draw("7-locked-ask-lock") }
            assertTrue(ask in before.texts(), "the ask's lock is said where nothing ended: ${before.texts()}")
            // Alone on the centred lock card, it is centred like the card's other lines.
            expect(before.line(ask).align == TextAlign.Center, "$where, nothing ended: the ask's lock centred on the lock card, not ${before.line(ask).align}")
        }
        assertEquals(emptyList<String>(), faults, "what the drawings showed wrong")
    }

    /**
     * A wrong master password typed on the lock screen is said in the lock screen's own words, under Unlock and in the
     * error colour, on the ordinary lock and after the server's end alike; any other failure of the unlock (no answer, too
     * many tries) keeps its own line and is never said as a wrong password.
     */
    @Test
    fun onlyAWrongPasswordIsSaidAsOneOnTheLockAndAfterTheServersEnd() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) for (ended in listOf(false, true)) {
            for (forced in listOf(null, VaultUnlockResult.UNREACHABLE, VaultUnlockResult.RATE_LIMITED)) {
                val api = FakeScenes.desktopAt(FakeScene.LOCKED)
                if (ended) api.script.sessionEndedByServer()
                val m = model(api)
                assertEquals(ended, assertNotNull(api.snapshot.locked).signedOutByServer)
                val at = "${mode.storeValue}, ${if (ended) "after the server's end" else "the ordinary lock"}, ${forced ?: "a wrong password"}"
                Window(SIZES[0].first, SIZES[0].second, mode) { TrustApp(m, null, "log") }.use { w ->
                    w.draw("9-locked${if (ended) "-server-ended" else ""}-before-${forced?.name?.lowercase() ?: "wrong-password"}")
                    if (forced != null) api.script.forceNext(forced)
                    unlockOnScreen(w, if (forced == null) "pw-bad" else FakeScenes.PASSWORD)
                    m.onSnapshot(api.snapshot)
                    assertEquals(AppPhase.LOCKED, api.snapshot.phase, at)
                    w.settle("$at: the unlock's answer said") { t ->
                        val said = if (forced == null) WRONG_PASSWORD_WORDS else UiText.forResult(forced, api.retryAfterSeconds())?.shown()
                        said != null && said in t
                    }
                    val shown = w.draw("9-locked${if (ended) "-server-ended" else ""}-${forced?.name?.lowercase() ?: "wrong-password"}")
                    if (forced == null) {
                        expectSaidUnderUnlock(shown, WRONG_PASSWORD_WORDS, at)
                    } else {
                        val own = assertNotNull(UiText.forResult(forced, api.retryAfterSeconds()), "$forced has a line").shown()
                        assertTrue(own != WRONG_PASSWORD_WORDS, "$forced has a line of its own")
                        expectSaidUnderUnlock(shown, own, at)
                        expect(WRONG_PASSWORD_WORDS !in shown.texts(), "$at: not said as a wrong password: ${shown.texts()}")
                    }
                }
            }
        }
        assertEquals(emptyList<String>(), faults, "what the drawings showed wrong")
    }

    @Test
    fun underAPolicyThatKeepsTheKeysAtTheServerTheEndsLineStandsAloneToo() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val api = FakeScenes.desktopAt(FakeScene.LOCKED)
            api.script.publicInstance.offlineCacheAllowed = false
            api.script.sessionEndedByServer()
            val m = model(api)
            val locked = assertNotNull(api.snapshot.locked)
            val keys = UiText.of(assertNotNull(locked.keysAtServerLine, "the shared code hands the policy's line")).shown()
            val end = serverEndText(api.snapshot).shown()
            assertTrue(keys != end)
            val shown = Window(SIZES[0].first, SIZES[0].second, mode) { TrustApp(m, null, "log") }.use { it.draw("8-locked-keys-at-server-ended") }
            assertEquals(1, shown.texts().count { it == end }, "the end's line: ${shown.texts()}")
            expectQuietAndCentred(shown, end, mode.storeValue)
            expect(keys !in shown.texts(), "${mode.storeValue}: no second notice beside the end's line: ${shown.texts()}")
        }
        assertEquals(emptyList<String>(), faults, "what the drawings showed wrong")
    }

    /**
     * Under a policy that keeps the keys at the server, after the server's end and five wrong answers: the policy's line
     * stays hidden beside the end's line, and the ask's lock is still said under it.
     */
    @Test
    fun underAPolicyThatKeepsTheKeysAtTheServerTheFiveWrongAnswersLineStillStandsUnderTheEndsLine() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val api = FakeScenes.desktopAt(FakeScene.LOCKED)
            api.script.publicInstance.offlineCacheAllowed = false
            api.script.sessionEndedByServer()
            val m = model(api)
            val ended: AppSnapshot = rebuilt(api.snapshot, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
            val locked = assertNotNull(ended.locked)
            val keys = UiText.of(assertNotNull(locked.keysAtServerLine, "the shared code hands the policy's line")).shown()
            val end = serverEndText(ended).shown()
            val ask = assertNotNull(askNoticeLine(ended.askNotice)).shown()
            assertEquals(ASK_LOCKED_WORDS, ask, "the ask's lock in its approved words")
            val shown = Window(SIZES[0].first, SIZES[0].second, mode) { LockScreen(m, ended, locked) }.use { it.draw("9-locked-keys-at-server-ended-ask-lock") }
            val where = mode.storeValue
            expect(shown.texts().count { it == end } == 1, "$where: the end's line once: ${shown.texts()}")
            expect(keys !in shown.texts(), "$where: the policy's line stays hidden: ${shown.texts()}")
            expect(shown.texts().count { it == ask } == 1, "$where: the ask's lock is said: ${shown.texts()}")
        }
        assertEquals(emptyList<String>(), faults, "what the drawings showed wrong")
    }

    private companion object {
        const val ITEM = "Book club"

        /** The approved words of the ask's lock after five wrong answers. */
        const val ASK_LOCKED_WORDS = "andvari locked because the master password was wrong 5 times. Unlock with your master password to carry on."

        /** The approved words of the lock screen's answer to a wrong master password. */
        const val WRONG_PASSWORD_WORDS = "That master password isn't right."

        /** The open item's user name label: drawn only once an item is open, never on the list. */
        val ITEM_USERNAME_WORDS = UiText.ph(Placeholder.ITEM_USERNAME).shown()

        /** The lock screen's Unlock press: drawn only on the lock screen. */
        val UNLOCK_WORDS = UiText.ph(Placeholder.UNLOCK_BUTTON).shown()

        /** The window at its smallest (its minimum size) and at a usual size. */
        val SIZES = listOf(480 to 600, 1280 to 800)

        fun textOf(n: SemanticsNode): String? =
            (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
                .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
    }
}
