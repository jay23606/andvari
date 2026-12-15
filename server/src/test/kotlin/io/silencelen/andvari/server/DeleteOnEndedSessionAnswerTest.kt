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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An account deletion whose own session ends, or whose account is disabled, after the password check and before the
 * deletion's transaction answers as every session route answers a session that is no longer valid: 401
 * invalid_credentials (spec 03 section 0.1). Nothing is deleted, no mail is sent, and no audit row records a changed
 * credential, because the password did not change. Only a credential that really changed in between, a password
 * change on another device or a recovery, answers 401 credential_changed, which the apps show as "your password was
 * changed on another device".
 *
 * Each case commits its change at the deletion's race point, after the checks and before the transaction: this
 * device revoked, every session of the account signed out, or the account disabled the way the admin command and the
 * operator's panel disable it. The first control changes the password on another device at the same point. That
 * change signs this request's session out too, as a real one does, so the answer for the changed credential must come
 * before the answer for the ended session. The second control deletes on a live session: the rig sees the deletion,
 * its audit row and its mail, each of which the cases require to be absent. Change an assertion only with a written
 * security review.
 */
class DeleteOnEndedSessionAnswerTest {

    private fun randomKey(): String = Bytes.toB64(TestKit.crypto.randomBytes(32))

    /** A test on a set-up instance with the member [email] signed in on one device. */
    private fun withMember(email: String, body: suspend (Services, HttpClient, Me) -> Unit) = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        Flow.finishSetup(client, s)
        body(s, client, Flow.member(client, s, email))
    }

    /** [me] deletes the account on its own session, with the password proof. The account is in no shared vault. */
    private suspend fun delete(c: HttpClient, me: Me): HttpResponse = c.proved(
        HttpMethod.Post, "/api/v1/account/delete", """{"confirmEmail":"${me.email}","currentAuthKey":"${me.authKey}","leaves":[]}""", me.token,
    )

    /** Commits [change] once, in a transaction of its own, at the deletion's race point. The flag is set once it ran. */
    private fun Services.atDeleteRacePoint(change: (Connection) -> Unit): AtomicBoolean {
        val ran = AtomicBoolean(false)
        raceHook = { p -> if (p == "delete.afterGate" && ran.compareAndSet(false, true)) db.tx { change(it) } }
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

    /** The status of [me]'s account row, or null when the row is gone. */
    private fun statusOf(s: Services, me: Me): String? =
        s.db.read { db -> db.queryOne("SELECT status FROM users WHERE userId=?", me.userId) { it.getString(1) } }

    /** True when [me]'s personal vault is purged. */
    private fun personalVaultPurged(s: Services, me: Me): Boolean =
        s.db.read { it.count("SELECT COUNT(*) FROM vaults WHERE vaultId=? AND purgedAt IS NOT NULL", me.personalVaultId) } == 1L

    /** The audit rows that record a finished account deletion. */
    private fun deletionRows(s: Services): Long = s.db.read { it.count("SELECT COUNT(*) FROM audit WHERE type='account_delete'") }

    /** The account-deleted mails sent to [me]'s address so far. */
    private fun deletionMails(s: Services, me: Me): Int = Flow.sink(s).count { it.first == "account_deleted" && it.second == me.email }

    /** The audit rows of [me]'s account whose details name a changed credential. */
    private fun credentialChangedRows(s: Services, me: Me): Long = s.db.read {
        it.count("SELECT COUNT(*) FROM audit WHERE userId=? AND instr(COALESCE(meta, ''), 'credential_changed') > 0", me.userId)
    }

    /** The one live session of the device [deviceId]. */
    private fun sessionOf(s: Services, deviceId: String): String =
        s.db.read { db -> db.queryOne("SELECT sessionId FROM sessions WHERE deviceId=? AND revokedAt IS NULL", deviceId) { it.getString(1) } }!!

    /** The unrevoked sessions of the device [deviceId]. */
    private fun liveSessions(s: Services, deviceId: String): Long =
        s.db.read { it.count("SELECT COUNT(*) FROM sessions WHERE deviceId=? AND revokedAt IS NULL", deviceId) }

    /**
     * The checks every refused deletion here makes before its error code: the change ran at the race point, the answer
     * is 401, the account row is still there with [status], its personal vault is not purged, and no audit row or mail
     * records a deletion.
     */
    private suspend fun assertRefusedAndNothingDeleted(s: Services, me: Me, ran: AtomicBoolean, r: HttpResponse, status: String) {
        assertTrue(ran.get(), "the change ran at the deletion's race point")
        assertEquals(401, r.status.value, "the deletion is refused: ${r.bodyAsText()}")
        assertEquals(status, statusOf(s, me), "the account row is still there, $status")
        assertFalse(personalVaultPurged(s, me), "the personal vault is not purged")
        assertEquals(0L, deletionRows(s), "no audit row records a deletion")
        assertEquals(0, deletionMails(s, me), "no mail tells of a deletion")
    }

    /**
     * PROVES: a deletion whose device is revoked from another device after the password check answers 401
     * invalid_credentials and deletes nothing. The account stays, active, with its personal vault; no audit row or mail
     * records a deletion, and no audit row records a changed credential.
     * RED TODAY: yes, at the error code. The transaction finds the session ended and answers credential_changed, with an
     * audit row that says the credential changed. Nothing is deleted.
     */
    @Test
    fun aDeleteWhoseDeviceIsRevokedMidRequestAnswersInvalidCredentialsAndDeletesNothing() = withMember("pat@example.com") { s, c, me ->
        val ran = s.atDeleteRacePoint { db -> s.sessions.revokeDevice(db, me.deviceId) }
        val r = delete(c, me)
        s.raceHook = null
        assertRefusedAndNothingDeleted(s, me, ran, r, "active")
        assertEquals("invalid_credentials", r.errorCode(), "the answer for a session that is no longer valid")
        assertEquals(0L, credentialChangedRows(s, me), "no audit row records a changed credential")
    }

    /**
     * PROVES: a deletion whose account is signed out everywhere after the password check answers 401
     * invalid_credentials and deletes nothing. The account stays, active, with its personal vault; no audit row or mail
     * records a deletion, and no audit row records a changed credential.
     * RED TODAY: yes, at the error code. The transaction finds the session ended and answers credential_changed, with an
     * audit row that says the credential changed. Nothing is deleted.
     */
    @Test
    fun aDeleteSignedOutEverywhereMidRequestAnswersInvalidCredentialsAndDeletesNothing() = withMember("kim@example.com") { s, c, me ->
        val ran = s.atDeleteRacePoint { db -> s.sessions.revokeAllOf(db, me.userId) }
        val r = delete(c, me)
        s.raceHook = null
        assertRefusedAndNothingDeleted(s, me, ran, r, "active")
        assertEquals("invalid_credentials", r.errorCode(), "the answer for a session that is no longer valid")
        assertEquals(0L, credentialChangedRows(s, me), "no audit row records a changed credential")
    }

    /**
     * PROVES: a deletion whose account is disabled after the password check answers 401 invalid_credentials and deletes
     * nothing. The account stays, disabled, with its personal vault; no audit row or mail records a deletion, and no
     * audit row records a changed credential.
     * RED TODAY: yes, at the error code. Disabling signs out every session, so the transaction finds the session ended
     * and answers credential_changed, with an audit row that says the credential changed. Nothing is deleted.
     */
    @Test
    fun aDeleteOnAnAccountDisabledMidRequestAnswersInvalidCredentialsAndDeletesNothing() = withMember("eve@example.com") { s, c, me ->
        val ran = s.atDeleteRacePoint { db -> Accounts(s).disable(db, me.userId, "other", null, null) }
        val r = delete(c, me)
        s.raceHook = null
        assertRefusedAndNothingDeleted(s, me, ran, r, "disabled")
        assertEquals("invalid_credentials", r.errorCode(), "the answer for an account that is not active")
        assertEquals(0L, credentialChangedRows(s, me), "no audit row records a changed credential")
    }

    /**
     * PROVES (control): a password changed on another device after the password check still answers 401
     * credential_changed, with its one audit row, and deletes nothing. That change signs out every other session, this
     * request's included, as a real one does, so the answer for the changed credential comes before the answer for the
     * ended session.
     * RED TODAY: no.
     */
    @Test
    fun control_aPasswordChangedOnAnotherDeviceMidRequestStillAnswersCredentialChangedAndDeletesNothing() = withMember("ann@example.com") { s, c, me ->
        val other = c.login(me)
        val keep = sessionOf(s, other.deviceId)
        val ran = s.atDeleteRacePoint { db -> changedElsewhere(s, db, me, newCredential(), keep) }
        val r = delete(c, me)
        s.raceHook = null
        assertRefusedAndNothingDeleted(s, me, ran, r, "active")
        assertEquals(0L, liveSessions(s, me.deviceId), "the other device's change signed this request's session out")
        assertEquals(1L, liveSessions(s, other.deviceId), "the changing device's session stays")
        assertEquals("credential_changed", r.errorCode(), "the answer for a password changed in between")
        assertEquals(1L, credentialChangedRows(s, me), "one audit row records the changed credential")
    }

    /**
     * PROVES (control): the same deletion on a live session deletes the account: 200, the account row gone, its personal
     * vault purged, one audit row and one mail. So the rig sees each thing the cases above require to be absent.
     * RED TODAY: no.
     */
    @Test
    fun control_aDeleteOnALiveSessionDeletesTheAccountWithItsAuditRowAndItsMail() = withMember("dee@example.com") { s, c, me ->
        val r = delete(c, me)
        assertEquals(200, r.status.value, "a deletion on a live session: ${r.bodyAsText()}")
        assertNull(statusOf(s, me), "the account row is gone")
        assertTrue(personalVaultPurged(s, me), "the personal vault is purged")
        assertEquals(1L, deletionRows(s), "one audit row records the deletion")
        assertEquals(1, deletionMails(s, me), "one mail tells of the deletion")
    }
}
