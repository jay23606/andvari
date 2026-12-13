package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.IncomingUncomparedSeam
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The iPhone's rows for a vault someone shares with this account, over the engine's fake: where the sender's comparison
 * codes were not compared on this account, the offer draws a row that says so, before Accept; a compared sender's offer
 * draws no such row. Accept and Decline stay.
 */
class IphoneIncomingUncomparedTest {
    private class Bed {
        val crashes = Crashes()
        val api: FakeAppApi = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        /**
         * [label], a contact made on another device of the account and confirmed on this one, shares [name]. [compared]:
         * that device compared codes with them.
         */
        fun offered(label: String, name: String, compared: Boolean): AccountPrompt.IncomingVault {
            val sender = assertNotNull(api.script.otherDeviceAddsContact(label, "iPad"), "the bed: a contact")
            sender.compared = compared
            runBlocking { api.contacts.openContacts() }
            val row = assertNotNull(api.snapshot.account?.contacts, "the bed: contacts open").contacts.first { it.label == label }
            api.contacts.closeContacts()
            assertEquals(PlainResult.DONE, runBlocking { api.contacts.confirmOnThisDevice(row) }, "the bed: confirmed here")
            assertNotNull(api.script.contactSharesVault(sender, name), "the bed: shared")
            m.onSnapshot(api.snapshot)
            return assertNotNull(
                api.snapshot.account?.prompts.orEmpty().filterIsInstance<AccountPrompt.IncomingVault>().firstOrNull { it.vaultName == name },
                "an offer of $name is on show",
            )
        }

        fun rows(p: AccountPrompt.IncomingVault): List<IphoneRow> {
            val drawn = IphoneSharingRows.incomingRows(IphoneForm(m, null, {}, {}), p, true, screens.actions)
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(drawn) { out += it } }
        }
    }

    @Test
    fun anUncomparedSendersOfferDrawsTheRowThatSaysSoBeforeAccept() {
        val b = Bed()
        val p = b.offered("Eli", "Holiday", compared = false)
        assertTrue(IncomingUncomparedSeam.saysUncompared(p), "the prompt says Eli's codes were not compared")
        val rows = b.rows(p)
        val marks = rows.filter { IphoneIncomingUncomparedSeam.isMark(it) }
        assertEquals(1, marks.size, "one row says it: ${rows.map { it.id }}")
        val mark = marks.single()
        val accept = rows.indexOfFirst { it.id.endsWith(".${IphoneSharingRows.INCOMING_ACCEPT}") }
        assertTrue(accept >= 0, "Accept is drawn: ${rows.map { it.id }}")
        assertTrue(rows.indexOf(mark) < accept, "before Accept: ${rows.map { it.id }}")
        assertTrue(rows.any { it.id.endsWith(".${IphoneSharingRows.INCOMING_DECLINE}") }, "Decline is drawn")
        assertFalse("Eli" in mark.id || "Holiday" in mark.id, "the row's id carries neither the label nor the name: ${mark.id}")
        b.crashes.none()
    }

    @Test
    fun controlAComparedSendersOfferDrawsNoSuchRow() {
        val b = Bed()
        val p = b.offered("Fay", "Garden", compared = true)
        assertFalse(IncomingUncomparedSeam.saysUncompared(p), "a compared sender: nothing said of it")
        val rows = b.rows(p)
        assertTrue(rows.none { IphoneIncomingUncomparedSeam.isMark(it) }, "no row says it: ${rows.map { it.id }}")
        assertTrue(rows.any { it.id.endsWith(".${IphoneSharingRows.INCOMING_ACCEPT}") }, "Accept is drawn")
        b.crashes.none()
    }
}
