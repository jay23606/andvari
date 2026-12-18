package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.UnlockForFilling
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.CopyDeletion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The engine's ask on the roads beside the one road: an earlier version that is not in the vault, a caught login the
 * real save queue holds, the one fill a fill unlock was started for, a fill on a computer, and the ask key going with
 * its account and its server.
 */
class EngineAskRoadsTest {
    private suspend fun world(platform: AppPlatform): Pair<AskWorld, AskWorld.Seeded> {
        val w = AskWorld(platform)
        w.start()
        w.signUp()
        return w to w.seed()
    }

    @Test fun aVersionThatIsNotInTheVaultAnswersNull_afterTheAskAndInsideTheGrace() = runBlocking<Unit> {
        for (p in listOf(AppPlatform.ANDROID, AppPlatform.LINUX)) {
            val (w, s) = world(p)
            w.content.openItemHistory(s.loginId)
            val missing = s.oldRev + 1_000_000L
            val asked = ArrayList<String?>()
            w.gate.requestHistoryPassword(s.loginId, missing, SecretUse.SHOW) { asked += it }
            assertTrue(asked.isEmpty(), "on $p: nothing before the yes")
            assertEquals(SecretUse.SHOW, w.asking().use, "on $p: asked first")
            w.yes()
            assertEquals(listOf<String?>(null), asked, "on $p: a version not in the vault answers null, once")
            val inside = ArrayList<String?>()
            w.gate.requestHistoryPassword(s.loginId, missing, SecretUse.SHOW) { inside += it }
            assertEquals(listOf<String?>(null), inside, "on $p: inside the grace too, at once")
            w.noAsk("on $p: inside the grace nothing is asked")
            val listed = ArrayList<String?>()
            w.gate.requestHistoryPassword(s.loginId, s.oldRev, SecretUse.SHOW) { listed += it }
            assertEquals(1, listed.size, "on $p: the version in the vault answers once")
            assertTrue(listed.single() != null, "on $p: the version in the vault answers its password")
            w.content.closeItemHistory()
        }
    }

    @Test fun aCaughtLoginsPasswordComesFromTheRealSaveQueueOnlyAfterTheYes() = runBlocking<Unit> {
        val (w, _) = world(AppPlatform.ANDROID)
        val saveId = w.catchALogin()
        val got = ArrayList<String?>()
        w.gate.requestPendingSavePassword(saveId, SecretUse.SHOW) { got += it }
        assertTrue(got.isEmpty(), "nothing before the yes")
        val ask = w.asking()
        assertNull(ask.itemId, "a caught login is no item yet")
        assertEquals(SecretUse.SHOW, ask.use)
        w.yes()
        assertEquals(listOf<String?>(AskCanary.CAUGHT), got, "the queued password, once, after the yes")
        val other = ArrayList<String?>()
        w.gate.requestPendingSavePassword("not-a-save-of-the-queue", SecretUse.SHOW) { other += it }
        assertEquals(listOf<String?>(null), other, "a save the queue does not hold answers null")
        assertEquals(AskCanary.CAUGHT, w.content.pendingSavePassword(saveId), "inside the grace the content's road answers")
        w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
        assertNull(w.content.pendingSavePassword(saveId), "outside the grace the content's road answers nothing")
        w.noAsk("the content's road puts no ask on show")
    }

    @Test fun aFillUnlocksOneFillLapsesAfterThirtySeconds_andAComputerAsksNothingBeforeAFill() = runBlocking<Unit> {
        val (w, s) = world(AppPlatform.ANDROID)
        w.app.lock()
        val fill = assertNotNull(w.app as? UnlockForFilling)
        assertEquals(VaultUnlockResult.DONE, fill.unlockForFilling(assertNotNull(w.app.snapshot.locked), RestoredStopRig.STRONG, null))
        w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
        val late = ArrayList<FillCredential?>()
        w.app.fillOnePick(s.loginId) { late += it }
        assertTrue(late.isEmpty(), "a pick 30 s after the fill unlock is asked")
        assertEquals(SecretUse.FILL, w.asking().use)
        w.yes()
        assertEquals(AskCanary.PASSWORD, late.single()?.password, "after the yes, once")

        val (c, cs) = world(AppPlatform.LINUX)
        val picked = ArrayList<FillCredential?>()
        c.app.fillOnePick(cs.loginId) { picked += it }
        c.noAsk("a computer does not ask before a fill")
        assertEquals(AskCanary.PASSWORD, picked.single()?.password)
        assertEquals(AskCanary.PASSWORD, c.content.fillCredential(cs.loginId)?.password, "nor does its fill road")
    }

    @Test fun theAskKeyGoesWithTheAccountsRemovalAndWithAForgottenServer() = runBlocking<Unit> {
        val (w, _) = world(AppPlatform.ANDROID)
        val session = assertNotNull(w.app.keeper.session)
        val mine = "askAgain.publicKey.${session.origin} ${session.userId}"
        val other = "askAgain.publicKey.${session.origin} another-account"
        w.secure.set(mine, "kept")
        w.app.dropHeldBy(session.origin, session.userId, CopyRoad.Other(CopyDeletion.ACCOUNT_DELETED))
        assertNull(w.secure.get(mine), "the account's removal takes its ask key")
        w.secure.set(mine, "kept")
        w.secure.set(other, "kept")
        w.app.dropHeldAt(session.origin)
        assertNull(w.secure.get(mine), "a forgotten server takes the ask key of its account")
        assertNull(w.secure.get(other), "and of every other account kept there")
    }

