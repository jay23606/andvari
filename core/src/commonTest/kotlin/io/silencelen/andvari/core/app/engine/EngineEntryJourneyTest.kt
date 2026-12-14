package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.link.CreateOutcome
import io.silencelen.andvari.core.client.link.LinkPerson
import io.silencelen.andvari.core.client.link.LinkServer
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * [EntryScreen.journey] on the engine: what a view keys typed text by. A screen of one class that follows a screen of
 * the same class for another journey (a tapped register link over an open sign-up form, Back, another changed server)
 * has another journey, even at the same address, so a view drops what was typed for the first; every screen of one
 * journey, a screen that replaces one of its own class included, has the same one, so a view keeps it.
 */
class EngineEntryJourneyTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val hour = 60 * 60 * 1000L

    /** Two link servers, A and B, and a phone's engine that reaches both, signed out. */
    private class Two(val a: LinkServer, val b: LinkServer, val alice: LinkPerson, val carol: LinkPerson, val app: EngineAppApi)

    /** [before] runs on the device state before the engine starts. */
    private suspend fun two(before: suspend (MemoryDeviceState, LinkServer, LinkServer) -> Unit = { _, _, _ -> }): Two {
        val a = LinkServer(crypto)
        val b = LinkServer(crypto, FakeInstance(crypto, origin = "https://b.example"))
        val alice = LinkPerson(crypto, a, 1, "11111111-1111-4111-8111-111111111111", "Alice").start()
        val carol = LinkPerson(crypto, b, 3, "33333333-3333-4333-8333-333333333333", "Carol").start()
        val state = MemoryDeviceState()
        before(state, a, b)
        fun asApp(server: LinkServer) = object : WireClient {
            override val origin: String = server.instance.origin
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

            override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

            private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                server.client(null).passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        }
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel",
                BearerTransport(mapOf(a.instance.origin to asApp(a), b.instance.origin to asApp(b))),
                state, MemoryDeviceState(), crypto, { a.instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
        return Two(a, b, alice, carol, app)
    }

    /** One server, typed by address. */
    private fun one(server: FakeInstance = FakeInstance(crypto)): Pair<FakeInstance, EngineAppApi> =
        server to EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                { server.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also { it.start() }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun register(p: LinkPerson): String =
        assertIs<CreateOutcome.Created>(p.flows.create("register", hour, emptyList())).link.url

    @Test fun aRegisterLinkForAnotherServerOverAnOpenFormShowsAFormOfAnotherJourney() = runBlocking<Unit> {
        val w = two()
        val app = w.app
        assertEquals(InviteResult.DONE, app.openAppLink(register(w.alice)))
        val atA = app.at<EntryScreen.CreateAccount>()
        assertEquals(w.a.instance.origin, atA.instance.origin)
        assertEquals(InviteResult.DONE, app.openAppLink(register(w.carol)))
        val atB = app.at<EntryScreen.CreateAccount>()
        assertEquals(w.b.instance.origin, atB.instance.origin)
        assertNotNull(atA.journey)
        assertNotNull(atB.journey)
        assertNotSame(atA.journey, atB.journey, "the same class on show, for another server: what was typed for A must not stand in B's form")
    }

    @Test fun everyScreenOfOneJourneyHasTheSameJourneyAReplacedOneIncluded() = runBlocking<Unit> {
        val (server, app) = one()
        val seen = ArrayList<EntryScreen>()
        app.observe { s -> s.entry?.let { seen += it } }
        app.entry.openOwnServer(app.at())
        assertEquals(ServerResult.DONE, app.entry.submitServerAddress(app.at(), "h.example"))
        val gate = app.at<EntryScreen.TrustGate>()
        val journey = assertNotNull(gate.journey)
        assertEquals(ServerResult.DONE, app.entry.confirmTrustGate(gate))
        assertEquals(ServerResult.DONE, app.entry.createAccountHere(app.at()))
        assertEquals(SignUpStartResult.DONE, app.entry.startSignUp(app.at(), "alice@example.com", true))
        val code = app.at<EntryScreen.SignUpCode>()
        assertEquals(CodeResult.WRONG_CODE, app.entry.verifySignUpCode(code, "000000"))
        assertEquals(CodeResult.DONE, app.entry.verifySignUpCode(app.at(), "482915"))
        val form = app.at<EntryScreen.CreateAccount>()
        assertEquals(CreateAccountResult.WEAK_PASSWORD, app.entry.createAccount(form, NewAccountInput("", "Alice", "short", true)))
        assertSame(journey, app.at<EntryScreen.CreateAccount>().journey)
        val journeyScreens = seen.drop(seen.indexOfFirst { it === gate })
        for (kind in listOf(EntryScreen.TrustGate::class, EntryScreen.Server::class, EntryScreen.SignUpEmail::class, EntryScreen.SignUpCode::class, EntryScreen.CreateAccount::class)) {
            assertTrue(journeyScreens.any { kind.isInstance(it) }, "the journey showed a $kind")
        }
        for (s in journeyScreens) assertSame(journey, s.journey, "$s")

        // A sign-in screen replaced by one of its own class after an answer (the two-step code, asked and then spent).
        assertEquals(CreateAccountResult.DONE, app.entry.createAccount(app.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = app.at<EntryScreen.Kit>()
        val doc = assertNotNull(app.kit.kitDocument(kit.kit))
        app.kit.proceedToConfirm(kit.kit)
        val confirm = app.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, app.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        server.account("alice@example.com").totp = "123456"
        val (_, other) = one(server)
        other.entry.openSignIn(other.at())
        other.entry.openPasswordSignIn(other.at())
        assertEquals(ServerResult.DONE, other.entry.chooseOwnServer(other.at(), "https://h.example"))
        assertEquals(ServerResult.DONE, other.entry.confirmTrustGate(other.at<EntryScreen.TrustGate>()))
        val signIn = other.at<EntryScreen.SignIn>()
        assertEquals(SignInAnswer.CODE_NEEDED, other.entry.submitSignIn(signIn, "alice@example.com", strong))
        val withCode = other.at<EntryScreen.SignIn>()
        assertNotSame(signIn, withCode, "a new screen of the same class")
        assertSame(signIn.journey, withCode.journey)
        assertEquals(SignInAnswer.REFUSED_AFTER_CODE, other.entry.submitSignInCode(withCode, "000000"))
        val again = other.at<EntryScreen.SignIn>()
        assertNotSame(withCode, again)
        assertSame(signIn.journey, again.journey)
    }

    @Test fun aScreenOfNoServerHasNoJourneyAndEveryScreenOfAServerHasOne() = runBlocking<Unit> {
        val (_, app) = one()
        assertNull(app.at<EntryScreen.FirstRun>().journey)
        app.entry.openInviteEntry(app.at())
        assertNull(app.at<EntryScreen.InviteEntry>().journey)
        app.entry.startOver()
        app.entry.openSignIn(app.at())
        assertNull(app.at<EntryScreen.SignInChoice>().journey)
        app.entry.startOver()
        app.entry.openOwnServer(app.at())
        assertNull(app.at<EntryScreen.OwnServer>().journey)
        val seen = ArrayList<EntryScreen>()
        app.observe { s -> s.entry?.let { seen += it } }
        assertEquals(ServerResult.DONE, app.entry.submitServerAddress(app.at(), "h.example"))
        assertEquals(ServerResult.DONE, app.entry.confirmTrustGate(app.at()))
        assertEquals(ServerResult.DONE, app.entry.createAccountHere(app.at()))
        assertEquals(SignUpStartResult.DONE, app.entry.startSignUp(app.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, app.entry.verifySignUpCode(app.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, app.entry.createAccount(app.at(), NewAccountInput("", "Alice", strong, true)))
        app.at<EntryScreen.Kit>()
        val ofTheServer = seen.filter { it !is EntryScreen.OwnServer }
        assertTrue(ofTheServer.size >= 6, "$ofTheServer")
        for (s in ofTheServer) assertNotNull(s.journey, "$s belongs to a server")
    }

    @Test fun backFromAnotherServersFormShowsTheFirstFormWithItsOwnJourney() = runBlocking<Unit> {
        val w = two()
        val app = w.app
        assertEquals(InviteResult.DONE, app.openAppLink(register(w.alice)))
        val atA = app.at<EntryScreen.CreateAccount>()
        val journeyA = assertNotNull(atA.journey)
        assertEquals(InviteResult.DONE, app.openAppLink(register(w.carol)))
        val journeyB = assertNotNull(app.at<EntryScreen.CreateAccount>().journey)
        assertTrue(app.entry.back())
        val back = app.at<EntryScreen.CreateAccount>()
        assertEquals(w.a.instance.origin, back.instance.origin)
        assertSame(journeyA, back.journey)
        assertNotSame(journeyB, back.journey, "what was typed for B must not stand in A's form")
    }

    @Test fun twoJourneysToTheSameAddressHaveTwoJourneys() = runBlocking<Unit> {
        val w = two()
        val app = w.app
        assertEquals(InviteResult.DONE, app.openAppLink(register(w.alice)))
        val first = app.at<EntryScreen.CreateAccount>()
        assertEquals(InviteResult.DONE, app.openAppLink(register(w.alice)))
        val second = app.at<EntryScreen.CreateAccount>()
        assertNotSame(first, second)
        assertEquals(first.instance.origin, second.instance.origin)
        assertNotSame(first.journey, second.journey, "a link over a form of the same server starts another journey")

        // A typed address, declined at its gate and typed again.
        val (_, typed) = one()
        typed.entry.openOwnServer(typed.at())
        assertEquals(ServerResult.DONE, typed.entry.submitServerAddress(typed.at(), "h.example"))
        val gate1 = typed.at<EntryScreen.TrustGate>()
        typed.entry.declineTrustGate(gate1)
        assertEquals(ServerResult.DONE, typed.entry.submitServerAddress(typed.at(), "h.example"))
        val gate2 = typed.at<EntryScreen.TrustGate>()
        assertEquals(gate1.prompt.origin, gate2.prompt.origin)
        assertNotNull(gate1.journey)
        assertNotSame(gate1.journey, gate2.journey)
    }

    @Test fun aChangedServerFollowedByAnotherChangedServerHasAnotherJourney() = runBlocking<Unit> {
        val w = two { state, a, b ->
            a.instance.pinnedTrust(state)
            b.instance.pinnedTrust(state)
            val pins = PinStore(state)
            pins.markForked(pins.get(a.instance.origin)!!)
            pins.markForked(pins.get(b.instance.origin)!!)
        }
        val app = w.app
        assertEquals(InviteResult.IDENTITY_CONFLICT, app.openAppLink(register(w.alice)))
        val atA = app.at<EntryScreen.ServerChanged>()
        assertEquals(w.a.instance.origin, atA.instance.label.origin)
        assertEquals(InviteResult.IDENTITY_CONFLICT, app.openAppLink(register(w.carol)))
        val atB = app.at<EntryScreen.ServerChanged>()
        assertEquals(w.b.instance.origin, atB.instance.label.origin)
        assertNotNull(atA.journey)
        assertNotSame(atA.journey, atB.journey, "an open question for A must not stand on B's screen")
    }
}
