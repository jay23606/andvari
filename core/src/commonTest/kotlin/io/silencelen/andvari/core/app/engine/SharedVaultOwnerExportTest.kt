package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportVaultView
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SharedVaultOwnerSeam.NOT_A_CONTACT
import io.silencelen.andvari.core.app.SharedVaultOwnerSeam.YOURS
import io.silencelen.andvari.core.app.SharedVaultOwnerSeam.exportOwnerShown
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The export screen's choice of the vaults a backup or a CSV export holds hands each vault's owner with it, exactly as
 * every other place where a vault is chosen does, so that a vault another person named to look like one of the person's
 * own ("F" + U+0430 + "mily" beside "Family") is told apart from it before its items are written to a file.
 *
 * Two real accounts on the real engine over one stand-in server ([SharedVaultOwnerRig]), the same people as
 * [SharedVaultOwnerTest]: Bob owns the look-alike and Alice, who knows Bob as "Robert Example" in her own record of
 * contacts, writes to it; Alice owns a shared "Family" of her own with Bob in it. The server's member list calls Bob
 * "Family owner" and Alice "Alice Example".
 *
 * PROVES: on every line of the export's vault choice (ExportView.vaults, for a backup and for a CSV export alike):
 *   (1) the look-alike carries "Robert Example", Alice's own label for the owner its verified log names, and her
 *   personal vault and her own "Family" carry the fixed form for her own vault ([YOURS], or nothing), never anyone's
 *   name, and never a name the server gives; the look-alike is never handed as her own; (2) an owner whose record is
 *   gone, or whose record names another key than the owner key in the log, is shown by the fixed words for someone who
 *   is not a contact, never by a name; (3) the label is Alice's record's as it reads now, cleaned to one safe line as
 *   ItemText.label makes it, and her own vaults never take it, even when it reads like her own name.
 * RED TODAY: ExportVaultView carries only the vault's id, name, whether it is personal, its count and whether it is
 *   included (Exports.kt:44); the export view builds each line from the vault's id and name alone (Exports.kt:100), so
 *   exportOwnerShown is null on every line: the look-alike and Alice's own "Family" are handed alike, the look-alike
 *   with nothing for "Robert Example" or for the fixed words.
 * GREEN WITH: an owner on every ExportVaultView, the same owner text, made by the same one helper, as the vault's
 *   VaultChoiceView carries (the verified log's owner and owner key, this device's current contact for that key, its
 *   label cleaned by ItemText.label; the fixed words where there is none; the "yours" form for the person's own vaults).
 */
class SharedVaultOwnerExportTest {
    private class World(
        val rig: SharedVaultOwnerRig,
        val alice: EngineAppApi,
        val bobId: String,
        val personal: String,
        val own: String,
        val theirs: String,
    )

    private suspend fun world(): World {
        val rig = SharedVaultOwnerRig()
        val bob = rig.appOn()
        rig.open(bob, "bob@example.com", "Bob Owner")
        val alice = rig.appOn()
        rig.open(alice, "alice@example.com", ALICE_NAME)
        val (aliceId) = rig.me(alice)
        val (bobId) = rig.me(bob)
        rig.displayNames[bobId] = SERVER_NAME
        rig.displayNames[aliceId] = ALICE_NAME
        val aliceOnBob = rig.knows(bob, alice, "Alice")
        val bobOnAlice = rig.knows(alice, bob, BOB_LABEL)
        val theirs = rig.create(bob, LOOKALIKE)
        rig.add(bob, theirs, aliceOnBob)
        rig.accept(alice, theirs)
        val own = rig.create(alice, "Family")
        rig.add(alice, own, bobOnAlice)
        val c = assertNotNull(alice.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), own))
        c.refresh()
        val personal = assertNotNull(assertNotNull(alice.keeper.established).account.personalVaultId, "the rig: Alice has a personal vault")
        return World(rig, alice, bobId, personal, own, theirs)
    }

    /** The export of [kind] opened on Alice's device: each vault line's owner text by vault id; the export closed again. */
    private suspend fun World.exportOwners(kind: ExportKind): Map<String, String?> {
        val c = assertNotNull(alice.content)
        assertEquals(ActionResult.Ok, c.openExport(kind), "the rig: the $kind export opens")
        val lines: List<ExportVaultView> = assertNotNull(c.state.exporting, "the rig: the $kind export is on show").vaults
        c.closeExport()
        val byId = lines.associateBy { it.vaultId }
        assertEquals(setOf(personal, own, theirs), byId.keys, "the rig, $kind: the three vaults Alice holds are lines of the export")
        assertEquals(LOOKALIKE, byId.getValue(theirs).name, "the rig, $kind: Bob's vault is a line by the name he gave it")
        assertEquals("Family", byId.getValue(own).name, "the rig, $kind: Alice's own vault is a line by its name")
        return byId.mapValues { exportOwnerShown(it.value) }
    }

    /** What every export line must hand in [w]: the look-alike with Alice's label for Bob, her own vaults as hers. */
    private fun expected(w: World, label: String = BOB_LABEL): Map<String, String?> = mapOf(w.personal to YOURS, w.own to YOURS, w.theirs to label)

    @Test
    fun theExportsVaultChoiceTellsTheLookAlikeFromThePersonsOwnByItsOwner() = runBlocking<Unit> {
        val w = world()
        for (kind in listOf(ExportKind.BACKUP, ExportKind.CSV)) {
            val got = w.exportOwners(kind)
            assertEquals(expected(w), got, "$kind export")
            assertTrue(got.values.none { it == SERVER_NAME || it == ALICE_NAME || it == "Bob Owner" }, "$kind: no name the server or Bob gives is shown: $got")
            assertNotEquals(YOURS, got.getValue(w.theirs), "$kind: Bob's vault is never handed as Alice's own")
        }
    }

    @Test
    fun anExportLinesOwnerWhoIsNotACurrentContactIsShownAsNotAContact() = runBlocking<Unit> {
        val cases = mapOf<String, suspend (World) -> Unit>(
            "Bob's record removed" to { w ->
                assertEquals(PlainResult.DONE, w.alice.contacts.openContacts())
                val row = w.alice.snapshot.account!!.contacts!!.contacts.single { it.userId == w.bobId }
                assertEquals(PlainResult.DONE, w.alice.contacts.removeContact(row))
                w.alice.contacts.closeContacts()
                assertEquals(ActionResult.Ok, assertNotNull(w.alice.content).refresh())
            },
            "Bob's record names another key" to { w ->
                val other = Bytes.toB64(w.rig.crypto.randomBytes(32))
                w.rig.rewrite(w.alice, w.bobId) { it.copy(identityPub = other) }
            },
        )
        for ((what, change) in cases) {
            val w = world()
            change(w)
            val got = w.exportOwners(ExportKind.BACKUP)
            assertEquals(expected(w, NOT_A_CONTACT), got, what)
            assertTrue(got.values.none { it == BOB_LABEL || it == SERVER_NAME }, "$what: no name is shown for an owner who is not a contact: $got")
        }
    }

    @Test
    fun anExportLinesOwnerIsThisDevicesLabelCleanedToOneSafeLine() = runBlocking<Unit> {
        val w = world()
        val raw = "Rob\u0600ert\u00A0\u00A0\u3000Example"
        assertEquals("Robert Example", ItemText.label(raw), "the rig: core's label of the name")
        for (label in listOf(raw, ALICE_NAME)) {
            w.rig.relabel(w.alice, w.bobId, label)
            val got = w.exportOwners(ExportKind.BACKUP)
            assertEquals(expected(w, ItemText.label(label)), got, "Alice's record calls Bob \"$label\"")
            assertNotEquals(YOURS, got.getValue(w.theirs), "Bob's vault is never handed as Alice's own")
        }
    }

    private companion object {
        const val BOB_LABEL = "Robert Example"
        const val ALICE_NAME = "Alice Example"
        const val SERVER_NAME = "Family owner"
        const val LOOKALIKE = "F\u0430mily"
    }
}
