package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkHostEnd
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.DigitsResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.content.ItemText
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
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The page of a device link on its step of approval: the line, the master password field, the press, and the answers. */
class IphoneDeviceLinkApproveTest {
    /** The engine's devices, counting every ask and able to hold, answer or fault an approval. */
    private class Counted(val inner: DevicesApi) : DevicesApi by inner {
        var biometrics = 0
        var digitsAsked = 0
        val approveScreens = ArrayList<DeviceLinkHost.Approvable>()
        val typed = ArrayList<String>()
        var gate: CompletableDeferred<ProofResult>? = null
        var answer: ProofResult? = null
        var fault = false

        val approvals: Int get() = typed.size

        override suspend fun submitDeviceDigits(screen: DeviceLinkHost.TypeDigits, digits: String): DigitsResult {
            digitsAsked++
            return inner.submitDeviceDigits(screen, digits)
        }

        override suspend fun approveWithPassword(screen: DeviceLinkHost.Approvable, password: String): ProofResult {
            approveScreens += screen
            typed += password
            gate?.let { return it.await() }
            if (fault) throw IllegalStateException("engine fault")
            answer?.let { return it }
            return inner.approveWithPassword(screen, password)
        }

        override suspend fun approveWithBiometrics(screen: DeviceLinkHost.Approvable, reason: String?): ProofResult {
            biometrics++
            return inner.approveWithBiometrics(screen, reason)
        }
    }

    /** The fake, whose snapshot can say busy. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        val counted = Counted(fake.devices)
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
        fun page(list: IphoneRowList = screens.rows): List<String> = ids(list).filter { it.startsWith(PAGE) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun ph(id: String): IphoneText.Ph = assertIs<IphoneText.Ph>(line(id).text, id)
        fun field(list: IphoneRowList = screens.rows): IphoneRow.Input = assertIs<IphoneRow.Input>(all(list).single { it.id == FIELD }, FIELD)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun approve(): String = APPROVE + number()

        /** The press on the page on show, with [typed] in the field. */
        fun type(typed: String, list: IphoneRowList = screens.rows) {
            press(approve(), list).tap.press(mapOf(FIELD to typed))
            seen()
        }

        fun publish() {
            api.fake.publish()
            seen()
        }

        /** A link started by the card's press, moved on to [step]. */
        fun start(step: FakeHostStep = FakeHostStep.APPROVABLE) {
            if (!m.settingsOnShow()) tap(SETTINGS)
            if (api.snapshot.account?.devices == null) tap(OPEN)
            tap(ADD)
            assertIs<DeviceLinkHost.Shown>(host(), "the bed: a link stands")
            to(step)
        }

        fun host(): DeviceLinkHost? = api.snapshot.account?.deviceLink
        fun hostLink(): FakeHostLink = assertNotNull(api.fake.session?.hostLink, "the bed: the engine's link")
        fun step(change: (FakeHostLink) -> Unit) {
            change(hostLink())
            publish()
        }

        fun to(step: FakeHostStep) = step { it.step = step }
        fun number(): Long = assertNotNull(m.deviceLinkNumberNow, "the bed: the link's number")

        /** Fingerprint or face offered by the standing state, or not. */
        fun offer(on: Boolean) {
            api.fake.script.quickUnlock = on
            publish()
            assertEquals(on, assertIs<DeviceLinkHost.Approvable>(host(), "the bed: approvable").biometricsOffered, "the bed: offered $on")
        }

