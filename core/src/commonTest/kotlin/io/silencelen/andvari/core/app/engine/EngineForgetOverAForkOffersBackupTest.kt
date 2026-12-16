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
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget this server" over a copy whose server changed its identity (a fork: the copy stops for good and sends nothing),
 * with changes made here that never reached the server: the check asks with their count and, while the vault is open,
 * offers the backup file first, under its own line; the file holds those changes. The offer is a choice: without the
 * file the yes still forgets, and without a yes nothing is deleted. With nothing waiting nothing is asked or offered.
 */
class EngineForgetOverAForkOffersBackupTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    /** The server's card chain forks: the origin's pin is marked forked, and the open copy stops with no jump. */
    private suspend fun Env.fork() {
        val pins = PinStore(state)
        val (origin, _) = account()
        assertTrue(pins.markForked(assertNotNull(pins.get(origin))), "the fork is recorded")
        assertNotNull(app.content).refresh()
        assertTrue(assertNotNull(app.content).state.serverStopped, "the copy is stopped at the fork")
        assertFalse(assertNotNull(app.vault).items.stoppedAtJump, "not a jump of the counter")
    }

    /** Open and kept at rest, "Shop" and "Mail" saved while the server did not answer; then the chain forks. */
    private suspend fun forkWithTwoWaiting(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Shop"), null))
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Mail"), null))
        e.server.down = false
        e.fork()
        assertEquals(2, assertNotNull(e.app.vault).queued().pending.size, "both saves still wait")
        return e
    }

    private fun Env.check() = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance)))

    @Test fun aForkWithTwoUnsentChangesAsksWithTheCountAndOffersTheBackup() = runBlocking<Unit> {
        val e = forkWithTwoWaiting()
        val check = e.check()
        assertFalse(check.restoredStop, "a fork is not a stop at a jump of the counter")
        assertTrue(check.needsConfirmation, "asked")
        assertEquals(2, check.unsentChanges)
        assertEquals(CopyKey.RESTORED_UNSENT_MANY, check.countLine?.key)
        assertEquals(listOf("2"), check.countLine?.values)
        assertEquals("FORGET_UNSENT_KEEP_BACKUP", check.restoredLine?.key?.name, "the line over the way to the backup file")
        assertTrue(check.backupOffered, "the way to the backup file")
    }

    @Test fun theBackupFileMadeAtTheForkHoldsTheTwoChanges() = runBlocking<Unit> {
        val e = forkWithTwoWaiting()
        assertTrue(e.check().backupOffered)
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        e.app.answerTheAskForSetup(RestoredStopRig.STRONG)
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        val names = Backup.open(crypto, passphrase, file.bytes).payload.items.map { it.doc.name }.sorted()
        assertEquals(listOf("Bank", "Mail", "Shop"), names, "the item synced and both changes that never reached the server")
    }

    @Test fun withoutTheBackupTheYesStillForgetsAndNothingGoesWithoutIt() = runBlocking<Unit> {
        val e = forkWithTwoWaiting()
        val name = e.cacheName()
        val check = e.check()
        assertTrue(check.backupOffered)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)), "not at once")
        assertFalse(name in e.files.deleted, "the copy stays without a yes")
        assertEquals(2, assertNotNull(e.files.caches[name]).pending().size, "its changes still wait")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(check), "the offer never blocks the yes")
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertTrue(name in e.files.deleted, "the copy goes, its changes with it")
    }

    @Test fun aForkWithNothingWaitingAsksNothingAndOffersNothing() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.fork()
        val check = e.check()
        assertEquals(0, check.unsentChanges)
        assertFalse(check.needsConfirmation)
        assertNull(check.restoredLine)
        assertNull(check.countLine)
        assertFalse(check.backupOffered)
    }

    @Test fun lockedAtTheForkNoBackupLineAndNoBackupAreOffered() = runBlocking<Unit> {
        val e = forkWithTwoWaiting()
        e.app.lock()
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val check = e.check()
        assertTrue(check.needsConfirmation, "still asked")
        assertNotNull(check.countLine)
        assertNull(check.restoredLine, "the line goes only with the way to the file")
        assertFalse(check.backupOffered, "no file can be made while locked")
    }
}
