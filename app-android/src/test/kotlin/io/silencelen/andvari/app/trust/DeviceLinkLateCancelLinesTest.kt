package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkLateCancel
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A device link of this phone whose cancel came after the approval had left and did not drop the link: the card says the
 * late cancel's own line in place of the approval's, that the new device may be approved, alone. Never the approval's
 * next step, never cancelled.
 */
class DeviceLinkLateCancelLinesTest {
    private val notConfirmed = "andvari couldn't confirm that canceling worked, so {0} may be approved. If it shows in Your devices and you didn't mean to add it, sign it out there."

    /** The fake's link at the approval, a model over it, and the card's Cancel pressed after the approval had left. */
    private fun cancelledLate(late: DeviceLinkLateCancel): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.HOST_LINK_APPROVABLE)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        assertIs<DeviceLinkHost.Approvable>(api.snapshot.account?.deviceLink, "the bed: at the approval")
        api.script.deviceLinkCancelLate = late
        cancelDeviceLinkFromCard(m, ApproveCard())
        return api to m
    }

    @Test
    fun aCancelNotConfirmedSaysItsLineAlone() {
        val (api, m) = cancelledLate(DeviceLinkLateCancel.NOT_CONFIRMED)
        val host = assertIs<DeviceLinkHost.Approved>(api.snapshot.account?.deviceLink)
        assertEquals(notConfirmed, Placeholder.DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED.words, "the approved words, byte for byte")
        val (said, under) = approvedLines(host)
        assertEquals(Placeholder.DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED, assertIs<UiText.Ph>(said).placeholder, "never the approval's next step")
        assertEquals(listOf(host.deviceName), said.args, "it names the new device")
        assertEquals(notConfirmed.replace("{0}", host.deviceName), said.shown())
        assertNull(under, "nothing under it")
        assertNull(m.saidIn(api.snapshot, DEVICE_LINK_SECTION), "nothing else is said")
    }

    @Test
    fun anApprovalNobodyCancelledSaysTheApprovalsTwoLines() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.HOST_LINK_APPROVED)
        val host = assertIs<DeviceLinkHost.Approved>(api.snapshot.account?.deviceLink)
        assertNull(host.lateCancel)
        val (said, under) = approvedLines(host)
        assertEquals(Placeholder.DEVICE_LINK_APPROVED, assertIs<UiText.Ph>(said).placeholder)
        assertEquals(Placeholder.DEVICE_LINK_APPROVED_NEXT, assertIs<UiText.Ph>(under).placeholder)
        // The card draws exactly these: the line said, the quiet one under it where there is one.
        val view = File("src/main/kotlin/io/silencelen/andvari/app/trust/DevicesScreens.kt").readText().substringAfter("internal fun DeviceLinkHostView(")
        val card = view.substringAfter("is DeviceLinkHost.Approved -> {").substringBefore("is DeviceLinkHost.Ended ->")
        assertTrue("val (said, under) = approvedLines(host)" in card && "Say(said)" in card && "under?.let { Quiet(it) }" in card, card)
    }
}
