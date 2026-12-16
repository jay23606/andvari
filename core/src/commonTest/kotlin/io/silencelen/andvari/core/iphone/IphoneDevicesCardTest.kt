package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceRow
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.DevicesScreen
import io.silencelen.andvari.core.app.DigitsResult
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.HowDeviceJoined
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings' card Your devices in its first form: the press, the list it opens, its Close, and every road that ends an open. */
class IphoneDevicesCardTest {
    /** The engine's devices, counting every call and able to hold or fail the open. */
    private class Counted(val inner: DevicesApi) : DevicesApi by inner {
        var opens = 0
        var closes = 0
        var others = 0
        var gate: CompletableDeferred<PlainResult>? = null
        var answer: PlainResult? = null
        var fault = false

        override suspend fun openDevices(): PlainResult {
            opens++
            if (fault) throw IllegalStateException("fault-a")
            gate?.let { return it.await() }
            return answer ?: inner.openDevices()
        }

        override fun closeDevices() {
            closes++
            inner.closeDevices()
        }

        override suspend fun revokeDevice(device: DeviceRow, password: String): ProofResult {
            others++
            return inner.revokeDevice(device, password)
        }

        override suspend fun setRequireLink(enabled: Boolean, password: String): ProofResult {
            others++
            return inner.setRequireLink(enabled, password)
        }

        override suspend fun startDeviceLink(): PlainResult {
            others++
            return inner.startDeviceLink()
        }

        override fun deviceLinkToShow(screen: DeviceLinkHost.Shown): String? {
            others++
            return inner.deviceLinkToShow(screen)
        }

        override fun deviceLinkTimeLeftMs(): Long {
            others++
            return inner.deviceLinkTimeLeftMs()
        }

        override suspend fun submitDeviceDigits(screen: DeviceLinkHost.TypeDigits, digits: String): DigitsResult {
            others++
            return inner.submitDeviceDigits(screen, digits)
        }

        override suspend fun approveWithPassword(screen: DeviceLinkHost.Approvable, password: String): ProofResult {
            others++
            return inner.approveWithPassword(screen, password)
        }

        override suspend fun approveWithBiometrics(screen: DeviceLinkHost.Approvable, reason: String?): ProofResult {
            others++
            return inner.approveWithBiometrics(screen, reason)
        }

        override suspend fun cancelDeviceLink(): PlainResult {
            others++
            return inner.cancelDeviceLink()
        }

        override fun dismissDeviceLink() {
            others++
            inner.dismissDeviceLink()
        }
    }

    /** The fake, whose snapshot can say busy and whose content can be handed as a new instance over the same vault. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        val counted = Counted(fake.devices)
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state
        }

        override val devices: DevicesApi get() = counted

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        fun busyList(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun screen(): DevicesScreen? = assertNotNull(api.snapshot.account).devices

        /** The card's rows for [screen], built straight from it. */
        fun built(screen: DevicesScreen?): List<IphoneRow> = IphoneDevicesRows.card(IphoneForm(m, null, {}, {}), screen, false, false, false, screens.actions)

        fun noOtherAsked() = assertEquals(0, asks.others, "nothing of the devices but the open and the close")

