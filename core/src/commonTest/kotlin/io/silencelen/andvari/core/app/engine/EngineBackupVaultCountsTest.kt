package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The export screen's line of each vault, over the item engine: for a backup file it says as many items as the written
 * file holds of that vault, the saves this device keeps to finish and a stopped copy's refused changes included, and the
 * lines of the included vaults add up to the screen's count. A CSV file holds neither, and its lines say so.
 */
class EngineBackupVaultCountsTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    private fun env(): Env = RestoredStopRig.env(crypto).also { it.server.fileMaxBytes = 1_000_000 }

    /** What the screen showed: each vault's count, the vaults included, and the screen's count. */
    private class Shown(val lines: Map<String, Int>, val included: Set<String>, val count: Int)

    private suspend fun Env.shown(kind: ExportKind): Shown {
        val c = assertNotNull(app.content)
        assertEquals(ActionResult.Ok, c.openExport(kind))
        app.answerTheAskForSetup(RestoredStopRig.STRONG)
        val v = assertNotNull(c.state.exporting)
        return Shown(v.vaults.associate { it.vaultId to it.itemCount }, v.vaults.filter { it.included }.map { it.vaultId }.toSet(), v.count)
    }

    /** The screen of a backup file, then the file made from it, opened again: its items counted by vault. */
    private suspend fun Env.backup(): Pair<Shown, Map<String, Int>> = backupWithIds().let { it.first to it.second }

    /** [backup], with the ids of the items the file holds, in file order. */
    private suspend fun Env.backupWithIds(): Triple<Shown, Map<String, Int>, List<String>> {
        val c = assertNotNull(app.content)
        val shown = shown(ExportKind.BACKUP)
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        val items = Backup.open(crypto, passphrase, file.bytes).payload.items
        return Triple(shown, items.groupingBy { it.vaultId }.eachCount(), items.map { it.itemId })
    }

    /** A save of [name] (of item [itemId], or a new one) that the server denies: a refused change, set aside by the copy. */
    private suspend fun Env.denied(itemId: String?, name: String) {
        val c = assertNotNull(app.content)
        server.denyPushes = true
        server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        c.saveLogin(itemId, login(name), null)
        server.denyPushes = false
        server.override.remove(WireRoute.SYNC)
    }

    /** The copy is locked with [expectDenied] refused changes set aside, meets the jump, and opens stopped. */
    private suspend fun Env.stop(expectDenied: Int) {
        app.lock()
        assertEquals(expectDenied, assertNotNull(cache()).stagedDenied().size, "refused changes set aside")
        writeMark()
        unlock()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "stopped")
    }

    private fun assertLinesHold(shown: Shown, held: Map<String, Int>) {
        for ((vault, n) in shown.lines) assertEquals(held[vault] ?: 0, n, "the line of $vault says what the file holds of it")
        assertEquals(shown.lines.filterKeys { it in shown.included }.values.sum(), shown.count, "the included lines add up to the count")
        assertEquals(held.values.sum(), shown.count, "the count is what the file holds")
    }

    /** A save of [name] (of item [itemId], or a new one) with a file whose upload gets no answer: kept to finish. */
    private suspend fun Env.saveKept(itemId: String?, name: String) {
        val c = assertNotNull(app.content)
        c.openAttachmentDraft(itemId)
        assertEquals(ActionResult.Ok, c.addAttachment("$name.bin", ByteArray(8) { 7 }))
        assertIs<ActionResult.Failed>(c.saveLogin(itemId, login(name), null))
        assertEquals(1, c.keptSavesWaiting(), "kept to finish")
    }

    private fun Env.itemId(name: String): String = assertNotNull(app.content).state.items.single { it.name == name }.itemId

    @Test fun aKeptSaveOfANewItem_itsVaultsLineCountsIt() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.saveKept(null, "Doc")
        val (shown, held) = e.backup()
        assertEquals(listOf(2), held.values.toList(), "the file holds Bank and Doc")
        assertLinesHold(shown, held)
        assertEquals(2, shown.count)
    }

    @Test fun aKeptSaveOfAnExistingItem_countsItOnce() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.saveKept(e.itemId("Bank"), "Bank")
        val (shown, held) = e.backup()
        assertEquals(listOf(1), held.values.toList(), "the file holds Bank once")
        assertLinesHold(shown, held)
        assertEquals(1, shown.count)
    }

    @Test fun aRefusedChangeSetAsideOnAStoppedCopy_isCountedAsTheFileHoldsIt() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val c = assertNotNull(e.app.content)
        e.server.denyPushes = true
        e.server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        c.saveLogin(null, login("Denied"), null)
        e.server.denyPushes = false
        e.server.override.remove(WireRoute.SYNC)
        e.app.lock()
        assertEquals(1, assertNotNull(e.cache()).stagedDenied().size, "the refused change is set aside")
        e.writeMark()
        e.unlock()
        assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "stopped")
        val (shown, held) = e.backup()
        assertEquals(listOf(2), held.values.toList(), "the file holds Bank and the refused change")
        assertLinesHold(shown, held)
    }

    @Test fun theCsvsLinesAndCount_leaveTheKeptSaveOut() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val c = assertNotNull(e.app.content)
        val before = e.shown(ExportKind.CSV)
        c.closeExport()
        e.saveKept(null, "Doc")
        val after = e.shown(ExportKind.CSV)
        assertEquals(before.lines, after.lines, "the CSV's lines as before the kept save")
        assertEquals(listOf(1), after.lines.values.toList(), "Bank alone")
        assertEquals(1, after.count)
        val rows = assertNotNull(c.csvFile(true, true)).bytes.decodeToString().lines().filter { it.isNotBlank() }
        assertEquals(2, rows.size, "the CSV holds a heading and Bank")
        c.closeExport()
    }

    @Test fun nothingKept_everyCountAsBefore() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Mail"), null))
        assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "nothing kept")
        val (shown, held) = e.backup()
        assertEquals(listOf(2), shown.lines.values.toList())
        assertLinesHold(shown, held)
        val csv = e.shown(ExportKind.CSV)
        assertEquals(shown.lines, csv.lines, "the CSV's lines are the backup's")
        assertEquals(2, csv.count)
        assertNotNull(e.app.content).closeExport()
    }

    @Test fun aRefusedChangeOfAnExistingItemOnAStoppedCopy_isCountedOnce() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.denied(e.itemId("Bank"), "Bank")
        e.stop(1)
        val (shown, held, ids) = e.backupWithIds()
        assertEquals(listOf(1), held.values.toList(), "Bank once")
        assertEquals(ids.size, ids.toSet().size, "no item twice in the file")
        assertLinesHold(shown, held)
    }

    @Test fun aKeptSaveOverARefusedChangeOfTheSameItem_isCountedOnce() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        val bank = e.itemId("Bank")
        e.denied(bank, "Bank")
        e.saveKept(bank, "Bank")
        e.stop(1)
        assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "still kept")
        val (shown, held, ids) = e.backupWithIds()
        assertEquals(listOf(1), held.values.toList(), "Bank once")
        assertEquals(ids.size, ids.toSet().size, "no item twice in the file")
        assertLinesHold(shown, held)
        assertEquals(1, shown.count)
    }

    @Test fun aKeptNewItemAndARefusedNewItemOnAStoppedCopy_makeALineOfThree() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.denied(null, "Denied")
        e.saveKept(null, "Doc")
        e.stop(1)
        val (shown, held, _) = e.backupWithIds()
        assertEquals(listOf(3), held.values.toList(), "Bank, Denied, Doc")
        assertLinesHold(shown, held)
    }

    @Test fun theCsvOfAStoppedCopyWithAKeptAndARefusedItem_holdsNeither() = runBlocking<Unit> {
        val e = env()
        e.copyAtRest()
        e.denied(null, "Denied")
        e.saveKept(null, "Doc")
        e.stop(1)
        val c = assertNotNull(e.app.content)
        val csv = e.shown(ExportKind.CSV)
        assertEquals(listOf(1), csv.lines.values.toList(), "Bank alone on the line")
        assertEquals(1, csv.count)
        val rows = assertNotNull(c.csvFile(true, true)).bytes.decodeToString().lines().filter { it.isNotBlank() }
        assertEquals(2, rows.size, "heading and Bank")
        assertTrue(rows.none { it.contains("Doc") || it.contains("Denied") }, "kept and refused left out")
        c.closeExport()
    }
}
