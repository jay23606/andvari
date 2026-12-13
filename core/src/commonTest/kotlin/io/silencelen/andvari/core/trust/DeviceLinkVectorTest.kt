package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Hkdf
import io.silencelen.andvari.core.crypto.HybridSealTestSeam
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.crypto.withId01
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import io.silencelen.andvari.core.client.devicelink.HybridLinkAddendumSeam as A
import io.silencelen.andvari.core.client.devicelink.HybridLinkTestSeam as S

/**
 * Device linking (design 2026-11-15 §8, derivations of §2.3, verdicts and order of §2.4's "Device
 * link" row), graded off `devicelink.json` from the independent oracle: the derivations, the URL, the
 * commitment, the code, the three MACs, E's check of the claim, N's checks of `outer` before the
 * password, and N's checks after the pickup.
 *
 * With the hybrid seal (spec 01 sections 6.7 to 6.9, spec 03 sections 16.1 and 16.4) the claim carries the new device's
 * ML-KEM key nKem, and the claim MAC and the comparison code cover nKemHash = hexLower(SHA-256(raw nKem)), right after
 * nPub. The file's claim, MAC and code rows are written again with nKem: there is one truth per form, and the form before
 * nKem lives in history only. Field names the file gains are read through the test seam ([A]).
 *
 * The file's `outer` rows are bare seals of the form before the hybrid seal. Served as that form (0x01 in front), every one
 * whose approveMac is right is `old_seal`, decided by the id with no key of the new device used; one whose MAC is wrong is
 * `bad_mac`, decided before the id. Their own verdicts are what a reader of the old form concluded: they still name which
 * rows are MAC refusals, and the decoder alone still agrees with them on the sealed text.
 *
 * The post-pickup rows are a flow: the genesis is verified when the device unlocks, before the bundle
 * is touched, so its verdicts come first ([AccountGenesis.verify]); then [DeviceLink.openBundle]
 * (`bundle_unopenable`, `bad_bundle`) and [DeviceLink.checkBundle] (`identity_mismatch`,
 * `pin_mismatch`). The harness below runs exactly those three calls in that order.
 */
class DeviceLinkVectorTest {
    private val crypto = createCryptoProvider()
    private val spy = HybridSealTestSeam.Spy(crypto)
    private val v = vector("devicelink.json")
    private val account = v.o("account")
    private val link = v.o("link")
    private val newDevice = v.o("newDevice")
    private val keys = DeviceLink.deriveKeys(crypto, link.b64("secretB64"))

    /** The new device's ML-KEM pair, from the file's seed on the product's own key generation. */
    private val kem by lazy { MlKem768.keypairFromSeed(crypto, newDevice.b64(A.NEW_DEVICE_KEM_SEED)) }

    private fun keysOf(row: JsonObject) = DeviceLinkKeys(row.s("linkId"), row.b64("macKeyB64"))

    private fun hexSha256(b: ByteArray): String = Bytes.toHexLower(crypto.sha256(b))

    private val claimKeys = setOf("nPub", S.CLAIM_KEM_FIELD, "name", "platform", "commitN", "mac")

    /** Whether a claim object names no nKem: the member absent or null, as a claim made before the hybrid seal. */
    private fun noKem(o: JsonObject): Boolean = o[S.CLAIM_KEM_FIELD] == null || o[S.CLAIM_KEM_FIELD] is JsonNull

    private fun claimOf(o: JsonObject): DeviceClaim {
        // A claim of a build before the hybrid seal has no nKem; every other member is there in every row.
        assertExpectGraded(o, if (o.containsKey(S.CLAIM_KEM_FIELD)) claimKeys else claimKeys - S.CLAIM_KEM_FIELD, "a claim")
        return S.claim(o.s("nPub"), o.sOrNull(S.CLAIM_KEM_FIELD), o.s("name"), o.s("platform"), o.s("commitN"), o.s("mac"))
    }

    /**
     * Every nKem the file holds as a key, by its nKemHash: the new device's, and each claim's whose text is canonical base64url
     * of 1,184 bytes (another device's key in a swapped claim among them). A MAC or code row names the key it covers by its
     * hash; the product is given the key itself.
     */
    private val kemByHash: Map<String, ByteArray> by lazy {
        val texts = ArrayList<String>()
        texts += newDevice.s(A.NEW_DEVICE_KEM)
        for (r in v.rows("claim")) r.o("claim").sOrNull(S.CLAIM_KEM_FIELD)?.let { texts += it }
        for (r in v.rows("claimChanged")) for (side in listOf("fixed", "later")) r.o(side).sOrNull(S.CLAIM_KEM_FIELD)?.let { texts += it }
        texts.mapNotNull { Bytes.fromB64Canonical(it)?.takeIf { b -> b.size == 1_184 } }.associateBy { hexSha256(it) }
    }

