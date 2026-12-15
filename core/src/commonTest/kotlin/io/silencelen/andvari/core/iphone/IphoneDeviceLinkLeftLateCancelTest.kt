package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkLateCancel
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeHostStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The page of a device link left by its way back while the approval is on its way, when Cancel is off: where the cancel
 * came after the approval had left and did not drop the link, the approved step stays, so the page the person comes back
 * to says that the new device may be approved, alone, then Done. A leave whose cancel ended the link still closes it.
 */
class IphoneDeviceLinkLeftLateCancelTest {
    private class Bed {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun page(): List<String> = all().map { it.id }.filter { it.startsWith(PAGE) }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun ph(id: String): IphoneText.Ph = assertIs<IphoneText.Ph>(line(id).text, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun host(): DeviceLinkHost? = api.snapshot.account?.deviceLink
        fun hostLink(): FakeHostLink = assertNotNull(api.session?.hostLink, "the bed: the engine's link")
        fun number(): Long = assertNotNull(m.deviceLinkNumberNow, "the bed: the link's number")

        /** A link started by the card's press, at its approval of the new device "Pixel 9". */
        fun atApproval() {
            if (!m.settingsOnShow()) tap(SETTINGS)
            if (api.snapshot.account?.devices == null) tap(OPEN)
            tap(ADD)
            assertIs<DeviceLinkHost.Shown>(host(), "the bed: a link stands")
            hostLink().also {
                it.name = "Pixel 9"
                it.platform = AppPlatform.ANDROID
                it.step = FakeHostStep.APPROVABLE
            }
            api.publish()
            seen()
            assertIs<DeviceLinkHost.Approvable>(host(), "the bed: at the approval")
        }

        /** The approval pressed with the master password, then the way back taken while it is on its way; then it ends. */
        fun leaveWhileTheApprovalIsOnItsWay(late: DeviceLinkLateCancel?) {
            api.script.holdNext()
            press("$APPROVE.${number()}").tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
            seen()
            assertTrue(api.script.holding, "the bed: the approval is on its way")
            assertTrue(api.snapshot.busy, "the bed: the app is busy, so Cancel is off")
            api.script.deviceLinkCancelLate = late
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
            api.script.releaseHold()
            seen()
        }
    }

    private companion object {
        const val PAGE = "vault.deviceLink."
        const val SETTINGS = "vault.settings"
        const val OPEN = "vault.settings.devices.open"
        const val ADD = "vault.settings.devices.add"
        const val BACK = "vault.deviceLink.back"
        const val TITLE = "vault.deviceLink.title"
        const val DONE = "vault.deviceLink.done"
        const val FIELD = "vault.deviceLink.password"
        const val APPROVE = "vault.deviceLink.approve"
        const val APPROVED_LINE = "vault.deviceLink.approved.line"
        const val APPROVED_NEXT = "vault.deviceLink.approved.next"
    }

    @Test
    fun aLeaveDuringTheApprovalWhoseCancelIsNotConfirmedKeepsTheStepAndItsLineShowsOnReturn() {
        val b = Bed()
        b.atApproval()
        b.leaveWhileTheApprovalIsOnItsWay(DeviceLinkLateCancel.NOT_CONFIRMED)
        assertEquals(DeviceLinkLateCancel.NOT_CONFIRMED, assertIs<DeviceLinkHost.Approved>(b.host(), "the approved step stays after the leave").lateCancel)
        assertEquals(listOf(BACK, TITLE, APPROVED_LINE, DONE), b.page(), "the page comes back with its line alone")
        val line = b.ph(APPROVED_LINE)
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED, line.placeholder, "the line that the new device may be approved")
        assertEquals(listOf(ItemText.label("Pixel 9")), line.args, "it names the new device")
        assertEquals(IphoneLineLook.PLAIN, b.line(APPROVED_LINE).look)
        b.tap(DONE)
        assertNull(b.host(), "Done closes it")
        b.crashes.none()
    }

    @Test
    fun aLeaveDuringTheApprovalWhoseCancelEndedTheLinkStillClosesIt() {
        val b = Bed()
        b.atApproval()
        b.leaveWhileTheApprovalIsOnItsWay(null)
        assertNull(b.host(), "cancelled at the server and closed")
        assertTrue(b.page().isEmpty(), "the page is gone")
        b.crashes.none()
    }

    /**
     * The approval was in just before the leave's cancel took the link: the cancel finds nothing running and answers
     * STALE, so no cancel is sent and the approval stands. The approved step stays on show, and the page the person comes
     * back to says the approval's own line, with what to do next under it, then Done.
     */
    @Test
    fun aLeaveWhoseCancelCameJustAfterTheApprovalKeepsTheApprovedStepAndItsLinesShowOnReturn() {
        val b = Bed()
        b.atApproval()
        b.api.script.holdNext()
        assertIs<IphoneRow.Back>(b.all().single { it.id == BACK }, BACK).tap.press(emptyMap())
        b.seen()
        assertTrue(b.api.script.holding, "the bed: the cancel has not taken the link yet")
        // The approval is in.
        b.hostLink().step = FakeHostStep.APPROVED
        b.api.publish()
        b.seen()
        // As the engine: once the approval is in, the cancel finds no running link to cancel.
        b.api.script.forceNext(PlainResult.STALE)
        b.api.script.releaseHold()
        b.seen()
        assertTrue(!b.api.script.holding, "the bed: the cancel answered")
        assertNull(assertIs<DeviceLinkHost.Approved>(b.host(), "the approved step stays after the leave").lateCancel, "an approval nobody cancelled")
        assertEquals(listOf(BACK, TITLE, APPROVED_LINE, APPROVED_NEXT, DONE), b.page(), "the page comes back with the approval's lines")
        val line = b.ph(APPROVED_LINE)
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVED, line.placeholder, "the approval's own line")
        assertEquals(listOf(ItemText.label("Pixel 9")), line.args, "it names the new device")
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVED_NEXT, b.ph(APPROVED_NEXT).placeholder, "what to do next, under it")
        b.tap(DONE)
        assertNull(b.host(), "Done closes it")
        b.crashes.none()
    }
}
