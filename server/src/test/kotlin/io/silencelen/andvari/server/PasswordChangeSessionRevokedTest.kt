package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A password change whose own session is revoked between the password check and the write (spec 03 §3): the
 * answer is `401 invalid_credentials`, and then nothing of the change may be kept. The stored sign-in key, salt,
 * KDF parameters and wrap stay as they were, no audit row and no mail are written, and the old password still
 * signs in, so the person is told the truth when the app says nothing changed.
 */
class PasswordChangeSessionRevokedTest {
    private data class Stored(val verifier: String, val kdfSalt: String, val kdfParams: String, val wrappedUvk: String)

    private fun stored(s: Services, userId: String): Stored = s.db.read { c ->
        c.queryOne("SELECT verifier,kdfSalt,kdfParams,wrappedUvk FROM users WHERE userId=?", userId) {
            Stored(it.getString(1), it.getString(2), it.getString(3), it.getString(4))
        }!!
    }

    @Test
    fun aSessionRevokedAfterTheCheck_keepsNothingOfTheChange() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val before = stored(s, me.userId)
        val mailsBefore = Flow.sink(s).count { it.first == "password_changed" }
        val params = """{"v":1,"alg":"argon2id13","ops":1,"memBytes":8388608}"""
        val salt = Bytes.toB64(ByteArray(16) { 5 })
        val body = ProofKit.withPubs(
            """{"currentAuthKey":"${me.authKey}","newAuthKey":"${b32()}","newKdfSalt":"$salt","newKdfParams":$params,"newWrappedUvk":"BBBBBBBBBBBBBBBB"}""",
        )
        // Another device revokes this one after the password check: the verifier itself is left as it is.
        s.raceHook = { p -> if (p == "password.afterGate") s.db.tx { s.sessions.revokeDevice(it, me.deviceId) } }
        val r = c.proved(HttpMethod.Put, "/api/v1/account/password", body, me.token)
        s.raceHook = null
        assertEquals(401, r.status.value, r.bodyAsText())
        assertEquals("invalid_credentials", r.errorCode())
        assertEquals(before, stored(s, me.userId), "the change was kept under a refusal")
        assertEquals(0L, s.db.read { it.count("SELECT COUNT(*) FROM audit WHERE type='password_change'") })
        assertEquals(mailsBefore, Flow.sink(s).count { it.first == "password_changed" })
        // The old password still signs in (login checks for 200 itself).
        assertTrue(c.login(me).accessToken.isNotEmpty())
    }
}
