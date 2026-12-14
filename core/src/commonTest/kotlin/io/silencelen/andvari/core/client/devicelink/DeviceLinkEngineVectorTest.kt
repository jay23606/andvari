package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.link.MemoryAccountState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.crypto.withId01
import io.silencelen.andvari.core.trust.DeviceLink
import io.silencelen.andvari.core.model.wire.DeviceLinkPollResponse
import io.silencelen.andvari.core.model.wire.LinkCreatedResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.DeviceLinkUrl
import io.silencelen.andvari.core.trust.b64
import io.silencelen.andvari.core.trust.o
import io.silencelen.andvari.core.trust.rows
import io.silencelen.andvari.core.trust.s
import io.silencelen.andvari.core.trust.vector
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.devicelink.HybridLinkAddendumSeam as A
import io.silencelen.andvari.core.client.devicelink.HybridLinkTestSeam as S

/**
 * Grades the device-link ENGINE ([WireDeviceLinks]) on the rows of `spec/test-vectors/devicelink.json` that can drive it:
 * the existing device's claim checks, the fixed claim, the reveal, the code and the typed digits; the new device's
 * single nonceE and its checks on `outer` before any password prompt. The engine is given the vector's link secret, key
 * pairs and nonces; a scripted server answers each poll as the row says, serving each row's claim exactly as the file
 * writes it.
 *
 * With the hybrid seal the claim carries nKem, and the claim MAC and the code cover it; the new device is handed the
 * file's ML-KEM pair (from its seed), so the code it shows is the file's. A served claim with no nKem is a link request
 * the server stored before its update: the existing device ends it with its own stop ([A.CLAIM_FROM_BEFORE_THE_UPDATE]),
 * posting no nonce. The file's `outer` rows are seals of the form before the hybrid seal: served as that form, each one
 * under a right MAC is [A.OLD_SEAL_STOP], each one under a wrong MAC `bad_mac`, and nothing derived from a password is sent.
 *
 * Not driven here: the `bundle` rows. Their pin checks name a verified card chain only by its hashes, and the engine
 * fetches and verifies real card frames, which the file does not carry; the shared verifiers' own test grades those rows on
 * `DeviceLink.openBundle` and `checkBundle`, the functions the engine calls ([DeviceLinkFlowsTest] drives the engine
 * through each of their stops with real frames).
 */
class DeviceLinkEngineVectorTest {
    private val crypto = createCryptoProvider()
    private val v = vector("devicelink.json")
    private val origin = v.s("origin")
    private val secret = v.o("link").b64("secretB64")
    private val newDevice = v.o("newDevice")
    private val nonceE = v.o("existingDevice").b64("nonceEB64")
    private val validClaim: JsonObject = v.rows("claim").first { it.s("name") == "valid" }.o("claim")

    /** E's view as the server's JSON, with [claim] exactly as the file writes it (no member added, none dropped). */
    private fun viewOf(state: String, expiresAt: Long, claim: JsonObject?, nonceE: String? = null, nonceN: String? = null): String =
        buildJsonObject {
            put("state", state)
            put("expiresAt", expiresAt)
            if (claim != null) put("claim", claim)
            if (nonceE != null) put("nonceE", nonceE)
            if (nonceN != null) put("nonceN", nonceN)
        }.toString()

    /** Whether a claim object names no nKem: the member absent or null. */
    private fun noKem(o: JsonObject): Boolean = o[S.CLAIM_KEM_FIELD] == null || o[S.CLAIM_KEM_FIELD] is JsonNull

    /** A server whose answers are scripted per route; every other route has no answer. */
    private class Scripted(override val origin: String, val instance: FakeInstance) : WireClient {
        val views = ArrayDeque<String>()
        val polls = ArrayDeque<DeviceLinkPollResponse>()
        val calls = ArrayList<WireRoute>()
        val claims = ArrayList<String>()

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        @Suppress("UNCHECKED_CAST")
        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            calls += route
            fun <R> ok(text: String): WireResult<R> = WireResult.Ok(decode(text) as R, 200)
            return when (route) {
                WireRoute.DEVICE_LINK_CREATE -> ok(WireJson.json.encodeToString(LinkCreatedResponse.serializer(), LinkCreatedResponse(instance.now + 300_000, 300_000)))
                WireRoute.DEVICE_LINK_VIEW -> ok(if (views.size > 1) views.removeFirst() else views.first())
                WireRoute.DEVICE_LINK_POLL -> ok(WireJson.json.encodeToString(DeviceLinkPollResponse.serializer(), if (polls.size > 1) polls.removeFirst() else polls.first()))
                WireRoute.DEVICE_LINK_CLAIM -> {
                    claims += bodyJson ?: ""
                    ok("{}")
                }
                WireRoute.DEVICE_LINK_NONCE, WireRoute.DEVICE_LINK_CANCEL, WireRoute.DEVICE_LINK_REVEAL -> ok("{}")
                WireRoute.INSTANCE -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                else -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
        }
    }