    private fun kemOf(r: JsonObject, label: String): ByteArray {
        val hash = r.s(A.KEM_HASH)
        val key = kemByHash[hash] ?: fail("$label: the row names an nKem ($hash) the file holds no key for")
        assertEquals(hash, hexSha256(key), label)
        return key
    }

    /**
     * Every key of a row is one this harness reads ([inputs], which for a section without an `expect`
     * object include the outputs it compares), and its `expect` holds exactly the keys the grader checks
     * for that row ([expect], null for a section without one). A key the oracle adds later fails here.
     */
    private fun keysGraded(r: JsonObject, label: String, inputs: Set<String>, expect: Set<String>? = null) {
        val name = "$label ${r.sOrNull("name") ?: r.sOrNull("why") ?: ""}"
        assertInputsKnown(r, inputs + (if (expect != null) setOf("expect") else emptySet()), name)
        if (expect != null) assertExpectGraded(r.o("expect"), expect, name)
    }

    private val verdictOnly = setOf("verdict")

    /** The MAC input text a row gives is the one whose HMAC under the row's `macKey` is the row's MAC. */
    private fun assertMacInput(r: JsonObject, macKey: String) {
        assertEquals(r.s(macKey), Bytes.toB64(crypto.hmacSha256(r.b64("macKeyB64"), r.s("inputUtf8").encodeToByteArray())), r.s("why"))
    }

    /** The spec's six digits of a digest: the first four bytes as an unsigned big-endian number, modulo 10^6. */
    private fun sixDigits(d: ByteArray): String {
        val u32 = ((d[0].toLong() and 0xFF) shl 24) or ((d[1].toLong() and 0xFF) shl 16) or ((d[2].toLong() and 0xFF) shl 8) or (d[3].toLong() and 0xFF)
        return (u32 % 1_000_000).toString().padStart(6, '0')
    }

    // ---- §2.3, §8.1 --------------------------------------------------------------------------------

    @Test
    fun theFileHasTheSectionsThisSuiteGrades_andNoOther() {
        assertSections(
            v, "_about", "origin", "account", "link", "newDevice", "existingDevice", "derive", "bundleKey", "url", "reveal", "code", "typedCode",
            "macs", "claim", "claimChanged", "nonceChanged", "outer", "bundleDefaults", "bundle", "imports", "checkpoints", "accountState",
        )
        assertSections(v.o("url"), "compose", "parse")
        assertSections(v.o("macs"), "claim", "pickup", "approve")
        assertSections(v.o("imports"), "keyHash", "currency")
    }

    @Test
    fun theNewDevicesMlKemKeyIsWhatItsSeedGives_andTheRowsNameIt() {
        assertContentEquals(newDevice.b64(A.NEW_DEVICE_KEM), kem.publicKey, "nKem from its seed, on the product's key generation")
        assertEquals(1_184, kem.publicKey.size)
        val nKemHash = hexSha256(kem.publicKey)
        val valid = v.rows("claim").first { it.s("name") == "valid" }.o("claim")
        assertEquals(newDevice.s(A.NEW_DEVICE_KEM), valid.s(S.CLAIM_KEM_FIELD), "the valid claim carries the new device's nKem")
        assertEquals(nKemHash, v.rows("code").first().s(A.KEM_HASH), "the first code row covers the new device's nKem")
        assertEquals(nKemHash, v.o("macs").rows("claim").first().s(A.KEM_HASH), "the first claim MAC row covers the new device's nKem")
    }

