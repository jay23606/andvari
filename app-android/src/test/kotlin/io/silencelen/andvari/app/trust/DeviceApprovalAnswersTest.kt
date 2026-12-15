package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Around the approval of a new device from this phone: the link's time left, counted in seconds, and the shared code's
 * mark of quick unlock on the approval, which the card no longer reads (it asks for the master password every time;
 * its answers are pinned in [DeviceApprovalCardTest]).
 */
class DeviceApprovalAnswersTest {
    private fun host(api: FakeAppApi): DeviceLinkHost? = api.snapshot.account?.deviceLink

    /** Seen in the drawing: the approved "{0} seconds left" read "5:00 seconds left". */
    @Test
    fun aDeviceLinksTimeLeftIsCountedInSeconds() {
        assertEquals("300", secondsLeft(300_000))
        assertEquals("1", secondsLeft(1))
        assertEquals("0", secondsLeft(-5))
        val host = File("src/main/kotlin/io/silencelen/andvari/app/trust/DevicesScreens.kt").readText()
        assertTrue("Quiet(deviceLinkTimeLeftLine(left))" in host)
        assertTrue("counted(secondsLeft(ms).toLong(), Placeholder.DEVICE_LINK_TIME_LEFT, Placeholder.DEVICE_LINK_TIME_LEFT_ONE)" in host)
        assertEquals(Placeholder.DEVICE_LINK_TIME_LEFT_ONE, assertIs<UiText.Ph>(deviceLinkTimeLeftLine(1)).placeholder)
        assertEquals(listOf("300"), assertIs<UiText.Ph>(deviceLinkTimeLeftLine(300_000)).args)
        assertFalse("DEVICE_LINK_TIME_LEFT, countdownText" in host)
        assertFalse("DEVICE_LINK_TIME_LEFT" in File("src/main/kotlin/io/silencelen/andvari/app/trust/LinksScreens.kt").readText(), "a link has its own line")
    }

    @Test
    fun notOfferedWhereQuickUnlockCannotAnswer() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.HOST_LINK_TYPE_DIGITS)
        api.script.quickUnlock = false
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        val typing = assertIs<DeviceLinkHost.TypeDigits>(assertNotNull(api.snapshot.account).deviceLink)
        m.run({ devices.submitDeviceDigits(typing, api.script.joiningDeviceCode) })
        assertFalse(assertIs<DeviceLinkHost.Approvable>(host(api)).biometricsOffered)
    }
}
