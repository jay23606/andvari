package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpMethod
import io.silencelen.andvari.server.TwoStepLockKit.Bed
import io.silencelen.andvari.server.TwoStepLockKit.Spec
import io.silencelen.andvari.server.TwoStepLockKit.answerOf
import io.silencelen.andvari.server.TwoStepLockKit.bed
import io.silencelen.andvari.server.TwoStepLockKit.legacyMember
import io.silencelen.andvari.server.TwoStepLockKit.right
import io.silencelen.andvari.server.TwoStepLockKit.waitOutAddress
import io.silencelen.andvari.server.TwoStepLockKit.wrong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Row 95 (`/auth/upgrade/verify`) checks the two-step code on the account's two-step lock (spec 03 §2.3), as a sign-in
 * does: its wrong codes count toward the lock, the tenth locks the account, and a right code after that gets the uniform
 * refusal with no ticket and no keys. One refused code writes one counted row, never two.
 */
class UpgradeVerifyTwoStepLockTest {
    private val post = HttpMethod.Post

    /** Row 95 with [me]'s right password and [code], after waiting out the address back-off. */
    private suspend fun verify(b: Bed, me: Me, code: () -> String): HttpResponse {
        waitOutAddress(b, me.email)
        val sent = code()
        return b.c.call(post, "/api/v1/auth/upgrade/verify", """{"email":"${me.email}","authKey":"${me.authKey}","totp":"$sent"}""")
    }

    /** The account's counted rows: `login_fail` with meta `totp`. */
    private fun counted(s: Services, userId: String): Long =
        s.db.read { c -> c.count("SELECT COUNT(*) FROM audit WHERE userId=? AND type='login_fail' AND meta='totp'", userId) }

    private fun lockRows(s: Services, userId: String): Long =
        s.db.read { c -> c.count("SELECT COUNT(*) FROM audit WHERE userId=? AND type='totp_lock'", userId) }

    /** The tickets row 95 holds now (read from the store: nothing in its interface counts them). */
    private fun ticketsHeld(s: Services): Int {
        val f = UpgradeTickets::class.java.getDeclaredField("byTicket").also { it.isAccessible = true }
        return (f.get(s.upgradeTickets) as Map<*, *>).size
    }

    private fun assertNothingHandedOut(body: String, what: String) {
        for (field in listOf("upgradeTicket", "wrappedUvk", "encryptedIdentitySeed", "identityPub", "kdfSalt")) {
            assertFalse("\"$field\"" in body, "$what: $field handed out: $body")
        }
    }

    @Test
    fun tenWrongCodesAtRow95_lockTheAccount_andARightCodeThenGetsTheUniformRefusal_noTicketNoKeys() = bed {
        val (me, secret) = legacyMember(this, "upgrade-lock@example.com")
        val wrongCode = answerOf(verify(this, me) { wrong(secret, clock) })
        assertEquals(401, wrongCode.status, wrongCode.body)
        assertNothingHandedOut(wrongCode.body, "wrong code 1")
        for (n in 2..Spec.LOCK_AT) {
            val r = answerOf(verify(this, me) { wrong(secret, clock) })
            assertEquals(wrongCode, r, "wrong code $n at row 95")
        }
        // Locked. A right code at row 95:
        val locked = answerOf(verify(this, me) { right(secret, clock) })
        assertNothingHandedOut(locked.body, "a right code while locked")
        assertEquals(wrongCode, locked, "a locked account's row 95 must refuse a right code with the wrong-code answer: ${locked.body}")
        assertEquals(0, ticketsHeld(s), "no ticket is minted while the account is locked")
        assertEquals(1, lockRows(s, me.userId), "the tenth wrong code at row 95 locked the account")
    }

    @Test
    fun oneWrongCodeAtRow95_writesExactlyOneCountedRow() = bed {
        val (me, secret) = legacyMember(this, "upgrade-one-row@example.com")
        val before = counted(s, me.userId)
        val r = answerOf(verify(this, me) { wrong(secret, clock) })
        assertEquals(401, r.status, r.body)
        assertEquals(1, counted(s, me.userId) - before, "one refusal, one counted row")
    }
}
