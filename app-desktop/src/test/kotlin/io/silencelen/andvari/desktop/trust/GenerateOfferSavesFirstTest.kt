package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.desktop.trust.EditorGenerateRig.Bed
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.NOTES
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.OLD_PW
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.URIS
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.Watched
import io.silencelen.andvari.desktop.trust.EditorGenerateSeam.Next
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.items.ItemFailure
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Vault health's offer of a new password, on the computer, saves the new password first: through the editor's own save
 * (an edit of the same login, every other field kept), before any step is shown. A save that reached the server shows the
 * step that says it is saved and to change it on the site; a save that waits shows its waiting outcome and never that
 * saved-first line; a failed save shows its own failure and never a step about the site. Once the save is made the
 * offer makes no report of unsaved work of its own. Run through [EditorGenerateSeam.takeGenerateOffer] over the fake content; read through
 * the content's calls, its answers and the steps by kind, never through a sentence.
 */
class GenerateOfferSavesFirstTest {
    private class Ran(val bed: Bed, val w: Watched, val events: List<String>, val shown: List<Next>, val reports: List<Boolean>) {
        val save: EditorGenerateRig.LoginSave get() = assertNotNull(w.saves.singleOrNull(), "the offer saves the login once, through saveLogin: $events")
    }

    /** The offer taken over a fresh bed, after [before] set the pretend server up. */
    private fun take(before: (FakeVaultContent) -> Unit = {}): Ran {
        val bed = Bed(offerOpen = true)
        before(bed.fake)
        val events = ArrayList<String>()
        val reports = EditorGenerateRig.reportsInto(events)
        val w = Watched(EditorGenerateSeam.reporting(bed.fake, reports), events)
        val shown = ArrayList<Next>()
        runBlocking {
            EditorGenerateSeam.takeGenerateOffer(w, bed.bank) {
                events += "shown " + it.name
                shown += it
            }
        }
        return Ran(bed, w, events, shown, reports)
    }

    // ---- the offer saves first ----

    @Test
    fun theOfferSavesTheNewPasswordBeforeItShowsAnyStep() {
        val r = take()
        val save = r.save
        assertEquals(r.bed.bank, save.itemId, "an edit of the offered login, never a new item")
        assertEquals(FakeVaultContent.PERSONAL_VAULT_ID, save.vaultId, "bound to the vault the login is in, as an edit's Save is")
        val generated = assertNotNull(r.w.generated.lastOrNull(), "a password was generated through the content: ${r.events}")
        assertEquals(generated, save.input.password, "what is saved is the password generated")
        assertNotEquals(OLD_PW, generated, "control: a new password")
        assertEquals(generated, r.bed.fake.revealSecret(r.bed.bank, SecretField.PASSWORD), "the login's saved password is the new one")
        val answered = r.events.indexOf("save answered")
        val firstShown = r.events.indexOfFirst { it.startsWith("shown ") }
        assertTrue(firstShown >= 0, "a step is shown: ${r.events}")
        assertTrue(answered in 0 until firstShown, "no step is shown before the save answered: ${r.events}")
    }

    @Test
    fun theOffersSaveChangesThePasswordAloneAndKeepsEveryOtherField() {
        val r = take()
        assertNotEquals(OLD_PW, r.bed.fake.revealSecret(r.bed.bank, SecretField.PASSWORD), "the offer saved a new password")
        val d = assertNotNull(r.bed.fake.itemDetail(r.bed.bank), "the login is still there")
        assertEquals("Bank", d.name)
        assertEquals("ana", d.username)
        assertEquals(URIS, d.uris, "both web addresses kept, the one the editor does not show too")
        assertTrue(d.favorite, "still a favourite")
        assertEquals(NOTES, r.bed.fake.revealSecret(r.bed.bank, SecretField.NOTES), "the notes kept")
        assertEquals(1, r.bed.fake.state.items.size, "no other item was made")
    }

    // ---- the step after the save, by its outcome ----

    @Test
    fun aSaveThatReachedTheServerShowsTheSavedLineAndTheSiteStep() {
        val r = take()
        assertEquals(listOf(Next.SAVED_THEN_SITE), r.shown, "a save that reached the server: the saved-first line, then the site step: ${r.events}")
        assertEquals(ActionResult.Ok, r.save.result, "control: the save was made")
        assertNotEquals(ContentNoticeKind.QUEUED, r.save.noticeKind, "control: the save reached the server, it does not wait")
    }

    @Test
    fun aSaveThatWaitsOfflineShowsItsWaitingOutcomeAndNeverTheSavedLine() {
        val r = take { it.setOffline(true) }
        assertEquals(1, r.shown.size, "one step: ${r.events}")
        assertTrue(
            r.shown.single() == Next.WAITING || r.shown.single() == Next.WAITING_THEN_SITE,
            "a save that waits: its waiting outcome (the site step may follow it), never the saved-first line: ${r.events}",
        )
        assertEquals(ActionResult.Ok, r.save.result, "control: the save was taken")
        assertEquals(ContentNoticeKind.QUEUED, r.save.noticeKind, "control: the save waits on this computer")
        assertEquals(r.w.generated.lastOrNull(), r.save.input.password, "what waits is the password generated")
    }

    @Test
    fun aFailedSaveShowsItsOwnFailureAndNeverTheSiteStep() {
        val r = take { it.failNextWith(ItemFailure.Refused("forbidden", 403)) }
        assertTrue(Next.FAILED in r.shown, "a failed save shows its own failure: ${r.events}")
        assertFalse(Next.SAVED_THEN_SITE in r.shown || Next.WAITING_THEN_SITE in r.shown, "never a step about the site after a failed save: ${r.events}")
        assertIs<ActionResult.Failed>(r.save.result, "control: the save failed")
        assertEquals(OLD_PW, r.bed.fake.revealSecret(r.bed.bank, SecretField.PASSWORD), "control: the login keeps its password")
    }

    // ---- the offer makes no report of unsaved work of its own ----

    private fun assertNoReportOfItsOwnAfterTheSave(r: Ran, what: String) {
        val answered = r.events.lastIndexOf("save answered")
        assertTrue(answered >= 0, "$what: control: the save answered: ${r.events}")
        val after = r.events.drop(answered + 1).filter { it.startsWith("reported ") }
        assertEquals(emptyList(), after, "$what: no report of unsaved work after the save, so an editor open meanwhile keeps its own mark: ${r.events}")
    }

    @Test
    fun theOffersSaveThatReachedTheServerMakesNoReportOfItsOwn() {
        assertNoReportOfItsOwnAfterTheSave(take(), "a save that reached the server")
    }

    @Test
    fun theOffersSaveThatWaitsMakesNoReportOfItsOwn() {
        assertNoReportOfItsOwnAfterTheSave(take { it.setOffline(true) }, "a save that waits, kept on this computer")
    }
}
