package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The sign-out where the phone cannot tell how many vaults are kept under Recently removed, and no change waits: the
 * first confirmation says that such vaults may be there and go with the sign-out, and its button signs out with the
 * check it showed. It never opens a second confirmation with nothing in it.
 */
class HeldCountUnknownSignOutTest {
    private fun unlocked(): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.onSnapshot(api.snapshot)
        assertNotNull(api.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        return api to m
    }

    @Test
    fun theFirstConfirmationSaysTheVaultsMayGoAndItsButtonSignsOut() {
        val (api, m) = unlocked()
        api.script.heldCopiesAtSignOut(null)
        val ask = m.signOutAsk()
        ask.open()
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        val check = assertNotNull(ask.check)
        assertNull(check.line, "no change waits")
        assertEquals(listOf("SIGN_OUT_HELD_UNKNOWN"), lossLines(check).map { it.key.name }, "the line of the vaults it cannot count")
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the one confirmation that said it signs out")
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)
    }

    @Test
    fun twin_aKnownCountOfKeptVaultsSignsOutTheSameWay() {
        val (api, m) = unlocked()
        api.script.heldCopiesAtSignOut(2)
        val ask = m.signOutAsk()
        ask.open()
        assertEquals(listOf("SIGN_OUT_HELD_LOST"), lossLines(assertNotNull(ask.check)).map { it.key.name })
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
    }
}
