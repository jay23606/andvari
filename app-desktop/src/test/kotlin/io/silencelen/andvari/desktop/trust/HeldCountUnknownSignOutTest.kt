package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.Composable
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sign-out where this computer cannot tell how many vaults are kept under Recently removed, and no change waits:
 * the question says that such vaults may be there and go with the sign-out, and the second confirmation says it again
 * before "Sign out all the same". Neither is ever drawn with no reason in it.
 */
class HeldCountUnknownSignOutTest {
    private class At(val api: FakeDesktopAppApi, val m: TrustModel) {
        fun ask(): SignOutAsk = SignOutAsk(m, SignOutAct.SignOut) {}
    }

    private fun unlocked(): At {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return At(api, m)
    }

    private fun drawn(content: @Composable () -> Unit): List<String> {
        val d = RestoreTestKit.Drawn(content)
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    @Test
    fun theQuestionAndTheSecondConfirmationSayTheVaultsMayGo() {
        val a = unlocked()
        a.api.script.heldCopiesAtSignOut(null)
        a.m.onSnapshot(a.api.snapshot)
        val ask = a.ask()
        val check = assertNotNull(ask.check)
        assertNull(check.line, "no change waits")
        assertEquals("SIGN_OUT_HELD_UNKNOWN", check.heldLine?.key?.name, "the line of the vaults it cannot count")
        val said = UiText.of(assertNotNull(check.heldLine)).shown()
        assertEquals(listOf(said), firstQuestionLines(ask).map { it.shown() })
        ask.proceed()
        assertTrue(ask.second, "the second confirmation")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        val second = drawn { SecondConfirmation(ask, a.api.snapshot) {} }
        assertTrue(said in second, "the second confirmation says it again: $second")
        ask.confirmLoss()
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
    }
}
