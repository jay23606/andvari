package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.KemEncapsulation
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKemEngine
import io.silencelen.andvari.core.crypto.MlKemEngineAccess
import io.silencelen.andvari.core.model.wire.AccountKeys
import io.silencelen.andvari.core.model.wire.PersonalWrap
import io.silencelen.andvari.core.readVector
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/*
 * Support for the identity step tests at unlock. No placeholder: every name here exists today (OperatorStepClientSeam holds
 * the rest). Keys, statements and frames are made here with the plain provider and raw bytes, never through the product's
 * genesis or step code, so a frame a test hands in is exactly the bytes it wrote.
 */

/** One card of the pinned chain that names an account as `operator`, with the card's `operatorSignKey` (Ed25519, 32 bytes). */
class ChainOperator(val userId: String, val signKey: ByteArray)

/** An account's public keys and signing pair, made from its identity seed as spec 01 sections 5 and 5.6 make them. */
internal class StepKeys(val seed: ByteArray, val identityPub: ByteArray, val signing: KeyPairBytes, val ek: ByteArray, val ekSha256: ByteArray) {
    val identityB64: String get() = Bytes.toB64(identityPub)
    val signPub: ByteArray get() = signing.publicKey.copyOf()
    val kemKey: String get() = Bytes.toHexLower(ekSha256)
}

/** One seed row of spec/test-vectors/f3.json (made by Bouncy Castle and Python, not by this engine). */
internal class StepSeedRow(val name: String, val identitySeed: ByteArray, val shortForm: String)

/** A statement's fields in their order, each with its value as raw JSON text. */
internal class StepStatement(val list: List<Pair<String, String>>) {
    fun render(): String = list.joinToString(",", "{", "}") { "\"${it.first}\":${it.second}" }

    fun with(name: String, raw: String): StepStatement {
        require(list.any { it.first == name })
        return StepStatement(list.map { if (it.first == name) name to raw else it })
    }

    fun moved(name: String, after: String): StepStatement {
        val f = list.first { it.first == name }
        val rest = list.filter { it.first != name }
        val at = rest.indexOfFirst { it.first == after }
        require(at >= 0)
        return StepStatement(rest.subList(0, at + 1) + f + rest.subList(at + 1, rest.size))
    }
}

/** Served account keys built by the test, and the UVK that opens them. */
internal class StepServed(val keys: AccountKeys, private val uvk: ByteArray) {
    fun uvk(): ByteArray = uvk.copyOf()
}

internal object StepRig {
    /** A uuid in the grammar's lowercase form, every hex digit [c] but the version and variant digits. */
    private fun uuidOf(c: Char): String {
        fun r(n: Int) = c.toString().repeat(n)
        return "${r(8)}-${r(4)}-4${r(3)}-8${r(3)}-${r(12)}"
    }

    val USER = uuidOf('1')
    val OTHER_USER = uuidOf('2')
    val INSTANCE = uuidOf('e')
    val VAULT = uuidOf('3')
    const val CREATED = 1_794_744_000_000L
    const val ISSUED = 1_794_745_000_000L

    const val GENESIS_PURPOSE = 5

    /** The identity step's purpose code (spec 01 section 5.1, the purpose table). */
    const val STEP_PURPOSE = 11

    fun q(text: String): String = "\"$text\""

    fun keys(base: CryptoProvider, seed: ByteArray): StepKeys {
        val s = seed.copyOf()
        val box = base.boxKeypairFromSeed(s.copyOf())
        box.privateKey.fill(0)
        val signing = base.signKeypairFromSeed(s.copyOf())
        val kem = AccountKem.fromIdentitySeed(base, s.copyOf())
        kem.privateKey.fill(0)
        return StepKeys(s, box.publicKey, signing, kem.publicKey, base.sha256(kem.publicKey))
    }

