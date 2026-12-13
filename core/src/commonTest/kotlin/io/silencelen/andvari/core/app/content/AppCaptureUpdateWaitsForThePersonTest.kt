package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.AppSaveGateCoreSeam.AskingApp
import io.silencelen.andvari.core.app.content.FakeVaultContent.Companion.PERSONAL_VAULT_ID
import io.silencelen.andvari.core.client.autofill.AppFillGate.Verdict
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A login the phone's save sheet caught in an app replaces a saved password by itself only when the app is one the
 * fill gate fills without asking. A package name is unique only on one phone: anything installed under a real app's
 * package can type that app's user name and a password of its own, and one tap on the system's save sheet would replace
 * the saved password (and the change would sync). So a capture from an app the gate would ask about, that would replace
 * a saved login's password, waits as a step for the person: nothing is written, no history entry is added and no change
 * is queued until the person says yes; a no writes nothing; a step nobody answers is never applied by itself.
 *
 * Controls: a capture from an app the gate fills without asking still replaces by itself, as today; a new login from
 * any app (it replaces nothing) is still saved by itself, listed with its undo, as today.
 *
 * Every case runs on the fake content over the real queue rules (the same controller as the engine's), with the change
 * queue observed offline: a write the content makes waits there, so "no change queued" and "one change queued" can be
 * read. Passwords are short made-up words.
 */
class AppCaptureUpdateWaitsForThePersonTest {
    private val pkg = "com.example.bank"
    private val user = "me@example.com"
    private val old = "oldpw1"
    private val new = "newpw2"
    private val label = "Example Bank"

    /** Every verdict of the gate that is not its fill without asking. */
    private val asking = listOf(Verdict.CONFIRM, Verdict.CONFIRM_SIGNER_CHANGED)

    private class Bed(val c: FakeVaultContent, val queue: InMemorySaveQueue, val crypto: CryptoProvider, val login: String?)

    /** A vault with the app's login [name] (none with [seed] false), the key published, the clock a minute past the login's last change. */
    private fun bed(name: String = "Bank", seed: Boolean = true, offline: Boolean = true): Bed {
        val crypto = createCryptoProvider()
        val queue = InMemorySaveQueue()
        val c = FakeVaultContent(crypto, queue)
        val login = if (seed) c.seedLogin(PERSONAL_VAULT_ID, name, user, old, "androidapp://$pkg") else null
        assertEquals(ActionResult.Ok, runBlocking { c.readSaveQueue() }, "rig: the key the service seals to is published")
        c.nowMs += 60_000
        c.setOffline(offline)
        return Bed(c, queue, crypto, login)
    }

    private fun Bed.caught(verdict: Verdict, appLabel: String? = label, username: String = user) =
        assertEquals(SaveQueued.QUEUED, AppSaveGateCoreSeam.queueFromApp(queue, crypto, pkg, username, new, c.nowMs, AskingApp(verdict, appLabel)), "rig: queued")

    private fun read(c: VaultContent) = assertEquals(ActionResult.Ok, runBlocking { c.readSaveQueue() }, "the queue is read")

    /** The saved login is as it was: its password, no history entry, no change queued, nothing listed as saved by itself. */
    private fun assertUntouched(case: String, c: VaultContent, login: String) {
        assertEquals(old, c.revealSecret(login, SecretField.PASSWORD), "$case: the saved password was replaced by itself")
        assertEquals(emptyList(), c.passwordHistory(login), "$case: a history entry was added")
        val fake = c as? FakeVaultContent
        if (fake != null) assertEquals(emptySet(), fake.waitingChanges(PERSONAL_VAULT_ID), "$case: a change was queued")
        assertEquals(emptyList(), c.state.appliedSaves, "$case: listed as saved by itself")
    }

    /** The one listed capture, and the step it is: naming the app ([appLabel], its package) and the saved login. */
    private fun assertStep(case: String, c: VaultContent, appLabel: String?, loginName: String?): PendingSaveView {
        val listed = c.state.pendingSaves
        assertEquals(1, listed.size, "$case: the capture waits for the person, listed once: $listed")
        val view = listed.single()
        val step = assertNotNull(AppSaveGateCoreSeam.stepOf(view), "$case: the listed capture is not the update step")
        assertEquals(pkg, step.appPackage, "$case: the step names the app's package")
        assertEquals(appLabel, step.appLabel, "$case: the step names the app by its label")
        if (loginName != null && loginName.isNotEmpty()) {
            assertEquals(loginName, step.login, "$case: the step names the saved login")
        } else {
            assertTrue(step.login.contains(pkg), "$case: a login with no name is named by its address: ${step.login}")
        }
        return view
    }

    // ---- 1: from an app the gate would ask about, a capture that would replace a password waits ----

    @Test
    fun aCaptureFromAnAppTheGateWouldAskAboutNeverReplacesAPasswordByItself() {
        for (verdict in asking) for (offline in listOf(false, true)) {
            val case = "$verdict, offline $offline"
            val b = bed(offline = offline)
            b.caught(verdict)
            read(b.c)
            assertUntouched(case, b.c, b.login!!)
            assertStep(case, b.c, label, "Bank")
        }
    }

    @Test
    fun theStepNamesTheLoginByItsAddressWhenItHasNoNameAndTheAppByItsPackageWhenItsLabelIsUnknown() {
        val b = bed(name = "")
        b.caught(Verdict.CONFIRM, appLabel = null)
        read(b.c)
        assertUntouched("no name, no label", b.c, b.login!!)
        assertStep("no name, no label", b.c, null, "")
    }

    @Test
    fun theStepOutlivesALockAndANewOpeningAndIsStillNotAppliedByItself() {
        val b = bed()
        b.caught(Verdict.CONFIRM)
        read(b.c)
        assertUntouched("first read", b.c, b.login!!)
        // The next opening knows nothing of the first one's list in memory: what holds the capture back is the capture.
        b.c.close()
        val next = b.c.reopened()
        read(next)
        assertUntouched("next opening", next, b.login)
        assertStep("next opening", next, label, "Bank")
    }

    @Test
    fun anAppCaptureQueuedByAnEarlierVersionWithNoVerdictWaitsToo() {
        val b = bed()
        assertEquals(SaveQueued.QUEUED, AppSaveGateCoreSeam.queueAsAnEarlierVersionDid(b.queue, b.crypto, pkg, user, new, b.c.nowMs), "rig: queued")
        read(b.c)
        assertUntouched("earlier version's capture", b.c, b.login!!)
        assertStep("earlier version's capture", b.c, null, "Bank")
    }

    // ---- 3: the person's answer ----

    @Test
    fun thePersonsYesAppliesTheChangeOnce() {
        val b = bed()
        b.caught(Verdict.CONFIRM)
        read(b.c)
        assertUntouched("before the yes", b.c, b.login!!)
        val id = assertStep("before the yes", b.c, label, "Bank").id

        assertEquals(ActionResult.Ok, runBlocking { AppSaveGateCoreSeam.confirm(b.c, id) }, "the yes is taken")
        assertAppliedOnce("after the yes", b, b.c)

        // A second yes, another read of the queue and the next opening change nothing more.
        runBlocking { AppSaveGateCoreSeam.confirm(b.c, id) }
        assertAppliedOnce("after a second yes", b, b.c)
        read(b.c)
        assertAppliedOnce("after another read", b, b.c)
        b.c.close()
        val next = b.c.reopened()
        read(next)
        assertAppliedOnce("next opening", b, next)
    }

    private fun assertAppliedOnce(case: String, b: Bed, c: VaultContent) {
        val login = b.login!!
        assertEquals(new, c.revealSecret(login, SecretField.PASSWORD), "$case: the password is the one caught")
        assertEquals(1, c.passwordHistory(login).size, "$case: one history entry")
        assertEquals(old, c.previousPassword(login, 0), "$case: the old password is in the history")
        assertEquals(setOf(login), (c as FakeVaultContent).waitingChanges(PERSONAL_VAULT_ID), "$case: one change queued, for that login")
        assertEquals(emptyList(), c.state.pendingSaves, "$case: nothing waits any more")
        assertTrue(b.queue.map.isEmpty(), "$case: the capture left the queue")
    }

    @Test
    fun thePersonsNoWritesNothingAndLeavesNothingWaiting() {
        val b = bed()
        b.caught(Verdict.CONFIRM_SIGNER_CHANGED)
        read(b.c)
        assertUntouched("before the no", b.c, b.login!!)
        val id = assertStep("before the no", b.c, label, "Bank").id

        assertEquals(ActionResult.Ok, runBlocking { AppSaveGateCoreSeam.decline(b.c, id) }, "the no is taken")
        assertUntouched("after the no", b.c, b.login)
        assertEquals(emptyList(), b.c.state.pendingSaves, "after the no: nothing waits")
        assertTrue(b.queue.map.isEmpty(), "after the no: the capture left the queue")

        b.c.close()
        val next = b.c.reopened()
        read(next)
        assertUntouched("next opening", next, b.login)
        assertEquals(emptyList(), next.state.pendingSaves, "next opening: nothing waits")
    }

    @Test
    fun aStepNobodyAnswersIsNeverAppliedByItselfAndGoesUnappliedWithTheQueuesAge() {
        val b = bed()
        b.caught(Verdict.CONFIRM)
        read(b.c)
        assertUntouched("unanswered", b.c, b.login!!)
        assertStep("unanswered", b.c, label, "Bank")

        // Left alone through a lock: still waiting, still not applied.
        b.c.close()
        val next = b.c.reopened()
        read(next)
        assertUntouched("unanswered, next opening", next, b.login)
        assertStep("unanswered, next opening", next, label, "Bank")

        // At the queue's age limit it goes, as every caught login does, and nothing is written.
        next.nowMs += SaveQueue.MAX_AGE_MS
        read(next)
        assertUntouched("past the age limit", next, b.login)
        assertEquals(emptyList(), next.state.pendingSaves, "past the age limit: nothing waits")
        assertTrue(b.queue.map.isEmpty(), "past the age limit: the capture left the queue")
    }

    // ---- 4: control, the gate's fill without asking ----

    @Test
    fun aCaptureFromAnAppTheGateFillsWithoutAskingStillReplacesByItself() {
        val b = bed()
        b.caught(Verdict.SILENT)
        read(b.c)
        val login = b.login!!
        assertEquals(new, b.c.revealSecret(login, SecretField.PASSWORD), "replaced by itself, as today")
        assertEquals(old, b.c.previousPassword(login, 0), "the old password is in the history")
        assertEquals(setOf(login), b.c.waitingChanges(PERSONAL_VAULT_ID), "one change queued")
        val row = b.c.state.appliedSaves.single()
        assertEquals("Bank", row.replaced, "listed as saved by itself, with its undo")
        assertEquals(emptyList(), b.c.state.pendingSaves)
    }

    @Test
    fun aCaptureHeldBackForAnotherReasonIsNotTheUpdateStep() {
        // The gate fills this app without asking; the capture is held only because it is not newer than the login.
        val b = bed()
        b.c.nowMs -= 60_000
        b.caught(Verdict.SILENT)
        read(b.c)
        val view = b.c.state.pendingSaves.single()
        assertNull(AppSaveGateCoreSeam.stepOf(view), "a capture the gate does not hold back is never the update step")
    }

    // ---- 5: a new login replaces nothing, so it is saved by itself from any app ----

    @Test
    fun aNewLoginFromAnAppTheGateWouldAskAboutIsSavedByItselfAndReplacesNothing() {
        for (verdict in asking) {
            // Beside the app's existing login, under another user name.
            val b = bed(offline = false)
            val existing = b.login!!
            b.caught(verdict, username = "other@example.com")
            read(b.c)
            assertEquals(old, b.c.revealSecret(existing, SecretField.PASSWORD), "$verdict: the existing login keeps its password")
            assertEquals(emptyList(), b.c.passwordHistory(existing), "$verdict: the existing login gets no history entry")
            val row = b.c.state.appliedSaves.single()
            assertNull(row.replaced, "$verdict: saved as a new login")
            assertEquals(emptyList(), b.c.state.pendingSaves, "$verdict: nothing waits")
            assertEquals(ActionResult.Ok, runBlocking { b.c.undoAppliedSave(row.id) }, "$verdict: and it can be undone")

            // No login for the app at all.
            val e = bed(seed = false, offline = false)
            e.caught(verdict)
            read(e.c)
            val added = e.c.state.items.filter { it.name == pkg }
            assertEquals(1, added.size, "$verdict: a new login is saved by itself: ${e.c.state.items.map { it.name }}")
            assertEquals(new, e.c.revealSecret(added.single().itemId, SecretField.PASSWORD))
            assertNull(e.c.state.appliedSaves.single().replaced, "$verdict: listed as a new login, with its undo")
        }
    }
}