    @Test
    fun theRegeneratedRowsBindNKem() {
        // The code: a row with every input of the first one but another nKem, and other digits.
        val codes = v.rows("code")
        val first = codes.first()
        val inputs = listOf("linkId", "nPubB64", "nonceNB64", "nonceEB64")
        val otherKem = codes.filter { r -> inputs.all { r.s(it) == first.s(it) } && r.s(A.KEM_HASH) != first.s(A.KEM_HASH) }
        assertTrue(otherKem.isNotEmpty(), "a code row that differs from the first only in nKem")
        for (r in otherKem) assertNotEquals(first.s("code"), r.s("code"), "${r.s("why")}: another nKem gives another code")
        // The claim MAC: the valid claim with only nKem swapped (to another sound key) and the MAC kept is bad_mac.
        val claims = v.rows("claim")
        val valid = claims.first { it.s("name") == "valid" }.o("claim")
        val swapped = claims.filter { r ->
            val c = r.o("claim")
            val k = c.sOrNull(S.CLAIM_KEM_FIELD)
            k != null && k != valid.s(S.CLAIM_KEM_FIELD) && Bytes.fromB64Canonical(k)?.size == 1_184 &&
                (claimKeys - S.CLAIM_KEM_FIELD).all { f -> c.s(f) == valid.s(f) }
        }
        assertTrue(swapped.isNotEmpty(), "a claim row with only nKem swapped and the MAC kept")
        for (r in swapped) assertEquals("bad_mac", r.o("expect").s("verdict"), r.s("name"))
        // The fixed claim: a later claim that differs only in nKem is claim_changed.
        val changed = v.rows("claimChanged").filter { r ->
            val a = r.o("fixed")
            val b = r.o("later")
            a.sOrNull(S.CLAIM_KEM_FIELD) != b.sOrNull(S.CLAIM_KEM_FIELD) && (claimKeys - S.CLAIM_KEM_FIELD).all { f -> a.s(f) == b.s(f) }
        }
        assertTrue(changed.isNotEmpty(), "a claimChanged row whose later claim differs only in nKem")
        for (r in changed) assertEquals("claim_changed", r.o("expect").s("verdict"), r.s("why"))
    }

    @Test
    fun derive_linkIdAndMacKey() {
        gradeEvery("devicelink.derive", v.rows("derive")) { r ->
            keysGraded(r, "derive", setOf("why", "secretB64", "linkId", "macKeyB64"))
            // Every row is derived. The all-zero secret this table once held is refused (spec 01 "Keys in memory and the
            // lock", rule 4); keyfloor.json carries it as a must-refuse row and KeyFloorVectorTest grades it.
            val k = DeviceLink.deriveKeys(crypto, r.b64("secretB64"))
            assertEquals(r.s("linkId"), k.linkId, r.s("why"))
            assertContentEquals(r.b64("macKeyB64"), k.macKey, r.s("why"))
        }
        assertEquals(link.s("linkId"), keys.linkId)
        assertContentEquals(link.b64("macKeyB64"), keys.macKey)
    }

    @Test
    fun bundleKey_fromTheUvkAndTheLink() {
        gradeEvery("devicelink.bundleKey", v.rows("bundleKey")) { r ->
            keysGraded(r, "bundleKey", setOf("why", "uvkB64", "linkId", "bundleKeyB64", "adUtf8", "infoUtf8"))
            assertContentEquals(r.b64("bundleKeyB64"), DeviceLink.bundleKey(crypto, r.b64("uvkB64"), r.s("linkId")), r.s("why"))
            // The info text the row gives is the one HKDF takes: it derives the same key.
            assertContentEquals(r.b64("bundleKeyB64"), Hkdf.sha256(crypto, r.b64("uvkB64"), ByteArray(0), r.s("infoUtf8").encodeToByteArray(), 32), r.s("why"))
            assertEquals(r.s("adUtf8"), Ad.deviceLinkBundle(r.s("linkId")).decodeToString(), r.s("why"))
        }
    }

    @Test
    fun url_composeAndParse() {
        gradeEvery("devicelink.url.compose", v.o("url").rows("compose")) { r ->
            keysGraded(r, "url.compose", setOf("origin", "secretB64", "url"))
            assertEquals(r.s("url"), DeviceLinkUrl.compose(r.s("origin"), r.b64("secretB64")))
        }
        assertEquals(link.s("url"), DeviceLinkUrl.compose(v.s("origin"), link.b64("secretB64")))
        gradeEvery("devicelink.url.parse", v.o("url").rows("parse")) { r ->
            val why = r.s("why")
            val expect = r.o("expect")
            keysGraded(r, "url.parse", setOf("why", "input"), if (expect.s("verdict") == "ok") setOf("verdict", "origin", "secretB64") else verdictOnly)
            val parsed = DeviceLinkUrl.parse(r.s("input"))
            if (expect.s("verdict") == "ok") {
                assertNotNull(parsed, why)
                assertEquals(expect.s("origin"), parsed.origin, why)
                assertContentEquals(expect.b64("secretB64"), parsed.secret, why)
                assertEquals(ScanPayload.DEVICE_LINK, ScanPayload.of(r.s("input")), why)
            } else {
                assertEquals("bad_link", expect.s("verdict"), why)
                assertNull(parsed, why)
                assertTrue(ScanPayload.of(r.s("input")) != ScanPayload.DEVICE_LINK, why)
            }
        }
    }

