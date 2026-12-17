package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.Recording
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.held
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.kitSecret
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.opened
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.real
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.rotation
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.serverTakesTheSentKit
import io.silencelen.andvari.core.app.engine.NewKitKeptBed.userId
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.KitBeforeSend
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.RecoveryKit
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A new recovery kit whose request the server answered with a 5xx that carries its error envelope, after it took the kit:
 * the answer does not say whether the change landed, so it is a lost answer (rule 4 of the new-kit tests, as ruled for a
 * 5xx with an envelope). The rotation keeps the new kit and says it may have changed; the Settings road shows it. The bed
 * and the seam are the new-kit tests' own ([NewKitKeptBed], [NewKitKeptSeam]).
 */
class NewKitKeptServerErrorTest {

    /** The server's 5xx, with its error envelope. */
    private fun serverError(): WireResult<String> = WireResult.Refused(503, WireError("unavailable", "m"))

    @Test fun aServerErrorAfterTheServerTookTheKitKeepsTheNewSecretAndSaysItMayHaveChanged() = runBlocking<Unit> {
        val e = opened()
        val rec = Recording(real)
        val rotation = e.rotation(rec)
        var before: KitBeforeSend? = null
        e.serverTakesTheSentKit { serverError() }
        rec.watching = true
        val r = try {
            rotation.rotateKit(STRONG.toCharArray(), beforeSend = { before = it })
        } finally {
            rec.watching = false
            e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
            e.server.during.remove(WireRoute.RECOVERY_SELF_SETUP)
        }
        val secret = rec.kitSecret(e.held().memberRecovery.recoveryWrappedUvk, e.userId())
        val groups = assertNotNull(NewKitKeptSeam.handedGroups(r, before), "the server took the new kit, so its secret is handed over; got $r")
        assertEquals(RecoveryKit.groups(secret.at), groups, "the groups handed over are the kit the server holds")
        assertTrue(NewKitKeptSeam.saysMayHaveChanged(r), "a 5xx says the kit may have changed; got $r")
        assertFalse(r is Reauthed.Refused, "never a refusal; got $r")
        NewKitKeptSeam.doneWith(r)
    }

    @Test fun aServerErrorAfterTheServerTookTheKitShowsTheNewKit() = runBlocking<Unit> {
        val rec = Recording(real)
        val e = opened(rec)
        e.serverTakesTheSentKit { serverError() }
        rec.drawn.clear()
        rec.watching = true
        val r = try {
            e.app.recovery.makeKit(STRONG)
        } finally {
            rec.watching = false
            e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
            e.server.during.remove(WireRoute.RECOVERY_SELF_SETUP)
        }
        val secret = rec.kitSecret(e.held().memberRecovery.recoveryWrappedUvk, e.userId())
        val groups = assertNotNull(NewKitKeptSeam.shownGroups(e.app),
            "the server took the new kit, so the person is shown it to save; got $r with the kit screen at ${e.app.snapshot.account?.kit?.step}")
        assertEquals(RecoveryKit.groups(secret.at), groups, "the groups shown are the kit the server holds")
        assertTrue(r in NewKitKeptSeam.MAY_HAVE_CHANGED_RESULTS, "the kit may have changed: $r")
        assertFalse(r == RecoveryChangeResult.UNREACHABLE || r == RecoveryChangeResult.FAILED, "never told as nothing changed: $r")
    }
}
