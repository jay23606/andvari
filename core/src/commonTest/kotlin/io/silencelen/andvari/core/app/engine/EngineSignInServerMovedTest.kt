package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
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
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The app's sign-in after its server moved and the operator signed the move: the server answers the sign-in with the
 * moved answer, and the card chain, read again from the pin, verifies to a card naming the new address. The answer is
 * its own (the person is moved to the server screen, which says the move and offers its follow), never a general
 * failure or a wrong password, and the sign-in itself moves nothing: the pin stays at the old address, nothing is
 * pinned or dialled at the new one, no session opens, and after the sign-in's one proof the device only reads the card
 * chain.
 */
class EngineSignInServerMovedTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val email = "alice@example.com"
    private val newOrigin = "https://vault.new-name.example"

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private fun app(transport: BearerTransport, server: FakeInstance): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.ANDROID, "Pixel", transport, MemoryDeviceState(), MemoryDeviceState(), crypto,
            { server.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
    ).also {
        it.linkPollMs = Long.MAX_VALUE
        it.start()
    }

    /** Sign-up at h.example through the kit: the vault is open. */
    private suspend fun signUp(a: EngineAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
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

    @Test
    fun aVerifiedMoveAnswersTheServerMovedAndMovesNothing() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val transport = BearerTransport(mapOf(server.origin to server))
        val a = app(transport, server)
        signUp(a)
        val form = signInAgain(a, server)
        val old = server.origin
        val before = assertNotNull(a.trust.pinFor(old), "the bed: pinned at the old address")

        // The operator signed a card naming the new address, then made it the server's canonical origin: every request
        // on a proof signed for the old address now gets the moved answer.
        server.cards += InstanceCard.sign(
            crypto, server.operatorSign,
            CardFields(
                server.instanceId, server.cards.size.toLong(), SignedFrame.hash(crypto, server.cards.last()), newOrigin, before.name,
                server.kind, before.operator, Bytes.toB64(server.operatorSign.publicKey), server.recoveryFp, server.now,
            ),
        )
        server.override[WireRoute.LOGIN] = WireResult.Refused(421, WireError(WireErrors.ORIGIN_MOVED, "error"))

        val start = server.calls.size
        val sentBefore = transport.sent.size
        val r = a.entry.submitSignIn(form, email, strong)

        assertEquals(SignInAnswer.SERVER_MOVED, r, "the verified move's own answer")
        assertNotEquals(SignInAnswer.FAILED, r, "never a general failure")
        assertNull(r.sentence, "said by the server screen, which names the server and the new address")
        assertNull(r.trouble, "nothing to try again")

        val calls = server.calls.drop(start)
        val login = calls.indexOf(WireRoute.LOGIN)
        assertTrue(login >= 0, "the sign-in was sent: $calls")
        val after = calls.drop(login + 1)
        assertTrue(after.isNotEmpty() && after.all { it == WireRoute.INSTANCE }, "after the moved answer, only card reads: $calls")
        assertTrue(transport.sent.drop(sentBefore).all { it.origin == old }, "nothing was sent to the new address")

        assertEquals(before, a.trust.pinFor(old), "the pin is where it was")
        assertIs<PinState.None>(a.trust.pinState(newOrigin), "nothing is pinned at the new address")
        assertNotEquals(AppPhase.UNLOCKED, a.snapshot.phase, "no session opened")
        val card = assertIs<InstanceCardState.Moved>(assertNotNull(a.snapshot.instance, "the server on show").card, "the server's card shows the move")
        assertEquals(newOrigin, card.toOrigin)
        assertEquals(old, card.from.origin)
    }
}