    private suspend fun existingDevice(server: Scripted, nonceE: ByteArray = this.nonceE): Pair<WireDeviceLinks, ExistingStep.Shown> {
        val state = MemoryDeviceState()
        val trust = server.instance.pinnedTrust(state)
        val seed = ByteArray(32) { 1 }
        val acct = LinkAccount(origin, "alice@example.com", LinkText.uuid('1'), LinkText.uuid('d'), "Alice",
            ByteArray(32) { 2 }, crypto.boxKeypairFromSeed(seed), crypto.signKeypairFromSeed(seed),
            AccountKem.fromIdentitySeed(crypto, seed.copyOf()), MemoryAccountState())
        val randoms = ArrayDeque(listOf(secret, nonceE))
        val e = WireDeviceLinks({ server }, trust, state, crypto, { server.instance.now }, { acct }, KnownDevices(state, crypto), { }, { _, _ -> },
            "Laptop", "desktop", random = { n -> randoms.removeFirst().also { require(it.size == n) }.copyOf() })
        return e to assertIs<ExistingStep.Shown>(e.create())
    }

    private fun e(step: ExistingStep): String = when (step) {
        is ExistingStep.Stopped -> step.reason.code
        is ExistingStep.ClaimFixed, is ExistingStep.TypeDigits, is ExistingStep.Approvable -> "ok"
        else -> "unexpected ${step::class.simpleName}"
    }

    @Test fun existingDevice_claimRows() = runBlocking<Unit> {
        val rows = v.rows("claim")
        assertTrue(rows.size >= 14)
        for (r in rows) {
            val server = Scripted(origin, FakeInstance(crypto, origin = origin))
            val (engine, shown) = existingDevice(server)
            val claim = r.o("claim")
            server.views += viewOf("claimed", server.instance.now + 300_000, claim)
            val step = engine.advance(shown)
            if (noKem(claim)) {
                // A claim with no nKem: the shared check refuses it as outside its type, and through the engine it is a link
                // request the server stored before its update. Its own stop, never unreachable or a tampering verdict, and no
                // nonce is posted.
                assertEquals("bad_claim", r.o("expect").s("verdict"), "${r.s("name")}: the shared check")
                assertEquals(A.CLAIM_FROM_BEFORE_THE_UPDATE.code, e(step), r.s("name"))
                assertTrue(WireRoute.DEVICE_LINK_NONCE !in server.calls, "${r.s("name")}: no nonce")
                continue
            }
            assertEquals(r.o("expect").s("verdict"), e(step), r.s("name"))
            // A bad claim cancels the link; a good one is fixed and answered with nonceE.
            if (step is ExistingStep.Stopped) assertTrue(WireRoute.DEVICE_LINK_CANCEL in server.calls && WireRoute.DEVICE_LINK_NONCE !in server.calls, r.s("name"))
            else assertTrue(WireRoute.DEVICE_LINK_NONCE in server.calls, r.s("name"))
        }
    }

    @Test fun existingDevice_aLaterClaimMustBeTheFixedOne() = runBlocking<Unit> {
        for (r in v.rows("claimChanged")) {
            val server = Scripted(origin, FakeInstance(crypto, origin = origin))
            val (engine, shown) = existingDevice(server)
            server.views += viewOf("claimed", 0, r.o("fixed"))
            server.views += viewOf("claimed", 0, r.o("later"))
            val fixed = assertIs<ExistingStep.ClaimFixed>(engine.advance(shown))
            val verdict = when (val next = engine.advance(fixed)) {
                is ExistingStep.Stopped -> next.reason.code
                else -> "ok"
            }
            assertEquals(r.o("expect").s("verdict"), verdict, r.s("why"))
        }
    }

