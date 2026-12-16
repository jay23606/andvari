package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * Settings > Recovery on Android in the not-confirmed state: who can recover is the approved line followed by the
 * Android and desktop second sentence, byte for byte, never "Only me"; and the choice is offered (Only me as an answer).
 */
class A359NotConfirmedAndroidTest {
    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        if (api.snapshot.phase == AppPhase.LOCKED) m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun notConfirmedScreen(): RecoveryScreen {
        val (api, m) = at(assertNotNull(A359NotConfirmedAndroidSeam.scene, "no fake scene shows the not-confirmed state yet"))
        if (api.snapshot.account?.recovery == null) m.run({ recovery.openRecovery() })
        val screen = assertNotNull(api.snapshot.account?.recovery)
        assertEquals(assertNotNull(A359NotConfirmedAndroidSeam.NOT_CONFIRMED, "the state does not exist yet"), screen.whoCanRecover)
        return screen
    }

    @Test fun theNotConfirmedLineIsTheApprovedTextByteForByte() {
        val shown = whoCanRecoverLine(notConfirmedScreen()).shown()
        assertEquals(FULL, shown)
        assertNotEquals(CopyKey.RECOVERY_ONLY_ME.english, shown, "never Only me")
    }

    @Test fun theNotConfirmedScreenOffersTheChoice() {
        assertNotEquals(RecoveryOffer.NOTHING, recoveryOffer(notConfirmedScreen()), "Only me is offered as an answer")
    }

    companion object {
        const val FULL = "andvari can't confirm this yet: the server may still hold a recovery copy of your account, which would let whoever runs it help you get back in. To make sure no copy is kept, choose Only me."
    }
}
