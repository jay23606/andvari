package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The iPhone after a sign-in at the old address of a server whose operator signed a move, over the real engine: the
 * sign-in answers that the server moved, and the rows the phone draws then carry the move's card, naming the server and
 * the new address, with the press that follows the move. The answer itself is drawn as nothing in place; the rows say it.
 */
class IphoneSignInServerMovedRowsTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val email = "alice@example.com"
    private val newOrigin = "https://vault.new-name.example"

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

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

    @Test
    fun afterTheMovedAnswerTheRowsCarryTheMoveNamingTheServerAndTheNewAddressWithItsFollow() {
        val server = FakeInstance(crypto)
        val transport = BearerTransport(mapOf(server.origin to server))
        val a = EngineAppApi(
            AppEngine(AppPlatform.IOS, "iPhone", transport, MemoryDeviceState(), MemoryDeviceState(), crypto,
                { server.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        val old = server.origin
        val form = runBlocking {
            signUp(a)
            // The server signs this device out (its copy stays); the person signs in again from the first screen.
            a.keeper.endedByServer(old)
            a.signInAgain(assertNotNull(a.snapshot.locked))
            a.entry.openSignIn(a.at())
            a.entry.openPasswordSignIn(a.at())
            assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), old))
            (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
            a.at<EntryScreen.SignIn>()
        }
        val pinned = assertNotNull(a.trust.pinFor(old), "the bed: pinned at the old address")
        val name = pinned.name
        assertTrue(name.isNotEmpty(), "the bed: the server has a name")

        // The operator signed a card naming the new address, then made it the server's canonical origin.
        server.cards += InstanceCard.sign(
            crypto, server.operatorSign,
            CardFields(
                server.instanceId, server.cards.size.toLong(), SignedFrame.hash(crypto, server.cards.last()), newOrigin, name,
                server.kind, pinned.operator, Bytes.toB64(server.operatorSign.publicKey), server.recoveryFp, server.now,
            ),
        )
        server.override[WireRoute.LOGIN] = WireResult.Refused(421, WireError(WireErrors.ORIGIN_MOVED, "error"))

        val crashes = Crashes()
        val m = model(a, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        m.onSnapshot(a.snapshot)
        val answers = ArrayList<SignInAnswer?>()
        screens.actions.submitSignIn(form, email, strong) { answers += it }
        m.onSnapshot(a.snapshot)

        assertEquals(listOf<SignInAnswer?>(SignInAnswer.SERVER_MOVED), answers, "the sign-in answered that the server moved")
        assertTrue(SignInAnswer.SERVER_MOVED in IphoneOutcomeWords.saysNothing, "the answer is drawn as nothing in place")
        val rows = all(screens.rows)
        val ids = rows.map { it.id }
        val line = assertIs<IphoneRow.Line>(rows.singleOrNull { it.id == "serverChanged.card.line" }, "the move's card is drawn: $ids")
        val text = line.text.shown()
        assertEquals(IphoneText.of(CopyKey.CARD_MOVED, name, old, newOrigin).shown(), text, "the move's card words")
        assertTrue(text.contains(name), "naming the server: $text")
        assertTrue(text.contains(newOrigin), "naming the new address: $text")
        val follow = assertIs<IphoneRow.Press>(rows.singleOrNull { it.id == "serverChanged.follow" }, "the follow is drawn: $ids")
        assertEquals(IphonePlaceholder.FOLLOW_MOVE, assertIs<IphoneText.Ph>(follow.label).placeholder, "the follow's own press")
        assertEquals(IphonePressStyle.MAIN, follow.style, "the main press")
        assertTrue(follow.enabled, "the follow can be pressed")

        // Nothing moved before that press.
        assertEquals(pinned, a.trust.pinFor(old), "the pin is where it was")
        assertIs<PinState.None>(a.trust.pinState(newOrigin), "nothing is pinned at the new address")
        assertTrue(transport.sent.all { it.origin == old }, "nothing was sent to the new address")
        crashes.none()
    }
}
