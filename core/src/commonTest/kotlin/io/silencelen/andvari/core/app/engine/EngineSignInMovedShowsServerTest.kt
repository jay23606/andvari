package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.BakedInstance
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A sign-in at the old address of a server whose operator signed a move: the server answers with the moved answer and the
 * card chain, read again from the pin, verifies to a card naming the new address. The person is moved to the screen of
 * the changed server for that address, whose card says the move: the move's card naming the server and the new address,
 * with its follow; or, for a store build on its baked server, the card that asks for an update, with no follow. Nothing
 * moves before the person's tap: the pin stays at the old address, nothing is pinned or sent at the new one, and no
 * session opens.
 */
class EngineSignInMovedShowsServerTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val email = "alice@example.com"
    private val newOrigin = "https://vault.new-name.example"

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private class Bed(val server: FakeInstance, val transport: BearerTransport, val app: EngineAppApi)

    /** A device and its server; with [storeBuild], a store build whose baked server is that server. */
    private fun bed(storeBuild: Boolean = false): Bed {
        val server = FakeInstance(crypto)
        val transport = BearerTransport(mapOf(server.origin to server))
        val baked = if (storeBuild) BakedInstance(server.origin, server.instanceId, server.card0Hash, "private") else null
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", transport, MemoryDeviceState(), MemoryDeviceState(), crypto,
                { server.now }, baked = baked, storeBuild = storeBuild, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        return Bed(server, transport, app)
    }

    /** Sign-up at h.example through the kit: the vault is open. */
    private suspend fun signUp(a: EngineAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    /** The server signs this device out (its copy stays); the person signs in again from the first screen. */
    private suspend fun signInAgain(a: EngineAppApi, server: FakeInstance): EntryScreen.SignIn {
        a.keeper.endedByServer(server.origin)
        a.signInAgain(assertNotNull(a.snapshot.locked))
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), server.origin))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        return a.at()
    }

    /** The operator signs a card naming the new address and makes it the canonical origin: the sign-in gets the moved answer. */
    private fun moveSigned(b: Bed) {
        val server = b.server
        val pinned = assertNotNull(b.app.trust.pinFor(server.origin), "the bed: pinned at the old address")
        server.cards += InstanceCard.sign(
            crypto, server.operatorSign,
            CardFields(
                server.instanceId, server.cards.size.toLong(), SignedFrame.hash(crypto, server.cards.last()), newOrigin, pinned.name,
                server.kind, pinned.operator, Bytes.toB64(server.operatorSign.publicKey), server.recoveryFp, server.now,
            ),
        )
        server.override[WireRoute.LOGIN] = WireResult.Refused(421, WireError(WireErrors.ORIGIN_MOVED, "error"))
    }

    /** Nothing moved, was pinned or was sent at the new address, and no session opened, since [sentBefore]. */
    private fun nothingMoved(b: Bed, pinned: Any?, sentBefore: Int) {
        val old = b.server.origin
        assertEquals(pinned, b.app.trust.pinFor(old), "the pin is where it was")
        assertIs<PinState.None>(b.app.trust.pinState(newOrigin), "nothing is pinned at the new address")
        assertTrue(b.transport.sent.drop(sentBefore).all { it.origin == old }, "nothing was sent to the new address")
        assertNotEquals(AppPhase.UNLOCKED, b.app.snapshot.phase, "no session opened")
        assertEquals(AppPhase.ENTRY, b.app.snapshot.phase, "still signed out")
    }

    @Test
    fun aVerifiedMoveShowsTheServerScreenWithTheMoveAndItsFollow() = runBlocking<Unit> {
        val b = bed()
        val a = b.app
        signUp(a)
        val form = signInAgain(a, b.server)
        val old = b.server.origin
        val pinned = assertNotNull(a.trust.pinFor(old))
        val name = pinned.name
        assertTrue(name.isNotEmpty(), "the bed: the server has a name")
        moveSigned(b)
        val sentBefore = b.transport.sent.size

        val r = a.entry.submitSignIn(form, email, strong)

        assertEquals(SignInAnswer.SERVER_MOVED, r, "the verified move's own answer")
        val screen = a.at<EntryScreen.ServerChanged>()
        assertEquals(old, assertNotNull(screen.flow, "a journey").origin, "the screen of the server at the old address")
        assertSame(screen.instance, a.snapshot.instance, "the server on show is the screen's")
        val card = assertIs<InstanceCardState.Moved>(screen.instance.card, "the screen's card is the move")
        assertEquals(old, card.from.origin, "from the old address")
        assertEquals(name, card.from.name, "naming the server")
        assertEquals(newOrigin, card.toOrigin, "to the new address")
        assertFalse(card.alreadyPinnedThere, "the follow is offered, not the forgetting")
        assertEquals(CopyKey.CARD_MOVED, card.line.key, "the move's card line")
        assertEquals(listOf(name, old, newOrigin), card.line.values, "the move's card line, filled")
        assertTrue(card.line.english.contains(name) && card.line.english.contains(newOrigin), "the line names the server and the new address: ${card.line.english}")
        assertIs<CardStatus.Moved>(a.cardStatuses[old], "the move stands for the follow").also { assertFalse(it.storeBuildMustUpdate) }

        nothingMoved(b, pinned, sentBefore)
    }

    @Test
    fun aStoreBuildOnItsBakedServerShowsTheUpdateCardAndNoFollow() = runBlocking<Unit> {
        val b = bed(storeBuild = true)
        val a = b.app
        signUp(a)
        val form = signInAgain(a, b.server)
        val old = b.server.origin
        val pinned = assertNotNull(a.trust.pinFor(old))
        moveSigned(b)
        val sentBefore = b.transport.sent.size

        val r = a.entry.submitSignIn(form, email, strong)

        assertEquals(SignInAnswer.SERVER_MOVED, r, "the verified move's own answer")
        val screen = a.at<EntryScreen.ServerChanged>()
        assertEquals(old, assertNotNull(screen.flow, "a journey").origin, "the screen of the server at the old address")
        val card = assertIs<InstanceCardState.UpdateAndvari>(screen.instance.card, "the card asks for an update, and offers no follow")
        assertEquals(CopyKey.CARD_MOVED_UPDATE, card.sentence, "the moved server's update line")
        assertTrue(assertIs<CardStatus.Moved>(a.cardStatuses[old]).storeBuildMustUpdate, "a store build never follows its baked server")

        nothingMoved(b, pinned, sentBefore)
    }

    @Test
    fun beforeTheTapOnlyTheCardIsReadAfterTheMovedAnswer() = runBlocking<Unit> {
        val b = bed()
        val a = b.app
        signUp(a)
        val form = signInAgain(a, b.server)
        val pinned = assertNotNull(a.trust.pinFor(b.server.origin))
        moveSigned(b)
        val start = b.server.calls.size
        val sentBefore = b.transport.sent.size

        assertEquals(SignInAnswer.SERVER_MOVED, a.entry.submitSignIn(form, email, strong))
        a.at<EntryScreen.ServerChanged>()

        val calls = b.server.calls.drop(start)
        val login = calls.indexOf(WireRoute.LOGIN)
        assertTrue(login >= 0, "the sign-in was sent: $calls")
        val after = calls.drop(login + 1)
        assertTrue(after.isNotEmpty() && after.all { it == WireRoute.INSTANCE }, "after the moved answer, only card reads: $calls")
        nothingMoved(b, pinned, sentBefore)
    }
}