    @Test fun existingDevice_revealCodeAndTypedDigits() = runBlocking<Unit> {
        for (r in v.rows("reveal")) {
            val server = Scripted(origin, FakeInstance(crypto, origin = origin))
            val (engine, shown) = existingDevice(server)
            server.views += viewOf("claimed", 0, validClaim)
            server.views += viewOf("revealed", 0, validClaim, Bytes.toB64(nonceE), r.s("revealB64"))
            val fixed = assertIs<ExistingStep.ClaimFixed>(engine.advance(shown))
            assertEquals(r.o("expect").s("verdict"), e(engine.advance(fixed)), r.s("why"))
        }
        // Every typed-code row: its inputs are the `code` row whose code it names (a row may name another code than the first,
        // such as the one with a leading zero), the engine computes that code from them, and `typed` goes in untouched.
        val first = v.rows("code").first()
        for (r in v.rows("typedCode")) {
            val inputs = v.rows("code").first { it.s("code") == r.s("code") }
            // The fixture's link, claim (nPub and nKem) and nonceN are the first row's; only nonceE comes from this device's randomness.
            for (f in listOf("linkId", "nPubB64", A.KEM_HASH, "nonceNB64")) assertEquals(first.s(f), inputs.s(f), "${r.s("why")}: $f")
            val rowNonceE = inputs.b64("nonceEB64")
            val server = Scripted(origin, FakeInstance(crypto, origin = origin))
            val (engine, shown) = existingDevice(server, rowNonceE)
            server.views += viewOf("claimed", 0, validClaim)
            server.views += viewOf("revealed", 0, validClaim, Bytes.toB64(rowNonceE), newDevice.s("nonceNB64"))
            val type = assertIs<ExistingStep.TypeDigits>(engine.advance(assertIs<ExistingStep.ClaimFixed>(engine.advance(shown))))
            val verdict = when (val next = engine.typeDigits(type, r.s("typed"))) {
                is ExistingStep.Approvable -> "ok"
                is ExistingStep.Stopped -> next.reason.code
                else -> "unexpected"
            }
            assertEquals(r.o("expect").s("verdict"), verdict, r.s("why"))
            if (verdict != "ok") assertTrue(WireRoute.DEVICE_LINK_CANCEL in server.calls, "a mismatch cancels the link")
        }
    }

    /** N with the vector's key pairs and nonceN, pinned (password pin) at [pinned], started from a link to that origin. */
    private suspend fun newDevice(pinned: String): Triple<WireDeviceLinks, Scripted, NewStep.Claimed> {
        val server = Scripted(pinned, FakeInstance(crypto, origin = pinned))
        val state = MemoryDeviceState()
        val trust = server.instance.pinnedTrust(state)
        val pair = KeyPairBytes(newDevice.b64("nPubB64"), newDevice.b64("nSecB64"))
        val kem = MlKem768.keypairFromSeed(crypto, newDevice.b64(A.NEW_DEVICE_KEM_SEED))
        val n = S.engine({ server }, trust, state, crypto, { server.instance.now }, { null }, KnownDevices(state, crypto), { }, { _, _ -> },
            "Pixel 9", "android",
            ephemeral = { KeyPairBytes(pair.publicKey.copyOf(), pair.privateKey.copyOf()) },
            ephemeralKem = { KeyPairBytes(kem.publicKey.copyOf(), kem.privateKey.copyOf()) },
            random = { newDevice.b64("nonceNB64") })
        val url = DeviceLinkUrl.compose(pinned, secret)!!
        val claimed = assertIs<NewStep.Claimed>(n.start(url, GateEntry.LINK_DEVICE_SCREEN))
        // The claim N posted carries the file's nKem: the code it shows below is the file's code over that key.
        val posted = WireJson.json.parseToJsonElement(server.claims.single()).jsonObject
        assertEquals(newDevice.s(A.NEW_DEVICE_KEM), (posted[S.CLAIM_KEM_FIELD] as JsonPrimitive).content, "the claim carries the file's nKem")
        return Triple(n, server, claimed)
    }

    @Test fun newDevice_holdsTheFirstNonceE() = runBlocking<Unit> {
        for (r in v.rows("nonceChanged")) {
            val (n, server, claimed) = newDevice(origin)
            server.polls += DeviceLinkPollResponse("claimed", r.s("heldB64"))
            server.polls += DeviceLinkPollResponse("revealed", r.s("servedB64"))
            val shown = assertIs<NewStep.ShowCode>(n.advance(claimed))
            assertEquals(v.rows("code").first().s("code"), shown.code, "the code from the vector's nonces")
            val verdict = when (val next = n.advance(shown)) {
                is NewStep.Stopped -> next.reason.code
                else -> "ok"
            }
            assertEquals(r.o("expect").s("verdict"), verdict, r.s("why"))
        }
    }

