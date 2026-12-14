package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.OperatorResult
import io.silencelen.andvari.core.app.RegistrationVia
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.ServerSetupStep
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.link.LinkServer
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.CardSignSpy
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.PINNED_EMAIL
import io.silencelen.andvari.core.client.onboard.SetupCardPinnedSeam
import io.silencelen.andvari.core.client.onboard.SetupOffers
import io.silencelen.andvari.core.client.onboard.acceptedPutJson
import io.silencelen.andvari.core.client.onboard.pinRecords
import io.silencelen.andvari.core.client.onboard.pinnedStrong
import io.silencelen.andvari.core.client.onboard.rivalBlock
import io.silencelen.andvari.core.client.onboard.withheldInstanceJson
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.InstanceSetup
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.InstanceKind
import io.silencelen.andvari.core.trust.LinkOffer
import io.silencelen.andvari.core.trust.LinkUrl
import io.silencelen.andvari.core.trust.Links
import io.silencelen.andvari.core.trust.SetupOfferFields
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The two engine roads into "Finish setting up this server" on a desktop that already pins the server's card 0: the
 * operator console's finish (`OperatorApi.finishServerSetup`) and the server setup screen's "Try again" after
 * NOT_UPLOADED (`EntryApi.retryServerSetup`).
 *
 * Attack: the server serves the genuine chain to the engine's own card read (so the card check before credentials holds
 * for the run), then withholds every card from SetupResume's read of `GET /instance` and serves a setup block of its
 * choosing (or none, leaving the kept offer); it takes any card 0 it is sent as stored. Today either road signs a rival
 * card 0 with the genuine operator key and sends it.
 *
 * Must hold: either road answers the seam's refusal, signs no card, sends no card, and changes no pin record.
 */
class SetupCardPinnedEngineTest {
    private val crypto = createCryptoProvider()
    private val hour = 3_600_000L

    /** What stands in front of the server: the first card upload's answer lost, and later the withholding. */
    private class Front {
        var loseCardAnswer = true
        var withhold = false
        var block: InstanceSetup? = null
        val rivalPuts = ArrayList<String>()
    }

    private class World(val server: LinkServer, val app: EngineDesktopAppApi, val state: MemoryDeviceState, val url: String, val spy: CardSignSpy, val front: Front) {
        val origin: String get() = server.instance.origin
    }

    /** A server with no card yet and one setup link for its own address; a desktop app whose engine signs through a spy. */
    private fun world(): World {
        val server = LinkServer(crypto, FakeInstance(crypto, withCard = false))
        val secret = ByteArray(32) { 4 }
        val keys = Links.deriveKeys(crypto, secret)
        val offer = LinkOffer.encodeSetup(SetupOfferFields(keys.linkId, server.instance.origin, server.instance.instanceId, "Family",
            InstanceKind.PRIVATE, null, server.instance.now + hour))
        server.rows[keys.linkId] = LinkServer.Row(keys.linkId, "setup", Bytes.toB64(LinkOffer.seal(crypto, keys, offer)), server.instance.now + hour, null, null, null)
        val url = LinkUrl.compose(server.instance.origin, secret, null)!!
        val state = MemoryDeviceState()
        val front = Front()
        val spy = CardSignSpy(crypto)
        var self: EngineAppApi? = null
        val asApp = object : WireClient {
            override val origin: String = server.instance.origin

            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

            override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

            @Suppress("UNCHECKED_CAST")
            private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                val inner: suspend () -> WireResult<T> = { server.client(self?.keeper?.session?.userId).passOn(route, pathParams, query, bodyJson, proof, authenticated, decode) }
                if (front.withhold && route == WireRoute.INSTANCE) return WireResult.Ok(decode(withheldInstanceJson(front.block)), 200)
                if (route == WireRoute.INSTANCE_CARD_PUT) {
                    if (front.withhold) {
                        front.rivalPuts += bodyJson!!
                        return WireResult.Ok(decode(acceptedPutJson(crypto, bodyJson)), 200)
                    }
                    if (front.loseCardAnswer) {
                        inner()
                        return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    }
                }
                return inner()
            }
        }
        val transport = BearerTransport(mapOf(server.instance.origin to asApp)).also { it.sessionRoutesNeedBearer = true }
        val app = SetupCardPinnedSeam.desktopApp(transport, state, spy) { server.instance.now }
        self = app
        app.start()
        return World(server, app, state, url, spy, front)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** The setup link typed under "Use your own server", the operator registered; card 0 stored, its answer lost. */
    private suspend fun World.registeredNotUploaded(): EntryScreen.ServerSetup {
        app.entry.openOwnServer(app.at())
        assertEquals(ServerResult.DONE, app.entry.submitServerAddress(app.at<EntryScreen.OwnServer>(), url))
        val form = app.at<EntryScreen.CreateAccount>()
        assertEquals(RegistrationVia.SETUP_LINK, form.via)
        assertEquals(CreateAccountResult.DONE, app.entry.createAccount(form, NewAccountInput(PINNED_EMAIL, "Operator", pinnedStrong, true)))
        val setup = app.at<EntryScreen.ServerSetup>()
        assertEquals(ServerSetupStep.NOT_UPLOADED, setup.step, "fixture: the answer was lost")
        assertEquals(1, server.instance.cards.size, "fixture: the server stored card 0")
        assertEquals(PinState.None, app.trust.pinState(origin), "fixture: nothing pinned yet")
        front.loseCardAnswer = false
        return setup
    }