    // ---- §8.2 the commitment, the code and the MACs ------------------------------------------------

    @Test
    fun reveal_opensOnlyItsCommitment() {
        assertEquals(newDevice.s("commitN"), CodeCommit.commit(crypto, newDevice.b64("nonceNB64")))
        gradeEvery("devicelink.reveal", v.rows("reveal")) { r ->
            keysGraded(r, "reveal", setOf("why", "commitN", "revealB64"), verdictOnly)
            val verdict = DeviceLink.checkReveal(crypto, r.s("commitN"), r.s("revealB64"))?.code ?: "ok"
            assertEquals(r.o("expect").s("verdict"), verdict, r.s("why"))
        }
    }

    @Test
    fun code_andTheTypedDigits() {
        gradeEvery("devicelink.code", v.rows("code")) { r ->
            keysGraded(r, "code", setOf("why", "linkId", "nPubB64", A.KEM_HASH, "nonceNB64", "nonceEB64", "code", "digestHex", "inputUtf8"))
            val why = r.s("why")
            val code = S.code(crypto, r.s("linkId"), r.b64("nPubB64"), kemOf(r, why), r.b64("nonceNB64"), r.b64("nonceEB64"))
            assertEquals(r.s("code"), code, why)
            assertEquals(r.s("digestHex"), Bytes.toHexLower(crypto.sha256(r.s("inputUtf8").encodeToByteArray())), why)
            // The exact construction (spec 03 section 16.1): nKemHash between nPub and the nonces.
            assertEquals(
                listOf("andvari/v2|device-link|code", r.s("linkId"), r.s("nPubB64"), r.s(A.KEM_HASH), r.s("nonceNB64"), r.s("nonceEB64")).joinToString("|"),
                r.s("inputUtf8"), why,
            )
            assertEquals(r.s("code"), sixDigits(crypto.sha256(r.s("inputUtf8").encodeToByteArray())), why)
        }
        gradeEvery("devicelink.typedCode", v.rows("typedCode")) { r ->
            keysGraded(r, "typedCode", setOf("why", "typed", "code"), verdictOnly)
            val verdict = if (ComparisonCode.matches(r.s("typed"), r.s("code"))) "ok" else "code_mismatch"
            assertEquals(r.o("expect").s("verdict"), verdict, r.s("why"))
        }
    }

    @Test
    fun macs_claimPickupAndApprove() {
        val macs = v.o("macs")
        gradeEvery("devicelink.macs.claim", macs.rows("claim")) { r ->
            keysGraded(r, "macs.claim", setOf("why", "linkId", "macKeyB64", "nPub", A.KEM_HASH, "name", "platform", "commitN", "mac", "inputUtf8"))
            val why = r.s("why")
            val nKem = Bytes.toB64(kemOf(r, why))
            assertEquals(r.s("mac"), S.claimMac(crypto, keysOf(r), r.s("nPub"), nKem, r.s("name"), r.s("platform"), r.s("commitN")), why)
            assertMacInput(r, "mac")
            // The exact construction (spec 03 section 16.1): nKemHash right after nPub.
            assertEquals(
                listOf("andvari/v2|device-link|claim", r.s("linkId"), r.s("nPub"), r.s(A.KEM_HASH), r.s("name"), r.s("platform"), r.s("commitN")).joinToString("|"),
                r.s("inputUtf8"), why,
            )
        }
        gradeEvery("devicelink.macs.pickup", macs.rows("pickup")) { r ->
            keysGraded(r, "macs.pickup", setOf("why", "linkId", "macKeyB64", "nPub", "proof", "proofHash", "inputUtf8"))
            assertMacInput(r, "proof")
            val proof = DeviceLink.pickupProof(crypto, keysOf(r), r.s("nPub"))
            assertEquals(r.s("proof"), proof, r.s("why"))
            assertEquals(r.s("proofHash"), DeviceLink.proofHash(crypto, proof), r.s("why"))
        }
        gradeEvery("devicelink.macs.approve", macs.rows("approve")) { r ->
            keysGraded(r, "macs.approve", setOf("why", "linkId", "macKeyB64", "outerB64", "outerSha256Hex", "approveMac", "inputUtf8"))
            assertMacInput(r, "approveMac")
            assertEquals(r.s("outerSha256Hex"), Bytes.toHexLower(crypto.sha256(r.b64("outerB64"))), r.s("why"))
            assertEquals(r.s("approveMac"), DeviceLink.approveMac(crypto, keysOf(r), r.b64("outerB64")), r.s("why"))
        }
    }

