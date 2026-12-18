package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkHostEnd
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.DesktopDiagnostics
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The approve card of a device link made on this computer: the master password every time, with the line that says why
 * just above the field, and no fingerprint or face press; each answer said; the field emptied and the typed characters
 * wiped after every answer, a cancel and an error; the card busy for the whole approval, across both of its local
 * derivations of the password; and the password in no log line. In the drawn window, on the fake, and over the shared
 * code's real engine.
 */
class DeviceApprovalCardTest {
    private val why = "Adding a device takes your master password, even though andvari is unlocked. That way, someone who picks up your unlocked device can't add one of their own."

    private val wrongLine = "That master password isn't right. The new device is still waiting: try again."

    private val addThisDevice = UiText.ph(Placeholder.DEVICE_LINK_APPROVE_BUTTON).shown()

    private val cancelWords = UiText.of(CopyKey.CANCEL).shown()

    /** A line or a press that names a fingerprint or face check, by any of its names. */
    private val biometric = Regex("""\b(fingerprint|face|biometric|touch id|windows hello)""", RegexOption.IGNORE_CASE)

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$name").readText()

    /** The approve card as the link's view draws it. */
    private fun cardSource(): String =
        src("SettingsScreens.kt").substringAfter("is DeviceLinkHost.Approvable -> {").substringBefore("is DeviceLinkHost.Approved ->")

    /** The fake's link on this computer, from its start to the approval. */
    private fun toApproval(api: FakeDesktopAppApi, m: TrustModel): DeviceLinkHost.Approvable {
        m.run({ devices.startDeviceLink() })
        api.script.joiningDeviceClaims("Pixel", AppPlatform.ANDROID)
        api.script.joiningDeviceReveals(true)
        m.run({ devices.submitDeviceDigits(assertIs(snapshot.account?.deviceLink), api.script.joiningDeviceCode) })
        m.onSnapshot(api.snapshot)
        return assertIs(api.snapshot.account?.deviceLink)
    }

