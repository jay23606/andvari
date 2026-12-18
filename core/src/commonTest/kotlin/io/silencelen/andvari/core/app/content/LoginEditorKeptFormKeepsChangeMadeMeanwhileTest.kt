package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.edited
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import io.silencelen.andvari.core.app.content.OpenedRevisionSeam as S

/**
 * The login editor, as [NoteAndCardEditorsKeepChangeMadeMeanwhileTest] has the note and card editors, with a kept form
 * ([VaultContent.keptLoginForm]: the password held kept, never read) opened at an older revision than the editor's
 * draft. The form opens; the account's other device changes the login's user name, and the change reaches this device
 * by a sync; only then does the draft open, at the newer revision. The person renames the login and saves the form,
 * which still holds the user name it read as it opened. The save goes from the older revision, the form's: the server
 * meets the change as a conflict and keeps the other version as a conflict copy. Neither version is lost, and the
 * person is told the way a conflict copy is told. (A change to a field the form holds kept is refused at the save as
 * changed elsewhere, before any put, so the change made meanwhile here is to a field the form shows.)
 */
class LoginEditorKeptFormKeepsChangeMadeMeanwhileTest {
    private val bank = S.LoginValues("Bank", "ana", "pw-old1", listOf("https://bank.example.com"), "", "", false)
    private val theirUsername = "ana.work"
    private val myName = "Bank, home"

    @Test
    fun aUserNameChangedOnTheOtherDeviceWhileTheKeptFormWasOpen_isKeptBesideTheRename_whenTheDraftOpenedLater() = runBlocking<Unit> {
        val rig = OpenedRevisionRig()
        val id = rig.login(bank)
        val atForm = rig.serverRev(id)
        val form = assertNotNull(rig.here.keptLoginForm(id), "rig: the login's kept form opens")
        assertEquals(atForm, form.openedRev, "rig: the kept form opens at the revision the server holds now")
        assertEquals(setOf(SecretField.PASSWORD), form.keptFields, "rig: the form holds the password kept")

        rig.otherChangesLogin(id) { it.with(username = theirUsername) }
        rig.syncHere()
        assertEquals(theirUsername, rig.version(rig.here, id)?.username, "rig: the other device's change reached this device before the draft opened")
        assertEquals("ana", form.username, "rig: the form holds the user name it read as it opened")
        val atDraft = rig.serverRev(id)
        check(atDraft > atForm)
        // The editor's draft opens only now, at the newer revision this device holds.
        S.openEditor(rig.here, id)
        assertEquals(atDraft, rig.r.engine.item(id)?.rev, "rig: this device holds the newer revision as the draft opens")

        assertEquals(ActionResult.Ok, rig.here.saveLogin(id, form.edited(name = myName), null), "the save is taken")
        rig.settle()

        val put = assertNotNull(
            rig.r.server.pushes.flatten().firstOrNull { it.itemId == id && it.op == MutationOp.PUT && rig.r.pushedDoc(it).name == myName },
            "rig: the save's put reached the server",
        )
        assertEquals(
            atForm, put.baseItemRev,
            "the put goes from the revision the kept form was opened at ($atForm), not the one the draft opened on ($atDraft)",
        )
        rig.assertNeitherLost(
            id,
            "the other device's user name", { it.username == theirUsername },
            "the name saved here", { it.name == myName },
        )
    }
}
