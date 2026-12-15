package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.EngineDiagnostics
import io.silencelen.andvari.app.autofill.AutofillDebugLog
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkHostEnd
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CoreLog
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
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
 * The approve card of a device link made on this phone: the master password every time, with the line that says why
 * just above the field, and no fingerprint or face press; each answer said; the field emptied and the typed characters
 * wiped after every answer, a cancel and an error; the card busy for the whole approval, across both of its local
 * derivations of the password; and the password in no log line. On the fake, and over the shared code's real engine.
 */
class DeviceApprovalCardTest {
    private val why = "Adding a device takes your master password, even though andvari is unlocked. That way, someone who picks up your unlocked device can't add one of their own."

    private val wrongLine = "That master password isn't right. The new device is still waiting: try again."

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    /** The approve card as the link's view draws it. */
    private fun cardSource(): String =
        src("DevicesScreens.kt").substringAfter("is DeviceLinkHost.Approvable -> {").substringBefore("is DeviceLinkHost.Approved ->")

    /** The fake's link on this phone, at the approval. */
    private fun approvable(): Triple<FakeAppApi, TrustModel, DeviceLinkHost.Approvable> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.HOST_LINK_TYPE_DIGITS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        val typing = assertIs<DeviceLinkHost.TypeDigits>(assertNotNull(api.snapshot.account).deviceLink)
        m.run({ devices.submitDeviceDigits(typing, api.script.joiningDeviceCode) })
        return Triple(api, m, assertIs(assertNotNull(api.snapshot.account).deviceLink))
    }

    /** [fake], except that its approval throws an exception that names the password it was given. */
    private fun throwingOn(fake: FakeAppApi): AppApi = object : AppApi by fake {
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
        return answer
    }

    private fun said(api: AppApi, m: TrustModel): String? = m.saidIn(api.snapshot, DEVICE_LINK_SECTION)?.text?.shown()

    /** One snapshot the engine handed out while an approval ran, and the card at that moment. */
    private class Seen(val appBusy: Boolean, val cardBusy: Boolean, val canPress: Boolean, val typed: String)

    private fun assertEmptiedAndFree(card: ApproveCard, what: String) {
        assertEquals("", card.typed, "$what: the field is empty")
        assertFalse(card.busy, "$what: the card is free, so its characters were wiped")
    }

    // ---- what the card draws ----

    @Test
    fun theCardAsksForTheMasterPasswordWithItsWhyLineJustAboveTheFieldEveryTimeItShows() {
        val line = assertNotNull(Placeholder.entries.singleOrNull { it.name == "DEVICE_LINK_APPROVE_WHY" }, "the why line is a line of its own")
        assertEquals(why, line.words)
        assertTrue(why.toByteArray(Charsets.UTF_8).contentEquals(line.words?.toByteArray(Charsets.UTF_8)), "byte for byte")
        assertEquals(why, UiText.ph(line).shown(), "drawn with its words")
        val card = cardSource()
        val ask = card.indexOf("Say(UiText.ph(Placeholder.DEVICE_LINK_APPROVE, host.deviceName, host.platform.wireName))")
        val whyAt = card.indexOf("Quiet(UiText.ph(Placeholder.DEVICE_LINK_APPROVE_WHY))")
        val field = card.indexOf("MasterPasswordField(s, card.typed) { card.type(it) }")
        assertTrue(ask >= 0 && whyAt > ask && field > whyAt, "the approval's line, the why line, then the field: $card")
        // Nothing on the card decides whether they are drawn: they stand every time the card shows.
        assertFalse(Regex("""\bif\s*\(|\?\.let|takeIf""").containsMatchIn(card.substring(0, field)), "drawn whenever the card shows")
        // The field carries its label, "Master password".
        assertEquals("Master password", UiText.ph(Placeholder.PASSWORD_FIELD).shown())
        assertTrue("Placeholder.PASSWORD_FIELD" in src("TrustUi.kt").substringAfter("internal fun MasterPasswordField(").substringBefore("\n}\n"))
    }

    @Test
    fun noFingerprintOrFacePressIsDrawnAndNoScreenOfThePhoneReachesThatApproval() {
        for (gone in listOf("DEVICE_LINK_APPROVE_OR_BIOMETRIC", "DEVICE_LINK_APPROVE_BIOMETRIC")) {
            assertNull(Placeholder.entries.singleOrNull { it.name == gone }, "$gone is gone")
        }
        val screens = src("DevicesScreens.kt")
        for (gone in listOf("approveWithBiometrics", "biometricsOffered", "DEVICE_APPROVAL_PROMPT", "deviceApprovalReason")) assertFalse(gone in screens, gone)
        val callers = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" && "approveWithBiometrics" in it.readText() }.map { it.path }.toList()
        assertEquals(emptyList(), callers, "no screen of the phone asks the shared code for that approval")
        val card = cardSource()
        assertEquals(1, Regex("""\bMain\(""").findAll(card).count(), "one press on the card: Add this device")
        assertFalse(Regex("""\b(Second|Quieter)\(""").containsMatchIn(card), "no other press on the card")
    }

    // ---- each answer, the cancel and the errors, on the fake ----

    @Test
    fun aWrongPasswordSaysItsLineKeepsTheLinkAndEmptiesTheField() {
        val (api, m, host) = approvable()
        val card = ApproveCard()
        assertEquals(ProofResult.WRONG_PASSWORD, press(m, card, host, "not the master password"))
        assertSame(host, api.snapshot.account?.deviceLink, "the link waits as it was")
        assertEquals(wrongLine, said(api, m))
        assertEmptiedAndFree(card, "a wrong password")
        assertEquals(ProofResult.DONE, press(m, card, host, FakeScenes.PASSWORD), "the master password then approves it")
        assertIs<DeviceLinkHost.Approved>(api.snapshot.account?.deviceLink)
        assertEmptiedAndFree(card, "approved")
    }

    @Test
    fun eachAnswerIsSaidAndLeavesTheFieldEmptyAndTheCardFree() {
        // Too many requests: the link ends, and its end says so with the wait; nothing is said in place beside it.
        run {
            val (api, m, host) = approvable()
            api.script.linkTooMany = true
            val card = ApproveCard()
            assertEquals(ProofResult.RATE_LIMITED, press(m, card, host, FakeScenes.PASSWORD))
            val ended = assertIs<DeviceLinkHost.Ended>(api.snapshot.account?.deviceLink)
            val wait = api.retryAfterSeconds()
            assertTrue(wait > 0, "the wait is kept")
            val lines = hostEndedLines(ended, wait).map { it.shown() }
            assertEquals(1, lines.size, "one line: $lines")
            assertTrue(OutcomeWords.waitLength(wait).shown() in lines.single(), "with the wait: $lines")
            assertEmptiedAndFree(card, "too many requests")
        }
        // Failed (nothing sent), stale (the link was overtaken), unreachable: each said in place, with words.
        for (r in listOf(ProofResult.FAILED, ProofResult.STALE, ProofResult.UNREACHABLE)) {
            val (api, m, host) = approvable()
            api.script.forceNext(r)
            val card = ApproveCard()
            assertEquals(r, press(m, card, host, FakeScenes.PASSWORD))
            val line = assertNotNull(m.saidIn(api.snapshot, DEVICE_LINK_SECTION), "$r: said in place").text
            assertEquals(deviceLinkProofWords(r, 0)?.shown(), line.shown(), "$r")
            assertFalse(WalkPrint.isBare(line) || line.isPlaceholder, "$r: a line with words: ${line.shown()}")
            assertSame(host, api.snapshot.account?.deviceLink, "$r: nothing was approved; the link waits")
            assertEmptiedAndFree(card, "$r")
        }
    }

    @Test
    fun aCancelEmptiesTheFieldAndEndsTheLink() {
        val (api, m, _) = approvable()
        val card = ApproveCard()
        card.type("half typed")
        cancelDeviceLinkFromCard(m, card)
        assertEquals("", card.typed)
        assertEquals(DeviceLinkHostEnd.CANCELLED, assertIs<DeviceLinkHost.Ended>(api.snapshot.account?.deviceLink).outcome)
        val view = src("DevicesScreens.kt").substringAfter("internal fun DeviceLinkHostView(")
        assertTrue("Quieter(cancel, enabled = !s.busy && !card.busy) { cancelDeviceLinkFromCard(model, card) }" in view, "Cancel is off while an approval runs")
        assertTrue("DisposableEffect(card) { onDispose { card.clear() } }" in view, "the field is emptied when the card goes")
        assertTrue("approveDeviceFromCard(model, card, host, s.busy)" in cardSource(), "the press is the card's")
    }

    @Test
    fun aFaultOrALockDuringTheApprovalEmptiesTheFieldAndFreesTheCard() {
        // A fault of the shared code: said in place as something that went wrong, and nothing of it is shown.
        val (fake, _, host) = approvable()
        val m = TrustModel(throwingOn(fake), CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        val card = ApproveCard()
        assertNull(press(m, card, host, FakeScenes.PASSWORD), "no answer: a fault")
        val fault = assertNotNull(m.saidIn(fake.snapshot, DEVICE_LINK_SECTION), "said in place")
        assertNull(fault.result)
        assertFalse(FakeScenes.PASSWORD in fault.text.shown())
        assertEmptiedAndFree(card, "a fault")

        // A lock while the approval waits: nothing is approved, the lock says so, and the card is free.
        val (api, m2, host2) = approvable()
        api.script.holdNext()
        val held = ApproveCard().also { it.type(FakeScenes.PASSWORD) }
        val run = assertNotNull(approveDeviceFromCard(m2, held, host2, api.snapshot.busy))
        assertTrue(api.script.holding, "the approval waits")
        assertTrue(held.busy, "the card is busy while it waits")
        assertEquals("", held.typed, "the field was emptied at the press")
        m2.act { lock() }
        api.script.releaseHold()
        runBlocking { run.join() }
        m2.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertNull(api.snapshot.account?.deviceLink?.takeIf { it is DeviceLinkHost.Approved }, "nothing was approved")
        assertEquals(Placeholder.LOCK_OVERTOOK, assertIs<UiText.Ph>(assertNotNull(m2.saidOn(api.snapshot)).text).placeholder, "the lock, not a failure")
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
            assertEquals(wrongLine, said(at.api, at.model))
            assertEmptiedAndFree(card, "a wrong password")
            // The master password then approves the same link, once, with its proof.
            assertEquals(ProofResult.DONE, press(at.model, card, host, LinkAtApprovalOnEngine.STRONG))
            assertEquals(1, at.sentOf(WireRoute.DEVICE_LINK_APPROVE))
            assertIs<DeviceLinkHost.Approved>(at.host)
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
            // Exactly one line: the end's own. Nothing is said in place beside it.
            assertEquals(listOf(UiText.of(CopyKey.DEVICE_LINK_PROOF_REFUSED).shown()), hostEndedLines(ended, at.api.retryAfterSeconds()).map { it.shown() })
            assertNull(at.model.saidOn(at.api.snapshot), "nothing said beside the end")
            assertEmptiedAndFree(card, "a refused proof")
            // The ended card: its line and Dismiss; no Cancel and no press that tries again.
            assertFalse(deviceLinkRunning(ended), "the link is over: no Cancel")
            val endedCard = src("DevicesScreens.kt").substringAfter("is DeviceLinkHost.Ended -> {").substringBefore("\n        }\n")
            assertEquals(1, Regex("""\b(Main|Second|Quieter)\(""").findAll(endedCard).count(), "one press: $endedCard")
            assertTrue("Main(UiText.ph(Placeholder.DISMISS)" in endedCard)
            assertFalse("approve" in endedCard.lowercase(), "nothing approves from the ended card")
            assertFalse("SaidIn(" in endedCard, "the ended card draws no line said in place beside its own")
            // Nothing is left to approve: a press of the old card sends nothing more.
            assertEquals(ProofResult.STALE, press(at.model, card, host, LinkAtApprovalOnEngine.STRONG))
            assertEquals(1, at.sentOf(WireRoute.DEVICE_LINK_APPROVE), "nothing more was sent")
            at.model.act { devices.dismissDeviceLink() }
            assertNull(at.host, "Dismiss closes it")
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
    fun aRoadThatStillReachesTheFingerprintApprovalSendsNothingAndShowsNoPrompt() {
        LinkAtApprovalOnEngine.walk(quickUnlock = true).use { at ->
            val host = assertIs<DeviceLinkHost.Approvable>(at.host)
            assertTrue(host.biometricsOffered, "quick unlock is on here")
            val before = at.wire.sent.size
            val prompts = at.wrap.prompts
            val confirms = at.wrap.confirmPrompts
            var answer: ProofResult? = null
            runBlocking {
                at.model.runIn(DEVICE_LINK_SECTION, { devices.approveWithBiometrics(host, "Add ${LinkAtApprovalOnEngine.NEW_DEVICE} (android)?") }, { deviceLinkProofWords(it, 0) }) { answer = it }.join()
            }
            assertEquals(ProofResult.BIOMETRICS_NOT_USED, answer)
            assertEquals(emptyList(), at.wire.sent.drop(before).filter { it != WireRoute.DEVICE_LINK_VIEW }, "nothing was sent")
            assertEquals(prompts, at.wrap.prompts, "no prompt")
            assertEquals(confirms, at.wrap.confirmPrompts, "no confirmation prompt")
            assertSame(host, at.host, "the link waits, as it was")
            assertEquals(ProofResult.DONE, press(at.model, ApproveCard(), host, LinkAtApprovalOnEngine.STRONG), "the card's password approves it")
        }
    }

    @Test
    fun aRunWithAMarkerPasswordShowsTheMarkerInNoCapturedLogLine() {
        // Each marker begins with the same rare letters, so a part of either is found too.
        val tag = "Mk7zq"
        val marker = "$tag marker correct horse Battery 9 staple"
        val wrongMarker = "$tag wrong marker"
        val dir = Files.createTempDirectory("approve-card-log").toFile()
        val phoneLog = EngineDiagnostics.sink(dir, { true })
        val coreLines = ArrayList<String>()
        val diagnostics = CoreLog { event, detail ->
            synchronized(coreLines) { coreLines += "$event $detail" }
            phoneLog.warn(event, detail)
        }
        val printed = ByteArrayOutputStream()
        val capture = PrintStream(printed, true, "UTF-8")
        val out = System.out
        val err = System.err
        System.setOut(capture)
        System.setErr(capture)
        try {
            LinkAtApprovalOnEngine.walk(password = marker, diagnostics = diagnostics).use { at ->
                val host = assertIs<DeviceLinkHost.Approvable>(at.host)
                val card = ApproveCard()
                assertEquals(ProofResult.WRONG_PASSWORD, press(at.model, card, host, wrongMarker))
                at.wire.approvalAnswer = WireResult.Refused(403, WireError(WireErrors.REAUTH_FAILED, WireErrors.REAUTH_FAILED))
                assertEquals(ProofResult.PROOF_REFUSED_LINK_ENDED, press(at.model, card, host, marker))
                // Control: the approval's road writes nothing to the engine's own log, so one line is sent through it.
                assertSame(diagnostics, at.api.diagnostics, "the engine logs to the capture")
                at.api.diagnostics.warn("approve_card_engine_control", "a control line")
            }
            // A fault while approving, its exception naming the password: said in place, logged nowhere.
            val (fake, _, host) = approvable()
            val m = TrustModel(throwingOn(fake), CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
            assertNull(press(m, ApproveCard(), host, marker))
            assertFalse(tag in assertNotNull(m.saidIn(fake.snapshot, DEVICE_LINK_SECTION)).text.shown(), "the line said shows none of it")
            // Controls: a line printed and a line noted reach their captures, so a capture without a marker logged none.
            System.err.println("approve card capture control")
            phoneLog.warn("approve_card_control", "")
        } finally {
            System.setOut(out)
            System.setErr(err)
        }
        AutofillDebugLog.awaitWrites()
        val ring = AutofillDebugLog.ringFileIn(dir).takeIf { it.exists() }?.readText().orEmpty()
        assertTrue("approve card capture control" in printed.toString("UTF-8"), "control: standard error is captured")
        assertTrue("approve_card_control" in ring, "control: the phone's technical log is written, debugging on: $ring")
        val logged = synchronized(coreLines) { coreLines.joinToString("\n") }
        assertTrue("approve_card_engine_control a control line" in logged, "control: the engine's own log reaches the capture")
        val captured = listOf(
            "standard output and error" to printed.toString("UTF-8"),
            "the shared code's diagnostics" to logged,
            "the phone's technical log, debugging on" to ring,
        )
        for ((where, text) in captured) {
            for (part in listOf(marker, wrongMarker, tag)) assertFalse(part in text, "$where shows no part of a marker")
        }
        dir.deleteRecursively()
    }
}