        fun busyPage(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneDeviceLinkRows.page(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        /** A direct call of the actions; the answer it gave. */
        fun direct(number: Long, typed: String): ProofResult? {
            val answers = ArrayList<ProofResult?>()
            screens.actions.approveDeviceLink(number, typed) { answers += it }
            seen()
            assertTrue(answers.size <= 1, "answered once")
            return answers.firstOrNull()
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
        const val PAGE = "vault.deviceLink."
        const val SETTINGS = "vault.settings"
        const val OPEN = "vault.settings.devices.open"
        const val ADD = "vault.settings.devices.add"
        const val BACK = "vault.deviceLink.back"
        const val TITLE = "vault.deviceLink.title"
        const val TIME = "vault.deviceLink.timeLeft"
        const val BIOMETRIC = "vault.deviceLink.approveBiometric."
        const val DONE = "vault.deviceLink.done"
        const val DISMISS = "vault.deviceLink.dismiss"
        const val SAID = "vault.deviceLink.said"
        const val CANCEL = "vault.deviceLink.cancel"
        const val DIGITS = "vault.deviceLink.digits"
        const val VERIFY = "vault.deviceLink.verify."
        const val APPROVE_LINE = "vault.deviceLink.approve.line"
        const val FIELD = "vault.deviceLink.password"
        const val APPROVE = "vault.deviceLink.approve."
        const val APPROVED_LINE = "vault.deviceLink.approved.line"
        const val APPROVED_NEXT = "vault.deviceLink.approved.next"

        /** A word that is not the account's, and one typed with spaces and marks around it. */
        const val WRONG_WORD = "amber-orchard-47"
        const val ODD_WORD = "  amber orchard ✓ 47 "

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            is IphoneRow.Back -> r.label
            else -> null
        }
    }

    /** Attack: rows out of Android's order, a quiet line where none belongs, a said line on Approved, or a hostile name in an id. */
    @Test
    fun approvableAndApprovedDrawAndroidsRowsInAndroidsOrder() {
        val b = Bed()
        b.start()
        b.offer(false)
        val host = assertIs<DeviceLinkHost.Approvable>(b.host())
        val approve = b.approve()
        assertEquals(listOf(BACK, TITLE, TIME, APPROVE_LINE, FIELD, approve, CANCEL), b.page())
        val line = b.ph(APPROVE_LINE)
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVE, line.placeholder)
        assertEquals(listOf(ItemText.label(host.deviceName), ItemText.label(host.platform.wireName)), line.args)
        assertEquals(IphoneLineLook.PLAIN, b.line(APPROVE_LINE).look)
        val field = b.field()
        assertEquals(IphonePlaceholder.PASSWORD_FIELD, assertIs<IphoneText.Ph>(field.label).placeholder)
        assertEquals(approve, field.returnKey, "the return key is the press's own")
        assertTrue(field.kind.secret, "never echoed")
        val press = b.press(approve)
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVE_BUTTON, assertIs<IphoneText.Ph>(press.label).placeholder)
        assertEquals(IphonePressStyle.MAIN, press.style)
        assertEquals(listOf(FIELD), press.sends, "it sends the field")
        assertTrue(press.enabled, "free: enabled")
        assertFalse(b.press(approve, b.busyPage()).enabled, "busy: not enabled")

        // Offered: the press of fingerprint or face under this one, and no quiet line.
        b.offer(true)
        val bio = BIOMETRIC + b.number()
        assertEquals(listOf(BACK, TITLE, TIME, APPROVE_LINE, FIELD, approve, bio, CANCEL), b.page())
        assertEquals(listOf(approve, bio, CANCEL), b.all().filterIsInstance<IphoneRow.Press>().map { it.id }.filter { it.startsWith(PAGE) })
        b.offer(false)

        // A hostile name and platform: text in their line, never in an id.
        val calm = b.page()
        val hostile = listOf("name-x" + Char(0x0A) + "second line", "name-y" + Char(0x202E) + "turned", CANCEL, approve, FIELD, "long-" + "x".repeat(5_000))
        assertTrue(hostile.size < 20, "bounded")
        for (name in hostile) {
            b.step { it.name = name; it.platform = AppPlatform.WEB }
            assertEquals(calm, b.page(), "the ids do not move")
            assertEquals(listOf(ItemText.label(name), ItemText.label("web")), b.ph(APPROVE_LINE).args)
            for (id in b.ids()) assertFalse(id.contains("name-") || id.contains("long-") || id.contains("turned"), "$id holds a value")
        }