    @Test fun aRoadEndedByTheFifthWrongAnswerThatAsksAgainGetsNothing_andTheLockEndsItsNewAsk() = runBlocking<Unit> {
        val (w, s) = world(AppPlatform.ANDROID)
        val again = ArrayList<String?>()
        val road = CoroutineScope(Dispatchers.Unconfined).async {
            val first = heardOnce { w.gate.requestSecret(s.loginId, SecretField.PASSWORD, SecretUse.SHOW, it) }
            // Its nothing came: the road asks again at once, and that new ask is answered with the right password.
            w.gate.requestSecret(s.loginId, SecretField.PASSWORD, SecretUse.SHOW) { again += it }
            if (w.app.snapshot.ask != null) w.gate.answerAskWithPassword(RestoredStopRig.STRONG.toCharArray())
            first
        }
        assertEquals(SecretUse.SHOW, w.asking().use, "the road waits on its ask")
        repeat(AskWorld.LOCK_AFTER) { w.wrong() }
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "the fifth wrong answer locks")
        assertTrue(road.isCompleted, "the waiting road ended")
        assertNull(road.await(), "the waiting road ended with nothing")
        assertEquals(listOf<String?>(null), again, "the road's new ask ended with nothing")
        w.unlock()
        w.noAsk("no ask from before the lock is on show after the unlock")
        assertEquals(listOf<String?>(null), again, "and nothing came after the unlock")
    }

    @Test fun aOneTimeKeyThatMakesNoCodeIsAskedFirst_andSaysUnreadableOnlyAfterTheYes() = runBlocking<Unit> {
        val (w, _) = world(AppPlatform.ANDROID)
        // The content's own save refuses such a key, so the item is written below that check, as one from elsewhere arrives.
        val doc = ItemDoc(type = "login", name = "Broken", login = LoginData(username = "me", password = "pw-b1", totp = "not base32 !!"))
        assertNotNull(w.app.vault).items.save(null, doc)
        w.content.refresh()
        val id = assertNotNull(w.content.state.items.singleOrNull { it.name == "Broken" }, "the item is listed").itemId
        val got = ArrayList<OneTimeCodeAnswer?>()
        w.gate.requestOneTimeCode(id, SecretUse.SHOW) { got += it }
        assertTrue(got.isEmpty(), "nothing before the yes, not even that the key makes no code")
        assertEquals(SecretUse.SHOW, w.asking().use, "asked first")
        assertEquals(id, w.asking().itemId)
        w.yes()
        assertEquals(listOf<OneTimeCodeAnswer?>(OneTimeCodeAnswer.Unreadable), got, "after the yes: unreadable, once")
    }

    @Test fun anExportsYesCoversThatExportsFileOnly_opensNoGrace_andTheNextExportAsksAgain() = runBlocking<Unit> {
        val (w, s) = world(AppPlatform.LINUX)
        val c = w.content
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        assertEquals(SecretUse.SHOW, w.asking().use, "an export is asked as a show")
        assertNull(w.asking().itemId, "of every item, so of no one item")
        assertNull(c.backupFile(PHRASE, PHRASE), "no file before the yes")
        w.yes()
        assertNotNull(c.backupFile(PHRASE, PHRASE), "the yes covers this export's file")
        assertNull(c.revealSecret(s.loginId, SecretField.PASSWORD), "the export's yes opens no grace")
        val shown = ArrayList<String?>()
        w.gate.requestSecret(s.loginId, SecretField.PASSWORD, SecretUse.SHOW) { shown += it }
        assertTrue(shown.isEmpty(), "a show after it is asked")
        w.gate.cancelAsk()
        assertEquals(listOf<String?>(null), shown, "and its cancel hands nothing")

        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        assertNull(w.asking().itemId, "a second export asks again")
        assertNull(c.backupFile(PHRASE, PHRASE), "its file waits for its own yes")
        w.yes()
        assertNotNull(c.backupFile(PHRASE, PHRASE), "after its own yes")
        c.closeExport()
        assertNull(c.backupFile(PHRASE, PHRASE), "its close ends the yes")
        w.noAsk("nothing is asked at the close")
    }

    @Test fun anExportsYesEndsTenMinutesAfterItOnTheEnginesClock() = runBlocking<Unit> {
        val (w, _) = world(AppPlatform.ANDROID)
        val c = w.content
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        w.yes()
        w.advanceMonotonicOnly(TEN_MINUTES - 1)
        assertNotNull(c.backupFile(PHRASE, PHRASE), "just inside the ten minutes")
        w.advanceMonotonicOnly(1)
        assertNull(c.backupFile(PHRASE, PHRASE), "ten minutes end it")
        w.noAsk("its end puts no ask on show")
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
        const val TEN_MINUTES = 10 * 60_000L
    }
}
