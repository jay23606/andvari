package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.readVector
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.LifecycleProof
import io.silencelen.andvari.core.crypto.RemovalProof
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.AccountStatePut
import io.silencelen.andvari.core.model.AccountStateResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Security review 2026-10, root cause A §4.2 (branch A5): the account-state blob. Vector rows from
 * `spec/test-vectors/accountstate.json` (shared with web `vault/accountstate.test.ts`), then the sync
 * client against a scripted hostile server: a rolled-back blob is REFUSED (the local copy wins and is
 * written back), and an injected blob does not open.
 */
class AccountStateTest {
    private val crypto = createCryptoProvider()
    private val v: JsonObject = Json.parseToJsonElement(readVector("accountstate.json")).jsonObject
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun docOf(o: kotlinx.serialization.json.JsonElement): AccountStateDoc? =
        if (o is JsonNull) null else AccountState.decode(o.jsonObject.getValue("userId").jsonPrimitive.content, o.toString())

    @Test
    fun vectorBlobOpensAndInjectionsDoNot() {
        val userId = v.getValue("userId").jsonPrimitive.content
        val uvk = Bytes.fromB64(v.getValue("uvkB64").jsonPrimitive.content)
        assertEquals(v.getValue("adUtf8").jsonPrimitive.content, Ad.accountState(userId).decodeToString())
        val plain = Envelope.openB64(crypto, uvk, v.getValue("sampleBlobB64").jsonPrimitive.content, Ad.accountState(userId)).decodeToString()
        assertEquals(docOf(v.getValue("sample")), AccountState.decode(userId, plain))
        for (r in v.getValue("rejectOpen").jsonArray.map { it.jsonObject }) {
            assertFailsWith<CryptoException>(r.getValue("name").jsonPrimitive.content) {
                Envelope.openB64(crypto, uvk, r.getValue("blobB64").jsonPrimitive.content, Ad.accountState(userId))
            }
        }
        for (r in v.getValue("rejectDecode").jsonArray.map { it.jsonObject }) {
            assertFailsWith<AccountStateException>(r.getValue("name").jsonPrimitive.content) {
                AccountState.decode(userId, r.getValue("plaintext").jsonPrimitive.content)
            }
        }
    }

    @Test
    fun mergeRows() {
        val userId = v.getValue("userId").jsonPrimitive.content
        for (r in v.getValue("merge").jsonArray.map { it.jsonObject }) {
            val name = r.getValue("name").jsonPrimitive.content
            val m = AccountState.merge(userId, docOf(r.getValue("local")), docOf(r.getValue("served")), r.getValue("highWater").jsonPrimitive.long)
            val exp = r.getValue("expected").jsonObject
            assertEquals(exp.getValue("rollback").jsonPrimitive.boolean, m.rollback, "rollback $name")
            assertEquals(docOf(exp.getValue("doc")), m.doc, "doc $name")
        }
    }

    // ---- the sync client against a scripted server ----

    private class Server {
        var sealed: String? = null
        var seq: Long = 0
        val puts = mutableListOf<AccountStatePut>()
    }

