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
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAccount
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

/** Settings' card Your devices: the setting that new devices must be linked, its state as this device knows it, and its presses. */
class IphoneDevicesLinkSettingTest {
    /** The engine's devices, keeping every setting asked and able to hold or fail one. */
    private class Counted(val inner: DevicesApi) : DevicesApi by inner {
        var opens = 0
        var others = 0
        var revokes = 0
        val links = ArrayList<Pair<Boolean, String>>()
        var gate: CompletableDeferred<ProofResult>? = null
        var fault = false
        var openAnswer: PlainResult? = null

        override suspend fun openDevices(): PlainResult {
            opens++
            return openAnswer ?: inner.openDevices()
        }

        override suspend fun revokeDevice(device: DeviceRow, password: String): ProofResult {
            revokes++
            return inner.revokeDevice(device, password)
        }

        override suspend fun setRequireLink(enabled: Boolean, password: String): ProofResult {
            links += enabled to password
            if (fault) throw IllegalStateException("fault-l")
            gate?.let { return it.await() }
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
        val drawings = ArrayList<List<IphoneRow>>()

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = rowsWithMenus(list).also { drawings += it }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun choices(): List<String> = card().filter { it == LINK_ON || it == LINK_OFF }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun input(): IphoneRow.Input = assertIs<IphoneRow.Input>(all().single { it.id == FIELD }, FIELD)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun state(): IphonePlaceholder = assertIs<IphoneText.Ph>(line(LINK_STATE).text).placeholder
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun openCard() {
            if (screen() == null) tap(OPEN)
            assertNotNull(screen(), "the bed: the card is open")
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

        fun account(): FakeAccount = assertNotNull(api.fake.session, "the bed: signed in").account
        fun publish() {
            api.fake.publish()
            seen()
        }

        fun screen(): DevicesScreen? = api.snapshot.account?.devices

        /** Settings drawn, the card open, and the account's devices this one and one other. */
        fun two() {
            val list = account().devices
            list.removeAll { it.deviceId != api.fake.deviceId }
            account().addDevice("name-a", AppPlatform.IOS, HowDeviceJoined.REGISTERED)
            if (!m.settingsOnShow()) open()
            openCard()
            publish()
            assertEquals(2, assertNotNull(screen()).devices.size, "the bed: two devices")
        }

        fun revokeId(): String = card().first { it.startsWith(REVOKE) }

        /** The ids of this device's rows, then the other's: each entry's row, the other's one press, each state line. */
        fun devices(): List<String> {
            val here = screens.actions.deviceNumber(assertNotNull(screen()).devices.single { it.current })
            val ra = revokeId()
            return listOf("$DEVICE$here", "${DEVICE}0.state", "$DEVICE${ra.removePrefix(REVOKE)}", ra, "${DEVICE}1.state")
        }

        fun pressLink(id: String, word: String = FakeScenes.PASSWORD, list: IphoneRowList = screens.rows) {
            press(id, list).tap.press(mapOf(FIELD to word))
            seen()
        }

        fun direct(next: Boolean, word: String = FakeScenes.PASSWORD) {
            screens.actions.setRequireLink(next, word) {}
            seen()
        }

        /** Nothing of the devices but the open and the setting was ever asked. */
        fun noOtherAsked() {
            assertEquals(0, asks.revokes, "no sign-out")
            assertEquals(0, asks.others, "no device link")
        }

        /** No drawing this bed read holds [typed] in an id or a text. */
        fun nothingHolds(vararg typed: String) {
            assertTrue(drawings.size < 100_000, "bounded")
            for (rows in drawings) for (r in rows) {
                val shown = textsOf(r).map { it.shown() }
                val ids = listOf(r.id) + if (r is IphoneRow.Many) r.entries.map { it.id } else emptyList()
                for (t in typed) {
                    for (id in ids) assertFalse(t in id, "$id holds a typed text")
                    for (s in shown) assertFalse(t in s, "${r.id} draws a typed text")
                }
            }
        }
    }

    private companion object {
        const val ROOT = "vault.settings.devices."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val OPEN = "vault.settings.devices.open"
        const val TITLE = "vault.settings.devices.title"
        const val REVOKE_LINE = "vault.settings.devices.revokeLine"
        const val ADD = "vault.settings.devices.add"
        const val CLOSE = "vault.settings.devices.close"
        const val FIELD = "vault.settings.devices.password"
        const val REVOKE = "vault.settings.devices.revoke."
        const val DEVICE = "vault.settings.devices.device."
        const val LINK_TITLE = "vault.settings.devices.requireLink.title"
        const val LINK_BODY = "vault.settings.devices.requireLink.body"
        const val LINK_STATE = "vault.settings.devices.requireLink.state"
        const val LINK_ON = "vault.settings.devices.requireLink.on"
        const val LINK_OFF = "vault.settings.devices.requireLink.off"
        const val WRONG_WORD = "amber-orchard-47"

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            else -> null
        }

        /** Every text [r] draws: its own, or each of its entries' lines. */
        fun textsOf(r: IphoneRow): List<IphoneText> =
            if (r is IphoneRow.Many) r.entries.flatMap { listOfNotNull(it.title, it.detail, it.mark) } else listOfNotNull(textOf(r))
    }

