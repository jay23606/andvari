package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.server.TwoStepLockKit.bed
import io.silencelen.andvari.server.TwoStepLockKit.confirm
import io.silencelen.andvari.server.TwoStepLockKit.factorOf
import io.silencelen.andvari.server.TwoStepLockKit.mailCount
import io.silencelen.andvari.server.TwoStepLockKit.otherDevice
import io.silencelen.andvari.server.TwoStepLockKit.setupSecret
import io.silencelen.andvari.server.TwoStepLockSeam.PENDING_REFUSED_ERROR
import io.silencelen.andvari.server.TwoStepLockSeam.PENDING_REFUSED_STATUS
import io.silencelen.andvari.server.TwoStepLockSeam.PENDING_TTL_MS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A two-step setup's waiting secret belongs to the setup that handed it out: only the session that started the setup
 * can confirm it, only within [PENDING_TTL_MS], and a master password change clears it. Otherwise anyone who later
 * holds that secret (a screenshot of the setup screen, a cached answer) and any session of the account could make it
 * the account's factor.
 *
 * Before the change, the waiting secret never expired, any session of the account could confirm it, and a password
 * change left it in place.
 */
class TwoStepPendingSecretTest {

    @Test
    fun anotherSessionOfTheAccount_cannotConfirmTheWaitingSecret() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val other = otherDevice(this, me)
        val pending = setupSecret(this, me, me.token)
        val r = confirm(this, other.accessToken, Flow.totp(pending, clock.now()))
        // FIX-DEMAND
        assertEquals(PENDING_REFUSED_STATUS, r.status.value, "another session must not confirm this setup's secret: ${r.bodyAsText()}")
        assertEquals(PENDING_REFUSED_ERROR, r.errorCode())
        assertEquals(null, factorOf(s, me.userId), "nothing is stored")
        assertEquals(0, mailCount(s, "two_step_on", me.email), "and nothing is mailed")
    }

    @Test
    fun theWaitingSecret_expires() = bed {
        val me = Flow.member(c, s, "me@example.com")
        // The setup's own access token must still be good after the wait, or the test proves nothing.
        assertTrue(PENDING_TTL_MS + Clock.MINUTE_MS < s.sessions.accessTtlMs, "the waiting time must be shorter than a session's access lifetime")
        val pending = setupSecret(this, me, me.token)
        clock.advance(PENDING_TTL_MS + Clock.MINUTE_MS)
        val r = confirm(this, me.token, Flow.totp(pending, clock.now()))
        // FIX-DEMAND
        assertEquals(PENDING_REFUSED_STATUS, r.status.value, "a waiting secret past its time must not be confirmed: ${r.bodyAsText()}")
        assertEquals(PENDING_REFUSED_ERROR, r.errorCode())
        assertEquals(null, factorOf(s, me.userId))
        assertEquals(0, mailCount(s, "two_step_on", me.email))
    }

    @Test
    fun aPasswordChange_clearsTheWaitingSecret() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val pending = setupSecret(this, me, me.token)
        val pw = TwoStepLockSeam.changePassword(c, me, me.token, b32())
        assertEquals(200, pw.status.value, pw.bodyAsText())
        val r = confirm(this, me.token, Flow.totp(pending, clock.now()))
        // FIX-DEMAND
        assertEquals(PENDING_REFUSED_STATUS, r.status.value, "a password change must clear the waiting secret: ${r.bodyAsText()}")
        assertEquals(PENDING_REFUSED_ERROR, r.errorCode())
        assertEquals(null, factorOf(s, me.userId))
    }

    /** CONTROL (green today): the session that started the setup confirms it within its time, and the owner is mailed. */
    @Test
    fun theSessionThatStartedTheSetup_confirmsItWithinItsTime() = bed {
        val me = Flow.member(c, s, "me@example.com")
        otherDevice(this, me)
        val pending = setupSecret(this, me, me.token)
        clock.advance(PENDING_TTL_MS - Clock.MINUTE_MS)
        val r = confirm(this, me.token, Flow.totp(pending, clock.now()))
        assertEquals(200, r.status.value, r.bodyAsText())
        assertEquals(pending, factorOf(s, me.userId))
        assertEquals(1, mailCount(s, "two_step_on", me.email))
    }
}
