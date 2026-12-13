package io.silencelen.andvari.core.iphone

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
 * The iPhone's People rows and vault rows, as the apps': a contact no tap can make current here gets no confirm press,
 * only its chip and detail; a vault shared by a contact this build can't check says so, with no confirm and no name.
 */
class IphoneContactsNoTapClearsTest {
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

        assertFalse(IphonePeopleRows.offersConfirm(newer))
        assertEquals(ContactWords.NEEDS_NEWER, IphonePeopleRows.chip(newer)?.shown())
        assertEquals(ContactWords.NEEDS_NEWER_DETAIL, IphonePeopleRows.detail(newer)?.shown())

        assertFalse(IphonePeopleRows.offersConfirm(again))
        assertEquals(ContactWords.LINK_AGAIN, IphonePeopleRows.chip(again)?.shown())
        assertEquals(ContactWords.LINK_AGAIN_DETAIL.replace("{0}", "Eli"), IphonePeopleRows.detail(again)?.shown())

        assertTrue(IphonePeopleRows.offersConfirm(notHere))
        assertNull(IphonePeopleRows.chip(notHere))
        assertNull(IphonePeopleRows.detail(notHere))
    }

    @Test fun aVaultFromAContactThisBuildCantCheckSaysSoWithNoConfirmAndNoName() {
        val app = FakeScenes.at(FakeScene.VAULT_STATES)
        val fen = assertNotNull(app.script.otherDeviceAddsContact("Fen", "iPad"))
        val vault = assertNotNull(app.script.needsNewerContactSharesVault(fen, "Garden"))
        val row = assertNotNull(app.snapshot.account).vaults.single { it.vaultId == vault.vaultId }
        assertEquals(VaultLogState.NEEDS_NEWER, row.log)
        assertEquals(needsNewerVaultLine, IphoneSharingRows.logStateLine(row)?.shown())
        assertNull(row.senderToConfirm, "no confirm press: nobody to confirm")
        assertNull(row.name)
    }
}
