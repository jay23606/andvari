package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The desktop's export page draws each vault's owner on its vault line, so that a vault another person named to look like
 * one of the person's own is told apart from it before its items go into a backup or a CSV file.
 *
 * Over the engine's fake content: beside the personal vault, the person's own shared "Family", a look-alike "F" +
 * U+0430 + "mily" whose owner is a current contact this device calls "Robert Example", and "Fam" + U+0131 + "ly" (a
 * dotless i) whose owner is no contact here and whom the server calls "Family owner".
 *
 * PROVES: (1) for a backup and for a CSV export alike, what the export page draws for each vault line
 *   (SharedVaultOwnerDesktopSeam.drawnExportVault) carries "Robert Example" on the look-alike, the fixed words for someone
 *   who is not a contact (and not the server's name) on the stranger's, no one's name on the person's own vaults (the
 *   "yours" form where core hands one, and never on the look-alike), and the look-alike and the own "Family" read
 *   differently; (2) the page's vault lines (ExportPanel) are drawn through that call.
 * RED TODAY: the export's vault line carries no owner (ExportVaultView, Exports.kt:44) and ExportPanel draws
 *   `Text(vault.name + " (" + vault.itemCount + ")")` (VaultTransferScreens.kt:265): the look-alike is drawn
 *   "F\u0430mily (0)" with no "Robert Example", and ExportPanel does not hold EXPORT_CALL.
 * GREEN WITH: the owner core hands with each export line drawn beside its name by one pure function that ExportPanel
 *   calls.
 */
class SharedVaultOwnerExportDesktopTest {
    private val seam = SharedVaultOwnerDesktopSeam

    private class Bed {
        val c = FakeVaultContent()

        init {
            SharedVaultOwnerDesktopSeam.seedShared(c, OWN, "Family", DesktopSeedOwner.Me)
            SharedVaultOwnerDesktopSeam.seedShared(c, THEIRS, LOOKALIKE, DesktopSeedOwner.Contact(LABEL))
            SharedVaultOwnerDesktopSeam.seedShared(c, STRANGER, STRANGERS, DesktopSeedOwner.NotAContact(SERVER_NAME))
            c.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-text")
        }
    }

    @Test
    fun theExportPageDrawsEachVaultsOwnerOnItsLine() {
        for (kind in listOf(ExportKind.BACKUP, ExportKind.CSV)) {
            val b = Bed()
            assertEquals(ActionResult.Ok, runBlocking { b.c.openExport(kind) }, "the rig: the $kind export opens")
            val lines = assertNotNull(b.c.state.exporting, "the rig: the $kind export is on show").vaults
            val drawn = lines.associate { it.vaultId to seam.drawnExportVault(it) }
            val ids = listOf(FakeVaultContent.PERSONAL_VAULT_ID, OWN, THEIRS, STRANGER)
            assertTrue(ids.all { it in drawn }, "the rig, $kind: every vault is a line: ${drawn.keys}")
            val theirs = drawn.getValue(THEIRS)
            val stranger = drawn.getValue(STRANGER)
            val own = drawn.getValue(OWN)
            val mine = listOf(own, drawn.getValue(FakeVaultContent.PERSONAL_VAULT_ID))
            assertTrue(theirs.contains(LOOKALIKE) && stranger.contains(STRANGERS) && own.contains("Family"), "the rig, $kind: each vault is drawn by its name: $drawn")
            val found = mapOf(
                "the look-alike carries this device's label for its owner" to theirs.contains(LABEL),
                "the stranger carries the words for someone who is not a contact" to stranger.contains(seam.NOT_A_CONTACT),
                "the stranger never carries the server's name" to !stranger.contains(SERVER_NAME),
                "the person's own vaults carry no one's name" to mine.none { it.contains(LABEL) || it.contains(SERVER_NAME) || it.contains(seam.NOT_A_CONTACT) },
                "the person's own vaults carry the form for their own" to mine.all { t -> seam.YOURS.let { it == null || t.contains(it) } },
                "the look-alike never carries the form for the person's own" to seam.YOURS.let { it == null || !theirs.contains(it) },
            )
            assertEquals(found.mapValues { true }, found, "$kind export: $drawn")
            assertNotEquals(own.replace("Family", ""), theirs.replace(LOOKALIKE, ""), "$kind: the look-alike and the own vault read differently")
        }
    }

    @Test
    fun theExportPageDrawsItsVaultLinesThroughTheOneCall() {
        assertTrue(seam.EXPORT_CALL.contains("("), "EXPORT_CALL names a call: ${seam.EXPORT_CALL}")
        val f = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/VaultTransferScreens.kt")
        assertTrue(f.isFile, "run from the module's own directory: ${f.absolutePath}")
        val text = f.readText()
        val start = "internal fun ExportPanel(model: TrustModel"
        assertTrue(text.contains(start), "the rig: VaultTransferScreens.kt holds $start")
        val body = text.substringAfter(start).substringBefore("\n}\n")
        assertTrue(body.contains("v.vaults"), "the rig: ExportPanel draws the export's vault lines")
        assertTrue(body.contains(seam.EXPORT_CALL), "ExportPanel calls ${seam.EXPORT_CALL}")
    }

    private companion object {
        const val OWN = "shared-owner-own"
        const val THEIRS = "shared-owner-theirs"
        const val STRANGER = "shared-owner-stranger"
        const val LOOKALIKE = "F\u0430mily"
        const val STRANGERS = "Fam\u0131ly"
        const val LABEL = "Robert Example"
        const val SERVER_NAME = "Family owner"
    }
}
