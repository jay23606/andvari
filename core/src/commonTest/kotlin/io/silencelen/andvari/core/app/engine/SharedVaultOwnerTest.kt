package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SharedVaultOwnerSeam.NOT_A_CONTACT
import io.silencelen.andvari.core.app.SharedVaultOwnerSeam.YOURS
import io.silencelen.andvari.core.app.SharedVaultOwnerSeam.ownerShown
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A co-member who owns a shared vault names it to look like one of the person's own: "F" + U+0430 + "mily" (a Cyrillic
 * a) beside the person's own "Family". No folding of the name tells them apart, so every place where core hands a vault
 * to be chosen hands its owner with it, and the apps draw that owner beside the name.
 *
 * Two real accounts on the real engine over one stand-in server ([SharedVaultOwnerRig]). Bob creates the look-alike and
 * adds Alice as a writer; Alice, who knows Bob as "Robert Example" in her own record of contacts, takes it in. Alice
 * owns a shared "Family" of her own, with Bob in it as a writer. The server's member list calls Bob "Family owner", the
 * name he goes by on the server, and calls Alice "Alice Example", her own name.
 *
 * PROVES: (1) in the choice of the vault for a new item, (2) in the vaults an item can be moved or copied to and (3) in
 *   the vaults an import can go to, the look-alike carries "Robert Example", Alice's own label for the owner its
 *   verified log names, and her personal vault and her own "Family" carry the fixed form for her own vault (or nothing),
 *   never Bob's name; (4) what the server says (the name it gives Bob, the name it gives Alice, a member list that calls
 *   Alice, then Bob, the owner of every vault) changes none of that; (5) the label is Alice's record's as it reads now,
 *   whatever it says: "Me", Alice's own name, or the label she keeps for another contact, and Alice's own vaults never
 *   take it; (6) an owner whose record is gone, whose key is not the owner key in the log, or who must be linked again
 *   is shown by the fixed words for someone who is not a contact, never by a name; (7) the label is one safe line, as
 *   ItemText.label makes it.
 * RED TODAY: VaultChoiceView carries only the vault's id, name and whether it is personal (AppState.kt:633); core hands
 *   no owner with any choice (ContentController.kt:2081, :2094), so ownerShown is null for every vault: the look-alike
 *   and Alice's own "Family" are handed alike, the look-alike with nothing for "Robert Example" or for the fixed words.
 * GREEN WITH: an owner on every VaultChoiceView, read from the vault's verified log (its owner and owner key) and this
 *   device's current contact for that key ([io.silencelen.andvari.core.client.link.ContactBook.currentFor], its label
 *   cleaned by ItemText.label), the fixed form where there is none, and the "yours" form (or nothing) for the person's
 *   own vaults; every place that builds a choice builds it the same way.
 */
class SharedVaultOwnerTest {
    private class World(
        val rig: SharedVaultOwnerRig,
        val alice: EngineAppApi,
        val bob: EngineAppApi,
        val aliceId: String,
        val bobId: String,
        val personal: String,
        val own: String,
        val theirs: String,
        val item: String,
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
        val item = assertNotNull(c.state.items.singleOrNull { it.name == "Bank" }, "the rig: the item is in Alice's own vault").itemId
        val personal = assertNotNull(assertNotNull(alice.keeper.established).account.personalVaultId, "the rig: Alice has a personal vault")
        return World(rig, alice, bob, aliceId, bobId, personal, own, theirs, item)
    }

    /** Each of [choices] by vault id: its name, and the owner text core hands with it. */
    private fun handed(choices: List<VaultChoiceView>): Map<String, Pair<String, String?>> = choices.associate { it.vaultId to (it.name to ownerShown(it)) }

    /** What every choice list must hand in [w]: the look-alike with Alice's label for Bob, her own vaults as hers. */
    private fun expected(w: World, label: String = BOB_LABEL): Map<String, String?> = mapOf(w.personal to YOURS, w.own to YOURS, w.theirs to label)

    private fun World.newItemChoices(): Map<String, Pair<String, String?>> {
        val got = handed(assertNotNull(alice.content).vaultsForNewItems())
        assertEquals(setOf(personal, own, theirs), got.keys, "the rig: the three vaults Alice writes to are offered")
        assertEquals(LOOKALIKE, got.getValue(theirs).first, "the rig: Bob's vault is offered by the name he gave it")
        assertEquals("Family", got.getValue(own).first, "the rig: Alice's own vault is offered by its name")
        return got
    }

    private fun Map<String, Pair<String, String?>>.owners(): Map<String, String?> = mapValues { it.value.second }

    @Test
    fun theNewItemsVaultChoiceTellsTheLookAlikeFromThePersonsOwnByItsOwner() = runBlocking<Unit> {
        val w = world()
        assertEquals(expected(w), w.newItemChoices().owners())
    }

