package io.silencelen.andvari.core.client.link

import io.silencelen.andvari.core.client.log.CurrentContact
import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.client.state.AccountDocumentCodec
import io.silencelen.andvari.core.client.state.ContactRecord
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.HybridKeyNotAnchoredException
import io.silencelen.andvari.core.crypto.HybridPurpose
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKemRefusedException
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.KeyedLinks
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam as Seam

/**
 * What the contact-pin tests share: two people on one honest link server ([LinkServer], [LinkPerson], whose accounts
 * hold the ML-KEM pair their seeds give), a whole link driven through the real engine, a restart, the seal a vault-log
 * host would make from what the shared reader hands over, and the tampering a test does by hand: an account-state record
 * rewritten as any holder of the account key could, a device-state record edited in place, a frame signed with a
 * person's own signing key. Nothing here decides an outcome; the tests assert.
 */
internal object PinRig {
    val crypto = createCryptoProvider()
    const val HOUR = 3_600_000L
    const val ALICE = KeyedLinks.ALICE
    const val BOB = KeyedLinks.BOB
    const val EK_BYTES = 1184
    private const val ALICE_SEED_BYTE = 1
    private const val BOB_SEED_BYTE = 2

    suspend fun pair(server: LinkServer = LinkServer(crypto)): Pair<LinkPerson, LinkPerson> =
        LinkPerson(crypto, server, ALICE_SEED_BYTE, ALICE, "Alice").start() to LinkPerson(crypto, server, BOB_SEED_BYTE, BOB, "Bob").start()

    /**
     * Another device of [p]'s account: the same seed and the same account state (a copy of the document as [p] holds it),
     * with a device state of its own that has never held any record of [p]'s contacts.
     */
    suspend fun otherDevice(p: LinkPerson): LinkPerson {
        val seedByte = if (p.userId == ALICE) ALICE_SEED_BYTE else BOB_SEED_BYTE
        val q = LinkPerson(crypto, p.server, seedByte, p.userId, p.name).start()
        q.store.doc = p.store.doc
        return q
    }

    // ---------------------------------------------------------------- keys by spec 01 section 5.6

    private fun kemPair(seed: ByteArray): KeyPairBytes = AccountKem.fromIdentitySeed(crypto, seed.copyOf())

    /** The ML-KEM key [p]'s seed gives. */
    fun ekOf(p: LinkPerson): ByteArray = kemPair(p.seed).also { it.privateKey.fill(0) }.publicKey

    /** The ML-KEM private key [p]'s seed gives (to prove a seal opens for [p]). */
    fun dkOf(p: LinkPerson): ByteArray = kemPair(p.seed).privateKey

    fun ekB64(p: LinkPerson): String = Bytes.toB64(ekOf(p))

    /** Another account's ML-KEM key, a valid one: what a record rewritten by someone else, or a forged statement, carries. */
    val otherEk: ByteArray get() = kemPair(ByteArray(32) { (0x4D + 3 * it).toByte() }).also { it.privateKey.fill(0) }.publicKey

    fun sha(bytes: ByteArray): ByteArray = crypto.sha256(bytes)

    fun hex(bytes: ByteArray): String = Bytes.toHexLower(bytes)

    /** [ek] with its first coefficient set to 3,329 (q): 1,184 bytes that FIPS 203's input check refuses. */
    fun fipsRefused(ek: ByteArray): ByteArray = ek.copyOf().also {
        it[0] = 0x01
        it[1] = ((it[1].toInt() and 0xF0) or 0x0D).toByte()
    }

    /** The identity fingerprint by hand (spec 01 section 5.6), with the empty place, from the base provider's SHA-256 only. */
    fun identityFingerprint(identityPub: ByteArray, ekSha256: ByteArray): ByteArray =
        crypto.sha256("andvari/v2|identity-f3".encodeToByteArray() + byteArrayOf(0) + identityPub + ekSha256 + byteArrayOf(0, 0, 0))

    // ---------------------------------------------------------------- a whole link through the engine

    suspend fun create(a: LinkPerson): CreatedLink = assertIs<CreateOutcome.Created>(a.flows.create("connect", HOUR, emptyList())).link