    @Test fun newDevice_outerRowsBeforeAnyPasswordPrompt() = runBlocking<Unit> {
        val rows = v.rows("outer")
        assertTrue(rows.size >= 26)
        val keys = DeviceLink.deriveKeys(crypto, secret)
        for (r in rows) {
            // The rows' `outer` blobs are bare seals of the form before the hybrid seal, written before the algorithm id (spec 01
            // §6.7), and approveMac covers the sealed bytes as they are sent. Each row is served as that form, 0x01 in front of
            // its seal; a row whose MAC is the genuine one over its bare bytes gets the genuine MAC over those bytes and stops as
            // the old form, a row whose MAC is wrong keeps it and stops as bad_mac.
            val bare = r.b64("outerB64")
            val old = withId01(bare)
            val genuine = r.s("approveMac") == DeviceLink.approveMac(crypto, keys, bare)
            val mac = if (genuine) DeviceLink.approveMac(crypto, keys, old) else r.s("approveMac")
            val (n, server, claimed) = newDevice(r.s("pinnedOrigin"))
            server.polls += DeviceLinkPollResponse("approved", Bytes.toB64(nonceE), Bytes.toB64(old), mac)
            val step = n.advance(claimed)
            val verdict = when (step) {
                is NewStep.Stopped -> step.reason.code
                is NewStep.PasswordNeeded -> "ok"
                else -> "unexpected ${step::class.simpleName}"
            }
            if (genuine) {
                assertEquals(A.OLD_SEAL_STOP, assertIs<NewStep.Stopped>(step, r.s("name")).reason, r.s("name"))
            } else {
                assertEquals(r.o("expect").s("verdict"), verdict, r.s("name"))
                assertEquals("bad_mac", verdict, r.s("name"))
            }
            assertTrue(WireRoute.PRELOGIN !in server.calls && WireRoute.DEVICE_LINK_PICKUP !in server.calls, "${r.s("name")}: nothing derived from a password was sent")
        }
    }

    @Test fun newDevice_theValidRowsOuter_stopsByItsIdBeforeAnyPassword() = runBlocking<Unit> {
        val valid = v.rows("outer").first { it.s("name") == "valid" }
        val bare = valid.b64("outerB64")
        // The stop of its own: never folded into a form that needs a newer andvari (that says the opposite) or into one that
        // does not open.
        assertEquals(S.OLD_SEAL, A.OLD_SEAL_STOP.code)
        assertNotEquals(DeviceLinkStop.NEEDS_NEWER_ANDVARI, A.OLD_SEAL_STOP)
        assertNotEquals(DeviceLinkStop.OUTER_UNOPENABLE, A.OLD_SEAL_STOP)
        // Its bare bytes under their own MAC are read by the first byte: 0x01 is the old form, 0x02 the hybrid seal (and these
        // bytes are no hybrid seal), any other a form that needs a newer andvari.
        run {
            val (n, server, claimed) = newDevice(valid.s("pinnedOrigin"))
            server.polls += DeviceLinkPollResponse("approved", Bytes.toB64(nonceE), valid.s("outerB64"), valid.s("approveMac"))
            val step = assertIs<NewStep.Stopped>(n.advance(claimed))
            val want = when (bare[0].toInt() and 0xff) {
                0x01 -> A.OLD_SEAL_STOP
                0x02 -> DeviceLinkStop.OUTER_UNOPENABLE
                else -> DeviceLinkStop.NEEDS_NEWER_ANDVARI
            }
            assertEquals(want, step.reason)
            assertTrue(WireRoute.PRELOGIN !in server.calls && WireRoute.DEVICE_LINK_PICKUP !in server.calls, "nothing derived from a password was sent")
        }
        // The same seal with 0x01 in front, under the genuine MAC over those bytes: a working outer of the form before the hybrid
        // seal is the old form's stop.
        run {
            val keys = DeviceLink.deriveKeys(crypto, secret)
            val old = withId01(bare)
            val (n, server, claimed) = newDevice(valid.s("pinnedOrigin"))
            server.polls += DeviceLinkPollResponse("approved", Bytes.toB64(nonceE), Bytes.toB64(old), DeviceLink.approveMac(crypto, keys, old))
            assertEquals(A.OLD_SEAL_STOP, assertIs<NewStep.Stopped>(n.advance(claimed)).reason)
            assertTrue(WireRoute.PRELOGIN !in server.calls && WireRoute.DEVICE_LINK_PICKUP !in server.calls, "nothing derived from a password was sent")
        }
    }
}
