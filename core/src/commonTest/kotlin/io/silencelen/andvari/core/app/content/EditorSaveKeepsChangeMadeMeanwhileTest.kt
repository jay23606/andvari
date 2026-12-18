package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import io.silencelen.andvari.core.app.content.OpenedRevisionSeam as S

/**
 * A login's editor is open on this device while the account's other device changes the login's password, and that change
 * reaches this device by a sync. The person then changes the user name in the editor and saves. The editor's values are
 * the ones it read as it opened, the old password among them. Neither change may be lost: the other device's password
 * is still the item's, or it is in a conflict copy the person can see on both devices, the edit is kept, and the person
 * is told the way a conflict copy is told. With no change meanwhile the same save is a plain save: no copy, nothing told.
 */
class EditorSaveKeepsChangeMadeMeanwhileTest {
    private val bank = S.LoginValues("Bank", "ana", "pw-old1", listOf("https://bank.example.com"), "", "", false)
    private val theirPassword = "pw-new2"
    private val myUsername = "ana.home"

    @Test
    fun aPasswordChangedOnTheOtherDeviceWhileTheEditorWasOpen_isKeptBesideTheEdit_andThePersonIsTold() = runBlocking<Unit> {
        val rig = OpenedRevisionRig()
        val id = rig.login(bank)
        val atOpen = rig.serverRev(id)
        val opening = S.openEditor(rig.here, id)
        val shown = rig.loginShown(rig.here, id)

        rig.otherChangesLogin(id) { it.with(password = theirPassword) }
        rig.syncHere()
        assertEquals(theirPassword, rig.version(rig.here, id)?.password, "rig: the other device's change reached this device before the save")
        assertEquals("pw-old1", shown.password, "rig: the editor holds what it read as it opened")
        check(rig.serverRev(id) > atOpen)

        assertEquals(ActionResult.Ok, S.saveLogin(rig.here, opening, shown.with(username = myUsername)), "the save is taken")
        rig.settle()

        rig.assertNeitherLost(
            id,
            "the other device's password", { it.password == theirPassword },
            "the user name saved here", { it.username == myUsername },
        )
    }

    @Test
    fun withNoChangeMeanwhile_theSameSaveIsAPlainSave_noCopyAndNothingTold() = runBlocking<Unit> {
        val rig = OpenedRevisionRig()
        val id = rig.login(bank)
        val opening = S.openEditor(rig.here, id)
        val shown = rig.loginShown(rig.here, id)

        assertEquals(ActionResult.Ok, S.saveLogin(rig.here, opening, shown.with(username = myUsername)), "the save is taken")
        rig.settle()

        rig.assertPlainSave(id, "the user name saved here and the password it had") { it.username == myUsername && it.password == "pw-old1" }
    }

    @Test
    fun withNoChangeMeanwhile_aSaveThatWaitsOffline_goesFromTheRevisionOpened_andIsAPlainSaveWhenSent() = runBlocking<Unit> {
        val rig = OpenedRevisionRig()
        val id = rig.login(bank)
        val atOpen = rig.serverRev(id)
        val opening = S.openEditor(rig.here, id)
        val shown = rig.loginShown(rig.here, id)

        rig.offline(true)
        assertEquals(ActionResult.Ok, S.saveLogin(rig.here, opening, shown.with(username = myUsername)), "the save waits in the queue")
        assertEquals(atOpen, S.queuedBase(rig.cache, id), "the waiting put goes from the revision the editor opened on")
        rig.offline(false)
        rig.settle()

        rig.assertPlainSave(id, "the user name saved here and the password it had") { it.username == myUsername && it.password == "pw-old1" }
    }
}