    // ---- §8.2 step 3: E's check of the claim -------------------------------------------------------

    @Test
    fun claim_everyRowGetsItsExactVerdict() {
        gradeEvery("devicelink.claim", v.rows("claim")) { r ->
            keysGraded(r, "claim", setOf("why", "name", "claim"), verdictOnly)
            val name = r.s("name")
            val claim = claimOf(r.o("claim"))
            // A claim with no nKem is refused by the shared check as outside its type, before any MAC.
            if (noKem(r.o("claim"))) assertEquals("bad_claim", r.o("expect").s("verdict"), "$name: a claim without nKem")
            when (val result = DeviceLink.verifyClaim(crypto, keys, claim)) {
                is Checked.Refused -> assertEquals(r.o("expect").s("verdict"), result.verdict.code, name)
                is Checked.Ok -> {
                    assertEquals(r.o("expect").s("verdict"), "ok", name)
                    assertContentEquals(Bytes.fromB64(claim.nPub), result.value.nPub, name)
                    assertEquals(claim.name, TrustGrammar.encodeName(result.value.deviceName), name)
                    // The verified claim names exactly the key the row's claim carries.
                    assertContentEquals(Bytes.fromB64Canonical(r.o("claim").s(S.CLAIM_KEM_FIELD)), S.verifiedKem(crypto, keys, claim), name)
                }
            }
        }
    }

    @Test
    fun claimChanged_andNonceChanged() {
        gradeEvery("devicelink.claimChanged", v.rows("claimChanged")) { r ->
            keysGraded(r, "claimChanged", setOf("why", "fixed", "later"), verdictOnly)
            val verdict = if (claimOf(r.o("fixed")).sameClaim(claimOf(r.o("later")))) "ok" else "claim_changed"
            assertEquals(r.o("expect").s("verdict"), verdict, r.s("why"))
        }
        // The new device's single-assignment rule is plain equality of the two nonce strings.
        gradeEvery("devicelink.nonceChanged", v.rows("nonceChanged")) { r ->
            keysGraded(r, "nonceChanged", setOf("why", "heldB64", "servedB64"), verdictOnly)
            val verdict = if (r.s("heldB64") == r.s("servedB64")) "ok" else "nonce_changed"
            assertEquals(r.o("expect").s("verdict"), verdict, r.s("why"))
        }
    }

    // ---- §8.2 step 7: N's checks before the password -----------------------------------------------

    private fun assertNoKeyUsed(what: String) {
        assertEquals(0, spy.sealOpens, "$what: nothing opened as a bare seal")
        assertEquals(0, spy.engineDecaps, "$what: nothing decapsulated")
        assertEquals(0, spy.aeadDecrypts, "$what: no AEAD tried")
        assertEquals(0, spy.x25519Calls, "$what: the X25519 key was not used")
    }

