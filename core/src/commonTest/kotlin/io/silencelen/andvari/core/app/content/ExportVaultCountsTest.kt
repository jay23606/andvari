package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The export screen's line of each vault over two vaults: for a backup file, each line says what the written file holds
 * (or would hold, for a vault left out) of that vault, with the saves this device keeps to finish laid over the items,
 * and the screen's count is the included lines' sum.
 */
class ExportVaultCountsTest {
    private val crypto = createCryptoProvider()
    private val passphrase = "correct horse battery staple"
    private val personal = FakeVaultContent.PERSONAL_VAULT_ID
    private val team = "00000000-0000-4000-8000-00000000aaaa"

    private class Bed(val source: FakeContentSource, val ports: ContentPorts, val kept: MutableList<VaultItem>)

    private fun doc(name: String) = ItemDoc(type = "login", name = name, login = LoginData(username = "me", password = "pw-$name"))

    private fun bed(): Bed {
        val f = FakeContentSource(crypto)
        f.vaults[team] = FakeContentSource.Vault("Team", false, VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED)
        f.live["bank"] = VaultItem("bank", personal, 1, f.nowMs, doc("Bank"))
        f.live["wiki"] = VaultItem("wiki", team, 1, f.nowMs, doc("Wiki"))
        val kept = ArrayList<VaultItem>()
        val ports = ContentPorts(f, crypto, f, { emptyList() }, { null }, keptForBackup = { KeptForBackup(kept.toList()) { null } })
        return Bed(f, ports, kept)
    }

    private fun ExportView.lines(): Map<String, Int> = vaults.associate { it.vaultId to it.itemCount }

    private suspend fun Bed.written(): Map<String, Int> {
        val file = assertNotNull(ports.backupFile(passphrase, passphrase, {}, { true }), "the backup file is made")
        return Backup.open(crypto, passphrase, file.bytes).payload.items.groupingBy { it.vaultId }.eachCount()
    }

    private fun assertSumOfIncluded(v: ExportView) =
        assertEquals(v.vaults.filter { it.included }.sumOf { it.itemCount }, v.count, "the included lines add up to the count")

    /** The items a written file holds: each one's vault by its id, and the ids in file order. */
    private class Written(val byVault: Map<String, Int>, val vaultOf: Map<String, String>, val ids: List<String>)

    private suspend fun Bed.writtenItems(): Written {
        val file = assertNotNull(ports.backupFile(passphrase, passphrase, {}, { true }), "the backup file is made")
        val items = Backup.open(crypto, passphrase, file.bytes).payload.items
        return Written(items.groupingBy { it.vaultId }.eachCount(), items.associate { it.itemId to it.vaultId }, items.map { it.itemId })
    }

    /**
     * Each line is what the file holds of its vault, with every vault included; then with the team vault left out its line
     * is unchanged and the count drops it; then included again.
     */
    private suspend fun Bed.check(expect: Map<String, Int>, restored: Boolean = false) {
        ports.openExport(ExportKind.BACKUP, offline = restored, restored = restored)
        val all = assertNotNull(ports.exportView())
        assertEquals(expect, all.lines(), "lines")
        assertSumOfIncluded(all)
        val w = writtenItems()
        assertEquals(expect.filterValues { it > 0 }, w.byVault, "file per vault")
        assertEquals(w.ids.size, w.ids.toSet().size, "no item twice in the file")
        ports.setExportVault(team, included = false)
        val out = assertNotNull(ports.exportView())
        assertEquals(expect, out.lines(), "a vault left out keeps its line")
        assertEquals(expect[personal] ?: 0, out.count, "count leaves the team vault out")
        assertSumOfIncluded(out)
        if ((expect[personal] ?: 0) > 0) assertEquals(mapOf(personal to expect.getValue(personal)), writtenItems().byVault, "file without team")
        ports.setExportVault(team, included = true)
        assertEquals(expect, assertNotNull(ports.exportView()).lines(), "included again")
        assertEquals(expect.filterValues { it > 0 }, writtenItems().byVault, "included again: file holds what the line said")
    }

    @Test fun aKeptSaveMovingAnItemBetweenVaults_isCountedInTheVaultItGoesTo() = runBlocking<Unit> {
        val b = bed()
        b.kept += VaultItem("wiki", personal, 1, b.source.nowMs + 1, doc("Wiki"))
        b.ports.openExport(ExportKind.BACKUP, offline = false)
        val v = assertNotNull(b.ports.exportView())
        assertEquals(mapOf(personal to 2, team to 0), v.lines(), "Wiki counted once, in the vault it goes to")
        assertEquals(mapOf(personal to 2), b.written(), "the file holds both in the personal vault")
        assertSumOfIncluded(v)
    }