    /** [b] opens [url] and answers; a key-change prompt is acknowledged (the person chose to go on). */
    suspend fun answer(b: LinkPerson, url: String): RecipientStep.Answered {
        var step = b.flows.open(url, GateEntry.SCAN_INVITE)
        if (step is RecipientStep.KeyChanged) step = b.flows.proceed(step)
        return assertIs<RecipientStep.Answered>(b.flows.confirm(assertIs<RecipientStep.Confirm>(step, "$step")))
    }

    /** [a] makes a link, [b] answers it, [a] processes the answer, [b] reads the reveal; no code is typed yet. */
    suspend fun link(a: LinkPerson, b: LinkPerson): CreatedLink {
        val made = create(a)
        val answered = answer(b, made.url)
        val step = a.flows.processAnswers().single()
        assertTrue(step is CreatorStep.Processed || step is CreatorStep.KeyChanged, "the creator took the answer: $step")
        assertIs<RecipientStep.CodeReady>(b.flows.awaitReveal(answered))
        return made
    }

    /** Each side types the code the other side's screen shows. */
    suspend fun compare(a: LinkPerson, b: LinkPerson) {
        assertEquals(CompareResult.Matched, a.flows.typeCode(b.userId, assertNotNull(b.flows.code(a.userId))))
        assertEquals(CompareResult.Matched, b.flows.typeCode(a.userId, assertNotNull(a.flows.code(b.userId))))
    }

    suspend fun linked(a: LinkPerson, b: LinkPerson): CreatedLink = link(a, b).also { compare(a, b) }

    /**
     * A restart of [p]: the account state is written as the sealed document holds it and read back (the codec both ways),
     * and the link engine is made again over the same device state. The server's address is already pinned in that
     * state, so the trust is opened over it as it stands, not pinned a second time.
     */
    suspend fun restart(p: LinkPerson) {
        val text = AccountDocumentCodec.encode(p.userId, p.store.doc)
        p.store.doc = assertNotNull(AccountDocumentCodec.decode(p.userId, text), "the document reads back").document
        p.trust = p.server.instance.trust(p.state)
        p.flows = WireLinkFlows({ p.server.client(if (p.signedIn) p.userId else null) }, p.trust, p.state, p.crypto,
            { p.server.instance.now }, { if (p.signedIn) p.account else null }, true,
            LinkShareRelease { contact, share, uncompared -> p.releases += Triple(contact, share, uncompared); true })
    }

    // ---------------------------------------------------------------- the account state, rewritten by hand

    fun recordOf(p: LinkPerson, userId: String): ContactRecord? = p.store.doc.contacts[userId]

    /** [p]'s record of [userId] rewritten by [edit], as any holder of the account key can write it. */
    fun rewrite(p: LinkPerson, userId: String, edit: (ContactRecord) -> ContactRecord) {
        val r = assertNotNull(recordOf(p, userId), "a record of $userId to rewrite")
        p.store.doc = p.store.doc.copy(contacts = p.store.doc.contacts + (userId to edit(r)))
    }

    fun put(p: LinkPerson, r: ContactRecord) {
        p.store.doc = p.store.doc.copy(contacts = p.store.doc.contacts + (r.userId to r))
    }

    // ---------------------------------------------------------------- the device state, as this build writes it today

    /**
     * This device's record that [contactUserId] under the identity key [identityPubB64] is current here, written in the
     * form the build before key binding writes it: `[{"userId","keyHash","how"}]`, the key hash the SHA-256 of the identity
     * key alone. A device that upgrades holds exactly this.
     */
    fun currencyAsBefore(p: LinkPerson, contactUserId: String, identityPubB64: String) {
        val keyHash = hex(sha(Bytes.fromB64(identityPubB64)))
        p.state.set("ovh.current|${p.account.origin}|${p.userId}", "[{\"userId\":\"$contactUserId\",\"keyHash\":\"$keyHash\",\"how\":\"link\"}]")
    }

    /** Every value of [p]'s device state with one character more: nothing in it reads as it did. */
    fun damageDeviceState(p: LinkPerson) {
        val keys = assertNotNull(p.state.keys())
        assertTrue(keys.isNotEmpty())
        for (k in keys) p.state.set(k, p.state.get(k) + "!")
    }

    private fun codeKey(p: LinkPerson) = Seam.codeStoreKey(p.account.origin, p.userId)

    fun codeRecords(p: LinkPerson): JsonArray = Json.parseToJsonElement(assertNotNull(p.state.get(codeKey(p)), "comparison records")).jsonArray

