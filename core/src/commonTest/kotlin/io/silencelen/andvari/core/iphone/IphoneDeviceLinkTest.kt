package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkHostEnd
import io.silencelen.andvari.core.app.DeviceRow
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.DigitsResult
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.HowDeviceJoined
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAccount
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeHostStep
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

/** Settings' card Your devices: Add a device, and the page of the device link it starts. */
class IphoneDeviceLinkTest {
    /** The engine's devices, counting every ask and able to hold or answer the start and the cancel. */
    private class Counted(val inner: DevicesApi, val fake: FakeAppApi) : DevicesApi by inner {
        var starts = 0
        var revokes = 0
        var links = 0
        var lefts = 0
        var steps = 0
        var cancels = 0
        var dismisses = 0
        val shownAsked = ArrayList<Boolean>()
        var startGate: CompletableDeferred<PlainResult>? = null
        var cancelAnswer: PlainResult? = null
        var showFault = false

        override suspend fun revokeDevice(device: DeviceRow, password: String): ProofResult {
            revokes++
            return inner.revokeDevice(device, password)
        }

        override suspend fun setRequireLink(enabled: Boolean, password: String): ProofResult {
            links++
            return inner.setRequireLink(enabled, password)
        }

        override suspend fun startDeviceLink(): PlainResult {
            starts++
            startGate?.let { return it.await() }
            return inner.startDeviceLink()
        }

        override fun deviceLinkToShow(screen: DeviceLinkHost.Shown): String? {
            shownAsked += screen === fake.snapshot.account?.deviceLink
            if (showFault) throw IllegalStateException("the engine call failed")
            return inner.deviceLinkToShow(screen)
        }

        override fun deviceLinkTimeLeftMs(): Long {
            lefts++
            return inner.deviceLinkTimeLeftMs()
        }

        override suspend fun submitDeviceDigits(screen: DeviceLinkHost.TypeDigits, digits: String): DigitsResult {
            steps++
            return inner.submitDeviceDigits(screen, digits)
        }

        override suspend fun approveWithPassword(screen: DeviceLinkHost.Approvable, password: String): ProofResult {
            steps++
            return inner.approveWithPassword(screen, password)
        }

        override suspend fun approveWithBiometrics(screen: DeviceLinkHost.Approvable, reason: String?): ProofResult {
            steps++
            return inner.approveWithBiometrics(screen, reason)
        }

        override suspend fun cancelDeviceLink(): PlainResult {
            cancels++
            val answer = cancelAnswer ?: return inner.cancelDeviceLink()
            // A stale answer: the link ended meanwhile, as the engine's would have.
            if (answer == PlainResult.STALE) fake.session?.hostLink?.end(DeviceLinkHostEnd.CANCELLED)
            fake.publish()
            return answer
        }

        override fun dismissDeviceLink() {
            dismisses++
            inner.dismissDeviceLink()
        }
    }

    /** The fake, whose snapshot can say busy. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        val counted = Counted(fake.devices, fake)
        override val devices: DevicesApi get() = counted
        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        var clock = 1_000L
        val m = model(api, crashes, { clock })
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted
        val drawings = ArrayList<List<IphoneRow>>()

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> =
            ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }.also { drawings += it }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(): List<String> = ids().filter { it.startsWith(CARD) }
        fun page(): List<String> = ids().filter { it.startsWith(PAGE) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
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
            if (api.snapshot.account?.devices == null) tap(OPEN)
            assertNotNull(api.snapshot.account?.devices, "the bed: the card is open")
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

        /** Settings drawn, the card open, and the account's devices this one and one other. */
        fun two() {
            val list = account().devices
            list.removeAll { it.deviceId != api.fake.deviceId }
            account().addDevice("name-a", AppPlatform.IOS, HowDeviceJoined.REGISTERED)
            if (!m.settingsOnShow()) open()
            openCard()
            publish()
        }

        /** A link started by the card's press: its page is drawn. */
        fun start() {
            if (!m.settingsOnShow()) open()
            openCard()
            tap(ADD)
            assertIs<DeviceLinkHost.Shown>(host(), "the bed: a link stands")
        }

        fun host(): DeviceLinkHost? = api.snapshot.account?.deviceLink
        fun hostLink(): FakeHostLink = assertNotNull(api.fake.session?.hostLink, "the bed: the engine's link")
        fun step(change: (FakeHostLink) -> Unit) {
            change(hostLink())
            publish()
        }

        fun to(step: FakeHostStep) = step { it.step = step }
        fun number(): Long = assertNotNull(m.deviceLinkNumberNow, "the bed: the link's number")
        fun tick() {
            m.tick()
            seen()
        }

        fun ph(id: String): IphoneText.Ph = assertIs<IphoneText.Ph>(line(id).text, id)
        fun picture(): IphoneRow.Picture = assertIs<IphoneRow.Picture>(all().single { it.id == PICTURE }, PICTURE)

        /** Neither the link's digits or approval nor the card's sign-out or setting reached the engine. */
        fun noStepAsked() {
            assertEquals(0, asks.steps, "no digits and no approval")
            assertEquals(0, asks.revokes, "no sign-out")
            assertEquals(0, asks.links, "no setting")
        }

