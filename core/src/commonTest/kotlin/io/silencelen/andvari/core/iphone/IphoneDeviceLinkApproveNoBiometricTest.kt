package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The page of a device link on its step of approval, with quick unlock on or off: the line that asks for the master
 * password, its field, Add this device and Cancel, and no press of fingerprint or face. The engine approves a new device
 * only on a fresh proof of the master password, so the page offers no other way.
 */
class IphoneDeviceLinkApproveNoBiometricTest {
    /** The engine's devices, counting the approvals asked by each way. */
    private class Counted(val inner: DevicesApi) : DevicesApi by inner {
        var biometrics = 0
        var typed = 0

        override suspend fun approveWithPassword(screen: DeviceLinkHost.Approvable, password: String): ProofResult {
            typed++
            return inner.approveWithPassword(screen, password)
        }

        override suspend fun approveWithBiometrics(screen: DeviceLinkHost.Approvable, reason: String?): ProofResult {
            biometrics++
            return inner.approveWithBiometrics(screen, reason)
        }
    }

    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val counted = Counted(fake.devices)
        override val devices: DevicesApi get() = counted
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes, { 1_000L })
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun page(): List<String> = all().map { it.id }.filter { it.startsWith(PAGE) }
        fun presses(): List<IphoneRow.Press> = all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(PAGE) }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun publish() {
            api.fake.publish()
            seen()
        }

        fun host(): DeviceLinkHost? = api.snapshot.account?.deviceLink
        fun number(): Long = assertNotNull(m.deviceLinkNumberNow, "the bed: the link's number")
        fun approve(): String = APPROVE + number()

        /** A link started by the card's press and moved on to its step of approval, for a device of [name] on [platform]. */
        fun start(name: String, platform: AppPlatform) {
            if (!m.settingsOnShow()) tap(SETTINGS)
            if (api.snapshot.account?.devices == null) tap(OPEN)
            tap(ADD)
            assertIs<DeviceLinkHost.Shown>(host(), "the bed: a link stands")
            val link = assertNotNull(api.fake.session?.hostLink, "the bed: the engine's link")
            link.step = FakeHostStep.APPROVABLE
            link.name = name
            link.platform = platform
            publish()
        }

        /** Quick unlock set up on this phone, or not; the standing state says so. */
        fun quickUnlock(on: Boolean) {
            api.fake.script.quickUnlock = on
            publish()
            assertEquals(on, assertIs<DeviceLinkHost.Approvable>(host(), "the bed: approvable").biometricsOffered, "the bed: quick unlock $on")
        }

        /** The page on its step of approval, the same whether quick unlock is set up or not. */
        fun assertApprovalPage(name: String, platform: AppPlatform, what: String) {
            val approve = approve()
            assertEquals(listOf(BACK, TITLE, TIME, APPROVE_LINE, FIELD, approve, CANCEL), page(), "$what: the rows")
            assertEquals(listOf(approve, CANCEL), presses().map { it.id }, "$what: the presses")
            assertTrue(all().none { it.id.startsWith(BIOMETRIC) }, "$what: no press of fingerprint or face")
            assertTrue(all().none { it is IphoneRow.Line && it.id.endsWith("notDrawn") }, "$what: no quiet line")

            val line = assertIs<IphoneRow.Line>(all().single { it.id == APPROVE_LINE }, APPROVE_LINE)
            val ph = assertIs<IphoneText.Ph>(line.text, "$what: the line")
            assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVE, ph.placeholder, "$what: the line asks for the master password only")
            assertEquals(listOf(ItemText.label(name), ItemText.label(platform.wireName)), ph.args, "$what: the name and the platform")
            assertEquals(IphoneLineLook.PLAIN, line.look, "$what: the line's look")

            val field = assertIs<IphoneRow.Input>(all().single { it.id == FIELD }, FIELD)
            assertEquals(IphonePlaceholder.PASSWORD_FIELD, assertIs<IphoneText.Ph>(field.label).placeholder, "$what: the field")
            assertEquals(approve, field.returnKey, "$what: the return key is the press's own")

            val press = press(approve)
            assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVE_BUTTON, assertIs<IphoneText.Ph>(press.label).placeholder, "$what: Add this device")
            assertEquals(IphonePressStyle.MAIN, press.style, "$what: the main press")
            assertEquals(listOf(FIELD), press.sends, "$what: it sends the field")
            assertTrue(press.enabled, "$what: free, enabled")
        }
    }

    private companion object {
        const val PAGE = "vault.deviceLink."
        const val SETTINGS = "vault.settings"
        const val OPEN = "vault.settings.devices.open"
        const val ADD = "vault.settings.devices.add"
        const val BACK = "vault.deviceLink.back"
        const val TITLE = "vault.deviceLink.title"
        const val TIME = "vault.deviceLink.timeLeft"
        const val CANCEL = "vault.deviceLink.cancel"
        const val APPROVE_LINE = "vault.deviceLink.approve.line"
        const val FIELD = "vault.deviceLink.password"
        const val APPROVE = "vault.deviceLink.approve."
        const val BIOMETRIC = "vault.deviceLink.approveBiometric."
    }

    /** Attack: with quick unlock set up, a press of fingerprint or face drawn, or a line that names one. */
    @Test
    fun withQuickUnlockOnThePageOffersNoFingerprintOrFaceApprove() {
        val b = Bed()
        b.start("Ada's tablet", AppPlatform.IOS)
        b.quickUnlock(true)
        b.assertApprovalPage("Ada's tablet", AppPlatform.IOS, "quick unlock on")
        b.crashes.none()
    }

    /** Attack: with no quick unlock, the page drawn otherwise than before. */
    @Test
    fun withQuickUnlockOffThePageIsAsBefore() {
        val b = Bed()
        b.start("Ada's tablet", AppPlatform.ANDROID)
        b.quickUnlock(false)
        b.assertApprovalPage("Ada's tablet", AppPlatform.ANDROID, "quick unlock off")
        b.crashes.none()
    }

    /** Attack: quick unlock turned on and off while the page stands, and the page following it. */
    @Test
    fun turningQuickUnlockOnAndOffLeavesThePageAsItIs() {
        val b = Bed()
        b.start("Ada's tablet", AppPlatform.WEB)
        b.quickUnlock(false)
        val calm = b.page()
        for (round in 0 until 4) {
            b.quickUnlock(round % 2 == 0)
            assertEquals(calm, b.page(), "round $round: the rows")
            b.assertApprovalPage("Ada's tablet", AppPlatform.WEB, "round $round")
        }
        b.crashes.none()
    }

    /** Attack: with quick unlock set up, a press of the page that approves without the master password. */
    @Test
    fun withQuickUnlockOnOnlyTheMasterPasswordApproves() {
        val b = Bed()
        b.start("Ada's tablet", AppPlatform.IOS)
        b.quickUnlock(true)
        val standing = assertIs<DeviceLinkHost.Approvable>(b.host())
        // Every press of the page but Cancel, with nothing typed: none approves.
        for (p in b.presses().filter { it.id != CANCEL }) p.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.asks.biometrics, "no fingerprint or face asked")
        assertEquals(0, b.asks.typed, "an empty field asks nothing")
        assertIs<DeviceLinkHost.Approvable>(b.host(), "nothing approved")
        assertEquals(standing.deviceName, assertIs<DeviceLinkHost.Approvable>(b.host()).deviceName, "the same link")

        // Add this device with the master password approves, once.
        b.press(b.approve()).tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        b.seen()
        assertEquals(1, b.asks.typed, "the master password asked once")
        assertEquals(0, b.asks.biometrics, "no fingerprint or face asked")
        assertIs<DeviceLinkHost.Approved>(b.host(), "approved")
        b.crashes.none()
    }
}