    /** f3.json's two seed rows. */
    fun seedRows(): List<StepSeedRow> {
        val cases = Json.parseToJsonElement(readVector("f3.json")).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, cases.size, "f3.json has its two seed rows")
        return cases.map {
            StepSeedRow(
                it["name"]!!.jsonPrimitive.content,
                assertNotNull(Bytes.fromHexLower(it["identitySeed"]!!.jsonPrimitive.content)),
                it["shortForm"]!!.jsonPrimitive.content,
            )
        }
    }

    /** The version-2 genesis template (what every genesis was before version 3), in its order. */
    fun v2Genesis(userId: String, k: StepKeys): StepStatement = StepStatement(
        listOf(
            "v" to "2", "purpose" to q("account-genesis"), "userId" to q(userId), "identityKey" to q(k.identityB64),
            "instanceId" to q(INSTANCE), "personalVaultId" to q(VAULT), "createdAt" to CREATED.toString(),
        ),
    )

    /** The version-3 genesis template, in its order. */
    fun v3Genesis(userId: String, k: StepKeys): StepStatement = StepStatement(
        listOf(
            "v" to "3", "purpose" to q("account-genesis"), "userId" to q(userId), "identityKey" to q(k.identityB64), "kemKey" to q(k.kemKey),
            "pqSig" to q("none"), "instanceId" to q(INSTANCE), "personalVaultId" to q(VAULT), "createdAt" to CREATED.toString(),
        ),
    )

    /** The identity step's version-3 template (spec 01 section 5.1), in its order, over [genesisFrame]. */
    fun step(base: CryptoProvider, userId: String, k: StepKeys, genesisFrame: ByteArray, issuedAt: Long = ISSUED): StepStatement = StepStatement(
        listOf(
            "v" to "3", "purpose" to q("identity-step"), "userId" to q(userId), "identityKey" to q(k.identityB64), "kemKey" to q(k.kemKey),
            "pqSig" to q("none"), "genesisHash" to q(hashOf(base, genesisFrame)), "issuedAt" to issuedAt.toString(),
        ),
    )

    /** A signed-statement frame of [statement] under [purpose], signed by [signing], from raw bytes. */
    fun frame(base: CryptoProvider, signing: KeyPairBytes, statement: String, purpose: Int): ByteArray {
        val st = statement.encodeToByteArray()
        val sig = base.signDetached(signing.privateKey, SignedFrame.signedMessage(purpose, signing.publicKey, st))
        return byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte()) + signing.publicKey + sig + st
    }

    /** `H(frame)`: lowercase hex SHA-256 of the whole frame. */
    fun hashOf(base: CryptoProvider, frame: ByteArray): String = Bytes.toHexLower(base.sha256(frame))

    fun flipSignature(frame: ByteArray): ByteArray = frame.copyOf().also {
        val at = SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES
        it[at] = (it[at].toInt() xor 1).toByte()
    }

    /**
     * The keys an account of identity seed [seed] is served with, as an honest registration leaves them, except that the
     * genesis is [genesisFrame]. Built with [base], never with a spy. With [password], the UVK is wrapped under that
     * password's keys at the default cost.
     */
    fun served(base: CryptoProvider, seed: ByteArray, genesisFrame: ByteArray, password: String? = null): StepServed {
        val uvk = base.randomBytes(32)
        val vk = base.randomBytes(32)
        val identity = base.boxKeypairFromSeed(seed.copyOf())
        try {
            val wrap = PersonalWrap(VAULT, Envelope.sealB64(base, uvk, vk, Ad.vkPersonal(VAULT, USER)))
            val salt = base.randomBytes(KdfParams.SALT_BYTES)
            val wrappedUvk: String
            val params: KdfParams
            if (password != null) {
                val pk = assertNotNull(PasswordKeys.derive(base, password.toCharArray(), salt, KdfParams.DEFAULT, served = false))
                try {
                    wrappedUvk = Envelope.sealB64(base, pk.wrapKey, uvk, Ad.uvk(USER))
                    params = pk.params
                } finally {
                    pk.wipe()
                }
            } else {
                val other = base.randomBytes(32)
                wrappedUvk = Envelope.sealB64(base, other, uvk, Ad.uvk(USER))
                other.fill(0)
                params = KdfParams.DEFAULT
            }
            val keys = AccountKeys(
                kdfSalt = Bytes.toB64(salt), kdfParams = params, wrappedUvk = wrappedUvk,
                encryptedIdentitySeed = Envelope.sealB64(base, uvk, seed, Ad.idkey(USER)), identityPub = Bytes.toB64(identity.publicKey),
                recoveryConfirmed = true, personalWrap = wrap, genesis = Bytes.toB64(genesisFrame),
            )
            return StepServed(keys, uvk.copyOf())
        } finally {
            uvk.fill(0)
            vk.fill(0)
            identity.privateKey.fill(0)
        }
    }

    fun allZero(a: ByteArray): Boolean = a.all { it == 0.toByte() }
}

/**
 * A provider that keeps every array an account's secrets pass through on the way in, so a test can see each zeroed: the
 * seeds handed to the X25519 and Ed25519 key makers and the private keys they made, every 32-byte plaintext an AEAD opened
 * (the identity seed), and every ML-KEM key pair the engine made with the 64-byte seed it came from.
 */
internal class StepSpy(private val base: CryptoProvider) : CryptoProvider by base {
    class Seen(val what: String, val array: ByteArray)

    val seen = ArrayList<Seen>()

    fun notWiped(): List<String> = seen.filter { !StepRig.allZero(it.array) }.map { it.what }

    override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes {
        val pair = base.boxKeypairFromSeed(seed)
        if (seed.size == 32) {
            seen += Seen("X25519 seed", seed)
            seen += Seen("X25519 private key", pair.privateKey)
        }
        return pair
    }

    override fun signKeypairFromSeed(seed: ByteArray): KeyPairBytes {
        val pair = base.signKeypairFromSeed(seed)
        if (seed.size == 32) {
            seen += Seen("Ed25519 seed", seed)
            seen += Seen("Ed25519 private key", pair.privateKey)
        }
        return pair
    }

    override fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, ad: ByteArray): ByteArray {
        val out = base.aeadDecrypt(key, nonce, ciphertext, ad)
        if (out.size == 32) seen += Seen("opened envelope", out)
        return out
    }

    override fun mlKem768(): MlKemEngineAccess {
        val inner = base.mlKem768().engine
        val spy = this
        return MlKemEngineAccess(object : MlKemEngine {
            override fun keypairFromSeed(seed: ByteArray): KeyPairBytes {
                val pair = inner.keypairFromSeed(seed)
                spy.seen += Seen("ML-KEM seed", seed)
                spy.seen += Seen("ML-KEM dk", pair.privateKey)
                return pair
            }

            override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation = inner.encaps(ek, m)

            override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray = inner.decaps(dk, ct)
        })
    }
}
