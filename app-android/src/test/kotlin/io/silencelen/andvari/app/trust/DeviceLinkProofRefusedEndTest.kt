package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkHostEnd
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The end of a link on this phone when the server refused the approval's proof of the master password: the shared
 * code's own line for it, never the line that says the new device's answer did not check out. A link refused as one of
 * too many requests keeps the too-many line with its wait.
 */
class DeviceLinkProofRefusedEndTest {
    @Test
    fun aRefusedApprovalProofEndsWithTheSharedCodesLineNeverTheNewDevicesCheck() {
        val lines = deviceLinkEndLines(DeviceLinkHostEnd.PROOF_REFUSED).map { it.shown() }
        assertEquals(listOf(UiText.of(CopyKey.DEVICE_LINK_PROOF_REFUSED).shown()), lines)
        assertEquals(listOf(CopyKey.DEVICE_LINK_PROOF_REFUSED.english), lines, "the words as the shared code holds them")
        val checkFailed = deviceLinkEndLines(DeviceLinkHostEnd.DID_NOT_CHECK_OUT).map { it.shown() }
        assertTrue(lines.none { it in checkFailed }, "never the new device's check")
    }

    @Test
    fun anApprovalRefusedAsTooManyKeepsTheTooManyLineNeverTheRefusedProofsLine() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.HOST_LINK_TYPE_DIGITS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        val typing = assertIs<DeviceLinkHost.TypeDigits>(assertNotNull(api.snapshot.account).deviceLink)
        m.run({ devices.submitDeviceDigits(typing, api.script.joiningDeviceCode) })
        val approvable = assertIs<DeviceLinkHost.Approvable>(assertNotNull(api.snapshot.account).deviceLink)
        api.script.linkTooMany = true
        m.runIn(DEVICE_LINK_SECTION, { devices.approveWithPassword(approvable, FakeScenes.PASSWORD) }, { deviceLinkProofWords(it, 0) })
        val ended = assertIs<DeviceLinkHost.Ended>(assertNotNull(api.snapshot.account).deviceLink)
        val lines = hostEndedLines(ended, 30).map { it.shown() }
        assertEquals(listOfNotNull(OutcomeWords.tooManyLine(CopyKey.DEVICE_LINK_HOST_TOO_MANY, tooMany = true, 30)).map { it.shown() }, lines)
        assertTrue(CopyKey.DEVICE_LINK_PROOF_REFUSED.english !in lines, "never the refused proof's line")
    }
}
