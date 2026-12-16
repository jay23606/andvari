package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.server.TwoStepLockKit.authenticates
import io.silencelen.andvari.server.TwoStepLockKit.bed
import io.silencelen.andvari.server.TwoStepLockKit.confirm
import io.silencelen.andvari.server.TwoStepLockKit.enrol
import io.silencelen.andvari.server.TwoStepLockKit.factorOf
import io.silencelen.andvari.server.TwoStepLockKit.otherDevice
import io.silencelen.andvari.server.TwoStepLockKit.refreshStatus
import io.silencelen.andvari.server.TwoStepLockKit.right
import io.silencelen.andvari.server.TwoStepLockKit.sameRowSession
import io.silencelen.andvari.server.TwoStepLockKit.setupSecret
import io.silencelen.andvari.server.TwoStepLockKit.wrong
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Turning two-step sign-in on, or replacing its authenticator, ends every OTHER session of the account: a person who
 * does it because a session may have been stolen must not leave that session live. The session that did it stays
 * (its access and its refresh still work); every other one is refused at once, its access token and its refresh
 * token alike, on other devices and on the confirming device's own row (a browser's other tabs). A setup that is only
 * started, or a confirm with a wrong code, ends nothing.
 *
 * Before the change, every other session stayed live until its refresh lifetime ran out.
 */
class TwoStepEndsOtherSessionsTest {

    @Test
    fun turningTwoStepOn_endsEveryOtherSession_andTheOneThatDidItStays() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val first = otherDevice(this, me)
        val second = otherDevice(this, me)
        assertEquals(200, authenticates(this, first.accessToken))
        assertEquals(200, authenticates(this, second.accessToken))
        enrol(this, me, me.token)
        // FIX-DEMAND
        assertEquals(401, authenticates(this, first.accessToken), "turning two-step on must end the other sessions")
        assertEquals(401, authenticates(this, second.accessToken))
        assertEquals(401, refreshStatus(this, first.refreshToken), "their refresh tokens are refused")
        assertEquals(401, refreshStatus(this, second.refreshToken))
        // The one that did it stays, its refresh too.
        assertEquals(200, authenticates(this, me.token))
        assertEquals(200, refreshStatus(this, me.session!!.refreshToken))
    }

    @Test
    fun replacingTheAuthenticator_endsEveryOtherSession_andTheOneThatDidItStays() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val a = enrol(this, me, me.token)
        val other = otherDevice(this, me, a)
        assertEquals(200, authenticates(this, other.accessToken))
        val next = setupSecret(this, me, me.token, right(a, clock))
        val r = confirm(this, me.token, Flow.totp(next, clock.now()))
        assertEquals(200, r.status.value, r.bodyAsText())
        assertEquals(next, factorOf(s, me.userId))
        // FIX-DEMAND
        assertEquals(401, authenticates(this, other.accessToken), "replacing the authenticator must end the other sessions")
        assertEquals(401, refreshStatus(this, other.refreshToken), "its refresh token is refused")
        assertEquals(200, authenticates(this, me.token))
        assertEquals(200, refreshStatus(this, me.session!!.refreshToken))
    }

    /**
     * A browser keeps one device row for the account, and each of its tabs holds a session of its own on that row. A
     * confirm in one tab, turning two-step sign-in on or replacing the authenticator, ends the other tabs' sessions on
     * that very row too, as it ends every other device's: only the confirming session stays.
     */
    @Test
    fun theConfirm_endsTheOtherSessionsOnTheConfirmingBrowsersOwnRow_too() = bed {
        val me = Flow.member(c, s, "me@example.com", platform = "web")
        // A second tab of the same browser (a sign-in on the browser's own row keeps the first tab's session), and
        // another device.
        val tab = sameRowSession(this, me)
        assertEquals(me.deviceId, tab.deviceId, "the second tab's session is on the browser's own row")
        val other = otherDevice(this, me)
        assertEquals(200, authenticates(this, tab.accessToken))
        assertEquals(200, authenticates(this, me.token), "a sign-in in another tab ends no session of the row")
        val a = enrol(this, me, me.token)
        // FIX-DEMAND
        assertEquals(401, authenticates(this, tab.accessToken), "turning two-step on must end the other tab's session on the same row")
        assertEquals(401, refreshStatus(this, tab.refreshToken), "its refresh token is refused")
        assertEquals(401, authenticates(this, other.accessToken))
        assertEquals(200, authenticates(this, me.token))
        // Replacing the authenticator: a new tab on the row, signed in with a code, then the confirm in the first tab.
        val next = sameRowSession(this, me, a)
        assertEquals(me.deviceId, next.deviceId)
        assertEquals(200, authenticates(this, next.accessToken))
        val b = setupSecret(this, me, me.token, right(a, clock))
        val r = confirm(this, me.token, Flow.totp(b, clock.now()))
        assertEquals(200, r.status.value, r.bodyAsText())
        assertEquals(b, factorOf(s, me.userId))
        assertEquals(401, authenticates(this, next.accessToken), "replacing the authenticator must end the other tab's session on the same row")
        assertEquals(401, refreshStatus(this, next.refreshToken), "its refresh token is refused")
        // Only the confirming session stays, its refresh too.
        assertEquals(200, authenticates(this, me.token))
        assertEquals(200, refreshStatus(this, me.session!!.refreshToken))
    }

    /** CONTROL (green today): a setup only started, or a confirm with a wrong code, ends no session. */
    @Test
    fun aSetupOnlyStarted_orAWrongConfirm_endsNoSession() = bed {
        val me = Flow.member(c, s, "me@example.com")
        val other = otherDevice(this, me)
        val pending = setupSecret(this, me, me.token)
        assertEquals(200, authenticates(this, other.accessToken), "a started setup ends nothing")
        val r = confirm(this, me.token, wrong(pending, clock))
        assertEquals("bad_totp_code", r.errorCode())
        assertEquals(null, factorOf(s, me.userId))
        assertEquals(200, authenticates(this, other.accessToken), "a wrong confirm ends nothing")
        assertEquals(200, refreshStatus(this, other.refreshToken))
        assertEquals(200, authenticates(this, me.token))
    }
}
