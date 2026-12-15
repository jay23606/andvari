package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkLateCancel
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeHostStep
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The page of a device link whose cancel came after the approval had left and did not drop the link: the late cancel's
 * own line in place of the approval's, that the new device may be approved, alone; then Done. Never the approval's next
 * step, never cancelled.
 */
class IphoneDeviceLinkLateCancelTest {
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

        /** Cancel on the page, the cancel coming after the approval had left and answered as [late]. */
        fun cancelLate(late: DeviceLinkLateCancel) {
            api.script.deviceLinkCancelLate = late
            tap(CANCEL)
            assertEquals(late, assertIs<DeviceLinkHost.Approved>(host(), "the bed: approved over the cancel").lateCancel)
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
        const val CANCEL = "vault.deviceLink.cancel"
        const val APPROVED_LINE = "vault.deviceLink.approved.line"
        const val APPROVED_NEXT = "vault.deviceLink.approved.next"

        val NOT_CONFIRMED_WORDS = "andvari couldn't confirm that canceling worked, so {0} may be approved. If it shows in Your devices and you didn't mean to add it, sign it out there."
    }

    @Test
    fun aCancelNotConfirmedSaysItsLineAloneThenDone() {
        val b = Bed()
        b.atApproval()
        b.cancelLate(DeviceLinkLateCancel.NOT_CONFIRMED)
        assertEquals(listOf(BACK, TITLE, APPROVED_LINE, DONE), b.page(), "nothing under its line")
        val line = b.ph(APPROVED_LINE)
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED, line.placeholder, "never the approval's next step")
        assertEquals(NOT_CONFIRMED_WORDS, IphonePlaceholder.DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED.words, "the approved words, byte for byte")
        assertEquals(listOf(ItemText.label("Pixel 9")), line.args, "it names the new device")
        assertEquals(IphoneLineLook.PLAIN, b.line(APPROVED_LINE).look)
        assertTrue(b.all().none { (it as? IphoneRow.Line)?.text.let { t -> t is IphoneText.Ph && t.placeholder == IphonePlaceholder.DEVICE_LINK_APPROVED_NEXT } }, "no line about Your devices under it")
        b.tap(DONE)
        assertNull(b.host(), "Done closes it")
        b.crashes.none()
    }

    @Test
    fun anApprovalNobodyCancelledStillSaysTheApprovalsLines() {
        val b = Bed()
        b.atApproval()
        b.hostLink().step = FakeHostStep.APPROVED
        b.api.publish()
        b.seen()
        assertNull(assertIs<DeviceLinkHost.Approved>(b.host()).lateCancel)
        assertEquals(listOf(BACK, TITLE, APPROVED_LINE, APPROVED_NEXT, DONE), b.page())
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVED, b.ph(APPROVED_LINE).placeholder)
        b.crashes.none()
    }
}
