package io.silencelen.andvari.app.trust

import androidx.compose.ui.semantics.LiveRegionMode
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ask before a secret is shown or copied, as the phone draws and answers it: the password dialog drawn from the
 * snapshot's ask (its title by use, the line under it, the wrong-password line and the wait), Cancel that says nothing,
 * the Settings switch whose turning off is itself asked, a lock that drops the ask, the lock screen's notice after the
 * fifth wrong answer, and an app interface without the ask that draws nothing new.
 */
class AskAgainScreensTest {
    private fun at(): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun FakeAppApi.asking(): AskState.Asking = assertIs<AskState.Asking>(snapshot.ask, "an ask is on show")

    private fun TrustModel.answer(api: FakeAppApi, typed: String) {
        answerAsk(typed.toCharArray())
        onSnapshot(api.snapshot)
    }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun theTitleFollowsTheUse() {
        assertEquals("Confirm it's you to show this", assertNotNull(askTitle(SecretUse.SHOW)).shown())
        assertEquals("Confirm it's you to copy this", assertNotNull(askTitle(SecretUse.CLIPBOARD_COPY)).shown())
        assertNotNull(askTitle(SecretUse.SETTING_OFF), "turning the setting off has its own title")
        assertTrue(askDrawnHere(SecretUse.SETTING_OFF), "and its dialog is drawn")
        assertEquals("Confirm it's you to fill this", assertNotNull(askTitle(SecretUse.FILL)).shown())
        assertFalse(askDrawnHere(SecretUse.FILL), "a fill is asked by the autofill window, not by this dialog")
        assertEquals("You won't be asked again for 30 seconds.", assertNotNull(askLine(SecretUse.SHOW)).shown())
        assertEquals("You won't be asked again for 30 seconds.", assertNotNull(askLine(SecretUse.CLIPBOARD_COPY)).shown())
        assertNull(askLine(SecretUse.SETTING_OFF), "turning the ask off promises no 30 seconds")
        assertEquals("Master password", UiText.ph(Placeholder.ASK_PASSWORD_FIELD).shown())
        assertEquals("Confirm", UiText.ph(Placeholder.ASK_CONFIRM).shown())
        assertEquals("Cancel", UiText.of(CopyKey.CANCEL).shown())
    }

    @Test
    fun aShowAsksAndAWrongPasswordKeepsTheDialogWithItsLine() {
        val (api, m) = at()
        var shown = 0
        api.useSecret("item-1", SecretUse.SHOW) { shown++ }
        m.onSnapshot(api.snapshot)
        assertEquals(SecretUse.SHOW, api.asking().use)
        assertFalse(m.askWrongShown(api.snapshot), "nothing is wrong before an answer")
        m.answer(api, "pw-bad")
        assertEquals(SecretUse.SHOW, api.asking().use, "the dialog stays")
        assertTrue(m.askWrongShown(api.snapshot), "the wrong-password line shows")
        assertEquals("That master password isn't right. Try again.", UiText.ph(Placeholder.ASK_WRONG_ANSWER).shown())
        assertEquals(0, shown)
        m.answer(api, FakeScenes.PASSWORD)
        assertNull(api.snapshot.ask)
        assertEquals(1, shown, "the yes shows the secret once")
        assertFalse(m.askWrongShown(api.snapshot))
    }

    @Test
    fun aCopyAsksWithItsOwnTitleAndTheGraceAsksNoMore() {
        val (api, m) = at()
        var copied = 0
        api.useSecret("item-1", SecretUse.CLIPBOARD_COPY) { copied++ }
        assertEquals(SecretUse.CLIPBOARD_COPY, api.asking().use)
        m.answer(api, FakeScenes.PASSWORD)
        assertEquals(1, copied)
        api.useSecret("item-1", SecretUse.SHOW) { copied++ }
        assertNull(api.snapshot.ask, "inside the grace nothing is asked")
        assertEquals(2, copied)
    }

    @Test
    fun cancelOpensNothingAndSaysNothing() {
        val (api, m) = at()
        var shown = 0
        api.useSecret("item-1", SecretUse.SHOW) { shown++ }
        m.answer(api, "pw-bad")
        m.cancelAsk()
        m.onSnapshot(api.snapshot)
        assertNull(api.snapshot.ask, "the dialog is gone")
        assertEquals(0, shown, "nothing was opened")
        assertNull(m.said.value, "no line is shown")
        assertFalse(m.askWrongShown(api.snapshot))
        api.useSecret("item-1", SecretUse.SHOW) { shown++ }
        assertFalse(m.askWrongShown(api.snapshot), "a new ask starts without the wrong-password line")
    }

