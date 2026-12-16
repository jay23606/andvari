package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Can the person still reach a stopped copy where the server's rules forbid copies?
 * The stop comes first, no copy goes without its person, and the operator's rule waits for the sign-out. So with a
 * rule that forbids copies in force (kept as last read) and a copy marked stopped: a sign-in for its account and an
 * unlock of its kept session open the copy, stopped and read-only; a save made there is answered as on any stopped copy;
 * the sign-out asks about the backup file first, and the file holds the copy's items; after that sign-out and a new
 * sign-in under the rule, no copy is on the device.
 */
class EngineStoppedCopyUnderForbiddingRulesTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    private fun rules(e: Env, allowed: Boolean) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, allowed, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
    )

    /** A copy at rest with Bank, locked, marked stopped; the rules as last read [forbid] a copy or allow one, and the server serves the same. */
    private suspend fun stoppedLocked(forbid: Boolean = true): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.app.lock()
        e.writeMark()
        e.server.offlineCache = !forbid
        KeptPolicies(e.state).record(e.account().first, rules(e, allowed = !forbid), e.instance.now)
        e.server.seen.clear()
        return e
    }

    private fun Env.assertOpenStopped(name: String) {
        val v = assertNotNull(app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "the stopped copy itself is open, stopped")
        val c = assertNotNull(app.content)
        assertTrue(c.state.serverStopped, "read-only")
        assertEquals(listOf("Bank"), c.state.items.map { it.name }, "it reads as the copy holds it")
        assertEquals(3, assertNotNull(app.snapshot.account).restoredStop.size, "the stop's lines")
        assertNotNull(files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the copy keeps its mark")
        assertFalse(name in files.deleted, "nothing of it is deleted")
        assertEquals(false, app.policies.get(account().first)?.offlineCacheAllowed, "the rule that forbids copies is in force")
    }

    @Test fun aSignInForTheAccountOpensTheStoppedCopyUnderTheRule() = runBlocking<Unit> {
        val first = stoppedLocked()
        val name = first.cacheName()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        e.app.policyWipe.running?.join()
        e.assertOpenStopped(name)
    }

    @Test fun anUnlockOfTheKeptSessionOpensTheStoppedCopyUnderTheRule() = runBlocking<Unit> {
        val e = stoppedLocked()
        val name = e.cacheName()
        e.unlock()
        e.app.policyWipe.running?.join()
        e.assertOpenStopped(name)
    }

    /** A save made on the stopped copy under the rule is answered as on a stopped copy where the rules allow one, and changes nothing of the copy. */
    @Test fun aSaveThereIsAnsweredAsOnAnyStoppedCopy() = runBlocking<Unit> {
        val twin = stoppedLocked(forbid = false)
        twin.unlock()
        val twinResult = assertNotNull(twin.app.content).saveLogin(null, login("Shop"), null)

        val e = stoppedLocked()
        e.unlock()
        e.app.policyWipe.running?.join()
        val before = e.server.seen.size
        val result = assertNotNull(e.app.content).saveLogin(null, login("Shop"), null)
        assertEquals(twinResult, result, "answered as on any stopped copy")
        assertFalse(WireRoute.PUSH in e.server.seen.drop(before), "nothing is sent")
        e.assertOpenStopped(e.cacheName())
    }

    /** The sign-out asks about the backup file first, and the file holds the copy's items. */
    @Test fun theSignOutAsksAboutTheBackupFileAndTheFileHoldsTheCopy() = runBlocking<Unit> {
        val e = stoppedLocked()
        e.unlock()
        e.app.policyWipe.running?.join()
        val check = assertNotNull(e.app.signOutCheck())
        assertTrue(check.restoredStop, "the stop is said")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key, "the question about the backup file comes first")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "a sign-out not answered ends nothing")
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        e.app.answerTheAskForSetup(RestoredStopRig.STRONG)
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        val opened = Backup.open(crypto, passphrase, file.bytes)
        assertEquals(listOf("Bank"), opened.payload.items.map { it.doc.name }, "the file holds the copy's items")
    }

    /** After the answered sign-out and a new sign-in under the rule, no copy is on the device. */
    @Test fun afterTheSignOutAndANewSignInUnderTheRuleNoCopyIsOnTheDevice() = runBlocking<Unit> {
        val e = stoppedLocked()
        val name = e.cacheName()
        e.unlock()
        e.app.policyWipe.running?.join()
        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertNull(e.files.caches[name], "the copy goes with its person")
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        e.app.policyWipe.running?.join()
        val v = assertNotNull(e.app.vault)
        assertFalse(v.keptAtRest || v.items.stoppedAtJump, "in memory, not stopped")
        assertTrue(e.files.caches.isEmpty(), "no copy on the device: ${e.files.caches.keys}")
    }
}
