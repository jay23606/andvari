package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.EditorGenerateRig.Bed
import io.silencelen.andvari.app.trust.EditorGenerateRig.OLD_PW
import io.silencelen.andvari.app.trust.EditorGenerateRig.OnScreen
import io.silencelen.andvari.app.trust.EditorGenerateRig.Watched
import io.silencelen.andvari.core.app.SecretField
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * On the phone's drawn vault screens: the press of vault health's offer of a new password saves it (the screen runs the
 * same offer the seam names, not only a function beside it); and the item editor reports its unsaved work to the content
 * (true once a field is typed in or a password generated, false once it is saved; nothing on opening), so that a lock
 * can say what it cut short. Reports are read through [EditorGenerateSeam.reporting]: the one Boolean, never a value.
 * Pressed and typed into through the nodes' own actions, found by the app's own labels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class EditorReportsUnsavedWorkTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val username = UiText.ph(Placeholder.ITEM_USERNAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val generate = UiText.ph(Placeholder.ITEM_GENERATE).shown()

    private class On(val bed: Bed, val w: Watched, val events: List<String>, val reports: List<Boolean>, val screen: OnScreen)

    /** The vault drawn over a fresh bed ([offerOpen] as [Bed] takes it), opened on what [first] names for the login's id. */
    private fun drawn(offerOpen: Boolean, first: (String) -> FirstVaultView?): On {
        val bed = Bed(offerOpen)
        val events = ArrayList<String>()
        val reports = EditorGenerateRig.reportsInto(events)
        val w = Watched(EditorGenerateSeam.reporting(bed.fake, reports), events)
        val screen = OnScreen(EditorGenerateRig.model(w), first(bed.bank))
        return On(bed, w, events, reports, screen)
    }

    @Test
    fun theOffersPressOnTheScreenSavesTheNewPassword() {
        val o = drawn(offerOpen = true) { null }
        assertTrue(newPassword in o.screen.lines(), "control: vault health's offer is on show: ${o.screen.lines()}")
        assertTrue(o.screen.press(newPassword), "the offer takes the press")
        val s = assertNotNull(o.w.saves.singleOrNull(), "the press saves the login once, through saveLogin: ${o.events}")
        assertEquals(o.bed.bank, s.itemId, "an edit of the offered login")
        assertEquals(o.w.generated.lastOrNull(), s.input.password, "what is saved is the password generated")
        val saved = o.bed.fake.revealSecret(o.bed.bank, SecretField.PASSWORD)
        assertNotEquals(OLD_PW, saved, "the login's saved password is a new one")
        assertEquals(s.input.password, saved, "the login's saved password is the one generated")
    }

    @Test
    fun aTypedFieldReportsUnsavedWorkAndItsSaveReportsNone() {
        val o = drawn(offerOpen = false) { FirstVaultView(editKind = "login", editItem = it) }
        assertTrue(save in o.screen.lines(), "control: the login's editor is open: ${o.screen.lines()}")
        assertFalse(true in o.reports, "an editor opened and not touched reports no unsaved work: ${o.reports}")
        assertTrue(o.screen.type(username, "ana-2"), "the user name field takes typing")
        assertEquals(true, o.reports.lastOrNull(), "a typed field reports unsaved work: ${o.reports}")
        assertTrue(o.screen.press(save), "Save takes the press")
        assertEquals("ana-2", o.bed.fake.itemDetail(o.bed.bank)?.username, "control: the drawn Save saved what was typed")
        assertEquals(false, o.reports.lastOrNull(), "once saved, no unsaved work: ${o.reports}")
    }

    @Test
    fun aPasswordGeneratedInTheEditorReportsUnsavedWork() {
        val o = drawn(offerOpen = false) { FirstVaultView(editKind = "login") }
        assertTrue(generate in o.screen.lines(), "control: a new login's editor is open with its Generate: ${o.screen.lines()}")
        assertFalse(true in o.reports, "an editor opened and not touched reports no unsaved work: ${o.reports}")
        assertTrue(o.screen.press(generate), "Generate takes the press")
        assertTrue(o.w.generated.isNotEmpty(), "control: a password was generated: ${o.events}")
        assertEquals(true, o.reports.lastOrNull(), "a generated password is unsaved work: ${o.reports}")
    }
}
