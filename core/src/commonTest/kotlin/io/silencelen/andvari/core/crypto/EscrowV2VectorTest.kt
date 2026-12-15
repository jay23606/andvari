package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Escrow v2 (spec 04 §3 to §4), graded off the SAME `escrow-v2.json` the web engine consumes. The file is history now:
 * every copy in it is a one-key seal (algorithm id 0x01), which no sheet opens. A row refused before the seal is read
 * (the inputs of step 0, the anchor of step 1) keeps its exact verdict; every other row is `old_seal`, decided at the
 * seal's id byte before any key is used.
 */
class EscrowV2VectorTest {
    private val crypto = createCryptoProvider()
    private val v: JsonObject = Json.parseToJsonElement(readVector("escrow-v2.json")).jsonObject
    private fun JsonObject.s(key: String): String = getValue(key).jsonPrimitive.content
    private fun JsonObject.b(key: String): ByteArray = Bytes.fromB64(s(key))
    private fun JsonObject.sOrNull(key: String): String? = get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private val orgSeed get() = v.getValue("org").jsonObject.b("seedB64")
    private val org get() = crypto.boxKeypairFromSeed(orgSeed)
    private val orgKem get() = RecoveryKeys.kemFromSeed(crypto, orgSeed)
    private val member get() = v.getValue("member").jsonObject

    /** The verdicts decided before the seal is read (spec 04 §4 steps 0 and 1). */
    private val beforeTheSeal = setOf(
        EscrowVerdict.BAD_USER_ID.code, EscrowVerdict.BAD_ANCHOR.code, EscrowVerdict.IDENTITY_CHECK_REQUIRED.code,
        EscrowVerdict.IDENTITY_FP_MISMATCH.code, EscrowVerdict.UNANCHORED_NOT_ACKNOWLEDGED.code,
    )

    private fun identityCheckOf(c: JsonObject): IdentityCheck? = c["identityCheck"]?.takeIf { it !is JsonNull }?.jsonObject?.let {
        IdentityCheck(it.s("encryptedIdentitySeedB64"), it.s("identityPubB64"), (it["genesisB64"] as? kotlinx.serialization.json.JsonPrimitive)?.content)
    }

    /**
     * The rows' blobs are bare seals, written before the algorithm id (spec 01 §6.7): each row is graded on its seal
     * with 0x01 in front, the form such a copy has. [bare] hands the reader the row's bytes as they are.
     */
    private fun open(c: JsonObject, bare: Boolean = false): EscrowOpened {
        val blob = c.b("sealedB64").let { if (bare) it else withId01(it) }
        return Escrow.open(
            crypto, org, orgKem, blob, c.s("expectedUserId"), c.sOrNull("expectedIdentityFpPrefix"), identityCheckOf(c),
            c.sOrNull("unanchoredAck"),
        )
    }

    /** The verdict the row gets today: its own when step 0 or 1 decides it, `old_seal` otherwise. */
    private fun today(c: JsonObject): String {
        if (!c.containsKey("verdict")) return EscrowVerdict.OLD_SEAL.code
        val file = c.s("verdict")
        if (file in beforeTheSeal) return file
        // identity_check_failed is step 0 only for an identity key that is not 32 bytes; otherwise it was step 10.
        if (file == EscrowVerdict.IDENTITY_CHECK_FAILED.code) {
            val pub = identityCheckOf(c)?.identityPubB64?.let { runCatching { Bytes.fromB64(it) }.getOrNull() }
            if (pub == null || pub.size != 32) return file
        }
        return EscrowVerdict.OLD_SEAL.code
    }

    @Test
    fun fixedMaterial_matchesTheExistingVectors() {
        assertEquals(Escrow.UNANCHORED_ACK, v.s("unanchoredAck"))
        // A history file's own one-key fingerprints, graded as written.
        assertEquals(v.getValue("org").jsonObject.s("fingerprint"), Escrow.fingerprint(crypto, org.publicKey))
        val seed = member.b("identitySeedB64")
        assertContentEquals(member.b("identityPubB64"), crypto.boxKeypairFromSeed(seed).publicKey)
        assertContentEquals(member.b("signPubB64"), crypto.signKeypairFromSeed(seed).publicKey)
        assertEquals(member.s("identityFingerprint"), Escrow.fingerprint(crypto, member.b("identityPubB64")))
    }

    @Test
    fun open_everyRowIsRefused_beforeTheSealWithItsOwnVerdict_elseOldSeal() {
        val rows = v.getValue("open").jsonArray.map { it.jsonObject }
        assertTrue(rows.count { it.containsKey("verdict") } >= 30, "the rejection corpus is the point of this vector")
        assertTrue(rows.any { !it.containsKey("verdict") }, "rows that once opened")
        for (c in rows) {
            val name = c.s("name")
            val e = assertFailsWith<EscrowOpenException>(name) { open(c) }
            assertEquals(today(c), e.verdict.code, name)
        }
    }

    @Test
    fun open_everyRowThatOnceOpenedIsANewerFormOrAnOldSealAsItsBareBytes() {
        // The rows that once opened pass every check before the seal, so the seal's first byte is what decides them here.
        val opening = v.getValue("open").jsonArray.map { it.jsonObject }.filter { !it.containsKey("verdict") }
        assertTrue(opening.isNotEmpty())
        for (c in opening) {
            val name = c.s("name")
            val e = assertFailsWith<EscrowOpenException>(name) { open(c, bare = true) }
            // A bare seal that happens to start with 0x01 is read as that id: an old seal, never opened.
            val want = if (Sealed.algorithmOf(c.b("sealedB64")) == Sealed.X25519_SEALED_BOX) "old_seal" else "needs_newer_andvari"
            assertEquals(want, e.verdict.code, name)
        }
    }
}
