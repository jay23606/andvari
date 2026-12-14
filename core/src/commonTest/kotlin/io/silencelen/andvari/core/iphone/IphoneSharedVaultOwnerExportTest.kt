package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.SeedOwner
import io.silencelen.andvari.core.app.SharedVaultOwnerSeam
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The iPhone's export page draws each vault's owner on its vault line, as core hands it, so that a vault another person
 * named to look like one of the person's own is told apart from it before its items go into a backup or a CSV file.
 *
 * Over the engine's fake on iOS: beside the personal vault, the person's own shared "Family", a look-alike "F" + U+0430 +
 * "mily" whose owner is a current contact this device calls "Robert Example", and "Fam" + U+0131 + "ly" (a dotless i)
 * whose owner is no contact here and whom the server calls "Family owner" (seeded through SharedVaultOwnerSeam).
 *
 * PROVES: on the export page (IphoneExportRows, the rows `vault.export.vault.<vault>`), for a backup and for a CSV export
 *   alike: (1) the look-alike's line carries "Robert Example"; (2) the stranger's line carries the fixed words for someone
 *   who is not a contact and not the name the server gives; (3) the lines of the person's own vaults (the personal vault
 *   and the own "Family") carry no one's name, and the "yours" form where core hands one; (4) the look-alike's line and
 *   the own "Family"'s line read differently.
 * RED TODAY: the page draws each line as the vault's name and its count and nothing of its owner
 *   (IphoneExportRows.kt:59 `IphoneText.Plain(vault.name + " (" + vault.itemCount + ")")`, its detail null at :61), and
 *   the export's vault line carries no owner: the look-alike's line reads "F\u0430mily (0)", with no "Robert Example".
 * GREEN WITH: the owner core hands with each export line drawn in that line (its detail line, say).
 */
class IphoneSharedVaultOwnerExportTest {
    private class Bed(kind: ExportKind) {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        val personal = FakeVaultContent.PERSONAL_VAULT_ID

        init {
            val f = assertNotNull(api.fakeContent, "the bed: the vault is open")
            SharedVaultOwnerSeam.seedShared(f, OWN, "Family", SeedOwner.Me)
            SharedVaultOwnerSeam.seedShared(f, THEIRS, LOOKALIKE, SeedOwner.Contact(LABEL))
            SharedVaultOwnerSeam.seedShared(f, STRANGER, STRANGERS, SeedOwner.NotAContact(SERVER_NAME))
            f.seedNote(personal, "Plans", "k9-note-text")
            m.onSnapshot(api.snapshot)
            actions.openSettings()
            m.onSnapshot(api.snapshot)
            actions.openExport(kind) {}
            m.onSnapshot(api.snapshot)
            assertNotNull(f.state.exporting, "the bed: the $kind export is on show")
        }

        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

        /** Every text the export page's line of [vaultId] draws, joined. */
        fun drawn(vaultId: String): String {
            val id = "${IphoneExportRows.VAULT}.${IphoneImportRows.idPart(vaultId)}"
            return rows().filter { it.id == id }.flatMap { r ->
                when (r) {
                    is IphoneRow.Pick -> listOfNotNull(r.label.shown(), r.detail?.shown())
                    is IphoneRow.Line -> listOf(r.text.shown())
                    is IphoneRow.Press -> listOf(r.label.shown())
                    else -> emptyList()
                }
            }.joinToString(" | ")
        }
    }

    @Test
    fun theExportPageDrawsEachVaultsOwnerOnItsLine() {
        for (kind in listOf(ExportKind.BACKUP, ExportKind.CSV)) {
            val b = Bed(kind)
            val drawn = listOf(b.personal, OWN, THEIRS, STRANGER).associateWith { b.drawn(it) }
            val theirs = drawn.getValue(THEIRS)
            val stranger = drawn.getValue(STRANGER)
            val own = drawn.getValue(OWN)
            val mine = listOf(own, drawn.getValue(b.personal))
            assertTrue(
                theirs.contains(LOOKALIKE) && own.contains("Family") && stranger.contains(STRANGERS) && mine.all { it.isNotEmpty() },
                "the rig, $kind: each vault's line is drawn: $drawn",
            )
            val found = mapOf(
                "the look-alike carries this device's label for its owner" to theirs.contains(LABEL),
                "the stranger carries the words for someone who is not a contact" to stranger.contains(SharedVaultOwnerSeam.NOT_A_CONTACT),
                "the stranger never carries the server's name" to !stranger.contains(SERVER_NAME),
                "the person's own vaults carry no one's name" to mine.none { it.contains(LABEL) || it.contains(SERVER_NAME) || it.contains(SharedVaultOwnerSeam.NOT_A_CONTACT) },
                "the person's own vaults carry the form for their own" to mine.all { t -> SharedVaultOwnerSeam.YOURS.let { it == null || t.contains(it) } },
                "the look-alike never carries the form for the person's own" to SharedVaultOwnerSeam.YOURS.let { it == null || !theirs.contains(it) },
            )
            assertEquals(found.mapValues { true }, found, "$kind export: $drawn")
            assertNotEquals(own.replace("Family", ""), theirs.replace(LOOKALIKE, ""), "$kind: the look-alike and the own vault read differently")
            b.crashes.none()
        }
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
