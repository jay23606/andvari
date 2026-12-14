package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.Keys
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The signing side of the sign-in proof and of the 0x0C upgrade statement, graded off `auth-proof.json`: every key the
 * file derives, every proof's message and signature, and the upgrade frame are byte-identical to the file's.
 */
class AuthProofVectorTest {
    private val crypto = createCryptoProvider()
    private val v = vector("auth-proof.json")
    private val keys = v.o("keys")

    private fun b64(s: String) = Bytes.toB64(Bytes.fromB64(s))
    private fun eq(expected: String, actual: ByteArray, label: String) = assertEquals(b64(expected), Bytes.toB64(actual), label)

    private fun signer(name: String): KeyPairBytes = when (name) {
        "chain" -> Keys.authSignKeypair(crypto, keys.o("chain").b64("mkB64"))
        "kit" -> crypto.signKeypairFromSeed(keys.o("kit").b64("recoverySignSeedB64"))
        else -> Keys.authSignKeypair(crypto, keys.rows("mk").single { it.s("name") == name }.b64("mkB64"))
    }

    @Test fun theRfcAnchorSignsAlike() {
        val a = v.o("anchor")
        val kp = crypto.signKeypairFromSeed(hexBytes(a.s("seedHex")))
        assertEquals(a.s("publicKeyHex"), Bytes.toHexLower(kp.publicKey))
        assertEquals(a.s("signatureHex"), Bytes.toHexLower(crypto.signDetached(kp.privateKey, hexBytes(a.s("messageHex")))))
    }

    @Test fun theSignInKeyComesFromTheMasterKeyUnderItsOwnLabel() {
        val chain = keys.o("chain")
        val p = chain.o("kdfParams")
        val mk = Keys.masterKey(crypto, chain.s("passwordUtf8"), chain.b64("saltB64"), KdfParams(p.l("v").toInt(), p.s("alg"), p.l("ops"), p.l("memBytes")))
        eq(chain.s("mkB64"), mk, "chain mk")
        eq(chain.s("authSignSeedB64"), Keys.authSignSeed(crypto, mk), "chain seed")
        eq(chain.s("authSignPubB64"), Keys.authSignKeypair(crypto, mk).publicKey, "chain pub")
        eq(chain.s("authKeyB64"), Keys.authKey(crypto, mk), "chain authKey, unchanged")
        gradeEvery("keys.mk", keys.rows("mk")) { r ->
            val m = r.b64("mkB64")
            eq(r.s("authSignSeedB64"), Keys.authSignSeed(crypto, m), r.s("name"))
            eq(r.s("authSignPubB64"), Keys.authSignKeypair(crypto, m).publicKey, r.s("name"))
            eq(r.s("authKeyB64"), Keys.authKey(crypto, m), r.s("name"))
        }
        val kit = keys.o("kit")
        eq(kit.s("recoverySignPubB64"), crypto.signKeypairFromSeed(kit.b64("recoverySignSeedB64")).publicKey, "kit pub")
        val id = keys.o("identity")
        val joint = crypto.signKeypairFromSeed(id.b64("identitySeedB64"))
        eq(id.s("signPubB64"), joint.publicKey, "identity joint key")
        eq(id.s("identityPubB64"), crypto.ed25519PkToCurve25519(joint.publicKey), "identity X25519 image")
    }

    @Test fun everyProofIsByteIdentical() = gradeEvery("proofs", v.rows("proofs")) { r ->
        val name = r.s("name")
        val nonce = r.b64("nonceB64")
        val body = r.b64("bodyB64")
        eq(r.s("bodySha256B64"), crypto.sha256(body), "$name body hash")
        val m = AuthProof.message(crypto, r.s("purpose"), r.s("origin"), r.s("subject"), nonce, body)
        eq(r.s("messageB64"), m, "$name M")
        val kp = signer(r.s("key"))
        val header = AuthProof.sign(crypto, kp.privateKey, r.s("purpose"), r.s("origin"), r.s("subject"), nonce, body)
        assertEquals(b64(r.s("nonceB64")) + "." + b64(r.s("signatureB64")), header, "$name header")
        assertTrue(AuthProof.selfCheck(crypto, kp), "$name self-check")
    }

    @Test fun purposesAreBuiltFromTheRouteTemplate() {
        val c = v.o("canonical")
        gradeEvery("canonical.purposes", c.rows("purposes")) { r ->
            val params = r.o("params").entries.map { (k, e) -> k to e.jsonPrimitive.content }.toTypedArray()
            val route = WireRoute.entries.single { it.method == r.s("method") && it.path == r.s("template") }
            val built = if (route == WireRoute.DEVICE_LINK_PICKUP) AuthProof.pickupPurpose(params.single().second)
            else AuthProof.reauthPurpose(route.method, route.pathWith(*params))
            assertEquals(r.s("purpose"), built, r.s("template"))
        }
    }

    @Test fun theUpgradeStatementIsByteIdenticalAndChecked() {
        val u = v.o("upgrade")
        val origin = "https://vault.example.org"
        val userId = u.s("userId")
        val joint = crypto.signKeypairFromSeed(keys.o("identity").b64("identitySeedB64"))
        val stored = keys.o("identity").b64("identityPubB64")
        val newPub = signer("mk-a").publicKey
        val ticket = v.rows("proofs").single { it.s("name") == u.s("proof") }.b64("nonceB64")
        val frame = AuthKeyUpgrade.sign(crypto, joint, userId, origin, newPub, ticket, u.l("issuedAt"))
        assertEquals(u.s("statementUtf8"), AuthKeyUpgrade.statement(userId, origin, Bytes.toB64(newPub), Bytes.toB64(ticket), u.l("issuedAt")))
        val signed = "andvari/v2|signed-statement".encodeToByteArray() + byteArrayOf(0) + frame.copyOfRange(0, 5) + frame.copyOfRange(5, 37) +
            frame.copyOfRange(101, frame.size)
        eq(u.s("signedMessageB64"), signed, "the signed message")
        gradeEvery("upgrade.rows", u.rows("rows")) { r ->
            val f = r.sOrNull("statementFrameB64")?.let { Bytes.fromB64(it) }
            val ok = f != null && AuthKeyUpgrade.check(crypto, f, stored, userId, origin, Bytes.toB64(newPub), Bytes.toB64(ticket))
            when (r.s("expect")) {
                "accepted" -> {
                    eq(r.s("statementFrameB64"), frame, "the good frame")
                    assertTrue(ok, r.s("name"))
                }
                else -> assertFalse(ok, r.s("name"))
            }
        }
        // The check refuses a frame whose bound values differ from the ones expected, and another purpose byte.
        assertFalse(AuthKeyUpgrade.check(crypto, frame, stored, userId, "https://other.example.org", Bytes.toB64(newPub), Bytes.toB64(ticket)))
        val otherCode = frame.copyOf().also { it[4] = 0x0A }
        assertFalse(AuthKeyUpgrade.check(crypto, otherCode, stored, userId, origin, Bytes.toB64(newPub), Bytes.toB64(ticket)))
        assertFalse(AuthKeyUpgrade.check(crypto, frame, ByteArray(32), userId, origin, Bytes.toB64(newPub), Bytes.toB64(ticket)))
    }
}
