package io.silencelen.andvari.server

import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The signing sign-in, test 7: one refusal for every failed sign-in proof (spec 03 §2.1 "Check, in one shape").
 * An unknown address, a wrong key, an expired nonce, a replayed nonce, a nonce never issued, a missing header, every
 * malformed header, a legacy-form account and a disabled account: all get the same status and the same body, byte for
 * byte, the same content type and no Retry-After; and each costs the server exactly one Ed25519 verify (a missing or
 * malformed header runs the check against a dummy) and no Argon2, so no refusal is cheaper or dearer than another.
 */
class UniformRefusalTest {
    private val post = HttpMethod.Post

    @Test
    fun everyFailedProof_atLogin_isTheSameBytes_andTheSameCost() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        val origin = s.config.canonicalOrigin
        val a = SigninKit.seedSigning(s, "person@example.org")
        val legacy = SigninKit.seedLegacy(s, "legacy@example.org")
        val disabled = SigninKit.seedSigning(s, "disabled@example.org")
        s.db.tx { it.exec("UPDATE users SET status='disabled' WHERE userId=?", disabled.userId) }
        val k = a.keys!!
        val legacyBefore = SigninKit.snapshot(s, legacy.userId)
        val disabledBefore = SigninKit.snapshot(s, disabled.userId)

        // Warm-up, outside every measurement.
        assertEquals(200, SigninKit.login(c, s, a.email, k, SigninKit.issue(c, s, a.email).nonce).status.value)
        val reference = SigninKit.answer(SigninKit.login(c, s, a.email, SigninKit.newKeys(), SigninKit.issue(c, s, a.email).nonce))
        assertEquals(401, reference.status, reference.body)
        assertTrue("\"invalid_credentials\"" in reference.body, reference.body)

        /** A sign-in for [email] whose header is [header] (null: no header), over the account's real body. */
        suspend fun attempt(email: String, header: (ByteArray, String) -> String?, nonce: ByteArray? = null): Pair<SigninKit.Answer, SigninKit.Cost> {
            val n = nonce ?: SigninKit.issue(c, s, email).nonce
            val body = SigninKit.loginBody(email)
            SigninKit.fresh(s, email)
            return SigninKit.measured { SigninKit.answer(SigninKit.send(c, post, SigninSpec.LOGIN, body, header(n, body))) }
        }

        fun good(keys: SigninKit.Keys, email: String) = { n: ByteArray, body: String -> SigninKit.proofOver(keys, SigninSpec.P_LOGIN, origin, email, n, body) }

        val cases = ArrayList<Pair<String, Pair<SigninKit.Answer, SigninKit.Cost>>>()
        cases += "an unknown address" to attempt("unknown@example.org", good(SigninKit.newKeys(), "unknown@example.org"))
        cases += "a wrong key" to attempt(a.email, good(SigninKit.newKeys(), a.email))
        cases += "a legacy-form account" to attempt(legacy.email, good(SigninKit.newKeys(), legacy.email))
        cases += "a disabled account, its own right key" to attempt(disabled.email, good(disabled.keys!!, disabled.email))
        cases += "a nonce never issued" to attempt(a.email, good(k, a.email), nonce = SigninKit.random(32))
        run {
            val n = SigninKit.issue(c, s, a.email).nonce
            clock.advance(SigninSpec.NONCE_LIFE_MS)
            cases += "an expired nonce" to attempt(a.email, good(k, a.email), nonce = n)
        }
        run {
            val n = SigninKit.issue(c, s, a.email).nonce
            val first = attempt(a.email, good(k, a.email), nonce = n)
            assertEquals(200, first.first.status, first.first.body)
            cases += "a replayed nonce" to attempt(a.email, good(k, a.email), nonce = n)
        }
        cases += "no header" to attempt(a.email, { _, _ -> null })
        val malformed = listOf<Pair<String, (ByteArray, String) -> String>>(
            "an empty header" to { _, _ -> "" },
            "garbage" to { _, _ -> "not a proof" },
            "no dot" to { n, b -> good(k, a.email)(n, b).replace(".", "") },
            "three parts" to { n, b -> good(k, a.email)(n, b) + ".AAAA" },
            "the parts swapped" to { n, b -> good(k, a.email)(n, b).split(".").let { "${it[1]}.${it[0]}" } },
            "a 42-character nonce" to { n, b -> good(k, a.email)(n, b).let { it.substring(1) } },
            "an 85-character signature" to { n, b -> good(k, a.email)(n, b).dropLast(1) },
            "padded base64" to { n, b -> good(k, a.email)(n, b).let { p -> p.substringBefore('.') + "=." + p.substringAfter('.') + "==" } },
            "standard base64 alphabet" to { n, b -> good(k, a.email)(n, b).replace('-', '+').replace('_', '/').let { if (it == good(k, a.email)(n, b)) "+$it" else it } },
            "whitespace around" to { n, b -> " " + good(k, a.email)(n, b) + " " },
            "a 64-byte nonce" to { n, b -> SigninKit.b64(n + n) + "." + good(k, a.email)(n, b).substringAfter('.') },
            "only a nonce" to { n, _ -> SigninKit.b64(n) },
        )
        for ((name, make) in malformed) cases += "a malformed header: $name" to attempt(a.email, make)

        for ((name, result) in cases) {
            val (got, cost) = result
            SigninKit.assertSameRefusal(reference, got, name)
            assertEquals(SigninKit.Cost(verifies = 1, argon2 = 0), cost, "$name: exactly one Ed25519 verify and no Argon2, like every check")
        }
        // Accounts that never signed in above are untouched.
        assertEquals(legacyBefore, SigninKit.snapshot(s, legacy.userId), "the legacy account: nothing written")
        assertEquals(disabledBefore, SigninKit.snapshot(s, disabled.userId), "the disabled account: nothing written")
    }
}
