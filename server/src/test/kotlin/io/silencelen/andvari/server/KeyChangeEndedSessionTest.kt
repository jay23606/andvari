package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A password change whose own session ends while the request is in flight stores nothing. Here the account is signed
 * out everywhere from another device after the password check and before the write (the route's race hook). The stored
 * sign-in key, salt, KDF settings and password wrap must stay as they were, no audit row or mail may record a change
 * that did not happen, and the answer is 401.
 *
 * The control makes the same change on a live session: it is stored, with its audit row, its mail and the account's
 * other session signed out, so the rig sees each of those. Change an assertion only with a written security review.
 */
class KeyChangeEndedSessionTest {

    /** The stored sign-in verifier, salt, KDF settings and password wrap of [a], in that order. */
    private fun KeyChangeWalWorld.stored(a: KeyChangeWalAccount): List<String?> = s.db.read { db ->
        db.queryOne("SELECT verifier, kdfSalt, kdfParams, wrappedUvk FROM users WHERE userId=?", a.me.userId) {
            listOf(it.getString(1), it.getString(2), it.getString(3), it.getString(4))
        }!!
    }

    /** The audit rows that record a password change. */
    private fun KeyChangeWalWorld.changeRows(): Long =
        s.db.read { it.count("SELECT COUNT(*) FROM audit WHERE type='password_change'") }

    /** The password-changed mails sent to [a] so far. */
    private fun KeyChangeWalWorld.changeMails(a: KeyChangeWalAccount): Int =
        Flow.sink(s).count { it.first == "password_changed" && it.second == a.me.email }

    /** The unrevoked sessions of [a]. */
    private fun KeyChangeWalWorld.liveSessions(a: KeyChangeWalAccount): Long =
        s.db.read { it.count("SELECT COUNT(*) FROM sessions WHERE userId=? AND revokedAt IS NULL", a.me.userId) }

    /**
     * PROVES: a password change whose own session ends between the password check and the write stores nothing and
     * answers 401, with no audit row and no mail.
     * RED TODAY: yes. The write runs first and the session is checked after it, inside one transaction that commits on
     * that answer, so the new sign-in key and password wrap are stored under a 401.
     */
    @Test
    fun aPasswordChangeWhoseOwnSessionEndsMidRequestStoresNothing() = keyChangeWalTest {
        val a = member("pat@example.com")
        val before = stored(a)
        val mailsBefore = changeMails(a)
        // Signed out everywhere from another device, after the password check and before the write.
        s.raceHook = { p -> if (p == "password.afterGate") s.db.tx { db -> s.sessions.revokeAllOf(db, a.me.userId) } }
        val r = changePassword(a, wrap("the new password wrap").text)
        s.raceHook = null
        assertEquals(401, r.status.value, "a change on an ended session: ${r.bodyAsText()}")
        assertEquals(before, stored(a), "nothing of the change is stored: the old sign-in key, salt, settings and password wrap stay")
        assertEquals(0L, changeRows(), "no audit row records a change that did not happen")
        assertEquals(mailsBefore, changeMails(a), "no mail tells of a change that did not happen")
    }

    /**
     * PROVES (control): the same change on a live session is stored with everything it brings: the new sign-in key
     * and password wrap, one audit row, one mail, and the account's other session signed out while the request's own
     * stays. So the rig sees each thing the test above requires to be absent.
     * RED TODAY: no.
     */
    @Test
    fun control_theSameChangeOnALiveSessionIsStoredWithItsAuditRowItsMailAndTheOtherSessionSignedOut() = keyChangeWalTest {
        val a = member("kim@example.com")
        tokenOf(a.me) // a second session of the account, which the change signs out
        val liveBefore = liveSessions(a)
        assertTrue(liveBefore >= 2, "two live sessions or more before the change: $liveBefore")
        val before = stored(a)
        val mailsBefore = changeMails(a)
        val newWrap = wrap("the new password wrap")
        ok(changePassword(a, newWrap.text), "a change on a live session")
        val after = stored(a)
        assertNotEquals(before[0], after[0], "the new sign-in key is stored")
        assertEquals(newWrap.text, after[3], "the new password wrap is stored")
        assertEquals(1L, changeRows(), "one audit row records the change")
        assertEquals(mailsBefore + 1, changeMails(a), "one mail tells of the change")
        assertEquals(1L, liveSessions(a), "every other session is signed out; the request's own stays")
    }
}
