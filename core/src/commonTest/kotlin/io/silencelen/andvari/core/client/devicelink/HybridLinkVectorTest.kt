package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.HSeal
import io.silencelen.andvari.core.crypto.HybridPurpose
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.HybridSealTestSeam
import io.silencelen.andvari.core.crypto.HybridSizes
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.readVector
import io.silencelen.andvari.core.trust.DeviceLink
import io.silencelen.andvari.core.trust.DeviceLinkKeys
import io.silencelen.andvari.core.trust.DeviceLinkOuter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.devicelink.HybridLinkTestSeam as S

/**
 * The cross-implementation vectors of the hybrid device link ([S.VECTOR_FILE]), written by the independent oracle in
 * tools/vector-gen/oracle and never by the Kotlin code; the web grades the same rows at the level of the seal and the MACs.
 *
 * - The new device's keys are what their seeds give, on the product's own key generation.
 * - Known answers: the claim MAC and the comparison code over nKem, by the product; every outer row a seal wrote is sealed
 *   again by the product's test-only deterministic sealer under its purpose and must be the row's bytes; the product encodes
 *   the honest outer as the row's plaintext.
 * - Verdicts: every claim row through the product's claim check, and every outer row through the product's outer check with
 *   the new device's keys, each exactly; a row the oracle marks as using no key leaves the product's spy at zero
 *   decapsulations, sealed-box opens and AEAD calls.
 * - The old rows are working old-form seals (opened in the test only) that the product refuses as `old_seal`.
 * - Every refusal row is refused by the product's sealer of outer before any encapsulation.
 *
 * A row the product disagrees with stops the work: nobody writes the file again from the Kotlin side. These cases pin required
 * behaviour; change one only with a written security review.
 */
class HybridLinkVectorTest {
    private val crypto = io.silencelen.andvari.core.crypto.createCryptoProvider()
    private val spy = HybridSealTestSeam.Spy(crypto)
    private val v: JsonObject = Json.parseToJsonElement(readVector(S.VECTOR_FILE)).jsonObject

    private fun JsonObject.s(k: String): String = getValue(k).jsonPrimitive.content
    private fun JsonObject.sOrNull(k: String): String? = get(k)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
    private fun JsonObject.o(k: String): JsonObject = getValue(k).jsonObject
    private fun JsonObject.oOrNull(k: String): JsonObject? = get(k) as? JsonObject
    private fun JsonObject.rows(k: String): List<JsonObject> = getValue(k).jsonArray.map { it.jsonObject }
    private fun JsonObject.b64(k: String): ByteArray = Bytes.fromB64Canonical(s(k)) ?: error("$k is not canonical base64url")
    private fun JsonObject.hex(k: String): ByteArray = s(k).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun JsonObject.flag(k: String): Boolean = (get(k) as? JsonPrimitive)?.boolean ?: false

    private class Device(val nSec: ByteArray, val nPub: ByteArray, val kem: KeyPairBytes)

    private val devices: Map<String, Device> = v.o("devices").let { ds ->
        ds.keys.associateWith { name ->
            val d = ds.o(name)
            Device(d.b64("nSecB64"), d.b64("nPubB64"), MlKem768.keypairFromSeed(crypto, d.b64("kemSeedB64")))
        }
    }
    private val n: Device get() = devices.getValue("newDevice")

    private fun keysOf(section: String): DeviceLinkKeys = DeviceLink.deriveKeys(crypto, v.o(section).b64("secretB64"))
    private val link = keysOf("link")

    private fun purposeOf(ascii: String): HybridPurpose = HybridPurpose.fromAscii(ascii) ?: error("not a purpose: $ascii")

