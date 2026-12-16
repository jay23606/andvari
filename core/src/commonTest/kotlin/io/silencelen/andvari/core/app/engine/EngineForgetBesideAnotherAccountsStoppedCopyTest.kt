package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget this server" where another account's copy held at that server is stopped and this account's own copy is not:
 * the forgetting deletes this account's changes that never reached the server too, so while its vault is open the backup
 * file is offered first, under the line that points at it, and the file holds those changes. The other account's stopped
 * copy cannot be opened here, so nothing is offered for it. Locked, nothing is offered; where this account's own copy is
 * the stopped one, the question is the one it was.
 */
class EngineForgetBesideAnotherAccountsStoppedCopyTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"
    private val other = "11111111-2222-4333-8444-555555555555"

    /** Another account's copy held at this server, stopped at a jump of the server's counter by its mark; its file's name. */
    private fun Env.otherStopped(): String {
        val (origin, _) = account()
        app.noteHeld(origin, other)
        val name = EngineVault.cacheName(app, origin, other)
        ItemStore(files.open(name, other)).setRestoredStop(0, RestoredStopRig.JUMP)
        return name
    }

    /** "Shop" and "Mail" saved while the server did not answer: both wait in this account's open copy. */
    private suspend fun Env.twoWaiting() {
        server.down = true
        val c = assertNotNull(app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Shop"), null))
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Mail"), null))
        server.down = false
    }

    /** This account's copy open and not stopped, two changes waiting, beside another account's stopped copy. */
    private suspend fun openBesideOthersStop(): Pair<Env, String> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.twoWaiting()
        val name = e.otherStopped()
        assertEquals(2, assertNotNull(e.app.vault).queued().pending.size, "both saves still wait")
        assertFalse(assertNotNull(e.app.vault).items.stoppedAtJump, "this account's copy is not stopped")
        return e to name
    }

    private fun Env.check() = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance)))

    @Test fun openWithTwoUnsentBesideAnotherAccountsStoppedCopyOffersTheBackupUnderItsLine() = runBlocking<Unit> {
        val (e, _) = openBesideOthersStop()
        val check = e.check()
        assertTrue(check.restoredStop, "the other account's copy is stopped")
        assertTrue(check.needsConfirmation, "asked")
        assertNull(check.unsentChanges, "the other account's copy cannot be counted here")
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, check.countLine?.key)
        assertEquals(CopyKey.FORGET_UNSENT_KEEP_BACKUP, check.restoredLine?.key, "the line over the way to the backup file")
        assertTrue(check.backupOffered, "this account's vault is open: the way to the backup file")
    }

    @Test fun theBackupFileMadeThereHoldsThisAccountsTwoChanges() = runBlocking<Unit> {
        val (e, _) = openBesideOthersStop()
        assertTrue(e.check().backupOffered)
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        e.app.answerTheAskForSetup(RestoredStopRig.STRONG)
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        val names = Backup.open(crypto, passphrase, file.bytes).payload.items.map { it.doc.name }.sorted()
        assertEquals(listOf("Bank", "Mail", "Shop"), names, "the item synced and both changes that never reached the server")
    }

    @Test fun withoutTheBackupTheYesStillForgetsBothCopies() = runBlocking<Unit> {
        val (e, otherName) = openBesideOthersStop()
        val name = e.cacheName()
        val check = e.check()
        assertTrue(check.backupOffered)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)), "not at once")
        assertFalse(name in e.files.deleted, "this account's copy stays without a yes")
        assertFalse(otherName in e.files.deleted, "and the other account's")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(check), "the offer never blocks the yes")
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertTrue(name in e.files.deleted, "this account's copy goes, its changes with it")
        assertTrue(otherName in e.files.deleted, "the other account's stopped copy goes")
    }

    @Test fun lockedBesideAnotherAccountsStoppedCopyNothingIsOfferedAndTheLineStays() = runBlocking<Unit> {
        val (e, _) = openBesideOthersStop()
        e.app.lock()
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val check = e.check()
        assertTrue(check.restoredStop)
        assertTrue(check.needsConfirmation, "still asked")
        assertNull(check.unsentChanges)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, check.restoredLine?.key, "the stop's own line, as before")
        assertFalse(check.backupOffered, "no file can be made while locked")
    }

    @Test fun thisAccountsOwnStopBesideAnotherAccountsStopKeepsItsQuestion() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.twoWaiting()
        e.app.lock()
        e.writeMark()
        e.unlock()
        e.otherStopped()
        assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "this account's copy is stopped")
        val open = e.check()
        assertTrue(open.restoredStop)
        assertNull(open.unsentChanges)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, open.restoredLine?.key)
        assertTrue(open.backupOffered, "open: the stopped vault's backup file")
        e.app.lock()
        val locked = e.check()
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, locked.restoredLine?.key)
        assertFalse(locked.backupOffered)
    }
}
