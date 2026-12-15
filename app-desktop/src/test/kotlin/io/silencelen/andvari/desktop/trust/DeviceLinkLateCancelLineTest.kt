package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkLateCancel
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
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
 * A device link of this computer whose cancel came after the approval had left and did not drop the link: the card says
 * the late cancel's own line in place of the approval's, that the new device may be approved, then Dismiss. Never the
 * approval's next step, never cancelled.
 */
class DeviceLinkLateCancelLineTest {
    private val notConfirmed = "andvari couldn't confirm that canceling worked, so {0} may be approved. If it shows in Your devices and you didn't mean to add it, sign it out there."

    /** The fake's link at the approval, a model over it, and the card's Cancel pressed after the approval had left. */
    private fun cancelledLate(late: DeviceLinkLateCancel): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.HOST_LINK_APPROVABLE)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        assertIs<DeviceLinkHost.Approvable>(api.snapshot.account?.deviceLink, "the bed: at the approval")
        api.script.deviceLinkCancelLate = late
        cancelDeviceLinkFromCard(m, ApproveCard())
        m.onSnapshot(api.snapshot)
        return api to m
    }

    @Test
    fun aCancelNotConfirmedSaysItsOwnLine() {
        val (api, m) = cancelledLate(DeviceLinkLateCancel.NOT_CONFIRMED)
        val host = assertIs<DeviceLinkHost.Approved>(api.snapshot.account?.deviceLink)
        assertEquals(notConfirmed, Placeholder.DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED.words, "the approved words, byte for byte")
        val line = assertIs<UiText.Ph>(approvedLine(host))
        assertEquals(Placeholder.DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED, line.placeholder, "never the approval's next step")
        assertEquals(listOf(host.deviceName), line.args, "it names the new device")
        assertEquals(notConfirmed.replace("{0}", host.deviceName), line.shown())
        assertNull(m.saidOn(api.snapshot), "nothing else is said")
    }

    @Test
    fun anApprovalNobodyCancelledSaysTheApprovalsLineAndTheCardDrawsTheOneLine() {
        val api = FakeScenes.desktopAt(FakeScene.HOST_LINK_APPROVED)
        val host = assertIs<DeviceLinkHost.Approved>(api.snapshot.account?.deviceLink)
        assertNull(host.lateCancel)
        assertEquals(Placeholder.DEVICE_LINK_APPROVED, assertIs<UiText.Ph>(approvedLine(host)).placeholder)
        // The card draws exactly this line, then Dismiss.
        val view = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/SettingsScreens.kt").readText().substringAfter("internal fun DeviceLinkHostView(")
        val card = view.substringAfter("is DeviceLinkHost.Approved -> {").substringBefore("is DeviceLinkHost.Ended ->")
        assertTrue("Say(approvedLine(host))" in card, card)
    }
}
