package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ask before an export, as the engine puts it on show: it carries the engine's export mark and the mark that its yes
 * opens no grace, on every platform, so that no app draws it as a show with the 30-second line. Nothing else about it
 * moves: it is still asked as a show of no one item, its yes covers that export only, and a show after it is asked.
 * A show's own ask carries neither: no export mark, and its yes opens the grace.
 */
class EngineExportAskMarkTest {
    private suspend fun world(platform: AppPlatform): Pair<AskWorld, AskWorld.Seeded> {
        val w = AskWorld(platform)
        w.start()
        w.signUp()
        return w to w.seed()
    }

    @Test fun anExportsAskCarriesTheExportMarkAndOpensNoGrace_onEveryPlatform() = runBlocking<Unit> {
        for (p in listOf(AppPlatform.ANDROID, AppPlatform.LINUX, AppPlatform.IOS)) {
            val (w, s) = world(p)
            val c = w.content
            assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "on $p: the export opens")
            val asked = w.asking()
            assertEquals(SecretUse.SHOW, asked.use, "on $p: still asked as a show, so every road that passes a show is unchanged")
            assertNull(asked.itemId, "on $p: of no one item")
            assertEquals(false, asked.turnsOnFingerprint, "on $p: not the turn-on ask")
            assertEquals(true, ExportAskMarkSeam.exportMark(asked), "on $p: the export's ask carries the export mark")
            assertEquals(false, ExportAskMarkSeam.opensGrace(asked), "on $p: and says its yes opens no grace")
            assertNull(c.backupFile(PHRASE, PHRASE), "on $p: no file before the yes")
            w.yes()
            assertNotNull(c.backupFile(PHRASE, PHRASE), "on $p: the yes covers this export's file")
            val shown = ArrayList<String?>()
            w.gate.requestSecret(s.loginId, SecretField.PASSWORD, SecretUse.SHOW) { shown += it }
            assertTrue(shown.isEmpty(), "on $p: the export's yes opened no grace: a show after it is asked")
            val show = w.asking()
            assertEquals(false, ExportAskMarkSeam.exportMark(show), "on $p: a show's ask carries no export mark")
            assertEquals(true, ExportAskMarkSeam.opensGrace(show), "on $p: and its yes opens the grace")
            w.gate.cancelAsk()
            assertEquals(listOf<String?>(null), shown, "on $p: its cancel hands nothing")
            c.closeExport()
        }
    }

    @Test fun aShowsAskCarriesNoExportMarkAndOpensTheGrace() = runBlocking<Unit> {
        for (p in listOf(AppPlatform.ANDROID, AppPlatform.LINUX, AppPlatform.IOS)) {
            val (w, s) = world(p)
            val got = w.request(s.loginId)
            assertTrue(got.values.isEmpty(), "on $p: asked first")
            val asked = w.asking()
            assertEquals(false, ExportAskMarkSeam.exportMark(asked), "on $p: no export mark")
            assertEquals(true, ExportAskMarkSeam.opensGrace(asked), "on $p: its yes opens the grace")
            w.yes()
            assertEquals(1, got.values.size, "on $p: the value once, after the yes")
            w.request(s.loginId)
            w.noAsk("on $p: inside the grace nothing is asked")
        }
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
    }
}
