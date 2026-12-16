package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.engine.A359NotConfirmedSeam.notConfirmed
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.InstanceKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The choice on the not-confirmed screen. "Only me" (Android and desktop) and Turn off (iPhone's one control) are the
 * ONE private-posture write: a single `PUT /account/recovery` with posture `private`, behind the master password, which
 * deletes the escrow and writes the record in one transaction; the screen says Only me only once it has succeeded. A
 * refused, unanswered or `409 stale_state` answer keeps "not confirmed" and the choice, reads the account state again,
 * sends nothing more by itself and leaves the escrow as it was. On a private card with a recovery key the operator
 * answer seals and writes the record in its own request; a public card offers Only me only.
 */
class A359NotConfirmedChoiceTest {
    private class Road(val name: String, val send: suspend (EngineAppApi, RecoveryScreen, String) -> RecoveryChangeResult)

    private val roads = listOf(
        Road("Only me") { b, screen, pw -> A359NotConfirmedSeam.chooseOnlyMe(b.recovery, screen, pw) },
        Road("Turn off (the iPhone's control)") { b, screen, pw -> b.recovery.turnOffOperatorRecovery(screen, pw) },
    )

    private class Setup(val r: A359Rig, val a: EngineAppApi, val b: EngineAppApi)

    /** Device B on an account whose state holds no recovery record while the server holds an escrow. */
    private suspend fun notConfirmedOn(kind: InstanceKind = InstanceKind.PRIVATE): Setup {
        val r = A359Rig(kind)
        val a = r.signUp()
        r.serveRecovery(a, null)
        r.escrowHeld(true)
        val b = r.signIn()
        assertEquals(notConfirmed(), r.open(b).whoCanRecover)
        return Setup(r, a, b)
    }

    // ---- rule 3: the one private write, and Only me only after it succeeded ----

    @Test fun onlyMeAndTurnOffSendExactlyOnePrivateWriteAndSayOnlyMeOnlyAfterItSucceeded() = runBlocking<Unit> {
        for (kind in listOf(InstanceKind.PRIVATE, InstanceKind.PUBLIC)) for (road in roads) {
            val why = "${road.name}, $kind card"
            val st = notConfirmedOn(kind)
            val r = st.r
            val b = st.b

            // The master password is proven on this device first: a wrong one sends nothing at all.
            var from = r.front.log.size
            assertEquals(RecoveryChangeResult.WRONG_PASSWORD, road.send(b, r.screen(b), r.wrong), why)
            assertEquals(emptyList(), r.routes(from), "$why: a wrong password sends no request")
            assertEquals(notConfirmed(), r.screen(b).whoCanRecover, why)

            val during = ArrayList<WhoCanRecover?>()
            r.front.onSend = { if (it == WireRoute.ACCOUNT_RECOVERY_PUT) during += b.snapshot.account?.recovery?.whoCanRecover }
            from = r.front.log.size
            assertEquals(RecoveryChangeResult.DONE, road.send(b, r.screen(b), r.strong), "$why: never STALE from the not-confirmed screen")
            r.front.onSend = {}

            val put = r.recoveryPuts(from).single()
            assertEquals("private", put.posture, why)
            assertNull(put.escrow, "$why: no escrow goes with Only me")
            assertEquals(listOf(WireRoute.ACCOUNT_RECOVERY_PUT), r.recoveryWrites(from), "$why: nothing else that touches recovery")
            assertEquals(listOf<WhoCanRecover?>(notConfirmed()), during, "$why: still not confirmed while the write is on its way")
            assertEquals(WhoCanRecover.ONLY_ME, r.screen(b).whoCanRecover, "$why: Only me once it succeeded")
            assertEquals("private", r.account().posture, why)
            assertNull(r.account().escrowFp, "$why: the server's escrow is gone")
            assertEquals(WhoCanRecover.ONLY_ME, r.open(b).whoCanRecover, "$why: the record now proves it")
        }
    }

    // ---- rule 4: a failure keeps the state and the choice, re-reads, and retries nothing ----

    @Test fun aRefusedUnansweredOrStaleWriteKeepsNotConfirmedRereadsAndRetriesNothing() = runBlocking<Unit> {
        for (road in roads) {
            val st = notConfirmedOn()
            val r = st.r
            val b = st.b
            for ((name, answer) in A359Rig.FAILURES) {
                val why = "${road.name}, $name"
                r.front.answer = { if (it == WireRoute.ACCOUNT_RECOVERY_PUT) answer else null }
                val from = r.front.log.size
                assertNotEquals(RecoveryChangeResult.DONE, road.send(b, r.screen(b), r.strong), why)
                r.front.answer = { null }

                val sent = r.routes(from)
                assertEquals(1, sent.count { it == WireRoute.ACCOUNT_RECOVERY_PUT }, "$why: sent once, never again by itself: $sent")
                assertEquals(listOf(WireRoute.ACCOUNT_RECOVERY_PUT), r.recoveryWrites(from), "$why: no other write")
                assertTrue(WireRoute.ACCOUNT_STATE_GET in sent.subList(sent.lastIndexOf(WireRoute.ACCOUNT_RECOVERY_PUT) + 1, sent.size),
                    "$why: the account state is read again after the answer: $sent")
                val screen = r.screen(b)
                assertEquals(notConfirmed(), screen.whoCanRecover, "$why: still not confirmed")
                assertNotNull(screen.question, "$why: the choice is still offered")
                assertEquals("operator", r.account().posture, "$why: the escrow is left as it was")
                assertEquals(r.fp, r.account().escrowFp, "$why: the escrow is left as it was")
                val after = r.front.log.size
                assertNotNull(b.snapshot.account?.recovery)
                assertEquals(after, r.front.log.size, "$why: nothing more is sent once it answered")
            }
            // A lock and an unlock afterwards write nothing by themselves either.
            val from = r.front.log.size
            b.lock()
            assertEquals(VaultUnlockResult.DONE, b.unlock(assertNotNull(b.snapshot.locked), r.strong))
            assertEquals(notConfirmed(), r.open(b).whoCanRecover, road.name)
            assertEquals(emptyList(), r.recoveryWrites(from), "${road.name}: nothing written by itself after the failures")
            // The person asks again, and this time it goes through.
            assertEquals(RecoveryChangeResult.DONE, road.send(b, r.screen(b), r.strong), road.name)
            assertEquals(WhoCanRecover.ONLY_ME, r.screen(b).whoCanRecover, road.name)
        }
    }

    /** The write landed at the server but no answer came: the read made again finds the record it wrote. */
    @Test fun anUnansweredWriteThatLandedIsFoundByTheReadMadeAgain() = runBlocking<Unit> {
        for (road in roads) {
            val st = notConfirmedOn()
            val r = st.r
            val b = st.b
            r.front.landFirst = true
            r.front.answer = { if (it == WireRoute.ACCOUNT_RECOVERY_PUT) WireResult.NoAnswer(NoAnswerKind.TIMEOUT) else null }
            val from = r.front.log.size
            assertNotEquals(RecoveryChangeResult.DONE, road.send(b, r.screen(b), r.strong), road.name)
            r.front.answer = { null }
            r.front.landFirst = false
            assertEquals(1, r.routes(from).count { it == WireRoute.ACCOUNT_RECOVERY_PUT }, "${road.name}: sent once")
            assertEquals("private", r.account().posture, road.name)
            assertEquals(WhoCanRecover.ONLY_ME, r.screen(b).whoCanRecover, "${road.name}: the record read again proves it")
        }
    }

    /** A `409 stale_state` because another device recorded operator meanwhile: read again, the record now in force is shown, nothing more is sent. */
    @Test fun aStaleWriteShowsTheRecordNowInForceAndSendsNothingMore() = runBlocking<Unit> {
        for (road in roads) {
            val st = notConfirmedOn()
            val r = st.r
            val b = st.b
            r.front.answer = {
                if (it == WireRoute.ACCOUNT_RECOVERY_PUT) {
                    r.serveRecovery(st.a, "{\"posture\":\"operator\",\"fp\":\"${r.fp}\",\"at\":${r.s.now}}", had = 0)
                    WireResult.Refused(409, WireError(WireErrors.STALE_STATE, "m"))
                } else null
            }
            val from = r.front.log.size
            assertNotEquals(RecoveryChangeResult.DONE, road.send(b, r.screen(b), r.strong), road.name)
            r.front.answer = { null }
            assertEquals(listOf(WireRoute.ACCOUNT_RECOVERY_PUT), r.recoveryWrites(from), "${road.name}: not sent again over the record found")
            assertEquals(WhoCanRecover.ME_OR_OPERATOR, r.screen(b).whoCanRecover, "${road.name}: the record now in force")
            assertEquals("operator", r.account().posture, road.name)
        }
    }

    // ---- rule 5: the operator answer on a private card; none on a public card ----

    @Test fun theOperatorAnswerSealsAndWritesTheRecordInItsOwnRequest() = runBlocking<Unit> {
        val st = notConfirmedOn()
        val r = st.r
        val b = st.b
        b.recovery.reviewOperatorRecovery(r.screen(b))
        val warning = assertNotNull(r.screen(b).warning, "the operator answer, behind its warning")
        val from = r.front.log.size
        assertEquals(RecoveryChangeResult.DONE, b.recovery.turnOnOperatorRecovery(warning, true, r.strong))
        val put = r.recoveryPuts(from).single()
        assertEquals("operator", put.posture)
        assertEquals(r.fp, assertNotNull(put.escrow).fingerprint, "sealed to the card's key")
        assertEquals(listOf(WireRoute.ACCOUNT_RECOVERY_PUT), r.recoveryWrites(from))
        assertEquals(WhoCanRecover.ME_OR_OPERATOR, r.screen(b).whoCanRecover)
        assertEquals("operator", r.account().posture)
        assertEquals(r.fp, r.account().escrowFp)
    }

    @Test fun aPublicCardOffersNoOperatorAnswer() = runBlocking<Unit> {
        val st = notConfirmedOn(InstanceKind.PUBLIC)
        val r = st.r
        val b = st.b
        val screen = r.screen(b)
        assertNull(screen.question, "Only me is the one answer on a public card")
        val from = r.front.log.size
        b.recovery.reviewOperatorRecovery(screen)
        assertNull(r.screen(b).warning, "no operator warning")
        assertEquals(notConfirmed(), r.screen(b).whoCanRecover)
        assertEquals(emptyList(), r.routes(from), "nothing sent")
    }
}
