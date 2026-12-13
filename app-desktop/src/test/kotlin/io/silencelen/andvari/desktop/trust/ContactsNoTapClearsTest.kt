package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.link.ContactUse
import io.silencelen.andvari.core.client.link.ContactWords
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A contact no tap can make current here (this build can't check them, or they must be connected again) has no confirm
 * press on the People list: its row says how it stands and what to do. A vault shared by a contact this build can't
 * check says so, with no confirm press and no name.
 */
class ContactsNoTapClearsTest {
    private val needsNewerVaultLine =
        "Someone wants to share a vault with you, but they use something this version of andvari can't check yet, so it can't accept the vault. Update andvari."

    @Test fun peopleRowsOfferNoConfirmWhereNoTapCanMakeTheContactCurrent() {
        val app = FakeScenes.at(FakeScene.VAULT_STATES)
        val fen = assertNotNull(app.script.otherDeviceAddsContact("Fen", "iPad"))
        assertNotNull(app.script.needsNewerContactSharesVault(fen, "Garden"))
        assertEquals(PlainResult.DONE, runBlocking { app.contacts.openContacts() }, "the rows are read with the contacts screen open")
        val all =assertNotNull(assertNotNull(app.snapshot.account).contacts).contacts
        val newer = all.single { it.userId == fen.userId }
        val again = all.single { it.label == "Eli" }
        val notHere = all.single { it.label == "Dee" }
        assertEquals(ContactUse.NEEDS_NEWER, newer.use)
        assertEquals(ContactUse.LINK_AGAIN, again.use)

        assertFalse(offersConfirm(newer), "no confirm for a contact this build can't check")
        assertEquals(ContactWords.NEEDS_NEWER, contactChip(newer)?.shown())
        assertEquals(ContactWords.NEEDS_NEWER_DETAIL, contactDetail(newer)?.shown())

        assertFalse(offersConfirm(again), "no confirm for a contact to connect again")
        assertEquals(ContactWords.LINK_AGAIN, contactChip(again)?.shown())
        assertEquals(ContactWords.LINK_AGAIN_DETAIL.replace("{0}", "Eli"), contactDetail(again)?.shown())

        // The control: one merely not current here still offers the confirm, with no chip or detail.
        assertTrue(offersConfirm(notHere))
        assertNull(contactChip(notHere))
        assertNull(contactDetail(notHere))
    }

    @Test fun aVaultFromAContactThisBuildCantCheckSaysSoWithNoConfirmAndNoName() {
        val app = FakeScenes.at(FakeScene.VAULT_STATES)
        val fen = assertNotNull(app.script.otherDeviceAddsContact("Fen", "iPad"))
        val vault = assertNotNull(app.script.needsNewerContactSharesVault(fen, "Garden"))
        val row = assertNotNull(app.snapshot.account).vaults.single { it.vaultId == vault.vaultId }
        assertEquals(VaultLogState.NEEDS_NEWER, row.log)
        assertEquals(needsNewerVaultLine, logStateLine(row)?.shown())
        assertNull(row.senderToConfirm, "no confirm press: nobody to confirm")
        assertNull(row.name)
        assertNull(linkAgainDetailLine(row))
    }
}