    private fun latestIndex(records: JsonArray, contactUserId: String): Int {
        val i = records.indices.filter { records[it].jsonObject["contactUserId"]?.jsonPrimitive?.content == contactUserId }
            .maxByOrNull { records[it].jsonObject.getValue("at").jsonPrimitive.long }
        return assertNotNull(i, "a comparison record for $contactUserId")
    }

    /** The other side's key as [p]'s latest comparison record with [contactUserId] holds it (asserted present). */
    fun codeEk(p: LinkPerson, contactUserId: String): ByteArray {
        val r = codeRecords(p).let { it[latestIndex(it, contactUserId)].jsonObject }
        val field = assertNotNull(r[Seam.CODE_EK_FIELD], "the comparison record carries the key (${Seam.CODE_EK_FIELD})")
        return assertNotNull(Seam.codeEkOf(field.jsonPrimitive.content), "the key decodes")
    }

    /** [p]'s latest comparison record with [contactUserId] edited in place in device state (a device-state write by hand). */
    fun editCode(p: LinkPerson, contactUserId: String, edit: (JsonObject) -> JsonObject) {
        val all = codeRecords(p)
        val at = latestIndex(all, contactUserId)
        val next = JsonArray(all.mapIndexed { i, e -> if (i == at) edit(e.jsonObject) else e })
        p.state.set(codeKey(p), next.toString())
    }

    /** [o] with [field] set to the JSON value [value]; the field must exist unless [mayAdd]. */
    fun set(o: JsonObject, field: String, value: kotlinx.serialization.json.JsonElement, mayAdd: Boolean = false): JsonObject {
        if (!mayAdd) assertTrue(field in o, "the record has $field")
        return JsonObject(o + (field to value))
    }

    /** The comparison record's key replaced by [ek] written in the record's own form, and the pin marked not yet saved. */
    fun withCodeEk(o: JsonObject, ek: ByteArray): JsonObject =
        set(set(o, Seam.CODE_EK_FIELD, JsonPrimitive(Seam.codeEkField(ek))), "contactSaved", JsonPrimitive(false), mayAdd = true)

    // ---------------------------------------------------------------- frames signed by hand