    /** The fake on its vaults, a model over it whose faults go to [faults], and its link at the approval. */
    private fun approvable(faults: MutableList<String> = ArrayList()): Triple<FakeDesktopAppApi, TrustModel, DeviceLinkHost.Approvable> {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, faultLog = { faults += it })
        m.onSnapshot(api.snapshot)
        return Triple(api, m, toApproval(api, m))
    }

    /** [fake], except that its approval throws an exception that names the password it was given. */
    private fun throwingOn(fake: FakeDesktopAppApi): DesktopAppApi = object : DesktopAppApi by fake {
        override val devices: DevicesApi = object : DevicesApi by fake.devices {
            override suspend fun approveWithPassword(screen: DeviceLinkHost.Approvable, password: String): ProofResult =
                throw IllegalStateException("could not approve with $password")
        }
    }

    /** [typed] put in the card's field and the card's press made, as its button does, to the end of its run: the answer. */
    private fun press(m: TrustModel, card: ApproveCard, host: DeviceLinkHost.Approvable, typed: String): ProofResult? {
        card.type(typed)
        var answer: ProofResult? = null
        val run = assertNotNull(approveDeviceFromCard(m, card, host, m.api.snapshot.busy) { answer = it }, "the press is on")
        runBlocking { run.join() }
        m.onSnapshot(m.api.snapshot)
        return answer
    }

    private fun assertEmptiedAndFree(card: ApproveCard, what: String) {
        assertEquals("", card.typed, "$what: the field is empty")
        assertFalse(card.busy, "$what: the card is free, so its characters were wiped")
    }

    /** One snapshot the engine handed out while an approval ran, and the card at that moment. */
    private class Seen(val appBusy: Boolean, val cardBusy: Boolean, val canPress: Boolean, val typed: String)

    /** The window on Settings, where the approve card stands in the devices section. */
    private fun settings(m: TrustModel): Window = Window(m).also { it.press(UiText.ph(Placeholder.SETTINGS).shown()) }

    /** In [w], the card for [shown]: the approval's line, the why line, the field's two naming lines, then the field, empty. */
    private fun assertCardShows(w: Window, api: DesktopAppApi, m: TrustModel, shown: DeviceLinkHost.Approvable, what: String) {
        val ask = UiText.ph(Placeholder.DEVICE_LINK_APPROVE, shown.deviceName, shown.platform.wireName).shown()
        val askBox = assertNotNull(w.bounds(ask), "$what: the approval's line: ${w.lines()}")
        val whyBox = assertNotNull(w.bounds(why), "$what: the why line: ${w.lines()}")
        val field = w.at(w.cardField(why))
        assertTrue(askBox.top < whyBox.top && whyBox.bottom <= field.top, "$what: the approval's line, the why line, then the field")
        // Between the why line and the field stand only the field's two naming lines, the account's email and the server's
        // full origin as drawn (the line said at the window's foot is not the card's).
        val foot = m.saidOn(api.snapshot)?.text?.shown()
        val between = w.placed().filter { (b, t) -> b.top >= whyBox.bottom && b.bottom <= field.top && t != foot }.map { it.second }
        assertEquals(namingLines(api.snapshot.account?.email, api.snapshot.instance?.label).let { listOfNotNull(it?.account?.let(::emailBreaks), it?.origin?.let(::originBreaks)) }, between, "$what: the two naming lines between the why line and the field")
        assertEquals("", w.typedIn(w.cardField(why)), "$what: the field is empty")
    }

    // ---- what the window draws ----

    @Test
    fun theCardAsksForTheMasterPasswordWithItsWhyLineAboveTheFieldEveryTimeItShows() {
        val line = assertNotNull(Placeholder.entries.singleOrNull { it.name == "DEVICE_LINK_APPROVE_WHY" }, "the why line is a line of its own")
        assertEquals(why, line.words)
        assertTrue(why.toByteArray(Charsets.UTF_8).contentEquals(line.words?.toByteArray(Charsets.UTF_8)), "byte for byte")
        val card = cardSource()
        val ask = card.indexOf("Say(UiText.ph(Placeholder.DEVICE_LINK_APPROVE, host.deviceName, host.platform.wireName))")
        val whyAt = card.indexOf("Quiet(UiText.ph(Placeholder.DEVICE_LINK_APPROVE_WHY))")
        val fieldAt = card.indexOf("MasterPasswordField(s, card.typed) { card.type(it) }")
        assertTrue(ask >= 0 && whyAt > ask && fieldAt > whyAt, "the approval's line, the why line, then the field: $card")
        // Nothing on the card decides whether they are drawn: they stand every time the card shows.
        assertFalse(Regex("""\bif\s*\(|\?\.let|takeIf""").containsMatchIn(card.substring(0, fieldAt)), "drawn whenever the card shows")

        val faults = ArrayList<String>()
        val (api, m, host) = approvable(faults)
        settings(m).use { w ->
            assertCardShows(w, api, m, host, "as the card opens")
            // A wrong password: its line, and the card again, with the why line and an empty field.
            w.type(w.cardField(why), "not the master password")
            assertTrue(w.typedIn(w.cardField(why)).isNotEmpty(), "the field holds what was typed, hidden")
            assertEquals(false, w.dimmed(addThisDevice), "the press is on once something is typed")
            w.press(addThisDevice)
            m.onSnapshot(api.snapshot)
            w.render()
            assertSame(host, api.snapshot.account?.deviceLink, "the link waits as it was")
            assertTrue(wrongLine in w.lines(), "the wrong password's line: ${w.lines()}")
            assertCardShows(w, api, m, host, "after a wrong password")
            assertEquals(true, w.dimmed(addThisDevice), "nothing typed: the press is off")
        }
        // Cancelled, then a new link at its approval: the card shows its line, the why line and an empty field again.
        m.run({ devices.cancelDeviceLink() })
        m.act { devices.dismissDeviceLink() }
        val again = toApproval(api, m)
        settings(m).use { w -> assertCardShows(w, api, m, again, "on the next link") }
        assertEquals(emptyList(), faults, "nothing went wrong")
    }

    @Test
    fun noFingerprintOrFacePressIsDrawnAndNoScreenReachesThatApproval() {
        val (_, m, host) = approvable()
        settings(m).use { w ->
            val field = w.at(w.cardField(why))
            val askBox = assertNotNull(w.bounds(UiText.ph(Placeholder.DEVICE_LINK_APPROVE, host.deviceName, host.platform.wireName).shown()))
            val below = w.pressesBelow(askBox.top, field.left)
            val cancelAt = below.indexOfFirst { cancelWords in w.namesOf(it) }
            assertTrue(cancelAt >= 0, "the card's Cancel: ${below.map { w.namesOf(it) }}")
            // The card's presses, from its first line to its Cancel, but for the field's own (its show and hide).
            val presses = below.take(cancelAt + 1).filterNot { w.at(it).overlaps(field) }.map { w.namesOf(it) }
            assertEquals(2, presses.size, "one press approves, then Cancel: $presses")
            assertTrue(addThisDevice in presses[0] && cancelWords in presses[1], "$presses")
            val cancelTop = w.at(below[cancelAt]).top
            val lines = w.placed().filter { (b, _) -> b.top >= askBox.top && b.top <= cancelTop && b.left >= field.left - 1 }.map { it.second }
            assertTrue(lines.none { biometric.containsMatchIn(it) }, "no line of the card names a fingerprint or a face: $lines")
        }
        assertFalse(Regex("""approveWithBiometrics|biometricsOffered""").containsMatchIn(cardSource()), "the card never asks for that approval")
        val callers = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" && "approveWithBiometrics" in it.readText() }.map { it.path }.toList()
        assertEquals(emptyList(), callers, "no screen of the desktop asks the shared code for that approval")
    }

    @Test
    fun whileTheApprovalRunsThePressAndCancelAreOffAndTheFieldIsEmpty() {
        val (api, m, _) = approvable()
        settings(m).use { w ->
            w.type(w.cardField(why), FakeScenes.PASSWORD)
            api.script.holdNext()
            w.press(addThisDevice)
            assertTrue(api.script.holding, "the approval waits")
            val working = assertNotNull(w.busyPress(addThisDevice), "the press works, its spinner named $addThisDevice: ${w.lines()}")
            assertTrue(working.config.contains(SemanticsProperties.Disabled), "no second press")
            assertTrue(w.presses(addThisDevice).all { it.config.contains(SemanticsProperties.Disabled) }, "no press of those words is on")
            val field = w.at(w.cardField(why))
            assertEquals("", w.typedIn(w.cardField(why)), "the field was emptied at the press")
            val cancel = assertNotNull(w.pressesBelow(field.bottom, field.left).firstOrNull { cancelWords in w.namesOf(it) }, "the card's Cancel")
            assertTrue(cancel.config.contains(SemanticsProperties.Disabled), "Cancel is off while it runs")
            api.script.releaseHold()
            m.onSnapshot(api.snapshot)
            assertIs<DeviceLinkHost.Approved>(api.snapshot.account?.deviceLink)
        }
    }

    // ---- each answer, the cancel and the errors, on the fake ----

    @Test
    fun eachAnswerIsSaidAndLeavesTheFieldEmptyAndTheCardFree() {
        val faults = ArrayList<String>()
        // A wrong password: its line; the link waits.
        run {
            val (api, m, host) = approvable(faults)
            val card = ApproveCard()
            assertEquals(ProofResult.WRONG_PASSWORD, press(m, card, host, "not the master password"))
            assertEquals(wrongLine, m.saidOn(api.snapshot)?.text?.shown())
            assertSame(host, api.snapshot.account?.deviceLink)
            assertEmptiedAndFree(card, "a wrong password")
        }
        // Too many requests: the link ends, and its end says so with the wait; nothing is said beside it.
        run {
            val (api, m, host) = approvable(faults)
            api.script.linkTooMany = true
            val card = ApproveCard()
            assertEquals(ProofResult.RATE_LIMITED, press(m, card, host, FakeScenes.PASSWORD))
            val ended = assertIs<DeviceLinkHost.Ended>(api.snapshot.account?.deviceLink)
            val wait = api.retryAfterSeconds()
            assertTrue(wait > 0, "the wait is kept")
            assertEquals(UiText.filled(CopyKey.DEVICE_LINK_HOST_TOO_MANY, waitText(wait).shown()).shown(), deviceLinkHostEndText(ended, wait).shown())
            assertNull(m.saidOn(api.snapshot), "one line: the end's")
            assertEmptiedAndFree(card, "too many requests")
        }
        // Failed (nothing sent), stale (the link was overtaken), unreachable: each said, with words.
        for (r in listOf(ProofResult.FAILED, ProofResult.STALE, ProofResult.UNREACHABLE)) {
            val (api, m, host) = approvable(faults)
            api.script.forceNext(r)
            val card = ApproveCard()
            assertEquals(r, press(m, card, host, FakeScenes.PASSWORD))
            val line = assertNotNull(m.saidOn(api.snapshot), "$r: said").text
            assertEquals(deviceLinkApproveLine(r, 0)?.shown(), line.shown(), "$r")
            assertFalse(line.isPlaceholder, "$r: a line with words: ${line.shown()}")
            assertSame(host, api.snapshot.account?.deviceLink, "$r: nothing was approved; the link waits")
            assertEmptiedAndFree(card, "$r")
        }
        assertEquals(emptyList(), faults, "nothing went wrong")
    }

    @Test
    fun aCancelEmptiesTheFieldAndEndsTheLink() {
        val (api, m, _) = approvable()
        val card = ApproveCard()
        card.type("half typed")
        cancelDeviceLinkFromCard(m, card)
        assertEquals("", card.typed)
        assertEquals(DeviceLinkHostEnd.CANCELLED, assertIs<DeviceLinkHost.Ended>(api.snapshot.account?.deviceLink).outcome)
        val view = cardSource()
        assertTrue("Quieter(UiText.of(CopyKey.CANCEL), enabled = !s.busy && !card.busy) { cancelDeviceLinkFromCard(model, card) }" in view, "Cancel is off while an approval runs")
        assertTrue("DisposableEffect(card) { onDispose { card.clear() } }" in view, "the field is emptied when the card goes")
        assertTrue("approveDeviceFromCard(model, card, host, s.busy)" in view, "the press is the card's")
    }

    @Test
    fun aFaultOrALockDuringTheApprovalEmptiesTheFieldAndFreesTheCard() {
        // A fault of the shared code: said as something that went wrong; the log gets its kind only.
        val faults = ArrayList<String>()
        val (fake, _, host) = approvable()
        val m = TrustModel(throwingOn(fake), CoroutineScope(Dispatchers.Unconfined), { 0L }, faultLog = { faults += it })
        val card = ApproveCard()
        assertNull(press(m, card, host, FakeScenes.PASSWORD), "no answer: a fault")
        assertEquals(Placeholder.SOMETHING_WENT_WRONG, assertIs<UiText.Ph>(assertNotNull(m.saidOn(fake.snapshot)).text).placeholder)
        assertEquals(listOf("something went wrong :: IllegalStateException"), faults)
        assertEmptiedAndFree(card, "a fault")

        // A lock while the approval waits: nothing is approved, the lock says so, and the card is free.
        val (api, m2, host2) = approvable()
        api.script.holdNext()
        val held = ApproveCard().also { it.type(FakeScenes.PASSWORD) }
        val run = assertNotNull(approveDeviceFromCard(m2, held, host2, api.snapshot.busy))
        assertTrue(api.script.holding, "the approval waits")
        assertTrue(held.busy, "the card is busy while it waits")
        assertEquals("", held.typed, "the field was emptied at the press")
        m2.lockNow()
        api.script.releaseHold()
        runBlocking { run.join() }
        m2.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertEquals(Placeholder.LOCK_OVERTOOK, assertIs<UiText.Ph>(assertNotNull(m2.saidOn(api.snapshot)).text).placeholder, "the lock, not a wrong password")
        assertEmptiedAndFree(held, "a lock")
    }

    // ---- the card itself: the characters and the busy state ----

    @Test
    fun theTypedCharactersAreWipedHoweverTheApprovalsRunEnds() {
        fun wiped(c: CharArray) = c.all { it == Char(0) }
        for (what in listOf("an answer", "an error", "the run cancelled")) {
            val card = ApproveCard()
            card.type("Marker password 1")
            val run = Job()
            var given: CharArray? = null
            assertSame(run, card.press(appBusy = false) { chars -> given = chars; run })
            val chars = assertNotNull(given)
            assertEquals("Marker password 1", String(chars), "$what: handed on whole")
            assertEquals("", card.typed, "$what: the field is emptied at the press")
            assertTrue(card.busy, "$what: busy while it runs")
            when (what) {
                "an answer" -> run.complete()
                "an error" -> run.completeExceptionally(IllegalStateException("refused"))
                else -> run.cancel()
            }
            assertTrue(wiped(chars), "$what: the characters are wiped")
            assertFalse(card.busy, "$what: free again")
        }
        // An approval that cannot even start: the characters are wiped before its error goes on.
        val card = ApproveCard()
        card.type("Marker password 1")
        var given: CharArray? = null
        assertFailsWith<IllegalStateException> { card.press(appBusy = false) { chars -> given = chars; throw IllegalStateException("no run") } }
        assertTrue(wiped(assertNotNull(given)))
        assertEmptiedAndFree(card, "an approval that did not start")
    }

    @Test
    fun theCardStaysBusyUntilItsRunEndsWhetherOrNotTheAppIsBusy() {
        val card = ApproveCard()
        assertFalse(card.canPress(appBusy = false), "nothing typed")
        card.type("p")
        assertTrue(card.canPress(appBusy = false))
        assertFalse(card.canPress(appBusy = true), "the app is busy")
        val run = Job()
        assertNotNull(card.press(appBusy = false) { run })
        // Between the approval's two derivations the app is not busy; the card still is.
        assertFalse(card.canPress(appBusy = false), "no second press")
        card.type("typed while it runs")
        assertEquals("", card.typed, "the field takes nothing while it runs")
        assertNull(card.press(appBusy = false) { error("a second approval") }, "a second press starts nothing")
        run.complete()
        assertFalse(card.busy)
        card.type("p")
        assertTrue(card.canPress(appBusy = false), "free again once its run ended")
    }

    // ---- over the shared code's real engine ----

    @Test
    fun aWrongPasswordSendsNothingSaysItsLineAndKeepsTheLink() {
        LinkAtApprovalOnEngine.walk().use { at ->
            val host = assertIs<DeviceLinkHost.Approvable>(at.host)
            val before = at.wire.sent.size
            val challenges = at.sentOf(WireRoute.ACCOUNT_CHALLENGE)
            val card = ApproveCard()
            assertEquals(ProofResult.WRONG_PASSWORD, press(at.model, card, host, "not the master password"))
            // The link's own look at the server, on its two-second poll, may go meanwhile; nothing else does.
            assertEquals(emptyList(), at.wire.sent.drop(before).filter { it != WireRoute.DEVICE_LINK_VIEW }, "nothing was sent")
            assertEquals(challenges, at.sentOf(WireRoute.ACCOUNT_CHALLENGE), "no proof was asked for")
            assertEquals(0, at.sentOf(WireRoute.DEVICE_LINK_APPROVE), "no approval was sent")
            assertSame(host, at.host, "the link waits, as it was")
            assertEquals(wrongLine, at.model.saidOn(at.api.snapshot)?.text?.shown())
            assertEmptiedAndFree(card, "a wrong password")
            // The master password then approves the same link, once, with its proof.
            assertEquals(ProofResult.DONE, press(at.model, card, host, LinkAtApprovalOnEngine.STRONG))
            assertEquals(1, at.sentOf(WireRoute.DEVICE_LINK_APPROVE))
            assertIs<DeviceLinkHost.Approved>(at.host)
            assertEquals(emptyList(), at.faults, "nothing went wrong")
        }
    }

    @Test
    fun aRefusedProofEndsTheLinkWithItsOneLineAndDismissAndOffersNoRetry() {
        LinkAtApprovalOnEngine.walk().use { at ->
            val host = assertIs<DeviceLinkHost.Approvable>(at.host)
            at.wire.approvalAnswer = WireResult.Refused(403, WireError(WireErrors.REAUTH_FAILED, WireErrors.REAUTH_FAILED))
            val card = ApproveCard()
            assertEquals(ProofResult.PROOF_REFUSED_LINK_ENDED, press(at.model, card, host, LinkAtApprovalOnEngine.STRONG))
            assertEquals(1, at.sentOf(WireRoute.DEVICE_LINK_APPROVE), "the approval went once")
            val ended = assertIs<DeviceLinkHost.Ended>(at.host, "the link has ended")
            assertEquals(DeviceLinkHostEnd.PROOF_REFUSED, ended.outcome)
            assertNull(at.model.saidOn(at.api.snapshot), "nothing said beside the end")
            assertEmptiedAndFree(card, "a refused proof")
            at.closeNewDevice()
            val refused = UiText.of(CopyKey.DEVICE_LINK_PROOF_REFUSED).shown()
            assertEquals(refused, deviceLinkHostEndText(ended, at.api.retryAfterSeconds()).shown())
            settings(at.model).use { w ->
                assertEquals(1, w.lines().count { it == refused }, "the end's one line: ${w.lines()}")
                val approval = UiText.ph(Placeholder.DEVICE_LINK_APPROVE, host.deviceName, host.platform.wireName).shown()
                assertTrue(w.lines().none { it == why || it == wrongLine || it == approval }, "nothing of the approval is left: ${w.lines()}")
                assertEquals(0, w.presses(addThisDevice).size, "no press that tries again")
                // Under the line, its Dismiss (drawn as Close).
                val refusedBox = assertNotNull(w.bounds(refused))
                val next = assertNotNull(w.pressesBelow(refusedBox.bottom, refusedBox.left).firstOrNull(), "a press under the end's line")
                assertTrue(UiText.ph(Placeholder.DISMISS).shown() in w.namesOf(next), "Dismiss: ${w.namesOf(next)}")
            }
            // Nothing is left to approve: a press of the old card sends nothing more.
            assertEquals(ProofResult.STALE, press(at.model, card, host, LinkAtApprovalOnEngine.STRONG))
            assertEquals(1, at.sentOf(WireRoute.DEVICE_LINK_APPROVE), "nothing more was sent")
            at.model.act { devices.dismissDeviceLink() }
            assertNull(at.host, "Dismiss closes it")
            assertEquals(emptyList(), at.faults, "nothing went wrong")
        }
    }

    @Test
    fun theCardStaysBusyAcrossBothOfTheApprovalsDerivationsOfThePassword() {
        LinkAtApprovalOnEngine.walk().use { at ->
            val host = assertIs<DeviceLinkHost.Approvable>(at.host)
            val card = ApproveCard()
            val seen = ArrayList<Seen>()
            val sends = ArrayList<Pair<WireRoute, Boolean>>()
            val running = AtomicBoolean(false)
            val watching = at.api.observe { s ->
                if (running.get()) {
                    card.type("typed while it runs")
                    synchronized(seen) { seen += Seen(s.busy, card.busy, card.canPress(s.busy), card.typed) }
                }
            }
            at.wire.onSend = { route -> if (running.get()) synchronized(sends) { sends += route to card.busy } }
            card.type(LinkAtApprovalOnEngine.STRONG)
            var answer: ProofResult? = null
            running.set(true)
            val run = assertNotNull(approveDeviceFromCard(at.model, card, host, at.api.snapshot.busy) { answer = it })
            runBlocking { run.join() }
            running.set(false)
            watching.close()
            assertEquals(ProofResult.DONE, answer)
            val during = synchronized(seen) { seen.toList() }
            val busy = during.map { it.appBusy }
            assertTrue(during.indices.any { i -> !during[i].appBusy && during.drop(i + 1).any { it.appBusy } }, "the app is not busy between the two derivations: $busy")
            assertTrue(during.all { it.cardBusy }, "the card is busy at every moment of the approval: $busy")
            assertTrue(during.none { it.canPress }, "no second press at any moment")
            assertTrue(during.all { it.typed.isEmpty() }, "the field takes nothing while it runs")
            val routes = synchronized(sends) { sends.toList() }
            assertTrue(routes.any { it.first == WireRoute.ACCOUNT_CHALLENGE } && routes.any { it.first == WireRoute.DEVICE_LINK_APPROVE }, "$routes")
            assertTrue(routes.all { it.second }, "every request of the approval went while the card was busy: $routes")
            assertFalse(card.busy, "free once it ended")
            assertIs<DeviceLinkHost.Approved>(at.host)
        }
    }

    @Test
    fun aRoadThatStillReachesTheFingerprintApprovalSendsNothing() {
        LinkAtApprovalOnEngine.walk().use { at ->
            val host = assertIs<DeviceLinkHost.Approvable>(at.host)
            val before = at.wire.sent.size
            var answer: ProofResult? = null
            runBlocking {
                at.model.runSaying({ devices.approveWithBiometrics(host, "Add ${LinkAtApprovalOnEngine.NEW_DEVICE} (android)?") }, { deviceLinkApproveLine(it, 0) }) { answer = it }.join()
            }
            assertEquals(ProofResult.BIOMETRICS_NOT_USED, answer)
            assertEquals(emptyList(), at.wire.sent.drop(before).filter { it != WireRoute.DEVICE_LINK_VIEW }, "nothing was sent")
            assertSame(host, at.host, "the link waits, as it was")
            assertEquals(ProofResult.DONE, press(at.model, ApproveCard(), host, LinkAtApprovalOnEngine.STRONG), "the card's password approves it")
            assertEquals(emptyList(), at.faults, "nothing went wrong")
        }
    }

    @Test
    fun aRunWithAMarkerPasswordShowsTheMarkerInNoCapturedLogLine() {
        // Each marker begins with the same rare letters, so a part of either is found too.
        val tag = "Mk7zq"
        val marker = "$tag marker correct horse Battery 9 staple"
        val wrongMarker = "$tag wrong marker"
        val log = java.nio.file.Files.createTempFile("approve-card", ".log").toFile()
        val printed = ByteArrayOutputStream()
        val capture = PrintStream(printed, true, "UTF-8")
        val out = System.out
        val err = System.err
        DesktopDiagnostics.logFileOverride = log
        System.setOut(capture)
        System.setErr(capture)
        try {
            // The window's own logs: the model's faults and the engine's diagnostics both go to the diagnostic log.
            LinkAtApprovalOnEngine.walk(password = marker, faultLog = DesktopDiagnostics::log, diagnostics = TrustSeam.engineDiagnostics).use { at ->
                val host = assertIs<DeviceLinkHost.Approvable>(at.host)
                val card = ApproveCard()
                assertEquals(ProofResult.WRONG_PASSWORD, press(at.model, card, host, wrongMarker))
                at.wire.approvalAnswer = WireResult.Refused(403, WireError(WireErrors.REAUTH_FAILED, WireErrors.REAUTH_FAILED))
                assertEquals(ProofResult.PROOF_REFUSED_LINK_ENDED, press(at.model, card, host, marker))
                // Control: the approval's road writes nothing to the engine's own log, so one line is sent through it.
                assertSame(TrustSeam.engineDiagnostics, at.api.diagnostics, "the engine logs as the window wires it")
                at.api.diagnostics.warn("approve_card_engine_control", "a control line")
            }
            // A fault while approving, its exception naming the password: logged by its kind only.
            val (fake, _, host) = approvable()
            val m = TrustModel(throwingOn(fake), CoroutineScope(Dispatchers.Unconfined), { 0L })
            assertNull(press(m, ApproveCard(), host, marker))
            assertFalse(tag in assertNotNull(m.saidOn(fake.snapshot)).text.shown(), "the line said shows none of it")
        } finally {
            System.setOut(out)
            System.setErr(err)
            DesktopDiagnostics.logFileOverride = null
        }
        val logged = log.readText()
        assertTrue("something went wrong :: IllegalStateException" in logged, "the fault is in the log, so the log was read: $logged")
        assertTrue("engine: approve_card_engine_control" in logged, "control: the engine's own log reaches the log file")
        val captured = listOf("standard output and error" to printed.toString("UTF-8"), "the diagnostic log" to logged)
        for ((where, text) in captured) {
            for (part in listOf(marker, wrongMarker, tag)) assertFalse(part in text, "$where shows no part of a marker")
        }
        log.delete()
    }

    /**
     * The desktop's whole window ([TrustApp]) for [model] in its usual size, read and used as a person does through its
     * semantics: the lines laid out, the presses, the card's password field and typing into it.
     */
    @OptIn(InternalComposeUiApi::class)
    private class Window(model: TrustModel) : AutoCloseable {
        private val width = AcceptPageScene.USUAL_W
        private val height = AcceptPageScene.USUAL_H
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L
        private val platform = object : PlatformContext by PlatformContext.Empty {
            override val windowInfo: androidx.compose.ui.platform.WindowInfo = object : androidx.compose.ui.platform.WindowInfo {
                override val isWindowFocused: Boolean = false

                @androidx.compose.ui.ExperimentalComposeUiApi
                override val containerSize: IntSize = IntSize(width, height)
            }

            override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                    owners += semanticsOwner
                }

                override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                    owners -= semanticsOwner
                }

                override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
            }
        }
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )

        init {
            scene.setContent { AndvariDesktopTheme(ThemeMode.Light) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } } } }
            render()
        }

        /** Draws four frames, 50 ms apart, after every change made on this thread has reached the drawing. */
        fun render() {
            if (!java.awt.EventQueue.isDispatchThread()) java.awt.EventQueue.invokeAndWait {}
            repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
        }

        private fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

        /** Where a node is laid out on the page, scrolled out of sight or not. */
        fun at(n: SemanticsNode): Rect = Rect(n.positionInRoot, n.size.toSize())

        /** Every line laid out on the page (the words drawn, not what a field holds), top to bottom. */
        fun placed(): List<Pair<Rect, String>> {
            render()
            return nodes(merged = false)
                .filter { at(it).let { b -> b.width > 0f && b.height > 0f } }
                .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.takeIf { it.isNotBlank() }?.let { at(n) to it } }
                .sortedBy { it.first.top }
        }

        fun lines(): List<String> = placed().map { it.second }

        fun bounds(words: String): Rect? = placed().firstOrNull { it.second == words }?.first

        /** The words a press shows or is named by. */
        fun namesOf(n: SemanticsNode): List<String> =
            n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

        private fun allPresses(): List<SemanticsNode> {
            render()
            return nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.OnClick) != null }.sortedBy { at(it).top }
        }

        fun presses(words: String): List<SemanticsNode> = allPresses().filter { n -> namesOf(n).any { it == words } }

        /** The presses laid out from [top] down, in the page's column (from [left] rightwards), top to bottom. */
        fun pressesBelow(top: Float, left: Float): List<SemanticsNode> = allPresses().filter { at(it).top >= top && at(it).left >= left - 1f }

        fun dimmed(words: String): Boolean? = presses(words).singleOrNull()?.config?.contains(SemanticsProperties.Disabled)

        /**
         * The press that stands busy for [words]: while it works, a main press draws a spinner named by its words in place
         * of them, so it is the press laid out around that spinner (null when no working spinner is named [words]).
         */
        fun busyPress(words: String): SemanticsNode? {
            render()
            val spinner = nodes(merged = true).firstOrNull { n ->
                n.config.getOrNull(SemanticsProperties.StateDescription) == "working" && words in namesOf(n)
            } ?: return null
            val centre = at(spinner).center
            return allPresses().filter { at(it).contains(centre) }.minByOrNull { at(it).width * at(it).height }
        }

        fun press(words: String) {
            val p = presses(words)
            assertEquals(1, p.size, "one press shows $words: ${lines()}")
            assertNotNull(p.single().config[SemanticsActions.OnClick].action).invoke()
            render()
        }

        /** The approve card's field: the first field that hides what is typed below the card's why line [why]. */
        fun cardField(why: String): SemanticsNode {
            val top = assertNotNull(bounds(why), "the why line: ${lines()}").top
            return assertNotNull(
                nodes(merged = false)
                    .filter { it.config.getOrNull(SemanticsProperties.Password) != null && it.config.getOrNull(SemanticsActions.SetText) != null }
                    .filter { at(it).top > top }
                    .minByOrNull { at(it).top },
                "a password field under the why line: ${lines()}",
            )
        }

        /** What [field] holds as its semantics give it (hidden, one mark per character): empty when nothing is typed. */
        fun typedIn(field: SemanticsNode): String = field.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

        /** Types [text] into [field] in place of what it holds, as a person's typing does, then draws. */
        fun type(field: SemanticsNode, text: String) {
            assertTrue(assertNotNull(field.config[SemanticsActions.SetText].action)(AnnotatedString(text)))
            render()
        }

        override fun close() = scene.close()
    }
}