    @Test
    fun theSettingGoesOffOnlyThroughTheAskAndOnAtOnce() {
        val (api, m) = at()
        assertTrue(askAgainRowShown(m))
        assertTrue(api.snapshot.askAgainOn)
        assertEquals(
            "andvari asks you to confirm it's you before it shows, copies or fills a password or other secret. After you do, it won't ask again for 30 seconds.",
            askSettingExplanation().shown(),
        )
        assertEquals("Ask before showing, copying or filling", UiText.ph(Placeholder.ASK_SETTING_ROW).shown())
        m.setAskAgain(false)
        assertEquals(SecretUse.SETTING_OFF, api.asking().use, "turning it off is asked")
        assertTrue(api.snapshot.askAgainOn, "still on until the yes")
        m.answer(api, FakeScenes.PASSWORD)
        assertFalse(api.snapshot.askAgainOn)
        assertNull(api.snapshot.ask)
        m.setAskAgain(true)
        assertTrue(api.snapshot.askAgainOn, "on at once")
        assertNull(api.snapshot.ask, "turning it on asks nothing")
    }

    @Test
    fun aLockWhileAskingDropsTheAsk() {
        val (api, m) = at()
        var shown = 0
        api.useSecret("item-1", SecretUse.SHOW) { shown++ }
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertNull(api.snapshot.ask)
        assertEquals(VaultUnlockResult.DONE, runBlocking { api.unlock(assertNotNull(api.snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertNull(api.snapshot.ask, "the ask does not come back after the unlock")
        assertEquals(0, shown, "nothing was opened")
    }

    @Test
    fun theFifthWrongAnswerLocksAndTheLockScreenSaysWhy() {
        val (api, m) = at()
        api.useSecret("item-1", SecretUse.SHOW) {}
        repeat(5) { m.answer(api, "pw-bad") }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, api.snapshot.askNotice)
        assertEquals(
            "andvari locked because the master password was wrong 5 times. Unlock with your master password to carry on.",
            assertNotNull(askNoticeLine(api.snapshot.askNotice)).shown(),
        )
        assertNull(askNoticeLine(null))
        val lock = src("AccountScreens.kt").substringAfter("internal fun LockScreen(").substringBefore("\n}\n")
        assertTrue(lock.contains("askNoticeLine(s.askNotice)?.let { Say(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }"), "the lock screen draws the notice, said once when it appears")
    }

    @Test
    fun theWaitStandsInPlaceOfTheWrongLineAndCountsDown() {
        val now = 1_000_000L
        assertNull(askWaitSeconds(null, now))
        assertNull(askWaitSeconds(now, now), "a wait that has passed shows nothing")
        assertEquals(5L, askWaitSeconds(now + 4_200L, now), "the seconds left, rounded up")
        assertEquals(1L, askWaitSeconds(now + 1L, now))
        assertEquals("Too many wrong tries. Try again in 5 seconds.", askWaitLine(5L).shown())
        assertEquals("Too many wrong tries. Try again in 1 second.", askWaitLine(1L).shown())
        val dialog = src("AskAgainScreens.kt").substringAfter("internal fun AskPasswordDialog(").substringBefore("\n}\n")
        assertTrue(dialog.contains("val waitLeft = askWaitSeconds(waitUntilMs, now)"), "the wait is read from the ask")
        assertTrue(dialog.contains("waitLeft != null -> Say(askWaitLine(waitLeft), Modifier.askLive(live), color = MaterialTheme.colorScheme.error)"), "the wait first, in place of the wrong line")
        assertTrue(dialog.contains("enabled = typed.isNotEmpty() && waitLeft == null"), "no answer during the wait")
    }

    @Test
    fun theDialogIsTheLeaveDialogsShapeWithCancelFirst() {
        val file = src("AskAgainScreens.kt")
        val dialog = file.substringAfter("internal fun AskPasswordDialog(").substringBefore("\n}\n")
        assertTrue(dialog.contains("onDismissRequest = onCancel,"), "a dismiss is Cancel")
        assertTrue(dialog.contains("dismissButton = { TextButton(onClick = onCancel) { Say(CopyKey.CANCEL) } }"), "Cancel first")
        assertTrue(dialog.contains("Say(Placeholder.ASK_CONFIRM)"), "then Confirm")
        assertFalse(file.contains("rememberSaveable"), "the typed password is never kept across the process's end")
        val app = src("TrustApp.kt")
        assertTrue(app.contains("AskAgainDialog(model, s)"), "drawn over the open vault")
        assertTrue(src("SettingsScreens.kt").contains("AskAgainSetting(model, s)"), "the row stands in Settings")
    }

    @Test
    fun anAppInterfaceWithoutTheAskDrawsNothingNew() {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val plain: AppApi = object : AppApi by fake {}
        val m = TrustModel(plain, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(plain.snapshot)
        assertNull(m.askAgain)
        assertFalse(askAgainRowShown(m), "no Settings row")
        m.setAskAgain(false)
        m.cancelAsk()
        val typed = "pw-a1".toCharArray()
        m.answerAsk(typed)
        assertTrue(typed.all { it == Char(0) }, "the typed copy is wiped even with no ask to answer")
        assertNull(plain.snapshot.ask)
        assertTrue(plain.snapshot.askAgainOn)
    }

    @Test
    fun thePasswordIsHandedOverAsCharactersAndNotKeptInTheModel() {
        val (api, m) = at()
        api.useSecret("item-1", SecretUse.SHOW) {}
        val typed = "pw-zq9".toCharArray()
        m.answerAsk(typed)
        m.onSnapshot(api.snapshot)
        assertTrue(typed.all { it == Char(0) }, "the screen's copy is wiped after the answer")
        for (f in TrustModel::class.java.declaredFields) {
            f.isAccessible = true
            val v = f.get(m)
            val inner = (v as? StateFlow<*>)?.value ?: v
            for (x in listOf(v, inner)) {
                assertFalse(x is String && x.contains("pw-zq9"), "field ${f.name} keeps the password as text")
                assertFalse(x is CharArray && String(x).contains("pw-zq9"), "field ${f.name} keeps the password")
            }
        }
    }

    @Test
    fun anAskByFingerprintIsAnsweredByThePasswordUntilTheKeyIsBuilt() {
        val (api, m) = at()
        api.script.quickUnlock = true
        api.useSecret("item-1", SecretUse.SHOW) {}
        m.answer(api, FakeScenes.PASSWORD)
        assertNull(api.snapshot.ask, "the password answers it")
    }

    private fun dialogSource() = src("AskAgainScreens.kt").substringAfter("internal fun AskPasswordDialog(").substringBefore("\n}\n")

    @Test
    fun turningTheSettingOffIsTitledAndPromisesNoThirtySeconds() {
        assertEquals("Confirm it's you to turn this off", assertNotNull(askTitle(SecretUse.SETTING_OFF)).shown())
        assertEquals(UiText.ph(Placeholder.ASK_TITLE_SETTING_OFF).shown(), askTitle(SecretUse.SETTING_OFF)?.shown())
        assertNull(askLine(SecretUse.SETTING_OFF), "once the ask is off nothing asks, so no line under the title")
    }

    @Test
    fun aWrongAnswerIsAnnouncedAtOnce() {
        assertEquals(LiveRegionMode.Assertive, askLineLive(wrong = true, waitLeft = null, waitFirst = null))
        assertNull(askLineLive(wrong = false, waitLeft = null, waitFirst = null), "no line, nothing announced")
        val dialog = dialogSource()
        assertTrue(dialog.contains("val live = askLineLive(wrong, waitLeft, waitFirst)"), "the line's announcement is read from the rule")
        assertTrue(dialog.contains("wrong -> Say(UiText.ph(Placeholder.ASK_WRONG_ANSWER), Modifier.askLive(live), color = MaterialTheme.colorScheme.error)"), "the wrong line carries it")
        assertTrue(src("AskAgainScreens.kt").contains("semantics { liveRegion = mode }"), "as a live region")
    }

    @Test
    fun theWaitIsAnnouncedOnceWhenItStartsAndNotAtEachTick() {
        assertEquals(LiveRegionMode.Assertive, askLineLive(wrong = true, waitLeft = 30L, waitFirst = 30L), "the second the wait starts")
        assertEquals(LiveRegionMode.Assertive, askLineLive(wrong = false, waitLeft = 12L, waitFirst = 12L))
        for (left in 1L..29L) {
            assertNull(askLineLive(wrong = true, waitLeft = left, waitFirst = 30L), "no announcement at $left seconds left")
        }
        assertNull(askLineLive(wrong = true, waitLeft = 5L, waitFirst = null), "a wait with no start of its own is not announced")
        val dialog = dialogSource()
        assertTrue(dialog.contains("var now by remember(waitUntilMs) { mutableStateOf(System.currentTimeMillis()) }"), "the clock starts again with each wait")
        assertTrue(dialog.contains("val waitFirst = remember(waitUntilMs) { askWaitSeconds(waitUntilMs, now) }"), "the wait's first second is kept once per wait")
    }

    @Test
    fun theFieldHasTheFocusAndTheKeyboardOpensWhenTheDialogOpens() {
        val dialog = dialogSource()
        assertTrue(dialog.contains("val field = remember { FocusRequester() }"), "one focus requester for the field")
        assertTrue(dialog.contains("Box(Modifier.focusRequester(field)) { SecretField("), "the requester holds the password field")
        assertTrue(dialog.contains("LaunchedEffect(use) {\n        field.requestFocus()\n        keyboard?.show()\n    }"), "focus and the keyboard when it opens")
        assertFalse(src("AskAgainScreens.kt").contains("rememberSaveable"), "the typed text still lives only while the dialog is on show")
        assertTrue(dialog.contains("typed = \"\""), "and is emptied when it is handed over")
    }
}
