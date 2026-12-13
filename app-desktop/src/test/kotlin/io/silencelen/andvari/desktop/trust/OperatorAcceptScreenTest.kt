package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.OperatorAcceptRefusal
import io.silencelen.andvari.core.app.OperatorAcceptance
import io.silencelen.andvari.core.app.OperatorApi
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.OperatorAccept
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The incoming side of a hand-over on the desktop: an account that is not the operator makes its acceptance of becoming
 * the operator, in its own card on the Settings page. On a chain that checks out the page shows the shared step's own
 * acceptance as text, whole; a made acceptance can be copied and a fresh one made; on a change of kind nothing is made,
 * the question stands once on the page, the page brings it into view after the press, and the press waits dimmed until
 * it is answered; a move's line is said once, also for a move to an address already kept; a
 * fork offers no Settings page, so its own card says what happened; the count of shared vaults the account owns is what
 * the screen passes to the step.
 */
class OperatorAcceptScreenTest {
    private val crashes = ArrayList<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, t -> crashes += t })

    private fun model(api: DesktopAppApi): TrustModel =
        TrustModel(api, scope, { 0L }, SignInKeeping.Never, { 0L }).also { it.onSnapshot(api.snapshot) }

    private val settings = UiText.ph(Placeholder.SETTINGS).shown()
    private val title = UiText.ph(Placeholder.OP_ACCEPT_TITLE).shown()
    private val make = UiText.ph(Placeholder.OP_ACCEPT_MAKE).shown()
    private val copy = UiText.ph(Placeholder.OP_ACCEPT_COPY).shown()
    private val none = UiText.ph(Placeholder.OP_ACCEPT_NONE_MADE).shown()

    /** The window over [m], opened on the Settings page. */
    private fun settingsPage(m: TrustModel, width: Int = AcceptPageScene.USUAL_W, height: Int = AcceptPageScene.USUAL_H): AcceptPageScene =
        AcceptPageScene(m, ThemeMode.Light, width, height).also { it.press(settings) }

    @Test
    fun onAForkTheSettingsPageIsNotOfferedSoNoAcceptanceIsOfferedAndTheForkCardSaysWhatHappened() {
        val api = FakeScenes.desktopAt(FakeScene.CARD_STOPPED)
        val m = model(api)
        AcceptPageScene(m, ThemeMode.Light, AcceptPageScene.USUAL_W, AcceptPageScene.USUAL_H).use { page ->
            val lines = page.lines()
            // The window as a person sees it under a fork: the fork's own card, once, and no way to Settings, where the
            // acceptance's card stands.
            assertEquals(1, lines.count { it == CopyKey.CARD_FORK.english }, "$lines")
            assertTrue(page.presses(settings).isEmpty(), "no Settings press under a fork: $lines")
            assertFalse(lines.any { it == title || it == none || it == make }, "$lines")
        }
        assertEquals(false, m.operator.acceptanceAvailable())
        assertEquals(null, m.operator.makeAcceptance())
        // What the step answers on a fork found at the press: nothing made, and its lines, should a page ever say them.
        val n = assertIs<OperatorAcceptance.NotMade>(runBlocking { api.operatorApi.makeAcceptance(0L) })
        assertEquals(OperatorAcceptRefusal.FORK, n.why)
        assertEquals(listOf(CopyKey.CARD_FORK.english, none), m.operator.acceptanceRefusal(n).map { it.shown() })
        assertTrue(crashes.isEmpty(), "$crashes")
    }

    @Test
    fun onAKindChangeTheQuestionStandsOnceThePressWaitsDimmedAndOnceItIsAnsweredThePressLightsUp() {
        val api = FakeScenes.desktopAt(FakeScene.CARD_KIND_CHANGED)
        val m = model(api)
        assertIs<InstanceCardState.KindChanged>(api.snapshot.instance?.card)
        val goOn = UiText.approved("GATE_TITLE_KIND_CHANGE.button0").shown()
        settingsPage(m).use { page ->
            assertTrue(page.lines().contains(title), "${page.lines()}")
            // The card at the head of the page asks; the acceptance's press waits dimmed.
            assertEquals(1, page.presses(goOn).size, "${page.lines()}")
            assertEquals(true, page.dimmed(make))
            // A press made before this computer knew of the change (on the real engine, the press's own check finds it):
            // nothing made, the line says so, and still the question stands once, with the press dimmed.
            assertNotNull(m.operator.makeAcceptance())
            val n = assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
            assertEquals(OperatorAcceptRefusal.KIND_CHANGED, n.why)
            assertEquals(listOf(none), m.operator.acceptanceRefusal(n).map { it.shown() })
            page.render()
            val lines = page.lines()
            assertEquals(1, lines.count { it == none }, "$lines")
            assertEquals(1, page.presses(goOn).size, "the question is asked once on the page: $lines")
            assertEquals(1, lines.count { it == UiText.approved("GATE_TITLE_KIND_CHANGE.button1").shown() }, "$lines")
            assertEquals(true, page.dimmed(make))
            // Answered: the press lights up, and the step runs on the confirmed card (now public, and this account owns
            // a shared vault).
            page.press(goOn)
            m.onSnapshot(api.snapshot)
            page.render()
            assertIs<InstanceCardState.Ok>(api.snapshot.instance?.card)
            assertEquals(ServerKind.PUBLIC_SERVER, api.snapshot.instance?.label?.kind)
            assertEquals(false, page.dimmed(make))
            page.press(make)
            val again = assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
            assertEquals(OperatorAcceptRefusal.OWNS_SHARED_VAULTS, again.why)
            assertTrue(page.lines().contains(UiText.ph(Placeholder.OP_ACCEPT_OWNS_SHARED).shown()), "${page.lines()}")
        }
        assertTrue(crashes.isEmpty(), "$crashes")
    }

    @Test
    fun onAMoveItsLineIsSaidOnceAndOnceItIsFollowedTheAcceptanceIsShownWithCopyFirstAndAFreshOneCanBeMade() {
        val fake = FakeScenes.desktopAt(FakeScene.CARD_MOVED)
        var calls = 0
        val api = object : DesktopAppApi by fake {
            override val operatorApi: OperatorApi = object : OperatorApi by fake.operatorApi {
                override suspend fun makeAcceptance(ownedSharedVaults: Long): OperatorAcceptance {
                    calls++
                    return fake.operatorApi.makeAcceptance(ownedSharedVaults)
                }
            }
        }
        val m = model(api)
        val card = assertIs<InstanceCardState.Moved>(api.snapshot.instance?.card)
        val moveLine = UiText.of(card.line).shown()
        settingsPage(m).use { page ->
            page.press(make)
            val n = assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
            assertEquals(OperatorAcceptRefusal.MOVED, n.why)
            // The card at the head of the page says the move; the acceptance's card says only that nothing was made.
            assertEquals(listOf(none), m.operator.acceptanceRefusal(n).map { it.shown() })
            val lines = page.lines()
            assertEquals(1, lines.count { it == moveLine }, "the move is said once: $lines")
            assertTrue(moveLine.contains("https://vault.newhome.example"), moveLine)
            assertEquals(1, lines.count { it == none }, "$lines")

            page.press(UiText.ph(Placeholder.FOLLOW_MOVE).shown())
            m.onSnapshot(api.snapshot)
            page.press(make)
            val made = assertIs<OperatorAcceptance.Made>(m.operator.acceptance.value, "${m.operator.acceptance.value}")
            assertTrue(acceptanceMadeLine(made).shown().contains("card ${made.cardSeq}."), acceptanceMadeLine(made).shown())
            assertTrue(page.lines().contains(acceptanceMadeLine(made).shown()), "${page.lines()}")
            assertTrue(page.lines().contains(made.text), "the acceptance is drawn whole: ${page.lines()}")
            // Copy is the main press now, and "Make my acceptance" stays under it, lit: a fresh one needs no lock.
            val copyAt = page.at(assertNotNull(page.presses(copy).singleOrNull()))
            val makeAt = page.at(assertNotNull(page.presses(make).singleOrNull()))
            assertTrue(copyAt.bottom <= makeAt.top, "copy $copyAt above make $makeAt")
            assertEquals(false, page.dimmed(make))
            assertEquals(2, calls)
            page.press(make)
            assertEquals(3, calls, "a fresh acceptance was asked of the step")
            assertIs<OperatorAcceptance.Made>(m.operator.acceptance.value)
        }
        assertTrue(crashes.isEmpty(), "$crashes")
    }

    /**
     * A move to an address this computer already keeps, answered as a move, as the real engine answers it (only following
     * a move finds the address taken): the card at the head of the page says the move in its own line, and the
     * acceptance's card says only that nothing was made.
     */
    @Test
    fun onAMoveToAnAddressAlreadyKeptAnsweredAsAMoveItsLineIsSaidOnce() {
        val fake = FakeScenes.desktopAt(FakeScene.CARD_MOVE_ALREADY_PINNED)
        // The step's answer for this card on the real engine: a move, to the same new address.
        val moved = FakeScenes.desktopAt(FakeScene.CARD_MOVED)
        val api = object : DesktopAppApi by fake {
            override val operatorApi: OperatorApi = object : OperatorApi by fake.operatorApi {
                override suspend fun makeAcceptance(ownedSharedVaults: Long): OperatorAcceptance = moved.operatorApi.makeAcceptance(ownedSharedVaults)
            }
        }
        val m = model(api)
        val card = assertIs<InstanceCardState.Moved>(api.snapshot.instance?.card)
        assertTrue(card.alreadyPinnedThere)
        val moveLine = UiText.of(card.line).shown()
        settingsPage(m).use { page ->
            page.press(make)
            val n = assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
            assertEquals(OperatorAcceptRefusal.MOVED, n.why)
            assertEquals(card.toOrigin, n.toOrigin)
            assertEquals(listOf(none), m.operator.acceptanceRefusal(n).map { it.shown() })
            val lines = page.lines()
            assertEquals(1, lines.count { it == moveLine }, "the move is said once: $lines")
            assertEquals(1, lines.count { it == none }, "$lines")
        }
        assertTrue(crashes.isEmpty(), "$crashes")
    }

    /**
     * A change of the server's kind found by the press itself, as on the real engine: the page, scrolled down to the
     * acceptance's card, brings the question at its head into view (the step to take next), at the smallest window and
     * a usual one. The line that nothing was made stays in the acceptance's card.
     */
    @Test
    fun aChangeOfKindFoundAtThePressBringsTheQuestionAtTheHeadOfThePageIntoView() {
        val goOn = UiText.approved("GATE_TITLE_KIND_CHANGE.button0").shown()
        val notNow = UiText.approved("GATE_TITLE_KIND_CHANGE.button1").shown()
        for ((w, h) in listOf(AcceptPageScene.SMALL_W to AcceptPageScene.SMALL_H, AcceptPageScene.USUAL_W to AcceptPageScene.USUAL_H)) {
            val api = AcceptPageScene.kindChangeFoundAtThePress()
            val m = model(api)
            assertIs<InstanceCardState.Ok>(api.snapshot.instance?.card)
            settingsPage(m, w, h).use { page ->
                page.scrollTo(title)
                assertEquals(false, page.dimmed(make))
                assertTrue(page.seen().none { it.second == settings }, "the head of the page is out of sight: ${page.seen()}")
                page.press(make)
                m.onSnapshot(api.snapshot)
                // The scroll is animated: enough frames for it to end.
                page.render(frames = 40)
                val n = assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
                assertEquals(OperatorAcceptRefusal.KIND_CHANGED, n.why)
                val card = assertIs<InstanceCardState.KindChanged>(api.snapshot.instance?.card)
                val question = assertNotNull(page.bounds(trustGateTitle(card.gate).shown()), "${page.lines()}")
                val yes = page.at(assertNotNull(page.presses(goOn).singleOrNull(), "${page.lines()}"))
                val no = page.at(assertNotNull(page.presses(notNow).singleOrNull(), "${page.lines()}"))
                for (b in listOf(question, yes, no)) {
                    assertTrue(b.top >= 0f && b.bottom <= h, "the question is in view at $w by $h: $b, ${page.seen()}")
                }
                assertEquals(1, page.lines().count { it == none }, "the line stays in the acceptance's card: ${page.lines()}")
                assertEquals(true, page.dimmed(make))
            }
        }
        assertTrue(crashes.isEmpty(), "$crashes")
    }

    @Test
    fun theCountOfOwnedSharedVaultsTheScreenHoldsIsPassedToTheStep() {
        val fake = FakeScenes.desktopAt(FakeScene.VAULTS)
        val counts = ArrayList<Long>()
        val api = object : DesktopAppApi by fake {
            override val operatorApi: OperatorApi = object : OperatorApi by fake.operatorApi {
                override suspend fun makeAcceptance(ownedSharedVaults: Long): OperatorAcceptance {
                    counts += ownedSharedVaults
                    return fake.operatorApi.makeAcceptance(ownedSharedVaults)
                }
            }
        }
        val m = model(api)
        val held = assertNotNull(api.snapshot.account).vaults.count { it.role == RoleInVault.OWNER && !it.deleted }.toLong()
        assertTrue(held > 0, "the scene's account owns a shared vault")
        assertEquals(held, m.operator.ownedSharedVaults())
        assertNotNull(m.operator.makeAcceptance())
        assertEquals(listOf(held), counts)
        // The scene's server is public: an owner of shared vaults gets that line, and nothing is made.
        val n = assertIs<OperatorAcceptance.NotMade>(m.operator.acceptance.value)
        assertEquals(OperatorAcceptRefusal.OWNS_SHARED_VAULTS, n.why)
        assertEquals(listOf(Placeholder.OP_ACCEPT_OWNS_SHARED.words), m.operator.acceptanceRefusal(n).map { it.shown() })
        assertTrue(crashes.isEmpty(), "$crashes")
    }

    @Test
    fun theOperatorsOwnAccountHasTheConsoleAndNoAcceptance() {
        val api = FakeScenes.desktopAt(FakeScene.OPERATOR_CONSOLE)
        val m = model(api)
        assertEquals(false, m.operator.acceptanceAvailable())
        assertEquals(null, m.operator.makeAcceptance())
    }

    /**
     * Over the shared code's real engine and its test server: the text the screen shows is the shared step's own
     * acceptance, signed by the account's key, naming the account and the card after the one this computer pinned; at
     * the smallest window it is drawn whole, wrapped inside the window, never cut.
     */
    @Test
    fun onAChainThatChecksOutTheScreenShowsTheSharedStepsOwnAcceptanceWhole() {
        val e = AcceptPageScene.engineWithAnAccount(crashes)
        val api = e.api
        val m = e.model
        val server = e.server
        try {
            val pinnedSeq = assertNotNull(api.snapshot.instance).details.cardSeq
            settingsPage(m, AcceptPageScene.SMALL_W, AcceptPageScene.SMALL_H).use { page ->
                // The press's own work runs on the engine; it is run here to its end, as the press runs it.
                assertEquals(false, page.dimmed(make))
                runBlocking { assertNotNull(m.operator.makeAcceptance()).join() }
                m.onSnapshot(api.snapshot)
                page.render()
                val made = assertIs<OperatorAcceptance.Made>(m.operator.acceptance.value, "${m.operator.acceptance.value}")
                assertEquals(pinnedSeq + 1, made.cardSeq)
                assertEquals(server.origin, made.origin)
                // The text is the frame itself: a 0x0D acceptance whose statement names this account and the next card,
                // signed by the key it names, inside its window.
                val frame = Bytes.fromB64(made.text)
                val statement = Json.parseToJsonElement(frame.copyOfRange(SignedFrame.STATEMENT_OFFSET, frame.size).decodeToString()).jsonObject
                val userId = server.account("ada@example.com").userId
                assertEquals(userId, statement.getValue("operator").jsonPrimitive.content)
                assertEquals(made.cardSeq.toString(), statement.getValue("seq").jsonPrimitive.content)
                val signer = frame.copyOfRange(SignedFrame.HEADER_BYTES, SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES)
                val checked = OperatorAccept.verify(
                    io.silencelen.andvari.core.crypto.createCryptoProvider(), frame, statement.getValue("instanceId").jsonPrimitive.content, made.cardSeq,
                    statement.getValue("prev").jsonPrimitive.content, userId, signer, signer, server.now,
                )
                assertTrue(checked is Checked.Ok, "$checked")
                assertEquals(made.expiresAt, statement.getValue("expiresAt").jsonPrimitive.content.toLong())
                // Drawn whole at the smallest window: one line holding all of it, inside the window's width, wrapped.
                val at = assertNotNull(page.bounds(made.text), "the acceptance is drawn: ${page.lines()}")
                assertTrue(at.left >= 0f && at.right <= page.width, "inside the window: $at")
                assertTrue(at.height > 40f, "wrapped over several lines: $at")
                assertTrue(acceptanceMadeLine(made).shown().contains("card ${made.cardSeq}."))
                assertTrue(page.lines().contains(acceptanceMadeLine(made).shown()))
            }
            assertTrue(crashes.isEmpty(), "$crashes")
        } finally {
            api.close()
        }
    }
}