    @Test
    fun theMoveAndCopyTargetsTellTheLookAlikeFromThePersonsOwnByItsOwner() = runBlocking<Unit> {
        val w = world()
        val got = handed(assertNotNull(w.alice.content).moveTargets(w.item))
        assertEquals(setOf(w.personal, w.theirs), got.keys, "the rig: an item in Alice's own vault can go to her personal vault and Bob's")
        assertEquals(mapOf(w.personal to YOURS, w.theirs to BOB_LABEL), got.owners())
    }

    @Test
    fun theImportsVaultChoiceTellsTheLookAlikeFromThePersonsOwnByItsOwner() = runBlocking<Unit> {
        val w = world()
        val c = assertNotNull(w.alice.content)
        assertEquals(ActionResult.Ok, c.importCsv("name,url,username,password\nBank,https://bank.test,me,pw\n".encodeToByteArray()))
        val choices = assertNotNull(c.state.csvImport, "the rig: the import's plan is open").vaultChoices
        assertEquals(setOf(w.personal, w.own, w.theirs), choices.map { it.vaultId }.toSet(), "the rig: the import offers the three vaults")
        assertEquals(expected(w), handed(choices).owners())
    }

    @Test
    fun nothingTheServerSaysOfNamesOrOfTheOwnerChangesWhoIsShown() = runBlocking<Unit> {
        val w = world()
        for (claimed in listOf(w.aliceId, w.bobId)) {
            w.rig.claimsOwner = claimed
            // The server's member list is read where the members are shown: give its words every chance to land.
            for (v in listOf(w.theirs, w.own)) {
                assertEquals(VaultActionResult.DONE, w.alice.vaults.openMembers(w.rig.row(w.alice, v)))
                w.alice.vaults.closeMembers()
            }
            assertEquals(ActionResult.Ok, assertNotNull(w.alice.content).refresh())
            val got = w.newItemChoices().owners()
            assertEquals(expected(w), got, "the server calls ${if (claimed == w.aliceId) "Alice" else "Bob"} the owner of every vault")
            assertTrue(got.values.none { it == SERVER_NAME || it == ALICE_NAME }, "no name the server gives is shown: $got")
        }
    }

    @Test
    fun theOwnerIsShownByThisDevicesLabelForThemWhateverItSays() = runBlocking<Unit> {
        val w = world()
        w.rig.knowsSomeone(w.alice, CAROL, CAROL_LABEL)
        for (label in listOf("Me", ALICE_NAME, CAROL_LABEL)) {
            w.rig.relabel(w.alice, w.bobId, label)
            val got = w.newItemChoices().owners()
            assertEquals(expected(w, label), got, "Alice's record calls Bob \"$label\"")
            assertNotEquals(YOURS, got.getValue(w.theirs), "Bob's vault is never handed as Alice's own")
        }
    }

    @Test
    fun anOwnerWhoseContactWasRemovedIsShownAsNotAContact() = runBlocking<Unit> {
        val w = world()
        assertEquals(PlainResult.DONE, w.alice.contacts.openContacts())
        val row = w.alice.snapshot.account!!.contacts!!.contacts.single { it.userId == w.bobId }
        assertEquals(PlainResult.DONE, w.alice.contacts.removeContact(row))
        w.alice.contacts.closeContacts()
        assertEquals(ActionResult.Ok, assertNotNull(w.alice.content).refresh())
        assertEquals(expected(w, NOT_A_CONTACT), w.newItemChoices().owners())
    }

    @Test
    fun anOwnerWhoseRecordNamesAnotherKeyIsShownAsNotAContact() = runBlocking<Unit> {
        val w = world()
        val other = Bytes.toB64(w.rig.crypto.randomBytes(32))
        w.rig.rewrite(w.alice, w.bobId) { it.copy(identityPub = other) }
        assertEquals(expected(w, NOT_A_CONTACT), w.newItemChoices().owners())
    }

    @Test
    fun anOwnerWhoMustBeLinkedAgainIsShownAsNotAContact() = runBlocking<Unit> {
        val w = world()
        w.rig.rewrite(w.alice, w.bobId) { it.copy(kemKey = null) }
        assertEquals(expected(w, NOT_A_CONTACT), w.newItemChoices().owners())
    }

    @Test
    fun theOwnersLabelIsOneSafeLine() = runBlocking<Unit> {
        val w = world()
        val raw = "Rob\u0600ert\u00A0\u00A0\u3000Example"
        assertEquals("Robert Example", ItemText.label(raw), "the rig: core's label of the name")
        w.rig.relabel(w.alice, w.bobId, raw)
        assertEquals(expected(w, ItemText.label(raw)), w.newItemChoices().owners())
    }

    private companion object {
        const val BOB_LABEL = "Robert Example"
        const val ALICE_NAME = "Alice Example"
        const val SERVER_NAME = "Family owner"
        const val LOOKALIKE = "F\u0430mily"
        const val CAROL = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
        const val CAROL_LABEL = "Carol Example"
    }
}
