package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.assertNotEquals

/**
 * Consumes spec/test-vectors (path via -Dandvari.vectors.dir, wired in
 * core/build.gradle.kts). The TypeScript implementation runs the SAME checks off
 * the SAME files (web/src/crypto/vectors.test.ts) — keep the two in lockstep.
 */
class VectorsTest {
    private val crypto = createCryptoProvider()

    private fun load(name: String): JsonObject =
        Json.parseToJsonElement(readVector(name)).jsonObject

    private fun JsonObject.s(key: String): String = getValue(key).jsonPrimitive.content
    private fun JsonObject.b(key: String): ByteArray = Bytes.fromB64(s(key))
    private fun JsonObject.i(key: String): Int = getValue(key).jsonPrimitive.int
    private fun JsonObject.l(key: String): Long = getValue(key).jsonPrimitive.long
    private fun JsonObject.arr(key: String) = getValue(key).jsonArray.map { it.jsonObject }
    private fun JsonObject.params(key: String): KdfParams {
        val p = getValue(key).jsonObject
        return KdfParams(v = p.i("v"), alg = p.s("alg"), ops = p.l("ops"), memBytes = p.l("memBytes"))
    }

    @Test
    fun kdf() {
        val v = load("kdf.json")
        for (case in v.arr("argon2id")) {
            assertContentEquals(
                case.b("outB64"),
                crypto.argon2id(case.s("passwordUtf8").encodeToByteArray(), case.b("saltB64"), case.i("outLen"), case.l("ops"), case.l("memBytes")),
                "argon2id ${case.s("passwordUtf8")}",
            )
        }
        for (case in v.arr("hkdf")) {
            assertContentEquals(
                case.b("okmB64"),
                Hkdf.sha256(crypto, case.b("ikmB64"), ByteArray(0), case.s("infoUtf8").encodeToByteArray(), case.i("len")),
                "hkdf ${case.s("infoUtf8")}",
            )
        }
        for (case in v.arr("chain")) {
            val mk = Keys.masterKey(crypto, case.s("passwordUtf8"), case.b("saltB64"), case.params("kdfParams"))
            assertContentEquals(case.b("mkB64"), mk)
            assertContentEquals(case.b("authKeyB64"), Keys.authKey(crypto, mk))
            assertContentEquals(case.b("wrapKeyB64"), Keys.wrapKey(crypto, mk))
        }
        // spec 01 §1 (H16): a memBytes that is not a KiB multiple floors to KiB in every engine —
        // libsodium does it inside crypto_pwhash (memlimit / 1024U), the extension's @noble twin by
        // hand. The corpus must keep carrying that case or the loop above grades nobody on it.
        assertTrue(v.arr("chain").any { it.params("kdfParams").memBytes % 1024 != 0L }, "a non-KiB-multiple chain case")
    }

    @Test
    fun envelope() {
        val v = load("envelope.json")
        for (case in v.arr("seal")) {
            val ad = case.s("adUtf8").encodeToByteArray()
            val sealed = Envelope.sealWithNonce(crypto, case.b("keyB64"), case.b("nonceB64"), case.b("plaintextB64"), ad)
            assertContentEquals(case.b("envelopeB64"), sealed, "seal ${case.s("name")}")
            assertContentEquals(case.b("plaintextB64"), Envelope.open(crypto, case.b("keyB64"), case.b("envelopeB64"), ad))
        }
        for (case in v.arr("reject")) {
            assertFailsWith<CryptoException>("reject ${case.s("reason")}") {
                Envelope.open(crypto, case.b("keyB64"), case.b("envelopeB64"), case.s("adUtf8").encodeToByteArray())
            }
        }
    }