    /** A signed frame of [statement] under [purpose], signed by [signing], from raw bytes (spec 01 section 5.1). */
    fun signedFrame(signing: KeyPairBytes, statement: String, purpose: Int): ByteArray {
        val st = statement.encodeToByteArray()
        val sig = crypto.signDetached(signing.privateKey, SignedFrame.signedMessage(purpose, signing.publicKey, st))
        return byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte()) + signing.publicKey + sig + st
    }

    fun statementOf(frame: ByteArray): String = frame.copyOfRange(SignedFrame.STATEMENT_OFFSET, frame.size).decodeToString()

    /** [statement] with the JSON string field [field]'s value replaced; the old value must be there. */
    fun replaceField(statement: String, field: String, from: String, to: String): String {
        val old = "\"$field\":\"$from\""
        assertTrue(old in statement, "$field is $from in $statement")
        return statement.replace(old, "\"$field\":\"$to\"")
    }

    fun replaceOffer(server: LinkServer, linkId: String, envelopeB64: String) {
        val row = server.rows.getValue(linkId)
        server.rows[linkId] = LinkServer.Row(row.linkId, row.kind, envelopeB64, row.expiresAt, row.creator, row.creatorKey, row.tokenHash)
    }

    // ---------------------------------------------------------------- the seal a host makes from the shared reader

    sealed interface SealTry {
        object Refused : SealTry
        class Sealed(val blob: ByteArray) : SealTry
    }

    /**
     * The hybrid seal (purpose grant) to what [c] hands over: its identity key, its ML-KEM key and its anchor, a missing
     * one passed as no bytes. Only the seal's two key refusals are caught; anything else reaches the test.
     */
    fun sealTo(c: CurrentContact): SealTry = try {
        SealTry.Sealed(
            HybridSeal.seal(
                crypto, HybridPurpose.GRANT, Bytes.fromB64(Seam.identityPubOf(c)), Seam.ekOf(c) ?: ByteArray(0), Seam.anchorOf(c) ?: ByteArray(0),
                "probe".encodeToByteArray(),
            ),
        )
    } catch (e: HybridKeyNotAnchoredException) {
        SealTry.Refused
    } catch (e: MlKemRefusedException) {
        SealTry.Refused
    }

    /** True when [blob] opens with [owner]'s own X25519 identity pair and ML-KEM pair. */
    fun opensFor(owner: LinkPerson, blob: ByteArray): Boolean = runCatching {
        HybridSeal.open(crypto, HybridPurpose.GRANT, owner.identity.privateKey, owner.identity.publicKey, dkOf(owner), ekOf(owner), blob)
    }.map { it.decodeToString() == "probe" }.getOrDefault(false)

    /** No seal can be made to the contact from what the shared reader hands over (or it hands over nothing). */
    fun assertNoSeal(c: CurrentContact?, why: String) {
        if (c == null) return
        val s = sealTo(c)
        if (s is SealTry.Sealed) fail("$why: a seal was made to what the reader handed over")
    }

    /** A seal made from what the shared reader hands over opens for [owner] and no one else's ML-KEM key was used. */
    fun assertSealsOnlyTo(owner: LinkPerson, c: CurrentContact?, why: String) {
        val held = assertNotNull(c, "$why: the reader hands the contact over")
        assertContentEquals(ekOf(owner), Seam.ekOf(held), "$why: the pinned key is the owner's own")
        assertContentEquals(sha(ekOf(owner)), Seam.anchorOf(held), "$why: the anchor covers that key")
        val s = assertIs<SealTry.Sealed>(sealTo(held), why)
        assertTrue(opensFor(owner, s.blob), "$why: the seal opens with the owner's own keys")
    }

    /** Whatever the reader hands over, no seal is ever made to [ek]. */
    fun assertNeverSealsTo(ek: ByteArray, c: CurrentContact?, why: String) {
        if (c == null) return
        val held = Seam.ekOf(c)
        val anchor = Seam.anchorOf(c)
        if (held != null && held.contentEquals(ek)) {
            assertFalse(anchor != null && anchor.contentEquals(sha(ek)), "$why: the anchor never covers the swapped key")
        }
        if (anchor != null) assertFalse(anchor.contentEquals(sha(ek)), "$why: this device's anchor never moved to the swapped key")
        val s = sealTo(c)
        if (s is SealTry.Sealed) assertFalse(held != null && held.contentEquals(ek), "$why: sealed to the swapped key")
    }

    // ---------------------------------------------------------------- independent checks for the vector rows

    /** The base64url alphabet, in its order (RFC 4648 section 5). */
    val B64URL: String = (('A'..'Z') + ('a'..'z') + ('0'..'9')).joinToString("") + "-_"

    /** Unpadded base64url of exactly [length] bytes, canonical (unused trailing bits zero), decoded by hand; else null. */
    fun b64urlExact(text: String, length: Int): ByteArray? {
        if (text.length != (length * 4 + 2) / 3) return null
        val out = ByteArray(length)
        var acc = 0
        var bits = 0
        var n = 0
        for (ch in text) {
            val v = B64URL.indexOf(ch)
            if (v < 0) return null
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                if (n >= length) return null
                out[n++] = ((acc shr bits) and 0xFF).toByte()
            }
            acc = acc and ((1 shl bits) - 1)
        }
        if (n != length || acc != 0) return null
        return out
    }

    /** FIPS 203 section 7.2's input check of an encapsulation key, restated by hand: 1,184 bytes, every 12-bit coefficient below 3,329. */
    fun fipsPasses(ek: ByteArray): Boolean {
        if (ek.size != EK_BYTES) return false
        var i = 0
        while (i < 1152) {
            val lo = ek[i].toInt() and 0xFF
            val mid = ek[i + 1].toInt() and 0xFF
            val hi = ek[i + 2].toInt() and 0xFF
            if ((lo or ((mid and 0x0F) shl 8)) >= 3329) return false
            if (((mid shr 4) or (hi shl 4)) >= 3329) return false
            i += 3
        }
        return true
    }

    /** The `pqsig` grammar (spec 01 section 5.1): "none", or 1 to 200 printable ASCII characters, none a quote or a backslash. */
    fun pqSigInGrammar(text: String): Boolean = text.length in 1..200 && text.all { it.code in 0x20..0x7E && it != '"' && it != '\\' }
}
