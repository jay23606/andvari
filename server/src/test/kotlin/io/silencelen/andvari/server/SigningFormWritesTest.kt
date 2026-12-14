package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Register (spec 03 row 8) and the password change (row 21) store only the signing form (spec 03 §2.2): the sign-in key
 * from `authPub` / `newAuthPub` and, at register, the kit key from `memberRecovery.recoverySignPub`. A key that fails
 * the shared check is `400 bad_auth_pub` / `400 bad_recovery_pub`; a body that names only the old key is refused the
 * same way and nothing is written; an account in the signing form stays in it.
 */
class SigningFormWritesTest {
    private val post = HttpMethod.Post
    private val put = HttpMethod.Put
    private val prefix = "ed25519:v1:"
    private val kdf = """"newKdfSalt":"${Bytes.toB64(ByteArray(16) { 5 })}","newKdfParams":{"v":1,"alg":"argon2id13","ops":1,"memBytes":8388608},"newWrappedUvk":"AAAA""""

    private fun verifier(s: Services, userId: String): String? =
        s.db.read { c -> c.queryOne("SELECT verifier FROM users WHERE userId=?", userId) { it.getString(1) } }

    private fun kitVerifier(s: Services, userId: String): String? =
        s.db.read { c -> c.queryOne("SELECT recoveryVerifier FROM member_recovery WHERE userId=?", userId) { it.getString(1) } }

    /** [body] with the text member [field] set to [value]. */
    private fun with(body: String, field: String, value: String): String {
        val m = ProofKit.keyIn(body, field) ?: error("no $field in the body")
        return body.replaceRange(m.range, "\"$field\":\"$value\"")
    }

    private suspend fun HttpClient.register(body: String) = call(post, "/api/v1/auth/register", body)

    private fun pwBody(me: Me, newKey: String): String = """{"currentAuthKey":"${me.authKey}","newAuthKey":"$newKey",$kdf}"""

    @Test
    fun register_withNoAuthPub_isRefused_andMakesNoAccount() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Me("no-auth-pub@example.com")
        val body = ProofKit.strip(me.register(s, Flow.enrolAuth(s)), "authPub").second
        val r = c.register(body)
        assertEquals(400, r.status.value, r.bodyAsText())
        assertEquals("bad_auth_pub", r.errorCode())
        assertNull(verifier(s, me.userId), "no account")
    }

    @Test
    fun register_withABadAuthPub_isRefused_andMakesNoAccount() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        for (bad in BadAuthPubTest.BAD_KEYS) {
            val me = Me("bad-pub-${bad.length}-${uuid().take(6)}@example.com")
            val r = c.register(with(me.register(s, Flow.enrolAuth(s)), "authPub", bad))
            assertEquals(400, r.status.value, "$bad: ${r.bodyAsText()}")
            assertEquals("bad_auth_pub", r.errorCode(), bad)
            assertNull(verifier(s, me.userId), "no account for $bad")
        }
    }

    @Test
    fun register_withAKitBlockOfOnlyTheOldKey_orABadKitKey_isRefused_andMakesNoAccount() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val old = Me("kit-old-only@example.com")
        val r = c.register(ProofKit.strip(old.register(s, Flow.enrolAuth(s)), "recoverySignPub").second)
        assertEquals(400, r.status.value, r.bodyAsText())
        assertEquals("bad_recovery_pub", r.errorCode())
        assertNull(verifier(s, old.userId), "no account")
        for (bad in BadAuthPubTest.BAD_KEYS) {
            val me = Me("kit-bad-${uuid().take(6)}@example.com")
            val rb = c.register(with(me.register(s, Flow.enrolAuth(s)), "recoverySignPub", bad))
            assertEquals(400, rb.status.value, "$bad: ${rb.bodyAsText()}")
            assertEquals("bad_recovery_pub", rb.errorCode(), bad)
            assertNull(verifier(s, me.userId), "no account for $bad")
        }
    }

    @Test
    fun register_storesTheSigningForm_ofTheSignInKeyAndOfTheKitKey() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "signing-form@example.com")
        assertEquals(prefix + ProofKit.authPubOf(me.authKey), verifier(s, me.userId), "the sign-in key, in the signing form")
        assertEquals(prefix + ProofKit.kitPubOf(me.recoveryAuthKey), kitVerifier(s, me.userId), "the kit key, in the signing form")
        val r = c.signIn(me.loginBody())
        assertEquals(200, r.status.value, r.bodyAsText())
    }

    @Test
    fun aRegisterThatMakesTheAccount_runsNoPasswordHash() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Me("register-no-hash@example.com")
        val body = me.register(s, Flow.enrolAuth(s))
        val argon2Before = ServerCrypto.argon2Calls.get()
        val r = c.register(body)
        assertEquals(200, r.status.value, r.bodyAsText())
        assertEquals(argon2Before, ServerCrypto.argon2Calls.get(), "no password hash for a register that made the account")
        assertEquals(prefix + ProofKit.authPubOf(me.authKey), verifier(s, me.userId), "the account was made, in the signing form")
    }

    @Test
    fun passwordChange_withOnlyTheOldKey_orABadKey_isRefused_andChangesNothing() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "pw-old-only@example.com")
        val before = verifier(s, me.userId)
        val old = c.proved(put, "/api/v1/account/password", pwBody(me, b32()), me.token)
        assertEquals(400, old.status.value, old.bodyAsText())
        assertEquals("old_sign_in_key", old.errorCode())
        for (bad in BadAuthPubTest.BAD_KEYS) {
            s.limiter.clear()
            val r = c.proved(put, "/api/v1/account/password", ProofKit.withPubs(pwBody(me, b32())).let { with(it, "newAuthPub", bad) }, me.token)
            assertEquals(400, r.status.value, "$bad: ${r.bodyAsText()}")
            assertEquals("bad_auth_pub", r.errorCode(), bad)
        }
        assertEquals(before, verifier(s, me.userId), "the stored key is unchanged")
    }

    @Test
    fun passwordChange_keepsASigningFormAccountInTheSigningForm_underTheNewKey() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "pw-signing@example.com")
        assertEquals(prefix + ProofKit.authPubOf(me.authKey), verifier(s, me.userId))
        val newKey = b32()
        val r = c.proved(put, "/api/v1/account/password", ProofKit.withPubs(pwBody(me, newKey)), me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        assertEquals(prefix + ProofKit.authPubOf(newKey), verifier(s, me.userId), "the new key, in the signing form")
        assertEquals(200, c.signIn(me.loginBody(authKey = newKey), s).status.value, "the new key signs in")
        assertEquals(401, c.signIn(me.loginBody(), s).status.value, "the old key no longer signs in")
        assertEquals(prefix + ProofKit.authPubOf(newKey), verifier(s, me.userId), "still the signing form")
    }
}