    @Test
    fun wrap() {
        val v = load("wrap.json")
        val userId = v.s("userId")
        val vaultId = v.s("personalVaultId")
        val itemId = v.s("itemId")

        val mk = Keys.masterKey(crypto, v.s("passwordUtf8"), v.b("kdfSaltB64"), v.params("kdfParams"))
        assertContentEquals(v.b("authKeyB64"), Keys.authKey(crypto, mk))
        val wrapKey = Keys.wrapKey(crypto, mk)

        assertContentEquals(
            v.b("wrappedUvkB64"),
            Envelope.sealWithNonce(crypto, wrapKey, v.b("uvkNonceB64"), v.b("uvkB64"), Ad.uvk(userId)),
        )
        val uvk = Envelope.open(crypto, wrapKey, v.b("wrappedUvkB64"), Ad.uvk(userId))
        assertContentEquals(v.b("uvkB64"), uvk)

        val identity = crypto.boxKeypairFromSeed(v.b("identitySeedB64"))
        assertContentEquals(v.b("identityPubB64"), identity.publicKey)
        assertContentEquals(v.b("identityPrivB64"), identity.privateKey)
        assertContentEquals(
            v.b("identitySeedB64"),
            Envelope.open(crypto, uvk, v.b("encryptedIdentitySeedB64"), Ad.idkey(userId)),
        )

        val vk = Envelope.open(crypto, uvk, v.b("wrappedVkB64"), Ad.vk(vaultId, userId))
        assertContentEquals(v.b("vkB64"), vk)
        assertEquals(
            v.s("vaultMetaPlaintextUtf8"),
            Envelope.open(crypto, vk, v.b("vaultMetaBlobB64"), Ad.vaultMeta(vaultId)).decodeToString(),
        )
        assertEquals(
            v.s("itemPlaintextUtf8"),
            Envelope.open(crypto, vk, v.b("itemEnvelopeB64"), Ad.item(vaultId, itemId, v.i("itemFormatVersion"))).decodeToString(),
        )
    }

    @Test
    fun seal() {
        val v = load("seal.json")
        val kp = crypto.boxKeypairFromSeed(v.b("recoverySeedB64"))
        assertContentEquals(v.b("recoveryPubB64"), kp.publicKey)
        assertContentEquals(v.b("recoveryPrivB64"), kp.privateKey)
        assertEquals(v.s("fingerprint"), Escrow.fingerprint(crypto, kp.publicKey))
        assertEquals(v.s("shortFingerprint"), Escrow.shortFingerprint(crypto, kp.publicKey))

        for (case in v.arr("open")) {
            assertContentEquals(case.b("plaintextB64"), crypto.sealOpen(kp.publicKey, kp.privateKey, case.b("sealedB64")))
        }
        val canary = v.getValue("canary").jsonObject
        assertEquals(Escrow.CANARY_USER_ID, canary.s("expectedUserId"))
        assertContentEquals(Escrow.CANARY_KEY, canary.b("expectedKeyB64"))
        // seal.json's blobs are bare seals, written before the algorithm id: the opener takes them with 0x01 in front
        // and refuses the bare bytes as a form that needs a newer andvari.
        Escrow.openCanary(crypto, kp, withId01(canary.b("sealedB64"))) // throws unless it is exactly the fixed canary
        assertFailsWith<SealedAlgorithmUnknownException> { Escrow.openCanary(crypto, kp, canary.b("sealedB64")) }

        val reject = v.getValue("rejectWrongKey").jsonObject
        val wrong = crypto.boxKeypairFromSeed(reject.b("wrongSeedB64"))
        assertFailsWith<CryptoException> { crypto.sealOpen(wrong.publicKey, wrong.privateKey, reject.b("sealedB64")) }
    }

