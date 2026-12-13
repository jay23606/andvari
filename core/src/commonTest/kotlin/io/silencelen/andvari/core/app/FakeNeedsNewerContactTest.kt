package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.link.ContactUse
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fake's contact whose record names a signature key this build cannot check, as the engine's: never prompted, no
 * tap makes them current, their row says how they stand, and a vault they share waits in its own state with no name
 * and no contact to confirm.
 */
class FakeNeedsNewerContactTest {
    private fun prompted(app: AppApi): List<String> = app.snapshot.account!!.prompts.flatMap { p ->
        when (p) {
            is AccountPrompt.NewPerson -> listOf(p.userId)
            is AccountPrompt.PeopleList -> p.people.map { it.userId }
            else -> emptyList()
        }
    }

    private fun row(app: AppApi, userId: String): ContactRow = app.snapshot.account!!.contacts!!.contacts.single { it.userId == userId }

    @Test fun theFakesNeedsNewerContactIsNeverPromptedNoTapMakesThemCurrentAndTheirVaultWaitsUnnamed() {
        val app = FakeScenes.at(FakeScene.VAULT_STATES)
        val fen = assertNotNull(app.script.otherDeviceAddsContact("Fen", "iPad"))
        val vault = assertNotNull(app.script.needsNewerContactSharesVault(fen, "Garden"))
        assertEquals(PlainResult.DONE, runBlocking { app.contacts.openContacts() }, "the rows are read with the contacts screen open")

        assertEquals(ContactUse.NEEDS_NEWER, row(app, fen.userId).use)
        assertFalse(row(app, fen.userId).currentHere)
        assertFalse(fen.userId in prompted(app), "a needs-newer contact is never prompted: ${prompted(app)}")
        assertEquals(PlainResult.FAILED, runBlocking { app.contacts.confirmOnThisDevice(row(app, fen.userId)) })
        assertEquals(ContactUse.NEEDS_NEWER, row(app, fen.userId).use)

        val v = app.snapshot.account!!.vaults.single { it.vaultId == vault.vaultId }
        assertEquals(VaultLogState.NEEDS_NEWER, v.log)
        assertNull(v.senderToConfirm)
        assertNull(v.name)
        assertNull(assertIs<PersonName.Unverified>(v.sharedBy).serverName)
        assertTrue(app.snapshot.account!!.prompts.filterIsInstance<AccountPrompt.IncomingVault>().none { it.vaultId == vault.vaultId })
    }

    /** The control: the scene's link-again contact says so on its row, and one merely not current here says that. */
    @Test fun theFakesRowsSayHowEachContactStands() {
        val app = FakeScenes.at(FakeScene.VAULT_STATES)
        assertEquals(PlainResult.DONE, runBlocking { app.contacts.openContacts() }, "the rows are read with the contacts screen open")
        val all = app.snapshot.account!!.contacts!!.contacts
        assertEquals(ContactUse.LINK_AGAIN, all.single { it.label == "Eli" }.use)
        assertEquals(ContactUse.NOT_CURRENT, all.single { it.label == "Dee" }.use)
    }
}