    @Test
    fun theFileIsTheOraclesAndHoldsEveryKind() {
        val oracle = v.o("oracle")
        assertEquals("hybrid-seal.json", oracle.s("provenOn"), "the seal was proven on another oracle's file first")
        val outer = v.rows("outer")
        val kinds = outer.map { it.s("kind") }.toSet()
        for (k in listOf("seal", "another-purpose", "another-recipient", "x25519-only-other", "mlkem-only-other", "replay", "swapped", "flip-eph", "flip-ct",
            "flip-aead", "flip-tag", "truncate", "append", "other-id", "empty", "old", "bare", "at-the-cap", "one-past-the-cap", "order")) {
            assertTrue(k in kinds, "an outer row of kind $k")
        }
        val verdicts = outer.map { it.o("expect").s("verdict") }.toSet()
        assertEquals(setOf("ok", "bad_mac", "old_seal", "needs_newer_andvari", "outer_unopenable", "bad_outer", "origin_mismatch"), verdicts, "every verdict of the outer checks")
        assertTrue(outer.any { it.flag("opensAsOld") }, "a working old-form outer")
        assertEquals(setOf("ok", "bad_claim", "bad_mac"), v.rows("claim").map { it.o("expect").s("verdict") }.toSet())
        assertTrue(v.rows("claim").any { it.o("claim")[S.CLAIM_KEM_FIELD] == null && it.o("expect").s("verdict") == "bad_claim" }, "a claim of an older build, without nKem")
        assertEquals(setOf("ek_not_anchored", "ek_input", "recipient_key"), v.rows("sealRefusals").map { it.s("expect") }.toSet())
    }

    @Test
    fun theSizesAreTheSpecs_andTheProductsCapIsOne() {
        val z = v.o("sizes")
        assertEquals(1_137, z.getValue("overhead").jsonPrimitive.int)
        assertEquals(1_001, z.getValue("outerPlaintextMaxBytes").jsonPrimitive.int)
        assertEquals(2_138, z.getValue("outerMaxBytes").jsonPrimitive.int)
        assertEquals(2_851, z.getValue("outerMaxChars").jsonPrimitive.int)
        assertEquals(2_852, z.getValue("onePastChars").jsonPrimitive.int)
        assertEquals(2_851, S.OUTER_MAX_CHARS)
        assertEquals(HybridSizes.OUTER_MAX_CHARS, S.OUTER_MAX_CHARS)
    }

    @Test
    fun theNewDevicesKeysAreWhatTheirSeedsGive() {
        for ((name, d) in devices) {
            val row = v.o("devices").o(name)
            assertContentEquals(row.b64("nKemB64"), d.kem.publicKey, "$name: nKem from its seed, on the product's key generation")
            assertEquals(row.s("nKemHashHex"), Bytes.toHexLower(crypto.sha256(d.kem.publicKey)))
            assertContentEquals(d.nPub, HybridSealTestSeam.x25519(crypto, d.nSec, ByteArray(32).also { it[0] = 9 }), "$name: nPub from its secret")
        }
        assertEquals(v.o("link").s("linkId"), link.linkId)
        assertContentEquals(v.o("link").b64("macKeyB64"), link.macKey)
    }

    @Test
    fun everyClaimMacAndCodeRowIsTheProducts() {
        val nKemOf = devices.values.associateBy { Bytes.toHexLower(crypto.sha256(it.kem.publicKey)) }
        for (r in v.o("macs").rows("claim")) {
            val dev = nKemOf.getValue(r.s("nKemHashHex"))
            assertEquals(r.s("mac"), S.claimMac(crypto, link, r.s("nPub"), Bytes.toB64(dev.kem.publicKey), r.s("name"), r.s("platform"), r.s("commitN")), r.s("why"))
        }
        for (r in v.o("macs").rows("approve")) {
            assertEquals(r.s("approveMac"), DeviceLink.approveMac(crypto, link, r.b64("outerB64")))
        }
        for (r in v.rows("code")) {
            val dev = nKemOf.getValue(r.s("nKemHashHex"))
            val c = S.code(crypto, r.s("linkId"), r.b64("nPubB64"), dev.kem.publicKey, r.b64("nonceNB64"), r.b64("nonceEB64"))
            assertEquals(r.s("code"), c, r.s("why"))
            r.sOrNull("oldFormCode")?.let { assertNotEquals(it, c, "the code differs from the form before nKem") }
        }
    }

    @Test
    fun everyClaimRowGetsItsVerdictFromTheProduct() {
        for (r in v.rows("claim")) {
            val c = r.o("claim")
            val claim = S.claim(c.s("nPub"), c.sOrNull(S.CLAIM_KEM_FIELD), c.s("name"), c.s("platform"), c.s("commitN"), c.s("mac"))
            assertEquals(r.o("expect").s("verdict"), S.verifyClaim(crypto, link, claim), r.s("name"))
        }
    }

