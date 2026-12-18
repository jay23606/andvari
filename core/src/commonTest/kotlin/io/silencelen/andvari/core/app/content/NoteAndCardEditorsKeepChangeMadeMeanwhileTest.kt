package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import io.silencelen.andvari.core.app.content.OpenedRevisionSeam as S

/**
 * The note editor and the card editor, one case each: a secret changed on the other device while this device's editor
 * was open (a note's text, a card's number) reaches this device by a sync; the person then changes another field and
 * saves. Neither change is lost, and the person is told the way a conflict copy is told.
 */
class NoteAndCardEditorsKeepChangeMadeMeanwhileTest {
    @Test
    fun aNotesTextChangedOnTheOtherDeviceWhileTheEditorWasOpen_isKeptBesideTheRename() = runBlocking<Unit> {
        val rig = OpenedRevisionRig()
        val id = rig.note(S.NoteValues("Door codes", "front 1234", false))
        val atOpen = rig.serverRev(id)
        val opening = S.openEditor(rig.here, id)
        val shown = rig.noteShown(rig.here, id)

        rig.otherChangesNote(id) { it.with(text = "front 5678") }
        rig.syncHere()
        assertEquals("front 5678", rig.version(rig.here, id)?.notes, "rig: the other device's change reached this device before the save")
        check(rig.serverRev(id) > atOpen)

        assertEquals(ActionResult.Ok, S.saveNote(rig.here, opening, shown.with(name = "Door codes, house")), "the save is taken")
        rig.settle()

        rig.assertNeitherLost(
            id,
            "the other device's text", { it.notes == "front 5678" },
            "the name saved here", { it.name == "Door codes, house" },
        )
    }

    @Test
    fun aCardNumberChangedOnTheOtherDeviceWhileTheEditorWasOpen_isKeptBesideTheEdit() = runBlocking<Unit> {
        val rig = OpenedRevisionRig()
        val id = rig.card(S.CardValues("Visa card", "Ana Example", "4242424242424242", "07", "2031", "123", "10115", "", false))
        val atOpen = rig.serverRev(id)
        val opening = S.openEditor(rig.here, id)
        val shown = rig.cardShown(rig.here, id)

        rig.otherChangesCard(id) { it.with(number = "5555555555554444") }
        rig.syncHere()
        assertEquals("5555555555554444", rig.version(rig.here, id)?.cardNumber, "rig: the other device's change reached this device before the save")
        check(rig.serverRev(id) > atOpen)

        assertEquals(ActionResult.Ok, S.saveCard(rig.here, opening, shown.with(postalCode = "10117")), "the save is taken")
        rig.settle()

        rig.assertNeitherLost(
            id,
            "the other device's card number", { it.cardNumber == "5555555555554444" },
            "the postal code saved here", { it.postalCode == "10117" },
        )
    }
}