    @Test
    fun sharedGrant() {
        val v = load("sharedgrant.json")
        val kp = crypto.boxKeypairFromSeed(v.b("memberSeedB64"))
        assertContentEquals(v.b("memberIdentityPubB64"), kp.publicKey)
        assertEquals(v.s("fingerprint"), SharedGrant.fingerprint(crypto, kp.publicKey))
        assertEquals(v.s("shortFingerprint"), SharedGrant.shortFingerprint(crypto, kp.publicKey))

        val vaultId = v.s("vaultId")
        // Canonical payload bytes must match the reference byte-for-byte.
        assertContentEquals(v.s("payloadUtf8").encodeToByteArray(), SharedGrant.canonicalPayload(vaultId, v.b("vkB64")))
        // Open pins the VK. sharedgrant.json's blobs are bare seals, written before the algorithm id: they are opened
        // with 0x01 in front, and the bare bytes are refused as a form that needs a newer andvari.
        assertContentEquals(v.b("vkB64"), SharedGrant.open(crypto, kp.publicKey, kp.privateKey, vaultId, withId01(v.b("sealedB64"))))
        assertFailsWith<SealedAlgorithmUnknownException> { SharedGrant.open(crypto, kp.publicKey, kp.privateKey, vaultId, v.b("sealedB64")) }
        // A seal whose payload names a different vaultId must be rejected under the real vaultId.
        val reject = v.getValue("rejectVaultMismatch").jsonObject
        val em = assertFailsWith<CryptoException> {
            SharedGrant.open(crypto, kp.publicKey, kp.privateKey, reject.s("expectedVaultId"), withId01(reject.b("sealedB64")))
        }
        assertTrue(em !is SealedAlgorithmUnknownException, em.message)
        // A seal whose payload carries a non-32-byte "vk" under the RIGHT vaultId must be refused
        // (H93 — the guard all three twins now share; the extension had shipped without it).
        val shortVk = v.getValue("rejectVkLength").jsonObject
        assertNotEquals(32, shortVk.i("vkLen"))
        val e = assertFailsWith<CryptoException> {
            SharedGrant.open(crypto, kp.publicKey, kp.privateKey, shortVk.s("expectedVaultId"), withId01(shortVk.b("sealedB64")))
        }
        assertTrue(e.message!!.contains("32 bytes"), e.message)
        // R48: the third recipient check — a payload whose `v` is not 1 is refused on the version
        // (the one an interop bug would trip first), under the RIGHT vaultId with a 32-byte vk.
        val badVersion = v.getValue("rejectVersion").jsonObject
        assertNotEquals(1, badVersion.i("v"))
        val ev = assertFailsWith<CryptoException> {
            SharedGrant.open(crypto, kp.publicKey, kp.privateKey, badVersion.s("expectedVaultId"), withId01(badVersion.b("sealedB64")))
        }
        assertTrue(ev.message!!.contains("version"), ev.message)
        // Round-trip this impl's own (nondeterministic) seal.
        val ownSeal = SharedGrant.seal(crypto, kp.publicKey, vaultId, v.b("vkB64"))
        assertContentEquals(v.b("vkB64"), SharedGrant.open(crypto, kp.publicKey, kp.privateKey, vaultId, ownSeal))
    }

    @Test
    fun secretstream() {
        val v = load("secretstream.json")
        val key = v.b("keyB64")
        for (stream in v.arr("streams")) {
            val plain = stream.getValue("chunksPlainB64").jsonArray.map { Bytes.fromB64(it.jsonPrimitive.content) }
            val cipher = stream.getValue("chunksCipherB64").jsonArray.map { Bytes.fromB64(it.jsonPrimitive.content) }
            val dec = crypto.secretstreamDecrypt(key, stream.b("headerB64"), cipher)
            assertEquals(plain.size, dec.size)
            for (i in plain.indices) assertContentEquals(plain[i], dec[i])
        }
        for (reject in v.arr("reject")) {
            val cipher = reject.getValue("chunksCipherB64").jsonArray.map { Bytes.fromB64(it.jsonPrimitive.content) }
            assertFailsWith<CryptoException>("reject ${reject.s("reason")}") {
                crypto.secretstreamDecrypt(key, reject.b("headerB64"), cipher)
            }
        }
    }

    @Test
    fun totp() {
        val v = load("totp.json")
        for (case in v.arr("cases")) {
            val config = TotpConfig(
                secret = Base32.decode(case.s("secretBase32")),
                algorithm = TotpAlgorithm.valueOf(case.s("algorithm")),
                digits = case.i("digits"),
                periodSeconds = case.i("period"),
            )
            assertEquals(case.s("expected"), Totp.code(crypto, config, case.l("timeSec")), "totp @${case.l("timeSec")}")
        }
        for (case in v.arr("uris")) {
            val parsed = Totp.parseUri(case.s("uri"))
            val expect = case.getValue("expect").jsonObject
            assertEquals(expect.s("secretBase32"), Base32.encode(parsed.secret))
            assertEquals(expect.s("algorithm"), parsed.algorithm.name)
            assertEquals(expect.i("digits"), parsed.digits)
            assertEquals(expect.i("period"), parsed.periodSeconds)
            assertEquals(expect.s("label"), parsed.label)
            assertEquals(expect.s("issuer"), parsed.issuer)
        }
    }

    @Test
    fun hibp() {
        val v = load("hibp.json")
        for (case in v.arr("cases")) {
            val hash = Hibp.sha1UpperHex(crypto, case.s("passwordUtf8"))
            assertEquals(case.s("sha1UpperHex"), hash)
            assertEquals(case.s("prefix"), Hibp.prefix(hash))
            assertEquals(case.s("suffix"), Hibp.suffix(hash))
            assertEquals(case.l("expectedCount"), Hibp.countInRange(case.s("rangeResponse"), hash))
        }
    }
}
