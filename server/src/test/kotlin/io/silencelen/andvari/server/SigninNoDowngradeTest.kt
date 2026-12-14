package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The signing sign-in, test 3: no downgrade to the old `authKey` sign-in (spec 03 §2 row 10, §2.1, §2.2).
 * Row 10 never takes `authKey`: a login body that carries one is the uniform `401 invalid_credentials` for EVERY account
 * form, with or without a proof, and runs no Argon2 (the old verifier path is gone from the sign-in). The case that
 * matters most is an account already in the signing form whose old `authKey` an edge captured before the upgrade: it is
 * refused, also after the attacker fetched a real nonce from prelogin and forged the header around it. Every refusal is
 * the same bytes as a wrong-key refusal, and changes nothing: the verifier, the sessions and the devices stay as they
 * were. Prelogin names no form and no userId, so there is no answer for a forged client to downgrade on.
 */
class SigninNoDowngradeTest {
    private val post = HttpMethod.Post

    /** The refusal a wrong-key proof gets for [a]: the reference every other refusal must equal. */
    private suspend fun wrongKeyRefusal(c: HttpClient, s: Services, a: SigninKit.Acct): SigninKit.Answer {
        val n = SigninKit.issue(c, s, a.email).nonce
        val r = SigninKit.answer(SigninKit.login(c, s, a.email, SigninKit.newKeys(), n))
        assertEquals(401, r.status, r.body)
        return r
    }

    private suspend fun oldBody(c: HttpClient, s: Services, email: String, body: String, proof: String? = null): SigninKit.Answer {
        SigninKit.fresh(s, email)
        return SigninKit.answer(SigninKit.send(c, post, SigninSpec.LOGIN, body, proof))
    }

