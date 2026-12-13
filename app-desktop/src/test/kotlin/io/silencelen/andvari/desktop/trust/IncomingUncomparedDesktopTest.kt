package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A vault someone shares with this account, on the desktop's invitation card, over the engine's fake: where the sender's
 * comparison codes were not compared on this account, the card draws a line of its own that says so, above Accept; a
 * compared sender's card draws no such line. Accepting stays the person's choice.
 */
class IncomingUncomparedDesktopTest {
    private fun at(): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** [label], a contact made on another device of the account and confirmed here, shares [name]. [compared]: that device compared codes with them. */
    private fun offered(api: FakeDesktopAppApi, m: TrustModel, label: String, name: String, compared: Boolean): AccountPrompt.IncomingVault {
        val sender = assertNotNull(api.script.otherDeviceAddsContact(label, "iPad"), "the bed: a contact")
        sender.compared = compared
        runBlocking { api.contacts.openContacts() }
        val row = assertNotNull(api.snapshot.account?.contacts, "the bed: contacts open").contacts.first { it.label == label }
        api.contacts.closeContacts()
        assertEquals(PlainResult.DONE, runBlocking { api.contacts.confirmOnThisDevice(row) }, "the bed: confirmed here")
        assertNotNull(api.script.contactSharesVault(sender, name), "the bed: shared")
        m.onSnapshot(api.snapshot)
        return assertNotNull(cards(api).firstOrNull { it.vaultName == name }, "an invitation to $name is on show")
    }

    private fun cards(api: FakeDesktopAppApi): List<AccountPrompt.IncomingVault> =
        assertNotNull(api.snapshot.account).prompts.filterIsInstance<AccountPrompt.IncomingVault>()

    /** The incoming-vault branch of the prompt card, as written. */
    private fun branch(): String {
        val f = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/PeopleScreens.kt")
        assertTrue(f.isFile, "run from the module's own directory: ${f.absolutePath}")
        return f.readText().substringAfter("is AccountPrompt.IncomingVault -> {").substringBefore("\n        }")
    }

    @Test
    fun anUncomparedSendersCardDrawsALineOfItsOwnAboveAccept() {
        val (api, m) = at()
        val p = offered(api, m, "Eli", "Holiday", compared = false)
        assertTrue(IncomingUncomparedDesktopSeam.promptSaysUncompared(p), "the prompt says Eli's codes were not compared")
        val mark = assertNotNull(IncomingUncomparedDesktopSeam.drawnMark(p), "the card draws the state")
        assertTrue(mark.shown().isNotBlank(), "a line with words")
        assertNotEquals(promptLine(p).shown(), mark.shown(), "a line of its own, not the card's head again")
        val b = branch()
        val call = b.indexOf(IncomingUncomparedDesktopSeam.MARK_CALL)
        assertTrue(call >= 0, "the incoming-vault branch draws it: ${IncomingUncomparedDesktopSeam.MARK_CALL}")
        val accept = b.indexOf("CopyKey.INCOMING_ACCEPT")
        assertTrue(accept >= 0, "the bed: Accept is in the branch")
        assertTrue(call < accept, "above Accept")
    }

    @Test
    fun controlAComparedSendersCardDrawsNoSuchLine() {
        val (api, m) = at()
        val p = offered(api, m, "Fay", "Garden", compared = true)
        assertFalse(IncomingUncomparedDesktopSeam.promptSaysUncompared(p), "a compared sender: nothing said of it")
        assertNull(IncomingUncomparedDesktopSeam.drawnMark(p), "no line for it")
    }

    @Test
    fun controlAcceptingAnUncomparedSendersVaultStaysThePersonsChoice() {
        val (api, m) = at()
        val p = offered(api, m, "Eli", "Holiday", compared = false)
        runBlocking { m.run({ vaults.acceptIncoming(p) }).join() }
        assertTrue(cards(api).none { it.vaultId == p.vaultId }, "the card is gone")
        assertEquals(1, assertNotNull(api.snapshot.account).vaults.count { it.name == "Holiday" }, "the vault is listed")
        assertNull(m.saidOn(api.snapshot), "nothing is said: it was done")
    }
}