        // Approved: its two lines and Done; no field, no said line, no quiet line, even after an answer was said.
        b.step { it.name = "name-z" + Char(0x0A) + "next"; it.platform = AppPlatform.IOS }
        b.asks.answer = ProofResult.UNREACHABLE
        b.type(WRONG_WORD)
        assertTrue(SAID in b.page(), "the bed: an answer said")
        b.to(FakeHostStep.APPROVED)
        val approved = assertIs<DeviceLinkHost.Approved>(b.host())
        assertEquals(listOf(BACK, TITLE, APPROVED_LINE, APPROVED_NEXT, DONE), b.page())
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVED, b.ph(APPROVED_LINE).placeholder)
        assertEquals(listOf(ItemText.label(approved.deviceName)), b.ph(APPROVED_LINE).args)
        assertEquals(IphoneLineLook.PLAIN, b.line(APPROVED_LINE).look)
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVED_NEXT, b.ph(APPROVED_NEXT).placeholder)
        assertEquals(IphoneLineLook.QUIET, b.line(APPROVED_NEXT).look)
        assertEquals(IphonePlaceholder.DONE, assertIs<IphoneText.Ph>(b.press(DONE).label).placeholder)
        assertTrue(b.all().none { it is IphoneRow.Input }, "no field")
        for (id in b.ids()) assertFalse(id.contains("name-"), "$id holds a value")
        assertEquals(0, b.asks.biometrics)
        b.crashes.none()
    }

    /** Attack: another object or a changed password sent, asked twice, or the field kept after an end. */
    @Test
    fun thePressAsksOnceWithTheStandingObjectAndThePasswordAsTypedAndEmptiesTheFieldOnEveryEnd() {
        val b = Bed()
        b.start()
        val standing = assertIs<DeviceLinkHost.Approvable>(b.host())
        val reset = b.field().reset
        b.type(FakeScenes.PASSWORD)
        assertEquals(1, b.asks.approvals, "once")
        assertSame(standing, b.asks.approveScreens.single(), "the standing object")
        assertEquals(FakeScenes.PASSWORD, b.asks.typed.single(), "exactly as typed")
        assertIs<DeviceLinkHost.Approved>(b.host(), "approved")
        b.to(FakeHostStep.APPROVABLE)
        assertTrue(b.field().reset > reset, "emptied after a done")

        val c = Bed()
        c.start()
        c.asks.answer = ProofResult.UNREACHABLE
        c.type(ODD_WORD)
        assertEquals(listOf(ODD_WORD), c.asks.typed, "untouched")

        // A wrong password, a change made elsewhere, a stale answer and a fault: emptied each time.
        for (how in listOf("wrong", "elsewhere", "stale", "fault")) {
            val d = Bed()
            d.start()
            val before = d.field().reset
            when (how) {
                "elsewhere" -> d.asks.answer = ProofResult.CHANGED_ELSEWHERE
                "stale" -> d.asks.answer = ProofResult.STALE
                "fault" -> d.asks.fault = true
            }
            d.type(WRONG_WORD)
            assertEquals(1, d.asks.approvals, "$how: once")
            assertIs<DeviceLinkHost.Approvable>(d.host(), "$how: the bed: still on the step")
            assertTrue(d.field().reset > before, "$how: emptied")
            if (how == "fault") assertTrue(d.m.wentWrong.value != null || d.m.saidIn(d.api.snapshot, SaidSection.DEVICE_LINK) != null, "a fault is said")
            d.crashes.none()
        }
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: an empty field sent by any road, or a Verify tapped again after the step moved on reaching an approval. */
    @Test
    fun anEmptyFieldAndALateVerifyAskNothing() {
        val b = Bed()
        b.start()
        b.press(b.approve()).tap.press(mapOf(FIELD to ""))
        b.press(b.approve()).tap.press(emptyMap())
        b.press(assertNotNull(b.field().returnKey)).tap.press(mapOf(FIELD to ""))
        b.seen()
        assertNull(b.direct(b.number(), ""), "a direct call: nothing asked")
        assertEquals(0, b.asks.approvals, "an empty field asks nothing")
        assertIs<DeviceLinkHost.Approvable>(b.host(), "the link stands")

        // Verify twice: the second tap lands after the step moved to approval.
        val c = Bed()
        c.start(FakeHostStep.TYPE_DIGITS)
        val verify = c.press(VERIFY + c.number())
        verify.tap.press(mapOf(DIGITS to c.hostLink().code))
        c.seen()
        assertIs<DeviceLinkHost.Approvable>(c.host(), "the bed: approvable")
        assertEquals(c.approve(), c.press(c.approve()).id, "the bed: the press drawn")
        verify.tap.press(mapOf(DIGITS to c.hostLink().code, FIELD to FakeScenes.PASSWORD))
        c.seen()
        c.press(c.approve()).tap.press(mapOf(DIGITS to c.hostLink().code))
        c.seen()
        assertEquals(1, c.asks.digitsAsked, "the bed: one Verify")
        assertEquals(0, c.asks.approvals, "nothing approved")
        assertIs<DeviceLinkHost.Approvable>(c.host())
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a second ask while one is awaited, by the press, its return key, a kept tap, a direct call or a Verify. */
    @Test
    fun anAwaitedAskRefusesEverySecondAskUntilItsAnswer() {
        val b = Bed()
        b.start()
        val gate = CompletableDeferred<ProofResult>()
        b.asks.gate = gate
        val kept = b.press(b.approve())
        kept.tap.press(mapOf(FIELD to WRONG_WORD))
        b.seen()
        assertEquals(1, b.asks.approvals, "asked")
        kept.tap.press(mapOf(FIELD to WRONG_WORD))
        b.type(WRONG_WORD)
        b.press(assertNotNull(b.field().returnKey)).tap.press(mapOf(FIELD to WRONG_WORD))
        b.seen()
        assertNull(b.direct(b.number(), WRONG_WORD), "a direct call: nothing asked")
        assertEquals(1, b.asks.approvals, "nothing more while awaited")

        // A Verify while the approval is awaited asks nothing.
        b.to(FakeHostStep.TYPE_DIGITS)
        b.press(VERIFY + b.number()).tap.press(mapOf(DIGITS to b.hostLink().code))
        b.seen()
        assertEquals(0, b.asks.digitsAsked, "no Verify while awaited")
        b.to(FakeHostStep.APPROVABLE)

        // After the answer, the next asks again.
        gate.complete(ProofResult.WRONG_PASSWORD)
        b.seen()
        b.asks.gate = null
        b.asks.answer = ProofResult.UNREACHABLE
        b.type(WRONG_WORD)
        assertEquals(2, b.asks.approvals, "after an answer")

        // After a fault, the next asks again.
        b.asks.fault = true
        b.type(WRONG_WORD)
        assertEquals(3, b.asks.approvals, "the fault's ask")
        b.asks.fault = false
        b.type(WRONG_WORD)
        assertEquals(4, b.asks.approvals, "after a fault")
        b.crashes.none()
    }

    /** Attack: a lock while an approval is awaited leaves the mark of it standing, so the next link's approval asks nothing. */
    @Test
    fun aLockWhileAnApprovalIsAwaitedLetsTheNextLinksApprovalAsk() {
        val b = Bed()
        b.start()
        b.asks.gate = CompletableDeferred()
        b.type(WRONG_WORD)
        assertEquals(1, b.asks.approvals, "the bed: asked and held")
        b.screens.actions.lock()
        b.seen()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        if (b.host() != null) {
            assertIs<IphoneRow.Back>(b.all().single { it.id == BACK }).tap.press(emptyMap())
            b.seen()
        }
        assertNull(b.host(), "the bed: no link stands")
        b.start()
        assertIs<DeviceLinkHost.Approvable>(b.host(), "the bed: approvable again")
        b.type(WRONG_WORD)
        assertEquals(2, b.asks.approvals, "asked once in the new link")
        val standing = assertIs<DeviceLinkHost.Approvable>(b.host())
        assertSame(standing, b.asks.approveScreens[1], "with the new standing object")
        assertNotSame(b.asks.approveScreens[0], b.asks.approveScreens[1], "not the old one")
        b.crashes.none()
    }

    /** Attack: the ask made on another step, for another number, off the page, or while busy; or a kept press acting in a newer link. */
    @Test
    fun aDirectCallAsksNothingWhereAnyLookFails() {
        val b = Bed()
        b.start(FakeHostStep.SHOWN)
        for (step in listOf(FakeHostStep.SHOWN, FakeHostStep.CLAIMED, FakeHostStep.TYPE_DIGITS, FakeHostStep.APPROVED)) {
            b.to(step)
            assertNull(b.direct(b.number(), FakeScenes.PASSWORD), "$step")
        }
        b.step { it.end(DeviceLinkHostEnd.EXPIRED) }
        assertNull(b.direct(b.number(), FakeScenes.PASSWORD), "ended")
        assertEquals(0, b.asks.approvals, "no step but approval")

        // Numbers that are not the standing link's.
        val c = Bed()
        c.start()
        val number = c.number()
        for (n in listOf(number + 100, 0L, -1L, -number, Long.MIN_VALUE)) assertNull(c.direct(n, FakeScenes.PASSWORD), "number $n")
        assertEquals(0, c.asks.approvals, "no other number")

        // The page not drawn: another engine screen beside the link, the engine busy, then a lock.
        val session = assertNotNull(c.api.fake.session)
        session.contactsOpen = true
        c.publish()
        assertNull(c.direct(number, FakeScenes.PASSWORD), "beside the contacts")
        session.contactsOpen = false
        c.publish()
        c.api.busy = true
        assertNull(c.direct(number, FakeScenes.PASSWORD), "the engine busy")
        c.api.busy = false
        c.seen()
        assertEquals(0, c.asks.approvals, "not drawn, or busy")
        val kept = c.press(c.approve())
        c.screens.actions.lock()
        c.seen()
        assertNull(c.direct(number, FakeScenes.PASSWORD), "locked")
        kept.tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        c.seen()
        assertEquals(0, c.asks.approvals, "nothing at a lock")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a press kept from an earlier link approving a newer link's device, which is another device. */
    @Test
    fun aPressKeptFromAnEarlierLinkAsksNothingInANewerLink() {
        val d = Bed()
        d.start()
        val first = d.number()
        val keptPress = d.press(d.approve())
        assertIs<IphoneRow.Back>(d.all().single { it.id == BACK }).tap.press(emptyMap())
        d.seen()
        assertNull(d.host(), "the bed: the earlier link went")
        d.start()
        assertNotEquals(first, d.number(), "the bed: a new link")
        assertIs<DeviceLinkHost.Approvable>(d.host(), "the bed: the newer link's approval")
        keptPress.tap.press(mapOf(FIELD to FakeScenes.PASSWORD))
        d.seen()
        assertNull(d.direct(first, FakeScenes.PASSWORD), "an earlier link's number")
        assertEquals(0, d.asks.approvals, "nothing kept acts")
        assertIs<DeviceLinkHost.Approvable>(d.host(), "the newer link stands")
        d.crashes.none()
    }

    /** Attack: an answer said in other words or elsewhere, a wrong password moving the link, a road to fingerprint or face, or an answer the link's end already says drawn again in place, or Done not closing. */
    @Test
    fun eachResultIsSaidWithAndroidsWordsAndDoneDismisses() {
        val scripted = ProofResult.entries.filter { it != ProofResult.DONE }
        assertTrue(scripted.size < 40, "bounded")
        for (r in scripted) {
            val b = Bed()
            b.start()
            b.offer(false)
            b.asks.answer = r
            b.type(WRONG_WORD)
            val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.DEVICE_LINK), "$r: said under the link")
            assertEquals(r, said.result)
            if (r in IphoneOutcomeWords.saysNothing) {
                // The link's end says it already ([IphoneOutcomeWords.saysNothing]): no line of the answer's own here.
                assertTrue(b.all().none { it.id == SAID }, "$r: drawn as nothing in place")
                b.crashes.none()
                continue
            }
            val own = when (r) {
                ProofResult.WRONG_PASSWORD -> IphonePlaceholder.DEVICE_LINK_WRONG_PASSWORD
                ProofResult.CHANGED_ELSEWHERE -> IphonePlaceholder.DEVICE_LINK_CHANGED_ELSEWHERE
                else -> null
            }
            assertEquals(own, said.words?.placeholder, "$r: by key")
            val want = if (own != null) IphoneSentences.placeholder(own) else assertNotNull(IphoneText.forResult(r, said.retryAfterSeconds), "$r: words")
            assertEquals(want.shown(), b.line(SAID).text.shown(), "$r: its words")
            assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
            if (b.host() is DeviceLinkHost.Approvable) {
                assertEquals(listOf(BACK, TITLE, TIME, APPROVE_LINE, FIELD, SAID, b.approve(), CANCEL), b.page(), "$r: between the field and the press")
            }
            b.crashes.none()
        }

        // A wrong password from the engine itself: the state and the page as they were.
        val w = Bed()
        w.start()
        w.offer(false)
        val standing = assertIs<DeviceLinkHost.Approvable>(w.host())
        w.type(WRONG_WORD)
        assertSame(standing, w.host(), "the state as it was")
        assertEquals(IphonePlaceholder.DEVICE_LINK_WRONG_PASSWORD, w.m.saidIn(w.api.snapshot, SaidSection.DEVICE_LINK)?.words?.placeholder)
        assertEquals(listOf(BACK, TITLE, TIME, APPROVE_LINE, FIELD, SAID, w.approve(), CANCEL), w.page())

        // No road of the master password reaches fingerprint or face, offered or not.
        val f = Bed()
        f.start()
        for (on in listOf(true, false)) {
            f.offer(on)
            for (p in f.all().filterIsInstance<IphoneRow.Press>()) if (p.id.startsWith(PAGE) && p.id != CANCEL && !p.id.startsWith(BIOMETRIC)) p.tap.press(mapOf(FIELD to WRONG_WORD))
            f.seen()
            f.asks.answer = null
        }
        assertEquals(0, f.asks.biometrics + w.asks.biometrics, "no fingerprint or face")

        // Done: Approved drawn, nothing said, and Done closes the link.
        val d = Bed()
        d.start()
        d.type(FakeScenes.PASSWORD)
        assertIs<DeviceLinkHost.Approved>(d.host())
        assertFalse(SAID in d.page(), "done: nothing said")
        d.tap(DONE)
        assertNull(d.host(), "closed")
        assertEquals(0, d.asks.biometrics)
        w.crashes.none()
        f.crashes.none()
        d.crashes.none()
    }

    /** Attack: the password kept in an id, a said line or a fault, an id outside the page or twice. */
    @Test
    fun thePasswordStandsNowhereAndEveryNewIdIsThePagesOnce() {
        for (answer in listOf(ProofResult.UNREACHABLE, ProofResult.WRONG_PASSWORD, null)) {
            val b = Bed()
            b.start()
            val from = b.drawings.size
            if (answer == null) b.asks.fault = true else b.asks.answer = answer
            b.type(WRONG_WORD)
            b.all()
            b.nothingHolds(WRONG_WORD, from)
            assertFalse(WRONG_WORD in b.screens.rows.screenKey, "the key does not hold it")
            assertTrue(b.m.said.value?.let { WRONG_WORD !in it.toString() && WRONG_WORD !in it.words.toString() } ?: true, "no said line holds it")
            assertTrue(b.m.wentWrong.value?.let { WRONG_WORD !in it.toString() && WRONG_WORD !in it.line.toString() } ?: true, "no fault holds it")
            b.crashes.none()
        }

        // Every new id is the page's, once in each list.
        val c = Bed()
        c.start()
        c.offer(true)
        c.asks.answer = ProofResult.UNREACHABLE
        c.type(WRONG_WORD)
        val ids = c.ids()
        assertEquals(ids.size, ids.toSet().size, "once: $ids")
        assertTrue(APPROVE_LINE in ids && FIELD in ids && c.approve() in ids && BIOMETRIC + c.number() in ids, "the bed: the new rows")
        c.to(FakeHostStep.APPROVED)
        val after = c.ids()
        assertEquals(after.size, after.toSet().size, "once: $after")
        for (id in listOf(APPROVE_LINE, FIELD, c.approve(), APPROVED_LINE, APPROVED_NEXT)) assertTrue(id.startsWith(PAGE), id)
        assertEquals(0, c.asks.biometrics)
        assertFalse(DISMISS in after)
        c.crashes.none()
    }
}
