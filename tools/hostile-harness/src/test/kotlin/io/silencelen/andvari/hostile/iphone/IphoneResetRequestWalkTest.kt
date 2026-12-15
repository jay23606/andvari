package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.recovery.AssistedStep
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.RecoveryRequestState
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.TestRecoveryKey
import io.silencelen.andvari.hostile.World
import io.silencelen.andvari.hostile.world
import kotlinx.coroutines.delay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Design §9.3 step 2 on the iPhone, over the REAL engine and the real server in its test mode: someone asks the operator
 * to reset Alice's account from a fresh install and proves her inbox; her iPhone, signed in, shows the request at its
 * next sync, and she answers it through the iPhone's model.
 */
class IphoneResetRequestWalkTest {
    private val crypto = createCryptoProvider()
    private val recoveryKey = TestRecoveryKey.random(crypto)

    private fun recoveryWorld(block: suspend World.() -> Unit) = world(extraSetup = recoveryKey.setup, block = block)

    /** The operator, and Alice made with the command-line tool and opted in to the operator's help. */
    private suspend fun World.aliceOptedIn() {
        operator()
        val ah = member("alice")
        val settings = ah.recoverySettings(ah.session(origin)!!)
        // The offer can come a moment after the registration under load: wait for it, a bounded number of tries.
        var offer = settings.operatorOffer()
        for (i in 0 until 20) {
            if (offer != null) break
            delay(250)
            offer = settings.operatorOffer()
        }
        assertIs<Reauthed.Done<*>>(settings.setPosture(RecoveryChoiceKind.OPERATOR, assertNotNull(offer, "the operator's offer"), understood = true, password = Steps.PASSWORD.toCharArray()))
    }

    /** Someone asks the operator in Alice's name from a fresh install [tag], and proves the inbox: the requester's wait. */
    private suspend fun World.requested(tag: String, seen: Int): Pair<Host, AssistedStep.Waiting> {
        val x = device(tag)
        val target = assertIs<AssistedStep.ConfirmTarget>(x.assisted.start("alice@example.org", origin))
        val requested = assertIs<AssistedStep.Requested>(x.assisted.request(target))
        val code = Steps.awaitCode(server, "alice@example.org", "recovery_request_code", seen = seen)
        return x to assertIs<AssistedStep.Waiting>(x.assisted.verifyCode(requested, code))
    }

    private suspend fun IphoneWalk.alert(): AccountPrompt.RecoveryRequest? =
        onMain { api.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.singleOrNull() }

    /** The iPhone's sync, and the alert it raises (the list is read after the sync, in the vault's own scope). */
    private suspend fun IphoneWalk.raisedAtSync(): AccountPrompt.RecoveryRequest {
        assertEquals(ActionResult.Ok, sync())
        for (i in 0 until 200) {
            if (alert() != null) break
            delay(50)
        }
        draw()
        return assertNotNull(alert(), "raised at the next sync: list reads ${world.proxy.requests(WireRoute.ACCOUNT_RECOVERY_REQUESTS, tag, 0).size}")
    }

    /**
     * The alert raised at the iPhone's sync; "This was me" through the model: nothing is sent (no veto in the
     * recording), the requester still waits, and the alert goes and is not raised again for that request at the next
     * sync, as the engine's KDoc of the call says.
     */
    @Test fun thisWasMeOnTheIphoneSendsNothingAndTheAlertGoesForThatRequest() = recoveryWorld {
        aliceOptedIn()
        IphoneWalk(this, "iphone").use { p ->
            p.signIn("alice@example.org")
            assertNull(p.alert(), "no request yet")
            val (x, waiting) = requested("x", seen = 0)
            val alert = p.raisedAtSync()
            val mark = proxy.mark()
            p.step { recovery.recoveryRequestWasMe(alert) }
            assertEquals(emptyList(), proxy.requests(WireRoute.RECOVERY_REQUEST_VETO, "iphone", mark), "nothing is sent")
            assertNull(p.alert(), "the alert goes")
            assertEquals(ActionResult.Ok, p.sync())
            delay(500)
            p.draw()
            assertNull(p.alert(), "and is not raised again for that request")
            assertEquals(emptyList(), proxy.requests(WireRoute.RECOVERY_REQUEST_VETO, "iphone", mark), "still nothing is sent")
            assertIs<AssistedStep.Waiting>(x.assisted.poll(waiting), "the requester's poll still waits")
            assertNull(p.m.wentWrong.value)
            assertNull(p.onMain { p.m.saidOn(p.api.snapshot) }, "nothing is said")
            p.crashes.none()
        }
    }

    /**
     * A request's alert raised at the iPhone's sync, cancelled through the model: one veto is sent, the alert goes, and
     * the requester's poll stops as cancelled.
     */
    @Test fun aRequestCancelledOnTheIphoneSendsOneVetoAndStopsTheRequester() = recoveryWorld {
        aliceOptedIn()
        IphoneWalk(this, "iphone").use { p ->
            p.signIn("alice@example.org")
            val (x, waiting) = requested("x", seen = 0)
            val alert = p.raisedAtSync()
            val row = alert.requests.single()
            val mark = proxy.mark()
            assertEquals(PlainResult.DONE, p.intent { recovery.cancelRecoveryRequest(row) }, "the server's answers: ${proxy.tail()}")
            assertEquals(1, proxy.requests(WireRoute.RECOVERY_REQUEST_VETO, "iphone", mark).size, "one veto")
            assertNull(p.alert(), "the alert goes")
            val after = x.assisted.poll(waiting)
            assertEquals(RecoveryRequestState.VETOED, assertIs<AssistedStep.Stopped>(after, "$after").reason)
            assertNull(p.m.wentWrong.value)
            assertNull(p.onMain { p.m.saidOn(p.api.snapshot) }, "nothing is said")
            p.crashes.none()
        }
    }
}
