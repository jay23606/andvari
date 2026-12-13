package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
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
 * A vault someone shares with this account, on Android's account screen, over the engine's fake: where the sender's
 * comparison codes were not compared on this account, the prompt draws a line of its own that says so, above Accept; a
 * compared sender's prompt draws no such line. Accepting stays the person's choice.
 */
class IncomingUncomparedAndroidTest {
    private fun at(): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** [label], a contact made on another device of the account and confirmed here, shares [name]. [compared]: that device compared codes with them. */
    private fun offered(api: FakeAppApi, m: TrustModel, label: String, name: String, compared: Boolean): AccountPrompt.IncomingVault {
        val sender = assertNotNull(api.script.otherDeviceAddsContact(label, "iPad"), "the bed: a contact")
        sender.compared = compared
        runBlocking { api.contacts.openContacts() }
        val row = assertNotNull(api.snapshot.account?.contacts, "the bed: contacts open").contacts.first { it.label == label }
        api.contacts.closeContacts()
        assertEquals(PlainResult.DONE, runBlocking { api.contacts.confirmOnThisDevice(row) }, "the bed: confirmed here")
        assertNotNull(api.script.contactSharesVault(sender, name), "the bed: shared")
        m.onSnapshot(api.snapshot)
        return assertNotNull(incoming(api).firstOrNull { it.vaultName == name }, "an invitation to $name is on show")
    }

    private fun incoming(api: FakeAppApi) = assertNotNull(api.snapshot.account).prompts.filterIsInstance<AccountPrompt.IncomingVault>()

    /** The incoming-vault branch of the account screen's prompts, as written. */
    private fun branch(): String {
        val f = File("src/main/kotlin/io/silencelen/andvari/app/trust/PeopleScreens.kt")
        assertTrue(f.isFile, "run from the module's own directory: ${f.absolutePath}")
        return f.readText().substringAfter("is AccountPrompt.IncomingVault -> {").substringBefore("\n        }")
    }

    @Test
    fun anUncomparedSendersPromptDrawsALineOfItsOwnAboveAccept() {
        val (api, m) = at()
        val p = offered(api, m, "Eli", "Holiday", compared = false)
        assertTrue(IncomingUncomparedAndroidSeam.promptSaysUncompared(p), "the prompt says Eli's codes were not compared")
        val mark = assertNotNull(IncomingUncomparedAndroidSeam.drawnMark(p), "the screen draws the state")
        assertTrue(mark.shown().isNotBlank(), "a line with words")
        assertNotEquals(promptLine(p).shown(), mark.shown(), "a line of its own, not the prompt's line again")
        val b = branch()
        val call = b.indexOf(IncomingUncomparedAndroidSeam.MARK_CALL)
        assertTrue(call >= 0, "the incoming-vault branch draws it: ${IncomingUncomparedAndroidSeam.MARK_CALL}")
        val accept = b.indexOf("CopyKey.INCOMING_ACCEPT")
        assertTrue(accept >= 0, "the bed: Accept is in the branch")
        assertTrue(call < accept, "above Accept")
    }

    @Test
    fun controlAComparedSendersPromptDrawsNoSuchLine() {
        val (api, m) = at()
        val p = offered(api, m, "Fay", "Garden", compared = true)
        assertFalse(IncomingUncomparedAndroidSeam.promptSaysUncompared(p), "a compared sender: nothing said of it")
        assertNull(IncomingUncomparedAndroidSeam.drawnMark(p), "no line for it")
    }

    @Test
    fun controlAcceptingAnUncomparedSendersVaultStaysThePersonsChoice() {
        val (api, m) = at()
        val p = offered(api, m, "Eli", "Holiday", compared = false)
        m.run({ vaults.acceptIncoming(p) })
        m.onSnapshot(api.snapshot)
        assertTrue(incoming(api).none { it.vaultName == "Holiday" }, "the line is gone")
        assertNotNull(assertNotNull(api.snapshot.account).vaults.firstOrNull { it.name == "Holiday" }, "the vault is listed")
        assertNull(m.saidOn(api.snapshot), "nothing refused")
    }
}
