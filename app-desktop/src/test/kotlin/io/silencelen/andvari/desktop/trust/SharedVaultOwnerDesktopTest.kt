package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.content.FakeVaultContent
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The desktop draws each shared vault's owner beside the vault wherever the person chooses one, so that a vault another
 * person named to look like one of the person's own is told apart from it.
 *
 * Over the engine's fake content: beside the personal vault, the person's own shared "Family", a look-alike "F" +
 * U+0430 + "mily" whose owner is a current contact this device calls "Robert Example", and "Fam" + U+0131 + "ly" (a
 * dotless i) whose owner is no contact here and whom the server calls "Family owner".
 *
 * PROVES: (1) for the new item's vault choice and for the move and copy targets, what the screens draw for each choice
 *   (SharedVaultOwnerDesktopSeam.drawnChoice) carries "Robert Example" on the look-alike, the fixed words for someone
 *   who is not a contact (and not the server's name) on the stranger's, no one's name on the person's own vaults (the
 *   "yours" form where core hands one), and the look-alike and the own "Family" read differently; (2) each of the three
 *   places that draw a vault choice (VaultChoice, MoveOrCopy, ImportView) draws it through that call.
 * RED TODAY: the choice carries no owner (VaultChoiceView, AppState.kt:633) and the screens draw the name alone: the
 *   menu's `Text(v.name)` and the button's name (VaultItemsScreens.kt:1291, :1288), `Text(t.name, ...)` (:755) and
 *   `Text(choice.name)` (VaultTransferScreens.kt:150): the
 *   look-alike is drawn "F\u0430mily" with no "Robert Example", and no place holds CHOICE_CALL.
 * GREEN WITH: the owner core hands with each choice drawn beside its name by one pure function that all three places
 *   call.
 */
class SharedVaultOwnerDesktopTest {
    private val seam = SharedVaultOwnerDesktopSeam

    private class Bed {
        val c = FakeVaultContent()
        val item: String

        init {
            SharedVaultOwnerDesktopSeam.seedShared(c, OWN, "Family", DesktopSeedOwner.Me)
            SharedVaultOwnerDesktopSeam.seedShared(c, THEIRS, LOOKALIKE, DesktopSeedOwner.Contact(LABEL))
            SharedVaultOwnerDesktopSeam.seedShared(c, STRANGER, STRANGERS, DesktopSeedOwner.NotAContact(SERVER_NAME))
            item = c.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-text")
        }
    }

    private fun checked(where: String, choices: List<VaultChoiceView>, mine: List<String>) {
        val drawn = choices.associate { it.vaultId to seam.drawnChoice(it) }
        assertTrue((mine + listOf(THEIRS, STRANGER)).all { it in drawn }, "the rig, $where: every vault is offered: ${drawn.keys}")
        val theirs = drawn.getValue(THEIRS)
        val stranger = drawn.getValue(STRANGER)
        val own = mine.map { drawn.getValue(it) }
        assertTrue(theirs.contains(LOOKALIKE) && stranger.contains(STRANGERS), "the rig, $where: each vault is drawn by its name: $drawn")
        val found = mapOf(
            "the look-alike carries this device's label for its owner" to theirs.contains(LABEL),
            "the stranger carries the words for someone who is not a contact" to stranger.contains(seam.NOT_A_CONTACT),
            "the stranger never carries the server's name" to !stranger.contains(SERVER_NAME),
            "the person's own vaults carry no one's name" to own.none { it.contains(LABEL) || it.contains(SERVER_NAME) || it.contains(seam.NOT_A_CONTACT) },
            "the person's own vaults carry the form for their own" to own.all { t -> seam.YOURS.let { it == null || t.contains(it) } },
        )
        assertEquals(found.mapValues { true }, found, "$where: $drawn")
        drawn[OWN]?.let { assertNotEquals(it.replace("Family", ""), theirs.replace(LOOKALIKE, ""), "$where: the look-alike and the own vault read differently") }
    }

    @Test
    fun theNewItemsVaultChoiceDrawsEachSharedVaultsOwner() {
        val b = Bed()
        checked("new item", b.c.vaultsForNewItems(), listOf(FakeVaultContent.PERSONAL_VAULT_ID, OWN))
    }

    @Test
    fun theMoveAndCopyTargetsDrawEachSharedVaultsOwner() {
        val b = Bed()
        checked("move or copy", b.c.moveTargets(b.item), listOf(OWN))
    }

    /** The body of the composable that starts with [start] in [file], as written. */
    private fun body(file: String, start: String): String {
        val f = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$file")
        assertTrue(f.isFile, "run from the module's own directory: ${f.absolutePath}")
        val text = f.readText()
        assertTrue(text.contains(start), "the rig: $file holds $start")
        return text.substringAfter(start).substringBefore("\n}\n")
    }

    @Test
    fun everyPlaceThatDrawsAVaultChoiceDrawsItThroughTheOneCall() {
        assertTrue(seam.CHOICE_CALL.contains("("), "CHOICE_CALL names a call: ${seam.CHOICE_CALL}")
        val places = mapOf(
            "the new item's vault choice" to body("VaultItemsScreens.kt", "private fun VaultChoice("),
            "the move and copy targets" to body("VaultItemsScreens.kt", "private fun MoveOrCopy("),
            "the import's vault choice" to body("VaultTransferScreens.kt", "internal fun ImportView("),
        )
        assertEquals(places.mapValues { true }, places.mapValues { it.value.contains(seam.CHOICE_CALL) }, "each place calls ${seam.CHOICE_CALL}")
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
