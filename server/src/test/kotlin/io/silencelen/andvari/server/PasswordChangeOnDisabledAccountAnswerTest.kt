package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import java.sql.Connection
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A password change on an account that is disabled after the password check and before the write answers as every
 * session route answers an account that is not active: 401 invalid_credentials (spec 03 section 0.1). Nothing is
 * stored, no audit row records a change and no mail tells of one. Only a credential that really changed in between, a
 * password change on another device or a recovery, answers 401 credential_changed, which the apps show as "your
 * password was changed on another device".
 *
 * The account is disabled at the password change's race point, after the checks and before the write, the way the
 * admin command and the operator's panel disable it, which also signs out every session. The answer when only this
 * request's own session ends, with the account still active, is held by another test and is not pinned here. The
 * control changes the password on another device at the same point. That change signs this request's session out too,
 * as a real one does, and the answer is still credential_changed, with nothing of this request stored. Change an
 * assertion only with a written security review.
 */
class PasswordChangeOnDisabledAccountAnswerTest {

    private fun randomKey(): String = Bytes.toB64(TestKit.crypto.randomBytes(32))

    /** A test on a set-up instance with the member [email] signed in on one device. */
    private fun withMember(email: String, body: suspend (Services, HttpClient, Me) -> Unit) = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        Flow.finishSetup(client, s)
        body(s, client, Flow.member(client, s, email))
    }

    /** [me] changes the password on its own session, with the password proof: a new sign-in key, salt and password wrap. */
    private suspend fun changePassword(c: HttpClient, me: Me): HttpResponse = c.proved(
        HttpMethod.Put, "/api/v1/account/password",
        ProofKit.withPubs(
            """{"currentAuthKey":"${me.authKey}","newAuthKey":"${randomKey()}","newKdfSalt":"${Bytes.toB64(ByteArray(16) { 5 })}","newKdfParams":${encodeParams(TestKit.FAST_KDF)},"newWrappedUvk":"${randomKey()}"}""",
        ),
        me.token,
    )

    /** Commits [change] once, in a transaction of its own, at the password change's race point. The flag is set once it ran. */
    private fun Services.atPasswordRacePoint(change: (Connection) -> Unit): AtomicBoolean {
        val ran = AtomicBoolean(false)
        raceHook = { p -> if (p == "password.afterGate" && ran.compareAndSet(false, true)) db.tx { change(it) } }
        return ran
    }

    /** A new sign-in key, salt, KDF settings and password wrap, in the form a password change stores them. */
    private fun newCredential(): List<String> =
        listOf(ProofKit.verifierOf(randomKey()), Bytes.toB64(ByteArray(16) { 9 }), encodeParams(TestKit.FAST_KDF), randomKey())

    /**
     * What a password change on another device of [me] commits: [credential] stored as the sign-in key, salt, KDF
     * settings and password wrap, and every session of the account signed out but the changing device's [keep]. These
     * are the two writes the password route makes.
     */
    private fun changedElsewhere(s: Services, db: Connection, me: Me, credential: List<String>, keep: String) {
        db.exec("UPDATE users SET verifier=?, kdfSalt=?, kdfParams=?, wrappedUvk=? WHERE userId=?", *credential.toTypedArray(), me.userId)
        s.sessions.revokeAllOf(db, me.userId, exceptSessionId = keep)
    }

    /** The stored sign-in verifier, salt, KDF settings and password wrap of [me], in that order. */
    private fun stored(s: Services, me: Me): List<String?> = s.db.read { db ->
        db.queryOne("SELECT verifier, kdfSalt, kdfParams, wrappedUvk FROM users WHERE userId=?", me.userId) {
            listOf(it.getString(1), it.getString(2), it.getString(3), it.getString(4))
        }!!
    }

    /** The status of [me]'s account row. */
    private fun statusOf(s: Services, me: Me): String? =
        s.db.read { db -> db.queryOne("SELECT status FROM users WHERE userId=?", me.userId) { it.getString(1) } }

    /** The audit rows that record a password change. */
    private fun changeRows(s: Services): Long = s.db.read { it.count("SELECT COUNT(*) FROM audit WHERE type='password_change'") }

    /** The password-changed mails sent to [me]'s address so far. */
    private fun changeMails(s: Services, me: Me): Int = Flow.sink(s).count { it.first == "password_changed" && it.second == me.email }

    /** The one live session of the device [deviceId]. */
    private fun sessionOf(s: Services, deviceId: String): String =
        s.db.read { db -> db.queryOne("SELECT sessionId FROM sessions WHERE deviceId=? AND revokedAt IS NULL", deviceId) { it.getString(1) } }!!

    /** The unrevoked sessions of the device [deviceId]. */
    private fun liveSessions(s: Services, deviceId: String): Long =
        s.db.read { it.count("SELECT COUNT(*) FROM sessions WHERE deviceId=? AND revokedAt IS NULL", deviceId) }

    /**
     * PROVES: a password change on an account disabled after the password check answers 401 invalid_credentials and
     * stores nothing: the sign-in key, salt, KDF settings and password wrap stay as they were, no audit row records a
     * change and no mail tells of one.
     * RED TODAY: yes, at the error code. Disabling signs out every session, so the transaction finds the session ended
     * and the route answers credential_changed. Nothing is stored.
     */
    @Test
    fun aPasswordChangeOnAnAccountDisabledMidRequestAnswersInvalidCredentialsAndStoresNothing() = withMember("una@example.com") { s, c, me ->
        val before = stored(s, me)
        val mailsBefore = changeMails(s, me)
        val ran = s.atPasswordRacePoint { db -> Accounts(s).disable(db, me.userId, "other", null, null) }
        val r = changePassword(c, me)
        s.raceHook = null
        assertTrue(ran.get(), "the account was disabled at the password change's race point")
        assertEquals(401, r.status.value, "the change is refused: ${r.bodyAsText()}")
        assertEquals("disabled", statusOf(s, me), "the account is disabled")
        assertEquals(before, stored(s, me), "nothing of the change is stored: the old sign-in key, salt, settings and password wrap stay")
        assertEquals(0L, changeRows(s), "no audit row records a change that did not happen")
        assertEquals(mailsBefore, changeMails(s, me), "no mail tells of a change that did not happen")
        assertEquals("invalid_credentials", r.errorCode(), "the answer for an account that is not active")
    }

    /**
     * PROVES (control): a password changed on another device after the password check still answers 401
     * credential_changed, and nothing of this request is stored: the sign-in key, salt, KDF settings and password wrap
     * are the other device's, and no audit row records this request's change. That change signs out every other
     * session, this request's included, as a real one does, so the answer for the changed credential comes before the
     * answer for the ended session.
     * RED TODAY: no.
     */
    @Test
    fun control_aPasswordChangedOnAnotherDeviceMidRequestStillAnswersCredentialChangedAndStoresNothingOfThisRequest() = withMember("rae@example.com") { s, c, me ->
        val other = c.login(me)
        val keep = sessionOf(s, other.deviceId)
        val elsewhere = newCredential()
        val ran = s.atPasswordRacePoint { db -> changedElsewhere(s, db, me, elsewhere, keep) }
        val r = changePassword(c, me)
        s.raceHook = null
        assertTrue(ran.get(), "the other device's change ran at the password change's race point")
        assertEquals(401, r.status.value, "the change is refused: ${r.bodyAsText()}")
        assertEquals(0L, liveSessions(s, me.deviceId), "the other device's change signed this request's session out")
        assertEquals(1L, liveSessions(s, other.deviceId), "the changing device's session stays")
        assertEquals(elsewhere, stored(s, me), "the stored sign-in key, salt, settings and password wrap are the other device's")
        assertEquals(0L, changeRows(s), "no audit row records this request's change")
        assertEquals("credential_changed", r.errorCode(), "the answer for a password changed in between")
    }
}
