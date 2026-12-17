package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.Bed
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.OLD_PW
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.Watched
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.showing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * On the computer's drawn vault page: the press of vault health's offer of a new password saves it (the screen runs the
 * same offer the seam names, not only a function beside it); and the item editor reports its unsaved work to the content
 * (true once a field is typed in or a password generated; false once it is saved or discarded; nothing on opening), so
 * that a lock can say what it cut short. Reports are read through [EditorGenerateSeam.reporting]: the one Boolean, never
 * a value. Pressed and typed into through the nodes' own actions, found by the app's own labels.
 */
class EditorReportsUnsavedWorkTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val add = UiText.ph(Placeholder.ITEM_ADD).shown()
    private val username = UiText.ph(Placeholder.ITEM_USERNAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val generate = UiText.ph(Placeholder.ITEM_GENERATE).shown()
    private val cancel = UiText.ph(Placeholder.EDITOR_CANCEL).shown()
    private val discard = UiText.ph(Placeholder.EDITOR_DISCARD).shown()

    private class On(val bed: Bed, val w: Watched, val events: List<String>, val reports: List<Boolean>, val d: RestoreTestKit.Drawn)

    /** The vault page drawn over a fresh bed ([offerOpen] as [Bed] takes it); [block] runs on it, and the drawing is closed after. */
    private fun on(offerOpen: Boolean, block: (On) -> Unit) {
        val bed = Bed(offerOpen)
        val events = ArrayList<String>()
        val reports = EditorGenerateRig.reportsInto(events)
        val w = Watched(EditorGenerateSeam.reporting(bed.fake, reports), events)
        val m = EditorGenerateRig.model(w)
        val d = RestoreTestKit.Drawn { VaultItemsSection(m) }
        try {
            block(On(bed, w, events, reports, d))
        } finally {
            d.close()
        }
    }

    /** The login's row pressed, then its Edit: the login's editor open. */
    private fun On.openTheLoginsEditor() {
        assertTrue("Bank" in showing(d, "Bank"), "control: the login is listed: ${d.lines()}")
        assertTrue(d.press("Bank"), "its row opens it")
        assertTrue(edit in showing(d, edit), "control: Edit is drawn: ${d.lines()}")
        assertTrue(d.press(edit), "Edit takes the press")
        assertTrue(save in showing(d, save), "control: the login's editor is open: ${d.lines()}")
    }

    @Test
    fun theOffersPressOnTheScreenSavesTheNewPassword() {
        on(offerOpen = true) { o ->
            assertTrue(newPassword in showing(o.d, newPassword), "control: vault health's offer is on show: ${o.d.lines()}")
            assertTrue(o.d.press(newPassword), "the offer takes the press")
            o.d.lines()
            val s = assertNotNull(o.w.saves.singleOrNull(), "the press saves the login once, through saveLogin: ${o.events}")
            assertEquals(o.bed.bank, s.itemId, "an edit of the offered login")
            assertEquals(o.w.generated.lastOrNull(), s.input.password, "what is saved is the password generated")
            val saved = o.bed.fake.revealSecret(o.bed.bank, SecretField.PASSWORD)
            assertNotEquals(OLD_PW, saved, "the login's saved password is a new one")
            assertEquals(s.input.password, saved, "the login's saved password is the one generated")
        }
    }

    @Test
    fun aTypedFieldReportsUnsavedWorkAndItsSaveReportsNone() {
        on(offerOpen = false) { o ->
            o.openTheLoginsEditor()
            assertFalse(true in o.reports, "an editor opened and not touched reports no unsaved work: ${o.reports}")
            assertTrue(o.d.type(username, "ana-2"), "the user name field takes typing")
            o.d.lines()
            assertEquals(true, o.reports.lastOrNull(), "a typed field reports unsaved work: ${o.reports}")
            assertTrue(o.d.press(save), "Save takes the press")
            o.d.lines()
            assertEquals("ana-2", o.bed.fake.itemDetail(o.bed.bank)?.username, "control: the drawn Save saved what was typed")
            assertEquals(false, o.reports.lastOrNull(), "once saved, no unsaved work: ${o.reports}")
        }
    }

    @Test
    fun aPasswordGeneratedInTheEditorReportsUnsavedWork() {
        on(offerOpen = false) { o ->
            assertTrue(add in showing(o.d, add), "control: the list offers a new login: ${o.d.lines()}")
            assertTrue(o.d.press(add), "it opens a new login's editor")
            assertTrue(generate in showing(o.d, generate), "control: the new login's editor is open with its Generate: ${o.d.lines()}")
            assertFalse(true in o.reports, "an editor opened and not touched reports no unsaved work: ${o.reports}")
            assertTrue(o.d.press(generate), "Generate takes the press")
            o.d.lines()
            assertTrue(o.w.generated.isNotEmpty(), "control: a password was generated: ${o.events}")
            assertEquals(true, o.reports.lastOrNull(), "a generated password is unsaved work: ${o.reports}")
        }
    }

    @Test
    fun aDiscardedEditReportsNoUnsavedWork() {
        on(offerOpen = false) { o ->
            o.openTheLoginsEditor()
            assertTrue(o.d.type(username, "ana-2"), "the user name field takes typing")
            o.d.lines()
            assertEquals(true, o.reports.lastOrNull(), "a typed field reports unsaved work: ${o.reports}")
            assertTrue(o.d.press(cancel), "Cancel takes the press")
            assertTrue(discard in showing(o.d, discard), "control: the question before the typed work is dropped is drawn: ${o.d.lines()}")
            assertTrue(o.d.pressLast(discard), "Discard takes the press")
            assertFalse(save in o.d.lines(), "control: the editor is closed: ${o.d.lines()}")
            assertEquals("ana", o.bed.fake.itemDetail(o.bed.bank)?.username, "control: nothing was saved")
            assertEquals(false, o.reports.lastOrNull(), "a discarded edit leaves no unsaved work: ${o.reports}")
        }
    }
}
