package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import io.silencelen.andvari.core.app.content.OpenedRevisionSeam as S

/**
 * The put an editor's save makes goes from the revision the editor OPENED ON, never from the one the device holds at the
 * save. Read where the engine keeps it: the put waiting in this device's queue (the server is out of reach at the save).
 * When it is sent, the change made meanwhile meets the conflict handling and neither version is lost.
 */
class EditorPutGoesFromOpenedRevisionTest {
    private val bank = S.LoginValues("Bank", "ana", "pw-old1", listOf("https://bank.example.com"), "", "", false)
    private val theirPassword = "pw-new2"
    private val myUsername = "ana.home"

    @Test
    fun thePutOfASaveOverAChangeSyncedInMeanwhile_goesFromTheRevisionTheEditorOpenedOn() = runBlocking<Unit> {
        val rig = OpenedRevisionRig()
        val id = rig.login(bank)
        val atOpen = rig.serverRev(id)
        val opening = S.openEditor(rig.here, id)
        val shown = rig.loginShown(rig.here, id)

        rig.otherChangesLogin(id) { it.with(password = theirPassword) }
        rig.syncHere()
        assertEquals(theirPassword, rig.version(rig.here, id)?.password, "rig: the other device's change reached this device before the save")
        val heldAtSave = rig.serverRev(id)
        check(heldAtSave > atOpen)

        rig.offline(true)
        assertEquals(ActionResult.Ok, S.saveLogin(rig.here, opening, shown.with(username = myUsername)), "the save waits in the queue")
        assertEquals(
            atOpen, S.queuedBase(rig.cache, id),
            "the put goes from the revision the editor opened on ($atOpen), not the one held at the save ($heldAtSave)",
        )

        rig.offline(false)
        rig.settle()
        rig.assertNeitherLost(
            id,
            "the other device's password", { it.password == theirPassword },
            "the user name saved here", { it.username == myUsername },
        )
    }
}