        /** No drawing this bed read holds [held] in an id or a text, from the drawing [from] on. */
        fun nothingHolds(held: String, from: Int = 0) {
            assertTrue(drawings.size < 100_000, "bounded")
            for (rows in drawings.drop(from)) for (r in rows) {
                assertFalse(held in r.id, "${r.id} holds it")
                val shown = textOf(r)?.shown() ?: continue
                assertFalse(held in shown, "${r.id} draws it")
            }
        }
    }

    private companion object {
        const val CARD = "vault.settings.devices."
        const val PAGE = "vault.deviceLink."
        const val SETTINGS = "vault.settings"
        const val OPEN = "vault.settings.devices.open"
        const val CLOSE = "vault.settings.devices.close"
        const val FIELD = "vault.settings.devices.password"
        const val REVOKE = "vault.settings.devices.revoke."
        const val LINK_ON = "vault.settings.devices.requireLink.on"
        const val LINK_OFF = "vault.settings.devices.requireLink.off"
        const val ADD = "vault.settings.devices.add"
        const val BACK = "vault.deviceLink.back"
        const val TITLE = "vault.deviceLink.title"
        const val TIME = "vault.deviceLink.timeLeft"
        const val LINE = "vault.deviceLink.line"
        const val PICTURE = "vault.deviceLink.picture"
        const val AS_TEXT = "vault.deviceLink.asText"
        const val LINK = "vault.deviceLink.link"
        const val COPY = "vault.deviceLink.copy"
        const val CLAIMED = "vault.deviceLink.claimed"
        const val DONE = "vault.deviceLink.done"
        const val ENDED = "vault.deviceLink.ended."
        const val DISMISS = "vault.deviceLink.dismiss"
        const val SAID = "vault.deviceLink.said"
        const val CANCEL = "vault.deviceLink.cancel"
        const val WRONG_WORD = "amber-orchard-47"

        val RUNNING = listOf(FakeHostStep.SHOWN, FakeHostStep.CLAIMED, FakeHostStep.TYPE_DIGITS, FakeHostStep.APPROVABLE)

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            is IphoneRow.Back -> r.label
            else -> null
        }
    }

    /** Attack: the press out of place, sending a field, asked twice, asked off the card or over a link, or an answer left unsaid. */
    @Test
    fun addADeviceStandsBeforeCloseAndAsksOnceOnlyWhereEverythingHolds() {
        val b = Bed()
        b.two()
        val card = b.card()
        assertEquals(listOf(ADD, CLOSE), card.takeLast(2), "after the setting, before Close: $card")
        assertTrue(card.indexOf(LINK_OFF) < card.indexOf(ADD), "after the setting's presses: $card")
        val add = b.press(ADD)
        assertEquals(IphonePlaceholder.DEVICE_ADD, assertIs<IphoneText.Ph>(add.label).placeholder)
        assertEquals(IphonePressStyle.SECOND, add.style)
        assertEquals(emptyList(), add.sends, "it sends no field")
        assertTrue(add.enabled, "free: enabled")
        assertFalse(b.press(ADD, b.busyList()).enabled, "busy: not enabled")

        // Awaited: nothing else of the card asks, and the field stays as it is.
        val gate = CompletableDeferred<PlainResult>()
        b.asks.startGate = gate
        val reset = b.input().reset
        val list = b.screens.rows
        val kept = b.press(ADD, list)
        val revoke = b.card().first { it.startsWith(REVOKE) }
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.asks.starts, "asked once")
        assertTrue(b.m.devicesOpenAwaited, "under the card's one mark")
        assertEquals(reset, b.input().reset, "the field is left as it is")
        assertFalse(b.press(ADD).enabled, "awaited: not enabled")
        kept.tap.press(emptyMap())
        b.press(ADD).tap.press(emptyMap())
        b.press(revoke).tap.press(mapOf(FIELD to WRONG_WORD))
        for (id in listOf(LINK_ON, LINK_OFF)) b.press(id).tap.press(mapOf(FIELD to WRONG_WORD))
        b.screens.actions.startDeviceLink {}
        b.seen()
        assertEquals(1, b.asks.starts, "nothing asked while awaited")
        b.noStepAsked()

        // An answer that is not done is said where the card's answers are.
        gate.complete(PlainResult.UNREACHABLE)
        b.seen()
        assertFalse(b.m.devicesOpenAwaited, "the mark went")
        val said = assertNotNull(b.m.saidOn(b.api.snapshot), "said")
        assertEquals(PlainResult.UNREACHABLE, said.result)
        assertNull(said.section, "where the card's other answers are")
        assertNull(b.host(), "no link")
        b.asks.startGate = null

        // A direct call asks nothing where any look fails.
        fun direct(what: String) {
            val before = b.asks.starts
            b.screens.actions.startDeviceLink {}
            b.seen()
            assertEquals(before, b.asks.starts, what)
        }
        b.tap(CLOSE)
        direct("the card closed")
        b.openCard()
        assertIs<IphoneRow.Back>(b.all().single { it.id == "$SETTINGS.back" }).tap.press(emptyMap())
        b.seen()
        direct("Settings not drawn")
        b.open()
        b.openCard()
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        direct("a page over it")
        b.screens.actions.closeExport()
        b.seen()
        assertNotNull(b.api.fake.session).contactsOpen = true
        b.publish()
        direct("an engine screen over it")
        assertNotNull(b.api.fake.session).contactsOpen = false
        b.publish()
        b.api.busy = true
        direct("the engine busy")
        b.api.busy = false
        b.seen()

        // A link standing already: no second link.
        b.tap(ADD)
        assertEquals(2, b.asks.starts, "the bed: the press asked")
        assertNotNull(b.host(), "the bed: a link stands")
        direct("a link stands")
        b.noStepAsked()
        b.crashes.none()
    }

    /** Attack: the vault's pages drawn under a link, the link's page drawn beside another reason, or a kept Settings press acting. */
    @Test
    fun theDispatcherDrawsTheLinksPageOnlyWhenTheLinkIsTheOnlyReason() {
        val b = Bed()
        b.two()
        val settings = b.screens.rows
        val kept = b.all(settings).filterIsInstance<IphoneRow.Press>()
        assertTrue(kept.any { it.id == ADD } && kept.any { it.id.startsWith(REVOKE) } && kept.any { !it.id.startsWith(CARD) }, "the bed: presses of the card and of another card")
        b.tap(ADD)
        val ids = b.ids()
        assertTrue(ids.isNotEmpty() && ids.all { it.startsWith(PAGE) }, "the link's page alone: $ids")
        assertTrue(IphoneDeviceLinkRows.shows(b.m.placeOf(b.api.snapshot), b.api.snapshot))
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(b.api.snapshot), b.api.snapshot), "the vault's guard still refuses")

        // A kept press of Settings asks nothing while the link stands.
        val starts = b.asks.starts
        for (p in kept) p.tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        b.seen()
        assertEquals(starts, b.asks.starts, "no second link")
        assertNotNull(b.api.snapshot.account?.devices, "the card stays open")
        assertNull(b.api.snapshot.account?.twoStep, "no other card opened")
        assertNull(b.api.snapshot.account?.deletion, "no other card opened")
        b.noStepAsked()

        // A second reason beside the link: what was drawn before.
        val session = assertNotNull(b.api.fake.session)
        session.contactsOpen = true
        b.publish()
        assertEquals(listOf("notDrawn.none"), b.ids(), "beside the contacts")
        assertFalse(IphoneDeviceLinkRows.shows(b.m.placeOf(b.api.snapshot), b.api.snapshot))
        session.contactsOpen = false
        session.recoveryOpen = true
        b.publish()
        assertTrue(b.ids().isNotEmpty() && b.ids().all { it.startsWith(PAGE) }, "beside the recovery screen, which a card of Settings draws: the link's page")
        assertTrue(IphoneDeviceLinkRows.shows(b.m.placeOf(b.api.snapshot), b.api.snapshot))
        session.recoveryOpen = false
        b.publish()
        assertTrue(b.ids().all { it.startsWith(PAGE) }, "the link's page again")

        // With no link, the page's own guard is the vault's.
        val c = Bed()
        c.two()
        val s = c.api.snapshot
        assertEquals(IphoneVaultRows.shows(c.m.placeOf(s), s), IphoneDeviceLinkRows.alone(c.m.placeOf(s), s))
        assertFalse(IphoneDeviceLinkRows.shows(c.m.placeOf(s), s))
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: rows out of Android's order, Copy giving another text, the link asked with another object, or kept anywhere. */
    @Test
    fun shownDrawsAndroidsRowsAndCopyGivesTheStandingLinkOnly() {
        val b = Bed()
        b.start()
        val payload = b.hostLink().payload
        assertEquals(listOf(BACK, TITLE, TIME, LINE, PICTURE, AS_TEXT, LINK, COPY, CANCEL), b.page())
        assertIs<IphoneRow.Back>(b.all().single { it.id == BACK })
        assertEquals(IphonePlaceholder.DEVICE_ADD, assertIs<IphoneText.Ph>(assertIs<IphoneRow.Title>(b.all().single { it.id == TITLE }).text).placeholder)
        val host = assertIs<DeviceLinkHost.Shown>(b.host())
        assertEquals(IphoneSentences.line(host.line).shown(), b.line(LINE).text.shown())
        assertEquals(IphonePlaceholder.DEVICE_LINK_QR, assertIs<IphoneText.Ph>(assertNotNull(b.picture().label)).placeholder)
        assertEquals(IphonePlaceholder.DEVICE_LINK_AS_TEXT, b.ph(AS_TEXT).placeholder)
        assertEquals(payload, b.line(LINK).text.shown())
        assertEquals(IphoneLineLook.MONO, b.line(LINK).look)
        val copy = b.press(COPY)
        assertEquals(IphonePlaceholder.DEVICE_LINK_COPY, assertIs<IphoneText.Ph>(copy.label).placeholder)
        assertTrue(copy.givesClip, "a clip press")
        val clip = assertNotNull(copy.tap.clip(), "Copy gives a clip")
        assertEquals(payload, clip.text, "exactly the link")
        assertTrue(clip.goneAfterMs in 1..b.m.clipboardClearMs(), "a time after which it is cleared: ${clip.goneAfterMs}")
        assertTrue(b.asks.shownAsked.isNotEmpty() && b.asks.shownAsked.all { it }, "only the standing object")

        // Read at each build, never kept between two.
        val asked = b.asks.shownAsked.size
        b.all()
        assertEquals(asked + 1, b.asks.shownAsked.size, "read again at the next build")

        // Moved on: a kept Copy gives nothing, and nothing holds the link.
        val from = b.drawings.size
        b.to(FakeHostStep.CLAIMED)
        assertNull(copy.tap.clip(), "a kept Copy gives nothing")
        assertFalse(LINK in b.page(), "no row of the link")
        b.all()
        b.nothingHolds(payload, from)
        assertFalse(payload in b.screens.rows.screenKey, "the key does not hold it")
        assertTrue(b.m.said.value?.let { payload !in it.toString() } ?: true, "no said line holds it")
        assertTrue(b.m.wentWrong.value?.let { payload !in it.toString() } ?: true, "no fault holds it")
        b.noStepAsked()
        b.crashes.none()
    }

    /** Attack: seconds rounded down, the one-second line missing, a beat that changes more, or a beat off the page. */
    @Test
    fun theTimeLeftIsWholeSecondsRoundedUpAndMovesByTheBeatOnlyOnARunningPage() {
        val b = Bed()
        b.two()
        b.clock = 5_000
        val idle = b.m.deviceLinkBeat.value
        b.tick()
        assertEquals(idle, b.m.deviceLinkBeat.value, "no beat while the page is not drawn")
        b.start()
        for (step in RUNNING) {
            b.to(step)
            assertTrue(TIME in b.page(), "$step: the time line")
            assertEquals(TIME, b.page()[2], "$step: after the title")
            val cases = listOf(1L to null, 1000L to null, 1001L to "2", 59_001L to "60")
            for ((ms, many) in cases) {
                b.step { it.expiresAtMs = b.api.fake.script.nowMs + ms }
                val t = b.ph(TIME)
                if (many == null) {
                    assertEquals(IphonePlaceholder.DEVICE_LINK_TIME_LEFT_ONE, t.placeholder, "$step $ms")
                } else {
                    assertEquals(IphonePlaceholder.DEVICE_LINK_TIME_LEFT, t.placeholder, "$step $ms")
                    assertEquals(listOf(many), t.args, "$step $ms")
                }
            }
        }

        // The beat: once a second, the line moves and nothing else does.
        b.to(FakeHostStep.SHOWN)
        b.step { it.expiresAtMs = b.api.fake.script.nowMs + 10_000 }
        b.tick()
        val beat = b.m.deviceLinkBeat.value
        assertEquals(listOf("10"), b.ph(TIME).args)
        val snapshot = b.api.snapshot
        b.api.fake.nowMs += 1_000
        b.clock += 1_000
        b.m.tick()
        assertSame(snapshot, b.api.snapshot, "the bed: no other change")
        assertNotEquals(beat, b.m.deviceLinkBeat.value, "the beat moved")
        assertEquals(listOf("9"), b.ph(TIME).args, "the line moved")

        // No beat on Approved, on Ended, or after a lock.
        for (step in listOf(FakeHostStep.APPROVED, FakeHostStep.ENDED)) {
            b.to(step)
            val now = b.m.deviceLinkBeat.value
            b.clock += 1_000
            b.tick()
            assertEquals(now, b.m.deviceLinkBeat.value, "$step: no beat")
            assertFalse(TIME in b.page(), "$step: no time line")
        }
        b.to(FakeHostStep.SHOWN)
        b.lock()
        val locked = b.m.deviceLinkBeat.value
        b.clock += 1_000
        b.tick()
        assertEquals(locked, b.m.deviceLinkBeat.value, "after a lock: no beat")
        b.crashes.none()
    }

    /** Attack: Cancel asked twice or on an ended link, an answer left unsaid, the way back keeping or dropping wrongly, or a kept press acting in a newer link. */
    @Test
    fun cancelAndTheWayBackAskOnceAndKeptPressesOfAnEarlierLinkAskNothing() {
        for (step in RUNNING) {
            val b = Bed()
            b.start()
            b.to(step)
            val cancel = b.press(CANCEL)
            assertEquals(IphoneSentences.key(CopyKey.CANCEL).shown(), cancel.label.shown())
            assertTrue(cancel.enabled, "$step: free")
            assertEquals(b.page().last(), CANCEL, "$step: last")
            b.api.busy = true
            val busy = b.api.snapshot
            b.api.busy = false
            val busyPage = IphoneDeviceLinkRows.page(IphoneForm(b.m, null, {}, {}), b.m, "case", { busy }, b.screens.actions) { it }
            assertFalse(b.press(CANCEL, busyPage).enabled, "$step: busy")
            b.asks.cancelAnswer = PlainResult.UNREACHABLE
            cancel.tap.press(emptyMap())
            b.seen()
            assertEquals(1, b.asks.cancels, "$step: once")
            val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.DEVICE_LINK), "$step: said under the link")
            assertEquals(PlainResult.UNREACHABLE, said.result)
            assertTrue(SAID in b.page(), "$step: said on the page")
            assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
            val next = when (step) {
                FakeHostStep.TYPE_DIGITS -> "vault.deviceLink.verify.${b.number()}"
                FakeHostStep.APPROVABLE -> "vault.deviceLink.approve.${b.number()}"
                else -> CANCEL
            }
            assertEquals(b.page().indexOf(next) - 1, b.page().indexOf(SAID), "$step: before Cancel")

            // The way back: any other answer is said and the link is kept.
            assertIs<IphoneRow.Back>(b.all().single { it.id == BACK }).tap.press(emptyMap())
            b.seen()
            assertEquals(2, b.asks.cancels, "$step: the way back cancels")
            assertNotNull(b.host(), "$step: kept")
            assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.DEVICE_LINK), "$step: said")

            // Done and stale: cancelled, then closed.
            for (answer in listOf(null, PlainResult.STALE)) {
                val c = Bed()
                c.start()
                c.to(step)
                c.asks.cancelAnswer = answer
                assertIs<IphoneRow.Back>(c.all().single { it.id == BACK }).tap.press(emptyMap())
                c.seen()
                assertEquals(1, c.asks.cancels, "$step $answer: cancelled")
                assertNull(c.host(), "$step $answer: closed")
                c.crashes.none()
            }
            b.noStepAsked()
            b.crashes.none()
        }

        // Approved and Ended: the way back closes, asking no cancel.
        for (step in listOf(FakeHostStep.APPROVED, FakeHostStep.ENDED)) {
            val b = Bed()
            b.start()
            b.to(step)
            assertFalse(CANCEL in b.page(), "$step: no Cancel")
            assertIs<IphoneRow.Back>(b.all().single { it.id == BACK }).tap.press(emptyMap())
            b.seen()
            assertEquals(0, b.asks.cancels, "$step: nothing to cancel")
            assertNull(b.host(), "$step: closed")
            b.crashes.none()
        }

        // Presses kept from an earlier link ask nothing in a newer one.
        val b = Bed()
        b.start()
        val first = b.number()
        val keptCancel = b.press(CANCEL)
        val keptCopy = b.press(COPY)
        b.to(FakeHostStep.APPROVED)
        val keptDone = b.press(DONE)
        b.tap(DONE)
        assertNull(b.host(), "the bed: closed")
        assertEquals(1, b.asks.dismisses)
        b.start()
        assertNotEquals(first, b.number(), "a new number")
        keptCancel.tap.press(emptyMap())
        b.seen()
        assertNull(keptCopy.tap.clip(), "a kept Copy gives nothing")
        b.screens.actions.cancelDeviceLink(first) {}
        b.seen()
        assertEquals(0, b.asks.cancels, "no kept Cancel and no call of an earlier number")
        b.to(FakeHostStep.APPROVED)
        keptDone.tap.press(emptyMap())
        b.screens.actions.dismissDeviceLink(first)
        b.seen()
        assertEquals(1, b.asks.dismisses, "no kept Done")
        assertNotNull(b.host(), "the newer link stands")
        b.noStepAsked()
        b.crashes.none()
    }

    /** Attack: a way back or a Dismiss kept from an earlier link cancelling or closing a newer one. */
    @Test
    fun aKeptWayBackAndDismissOfAnEarlierLinkAskNothingInANewerOne() {
        val b = Bed()
        b.start()
        val first = b.number()
        val keptBack = assertIs<IphoneRow.Back>(b.all().single { it.id == BACK })
        b.step { it.end(DeviceLinkHostEnd.EXPIRED) }
        val keptDismiss = b.press(DISMISS)
        b.tap(DISMISS)
        assertNull(b.host(), "the bed: closed")
        assertEquals(1, b.asks.dismisses)
        b.start()
        assertNotEquals(first, b.number(), "a new number")
        keptBack.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.asks.cancels, "a kept way back cancels nothing")
        assertIs<DeviceLinkHost.Shown>(b.host(), "the newer link stands")
        b.step { it.end(DeviceLinkHostEnd.EXPIRED) }
        keptDismiss.tap.press(emptyMap())
        b.screens.actions.dismissDeviceLink(first)
        b.seen()
        assertEquals(1, b.asks.dismisses, "a kept Dismiss closes nothing")
        assertNotNull(b.host(), "the newer link stands")
        b.noStepAsked()
        b.crashes.none()
    }

    /** Attack: the vault's guard and the link page's guard drifting apart in any scene, or the link not the only reason. */
    @Test
    fun inEverySceneWithNoLinkTheTwoGuardsAgreeAndALinkIsTheOnlyReason() {
        var checked = 0
        for (scene in FakeScene.entries) {
            assertTrue(checked < 10_000, "bounded")
            val api = fake(scene)
            val m = model(api)
            val s = api.snapshot
            if (s.account?.deviceLink != null) continue
            val place = m.placeOf(s)
            assertEquals(IphoneVaultRows.shows(place, s), IphoneDeviceLinkRows.alone(place, s), "$scene")
            assertFalse(IphoneDeviceLinkRows.shows(place, s), "$scene")
            checked++
        }
        assertTrue(checked > 0, "the bed: scenes with no link")
        val b = Bed()
        b.start()
        val s = b.api.snapshot
        val place = b.m.placeOf(s)
        assertTrue(IphoneDeviceLinkRows.alone(place, s), "the link is the only reason")
        assertTrue(IphoneDeviceLinkRows.shows(place, s))
        assertFalse(IphoneVaultRows.shows(place, s))
        b.crashes.none()
    }

    /** Attack: a hostile name or platform breaking its line or reaching an id, or any road of this page typing digits or approving. */
    @Test
    fun claimedStaysTextAndNoRoadOfThisPageTypesDigitsOrApproves() {
        val b = Bed()
        b.start()
        val calm = run {
            b.step { it.step = FakeHostStep.CLAIMED; it.name = "name-z"; it.platform = AppPlatform.ANDROID }
            b.page()
        }
        val c = b.ph(CLAIMED)
        assertEquals(IphonePlaceholder.DEVICE_LINK_CLAIMED, c.placeholder)
        assertEquals(listOf("name-z", ItemText.label("android")), c.args)
        assertEquals(listOf(BACK, TITLE, TIME, CLAIMED, CANCEL), calm)
        val hostile = listOf(
            "name-x" + Char(0x0A) + "second line",
            "name-y" + Char(0x202E) + "turned",
            CANCEL,
            "long-" + "x".repeat(5_000),
        )
        for (name in hostile) {
            b.step { it.name = name; it.platform = AppPlatform.WEB }
            assertEquals(calm, b.page(), "the ids do not move")
            val t = b.ph(CLAIMED)
            assertEquals(listOf(ItemText.label(name), ItemText.label("web")), t.args)
            val shown = t.args.first()
            assertFalse(Char(0x0A) in shown || Char(0x202E) in shown, "one plain line")
            assertTrue(shown.length < 1_000, "cut")
            for (id in b.ids()) assertFalse(id.contains("name-") || id.contains("long-") || id.contains("turned"), "$id holds a value")
        }

        // On approval only the master password field, its press, the fingerprint press and Cancel; once approved only Done.
        b.api.fake.script.quickUnlock = true
        b.publish()
        for (step in listOf(FakeHostStep.APPROVABLE, FakeHostStep.APPROVED)) {
            b.to(step)
            val rows = b.all()
            val approve = "vault.deviceLink.approve.${b.number()}"
            val fields = rows.filterIsInstance<IphoneRow.Input>().map { it.id }
            assertEquals(if (step == FakeHostStep.APPROVED) emptyList() else listOf("vault.deviceLink.password"), fields, "$step: fields")
            val presses = rows.filterIsInstance<IphoneRow.Press>().map { it.id }.filter { it.startsWith(PAGE) }
            val bio = listOfNotNull("vault.deviceLink.approveBiometric.${b.number()}".takeIf { (b.host() as? DeviceLinkHost.Approvable)?.biometricsOffered == true })
            if (step == FakeHostStep.APPROVABLE) assertEquals(1, bio.size, "the bed: the fingerprint press is offered")
            assertEquals(if (step == FakeHostStep.APPROVED) listOf(DONE) else listOf(approve) + bio + CANCEL, presses, "$step")
            // The answer said by an earlier step's Cancel may stand; it is no press and no field.
            val page = b.page().filter { it != SAID }
            if (step == FakeHostStep.APPROVED) {
                assertEquals(listOf(BACK, TITLE, "vault.deviceLink.approved.line", "vault.deviceLink.approved.next", DONE), page)
                assertEquals(IphonePlaceholder.DONE, assertIs<IphoneText.Ph>(b.press(DONE).label).placeholder)
            } else {
                assertEquals(listOf(BACK, TITLE, TIME, "vault.deviceLink.approve.line", "vault.deviceLink.password", approve) + bio + CANCEL, page)
            }
            // Every road of that page, kept, and every direct road, fresh, once the link is claimed again: each press, the
            // fingerprint press too, with the master password in the page's own field.
            val number = b.number()
            b.to(FakeHostStep.CLAIMED)
            assertEquals(number, b.number(), "the bed: the same link")
            b.asks.cancelAnswer = PlainResult.UNREACHABLE
            for (p in rows.filterIsInstance<IphoneRow.Press>()) p.tap.press(mapOf("vault.deviceLink.password" to FakeScenes.PASSWORD))
            b.screens.actions.approveDeviceLink(number, FakeScenes.PASSWORD) {}
            b.screens.actions.approveDeviceLinkWithBiometrics(number) {}
            b.screens.actions.startDeviceLink {}
            b.screens.actions.cancelDeviceLink(number) {}
            b.seen()
            assertEquals(0, b.asks.steps, "$step: nothing typed or approved")
            b.asks.cancelAnswer = null
        }
        b.noStepAsked()
        b.crashes.none()
    }

    /** Attack: an item opened by a direct call while a link stands must not wait behind the link and appear after Dismiss. */
    @Test
    fun anItemOpenedByADirectCallUnderALinkShowsNothingAfterDismiss() {
        val b = Bed()
        val content = assertNotNull(b.api.fake.fakeContent, "the bed: the vault is open")
        val id = content.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "sample-word-1", "https://bank.example")
        b.publish()
        b.start()
        b.screens.actions.openItem(id)
        b.seen()
        assertNull(b.m.itemOnShow.value, "no item to show under a link")
        b.step { it.end(DeviceLinkHostEnd.EXPIRED) }
        b.tap(DISMISS)
        assertNull(b.host(), "closed")
        assertNull(b.m.itemOnShow.value, "no item after Dismiss")
        assertTrue(b.ids().none { it.startsWith("vault.item.") }, "the list is drawn, not an item's page")
        b.crashes.none()
    }

    /** Attack: an end drawn with other lines, an id outside the page's or twice, a call of the actions without its row, or the link kept past a lock. */
    @Test
    fun endedDrawsAndroidsLinesAndALockLetsTheLinkGo() {
        val retry = { b: Bed -> b.api.retryAfterSeconds() }
        val ends = listOf(
            Triple(DeviceLinkHostEnd.CANCELLED, null, { _: Bed -> listOf(IphoneSentences.key(CopyKey.DEVICE_LINK_CANCELLED)) }),
            Triple(DeviceLinkHostEnd.CODE_MISMATCH, null, { _: Bed -> listOf(IphoneSentences.key(CopyKey.DEVICE_LINK_CANCELLED), IphoneText.ph(IphonePlaceholder.DEVICE_LINK_DIGITS_DIFFERED)) }),
            Triple(DeviceLinkHostEnd.EXPIRED, null, { _: Bed -> listOf(IphoneText.ph(IphonePlaceholder.DEVICE_LINK_EXPIRED)) }),
            Triple(DeviceLinkHostEnd.DID_NOT_CHECK_OUT, null, { _: Bed -> listOf(IphoneText.ph(IphonePlaceholder.DEVICE_LINK_DID_NOT_CHECK_OUT)) }),
            Triple(DeviceLinkHostEnd.CLAIM_BEFORE_UPDATE, null, { _: Bed -> listOf(IphoneText.ph(IphonePlaceholder.DEVICE_LINK_CLAIM_BEFORE_UPDATE)) }),
            Triple(DeviceLinkHostEnd.DID_NOT_CHECK_OUT, CopyKey.DEVICE_LINK_HOST_TOO_MANY, { b: Bed ->
                listOf(assertNotNull(IphoneOutcomeWords.tooManyLine(CopyKey.DEVICE_LINK_HOST_TOO_MANY, true, retry(b))))
            }),
        )
        assertTrue(ends.size < 10, "bounded")
        for ((outcome, line, want) in ends) {
            val b = Bed()
            b.start()
            b.step { it.end(outcome, line) }
            val lines = want(b)
            assertEquals(listOf(BACK, TITLE) + lines.indices.map { "$ENDED$it" } + DISMISS, b.page(), "$outcome $line")
            lines.forEachIndexed { i, t -> assertEquals(t.shown(), b.line("$ENDED$i").text.shown(), "$outcome $line $i") }
            assertEquals(IphonePlaceholder.DISMISS, assertIs<IphoneText.Ph>(b.press(DISMISS).label).placeholder)
            b.tap(DISMISS)
            assertEquals(1, b.asks.dismisses, "$outcome: asked")
            assertNull(b.host(), "$outcome: closed")
            assertEquals(0, b.asks.cancels)
            b.crashes.none()
        }

        // Every id this piece draws is its own, once in each list.
        val b = Bed()
        b.two()
        val before = b.ids().toSet()
        val from = b.drawings.size
        b.start()
        assertTrue(b.drawings.size < 1_000, "bounded")
        val steps = RUNNING + FakeHostStep.APPROVED
        for (step in steps) {
            b.to(step)
            val ids = b.ids()
            assertEquals(ids.size, ids.toSet().size, "$step: once: $ids")
        }
        b.step { it.end(DeviceLinkHostEnd.CODE_MISMATCH) }
        val ended = b.ids()
        assertEquals(ended.size, ended.toSet().size, "once: $ended")
        for (rows in b.drawings.drop(from)) for (r in rows) {
            if (r.id in before || r.id.startsWith("frame.")) continue
            assertTrue(r.id.startsWith(PAGE) || r.id.startsWith(CARD), "${r.id}: its own")
        }

        // A lock ends the link, and the next link gets a new key.
        val c = Bed()
        c.start()
        val key = c.screens.rows.screenKey
        val number = c.number()
        c.lock()
        assertNull(c.m.deviceLinkNumberNow, "the number went")
        assertEquals(0L, c.m.deviceLinkBeat.value, "the beat went")
        c.unlock()
        // The engine ends the link at a lock; where its fake keeps one, the model still keeps nothing of the earlier.
        if (c.host() == null) c.start()
        assertTrue(c.ids().all { it.startsWith(PAGE) }, "the bed: a link's page")
        assertNotEquals(key, c.screens.rows.screenKey, "a new key")
        assertNotEquals(number, c.number(), "a new number")
        c.noStepAsked()
        c.crashes.none()
        b.crashes.none()
    }

    /** Attack: the picture out of its place, another text than the link the page shows, or bytes kept from an earlier read. */
    @Test
    fun thePictureStandsBeforeTheLinkAsTextAndAnswersTheShownLinksBytesAtEachRead() {
        val b = Bed()
        b.start()
        val page = b.page()
        assertEquals(page.indexOf(AS_TEXT) - 1, page.indexOf(PICTURE), "just before the as-text line: $page")
        assertTrue(page.none { it.endsWith(".notDrawn") }, "no not-drawn line: $page")
        val picture = b.picture()
        val shown = b.line(LINK).text.shown()
        val bytes = assertNotNull(picture.read(), "bytes to draw")
        assertTrue(bytes.contentEquals(shown.encodeToByteArray()), "exactly the link the text line shows")
        assertTrue(bytes.contentEquals(b.hostLink().payload.encodeToByteArray()), "the engine's link")
        val asked = b.asks.shownAsked.size
        assertNotNull(picture.read())
        assertEquals(asked + 1, b.asks.shownAsked.size, "asked of the engine at the read")
        assertTrue(b.asks.shownAsked.all { it }, "only the standing object")
        b.noStepAsked()
        b.crashes.none()
    }

    /** Attack: a picture kept from a link answers it once that link moved on, ended, went, gave way to another or was locked. */
    @Test
    fun aKeptPictureAnswersNothingOnceItsLinkIsNoLongerTheOneShown() {
        val roads = listOf("moved on", "confirmed", "ran out", "cancelled", "a new link", "a lock", "a fault")
        assertTrue(roads.size < 20, "bounded")
        for (road in roads) {
            val b = Bed()
            b.start()
            val kept = b.picture()
            assertNotNull(kept.read(), "$road: the bed: bytes to draw")
            when (road) {
                "moved on" -> b.to(FakeHostStep.TYPE_DIGITS)
                "confirmed" -> b.to(FakeHostStep.APPROVED)
                "ran out" -> b.step { it.end(DeviceLinkHostEnd.EXPIRED) }
                "cancelled" -> {
                    b.tap(CANCEL)
                    assertEquals(1, b.asks.cancels, "the bed: cancelled")
                    assertFalse(b.host() is DeviceLinkHost.Shown, "the bed: the link is no longer shown")
                }
                "a new link" -> {
                    val first = b.number()
                    b.to(FakeHostStep.APPROVED)
                    b.tap(DONE)
                    b.start()
                    assertNotEquals(first, b.number(), "the bed: a new number")
                    assertNotNull(b.picture().read(), "the bed: the new link draws")
                }
                "a lock" -> b.lock()
                else -> b.asks.showFault = true
            }
            assertNull(kept.read(), "$road: nothing to draw")
            if (road == "a fault") {
                assertFalse(PICTURE in b.page(), "a fault at the build: no picture")
                b.asks.showFault = false
                assertNotNull(kept.read(), "the bed: the link still stands once the engine answers")
            }
            if (road == "a lock") {
                b.unlock()
                assertNull(kept.read(), "after the unlock too")
            }
            b.noStepAsked()
            b.crashes.none()
        }
    }

    /** Attack: the link spelled in the picture's id, its label or its text form. */
    @Test
    fun thePictureCarriesNoTextOfTheLink() {
        val b = Bed()
        b.start()
        val payload = b.hostLink().payload
        val picture = b.picture()
        assertNotNull(picture.read(), "the bed: bytes to draw")
        assertFalse(payload in picture.id, "the id")
        assertFalse(payload in assertNotNull(picture.label).shown(), "the label")
        assertFalse(payload in picture.toString(), "the text form")
        b.crashes.none()
    }

    /** Attack: a picture kept from a shown link that still answers the link's bytes while its page is not drawn. */
    @Test
    fun aKeptPictureAnswersNothingWhileTheLinksPageIsNotDrawn() {
        val b = Bed()
        b.start()
        val kept = b.picture()
        assertNotNull(kept.read(), "the bed: bytes")
        val host = assertIs<DeviceLinkHost.Shown>(b.host())
        assertNotNull(b.api.fake.session).contactsOpen = true
        b.publish()
        assertTrue(b.all().none { it is IphoneRow.Picture }, "no picture drawn: ${b.ids()}")
        assertNotNull(b.api.fake.devices.deviceLinkToShow(host), "the bed: the link still stands in the engine")
        assertNull(kept.read(), "nothing while the page is not drawn")
        b.crashes.none()
    }

    /** Attack: a place still drawn by the dispatcher's fallback loses the rows above every screen or the key it was given. */
    @Test
    fun theFallbackListCarriesTheFrameAndTheDispatchersKey() {
        val b = Bed()
        b.start()
        assertNotNull(b.api.fake.session).contactsOpen = true
        b.publish()
        assertEquals(listOf("notDrawn.none"), b.ids(), "the bed: the fallback")
        b.m.fault(null)
        val list = b.screens.rows
        val s = b.api.snapshot
        val place = b.m.placeOf(s)
        assertEquals("frame.wentWrong", list.rows.first().id, "the rows above every screen first")
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, place, s, b.m), list.screenKey, "the dispatcher's key")
        b.crashes.none()
    }
}