    @Test
    fun outer_everyRowGetsItsExactVerdict() {
        val rows = v.rows("outer")
        val nPub = newDevice.b64("nPubB64")
        val nSec = newDevice.b64("nSecB64")
        val seen = HashSet<String>()
        val differ = ArrayList<String>()
        gradeEvery("devicelink.outer", rows) { r ->
            val name = r.s("name")
            val expect = r.o("expect")
            val expected = expect.s("verdict")
            keysGraded(
                r, "outer", setOf("why", "name", "outerB64", "approveMac", "pinnedOrigin", "plaintextUtf8"),
                if (expected == "ok") setOf("verdict", "outer") else verdictOnly,
            )
            // The rows' `outer` blobs are bare seals of the form before the hybrid seal, written before the algorithm id (spec 01
            // §6.7), and approveMac covers the sealed bytes as they are sent. Each row is served as that form, 0x01 in front of its
            // seal: a row whose MAC is the genuine one over its bare bytes gets the genuine MAC over those bytes and is old_seal,
            // no key used; a row whose MAC is wrong keeps it and is bad_mac, before the id is read.
            val bare = r.b64("outerB64")
            val genuineMac = r.s("approveMac") == DeviceLink.approveMac(crypto, keys, bare)
            assertEquals(expected != "bad_mac", genuineMac, "$name: the file's MAC refusals are exactly the rows whose MAC is wrong")
            val old = withId01(bare)
            spy.reset()
            val got = S.openOuter(
                spy, keys, nPub, nSec, kem.publicKey, kem.privateKey, old,
                if (genuineMac) DeviceLink.approveMac(crypto, keys, old) else r.s("approveMac"), r.s("pinnedOrigin"),
            )
            val want = if (genuineMac) S.OLD_SEAL else "bad_mac"
            if (got.code != want) differ += "$name: expected $want, was ${got.code}"
            assertNull(got.outer, "$name: nothing read from an old-form outer")
            assertNoKeyUsed(name)
            // As they are, the bare bytes under their genuine MAC are read by their first byte: 0x01 is the old form, 0x02 the
            // hybrid seal (and these bytes are no hybrid seal), any other a form that needs a newer andvari.
            if (genuineMac) {
                spy.reset()
                val first = if (bare.isEmpty()) -1 else bare[0].toInt() and 0xff
                val asIs = S.openOuter(spy, keys, nPub, nSec, kem.publicKey, kem.privateKey, bare, r.s("approveMac"), r.s("pinnedOrigin")).code
                val wantAsIs = when (first) {
                    0x01 -> S.OLD_SEAL
                    0x02 -> "outer_unopenable"
                    else -> "needs_newer_andvari"
                }
                assertEquals(wantAsIs, asIs, "$name, its bare bytes")
                if (first != 0x02) assertNoKeyUsed("$name, its bare bytes")
            }
            if (expected == "ok") {
                val o = expect.o("outer")
                assertExpectGraded(o, setOf("v", "origin", "userId", "email"), "$name: outer")
                assertEquals(2L, o.l("v"), name)
            }
            // Where the row gives the sealed text, the decoder alone agrees with the verdict: it refuses
            // a bad_outer text and reads the text of a row that got past the decode. A row stopped
            // earlier (bad_mac, outer_unopenable) says nothing about its text.
            r.sOrNull("plaintextUtf8")?.let { text ->
                val decoded = DeviceLink.decodeOuter(text.encodeToByteArray())
                when (expected) {
                    "bad_outer" -> assertNull(decoded, "$name: the decoder alone")
                    "origin_mismatch" -> assertNotNull(decoded, "$name: the decoder alone")
                    "ok" -> {
                        val o = expect.o("outer")
                        assertEquals(DeviceLinkOuter(o.s("origin"), o.s("userId"), o.s("email")), decoded, "$name: the decoder alone")
                    }
                }
            }
            seen += expected
        }
        assertEquals(emptyList(), differ, "rows that got another verdict")
        for (verdict in listOf("ok", "bad_mac", "outer_unopenable", "bad_outer", "origin_mismatch")) assertTrue(verdict in seen, "no row for $verdict")
        // The row named valid is in the design's key order: encoding its values gives the same text.
        val valid = rows.first { it.s("name") == "valid" }
        val o = valid.o("expect").o("outer")
        assertEquals(valid.s("plaintextUtf8"), DeviceLink.encodeOuter(DeviceLinkOuter(o.s("origin"), o.s("userId"), o.s("email"))).decodeToString())
    }

    // ---- §8.2 step 8, §8.3: N's checks after the pickup --------------------------------------------

    private fun checkpointOf(o: JsonObject) = Checkpoint(o.l("seq"), o.s("hash"))

    private fun bundleOf(o: JsonObject): DeviceLinkBundle {
        assertExpectGraded(
            o, setOf("v", "origin", "instanceId", "card", "userId", "email", "identityPub", "personalVaultId", "contacts", "vaults", "accountState", "issuedAt"),
            "an expected bundle",
        )
        assertEquals(2L, o.l("v"), "an expected bundle's v")
        return bundleFields(o)
    }