        /** The list stands: its own presses are drawn, and no screen is left undrawn. */
        fun listDrawn() {
            val ids = ids()
            assertTrue(IphoneVaultRows.SETTINGS in ids && IphoneVaultRows.LOCK in ids, "the list: $ids")
            assertFalse(ids.any { it.startsWith("notDrawn.") }, "$ids")
        }
    }

    private companion object {
        const val ROOT = "vault.settings.devices."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val TWO_STEP_ROOT = "vault.settings.twoStep."
        const val TWO_STEP_OPEN = "vault.settings.twoStep.open"
        const val DELETION_ROOT = "vault.settings.deletion."
        const val DELETION_OPEN = "vault.settings.deletion.open"
        const val OPEN = "vault.settings.devices.open"
        const val TITLE = "vault.settings.devices.title"
        const val REVOKE_LINE = "vault.settings.devices.revokeLine"
        const val ADD = "vault.settings.devices.add"
        const val CLOSE = "vault.settings.devices.close"
        const val PASSWORD_FIELD = "vault.settings.devices.password"
        const val REVOKE = "vault.settings.devices.revoke."

        /** The setting's rows while its state is not known: its name, what it does, its state, and both presses. */
        val SETTING = listOf("title", "body", "state", "on", "off").map { "vault.settings.devices.requireLink.$it" }
        const val SEP = "  ·  "
        const val DAY_A = 1_700_000_000_000L
        const val DAY_B = 1_760_000_000_000L

        const val DEVICE = "vault.settings.devices.device."
        fun state(n: Int) = "vault.settings.devices.device.$n.state"

        /** The rows of the devices' entries in [rows], in their order: one row per device, of the model's number for it. */
        fun devices(rows: List<IphoneRow>): List<IphoneRow.Many> = rows.filterIsInstance<IphoneRow.Many>().filter { it.id.startsWith(DEVICE) }

        /** The one entry of the device at place [n]: its name line as its title, how it joined as its second line. */
        fun device(rows: List<IphoneRow>, n: Int): IphoneEntry = devices(rows)[n].entries.single()

        /** [ids] with each device entry's row id, which holds the model's number for it, said as "device". */
        fun numberless(ids: List<String>): List<String> = ids.map { if (Regex("vault\\.settings\\.devices\\.device\\.[0-9]+").matches(it)) "device" else it }

        fun turned(): String = "left" + Char(0x202E) + "right"
        fun broken(): String = "first" + Char(0x0A) + "second"
        fun long(): String = "n".repeat(500)

        fun row(id: String, name: String, how: HowDeviceJoined, live: Boolean, current: Boolean, linkedFrom: String = "", version: String = "ver-a") =
            DeviceRow(id, AppPlatform.IOS, name, version, DAY_A, DAY_B, live, how, linkedFrom, current)

        fun screen(rows: List<DeviceRow>) = DevicesScreen(rows, false, false)
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    private fun textOf(rows: List<IphoneRow>, id: String): IphoneText = when (val r = rows.single { it.id == id }) {
        is IphoneRow.Line -> r.text
        is IphoneRow.Title -> r.text
        is IphoneRow.Press -> r.label
        else -> throw AssertionError(id)
    }

    private fun entry(rows: List<IphoneRow>, id: String): Pair<IphonePlaceholder, List<String>> {
        val p = ph(textOf(rows, id), id)
        return p.placeholder to p.args
    }

    /** The placeholder and values of a device entry's second line, how it joined. */
    private fun joined(e: IphoneEntry): Pair<IphonePlaceholder, List<String>> {
        val p = ph(assertNotNull(e.detail, "how it joined"), "joined")
        return p.placeholder to p.args
    }

    private fun look(rows: List<IphoneRow>, id: String): IphoneLineLook = assertIs<IphoneRow.Line>(rows.single { it.id == id }, id).look

    /** Attack: the press out of place, drawn on a stopped copy, or enabled while the engine is busy. */
    @Test
    fun theClosedPressStandsAfterTheTwoStepCardAndBeforeThePasswordCard() {
        val b = Bed()
        b.open()
        val ids = b.ids()
        assertEquals(1, ids.count { it == OPEN }, "once: $ids")
        val lastTwoStep = ids.indexOfLast { it.startsWith(TWO_STEP_ROOT) }
        assertTrue(lastTwoStep >= 0, "the bed: the two-step card: $ids")
        assertEquals(lastTwoStep + 1, ids.indexOf(OPEN), "directly after the two-step card: $ids")
        assertEquals(ids.indexOf(OPEN) + 1, ids.indexOf(IphonePassChangeRows.OPEN), "directly before the password's card: $ids")
        assertEquals(listOf(OPEN), b.card(), "closed: the press alone")
        val p = b.press(OPEN)
        assertEquals(IphonePlaceholder.DEVICES, ph(p.label, "label").placeholder)
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertTrue(p.enabled, "free: enabled")
        assertFalse(b.press(OPEN, b.busyList()).enabled, "busy: not enabled")

        val c = Bed()
        c.fakeContent().stopAtJump()
        c.seen()
        assertTrue(assertNotNull(c.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: stopped")
        c.open()
        assertEquals(emptyList(), c.card(), "not offered on a stopped copy")
        b.noOtherAsked()
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a second press, a kept tap or a direct call asks again while the open is awaited; a road keeps the mark. */
    @Test
    fun theOpenAsksOnceWhileAwaitedAndAgainAfterEveryEnd() {
        val b = Bed()
        b.open()
        val first = CompletableDeferred<PlainResult>()
        b.asks.gate = first
        val kept = b.press(OPEN)
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.asks.opens)
        assertTrue(b.m.devicesOpenAwaited, "awaited")
        assertFalse(b.press(OPEN).enabled, "not enabled while awaited")
        b.press(OPEN).tap.press(emptyMap())
        kept.tap.press(emptyMap())
        b.screens.actions.openDevices {}
        b.seen()
        assertEquals(1, b.asks.opens, "nothing more asked while awaited")

        // An answer lets the mark go.
        first.complete(PlainResult.UNREACHABLE)
        b.seen()
        assertFalse(b.m.devicesOpenAwaited, "an answer")
        b.asks.gate = null
        b.asks.answer = PlainResult.UNREACHABLE
        b.tap(OPEN)
        assertEquals(2, b.asks.opens, "asked again after an answer")

        // A fault lets it go.
        b.asks.fault = true
        b.tap(OPEN)
        assertEquals(3, b.asks.opens)
        assertFalse(b.m.devicesOpenAwaited, "a fault")
        b.asks.fault = false
        b.tap(OPEN)
        assertEquals(4, b.asks.opens, "asked again after a fault")

        // A lock lets it go.
        val second = CompletableDeferred<PlainResult>()
        b.asks.gate = second
        b.tap(OPEN)
        assertEquals(5, b.asks.opens)
        assertTrue(b.m.devicesOpenAwaited)
        b.lock()
        assertFalse(b.m.devicesOpenAwaited, "a lock")
        b.unlock()
        b.open()
        b.tap(OPEN)
        assertEquals(6, b.asks.opens, "asked again after a lock")

        // A new content lets it go.
        b.api.other = true
        b.seen()
        assertFalse(b.m.devicesOpenAwaited, "a new content")
        b.open()
        b.screens.actions.openDevices {}
        b.seen()
        assertEquals(7, b.asks.opens, "asked again after a new content")

        // The model's close lets it go.
        assertTrue(b.m.devicesOpenAwaited)
        b.m.close()
        assertFalse(b.m.devicesOpenAwaited, "the model's close")
        second.complete(PlainResult.UNREACHABLE)
        b.noOtherAsked()
    }

    /** Attack: this device not first, a device out of the engine's order, a line with another entry or values, or a row past Close. */
    @Test
    fun threeDevicesAreDrawnThisOneFirstThenTheEnginesOrder() {
        val b = Bed()
        val a = row("id-a", "name-a", HowDeviceJoined.REGISTERED, live = true, current = false)
        val here = row("id-b", "name-b", HowDeviceJoined.PASSWORD, live = true, current = true, version = "ver-b")
        val c = row("id-c", "name-c", HowDeviceJoined.LINKED, live = false, current = false, linkedFrom = "name-a")
        val rows = b.built(screen(listOf(a, here, c)))
        assertEquals(
            listOf(TITLE, REVOKE_LINE, "device", state(0), "device", state(1), "device", state(2), PASSWORD_FIELD) + SETTING + listOf(ADD, CLOSE),
            numberless(rows.map { it.id }),
        )
        assertEquals(3, devices(rows).size, "one row of one entry per device")

        assertIs<IphoneRow.Title>(rows.single { it.id == TITLE })
        assertEquals(IphonePlaceholder.DEVICES, entry(rows, TITLE).first)
        assertEquals(IphoneSentences.line(screen(emptyList()).revokeLine).shown(), textOf(rows, REVOKE_LINE).shown())
        assertEquals(IphoneLineLook.QUIET, look(rows, REVOKE_LINE))

        val mark = IphoneText.ph(IphonePlaceholder.DEVICE_THIS_ONE).shown()
        assertEquals("name-b" + SEP + "ios" + SEP + mark, device(rows, 0).title.shown())
        assertEquals("name-a" + SEP + "ios", device(rows, 1).title.shown())
        assertEquals("name-c" + SEP + "ios", device(rows, 2).title.shown())
        assertEquals(IphonePlaceholder.DEVICE_JOINED_PASSWORD, joined(device(rows, 0)).first)
        assertEquals(IphonePlaceholder.DEVICE_JOINED_REGISTERED, joined(device(rows, 1)).first)
        assertEquals(IphonePlaceholder.DEVICE_JOINED_LINKED to listOf("name-a"), joined(device(rows, 2)))
        val days = listOf(daySlot(DAY_A), daySlot(DAY_B))
        assertEquals(IphonePlaceholder.DEVICE_LIVE to days + "ver-b", entry(rows, state(0)))
        assertEquals(IphonePlaceholder.DEVICE_LIVE to days + "ver-a", entry(rows, state(1)))
        assertEquals(IphonePlaceholder.DEVICE_NOT_LIVE to days + "ver-a", entry(rows, state(2)))
        for (n in 0 until 3) assertEquals(IphoneLineLook.QUIET, look(rows, state(n)))
        assertEquals(emptyList(), device(rows, 0).menu, "this device: no menu")
        for (n in 1 until 3) assertEquals(listOf(IphonePlaceholder.DEVICE_REVOKE), device(rows, n).menu.map { ph(it.label, "press").placeholder }, "device $n: its one press")
        assertEquals(IphonePlaceholder.DEVICE_ADD, entry(rows, ADD).first)
        assertEquals(IphonePressStyle.SECOND, assertIs<IphoneRow.Press>(rows.single { it.id == ADD }).style)

        // A second row with the same device id gets no sign-out press of its own.
        val twice = b.built(screen(listOf(a, here, row("id-a", "name-a2", HowDeviceJoined.PASSWORD, live = true, current = false))))
        assertEquals(1, devices(twice).flatMap { it.entries }.flatMap { it.menu }.count { it.id.startsWith(REVOKE) }, "one press for one id")
        val ids = twice.map { it.id } + devices(twice).flatMap { it.entries }.flatMap { it.menu }.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        val close = assertIs<IphoneRow.Press>(rows.single { it.id == CLOSE })
        assertEquals(IphonePlaceholder.CLOSE, ph(close.label, "close").placeholder)
        assertTrue(close.enabled)

        // The other ways of joining take their own entries.
        val more = b.built(screen(listOf(row("id-d", "name-d", HowDeviceJoined.RECOVERED, true, false), row("id-e", "name-e", HowDeviceJoined.NOT_KNOWN, true, false))))
        assertEquals(IphonePlaceholder.DEVICE_JOINED_RECOVERED, joined(device(more, 0)).first)
        assertEquals(IphonePlaceholder.DEVICE_JOINED_NOT_KNOWN, joined(device(more, 1)).first)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a hostile name or linked-from text breaks its row, turns the reading direction, or reaches an id or another row. */
    @Test
    fun aHostileNameStaysInItsOwnLineAndNoIdHoldsADevice() {
        val b = Bed()
        val plain = listOf(
            row("id-a", "name-a", HowDeviceJoined.LINKED, true, true, linkedFrom = "name-b"),
            row("id-b", "name-b", HowDeviceJoined.PASSWORD, false, false),
            row("id-c", "name-c", HowDeviceJoined.LINKED, true, false, linkedFrom = "name-a"),
        )
        val hostileNames = listOf(turned(), broken(), long())
        val hostile = listOf(
            row("id-a", turned(), HowDeviceJoined.LINKED, true, true, linkedFrom = broken(), version = turned()),
            row("id-b", broken(), HowDeviceJoined.PASSWORD, false, false),
            row("id-c", long(), HowDeviceJoined.LINKED, true, false, linkedFrom = long()),
        )
        val calm = b.built(screen(plain))
        val rows = b.built(screen(hostile))
        assertEquals(numberless(calm.map { it.id }), numberless(rows.map { it.id }), "the ids do not move")
        for (n in hostile.indices) {
            val shown = device(rows, n).title.shown()
            assertTrue(shown.startsWith(ItemText.label(hostileNames[n])), "name $n")
            assertFalse(Char(0x0A) in shown || Char(0x202E) in shown, "name $n is one plain line")
            assertTrue(shown.length < 300, "name $n is cut")
        }
        assertEquals(listOf(ItemText.label(broken())), joined(device(rows, 0)).second)
        assertEquals(listOf(ItemText.label(long())), joined(device(rows, 2)).second)
        for (id in listOf(TITLE, REVOKE_LINE, ADD, CLOSE)) assertEquals(textOf(calm, id).shown(), textOf(rows, id).shown(), id)
        assertEquals(joined(device(calm, 1)), joined(device(rows, 1)))
        val ids = rows.map { it.id } + devices(rows).flatMap { it.entries }.flatMap { e -> listOf(e.id) + e.menu.map { it.id } }
        assertEquals(ids.size, ids.toSet().size, "distinct: $ids")
        val held = listOf("id-a", "id-b", "id-c", "name-", "ver-") + hostileNames
        for (id in ids) for (h in held) assertFalse(h in id, "$id holds a device's value")

        val empty = b.built(screen(emptyList()))
        assertEquals(listOf(TITLE, REVOKE_LINE, PASSWORD_FIELD) + SETTING + listOf(ADD, CLOSE), empty.map { it.id })
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: Close asks nothing, or a way off the page leaves the list hidden or asks the engine what Android does not. */
    @Test
    fun closeAndEveryWayOffDoAsTheTwoStepCardAndTheListIsDrawnAfter() {
        val b = Bed()
        b.open()
        b.tap(OPEN)
        assertNotNull(b.screen(), "the bed: open")
        val card = b.card()
        assertEquals(TITLE, card.first())
        assertEquals(CLOSE, card.last())
        assertFalse(OPEN in card, "$card")
        assertTrue(b.press(CLOSE).enabled)

        b.tap(CLOSE)
        assertEquals(1, b.asks.closes)
        assertNull(b.screen(), "closed")
        assertEquals(listOf(OPEN), b.card())

        // The way back asks nothing; the list stands, and the card stands open again in Settings.
        b.tap(OPEN)
        b.back()
        assertFalse(b.m.settingsOnShow())
        assertEquals(1, b.asks.closes, "the way back asks nothing")
        b.listDrawn()
        b.open()
        assertEquals(TITLE, b.card().first(), "still open")

        // A lock asks nothing; the list stands after the unlock.
        b.lock()
        b.unlock()
        assertEquals(1, b.asks.closes, "a lock asks nothing")
        b.listDrawn()

        // A new content: the page goes, nothing is asked, and the list stands.
        b.open()
        if (b.screen() == null) b.tap(OPEN)
        b.api.other = true
        b.seen()
        assertFalse(b.m.settingsOnShow())
        assertEquals(1, b.asks.closes, "a new content asks nothing")
        b.listDrawn()
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a direct call of the open or the close while Settings does not stand, or while another page stands over it. */
    @Test
    fun aDirectCallOffTheCardAsksNothing() {
        val b = Bed()
        b.screens.actions.openDevices {}
        b.seen()
        assertEquals(0, b.asks.opens, "the list stands: no open")

        // Open in the engine, the page left: the close asks nothing.
        b.open()
        b.tap(OPEN)
        assertNotNull(b.screen())
        b.back()
        b.screens.actions.closeDevices()
        b.seen()
        assertEquals(0, b.asks.closes, "the list stands: no close")
        assertNotNull(b.screen())

        // An export stands over Settings: neither the close nor the open asks.
        b.open()
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        assertNotNull(b.fakeContent().state.exporting, "the bed: an export over the page")
        assertFalse(TITLE in b.ids(), "the export's page stands")
        b.screens.actions.closeDevices()
        b.seen()
        assertEquals(0, b.asks.closes, "an export over the page: no close")
        b.screens.actions.closeExport()
        b.seen()
        assertTrue(TITLE in b.ids(), "the page again")
        b.tap(CLOSE)
        assertEquals(1, b.asks.closes)
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        assertNotNull(b.fakeContent().state.exporting, "the bed: an export over the page")
        val before = b.asks.opens
        b.screens.actions.openDevices {}
        b.seen()
        assertEquals(before, b.asks.opens, "an export over the page: no open")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an id outside the card, or one that stands twice beside the other cards of Settings, all three open. */
    @Test
    fun everyIdIsTheCardsOnceBesideTheOtherOpenCards() {
        val b = Bed()
        val all = b.built(screen(listOf(row("id-a", "name-a", HowDeviceJoined.REGISTERED, true, true), row("id-b", "name-b", HowDeviceJoined.LINKED, false, false, "name-a")))) +
            b.built(screen(emptyList())) + b.built(null)
        for (id in all.map { it.id }) assertTrue(id.startsWith(ROOT), id)

        b.open()
        b.tap(TWO_STEP_OPEN)
        b.tap(DELETION_OPEN)
        b.tap(OPEN)
        val account = assertNotNull(b.api.snapshot.account)
        assertNotNull(account.twoStep, "the bed: two-step open")
        assertNotNull(account.deletion, "the bed: deletion open")
        assertNotNull(account.devices, "the bed: devices open")
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "distinct: $ids")
        assertTrue(ids.any { it.startsWith(TWO_STEP_ROOT) } && ids.any { it.startsWith(DELETION_ROOT) })
        assertTrue(TITLE in ids && CLOSE in ids, "$ids")
        b.noOtherAsked()
        b.crashes.none()
    }
}
