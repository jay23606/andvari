package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.OperatorRecoveryWarning
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings > Recovery on Android with the warning before operator recovery open. While not confirmed, Only me is not
 * drawn under the warning, so the line says only that it is not confirmed, and the way out, which writes nothing, says
 * Cancel, never "Keep it private". Once the warning closes, the full line and Only me come back. Where the account is
 * private, the open warning's way out still says "Keep it private".
 */
class NotConfirmedWarningAndroidTest {
    private fun at(scene: FakeScene): FakeAppApi {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        if (api.snapshot.phase == AppPhase.LOCKED) m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        if (api.snapshot.account?.recovery == null) m.run({ recovery.openRecovery() })
        return api
    }

    private fun screen(api: FakeAppApi): RecoveryScreen = assertNotNull(api.snapshot.account?.recovery)

    /** Picks the operator answer, as the choice's press does, and hands back the screen with the warning open. */
    private fun openWarning(api: FakeAppApi): RecoveryScreen {
        val before = screen(api)
        if (before.warning == null) api.recovery.reviewOperatorRecovery(before)
        val open = screen(api)
        assertNotNull(open.warning, "the operator answer opens the warning")
        return open
    }

    private fun wayOut(screen: RecoveryScreen, warning: OperatorRecoveryWarning): String =
        assertNotNull(NotConfirmedWarningAndroidSeam.wayOut, "the code has no label of its own for the way out yet")(screen, warning).shown()

    private fun drawsOnlyMe(screen: RecoveryScreen): Boolean =
        assertNotNull(NotConfirmedWarningAndroidSeam.drawsOnlyMe, "the code does not say yet when Only me is drawn")(screen)

    @Test fun withTheWarningOpenWhileNotConfirmedTheLineIsTheFirstSentenceAndTheWayOutSaysCancel() {
        val open = openWarning(at(FakeScene.RECOVERY_NOT_CONFIRMED))
        assertEquals(WhoCanRecover.NOT_CONFIRMED, open.whoCanRecover)
        assertEquals(CopyKey.RECOVERY_NOT_CONFIRMED.english, whoCanRecoverLine(open).shown())
        val label = wayOut(open, assertNotNull(open.warning))
        assertEquals(CopyKey.CANCEL.english, label)
        assertNotEquals(CopyKey.RECOVERY_KEEP_PRIVATE.english, label, "never Keep it private while not confirmed")
        assertFalse(drawsOnlyMe(open), "no Only me under the warning")
    }

    @Test fun onceTheWarningClosesTheFullLineAndOnlyMeComeBack() {
        val api = at(FakeScene.RECOVERY_NOT_CONFIRMED)
        val fresh = screen(api)
        assertNull(fresh.warning)
        assertEquals(CopyKey.RECOVERY_NOT_CONFIRMED_CHOOSE_ONLY_ME.english, whoCanRecoverLine(fresh).shown())
        assertTrue(drawsOnlyMe(fresh), "Only me before the warning opens")
        val open = openWarning(api)
        api.recovery.keepRecoveryPrivate(assertNotNull(open.warning))
        val closed = screen(api)
        assertNull(closed.warning, "the way out closes the warning")
        assertEquals(WhoCanRecover.NOT_CONFIRMED, closed.whoCanRecover, "the way out writes nothing")
        assertEquals(CopyKey.RECOVERY_NOT_CONFIRMED_CHOOSE_ONLY_ME.english, whoCanRecoverLine(closed).shown())
        assertTrue(drawsOnlyMe(closed), "Only me once the warning closes")
    }

    @Test fun whereTheAccountIsPrivateTheOpenWarningStillSaysKeepItPrivate() {
        val open = openWarning(at(FakeScene.RECOVERY_WARNING_IN_SETTINGS))
        assertEquals(WhoCanRecover.ONLY_ME, open.whoCanRecover)
        assertEquals(CopyKey.RECOVERY_KEEP_PRIVATE.english, wayOut(open, assertNotNull(open.warning)))
        assertEquals(CopyKey.RECOVERY_ONLY_ME.english, whoCanRecoverLine(open).shown())
        assertFalse(drawsOnlyMe(open), "Only me is drawn only while not confirmed")
    }
}