    /** Attack: a row out of place, a state drawn that is not the screen's, a choice offered twice or not at all, or a press enabled while it must not be. */
    @Test
    fun theSettingStandsAfterTheFieldWithBothChoicesWhileNotKnownAndTheOtherOnceKnown() {
        val b = Bed()
        b.two()
        val ra = b.revokeId()
        val setting = listOf(LINK_TITLE, LINK_BODY, LINK_STATE)
        assertEquals(listOf(TITLE, REVOKE_LINE) + b.devices() + FIELD + setting + listOf(LINK_ON, LINK_OFF, ADD, CLOSE), b.card())

        val title = assertIs<IphoneRow.Title>(b.all().single { it.id == LINK_TITLE })
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_TITLE, assertIs<IphoneText.Ph>(title.text).placeholder)
        val body = b.line(LINK_BODY)
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_BODY, assertIs<IphoneText.Ph>(body.text).placeholder)
        assertEquals(IphoneLineLook.QUIET, body.look)
        assertEquals(IphoneLineLook.QUIET, b.line(LINK_STATE).look)
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_UNKNOWN, b.state())
        val labels = mapOf(LINK_ON to IphonePlaceholder.DEVICE_REQUIRE_LINK_ON, LINK_OFF to IphonePlaceholder.DEVICE_REQUIRE_LINK_OFF)
        for ((id, label) in labels) {
            val p = b.press(id)
            assertEquals(label, assertIs<IphoneText.Ph>(p.label, id).placeholder)
            assertEquals(IphonePressStyle.SECOND, p.style)
            assertEquals(listOf(FIELD), p.sends, "it sends the field and is drawn off while it is empty")
            assertTrue(p.enabled, "free: enabled")
            assertFalse(b.press(id, b.busyList()).enabled, "busy: not enabled")
        }

        // Known on: the on line and only the off press.
        b.pressLink(LINK_ON)
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_IS_ON, b.state())
        assertEquals(listOf(LINK_OFF), b.choices())
        assertEquals(listOf(TITLE, REVOKE_LINE) + b.devices() + FIELD + setting + listOf(LINK_OFF, ADD, CLOSE), b.card())

        // Known off: the off line and only the on press.
        b.pressLink(LINK_OFF)
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_IS_OFF, b.state())
        assertEquals(listOf(LINK_ON), b.choices())
        assertEquals(listOf(true to FakeScenes.PASSWORD, false to FakeScenes.PASSWORD), b.asks.links)

        // While an ask of the card is awaited, no press of the setting is enabled.
        b.asks.gate = CompletableDeferred()
        b.pressLink(LINK_ON, WRONG_WORD)
        assertTrue(b.m.devicesOpenAwaited, "the bed: awaited")
        assertFalse(b.press(LINK_ON).enabled, "awaited: not enabled")
        assertFalse(b.press(ra).enabled, "awaited: the sign-out not enabled")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: while a press is awaited, and after a done that left the engine's screen as it was, the state line shows the pressed value. */
    @Test
    fun theStateLineStaysTheStandingScreensWhileAPressIsAwaitedAndAfterADoneThatChangedNothing() {
        val b = Bed()
        b.two()
        val gate = CompletableDeferred<ProofResult>()
        b.asks.gate = gate
        b.pressLink(LINK_ON)
        assertEquals(1, b.asks.links.size, "the bed: asked")
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_UNKNOWN, b.state(), "awaited")
        assertEquals(listOf(LINK_ON, LINK_OFF), b.choices(), "awaited: both still drawn")
        assertFalse(b.press(LINK_ON).enabled || b.press(LINK_OFF).enabled, "awaited: both not enabled")
        gate.complete(ProofResult.DONE)
        b.seen()
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_UNKNOWN, b.state(), "a done the screen did not draw")
        assertEquals(listOf(LINK_ON, LINK_OFF), b.choices(), "after the done: both drawn")
        b.crashes.none()
    }

    /** Attack: a second ask while one is awaited, another choice asked, no ask again after an end, or a sign-out reached. */
    @Test
    fun aPressAsksOnceWithItsChoiceAndAgainAfterEveryEnd() {
        val b = Bed()
        b.two()
        val gate = CompletableDeferred<ProofResult>()
        b.asks.gate = gate
        val kept = b.press(LINK_ON)
        kept.tap.press(mapOf(FIELD to WRONG_WORD))
        b.seen()
        assertEquals(listOf(true to WRONG_WORD), b.asks.links)

        val opens = b.asks.opens
        b.pressLink(LINK_ON)
        b.pressLink(LINK_OFF)
        b.press(b.revokeId()).tap.press(mapOf(FIELD to WRONG_WORD))
        b.seen()
        kept.tap.press(mapOf(FIELD to WRONG_WORD))
        b.seen()
        b.screens.actions.openDevices {}
        b.direct(false)
        b.direct(true)
        assertEquals(1, b.asks.links.size, "nothing more asked while awaited")
        assertEquals(opens, b.asks.opens, "no open while awaited")

        // An answer.
        gate.complete(ProofResult.WRONG_PASSWORD)
        b.seen()
        assertFalse(b.m.devicesOpenAwaited, "an answer")
        b.asks.gate = null
        b.pressLink(LINK_OFF, WRONG_WORD)
        assertEquals(2, b.asks.links.size, "asked again after an answer")
        assertEquals(false to WRONG_WORD, b.asks.links.last(), "its own choice")

        // A fault.
        b.asks.fault = true
        b.pressLink(LINK_ON, WRONG_WORD)
        b.asks.fault = false
        assertEquals(3, b.asks.links.size)
        assertFalse(b.m.devicesOpenAwaited, "a fault")
        b.pressLink(LINK_ON, WRONG_WORD)
        assertEquals(4, b.asks.links.size, "asked again after a fault")

        // A lock.
        b.asks.gate = CompletableDeferred()
        b.pressLink(LINK_ON, WRONG_WORD)
        assertEquals(5, b.asks.links.size)
        b.lock()
        assertFalse(b.m.devicesOpenAwaited, "a lock")
        b.unlock()
        b.asks.gate = null
        b.open()
        b.openCard()
        b.pressLink(LINK_ON, WRONG_WORD)
        assertEquals(6, b.asks.links.size, "asked again after a lock")

        // A new content: the model asks again at once; the press, whose run under the old content still waits, once that run ends.
        val late = CompletableDeferred<ProofResult>()
        b.asks.gate = late
        b.pressLink(LINK_ON, WRONG_WORD)
        assertEquals(7, b.asks.links.size)
        b.api.other = true
        b.seen()
        assertFalse(b.m.devicesOpenAwaited, "a new content")
        b.asks.gate = null
        b.open()
        b.openCard()
        b.direct(true, WRONG_WORD)
        assertEquals(8, b.asks.links.size, "asked again after a new content")
        late.complete(ProofResult.STALE)
        b.seen()
        b.pressLink(LINK_ON, WRONG_WORD)
        assertEquals(9, b.asks.links.size, "the press asks again once its old run ended")
        b.noOtherAsked()
    }

    /** Attack: a kept press or a direct call asks for the very state the standing screen already knows. */
    @Test
    fun aChoiceTheStandingScreenDoesNotOfferIsNeverAsked() {
        val b = Bed()
        b.two()
        val keptOn = b.press(LINK_ON)
        val keptOff = b.press(LINK_OFF)
        b.pressLink(LINK_ON)
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_IS_ON, b.state(), "the bed: known on")
        assertEquals(1, b.asks.links.size)

        keptOn.tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        b.seen()
        b.direct(true)
        assertEquals(1, b.asks.links.size, "on while known on")

        b.direct(false)
        assertEquals(2, b.asks.links.size, "the offered choice is asked")
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_IS_OFF, b.state(), "the bed: known off")

        keptOff.tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        b.seen()
        b.direct(false)
        assertEquals(2, b.asks.links.size, "off while known off")
        assertEquals(listOf(true, false), b.asks.links.map { it.first })
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a direct call off the card, with nothing typed, while busy, or under a page or an engine screen. */
    @Test
    fun aDirectCallOffTheCardAsksNothing() {
        val b = Bed()
        b.two()
        b.direct(true, "")
        assertEquals(0, b.asks.links.size, "an empty password")
        b.api.busy = true
        b.seen()
        b.direct(true)
        b.api.busy = false
        b.seen()
        assertEquals(0, b.asks.links.size, "the engine busy")

        // A page over Settings.
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        assertNotNull(assertNotNull(b.api.fake.fakeContent).state.exporting, "the bed: an export over the page")
        b.direct(true)
        assertEquals(0, b.asks.links.size, "a page over it")
        b.screens.actions.closeExport()
        b.seen()

        // Settings not drawn.
        b.back()
        b.direct(true)
        assertEquals(0, b.asks.links.size, "Settings not drawn")

        // The card closed.
        b.open()
        b.tap(CLOSE)
        assertNull(b.screen(), "the bed: closed")
        b.direct(true)
        assertEquals(0, b.asks.links.size, "the card closed")

        // Open again: a direct call asks.
        b.openCard()
        b.direct(true, WRONG_WORD)
        assertEquals(listOf(true to WRONG_WORD), b.asks.links)

        // An engine screen over Settings.
        val o = Bed()
        o.two()
        o.m.run({ contacts.openContacts() })
        o.seen()
        assertNotNull(assertNotNull(o.api.snapshot.account).contacts, "the bed: contacts over Settings")
        o.direct(true)
        o.direct(false)
        assertEquals(0, o.asks.links.size, "no setting under the contacts")
        for (bed in listOf(b, o)) {
            bed.noOtherAsked()
            bed.crashes.none()
        }
    }

    /** Attack: the field keeps its text after the work ended, or a drawing holds what was typed. */
    @Test
    fun theFieldIsEmptiedOnEveryRoadAndNoDrawingHoldsWhatWasTyped() {
        val b = Bed()
        b.two()
        fun reset(): Int = b.input().reset

        // An answer.
        var before = reset()
        b.pressLink(LINK_ON, WRONG_WORD)
        var after = reset()
        assertTrue(after > before, "an answer: $before $after")

        // A fault.
        before = after
        b.asks.fault = true
        b.pressLink(LINK_OFF, WRONG_WORD)
        b.asks.fault = false
        after = reset()
        assertTrue(after > before, "a fault: $before $after")

        // A refusal at the press: the engine busy at the tap.
        val asked = b.asks.links.size
        val list = b.screens.rows
        before = reset()
        b.api.busy = true
        b.press(LINK_ON, list).tap.press(mapOf(FIELD to WRONG_WORD))
        b.api.busy = false
        b.seen()
        assertEquals(asked, b.asks.links.size, "the bed: nothing asked while busy")
        after = reset()
        assertTrue(after >= before, "a refusal: $before $after")

        // A lock while it is awaited.
        val gate = CompletableDeferred<ProofResult>()
        b.asks.gate = gate
        before = reset()
        b.pressLink(LINK_ON, WRONG_WORD)
        assertTrue(b.m.devicesOpenAwaited, "the bed: awaited")
        b.lock()
        gate.complete(ProofResult.STALE)
        b.seen()
        b.unlock()
        b.asks.gate = null
        b.open()
        b.openCard()
        after = reset()
        assertTrue(after != before || after == 0, "a lock: $before $after")
        assertFalse(b.press(LINK_ON).busy, "the run ended")

        b.nothingHolds(WRONG_WORD, FakeScenes.PASSWORD)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an answer said in another place than the open's, a refusal that changes the state drawn, or a done that leaves the old state. */
    @Test
    fun aDoneRedrawsTheSettingAndEveryOtherAnswerIsSaidWhereTheOpensIs() {
        val b = Bed()
        b.open()
        b.asks.openAnswer = PlainResult.UNREACHABLE
        b.tap(OPEN)
        val opened = assertNotNull(b.m.said.value, "the bed: the open's answer is said")
        b.asks.openAnswer = null
        b.two()

        b.pressLink(LINK_ON, WRONG_WORD)
        val wrong = assertNotNull(b.m.said.value, "a wrong password is said")
        assertEquals(ProofResult.WRONG_PASSWORD, wrong.result)
        assertEquals(opened.place, wrong.place)
        assertEquals(opened.section, wrong.section)
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_UNKNOWN, b.state(), "a refusal keeps the state")
        assertEquals(listOf(LINK_ON, LINK_OFF), b.choices())

        val gate = CompletableDeferred<ProofResult>()
        b.asks.gate = gate
        b.pressLink(LINK_OFF)
        gate.complete(ProofResult.NOT_POSSIBLE)
        b.seen()
        b.asks.gate = null
        val refused = assertNotNull(b.m.said.value)
        assertEquals(ProofResult.NOT_POSSIBLE, refused.result)
        assertEquals(opened.place, refused.place)
        assertEquals(opened.section, refused.section)
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_UNKNOWN, b.state())

        // Done: the state and the presses follow the screen the engine now gives.
        b.pressLink(LINK_OFF)
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_IS_OFF, b.state())
        assertEquals(listOf(LINK_ON), b.choices())

        // A refusal after it: the known state stays drawn.
        b.pressLink(LINK_ON, WRONG_WORD)
        val again = assertNotNull(b.m.said.value)
        assertEquals(ProofResult.WRONG_PASSWORD, again.result)
        assertEquals(opened.place, again.place)
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_IS_OFF, b.state())

        // A fault is contained and the page still draws.
        b.asks.fault = true
        b.pressLink(LINK_ON)
        b.asks.fault = false
        assertTrue(TITLE in b.card() && LINK_STATE in b.card(), "the card still draws")
        assertEquals(IphonePlaceholder.DEVICE_REQUIRE_LINK_IS_OFF, b.state())
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an id outside the card, or an id twice among fifty devices with both choices drawn. */
    @Test
    fun everyIdIsTheCardsOnceWithFiftyDevicesAndBothChoices() {
        val b = Bed()
        b.two()
        repeat(48) { b.account().addDevice("many-$it", AppPlatform.ANDROID, HowDeviceJoined.PASSWORD) }
        b.publish()
        assertEquals(50, assertNotNull(b.screen()).devices.size, "the bed: fifty")
        val card = b.card()
        assertEquals(listOf(LINK_ON, LINK_OFF), b.choices())
        assertEquals(card.size, card.toSet().size, "distinct")
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "distinct on the page")
        assertTrue(card.size < 1_000, "bounded")
        for (id in card) assertTrue(id.startsWith(ROOT), id)

        val known = IphoneDevicesRows.card(IphoneForm(b.m, null, {}, {}), DevicesScreen(emptyList(), true, true), false, false, false, b.screens.actions)
        assertEquals(listOf(TITLE, REVOKE_LINE, FIELD, LINK_TITLE, LINK_BODY, LINK_STATE, LINK_OFF, ADD, CLOSE), known.map { it.id })
        b.noOtherAsked()
        b.crashes.none()
    }
}