    private fun bundleFields(o: JsonObject) = DeviceLinkBundle(
        o.s("origin"), o.s("instanceId"), checkpointOf(o.o("card")), o.s("userId"), o.s("email"), o.s("identityPub"), o.s("personalVaultId"),
        o.rows("contacts").map { BundleContact(it.s("userId"), it.s("keyHash"), it.l("verifiedAt"), it.sOrNull("kemHash")) },
        o.rows("vaults").map { BundleVault(it.s("vaultId"), it.l("seq"), it.s("hash")) },
        checkpointOf(o.o("accountState")), o.l("issuedAt"),
    )

    private sealed class Finish {
        class Refused(val verdict: String) : Finish()
        class Ok(val bundle: DeviceLinkBundle) : Finish()
    }

    /** §8.2 step 8 in §2.4's order: the genesis at unlock, then the bundle. */
    private fun finish(r: JsonObject): Finish {
        val defaults = v.o("bundleDefaults")
        val sessionUserId = r.sOrNull("sessionUserId") ?: defaults.s("sessionUserId")
        val genesisFrame = Bytes.fromB64(r.sOrNull("genesisB64") ?: defaults.s("genesisB64"))
        val pin = r.oOrNull("pin") ?: defaults.o("pin")
        val chain = (r["verifiedChain"] ?: defaults.getValue("verifiedChain")).jsonArray.strings()
        // The key this device derived from the identity seed it unlocked, never a served one.
        val identityPub = crypto.boxKeypairFromSeed(account.b64("seedB64")).publicKey
        assertContentEquals(account.b64("identityPubB64"), identityPub)
        val signPub = crypto.signKeypairFromSeed(account.b64("seedB64")).publicKey
        val ekSha256 = crypto.sha256(GenesisFieldsRig.ekOfSeed(crypto, account.b64("seedB64")))

        val genesis = when (val g = AccountGenesis.verify(crypto, genesisFrame, signPub, identityPub, ekSha256, sessionUserId, pin.s("instanceId"), null)) {
            is Checked.Refused -> return Finish.Refused(g.verdict.code)
            is Checked.Ok -> g.value
        }
        val bundle = when (val b = DeviceLink.openBundle(crypto, account.b64("uvkB64"), keys.linkId, r.b64("innerB64"))) {
            is Checked.Refused -> return Finish.Refused(b.verdict.code)
            is Checked.Ok -> b.value
        }
        val verdict = DeviceLink.checkBundle(bundle, sessionUserId, identityPub, genesis.fields.personalVaultId, pin.s("origin"), pin.s("instanceId")) { seq ->
            if (seq >= 0 && seq < chain.size) chain[seq.toInt()] else null
        }
        return if (verdict != null) Finish.Refused(verdict.code) else Finish.Ok(bundle)
    }

