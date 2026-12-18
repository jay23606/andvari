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
import io.silencelen.andvari.core.app.fake.FakeDevice
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Settings' card Your devices: the press that signs another device out, its one password field, and the device it means. */
class IphoneDevicesRevokeTest {
    /** The engine's devices, keeping every sign-out asked and able to hold or fail one. */
    private class Counted(val inner: DevicesApi) : DevicesApi by inner {
        var opens = 0
        var closes = 0
        var others = 0
        val revokes = ArrayList<Pair<DeviceRow, String>>()
        var gate: CompletableDeferred<ProofResult>? = null
        var fault = false
        var openAnswer: PlainResult? = null

        override suspend fun openDevices(): PlainResult {
            opens++
            return openAnswer ?: inner.openDevices()
        }

        override fun closeDevices() {
            closes++
            inner.closeDevices()
        }

        override suspend fun revokeDevice(device: DeviceRow, password: String): ProofResult {
            revokes += device to password
            if (fault) throw IllegalStateException("fault-b")
            gate?.let { return it.await() }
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
        val drawings = ArrayList<List<IphoneRow>>()
        lateinit var a: FakeDevice
        lateinit var c: FakeDevice

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = rowsWithMenus(list).also { drawings += it }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun input(): IphoneRow.Input = assertIs<IphoneRow.Input>(all().single { it.id == FIELD }, FIELD)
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
        fun standing(d: FakeDevice): DeviceRow = assertNotNull(screen()).devices.single { it.deviceId == d.deviceId }
        fun here(): DeviceRow = assertNotNull(screen()).devices.single { it.current }

        /** Settings drawn, the card open, and the account's devices this one, then a and c, in that order. */
        fun three() {
            val list = account().devices
            list.removeAll { it.deviceId != api.fake.deviceId }
            assertEquals(1, list.size, "the bed: this device alone")
            a = account().addDevice("name-a", AppPlatform.IOS, HowDeviceJoined.REGISTERED)
            c = account().addDevice("name-c", AppPlatform.IOS, HowDeviceJoined.LINKED)
            if (!m.settingsOnShow()) open()
            openCard()
            publish()
            assertEquals(3, assertNotNull(screen()).devices.size, "the bed: three devices")
        }

        fun add(name: String, at: Int? = null): FakeDevice {
            val d = account().addDevice(name, AppPlatform.IOS, HowDeviceJoined.PASSWORD)
            if (at != null) {
                account().devices.remove(d)
                account().devices.add(at, d)
            }
            publish()
            return d
        }

        fun drop(d: FakeDevice) {
            account().devices.remove(d)
            publish()
        }

        /** The id of the one press of the menu of the entry of the device named [deviceName]; null where it has none. */
        fun revokeOf(deviceName: String, rows: List<IphoneRow> = all()): String? {
            val found = rows.filterIsInstance<IphoneRow.Many>().filter { it.id.startsWith(DEVICE) }.flatMap { it.entries }.filter { it.title.shown().startsWith(deviceName + SEP) }
            assertTrue(found.isNotEmpty(), "the bed: $deviceName is drawn")
            val menu = found.first().menu
            assertTrue(menu.size <= 1, "at most one press: ${menu.map { it.id }}")
            return menu.singleOrNull()?.id?.takeIf { it.startsWith(REVOKE) }
        }

        /** The ids a device's rows have on the card: its entry's row, its menu's press where one is given, its state line at [n]. */
        fun device(n: Int, number: Long, revoke: String? = null): List<String> = listOfNotNull("$DEVICE$number", revoke, "$DEVICE$n.state")

        fun pressRevoke(id: String, word: String = FakeScenes.PASSWORD, list: IphoneRowList = screens.rows) {
            press(id, list).tap.press(mapOf(FIELD to word))
            seen()
        }

        fun direct(number: Long, word: String = FakeScenes.PASSWORD) {
            screens.actions.revokeDevice(number, word) {}
            seen()
        }

        fun lastAsked(): DeviceRow = asks.revokes.last().first

        /** Nothing of the devices but the open, the close and the sign-out was ever asked. */
        fun noOtherAsked() = assertEquals(0, asks.others, "no setting and no device link")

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
        const val SEP = "  ·  "
        const val WRONG_WORD = "amber-orchard-47"

        /** The setting's rows while its state is not known: its name, what it does, its state, and both presses. */
        val SETTING = listOf("title", "body", "state", "on", "off").map { "vault.settings.devices.requireLink.$it" }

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

    private fun numberOf(id: String): Long = assertNotNull(id.removePrefix(REVOKE).toLongOrNull(), id)

    /** Attack: a press for this device, a press out of place, a field that is not hidden, or a press enabled while it must not be. */
    @Test
    fun eachOtherDeviceHasItsPressThenOneHiddenFieldTheQuietLineAndClose() {
        val b = Bed()
        b.three()
        val card = b.card()
        assertNull(b.revokeOf(b.here().name), "no press for this device: $card")
        val ra = assertNotNull(b.revokeOf("name-a"), "$card")
        val rc = assertNotNull(b.revokeOf("name-c"), "$card")
        val here = b.screens.actions.deviceNumber(b.here())
        assertEquals(listOf(TITLE, REVOKE_LINE) + b.device(0, here) + b.device(1, numberOf(ra), ra) + b.device(2, numberOf(rc), rc) + listOf(FIELD) + SETTING + listOf(ADD, CLOSE), card)
        assertNotEquals(ra, rc)

        for (id in listOf(ra, rc)) {
            val p = b.press(id)
            assertEquals(IphonePlaceholder.DEVICE_REVOKE, assertIs<IphoneText.Ph>(p.label, id).placeholder)
            assertEquals(IphonePressStyle.DANGER, p.style, "a menu's losing press")
            assertEquals(listOf(FIELD), p.sends, "it sends the field and is drawn off while it is empty")
            assertTrue(p.enabled, "free: enabled")
            assertFalse(b.press(id, b.busyList()).enabled, "busy: not enabled")
        }
        val field = b.input()
        assertEquals(IphoneInputKind.MASTER_PASSWORD, field.kind)
        assertTrue(field.kind.secret, "hidden")
        assertFalse(field.echo, "never echoed")
        assertEquals(IphonePlaceholder.PASSWORD_FIELD, assertIs<IphoneText.Ph>(field.label).placeholder)

        // While an ask of the card is awaited, no press is enabled.
        b.asks.gate = CompletableDeferred()
        b.pressRevoke(ra)
        assertTrue(b.m.devicesOpenAwaited, "the bed: awaited")
        assertFalse(b.press(ra).enabled || b.press(rc).enabled, "awaited: not enabled")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a second ask while one is awaited, another device asked, or no ask again after an end. */
    @Test
    fun aPressAsksOnceWithTheStandingRowAndAgainAfterEveryEnd() {
        val b = Bed()
        b.three()
        val ra = assertNotNull(b.revokeOf("name-a"))
        val rc = assertNotNull(b.revokeOf("name-c"))
        val gate = CompletableDeferred<ProofResult>()
        b.asks.gate = gate
        val kept = b.press(ra)
        val row = b.standing(b.a)
        kept.tap.press(mapOf(FIELD to WRONG_WORD))
        b.seen()
        assertEquals(1, b.asks.revokes.size)
        assertSame(row, b.asks.revokes.single().first, "the very row that stands")
        assertEquals(WRONG_WORD, b.asks.revokes.single().second)

        val opens = b.asks.opens
        b.pressRevoke(ra)
        b.pressRevoke(rc)
        kept.tap.press(mapOf(FIELD to WRONG_WORD))
        b.screens.actions.openDevices {}
        b.direct(numberOf(rc))
        b.seen()
        assertEquals(1, b.asks.revokes.size, "nothing more asked while awaited")
        assertEquals(opens, b.asks.opens, "no open while awaited")

        // An answer.
        gate.complete(ProofResult.WRONG_PASSWORD)
        b.seen()
        assertFalse(b.m.devicesOpenAwaited, "an answer")
        b.asks.gate = null
        b.pressRevoke(ra, WRONG_WORD)
        assertEquals(2, b.asks.revokes.size, "asked again after an answer")

        // A fault.
        b.asks.fault = true
        b.pressRevoke(ra, WRONG_WORD)
        b.asks.fault = false
        assertEquals(3, b.asks.revokes.size)
        assertFalse(b.m.devicesOpenAwaited, "a fault")
        b.pressRevoke(ra, WRONG_WORD)
        assertEquals(4, b.asks.revokes.size, "asked again after a fault")

        // A lock.
        b.asks.gate = CompletableDeferred()
        b.pressRevoke(ra, WRONG_WORD)
        assertEquals(5, b.asks.revokes.size)
        b.lock()
        assertFalse(b.m.devicesOpenAwaited, "a lock")
        b.unlock()
        b.asks.gate = null
        b.open()
        b.openCard()
        b.pressRevoke(assertNotNull(b.revokeOf("name-a")), WRONG_WORD)
        assertEquals(6, b.asks.revokes.size, "asked again after a lock")

        // A new content.
        b.asks.gate = CompletableDeferred()
        b.pressRevoke(assertNotNull(b.revokeOf("name-a")), WRONG_WORD)
        assertEquals(7, b.asks.revokes.size)
        b.api.other = true
        b.seen()
        assertFalse(b.m.devicesOpenAwaited, "a new content")
        b.asks.gate = null
        b.open()
        b.openCard()
        b.pressRevoke(assertNotNull(b.revokeOf("name-a")), WRONG_WORD)
        assertEquals(8, b.asks.revokes.size, "asked again after a new content")
        for ((asked, _) in b.asks.revokes) assertEquals(b.a.deviceId, asked.deviceId, "only that device")
        b.noOtherAsked()
    }

    /** Attack: a kept press reaches the device that now stands at its place, or a device gets another device's number. */
    @Test
    fun aKeptPressSignsOutTheDeviceItWasDrawnForAfterTheListChanged() {
        // The device above it went.
        val b = Bed()
        b.three()
        val keptC = b.press(assertNotNull(b.revokeOf("name-c")))
        b.drop(b.a)
        keptC.tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        b.seen()
        assertEquals(b.c.deviceId, b.lastAsked().deviceId, "the device above went")
        assertEquals(1, b.asks.revokes.size)

        // The engine lists them in another order.
        val o = Bed()
        o.three()
        val keptA = o.press(assertNotNull(o.revokeOf("name-a")))
        o.account().devices.remove(o.a)
        o.account().devices.add(o.a)
        o.publish()
        assertEquals(listOf("name-c", "name-a"), assertNotNull(o.screen()).devices.filter { !it.current }.map { it.name }, "the bed: another order")
        keptA.tap.press(mapOf(FIELD to WRONG_WORD))
        o.seen()
        assertEquals(1, o.asks.revokes.size)
        assertSame(o.standing(o.a), o.lastAsked(), "another order")

        // A new device came first.
        val n = Bed()
        n.three()
        val keptNa = n.press(assertNotNull(n.revokeOf("name-a")))
        n.add("name-n", at = 0)
        assertEquals("name-n", assertNotNull(n.screen()).devices.first { !it.current }.name, "the bed: the new one first")
        keptNa.tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        n.seen()
        assertEquals(1, n.asks.revokes.size)
        assertEquals(n.a.deviceId, n.lastAsked().deviceId, "a new device came first")

        // Its own device went: nothing is asked.
        val g = Bed()
        g.three()
        val gone = assertNotNull(g.revokeOf("name-a"))
        val keptG = g.press(gone)
        g.drop(g.a)
        keptG.tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        g.seen()
        g.direct(numberOf(gone))
        assertEquals(0, g.asks.revokes.size, "its device went")

        // It came back: its number is never another device's.
        g.account().devices.add(g.a)
        g.publish()
        val back = assertNotNull(g.revokeOf("name-a"))
        assertNotEquals(assertNotNull(g.revokeOf("name-c")), back, "never the other device's")
        g.pressRevoke(back)
        assertEquals(g.a.deviceId, g.lastAsked().deviceId, "it came back")
        for (bed in listOf(b, o, n, g)) {
            bed.noOtherAsked()
            bed.crashes.none()
        }
    }

    /** Attack: this device signed out by a direct call, or a direct call off the card, with nothing typed or while busy. */
    @Test
    fun thisDeviceIsNeverSignedOutAndADirectCallOffTheCardAsksNothing() {
        val b = Bed()
        b.three()
        assertNull(b.revokeOf(b.here().name))
        val here = b.screens.actions.deviceNumber(b.here())
        b.direct(here)
        assertEquals(0, b.asks.revokes.size, "this device")

        val number = numberOf(assertNotNull(b.revokeOf("name-a")))
        b.direct(number, "")
        assertEquals(0, b.asks.revokes.size, "an empty password")
        b.direct(number + 1_000)
        assertEquals(0, b.asks.revokes.size, "a number never given")
        b.api.busy = true
        b.seen()
        b.direct(number)
        b.api.busy = false
        b.seen()
        assertEquals(0, b.asks.revokes.size, "the engine busy")

        // A page over Settings.
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        assertNotNull(assertNotNull(b.api.fake.fakeContent).state.exporting, "the bed: an export over the page")
        b.direct(number)
        assertEquals(0, b.asks.revokes.size, "a page over it")
        b.screens.actions.closeExport()
        b.seen()

        // Settings not drawn.
        b.back()
        b.direct(number)
        assertEquals(0, b.asks.revokes.size, "Settings not drawn")

        // The card closed.
        b.open()
        b.tap(CLOSE)
        assertNull(b.screen(), "the bed: closed")
        b.direct(number)
        assertEquals(0, b.asks.revokes.size, "the card closed")

        // Open again: a drawn number asks for that device.
        b.openCard()
        b.direct(numberOf(assertNotNull(b.revokeOf("name-a"))), WRONG_WORD)
        assertEquals(1, b.asks.revokes.size)
        assertSame(b.standing(b.a), b.lastAsked())
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a direct call signs a device out on a copy stopped at a jump, where the card is not offered. */
    @Test
    fun aDirectCallOnACopyWhereTheCardIsNotOfferedAsksNothing() {
        val b = Bed()
        b.three()
        val number = numberOf(assertNotNull(b.revokeOf("name-a")))
        assertNotNull(b.api.fake.fakeContent).stopAtJump()
        b.seen()
        assertTrue(assertNotNull(b.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: stopped")
        assertNotNull(b.screen(), "the bed: the screen still stands")
        assertTrue(b.m.settingsOnShow(), "the bed: Settings still drawn")
        assertTrue(IphoneVaultRows.shows(b.m.placeOf(b.api.snapshot), b.api.snapshot), "the bed: the vault's pages")
        assertFalse(b.card().any { it.startsWith(REVOKE) }, "the bed: no press drawn")
        b.direct(number)
        assertEquals(0, b.asks.revokes.size, "not offered")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: the field keeps its text after the work ended, or a drawing holds what was typed. */
    @Test
    fun theFieldIsEmptiedOnEveryRoadAndNoDrawingHoldsWhatWasTyped() {
        val b = Bed()
        b.three()
        fun reset(): Int = b.input().reset

        // An answer.
        var before = reset()
        b.pressRevoke(assertNotNull(b.revokeOf("name-a")), WRONG_WORD)
        var after = reset()
        assertTrue(after > before, "an answer: $before $after")

        // A fault.
        before = after
        b.asks.fault = true
        b.pressRevoke(assertNotNull(b.revokeOf("name-a")), WRONG_WORD)
        b.asks.fault = false
        after = reset()
        assertTrue(after > before, "a fault: $before $after")

        // A refusal at the press: the engine busy at the tap.
        val asked = b.asks.revokes.size
        val list = b.screens.rows
        val id = assertNotNull(b.revokeOf("name-a"))
        before = reset()
        b.api.busy = true
        b.press(id, list).tap.press(mapOf(FIELD to WRONG_WORD))
        b.api.busy = false
        b.seen()
        assertEquals(asked, b.asks.revokes.size, "the bed: nothing asked while busy")
        after = reset()
        assertTrue(after > before, "a refusal: the field is new: $before $after")
        assertNull(b.input().start, "a refusal: it starts empty")

        // A lock while it is awaited.
        val gate = CompletableDeferred<ProofResult>()
        b.asks.gate = gate
        before = reset()
        val keyBefore = b.screens.rows.screenKey
        b.pressRevoke(assertNotNull(b.revokeOf("name-a")), WRONG_WORD)
        assertTrue(b.m.devicesOpenAwaited, "the bed: awaited")
        b.lock()
        gate.complete(ProofResult.STALE)
        b.seen()
        b.unlock()
        b.asks.gate = null
        b.open()
        b.openCard()
        after = reset()
        assertNotEquals(keyBefore, b.screens.rows.screenKey, "a lock: the field is of a new list")
        assertEquals(0, after, "a lock: the field is new: $before $after")
        assertNull(b.input().start, "a lock: it starts empty")
        assertFalse(b.press(assertNotNull(b.revokeOf("name-a"))).busy, "the run ended")

        b.nothingHolds(WRONG_WORD, FakeScenes.PASSWORD)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an answer said in another place than the open's, a done that leaves the old list, or a fault that escapes. */
    @Test
    fun anAnswerIsSaidWhereTheOpensIsAndADoneRedrawsTheList() {
        val b = Bed()
        b.open()
        b.asks.openAnswer = PlainResult.UNREACHABLE
        b.tap(OPEN)
        val opened = assertNotNull(b.m.said.value, "the bed: the open's answer is said")
        b.asks.openAnswer = null
        b.three()

        b.pressRevoke(assertNotNull(b.revokeOf("name-a")), WRONG_WORD)
        val wrong = assertNotNull(b.m.said.value, "a wrong password is said")
        assertEquals(ProofResult.WRONG_PASSWORD, wrong.result)
        assertEquals(opened.place, wrong.place)
        assertEquals(opened.section, wrong.section)

        val gate = CompletableDeferred<ProofResult>()
        b.asks.gate = gate
        b.pressRevoke(assertNotNull(b.revokeOf("name-a")))
        gate.complete(ProofResult.NOT_POSSIBLE)
        b.seen()
        b.asks.gate = null
        val refused = assertNotNull(b.m.said.value)
        assertEquals(ProofResult.NOT_POSSIBLE, refused.result)
        assertEquals(opened.place, refused.place)
        assertEquals(opened.section, refused.section)

        // Done: the list is drawn as the engine now gives it.
        assertTrue(b.standing(b.a).live, "the bed: live")
        b.pressRevoke(assertNotNull(b.revokeOf("name-a")))
        assertFalse(b.standing(b.a).live, "the engine signed it out")
        val rows = b.all()
        val at = rows.indexOfFirst { it is IphoneRow.Many && it.entries.any { e -> e.title.shown().startsWith("name-a$SEP") } }
        assertTrue(at >= 0, "the bed: name-a is drawn")
        val state = assertIs<IphoneRow.Line>(rows.drop(at + 1).first { it is IphoneRow.Line }, "the device's state line, after its entry")
        assertEquals(IphonePlaceholder.DEVICE_NOT_LIVE, assertIs<IphoneText.Ph>(state.text).placeholder)

        // A fault is contained and the page still draws.
        b.asks.fault = true
        b.pressRevoke(assertNotNull(b.revokeOf("name-c")))
        b.asks.fault = false
        assertTrue(TITLE in b.card() && FIELD in b.card(), "the card still draws")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an engine screen stands over Settings, and a direct open, close or sign-out still asks the engine. */
    @Test
    fun anEngineScreenOverSettingsStopsTheOpenTheCloseAndTheSignOut() {
        val b = Bed()
        b.three()
        val number = numberOf(assertNotNull(b.revokeOf("name-a")))
        b.m.run({ contacts.openContacts() })
        b.seen()
        assertNotNull(assertNotNull(b.api.snapshot.account).contacts, "the bed: contacts over Settings")
        b.direct(number)
        assertEquals(0, b.asks.revokes.size, "no sign-out under the contacts")
        b.screens.actions.closeDevices()
        b.seen()
        assertEquals(0, b.asks.closes, "no close under the contacts")
        assertNotNull(b.screen(), "still open")

        val o = Bed()
        o.open()
        o.m.run({ contacts.openContacts() })
        o.seen()
        assertNotNull(assertNotNull(o.api.snapshot.account).contacts, "the bed: contacts over Settings")
        o.screens.actions.openDevices {}
        o.seen()
        assertEquals(0, o.asks.opens, "no open under the contacts")
        assertNull(o.screen())
        for (bed in listOf(b, o)) {
            bed.noOtherAsked()
            bed.crashes.none()
        }
    }

    /** Attack: an id outside the card, an id twice among fifty devices, or a number kept across a lock. */
    @Test
    fun everyIdIsTheCardsOnceWithFiftyDevicesAndTheNumbersGoAtALock() {
        val b = Bed()
        b.three()
        repeat(47) { b.account().addDevice("many-$it", AppPlatform.ANDROID, HowDeviceJoined.PASSWORD) }
        b.publish()
        assertEquals(50, assertNotNull(b.screen()).devices.size, "the bed: fifty")
        val card = b.card()
        assertEquals(card.size, card.toSet().size, "distinct")
        assertEquals(49, card.count { it.startsWith(REVOKE) })
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "distinct on the page")
        for (id in card) assertTrue(id.startsWith(ROOT), id)
        for (d in assertNotNull(b.screen()).devices) for (id in card) {
            assertFalse(d.deviceId in id || d.clientVersion in id, "$id holds a device's value")
        }
        val emptyRows = IphoneDevicesRows.card(IphoneForm(b.m, null, {}, {}), DevicesScreen(emptyList(), false, false), false, false, false, b.screens.actions)
        assertEquals(listOf(TITLE, REVOKE_LINE, FIELD) + SETTING + listOf(ADD, CLOSE), emptyRows.map { it.id })

        // A lock lets the numbers go.
        val old = numberOf(assertNotNull(b.revokeOf("name-a")))
        b.lock()
        b.unlock()
        b.open()
        b.openCard()
        b.direct(old)
        assertEquals(0, b.asks.revokes.size, "an old number after a lock")
        val now = numberOf(assertNotNull(b.revokeOf("name-a")))
        assertNotEquals(old, now, "a new number")
        b.direct(now)
        assertEquals(1, b.asks.revokes.size)
        b.noOtherAsked()
        b.crashes.none()
    }
}