    @Test
    fun aSigningFormAccount_refusesItsOldCapturedAuthKey_uniform401_nothingWritten_noArgon2() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        // The account was legacy (authKey K seen by the edge), then upgraded to the signing form.
        val a = SigninKit.seedLegacy(s, "upgraded@example.org")
        SigninKit.toSigning(s, a, SigninKit.newKeys())
        val reference = wrongKeyRefusal(c, s, a)
        val before = SigninKit.snapshot(s, a.userId)
        val (got, cost) = SigninKit.measured { oldBody(c, s, a.email, SigninKit.oldLoginBody(a.email, a.authKey)) }
        SigninKit.assertSameRefusal(reference, got, "the old authKey body, no header")
        assertEquals("invalid_credentials", WireJson.json.parseToJsonElement(got.body).jsonObject["error"]!!.jsonPrimitive.content)
        assertEquals(0L, cost.argon2, "an authKey at row 10 must not reach any pwhash verifier")
        assertEquals(before, SigninKit.snapshot(s, a.userId), "a refused old-form login changes nothing")
    }

    @Test
    fun aSigningFormAccount_refusesTheOldAuthKey_afterARealNonce_andAForgedHeader() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "forged@example.org")
        SigninKit.toSigning(s, a, SigninKit.newKeys())
        val reference = wrongKeyRefusal(c, s, a)
        val before = SigninKit.snapshot(s, a.userId)
        val body = SigninKit.oldLoginBody(a.email, a.authKey)
        // A real nonce from prelogin, wrapped in headers an attacker can make without the sign-in key.
        val forged = listOf(
            "zero signature" to { n: ByteArray -> SigninKit.header(n, ByteArray(64)) },
            "the authKey as the signature" to { n: ByteArray -> SigninKit.b64(n) + "." + a.authKey + a.authKey.take(43) },
            "a signature by another key" to { n: ByteArray -> SigninKit.proofOver(SigninKit.newKeys(), SigninSpec.P_LOGIN, s.config.canonicalOrigin, a.email, n, body) },
            "a signature by the identity key" to { n: ByteArray ->
                SigninKit.header(n, SigninKit.sign(a.identity.sign.privateKey, SigninKit.message(SigninSpec.P_LOGIN, s.config.canonicalOrigin, a.email, n, SigninKit.bodyHash(body))))
            },
        )
        for ((name, make) in forged) {
            val n = SigninKit.issue(c, s, a.email).nonce
            val (got, cost) = SigninKit.measured { oldBody(c, s, a.email, body, make(n)) }
            SigninKit.assertSameRefusal(reference, got, "old body + real nonce + $name")
            assertEquals(0L, cost.argon2, "$name: no pwhash verify at row 10")
            assertEquals(before, SigninKit.snapshot(s, a.userId), "$name: nothing written")
        }
    }

    /** A body with an `authKey` field is refused even beside a VALID proof by the account's own key. */
    @Test
    fun aValidProof_overABodyThatAlsoCarriesAuthKey_isRefused() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "both@example.org")
        SigninKit.toSigning(s, a, SigninKit.newKeys())
        val reference = wrongKeyRefusal(c, s, a)
        val before = SigninKit.snapshot(s, a.userId)
        val n = SigninKit.issue(c, s, a.email).nonce
        val got = SigninKit.answer(SigninKit.login(c, s, a.email, a.keys!!, n, SigninKit.oldLoginBody(a.email, a.authKey)))
        SigninKit.assertSameRefusal(reference, got, "a valid proof over a body with authKey")
        assertEquals(before, SigninKit.snapshot(s, a.userId))
        // The control: the same account, the same key, the new body: accepted. So the refusal above is the field's.
        val ok = SigninKit.login(c, s, a.email, a.keys!!, SigninKit.issue(c, s, a.email).nonce)
        assertEquals(200, ok.status.value, ok.bodyAsText())
    }

    /** Row 10 refuses `authKey` for a LEGACY-form account too: such an account upgrades only through §2.2. */
    @Test
    fun aLegacyFormAccount_refusesItsRightAuthKeyAtLogin_nothingWritten_noArgon2() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "legacy@example.org")
        val other = SigninKit.seedSigning(s, "ref@example.org")
        val reference = wrongKeyRefusal(c, s, other)
        val before = SigninKit.snapshot(s, a.userId)
        val (got, cost) = SigninKit.measured { oldBody(c, s, a.email, SigninKit.oldLoginBody(a.email, a.authKey)) }
        SigninKit.assertSameRefusal(reference, got, "a legacy account's right authKey at row 10")
        assertEquals(0L, cost.argon2, "no pwhash verify at row 10")
        assertEquals(before, SigninKit.snapshot(s, a.userId), "no session, no device, verifier unchanged")
        // And a proof login for the legacy account (whatever key) is the same refusal: the dummy key answers.
        val n = SigninKit.issue(c, s, a.email).nonce
        SigninKit.assertSameRefusal(reference, SigninKit.answer(SigninKit.login(c, s, a.email, SigninKit.newKeys(), n)), "a proof for a legacy account")
        assertEquals(before, SigninKit.snapshot(s, a.userId))
    }

    /** Prelogin's answer is one shape for every account form and for no account: nothing to downgrade on. */
    @Test
    fun prelogin_namesNoFormAndNoUserId_forAnyAccount() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val signing = SigninKit.seedSigning(s, "signing@example.org")
        val legacy = SigninKit.seedLegacy(s, "legacy@example.org")
        val shapes = listOf(signing.email, legacy.email, "nobody@example.org").associateWith { email -> SigninKit.issue(c, s, email).json.keys }
        for ((email, keys) in shapes) assertEquals(setOf("kdfSalt", "kdfParams", "nonce", "expiresAt"), keys, "prelogin for $email")
        for (email in listOf(signing.email, legacy.email, "nobody@example.org")) {
            val text = run { s.limiter.clear(); SigninKit.prelogin(c, email).bodyAsText() }
            for (leak in listOf(signing.userId, legacy.userId, "legacyProof", "ed25519", "authKey")) {
                assertEquals(false, leak in text, "prelogin for $email names '$leak': $text")
            }
        }
    }
}