    private fun api(s: Server): AndvariApi {
        val engine = MockEngine { req ->
            val ct = headersOf(HttpHeaders.ContentType, "application/json")
            if (req.url.encodedPath != "/api/v1/account/state") return@MockEngine respond("{}", HttpStatusCode.NotFound, ct)
            if (req.method == HttpMethod.Put) {
                val put = json.decodeFromString(AccountStatePut.serializer(), (req.body as TextContent).text)
                if (put.baseSeq != s.seq) return@MockEngine respond("""{"error":"stale_state","message":"x"}""", HttpStatusCode.Conflict, ct)
                s.puts.add(put)
                s.sealed = put.sealedState
                s.seq += 1
            }
            respond(json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(s.sealed, s.seq)), HttpStatusCode.OK, ct)
        }
        return AndvariApi("http://fake", HttpClient(engine), Tokens("a", "r"))
    }

    private fun account(): Account {
        val (_, a) = Account.enroll("inv", "state@example.com", "s", "pw pw pw pw", KdfParams(ops = 1, memBytes = 8192), null, null, "dev", crypto)
        return a
    }

    private fun contact(userId: String, at: Long) =
        Contact(userId, Bytes.toB64(ByteArray(32) { 3 }), "Bea", at, Contact.METHOD_TYPED)

    @Test
    fun aRolledBackStateIsRefusedAndTheLocalCopyWins() = runBlocking<Unit> {
        val a = account()
        val server = Server()
        val cache = InMemoryVaultCache()
        val sync = AccountStateSync(api(server), a, cache) { 1000 }
        sync.pin(contact("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", 100))
        val oldBlob = server.sealed!! // seq 1: Bea pinned
        sync.pin(contact("cccccccc-cccc-4ccc-8ccc-cccccccccccc", 200))
        assertEquals(2, sync.contacts().size)

        // The server rolls the blob back to the one-pin version (and its own counter, to look consistent).
        server.sealed = oldBlob
        server.seq = 1
        val again = AccountStateSync(api(server), a, cache)
        again.refresh()
        assertEquals(AccountStateSync.Anomaly.ROLLBACK, again.anomaly)
        assertEquals(2, again.contacts().size, "the rollback cannot remove a pin this device holds")
        // …and the merged copy was written back above the high-water mark.
        val back = a.openAccountState(server.sealed!!)
        assertEquals(2, back.contacts.size)
        assertTrue(back.seq > 2)
    }

    @Test
    fun aWithheldStateAfterOneWasSeenIsARollback() = runBlocking<Unit> {
        val a = account()
        val server = Server()
        val cache = InMemoryVaultCache()
        AccountStateSync(api(server), a, cache).pin(contact("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", 100))
        server.sealed = null
        server.seq = 0
        val again = AccountStateSync(api(server), a, cache)
        again.refresh()
        assertEquals(AccountStateSync.Anomaly.ROLLBACK, again.anomaly)
        assertEquals(1, again.contacts().size)
    }

    /** The server cannot ADD a pin: a blob it mints does not open under our UVK/AD. */
    @Test
    fun anInjectedStateDoesNotOpenAndAddsNothing() = runBlocking<Unit> {
        val a = account()
        val attacker = account() // a different UVK
        val forged = AccountState.withContact(AccountState.empty(a.userId).copy(seq = 50), contact("dddddddd-dddd-4ddd-8ddd-dddddddddddd", 1))
        val server = Server().apply {
            // Sealed for OUR userId but under a key the server chose.
            sealed = Envelope.sealB64(crypto, ByteArray(32) { 9 }, AccountState.encode(forged).encodeToByteArray(), Ad.accountState(a.userId))
            seq = 7
        }
        val sync = AccountStateSync(api(server), a, InMemoryVaultCache())
        sync.refresh()
        assertEquals(AccountStateSync.Anomaly.UNREADABLE, sync.anomaly)
        assertTrue(sync.contacts().isEmpty(), "an injected pin is never adopted")
        // Another account's genuine blob does not open in our slot either.
        assertFailsWith<Exception> { a.openAccountState(attacker.sealAccountState(AccountState.empty(attacker.userId))) }
    }

    @Test
    fun aStaleWriteRetriesAfterAMerge() = runBlocking<Unit> {
        val a = account()
        val server = Server()
        val cache = InMemoryVaultCache()
        val first = AccountStateSync(api(server), a, cache)
        val second = AccountStateSync(api(server), a, InMemoryVaultCache()) // another device of the same account
        first.pin(contact("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", 100))
        second.pin(contact("cccccccc-cccc-4ccc-8ccc-cccccccccccc", 200))
        assertEquals(setOf("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "cccccccc-cccc-4ccc-8ccc-cccccccccccc"), a.openAccountState(server.sealed!!).contacts.map { it.userId }.toSet())
    }

    // ---- A13 (security review 2026-10, q01): a human unpin / re-pin wins the merge under cross-device clock skew ----

    private val u = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private val me = "33333333-3333-4333-8333-333333333333"

    @Test
    fun anUnpinOnASlowClockStillRemovesThePinAnotherDeviceRecordedLater() {
        // Device A (clock ahead) pinned at 5000; device B (clock behind) unpins at 1000.
        val pinned = AccountState.withContact(AccountState.empty(me).copy(seq = 1), contact(u, 5_000))
        val unpinned = AccountState.withoutContact(pinned, u, 1_000)
        assertTrue((unpinned.contactTombstones[u] ?: -1) >= 5_000, "the tombstone is pushed to the pin it removes")
        // The next refresh merges B's copy with A's (still pinned): the human's unpin holds.
        val merged = AccountState.merge(me, unpinned, pinned, 0).doc
        assertTrue(merged.contacts.none { it.userId == u }, "a merge must not revive an unpinned contact")
        assertTrue(AccountState.merge(me, pinned, unpinned, 0).doc.contacts.none { it.userId == u }, "order-independent")
    }

    @Test
    fun aRePinOnASlowClockSurvivesTheTombstoneItReplaces() {
        val tomb = AccountState.withoutContact(AccountState.withContact(AccountState.empty(me).copy(seq = 1), contact(u, 100)), u, 5_000)
        val repinned = AccountState.withContact(tomb, contact(u, 1_000))
        val merged = AccountState.merge(me, repinned, tomb, 0).doc
        assertEquals(listOf(u), merged.contacts.map { it.userId }, "the re-pin outranks the older-in-intent tombstone")
    }

    @Test
    fun aReVerificationWithAChangedKeyOnASlowClockWinsTheMerge() {
        val oldPin = AccountState.withContact(AccountState.empty(me).copy(seq = 1), contact(u, 5_000))
        val newKey = Contact(u, Bytes.toB64(ByteArray(32) { 9 }), "Bea", 1_000, Contact.METHOD_TYPED)
        val reverified = AccountState.withContact(oldPin, newKey)
        val merged = AccountState.merge(me, reverified, oldPin, 0).doc
        assertEquals(newKey.identityPub, merged.contact(u)?.identityPub, "the newer human act wins, not the faster clock")
        // The same pin re-saved does not churn its time.
        assertEquals(5_000, AccountState.withContact(oldPin, contact(u, 1_000)).contact(u)?.verifiedAt)
    }

    @Test
    fun verifyingAgainWithoutAnAddressKeepsTheAddressRecordedForTheSameKey() {
        // Sharing review 2026-11 (item 7): a re-check from a members list (no address typed) must not drop the address
        // recorded when they were verified by it; a re-verification of another key, or with an address, says its own.
        val typed = Contact(u, Bytes.toB64(ByteArray(32) { 3 }), "Bea", 1_000, Contact.METHOD_TYPED, "bea@example.com")
        val doc = AccountState.withContact(AccountState.empty(me).copy(seq = 1), typed)
        val again = AccountState.withContact(doc, Contact(u, typed.identityPub, "Bea B", 2_000, Contact.METHOD_QR))
        assertEquals("bea@example.com", again.contact(u)?.email)
        assertEquals(Contact.METHOD_QR, again.contact(u)?.method, "the rest of the pin is the new verification's")
        val otherKey = AccountState.withContact(doc, Contact(u, Bytes.toB64(ByteArray(32) { 9 }), "Bea", 2_000, Contact.METHOD_QR))
        assertNull(otherKey.contact(u)?.email, "another key: nothing carried over")
        val newAddress = AccountState.withContact(doc, typed.copy(email = "b@example.com", verifiedAt = 2_000))
        assertEquals("b@example.com", newAddress.contact(u)?.email)
    }

    @Test
    fun ownOffersMergeByOfferIdAndACancelAnywhereWins() {
        // Sharing review 2026-11 (finding 1).
        val v = "66666666-6666-4666-8666-666666666666"
        val o1 = OwnOffer(v, "11111111-1111-4111-8111-111111111111", u, 100)
        val o2 = OwnOffer(v, "22222222-2222-4222-8222-222222222222", u, 200)
        val a = AccountState.withOwnOffers(AccountState.empty(me).copy(seq = 1), listOf(o1, o2))
        val b = AccountState.withOwnOffers(AccountState.empty(me).copy(seq = 2), listOf(o1.copy(cancelledAt = 150)))
        val merged = AccountState.merge(me, a, b, 0).doc
        assertEquals(listOf(o1.copy(cancelledAt = 150), o2), merged.ownOffers)
        assertEquals(merged, AccountState.merge(me, b, a, 0).doc.copy(seq = merged.seq), "order-independent")
        assertEquals(listOf(o1.copy(cancelledAt = 150), o2), AccountState.merge(me, a, b, 5).doc.ownOffers, "a rollback cannot drop one")
        // Malformed offers are never recorded; the newest OFFER_CAP stay.
        assertTrue(AccountState.withOwnOffers(AccountState.empty(me), listOf(OwnOffer(v, "not-a-uuid", u, 1))).ownOffers.isEmpty())
        val many = (0 until AccountState.OFFER_CAP + 5).map { i -> OwnOffer(v, "00000000-0000-4000-8000-${i.toString().padStart(12, '0')}", u, i.toLong()) }
        val capped = AccountState.withOwnOffers(AccountState.empty(me), many).ownOffers
        assertEquals(AccountState.OFFER_CAP, capped.size)
        assertEquals(5L, capped.minOf { it.createdAt }, "the oldest go first")
        // A document with offers round-trips; one without them encodes as before (older clients read it).
        val doc = AccountState.withOwnOffers(AccountState.empty(me).copy(seq = 3), listOf(o1))
        assertEquals(doc, AccountState.decode(me, AccountState.encode(doc)))
        assertFalse(AccountState.encode(AccountState.empty(me)).contains("ownOffers"))
        assertFalse(AccountState.encode(doc).contains("cancelledAt"), "omitted while the offer stands")
        assertFailsWith<AccountStateException> { AccountState.decode(me, AccountState.encode(doc).replace(o1.toUserId, "x")) }
    }

    // ---- A13 review RF3: a consumed nonce keeps the EARLIEST time any device recorded for it ----

    private val nonceVault = "66666666-6666-4666-8666-666666666666"

    @Test
    fun withConsumedKeepsTheEarliestTimeForARepeatedNonce() {
        val doc = AccountState.empty(me).copy(seq = 1, consumedNonces = mapOf(nonceVault to listOf(ConsumedNonce("v1-nonce-a", 100))))
        // This device's own row for the same nonce is LATER (it consumed it after another device did): the record stays put.
        val later = AccountState.withConsumed(doc, mapOf(nonceVault to listOf(ConsumedNonce("v1-nonce-a", 5_000), ConsumedNonce("v1-nonce-c", 200))))
        assertEquals(listOf(ConsumedNonce("v1-nonce-c", 200), ConsumedNonce("v1-nonce-a", 100)), later.consumedNonces[nonceVault])
        // ...and an EARLIER local row moves the record back to it.
        val earlier = AccountState.withConsumed(
            doc.copy(consumedNonces = mapOf(nonceVault to listOf(ConsumedNonce("v1-nonce-a", 5_000)))),
            mapOf(nonceVault to listOf(ConsumedNonce("v1-nonce-a", 100))),
        )
        assertEquals(listOf(ConsumedNonce("v1-nonce-a", 100)), earlier.consumedNonces[nonceVault])
    }

    @Test
    fun aLaterReRecordingCannotLaunderAReplayedV1RemovalIntoTheWindow() {
        // Device D consumed a v1 removal at t=1_000. Another device of the account later wrote the SAME nonce with a fresh
        // time (an N-1 build's already_recorded, or its own valid_legacy) at t=50_000_000. A device that saw the vault go
        // live again at t=40_000_000 is then shown the proof replayed: for a v1 proof the record's time is the only time,
        // so it must still be D's, and the replay is the anomaly, not a calm already_recorded.
        val key = crypto.randomBytes(32)
        val nonce = "v1-nonce-a"
        val d = AccountState.empty(me).copy(seq = 3, consumedNonces = mapOf(nonceVault to listOf(ConsumedNonce(nonce, 1_000))))
        val e = AccountState.empty(me).copy(seq = 4, consumedNonces = mapOf(nonceVault to listOf(ConsumedNonce(nonce, 50_000_000))))
        for ((local, served) in listOf(d to e, e to d)) {
            val at = AccountState.merge(me, local, served, 0).doc.consumedNonces.getValue(nonceVault).associate { it.nonce to it.issuedAt }
            assertEquals(1_000L, at[nonce], "the earliest consumption survives the merge, whichever copy is served")
            val decision = RemovalProof.decide(
                crypto, key, nonceVault, me, "removed", 1, LifecycleProof.remove(crypto, key, nonceVault, me, nonce), nonce, null,
                consumed = emptySet(), consumedAccount = at.keys, liveSince = 40_000_000, now = 50_000_100, consumedAccountAt = at,
            )
            assertEquals(RemovalProof.Verdict.ANOMALY, decision.verdict, "a replay after the re-add is the anomaly")
            assertEquals("window", decision.step)
        }
    }
}