    @Test
    fun bundle_everyRowGetsItsExactVerdict() {
        val rows = v.rows("bundle")
        val seen = HashSet<String>()
        gradeEvery("devicelink.bundle", rows) { r ->
            val name = r.s("name")
            val expect = r.o("expect")
            val expectKeys = when {
                expect.s("verdict") != "ok" -> verdictOnly
                expect.oOrNull("bundle") != null -> setOf("verdict", "bundle")
                else -> setOf("verdict", "contacts", "vaults", "plaintextBytes")
            }
            // sessionUserId, pin and verifiedChain override bundleDefaults when a row gives them (finish).
            keysGraded(r, "bundle", setOf("why", "name", "genesisB64", "innerB64", "plaintextUtf8", "sessionUserId", "pin", "verifiedChain"), expectKeys)
            when (val result = finish(r)) {
                is Finish.Refused -> assertEquals(expect.s("verdict"), result.verdict, name)
                is Finish.Ok -> {
                    assertEquals(expect.s("verdict"), "ok", name)
                    val expected = expect.oOrNull("bundle")
                    if (expected != null) {
                        assertEquals(bundleOf(expected), result.bundle, name)
                    } else {
                        // The 64 KiB row gives the plaintext length and the entry counts instead.
                        assertEquals(expect.l("contacts").toInt(), result.bundle.contacts.size, name)
                        assertEquals(expect.l("vaults").toInt(), result.bundle.vaults.size, name)
                        assertEquals(expect.l("plaintextBytes").toInt(), DeviceLink.encodeBundle(result.bundle).size, name)
                        assertTrue(DeviceLink.fits(result.bundle), name)
                    }
                }
            }
            // Where the row gives the sealed text, the decoder alone agrees with the verdict: it refuses
            // a bad_bundle text and reads the text of a row that got past the decode. A row stopped
            // earlier (a genesis verdict, bundle_unopenable) says nothing about its text.
            r.sOrNull("plaintextUtf8")?.let { text ->
                val decoded = DeviceLink.decodeBundle(text.encodeToByteArray())
                when (expect.s("verdict")) {
                    "bad_bundle" -> assertNull(decoded, "$name: the decoder alone")
                    "ok", "identity_mismatch", "pin_mismatch" -> assertNotNull(decoded, "$name: the decoder alone")
                }
            }
            seen += expect.s("verdict")
        }
        val named = listOf(
            "ok", "bad_frame", "signer_not_pinned_key", "user_mismatch", "instance_mismatch",
            "bundle_unopenable", "bad_bundle", "identity_mismatch", "pin_mismatch",
        )
        for (verdict in named) assertTrue(verdict in seen, "no row for $verdict")
        // The row named valid is in the design's key order: encoding its values gives the same text,
        // and sealing it again gives an inner this device opens.
        val valid = rows.first { it.s("name") == "valid" }
        val bundle = bundleOf(valid.o("expect").o("bundle"))
        assertEquals(valid.s("plaintextUtf8"), DeviceLink.encodeBundle(bundle).decodeToString())
        val resealed = DeviceLink.sealBundle(crypto, account.b64("uvkB64"), keys.linkId, bundle)
        assertEquals(bundle, assertIs<Checked.Ok<DeviceLinkBundle>>(DeviceLink.openBundle(crypto, account.b64("uvkB64"), keys.linkId, resealed)).value)
    }

    // ---- §8.3 how the new device imports the bundle ------------------------------------------------

    @Test
    fun imports_theBundleConfersCurrencyNeverContacts() {
        val imports = v.o("imports")
        gradeEvery("devicelink.imports.keyHash", imports.rows("keyHash")) { r ->
            keysGraded(r, "imports.keyHash", setOf("identityPubB64", "keyHash"))
            assertEquals(r.s("keyHash"), DeviceLink.contactKeyHash(crypto, r.b64("identityPubB64")))
        }
        gradeEvery("devicelink.imports.currency", imports.rows("currency")) { r ->
            keysGraded(r, "imports.currency", setOf("why", "accountStateContacts", "bundleContacts"), setOf("current"))
            val held = r.o("accountStateContacts")
            val current = r.rows("bundleContacts")
                .map { BundleContact(it.s("userId"), it.s("keyHash"), it.l("verifiedAt"), it.sOrNull("kemHash")) }
                .filter { c ->
                    val record = held.oOrNull(c.userId)
                    val ek = record?.sOrNull("kemKey")?.let { Bytes.fromB64Canonical(it) }
                    DeviceLink.confirmsContact(crypto, c, record?.b64("identityPub")) &&
                        ek != null && c.kemHash == Bytes.toHexLower(crypto.sha256(ek))
                }
                .map { it.userId }
            assertEquals(r.o("expect").getValue("current").jsonArray.strings(), current, r.s("why"))
        }
    }

    @Test
    fun checkpoints_andTheAccountStateMark() {
        gradeEvery("devicelink.checkpoints", v.rows("checkpoints")) { r ->
            keysGraded(r, "checkpoints", setOf("why", "held", "servedHashes"), verdictOnly)
            val verdict = Checkpoints.compare(checkpointOf(r.o("held")), r.getValue("servedHashes").jsonArray.strings())
            assertEquals(r.o("expect").s("verdict"), verdict.code, r.s("why"))
        }
        gradeEvery("devicelink.accountState", v.rows("accountState")) { r ->
            keysGraded(r, "accountState", setOf("why", "checkpoint", "served"), setOf("rollback", "fork"))
            val served = r.o("served")
            val hash = Bytes.toHexLower(crypto.sha256(served.s("sealedState").encodeToByteArray()))
            val verdict = Checkpoints.compareAccountState(checkpointOf(r.o("checkpoint")), served.l("seq"), hash)
            assertEquals(r.o("expect").bool("rollback"), verdict == CheckpointVerdict.ROLLBACK, r.s("why"))
            assertEquals(r.o("expect").bool("fork"), verdict == CheckpointVerdict.FORK, r.s("why"))
        }
    }
}