    @Test
    fun everySealRowIsTheProductsBlobByteForByte() {
        val outer = v.rows("outer")
        val seals = outer.mapNotNull { r -> r.oOrNull("seal")?.let { r to it } }
        assertTrue(seals.size >= 15, "known-answer rows")
        for ((r, s) in seals) {
            val ek = devices.getValue(s.s("mlkem")).kem.publicKey
            val blob = HybridSeal.sealWithFixedEphAndMessage(
                crypto, purposeOf(s.s("purpose")), devices.getValue(s.s("x25519")).nPub, ek, crypto.sha256(ek), s.b64("plaintextB64"), s.b64("ephPrivB64"), s.b64("mB64"),
            )
            assertContentEquals(r.b64("outerB64"), blob, r.s("name"))
        }
        val valid = outer.single { it.s("name") == "valid" }
        val o = valid.o("expect").o("outer")
        assertContentEquals(valid.o("seal").b64("plaintextB64"), DeviceLink.encodeOuter(DeviceLinkOuter(o.s("origin"), o.s("userId"), o.s("email"))),
            "the product writes the honest outer as the row's plaintext")
    }

    @Test
    fun everyOuterRowGetsItsExactVerdictFromTheProduct() {
        for (r in v.rows("outer")) {
            spy.reset()
            val got = S.openOuter(spy, link, n.nPub, n.nSec, n.kem.publicKey, n.kem.privateKey, r.b64("outerB64"), r.s("approveMac"), r.s("pinnedOrigin"))
            val expect = r.o("expect")
            assertEquals(expect.s("verdict"), got.code, r.s("name"))
            if (got.code == "ok") {
                val o = expect.o("outer")
                assertEquals(DeviceLinkOuter(o.s("origin"), o.s("userId"), o.s("email")), got.outer, r.s("name"))
            }
            if (!r.flag("keyUsed")) {
                assertEquals(0, spy.engineDecaps, "${r.s("name")}: no key used, nothing decapsulated")
                assertEquals(0, spy.sealOpens, "${r.s("name")}: nothing opened as a bare seal")
                assertEquals(0, spy.aeadDecrypts, "${r.s("name")}: no AEAD tried")
            }
        }
    }

    @Test
    fun everyOldRowIsAWorkingOldSeal_andTheProductRefusesIt() {
        val old = v.rows("outer").filter { it.flag("opensAsOld") }
        assertTrue(old.isNotEmpty())
        for (r in old) {
            val blob = r.b64("outerB64")
            assertEquals(1, blob[0].toInt(), r.s("name"))
            assertContentEquals(r.s("plaintextUtf8").encodeToByteArray(), crypto.sealOpen(n.nPub, n.nSec, blob.copyOfRange(1, blob.size)), "a reader of the old form would take it")
            spy.reset()
            assertEquals(S.OLD_SEAL, S.openOuter(spy, link, n.nPub, n.nSec, n.kem.publicKey, n.kem.privateKey, blob, r.s("approveMac"), r.s("pinnedOrigin")).code)
            assertEquals(0, spy.sealOpens, "never opened")
        }
    }

    @Test
    fun everySealRefusalRowIsRefusedByTheProductsSealer() {
        val outer = DeviceLinkOuter(v.s("origin"), v.o("account").s("userId"), v.o("account").s("email"))
        for (r in v.rows("sealRefusals")) {
            spy.reset()
            val got = S.sealOuter(spy, r.b64("nPubB64"), r.b64("nKemB64"), r.hex("anchorEkSha256Hex"), outer)
            val refused = assertIs<OuterSeal.Refused>(got, r.s("name"))
            val allowed = when (r.s("expect")) {
                "ek_not_anchored" -> setOf(OuterSealRefusal.EK_NOT_ANCHORED)
                "ek_input" -> setOf(OuterSealRefusal.EK_INPUT)
                "recipient_key" -> setOf(OuterSealRefusal.RECIPIENT_KEY, OuterSealRefusal.BAD_VALUE)
                else -> error("a refusal this test does not know: ${r.s("expect")}")
            }
            assertTrue(refused.kind in allowed, "${r.s("name")}: ${refused.kind}, one of $allowed")
            assertEquals(0, spy.engineEncaps, "${r.s("name")}: nothing encapsulated")
            assertEquals(0, spy.sealTos, "${r.s("name")}: no X25519-only seal")
            // The hybrid seal itself agrees, so the row is the seal's refusal and not the device link's alone.
            val h = HybridSealTestSeam.seal(crypto, "device-link-outer", r.b64("nPubB64"), r.b64("nKemB64"), r.hex("anchorEkSha256Hex"), DeviceLink.encodeOuter(outer))
            assertIs<HSeal.Refused>(h, r.s("name"))
        }
    }
}
