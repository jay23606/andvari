package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkLateCancel
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A device link of this phone left (Back, or the page leaving) while its approval is on its way, when the card's Cancel
 * is off: where the cancel came after the approval had left and did not drop the link, the approved step stays, so the
 * person who comes back to Your devices sees the line that the new device may be approved, alone. A leave whose cancel
 * ended the link still closes it.
 */
class DeviceLinkLeftLateCancelTest {
    /** The fake's link at the approval, a model over it, and the approval pressed and held on its way. */
    private class Bed {
        val api: FakeAppApi = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.HOST_LINK_APPROVABLE)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        var answer: ProofResult? = null

        fun host(): DeviceLinkHost? = api.snapshot.account?.deviceLink

        /** The approval pressed with the master password, then the page left while it is on its way; then it ends. */
        fun leaveWhileTheApprovalIsOnItsWay(late: DeviceLinkLateCancel?) {
            val host = assertIs<DeviceLinkHost.Approvable>(host(), "the bed: at the approval")
            api.script.holdNext()
            val card = ApproveCard().also { it.type(FakeScenes.PASSWORD) }
            val run = assertNotNull(approveDeviceFromCard(m, card, host, api.snapshot.busy) { answer = it }, "the bed: the press is on")
            assertTrue(api.script.holding, "the bed: the approval is on its way")
            assertTrue(api.snapshot.busy, "the bed: the app is busy, so the card's Cancel is off")
            api.script.deviceLinkCancelLate = late
            m.leaveDeviceLink()
            api.script.releaseHold()
            runBlocking { run.join() }
            m.onSnapshot(api.snapshot)
        }
    }

    @Test
    fun aLeaveDuringTheApprovalWhoseCancelIsNotConfirmedKeepsTheStepAndItsLineShowsOnReturn() {
        val b = Bed()
        b.leaveWhileTheApprovalIsOnItsWay(DeviceLinkLateCancel.NOT_CONFIRMED)
        val host = assertIs<DeviceLinkHost.Approved>(b.host(), "the approved step stays after the leave")
        assertEquals(DeviceLinkLateCancel.NOT_CONFIRMED, host.lateCancel)
        assertEquals(ProofResult.STALE, b.answer, "the bed: the approval is answered as overtaken")
        val (said, under) = approvedLines(host)
        assertEquals(Placeholder.DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED, assertIs<UiText.Ph>(said).placeholder, "the line that the new device may be approved")
        assertEquals(Placeholder.DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED.words!!.replace("{0}", host.deviceName), said.shown())
        assertNull(under, "nothing under it")
        // Back in the signed-in pages, a link that stands is drawn first, on its own page, with that step's card.
        val shell = File("src/main/kotlin/io/silencelen/andvari/app/trust/AccountScreens.kt").readText().substringAfter("internal fun AccountShell(")
        assertTrue("account.deviceLink?.let { return DeviceLinkHostPage(model, s, account, it) }" in shell, "the link's page is shown on return")
        b.m.act { devices.dismissDeviceLink() }
        assertNull(b.host(), "Done closes it")
    }

    @Test
    fun aLeaveDuringTheApprovalWhoseCancelEndedTheLinkStillClosesIt() {
        val b = Bed()
        b.leaveWhileTheApprovalIsOnItsWay(null)
        assertNull(b.host(), "cancelled at the server and closed")
        assertEquals(ProofResult.STALE, b.answer, "the bed: the approval is answered as overtaken")
    }

    /**
     * The approval was in just before the leave's cancel took the link: the cancel finds nothing running and answers
     * STALE, so no cancel is sent and the approval stands. The approved step stays on show, and the person who comes back
     * sees the approval's own line, with what to do next under it.
     */
    @Test
    fun aLeaveWhoseCancelCameJustAfterTheApprovalKeepsTheApprovedStepAndItsLinesShowOnReturn() {
        val b = Bed()
        assertIs<DeviceLinkHost.Approvable>(b.host(), "the bed: at the approval")
        b.api.script.holdNext()
        b.m.leaveDeviceLink()
        assertTrue(b.api.script.holding, "the bed: the cancel has not taken the link yet")
        val screen = assertIs<DeviceLinkHost.Approvable>(b.host(), "the bed: still at the approval")
        assertEquals(ProofResult.DONE, runBlocking { b.api.devices.approveWithPassword(screen, FakeScenes.PASSWORD) }, "the bed: the approval is in")
        // As the engine: once the approval is in, the cancel finds no running link to cancel.
        b.api.script.forceNext(PlainResult.STALE)
        b.api.script.releaseHold()
        assertTrue(!b.api.script.holding, "the bed: the cancel answered")
        b.m.onSnapshot(b.api.snapshot)
        val host = assertIs<DeviceLinkHost.Approved>(b.host(), "the approved step stays after the leave")
        assertNull(host.lateCancel, "an approval nobody cancelled")
        val (said, under) = approvedLines(host)
        assertEquals(Placeholder.DEVICE_LINK_APPROVED, assertIs<UiText.Ph>(said).placeholder, "the approval's own line")
        assertEquals(Placeholder.DEVICE_LINK_APPROVED.words!!.replace("{0}", host.deviceName), said.shown())
        assertEquals(Placeholder.DEVICE_LINK_APPROVED_NEXT, assertIs<UiText.Ph>(under).placeholder, "what to do next, under it")
        // Back in the signed-in pages, a link that stands is drawn first, on its own page, with that step's card.
        val shell = File("src/main/kotlin/io/silencelen/andvari/app/trust/AccountScreens.kt").readText().substringAfter("internal fun AccountShell(")
        assertTrue("account.deviceLink?.let { return DeviceLinkHostPage(model, s, account, it) }" in shell, "the link's page is shown on return")
        b.m.act { devices.dismissDeviceLink() }
        assertNull(b.host(), "Done closes it")
    }
}
