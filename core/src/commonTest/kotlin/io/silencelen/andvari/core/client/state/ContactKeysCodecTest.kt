package io.silencelen.andvari.core.client.state

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.link.PinRig as R
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam as Seam

/**
 * A contact's keys in the account-state document (spec 02 section 9: `kemKey` is the contact's full ML-KEM-768 key,
 * unpadded base64url, 1,579 characters, 1,184 bytes; `pqSig` the literal "none"; "a single record that fails its own
 * shape (... a malformed key ...) is dropped and counted, and the rest of the document is used"; spec 01 section 5.6):
 *
 * 1. A record with its keys is written with the full key and the empty place, and reads back equal.
 * 2. A record pinned before key binding (no `kemKey`, no `pqSig`) is kept, and no key is invented for it on the way back.
 * 3. A `kemKey` that is not exactly the canonical unpadded base64url of 1,184 bytes that FIPS 203's input check takes drops
 *    the record (and only it), whatever is wrong with it.
 * 4. A `pqSig` outside its grammar drops the record; a filled one inside it is kept as found and written back as it came.
 * 5. The largest account the limits allow (1,000 contacts, each with its full key) fits the sealed cap.
 *
 * Change an assertion only with a written security review.
 */
class ContactKeysCodecTest {
    private val crypto = createCryptoProvider()

    private fun uuid(c: Char): String = "$c".repeat(8) + "-" + "$c".repeat(4) + "-4" + "$c".repeat(3) + "-8" + "$c".repeat(3) + "-" + "$c".repeat(12)

    private val me = uuid('a')
    private val carol = uuid('c')
    private val dan = uuid('e')
    private val device = uuid('d')

    private fun seed(first: Int) = ByteArray(32) { (first + it).toByte() }
    private val pub = Bytes.toB64(crypto.boxKeypairFromSeed(seed(0x10)).publicKey)
    private val ek: ByteArray = AccountKem.fromIdentitySeed(crypto, seed(0x10)).also { it.privateKey.fill(0) }.publicKey
    private val ekB64 = Bytes.toB64(ek)
    private val label = TrustGrammar.encodeName("Carol")!!

    /** A contact object as JSON text; [keys] is the raw JSON of the key fields (empty for none). */
    private fun contactJson(userId: String, keys: String): String =
        "{\"userId\":\"$userId\",\"identityPub\":\"$pub\"$keys,\"label\":\"$label\",\"method\":\"link\",\"verifiedAt\":5,\"compared\":true,\"madeOn\":\"$device\"}"

    /** A document with Carol (whose key fields are [carolKeys]) and Dan, a sound control record with the honest key. */
    private fun docJson(carolKeys: String): String =
        "{\"v\":2,\"userId\":\"$me\",\"seq\":3,\"contacts\":{\"$carol\":${contactJson(carol, carolKeys)},\"$dan\":${contactJson(dan, keysOf(JsonPrimitive(ekB64).toString()))}}}"

    private fun keysOf(kemKeyJson: String?, pqSigJson: String? = JsonPrimitive(Seam.PQ_SIG_NONE).toString()): String =
        (if (kemKeyJson != null) ",\"${Seam.KEM_KEY_FIELD}\":$kemKeyJson" else "") + (if (pqSigJson != null) ",\"${Seam.PQ_SIG_FIELD}\":$pqSigJson" else "")

    private fun decode(text: String) = assertNotNull(AccountDocumentCodec.decode(me, text), "the document as a whole reads")

    @Test fun aRecordWithItsKeysIsWrittenWholeAndReadsBackEqual() {
        val r = Seam.record(carol, pub, ekB64, Seam.PQ_SIG_NONE, label, 5, true, device)
        val doc = AccountDocument(3, mapOf(carol to r), emptyMap(), emptyMap(), emptyMap(), null, emptyMap())
        val text = AccountDocumentCodec.encode(me, doc)
        val c = Json.parseToJsonElement(text).jsonObject.getValue("contacts").jsonObject.getValue(carol).jsonObject
        assertEquals(ekB64, c.getValue(Seam.KEM_KEY_FIELD).jsonPrimitive.content, "the full key, never its hash")
        assertEquals(1579, ekB64.length)
        assertEquals(Seam.PQ_SIG_NONE, c.getValue(Seam.PQ_SIG_FIELD).jsonPrimitive.content)
        val back = decode(text)
        assertEquals(0, back.droppedRecords)
        assertEquals(doc, back.document)
    }

    @Test fun aRecordWithoutKeysIsKeptAndNoKeyIsInvented() {
        val back = decode(docJson(""))
        assertEquals(0, back.droppedRecords)
        val r = back.document.contacts.getValue(carol)
        assertNull(Seam.kemKeyOf(r))
        val again = Json.parseToJsonElement(AccountDocumentCodec.encode(me, back.document)).jsonObject
        assertFalse(Seam.KEM_KEY_FIELD in again.getValue("contacts").jsonObject.getValue(carol).jsonObject)
    }

