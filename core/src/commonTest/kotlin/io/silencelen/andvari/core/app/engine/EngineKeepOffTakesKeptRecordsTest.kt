package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * "Keep me signed in" turned off over a copy stopped at a jump of the server's change counter:
 * what waits there is deleted as at a sign-out, the account's kept records with it, and the question counts what
 * goes as the sign-out's check counts it. Nothing of what was counted as going reaches the server afterwards.
 */
class EngineKeepOffTakesKeptRecordsTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    private fun env(): Env = RestoredStopRig.env(crypto, desktop = true).also { it.server.fileMaxBytes = 1_000_000 }

    private val Env.desktop: EngineDesktopAppApi get() = assertIs<EngineDesktopAppApi>(app)

    private suspend fun Env.backupNames(): List<String> {
        val c = assertNotNull(app.content)
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        app.answerTheAskForSetup(RestoredStopRig.STRONG)
        c.setExportAttachments(true)
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        return Backup.open(crypto, passphrase, file.bytes).payload.items.map { it.doc.name }.sorted()
    }

    /** A new login whose file's upload gets no answer: kept to finish. */
    private suspend fun Env.saveKept(name: String) {
        val c = assertNotNull(app.content)
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("$name.bin", ByteArray(16) { (it * 3).toByte() }))
        assertIs<ActionResult.Failed>(c.saveLogin(null, login(name), null))
        assertEquals(1, c.keptSavesWaiting(), "kept to finish")
    }

    /** The copy at rest locked, stopped by its mark, and opened again: stopped. */
    private suspend fun Env.stopAndOpen() {
        app.lock()
        writeMark()
        unlock()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "stopped")
    }

    private fun Env.names(): List<String> = assertNotNull(app.content).state.items.map { it.name }.sorted()

    private fun Env.movesRecord() = account().let { (o, u) -> records.record(ItemCacheNames.keptPrefix(crypto, o, u) + ContentStores.MOVES) }

    private fun Env.moveEverythingKey(): String = account().let { (o, u) -> "${EngineSharedVaults.MOVE_PREFIX}$o|$u|AAAAAAAAAAAAAAAAAAAAAA" }

    private fun Env.signedChangeKey(): String = StoredVaultLogs.recordKey(account().second, "AAAAAAAAAAAAAAAAAAAAAA", "pending")

    private fun Env.pushes(): Int = server.seen.count { it == WireRoute.PUSH }

    /** The consent goes off as the platform turns it off after the answer, and a sync runs. */
    private suspend fun Env.consentOffAndSync() {
        consent.on = false
        app.atRestConsentChanged()
        assertNotNull(app.content).syncQuietly()
    }

    /**
     * A save kept to finish over a stopped copy: counted by the question, in the backup file, and after the confirmation
     * never sent, though the server takes files again; a lock and an unlock leave the same.
     */
    @Test fun theSaveKeptToFinishThatTheQuestionCountedNeverReachesTheServer() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.saveKept("Doc")
        e.stopAndOpen()
        val ask = assertNotNull(e.desktop.keepOffCheck())
        val backup = e.backupNames()
        assertSame(ask, e.desktop.keepOffCheck(), "the question still holds after the backup")
        val before = "count=${ask.unsentChanges} kept=${e.app.content?.keptSavesWaiting()} server=${e.server.items.size} backup=$backup"
        e.server.filesAnswer = true
        val r = e.desktop.keepOffConfirmed(ask)
        e.consentOffAndSync()
        val after = "r=$r server=${e.server.items.size} kept=${e.app.content?.keptSavesWaiting()} items=${e.names()}"
        e.app.lock()
        e.unlock()
        assertNotNull(e.app.content).syncQuietly()
        val again = "server=${e.server.items.size} kept=${e.app.content?.keptSavesWaiting()} items=${e.names()}"
        assertEquals(
            "count=1 kept=1 server=1 backup=[Bank, Doc] | r=DONE server=1 kept=0 items=[Bank] | server=1 kept=0 items=[Bank]",
            "$before | $after | $again",
        )
    }

    /** The question's count is the sign-out's count of the same state. */
    @Test fun theQuestionCountsWhatTheSignOutsCheckCounts() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.saveKept("Doc")
        e.stopAndOpen()
        val keepOff = assertNotNull(e.desktop.keepOffCheck())
        val signOut = assertNotNull(e.app.signOutCheck())
        assertEquals("1 1", "${keepOff.unsentChanges} ${signOut.unsentChanges}")
    }

    /**
     * A move kept to finish and an unfinished "Move everything" over a stopped copy go with it, before the vault is
     * composed again: nothing of them is there to be sent. A signed change to a shared vault, kept by the account's id,
     * stays, as a sign-out leaves it.
     */
    @Test fun aWaitingMoveGoesWithTheCopyAndNothingOfItIsSent() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.stopAndOpen()
        assertTrue(e.movesRecord().write("a move kept to finish".encodeToByteArray()))
        e.state.set(e.moveEverythingKey(), "{}")
        e.state.set(e.signedChangeKey(), "a signed change")
        val ask = assertNotNull(e.desktop.keepOffCheck())
        e.server.filesAnswer = true
        val pushed = e.pushes()
        val r = e.desktop.keepOffConfirmed(ask)
        e.consentOffAndSync()
        e.app.lock()
        e.unlock()
        assertNotNull(e.app.content).syncQuietly()
        assertEquals(
            "r=DONE moves=null moving=0 moveEverything=null signed=a signed change pushed=0 items=[Bank]",
            "r=$r moves=${e.movesRecord().read()?.decodeToString()} moving=${e.app.content?.movesWaiting()} " +
                "moveEverything=${e.state.get(e.moveEverythingKey())} signed=${e.state.get(e.signedChangeKey())} " +
                "pushed=${e.pushes() - pushed} items=${e.names()}",
        )
    }

    /**
     * The question answered on the lock screen: the save kept to finish goes with the copy and is not sent at the next
     * unlock. The logins the extensions caught wait outside the copy; the person stays signed in, so they stay, with their
     * key.
     */
    @Test fun aKeepOffAnsweredWhileLockedTakesTheKeptSaveAndLeavesTheCaughtLogins() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.saveKept("Doc")
        e.stopAndOpen()
        e.app.lock()
        val ask = assertNotNull(e.desktop.keepOffCheck(), "asked on the lock screen")
        e.queue.key = byteArrayOf(7)
        assertTrue(e.queue.add("caught", byteArrayOf(1, 2, 3)))
        e.server.filesAnswer = true
        val r = e.desktop.keepOffConfirmed(ask)
        val a = "locked=${ask.locked} count=${ask.unsentChanges} r=$r caught=${"caught" in e.queue.map} key=${e.queue.key?.toList()} file=${e.cache() != null}"
        e.consent.on = false
        e.app.atRestConsentChanged()
        e.unlock()
        assertNotNull(e.app.content).syncQuietly()
        val b = "server=${e.server.items.size} kept=${e.app.content?.keptSavesWaiting()} items=${e.names()}"
        assertEquals("locked=true count=null r=DONE caught=true key=[7] file=false | server=1 kept=0 items=[Bank]", "$a | $b")
    }

    /** The twin: over a copy that is not stopped, nothing is asked, nothing is dropped, and the kept save is finished. */
    @Test fun overACopyNotStoppedEverythingIsCarriedAsBefore() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.saveKept("Doc")
        e.state.set(e.moveEverythingKey(), "{}")
        assertNull(e.desktop.keepOffCheck(), "nothing is asked")
        e.server.filesAnswer = true
        e.consentOffAndSync()
        assertEquals(
            "server=2 kept=0 items=[Bank, Doc] moveEverything={}",
            "server=${e.server.items.size} kept=${e.app.content?.keptSavesWaiting()} items=${e.names()} moveEverything=${e.state.get(e.moveEverythingKey())}",
        )
    }

    /**
     * FAILED: the copy's file cannot be deleted. The kept records went before the deletion was tried; the copy stays at
     * rest with its mark. Nothing is sent then, nor after a lock and an unlock, and the next question counts what the
     * copy still holds.
     */
    @Test fun aKeepOffThatCannotDeleteTheCopySendsNothing() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.saveKept("Doc")
        e.stopAndOpen()
        val ask = assertNotNull(e.desktop.keepOffCheck())
        e.server.filesAnswer = true
        e.files.failDelete = true
        val r = e.desktop.keepOffConfirmed(ask)
        assertNotNull(e.app.content).syncQuietly()
        val a = "r=$r atRest=${e.app.vault?.keptAtRest} mark=${e.mark() != null} server=${e.server.items.size} kept=${e.app.content?.keptSavesWaiting()} askAgain=${e.desktop.keepOffCheck() != null}"
        e.app.lock()
        val locked = e.desktop.keepOffCheck()
        e.unlock()
        assertNotNull(e.app.content).syncQuietly()
        val next = e.desktop.keepOffCheck()
        val b = "lockedCount=${locked?.unsentChanges} asked=${locked != null} atRest=${e.app.vault?.keptAtRest} stopped=${e.app.vault?.items?.stoppedAtJump} " +
            "pending=${e.cache()?.pending()?.size} server=${e.server.items.size} kept=${e.app.content?.keptSavesWaiting()} nextCount=${next?.unsentChanges}"
        assertEquals(
            "r=FAILED atRest=false mark=true server=1 kept=0 askAgain=false | " +
                "lockedCount=null asked=false atRest=true stopped=true pending=0 server=1 kept=0 nextCount=0",
            "$a | $b",
        )
        assertEquals(PlainResult.FAILED, r)
    }
}