    @Test fun aVaultLeftOut_itsLineSaysWhatTheFileWouldHold_theCountLeavesItOut() = runBlocking<Unit> {
        val b = bed()
        b.kept += VaultItem("notes", team, 0, b.source.nowMs, doc("Notes"))
        b.ports.openExport(ExportKind.BACKUP, offline = false)
        b.ports.setExportVault(team, included = false)
        val out = assertNotNull(b.ports.exportView())
        assertEquals(mapOf(personal to 1, team to 2), out.lines(), "the left-out vault's line counts the kept save")
        assertEquals(1, out.count, "the count leaves the vault out")
        assertSumOfIncluded(out)
        assertEquals(mapOf(personal to 1), b.written(), "the file holds the personal vault alone")
        b.ports.setExportVault(team, included = true)
        val inAgain = assertNotNull(b.ports.exportView())
        assertEquals(mapOf(personal to 1, team to 2), b.written(), "included, the file holds what its line said")
        assertEquals(3, inAgain.count)
        assertSumOfIncluded(inAgain)
    }

    @Test fun aSaveKeptAfterTheScreenOpened_isCountedOnItsLine() = runBlocking<Unit> {
        val b = bed()
        b.ports.openExport(ExportKind.BACKUP, offline = false)
        assertEquals(mapOf(personal to 1, team to 1), assertNotNull(b.ports.exportView()).lines(), "twin: before the save")
        b.kept += VaultItem("mail", personal, 0, b.source.nowMs, doc("Mail"))
        val v = assertNotNull(b.ports.exportView())
        assertEquals(mapOf(personal to 2, team to 1), v.lines())
        assertEquals(mapOf(personal to 2, team to 1), b.written())
        assertSumOfIncluded(v)
    }

    @Test fun aRefusedChangeOfAStoppedCopy_isCountedOnItsVaultsLine() = runBlocking<Unit> {
        val b = bed()
        b.source.restoredStop = true
        b.source.refused += FakeContentSource.Queued("draft", team, doc("Draft"))
        b.source.refused += FakeContentSource.Queued("wiki", team, doc("Wiki again"))
        b.ports.openExport(ExportKind.BACKUP, offline = true, restored = true)
        val v = assertNotNull(b.ports.exportView())
        assertEquals(mapOf(personal to 1, team to 2), v.lines(), "the new refused change counted, the changed item once")
        assertEquals(mapOf(personal to 1, team to 2), b.written())
        assertSumOfIncluded(v)
    }

    @Test fun theCsvsLines_leaveKeptSavesOut() = runBlocking<Unit> {
        val b = bed()
        b.kept += VaultItem("mail", personal, 0, b.source.nowMs, doc("Mail"))
        b.kept += VaultItem("wiki", personal, 1, b.source.nowMs + 1, doc("Wiki"))
        b.ports.openExport(ExportKind.CSV, offline = false)
        val v = assertNotNull(b.ports.exportView())
        assertEquals(mapOf(personal to 1, team to 1), v.lines(), "the items as the server holds them")
        assertEquals(2, v.count)
    }

    @Test fun aKeptChangeOfAnExistingItem_isCountedOnce() = runBlocking<Unit> {
        val b = bed()
        b.kept += VaultItem("wiki", team, 1, b.source.nowMs + 1, doc("Wiki 2"))
        b.check(mapOf(personal to 1, team to 1))
    }

    @Test fun aKeptSaveMovingAnItemFromPersonalToTeam_isCountedInTheTeamVault() = runBlocking<Unit> {
        val b = bed()
        b.source.live["mail"] = VaultItem("mail", personal, 1, b.source.nowMs, doc("Mail"))
        b.kept += VaultItem("bank", team, 1, b.source.nowMs + 1, doc("Bank"))
        b.check(mapOf(personal to 1, team to 2))
    }

    @Test fun aRefusedNewItemAndARefusedChange_areCountedWhetherOrNotTheTeamVaultIsIncluded() = runBlocking<Unit> {
        val b = bed()
        b.source.restoredStop = true
        b.source.refused += FakeContentSource.Queued("draft", team, doc("Draft"))
        b.source.refused += FakeContentSource.Queued("wiki", team, doc("Wiki again"))
        b.check(mapOf(personal to 1, team to 2), restored = true)
    }

