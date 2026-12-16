package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Asking before showing or copying, second set, in the engine (phone and computer): the ask-again setting is device-local.
 *  - Missing, it reads ON; kept OFF, it stays off over a restart (it is kept on this device); kept but unreadable, it
 *    reads ON (fail closed).
 *  - Turning it off or on sends nothing to the server, and a sync after it carries nothing about it: what changed is
 *    on this device only (its stores), never in a request.
 *  - Turning it off is asked even inside a grace (the first set pins it in core; it is pinned here again over a restart).
 * Uses the first set's rig ([AskWorld]) unchanged. These cases pin required behaviour;
 * change one only with a written security review.
 */
class AskSettingStaysOnDeviceTest {
    private val platforms = listOf(AppPlatform.ANDROID, AppPlatform.LINUX)

    private suspend fun world(p: AppPlatform): Pair<AskWorld, AskWorld.Seeded> {
        val w = AskWorld(p)
        w.start()
        w.signUp()
        return w to w.seed()
    }

    /** Every key and value of both device stores, for a before-and-after. */
    private fun AskWorld.deviceStores(): Map<String, String?> =
        (state.keys().associate { "state:$it" to state.get(it) }) + (secure.keys().associate { "secure:$it" to secure.get(it) })

    private fun AskWorld.turnOff() {
        gate.setAskAgain(false)
        assertEquals(SecretUse.SETTING_OFF, asking().use, "turning the setting off is asked")
        assertNull(asking().itemId)
        yes()
        assertFalse(app.snapshot.askAgainOn, "off after the yes")
    }

    @Test fun missingItReadsOn() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, _) = world(p)
            assertTrue(w.app.snapshot.askAgainOn, "on $p: on by default")
            w.restart()
            w.unlock()
            assertTrue(w.app.snapshot.askAgainOn, "on $p: on after a restart with nothing kept")
        }
    }

    @Test fun offIsKeptOnThisDeviceOverARestart_andSendsNothing() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, _) = world(p)
            val storesBefore = w.deviceStores()
            val sentBefore = w.server.sent.size
            val routesBefore = w.server.seen.size
            w.turnOff()
            assertEquals(sentBefore, w.server.sent.size, "on $p: turning the setting off sent a request: ${w.server.sent.drop(sentBefore).map { it.route }}")
            assertEquals(routesBefore, w.server.seen.size, "on $p: turning the setting off reached the server")
            assertTrue(w.deviceStores() != storesBefore, "on $p: turning the setting off kept nothing on this device, so a restart would lose it")
            w.restart()
            w.unlock()
            assertFalse(w.app.snapshot.askAgainOn, "on $p: the setting turned off was not kept on this device")
            // Turning it on is at once, and sends nothing either.
            val sentOn = w.server.sent.size
            w.gate.setAskAgain(true)
            w.noAsk("on $p: turning it on is not asked")
            assertTrue(w.app.snapshot.askAgainOn)
            assertEquals(sentOn, w.server.sent.size, "on $p: turning the setting on sent a request")
        }
    }

    @Test fun aSyncAfterTheChangeCarriesNothingAboutIt() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, s) = world(p)
            w.turnOff()
            val sentBefore = w.server.sent.size
            assertEquals(ActionResult.Ok, w.content.saveLogin(s.loginId, io.silencelen.andvari.core.app.LoginInput("Bank 2", "me", AskCanary.PASSWORD, listOf("https://bank.test"), AskCanary.NOTES, AskCanary.TOTP, false), null))
            assertEquals(ActionResult.Ok, w.content.syncQuietly())
            for (sent in w.server.sent.drop(sentBefore)) {
                val body = sent.body.orEmpty()
                assertFalse(Regex("\"(ask[A-Za-z_]*|[A-Za-z_]*(Ask|_ask)[A-Za-z_]*)\"\\s*:").containsMatchIn(body), "on $p: ${sent.route} carries a field about the ask: $body")
            }
        }
    }

    @Test fun keptButUnreadableItReadsOn() = runBlocking<Unit> {
        for (p in platforms) {
            val (w, _) = world(p)
            w.turnOff()
            w.app.close()
            KeptEditorTestSeam.spoilAskSetting(w.state, w.secure)
            w.start()
            w.unlock()
            assertTrue(w.app.snapshot.askAgainOn, "on $p: an unreadable setting must read on (fail closed)")
        }
    }

    @Test fun turningItOffIsAskedInsideTheGrace_evenAfterARestart() = runBlocking<Unit> {
        val (w, s) = world(AppPlatform.ANDROID)
        w.restart()
        w.unlock()
        w.openGrace(s.loginId)
        w.gate.setAskAgain(false)
        assertEquals(SecretUse.SETTING_OFF, w.asking().use, "turning the setting off is asked even inside the grace")
        assertTrue(w.app.snapshot.askAgainOn, "not off before the yes")
        w.gate.cancelAsk()
        assertTrue(w.app.snapshot.askAgainOn, "a cancel leaves it on")
    }
}