    @Test fun aKemKeyThatIsNotTheCanonicalFullKeyDropsTheRecord() {
        val std = ekB64.replace('-', '+').replace('_', '/').takeIf { it != ekB64 } ?: ("+" + ekB64.drop(1))
        // 1,184 bytes leave two unused bits in the last character; a canonical writer leaves them zero.
        val alphabet = R.B64URL
        val lastBitSet = ekB64.dropLast(1) + alphabet[alphabet.indexOf(ekB64.last()) or 1]
        val cases = listOf(
            "one character short" to JsonPrimitive(ekB64.dropLast(1)).toString(),
            "one character more" to JsonPrimitive(ekB64 + "A").toString(),
            "padded" to JsonPrimitive(Bytes.toB64(ek) + "=").toString(),
            "standard alphabet" to JsonPrimitive(std).toString(),
            "a spare bit set" to JsonPrimitive(lastBitSet).toString(),
            "with a space" to JsonPrimitive(ekB64.substring(0, 100) + " " + ekB64.substring(101)).toString(),
            "the key in hex" to JsonPrimitive(Bytes.toHexLower(ek)).toString(),
            "the key's hash" to JsonPrimitive(Bytes.toHexLower(crypto.sha256(ek))).toString(),
            "empty" to JsonPrimitive("").toString(),
            "a number" to "1",
            "an object" to "{}",
            "FIPS 203 refuses it" to JsonPrimitive(Bytes.toB64(R.fipsRefused(ek))).toString(),
            "every byte 0xFF" to JsonPrimitive(Bytes.toB64(ByteArray(1184) { -1 })).toString(),
        )
        for ((what, kem) in cases) {
            val back = decode(docJson(keysOf(kem)))
            assertEquals(1, back.droppedRecords, what)
            assertFalse(carol in back.document.contacts, "$what: dropped, never kept with a key it cannot use")
            assertTrue(dan in back.document.contacts, "$what: the rest of the document is used")
        }
        assertTrue(R.fipsPasses(ek) && !R.fipsPasses(R.fipsRefused(ek)), "the refused key is refused by the input check, by hand")
    }

    @Test fun aSignaturePlaceOutsideItsGrammarDropsTheRecordAndAFilledOneIsKeptAsFound() {
        val kem = JsonPrimitive(ekB64).toString()
        for ((what, place) in listOf(
            "empty" to "\"\"", "201 characters" to JsonPrimitive("x".repeat(201)).toString(), "a control character" to "\"\\u0001x\"",
            "not ASCII" to "\"\\u00e9\"", "a number" to "0",
        )) {
            val back = decode(docJson(keysOf(kem, place)))
            assertEquals(1, back.droppedRecords, what)
            assertFalse(carol in back.document.contacts, what)
        }
        val back = decode(docJson(keysOf(kem, JsonPrimitive("later").toString())))
        assertEquals(0, back.droppedRecords, "a filled place is kept as found")
        val r = back.document.contacts.getValue(carol)
        assertEquals("later", Seam.pqSigOf(r))
        assertEquals(ekB64, Seam.kemKeyOf(r))
        val again = Json.parseToJsonElement(AccountDocumentCodec.encode(me, back.document)).jsonObject
        assertEquals("later", again.getValue("contacts").jsonObject.getValue(carol).jsonObject.getValue(Seam.PQ_SIG_FIELD).jsonPrimitive.content)
    }

    @Test fun theLargestAccountWithFullKeysFitsTheSealedCap() {
        fun id(i: Int): String {
            val h = i.toString(16).padStart(12, '0')
            return "00000000-0000-4000-8000-$h"
        }
        val contacts = (1..AccountDocument.MAX_CONTACTS).associate { i ->
            id(i) to Seam.record(id(i), pub, ekB64, Seam.PQ_SIG_NONE, label, i.toLong(), true, device)
        }
        val doc = AccountDocument(9, contacts, emptyMap(), emptyMap(), emptyMap(), null, emptyMap())
        val bounded = AccountMerge.bound(doc, AccountLimits.DEFAULT)
        assertTrue(bounded.fits, "1,000 contacts with full keys fit ${AccountLimits.SEALED_MAX} characters")
        assertEquals(AccountDocument.MAX_CONTACTS, bounded.document.contacts.size, "no contact dropped to fit")
        assertTrue(bounded.document.contacts.values.all { Seam.kemKeyOf(it) == ekB64 }, "no key dropped to fit")
        assertTrue(AccountMerge.sealedChars(doc) <= AccountLimits.SEALED_MAX)
    }
}
