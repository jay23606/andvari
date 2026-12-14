package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The signing sign-in, test 5: a sign-in proof is bound to every part of M (spec 03 §2.1) at row 10.
 * Each case below is a proof signed by the account's OWN sign-in key with a fresh, valid nonce, where exactly one part
 * of what was signed differs from what the server builds from its own origin, the route's purpose, the subject and the
 * raw body it received. Each is the same uniform `401 invalid_credentials`, byte for byte, as a wrong-key proof; each
 * costs the server exactly one Ed25519 verify and no Argon2 (one timing class); none writes anything. The control at the
 * end shows the very same key and route accept the canonical proof.
 */
class ProofMessageBindingTest {
    private val post = HttpMethod.Post

    @Test
    fun aProofOverAnyOtherMessage_isTheUniformRefusal_oneVerify_nothingWritten() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "person@example.org")
        val kit = SigninKit.signingKit(s, a.userId)
        val k = a.keys!!
        val origin = s.config.canonicalOrigin

        // Warm-up: one accepted and one refused sign-in, so no lazy initialisation lands inside a measured request.
        assertEquals(200, SigninKit.login(c, s, a.email, k, SigninKit.issue(c, s, a.email).nonce).status.value)
        val reference = SigninKit.answer(SigninKit.login(c, s, a.email, SigninKit.newKeys(), SigninKit.issue(c, s, a.email).nonce))
        assertEquals(401, reference.status, reference.body)

        /** One case: [sign] makes the header from the nonce and the body that is SENT. */
        class Case(val name: String, val sign: (nonce: ByteArray, sent: String) -> String)

        fun signed(purpose: String = SigninSpec.P_LOGIN, o: String = origin, subject: String = a.email, hash: (String) -> ByteArray = { SigninKit.bodyHash(it) }, key: SigninKit.Keys = k) =
            { n: ByteArray, sent: String -> SigninKit.proof(key, purpose, o, subject, n, hash(sent)) }

        val cases = listOf(
            // The origin, one canonical form byte for byte.
            Case("another origin", signed(o = "https://vault.example.org")),
            Case("the origin with a trailing slash", signed(o = "$origin/")),
            Case("the origin in upper case", signed(o = origin.uppercase())),
            Case("the origin by another name for the same host", signed(o = origin.replace("127.0.0.1", "localhost"))),
            Case("the origin with a path", signed(o = "$origin/api/v1")),
            // The purpose: built by the server from the route, never from the request.
            Case("the kit's purpose", signed(purpose = SigninSpec.P_RECOVERY_VERIFY)),
            Case("the upgrade's purpose", signed(purpose = SigninSpec.P_UPGRADE)),
            Case("a device-link pickup's purpose", signed(purpose = "device-link-pickup|QcgLyTcUOB0AzHU3B8H82Q")),
            Case("a reauth purpose naming this route's path", signed(purpose = SigninSpec.reauthPurpose("POST", SigninSpec.LOGIN))),
            Case("the purpose in upper case", signed(purpose = "LOGIN")),
            Case("the purpose with a trailing space", signed(purpose = "login ")),
            // The subject: emailNorm for a pre-session purpose.
            Case("the subject not normalised", signed(subject = "Person@Example.org")),
            Case("the subject as the userId", signed(subject = a.userId)),
            Case("another account's address", signed(subject = "other@example.org")),
            // The exact bytes of the body.
            Case("one body byte changed", signed(hash = { sent -> SigninKit.bodyHash(sent.replace("laptop", "laptoq")) })),
            Case("the same JSON re-serialised", signed(hash = { sent -> SigninKit.bodyHash(sent.replace("{\"email\"", "{ \"email\"")) })),
            Case("the body hashed as empty", signed(hash = { SigninKit.bodyHash("") })),
            Case("the body hash as 32 zero bytes", signed(hash = { ByteArray(32) })),
            Case("the body hash of nothing but the address", signed(hash = { SigninKit.bodyHash("{\"email\":\"${a.email}\"}") })),
            // The nonce: M names another nonce than the header carries.
            Case("M over another nonce than the header's", { n, sent ->
                SigninKit.proof(k, SigninSpec.P_LOGIN, origin, a.email, SigninKit.random(32), SigninKit.bodyHash(sent), headerNonce = n)
            }),
            // The key: one key, one use.
            Case("signed by the account's kit key", signed(key = kit)),
            Case("signed by the account's identity key", { n, sent ->
                SigninKit.header(n, SigninKit.sign(a.identity.sign.privateKey, SigninKit.message(SigninSpec.P_LOGIN, origin, a.email, n, SigninKit.bodyHash(sent))))
            }),
        )

        val before = SigninKit.snapshot(s, a.userId)
        for (case in cases) {
            val n = SigninKit.issue(c, s, a.email).nonce
            val body = SigninKit.loginBody(a.email)
            SigninKit.fresh(s, a.email)
            val (got, cost) = SigninKit.measured { SigninKit.answer(SigninKit.send(c, post, SigninSpec.LOGIN, body, case.sign(n, body))) }
            SigninKit.assertSameRefusal(reference, got, case.name)
            assertEquals(SigninKit.Cost(verifies = 1, argon2 = 0), cost, "${case.name}: one Ed25519 verify and no Argon2, like every other check")
            assertEquals(before, SigninKit.snapshot(s, a.userId), "${case.name}: nothing written")
        }

        // The control: the same key, a fresh nonce, the canonical parts.
        val n = SigninKit.issue(c, s, a.email).nonce
        val (ok, cost) = SigninKit.measured { SigninKit.login(c, s, a.email, k, n) }
        assertEquals(200, ok.status.value, ok.bodyAsText())
        assertEquals(SigninKit.Cost(verifies = 1, argon2 = 0), cost, "an accepted sign-in costs the same one verify")
    }

    /** The server hashes the bytes it RECEIVED: a proof over the body is refused when one byte of the sent body differs. */
    @Test
    fun aProofOverOneBody_isRefusedForAnotherSentBody() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "person@example.org")
        val origin = s.config.canonicalOrigin
        val signedBody = SigninKit.loginBody(a.email)
        val reference = SigninKit.answer(SigninKit.login(c, s, a.email, SigninKit.newKeys(), SigninKit.issue(c, s, a.email).nonce))
        val before = SigninKit.snapshot(s, a.userId)
        val sentBodies = listOf(
            "a space added" to signedBody.replace("\"device\":", "\"device\": "),
            "a field added" to signedBody.dropLast(1) + ",\"totp\":\"123456\"}",
            "the device secret swapped" to signedBody.replace(Regex("\"deviceSecret\":\"[^\"]+\""), "\"deviceSecret\":\"${SigninKit.b64(SigninKit.random(32))}\""),
            "a trailing newline" to signedBody + "\n",
        )
        for ((name, sent) in sentBodies) {
            val n = SigninKit.issue(c, s, a.email).nonce
            SigninKit.fresh(s, a.email)
            val got = SigninKit.answer(SigninKit.send(c, post, SigninSpec.LOGIN, sent, SigninKit.proofOver(a.keys!!, SigninSpec.P_LOGIN, origin, a.email, n, signedBody)))
            SigninKit.assertSameRefusal(reference, got, name)
            assertEquals(before, SigninKit.snapshot(s, a.userId), "$name: nothing written")
        }
    }
}