    /** The genuine chain verified against the pin in this run (the engine's own card read), then the server withholds. */
    private suspend fun World.verifiedThenWithheld(block: InstanceSetup?) {
        assertIs<CardStatus.Ok>(app.trust.refresh(origin), "fixture: the genuine chain verifies against the pin")
        front.block = block
        front.withhold = true
    }

    private fun World.nothingSignedSentOrChanged(mark: Int, records: Map<String, String?>, what: String) {
        assertEquals(0, spy.cardsSignedSince(mark).size, "$what: a card was signed")
        assertEquals(emptyList(), front.rivalPuts, "$what: a card was sent")
        assertEquals(records, pinRecords(state), "$what: a pin record changed")
        assertEquals(1, server.instance.cards.size, "$what: the server holds the one card 0")
    }

    /** The operator console's "Finish setting up this server" on a desktop that pinned its card 0 (EngineOperator). */
    @Test
    fun theOperatorsFinishOnADesktopThatPinsSignsNothingWhenTheServerWithholdsItsCards() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        w.registeredNotUploaded()
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(assertNotNull(a.snapshot.locked), pinnedStrong))
        assertEquals(OperatorResult.DONE, a.operatorApi.finishServerSetup(pinnedStrong), "fixture: the stored card 0 is pinned")
        assertEquals(w.server.instance.card0Hash, assertNotNull(a.trust.pinFor(w.origin)).card0Hash, "fixture: pinned")
        assertTrue(a.snapshot.account!!.prompts.none { it is AccountPrompt.FinishServerSetup }, "the prompt is gated by the pin (today too)")
        w.verifiedThenWithheld(rivalBlock(w.origin))
        val records = pinRecords(w.state)
        val mark = w.spy.mark()
        val answer = a.operatorApi.finishServerSetup(pinnedStrong)
        w.nothingSignedSentOrChanged(mark, records, "operator finish, served a setup block")
        assertEquals(SetupCardPinnedSeam.operatorAnswer, answer, "operator finish: the answer")
    }

    /** The server setup screen's "Try again" after NOT_UPLOADED, on a desktop that pins card 0 by then (EngineEntry). */
    @Test
    fun theTryAgainAfterNotUploadedOnADesktopThatPinsSignsNothingWhenTheServerWithholdsItsCards() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        val setup = w.registeredNotUploaded()
        // This device pins the card 0 the server stored (the one this account signed), behind the screen.
        val card0 = w.server.instance.cards.single()
        val signKey = InstanceCard.verifyChain(crypto, listOf(card0)).chain.cards.single().fields.operatorSignKey
        assertIs<FirstPin.Pinned>(a.trust.pinFromOwnCard0(w.origin, Bytes.toB64(card0), a.keeper.session!!.userId, PINNED_EMAIL, Bytes.fromB64(signKey)),
            "fixture: pinned")
        assertNotNull(SetupOffers(w.state).get(w.origin), "fixture: the setup link's offer is still kept here")
        w.verifiedThenWithheld(rivalBlock(w.origin))
        val records = pinRecords(w.state)

        var mark = w.spy.mark()
        var answer = a.entry.retryServerSetup(setup, pinnedStrong)
        w.nothingSignedSentOrChanged(mark, records, "try again, a kept offer and a setup block")
        assertEquals(SetupCardPinnedSeam.entryAnswer, answer, "try again, a kept offer and a setup block: the answer")

        SetupOffers(w.state).remove(w.origin)
        mark = w.spy.mark()
        answer = a.entry.retryServerSetup(a.at(), pinnedStrong)
        w.nothingSignedSentOrChanged(mark, records, "try again, only a setup block")
        assertEquals(SetupCardPinnedSeam.entryAnswer, answer, "try again, only a setup block: the answer")
    }
}