    @Test fun aRefusedChangeMovingAnItem_isCountedInTheVaultItGoesTo() = runBlocking<Unit> {
        val b = bed()
        b.source.restoredStop = true
        b.source.refused += FakeContentSource.Queued("wiki", personal, doc("Wiki moved"))
        b.check(mapOf(personal to 2, team to 0), restored = true)
    }

    @Test fun aKeptSaveOverARefusedChangeOfTheSameItem_winsAndIsCountedOnceInItsVault() = runBlocking<Unit> {
        val b = bed()
        b.source.restoredStop = true
        b.source.refused += FakeContentSource.Queued("wiki", personal, doc("Wiki refused"))
        b.kept += VaultItem("wiki", team, 1, b.source.nowMs + 1, doc("Wiki kept"))
        b.check(mapOf(personal to 1, team to 1), restored = true)
        assertEquals(team, b.writtenItems().vaultOf["wiki"], "the file puts it in the kept save's vault")
    }

    @Test fun aKeptSaveOverARefusedChangeOfTheSameItem_winsInTheOtherVaultToo() = runBlocking<Unit> {
        val b = bed()
        b.source.restoredStop = true
        b.source.refused += FakeContentSource.Queued("bank", team, doc("Bank refused"))
        b.source.refused += FakeContentSource.Queued("wiki", team, doc("Wiki refused"))
        b.kept += VaultItem("wiki", personal, 1, b.source.nowMs + 1, doc("Wiki kept"))
        b.check(mapOf(personal to 1, team to 1), restored = true)
        val vaultOf = b.writtenItems().vaultOf
        assertEquals(personal, vaultOf["wiki"])
        assertEquals(team, vaultOf["bank"])
    }

    @Test fun aRefusedChangeOnACopyThatIsNotStopped_isNeitherOnALineNorInTheFile() = runBlocking<Unit> {
        val b = bed()
        b.source.refused += FakeContentSource.Queued("draft", team, doc("Draft"))
        b.check(mapOf(personal to 1, team to 1))
    }

    @Test fun aSaveKeptAfterTheScreenOpenedOverARefusedChange_isCountedWithTheTeamVaultLeftOut() = runBlocking<Unit> {
        val b = bed()
        b.source.restoredStop = true
        b.source.refused += FakeContentSource.Queued("draft", team, doc("Draft"))
        b.ports.openExport(ExportKind.BACKUP, offline = true, restored = true)
        b.ports.setExportVault(team, included = false)
        assertEquals(mapOf(personal to 1, team to 2), assertNotNull(b.ports.exportView()).lines())
        b.kept += VaultItem("notes", team, 0, b.source.nowMs, doc("Notes"))
        b.kept += VaultItem("bank", team, 1, b.source.nowMs + 1, doc("Bank moved"))
        val v = assertNotNull(b.ports.exportView())
        assertEquals(mapOf(personal to 0, team to 4), v.lines())
        assertEquals(0, v.count)
        assertSumOfIncluded(v)
        b.ports.setExportVault(team, included = true)
        assertEquals(mapOf(team to 4), b.writtenItems().byVault)
        assertEquals(4, assertNotNull(b.ports.exportView()).count)
    }

    @Test fun theCsvsLines_leaveKeptAndRefusedChangesOutOnAStoppedCopy() = runBlocking<Unit> {
        val b = bed()
        b.source.restoredStop = true
        b.source.refused += FakeContentSource.Queued("draft", team, doc("Draft"))
        b.source.refused += FakeContentSource.Queued("wiki", personal, doc("Wiki refused"))
        b.kept += VaultItem("mail", personal, 0, b.source.nowMs, doc("Mail"))
        b.kept += VaultItem("bank", team, 1, b.source.nowMs + 1, doc("Bank kept"))
        b.ports.openExport(ExportKind.CSV, offline = true, restored = true)
        val v = assertNotNull(b.ports.exportView())
        assertEquals(mapOf(personal to 1, team to 1), v.lines(), "the source's items")
        assertEquals(2, v.count)
        val rows = assertNotNull(b.ports.csvFile(true, true)).bytes.decodeToString().lines().filter { it.isNotBlank() }
        assertEquals(3, rows.size, "heading, Bank, Wiki")
        assertTrue(rows.none { it.contains("Draft") || it.contains("Mail") || it.contains("kept") || it.contains("refused") })
        b.ports.setExportVault(team, included = false)
        val out = assertNotNull(b.ports.exportView())
        assertEquals(mapOf(personal to 1, team to 1), out.lines())
        assertEquals(1, out.count)
    }
}
