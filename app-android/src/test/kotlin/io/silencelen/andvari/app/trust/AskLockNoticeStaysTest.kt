package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * After the ask locked the vault on its fifth wrong answer, the lock screen's card with the master password field says
 * why. A wrong master password there leaves the line in place; only the correct unlock takes it away.
 */
class AskLockNoticeStaysTest {
    @Test
    fun theNoticeStaysOverAWrongPasswordAndGoesOnlyWithTheCorrectUnlock() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        api.useSecret("item-1", SecretUse.SHOW) {}
        repeat(5) {
            m.answerAsk("pw-bad".toCharArray())
            m.onSnapshot(api.snapshot)
        }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, api.snapshot.askNotice)
        val line = assertNotNull(askNoticeLine(api.snapshot.askNotice), "the lock card says why").shown()

        val wrong = runBlocking { api.unlock(assertNotNull(api.snapshot.locked), "pw-bad") }
        m.onSnapshot(api.snapshot)
        assertNotEquals(VaultUnlockResult.DONE, wrong)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertEquals(line, askNoticeLine(api.snapshot.askNotice)?.shown(), "a wrong password leaves the line in place")

        assertEquals(VaultUnlockResult.DONE, runBlocking { api.unlock(assertNotNull(api.snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertNull(api.snapshot.askNotice, "the correct unlock takes the notice away")
        api.lock()
        assertNull(askNoticeLine(api.snapshot.askNotice), "and it does not come back at the next lock")

        val lock = File("src/main/kotlin/io/silencelen/andvari/app/trust/AccountScreens.kt").readText()
            .substringAfter("internal fun LockScreen(").substringBefore("\n}\n")
        assertTrue("askNoticeLine(s.askNotice)?.let { Say(it" in lock, "the lock screen's card draws the notice")
    }
}
