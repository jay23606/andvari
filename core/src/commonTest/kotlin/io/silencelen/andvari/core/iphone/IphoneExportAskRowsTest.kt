package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.engine.AskWorld
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The ask before an export, as the iPhone draws it over the real engine: its own title, which says export, and no
 * 30-second line under it, since its yes covers that export only. A show's ask beside it keeps its title and its line.
 */
class IphoneExportAskRowsTest {
    /** The iPhone's model and screens over the real engine on the iPhone, signed up with the vault open and seeded. */
    private class Bed(val w: AskWorld, val seeded: AskWorld.Seeded) {
        val crashes = Crashes()
        val m = model(w.app, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        fun seen() = m.onSnapshot(w.app.snapshot)

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

        fun panel(): IphoneRow.Ask = assertNotNull(all().filterIsInstance<IphoneRow.Ask>().singleOrNull { it.id == IphoneAskAgainRows.PANEL }, "the ask's sheet stands")
    }

    private fun bed(): Bed = runBlocking {
        val w = AskWorld(AppPlatform.IOS)
        w.start()
        w.signUp()
        Bed(w, w.seed()).also {
            assertEquals(AppPhase.UNLOCKED, w.app.snapshot.phase)
            it.seen()
        }
    }

    private fun Any?.placeholder(): IphonePlaceholder = assertIs<IphoneText.Ph>(this).placeholder

    @Test
    fun anExportsAskHasTheExportTitleAndNoLine() {
        val b = bed()
        assertEquals(ActionResult.Ok, runBlocking { b.w.content.openExport(ExportKind.BACKUP) }, "the export opens")
        b.seen()
        val ask = b.panel()
        assertEquals(EXPORT_TITLE, ask.question.shown(), "the export's own title")
        assertEquals(listOf(IphoneAskAgainRows.FIELD), ask.body.map { it.id }, "no 30-second line: the export's yes opens no grace")
        assertTrue(b.all().none { it.id == IphoneAskAgainRows.LINE }, "the line is nowhere on the page")
        ask.no.tap.press(emptyMap())
        b.seen()
        b.crashes.none()
    }

    @Test
    fun aShowsAskBesideItKeepsItsTitleAndItsLine() {
        val b = bed()
        b.w.gate.requestSecret(b.seeded.loginId, SecretField.PASSWORD, SecretUse.SHOW) {}
        b.seen()
        val ask = b.panel()
        assertEquals(IphonePlaceholder.ASK_TITLE_SHOW, ask.question.placeholder())
        assertEquals(listOf(IphoneAskAgainRows.LINE, IphoneAskAgainRows.FIELD), ask.body.map { it.id })
        assertEquals(IphonePlaceholder.ASK_LINE, assertIs<IphoneRow.Line>(ask.body[0]).text.placeholder())
        ask.no.tap.press(emptyMap())
        b.seen()
        b.crashes.none()
    }

    private companion object {
        /** Entry 100-2's title, word for word. */
        const val EXPORT_TITLE = "Confirm it's you to export this"
    }
}
