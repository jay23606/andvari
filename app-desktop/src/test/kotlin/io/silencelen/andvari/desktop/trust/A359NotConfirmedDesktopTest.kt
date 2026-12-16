package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * Settings > Recovery on desktop in the not-confirmed state: who can recover is the approved line followed by the
 * Android and desktop second sentence, byte for byte, never "Only me".
 */
class A359NotConfirmedDesktopTest {
    @Test fun theNotConfirmedLineIsTheApprovedTextByteForByte() {
        val api: FakeDesktopAppApi = FakeScenes.desktopAt(assertNotNull(A359NotConfirmedDesktopSeam.scene, "no fake scene shows the not-confirmed state yet"))
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        if (api.snapshot.phase == AppPhase.LOCKED) m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        if (api.snapshot.account?.recovery == null) m.run({ recovery.openRecovery() })
        val screen = assertNotNull(api.snapshot.account?.recovery)
        assertEquals(assertNotNull(A359NotConfirmedDesktopSeam.NOT_CONFIRMED, "the state does not exist yet"), screen.whoCanRecover)
        val shown = whoCanRecoverLine(screen).shown()
        assertEquals(FULL, shown)
        assertNotEquals(CopyKey.RECOVERY_ONLY_ME.english, shown, "never Only me")
    }

    companion object {
        const val FULL = "andvari can't confirm this yet: the server may still hold a recovery copy of your account, which would let whoever runs it help you get back in. To make sure no copy is kept, choose Only me."
    }
}
