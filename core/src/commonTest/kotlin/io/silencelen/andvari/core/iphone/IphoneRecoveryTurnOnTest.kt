package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.OperatorRecoveryWarning
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.RecoveryQuestion
import io.silencelen.andvari.core.app.RecoveryRequestRow
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.fake.FakeAppApi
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

/** Settings' card Recovery: the choice, the warning with its tick and field, Turn on and Keep it private. */
class IphoneRecoveryTurnOnTest {
    /** The engine's recovery, counting every call of the choice and the warning, able to hold, force or fail Turn on. */
    private class Counted(val fake: FakeAppApi, val inner: RecoveryApi) : RecoveryApi by inner {
        val reviews = ArrayList<RecoveryScreen>()
        val turnOns = ArrayList<OperatorRecoveryWarning>()
        val turnOnTicks = ArrayList<Boolean>()
        val turnOnWords = ArrayList<String>()
        val standingAtTurnOn = ArrayList<Boolean>()
        val keeps = ArrayList<OperatorRecoveryWarning>()
        var kits = 0
        var turnOffs = 0
        var cancels = 0
        var gate: CompletableDeferred<Unit>? = null
        var cancelGate: CompletableDeferred<Unit>? = null
        var answer: RecoveryChangeResult? = null
        var fault = false

        override fun reviewOperatorRecovery(screen: RecoveryScreen) {
            reviews += screen
            inner.reviewOperatorRecovery(screen)
        }

        override suspend fun turnOnOperatorRecovery(warning: OperatorRecoveryWarning, understood: Boolean, password: String): RecoveryChangeResult {
            turnOns += warning
            turnOnTicks += understood
            turnOnWords += password
            standingAtTurnOn += fake.snapshot.account?.recovery?.warning === warning
            gate?.await()
            if (fault) throw IllegalStateException("fault")
            return answer ?: inner.turnOnOperatorRecovery(warning, understood, password)
        }

        override fun keepRecoveryPrivate(warning: OperatorRecoveryWarning) {
            keeps += warning
            inner.keepRecoveryPrivate(warning)
        }

        override suspend fun turnOffOperatorRecovery(screen: RecoveryScreen, password: String): RecoveryChangeResult {
            turnOffs++
            return inner.turnOffOperatorRecovery(screen, password)
        }

        override suspend fun makeKit(password: String): RecoveryChangeResult {
            kits++
            return inner.makeKit(password)
        }

        override suspend fun cancelRecoveryRequest(request: RecoveryRequestRow): PlainResult {
            cancels++
            cancelGate?.await()
            return inner.cancelRecoveryRequest(request)
        }

        fun asked(): Int = reviews.size + turnOns.size + keeps.size
    }

    /** The fake, whose snapshot can say busy. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        val counted = Counted(fake, fake.recovery)

        override val recovery: RecoveryApi get() = counted

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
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
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun card(): List<String> = all().map { it.id }.filter { it.startsWith(ROOT) }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)

        fun tap(id: String, typed: Map<String, String> = emptyMap()) {
            press(id).tap.press(typed)
            seen()
        }

        /** The card is open on a private server with a recovery key: the choice stands. */
        fun choice() {
            val server = assertNotNull(api.fake.sessionServer)
            server.kind = ServerKind.PRIVATE_SERVER
            server.recoveryKey = true
            api.fake.publish()
            seen()
            press(SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
            if (OPEN in card()) tap(OPEN)
            assertEquals(IphoneRecoveryRows.Offer.CHOICE, IphoneRecoveryRows.offer(assertNotNull(screen())), "the bed: the choice")
        }

        /** The choice, then its press: the warning stands. */
        fun warning() {
            choice()
            tap(CHOICE)
            assertNotNull(screen()?.warning, "the bed: a warning")
        }

        fun screen(): RecoveryScreen? = api.snapshot.account?.recovery

        /** The number the standing warning's rows carry. */
        fun number(): Long = assertNotNull(card().single { it.startsWith("$TICK.") }.removePrefix("$TICK.").toLongOrNull(), "the bed: a number")

        fun tickRow(n: Long = number()): IphoneRow.Tick = assertIs<IphoneRow.Tick>(row("$TICK.$n"))

        fun tick(on: Boolean, n: Long = number()) {
            screens.form.tick(tickRow(n).tap, on)
            seen()
        }

        fun typed(word: String, n: Long = number()): Map<String, String> = mapOf("$FIELD.$n" to word)
        fun input(n: Long = number()): IphoneRow.Input = assertIs<IphoneRow.Input>(row("$FIELD.$n"))

        fun direct(n: Long, understood: Boolean, word: String) {
            screens.actions.turnOnOperatorRecovery(n, understood, word) {}
            seen()
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun texts(): List<String> = all().flatMap { r -> listOfNotNull(r.id, textOf(r)?.shown()) }
    }

    private companion object {
        const val ROOT = "vault.settings.recovery."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val OPEN = "vault.settings.recovery.open"
        const val SAID = "vault.settings.recovery.said"
        const val WHO = "vault.settings.recovery.who"
        const val CLOSE = "vault.settings.recovery.close"
        const val CANCEL = "vault.settings.recovery.cancel"
        const val NOT_DRAWN = "vault.settings.recovery.notDrawn"
        const val OLD_FIELD = "vault.settings.recovery.password"
        const val TURN_OFF = "vault.settings.recovery.turnOff"
        const val CHOICE = "vault.settings.recovery.choice"
        const val TICK = "vault.settings.recovery.warning.tick"
        const val FIELD = "vault.settings.recovery.warning.password"
        const val TURN_ON = "vault.settings.recovery.warning.turnOn"
        const val KEEP = "vault.settings.recovery.warning.keepPrivate"
        const val SAMPLE_WORD = FakeScenes.PASSWORD
        const val WRONG_WORD = " not the word 7 "

        fun kind(id: String): String = id.removePrefix(ROOT).split('.').filter { part -> part.toLongOrNull() == null }.joinToString(".")

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            else -> null
        }
    }

    private fun built(b: Bed, screen: RecoveryScreen): List<IphoneRow> =
        IphoneRecoveryRows.card(IphoneForm(b.m, null, {}, {}), screen, false, false, false, null, b.screens.actions)

    /** Attack: a not-drawn line under the choice, the field not under it, the choice asking twice, for another screen, while awaited or busy, or where it is not offered. */
    @Test
    fun theChoiceDrawsOnePressWithTheFieldUnderItAndAsksOnce() {
        val b = Bed()
        b.choice()
        val standing = assertNotNull(b.screen())
        val choice = b.press(CHOICE)
        val ids = b.card()
        assertEquals(0, ids.count { it == NOT_DRAWN }, "no quiet not-drawn line")
        assertEquals(ids.indexOf(CHOICE) + 1, ids.indexOf(OLD_FIELD), "the master password directly under the choice, as on Android")
        assertEquals(1, ids.count { it == CHOICE })
        assertEquals(IphonePressStyle.SECOND, choice.style)
        assertEquals(IphoneSentences.line(assertNotNull(standing.question).meOrOperator).shown(), choice.label.shown())
        assertTrue(choice.enabled)
        b.tap(CHOICE)
        assertEquals(1, b.asks.reviews.size, "once")
        assertSame(standing, b.asks.reviews.single(), "the standing screen")
        b.crashes.none()

        // While an ask of the card is awaited.
        val a = Bed()
        a.api.fake.script.someoneAsksOperator(AppPlatform.ANDROID)
        a.seen()
        a.choice()
        val kept = a.press(CHOICE)
        val held = CompletableDeferred<Unit>()
        a.asks.cancelGate = held
        a.tap(assertNotNull(a.card().firstOrNull { it.startsWith("$CANCEL.") }, "the bed: a request"))
        assertTrue(a.m.recoveryAwaited, "the bed: awaited")
        assertFalse(a.press(CHOICE).enabled, "drawn off while awaited")
        kept.tap.press(emptyMap())
        a.screens.actions.openOperatorRecoveryWarning()
        a.seen()
        assertEquals(0, a.asks.reviews.size, "nothing while awaited")
        held.complete(Unit)
        a.seen()
        a.crashes.none()

        // While the engine is busy.
        val e = Bed()
        e.choice()
        val keptBusy = e.press(CHOICE)
        e.api.busy = true
        e.seen()
        val busyCard = IphoneRecoveryRows.card(IphoneForm(e.m, null, {}, {}), assertNotNull(e.screen()), true, false, false, null, e.screens.actions)
        assertFalse(assertIs<IphoneRow.Press>(busyCard.single { it.id == CHOICE }).enabled, "drawn off while busy")
        keptBusy.tap.press(emptyMap())
        e.screens.actions.openOperatorRecoveryWarning()
        e.seen()
        assertEquals(0, e.asks.reviews.size, "nothing while busy")
        e.crashes.none()

        // A direct call where the offer is not the choice: the warning stands, then Turn off is offered.
        val w = Bed()
        w.warning()
        w.screens.actions.openOperatorRecoveryWarning()
        w.seen()
        assertEquals(1, w.asks.reviews.size, "nothing under a warning")
        val o = Bed()
        o.choice()
        assertNotNull(o.api.fake.session).account.whoCanRecover = WhoCanRecover.ME_OR_OPERATOR
        o.api.fake.publish()
        o.seen()
        assertEquals(IphoneRecoveryRows.Offer.TURN_OFF, IphoneRecoveryRows.offer(assertNotNull(o.screen())), "the bed: Turn off")
        assertFalse(CHOICE in o.card())
        o.screens.actions.openOperatorRecoveryWarning()
        o.seen()
        assertEquals(0, o.asks.reviews.size, "nothing where Turn off is offered")
        o.crashes.none()
    }

    /** Attack: a row out of Android's order, a takeover line where the warning has none, a field or press of another kind, or a name reaching an id. */
    @Test
    fun aStandingWarningDrawsAndroidsRowsInAndroidsOrder() {
        val b = Bed()
        val plain = InstanceLabel("Home", "https://home.example", ServerKind.PRIVATE_SERVER, false)
        val hostileName = "Home\nline two\u202E\u200F " + IphoneSentences.key(CopyKey.RECOVERY_TURN_ON).shown()
        val hostile = InstanceLabel(hostileName, "https://home.example", ServerKind.PUBLIC_SERVER, false)
        val tail = listOf("warning.tick", "warning.password", "warning.turnOn", "warning.keepPrivate", "close")
        for (label in listOf(plain, hostile)) for (takeover in listOf(false, true)) {
            val warning = OperatorRecoveryWarning(label, takeover)
            val screen = RecoveryScreen(WhoCanRecover.ONLY_ME, RecoveryQuestion(label, takeover), warning, emptyList())
            val name = "${label.kind} takeover=$takeover"
            val rows = built(b, screen)
            val expected = listOf("title", "who") +
                (if (takeover) listOf("warning.takeover", "warning.takeoverBody") else emptyList()) +
                listOf("warning.title") + warning.paragraphs.map { "warning.p" } + tail
            assertEquals(expected, rows.map { kind(it.id) }, name)
            assertEquals(rows.size, rows.map { it.id }.toSet().size, "$name: no id twice")
            for (r in rows) {
                assertTrue(r.id.startsWith(ROOT), "$name: ${r.id}")
                assertFalse(r.id.contains("Home") || r.id.contains('\n') || r.id.contains('\u202E'), "$name: ${r.id}")
            }
            assertEquals(warning.paragraphs.map { IphoneSentences.line(it).shown() }, rows.filter { kind(it.id) == "warning.p" }.map { assertNotNull(textOf(it)).shown() }, name)
            assertEquals(IphoneSentences.line(warning.title).shown(), rows.single { kind(it.id) == "warning.title" }.let { assertNotNull(textOf(it)).shown() }, name)
            val tick = assertIs<IphoneRow.Tick>(rows.single { kind(it.id) == "warning.tick" })
            assertFalse(tick.on, "$name: the tick starts off")
            assertEquals(IphoneSentences.key(warning.understand).shown(), tick.label.shown(), name)
            val field = assertIs<IphoneRow.Input>(rows.single { kind(it.id) == "warning.password" })
            assertEquals(IphoneInputKind.MASTER_PASSWORD, field.kind, name)
            assertFalse(field.echo, name)
            assertNull(field.returnKey, "$name: no return key")
            assertEquals(IphonePlaceholder.PASSWORD_FIELD, assertIs<IphoneText.Ph>(field.label).placeholder, name)
            val on = assertIs<IphoneRow.Press>(rows.single { kind(it.id) == "warning.turnOn" })
            assertEquals(IphonePressStyle.MAIN, on.style, name)
            assertEquals(IphoneSentences.key(warning.turnOn).shown(), on.label.shown(), name)
            assertEquals(listOf(field.id), on.sends, name)
            assertFalse(on.enabled, "$name: off with the tick off")
            assertFalse(on.busy, name)
            val keep = assertIs<IphoneRow.Press>(rows.single { kind(it.id) == "warning.keepPrivate" })
            assertEquals(IphonePressStyle.QUIET, keep.style, name)
            assertEquals(IphoneSentences.key(warning.keepPrivate).shown(), keep.label.shown(), name)
            assertTrue(keep.enabled, name)
            for (gone in listOf(NOT_DRAWN, OLD_FIELD, TURN_OFF, CHOICE)) assertFalse(rows.any { it.id == gone }, "$name: $gone")
        }

        // In the bed: the standing warning's rows, and the same tick, field and presses once ticked.
        b.warning()
        val n = b.number()
        assertFalse(b.tickRow().on)
        b.tick(true)
        assertTrue(b.tickRow(n).on)
        assertTrue(b.press("$TURN_ON.$n").enabled, "enabled with the tick on")
        assertEquals(CLOSE, b.card().last())
        assertEquals(0, b.asks.turnOns.size + b.asks.keeps.size + b.asks.turnOffs + b.asks.kits)
        b.crashes.none()
    }

    /** Attack: Turn on asking with the tick off, with no word, twice, with another warning, or a field that keeps the word after any end. */
    @Test
    fun turnOnAsksOnceOnlyWithTheTickAndAWord() {
        val b = Bed()
        b.warning()
        val n = b.number()
        val keptOff = b.press("$TURN_ON.$n")
        b.tap("$TURN_ON.$n", b.typed(WRONG_WORD))
        keptOff.tap.press(b.typed(WRONG_WORD))
        b.seen()
        b.direct(n, false, WRONG_WORD)
        assertEquals(0, b.asks.turnOns.size, "the tick off")

        // Ticked, then off again: a press kept from the ticked drawing asks nothing.
        b.tick(true)
        val keptOn = b.press("$TURN_ON.$n")
        b.tick(false)
        keptOn.tap.press(b.typed(WRONG_WORD))
        b.seen()
        assertEquals(0, b.asks.turnOns.size, "the tick off at the tap")

        // Ticked with no word.
        b.tick(true)
        b.tap("$TURN_ON.$n", b.typed(""))
        b.direct(n, true, "")
        assertEquals(0, b.asks.turnOns.size, "no word")
        b.crashes.none()

        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "done" to { _ -> },
            "a wrong word" to { x -> x.asks.answer = RecoveryChangeResult.WRONG_PASSWORD },
            "a fault" to { x -> x.asks.fault = true },
            "a stale answer" to { x -> x.asks.answer = RecoveryChangeResult.STALE },
        )
        for ((road, setUp) in roads) {
            val x = Bed()
            x.warning()
            setUp(x)
            val standing = assertNotNull(x.screen()?.warning)
            val k = x.number()
            x.tick(true)
            val word = if (road == "done") SAMPLE_WORD else WRONG_WORD
            val before = x.input(k).reset
            x.tap("$TURN_ON.$k", x.typed(word, k))
            assertEquals(listOf(word), x.asks.turnOnWords, "$road: once, as typed")
            assertSame(standing, x.asks.turnOns.single(), "$road: the standing warning")
            assertEquals(listOf(true), x.asks.turnOnTicks, road)
            assertEquals(listOf(true), x.asks.standingAtTurnOn, road)
            assertFalse(x.m.recoveryAwaited, "$road: answered")
            if ("$FIELD.$k" in x.card()) assertTrue(x.input(k).reset > before, "$road: the field is emptied")
            for (t in x.texts()) assertFalse(t.contains(word), "$road: the word in $t")
            x.crashes.none()
        }

        // Nothing launched: a press kept from a drawing, tapped once the engine is busy, still empties the field.
        val q = Bed()
        q.warning()
        val m = q.number()
        q.tick(true)
        val kept = q.press("$TURN_ON.$m")
        val before = q.input(m).reset
        q.api.busy = true
        q.seen()
        kept.tap.press(q.typed(WRONG_WORD, m))
        q.seen()
        assertEquals(0, q.asks.turnOns.size, "nothing launched")
        assertTrue(q.input(m).reset > before, "the field is emptied when nothing is launched")
        q.crashes.none()
    }

    /** Attack: a tick or a word set under one warning that counts under a newer one, or a press kept from a gone warning that asks. */
    @Test
    fun aNewerWarningDrawsItsTickOffAndItsFieldEmpty() {
        val b = Bed()
        b.warning()
        val first = b.number()
        b.tick(true)
        val keptOn = b.press("$TURN_ON.$first")
        val keptKeep = b.press("$KEEP.$first")
        b.tap("$KEEP.$first")
        assertEquals(1, b.asks.keeps.size, "the bed: kept private")
        assertTrue(CHOICE in b.card(), "the bed: the choice again")
        b.tap(CHOICE)
        assertNotNull(b.screen()?.warning, "the bed: a newer warning")
        val second = b.number()
        assertNotEquals(first, second, "a newer warning, a new number")
        assertFalse(b.tickRow(second).on, "the newer tick is off")
        assertFalse(b.press("$TURN_ON.$second").enabled, "Turn on drawn off")
        assertFalse(b.card().any { it.endsWith(".$first") }, "no row of the gone warning")
        keptOn.tap.press(mapOf("$FIELD.$first" to WRONG_WORD))
        b.seen()
        keptKeep.tap.press(emptyMap())
        b.seen()
        b.direct(first, true, WRONG_WORD)
        b.screens.actions.closeOperatorRecoveryWarning(first)
        b.seen()
        assertEquals(0, b.asks.turnOns.size, "a Turn on of the gone warning")
        assertEquals(1, b.asks.keeps.size, "a Keep it private of the gone warning")
        b.crashes.none()
    }

    /** Attack: a tick or a word set on an earlier visit of Settings that still counts after Settings is opened again. */
    @Test
    fun aWarningStandingWhenSettingsOpensAgainDrawsANewNumberWithItsTickOff() {
        val b = Bed()
        b.warning()
        val standing = assertNotNull(b.screen()?.warning)
        val first = b.number()
        b.tick(true)
        assertTrue(b.tickRow(first).on, "the bed: ticked")
        val keptOn = b.press("$TURN_ON.$first")
        val keptKeep = b.press("$KEEP.$first")
        assertIs<IphoneRow.Back>(b.row(BACK)).tap.press(emptyMap())
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the bed: Settings left")
        b.press(SETTINGS).tap.press(emptyMap())
        b.seen()
        assertTrue(b.m.settingsOnShow(), "the bed: Settings again")
        if (OPEN in b.card()) b.tap(OPEN)
        assertSame(standing, b.screen()?.warning, "the bed: the same warning stands")
        val second = b.number()
        assertNotEquals(first, second, "a new opening, a new number")
        assertFalse(b.tickRow(second).on, "the tick is off")
        assertFalse(b.press("$TURN_ON.$second").enabled, "Turn on drawn off")
        assertFalse("$FIELD.$first" in b.card(), "the earlier field is gone")
        assertTrue("$FIELD.$second" in b.card(), "a field of its own, empty")
        for (old in listOf(TICK, TURN_ON, KEEP)) assertFalse("$old.$first" in b.card(), "no $old of the earlier visit")
        keptOn.tap.press(mapOf("$FIELD.$first" to SAMPLE_WORD))
        b.seen()
        keptKeep.tap.press(emptyMap())
        b.seen()
        b.direct(first, true, SAMPLE_WORD)
        b.screens.actions.closeOperatorRecoveryWarning(first)
        b.seen()
        assertEquals(0, b.asks.turnOns.size, "a Turn on of the earlier visit asks nothing")
        assertEquals(0, b.asks.keeps.size, "a Keep it private of the earlier visit asks nothing")
        assertSame(standing, b.screen()?.warning, "the warning still stands")
        b.crashes.none()
    }

    /** Attack: a card that says the operator can recover because Turn on answered done while the engine changed nothing. */
    @Test
    fun aDoneThatChangedNothingLeavesTheCardSayingOnlyThePerson() {
        val b = Bed()
        b.warning()
        val n = b.number()
        b.tick(true)
        b.asks.answer = RecoveryChangeResult.DONE
        b.tap("$TURN_ON.$n", b.typed(SAMPLE_WORD, n))
        assertEquals(1, b.asks.turnOns.size, "asked once")
        assertEquals(WhoCanRecover.ONLY_ME, b.screen()?.whoCanRecover, "the bed: the engine unchanged")
        val who = assertIs<IphoneRow.Line>(b.row(WHO))
        assertEquals(IphoneSentences.key(CopyKey.RECOVERY_ONLY_ME).shown(), who.text.shown(), "the card says only the person")
        b.crashes.none()
    }

    /** Attack: Keep it private asking twice, with another warning, or leaving the warning standing. */
    @Test
    fun keepItPrivateAsksOnceAndTheChoiceStandsAgain() {
        val b = Bed()
        b.warning()
        val standing = assertNotNull(b.screen()?.warning)
        val n = b.number()
        val keptOn = b.press("$TURN_ON.$n")
        val keptKeep = b.press("$KEEP.$n")
        b.tap("$KEEP.$n")
        assertSame(standing, b.asks.keeps.single(), "once, with the standing warning")
        assertNull(b.screen()?.warning, "the warning is closed")
        assertTrue(CHOICE in b.card(), "the choice stands again")
        assertFalse(b.card().any { it.startsWith("$ROOT" + "warning.") }, "no warning row")
        keptKeep.tap.press(emptyMap())
        b.seen()
        keptOn.tap.press(b.typed(WRONG_WORD, n))
        b.seen()
        b.screens.actions.closeOperatorRecoveryWarning(n)
        b.seen()
        assertEquals(1, b.asks.keeps.size)
        assertEquals(0, b.asks.turnOns.size)
        b.crashes.none()
    }

    /** Attack: a tap, a kept tap or a direct call that asks while awaited, busy, closed, left, covered or locked. */
    @Test
    fun nothingIsAskedWhereThePressesAreNotOffered() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "the engine busy" to { x -> x.api.busy = true },
            "the card closed" to { x -> x.api.fake.recovery.closeRecovery() },
            "Settings left" to { x -> assertIs<IphoneRow.Back>(x.row(BACK)).tap.press(emptyMap()) },
            "an engine screen over the page" to { x -> x.m.run({ contacts.openContacts() }) },
            "a lock" to { x -> x.screens.actions.lock() },
        )
        for ((road, change) in roads) {
            val x = Bed()
            x.warning()
            val n = x.number()
            x.tick(true)
            val keptOn = x.press("$TURN_ON.$n")
            val keptKeep = x.press("$KEEP.$n")
            change(x)
            keptOn.tap.press(x.typed(SAMPLE_WORD, n))
            keptKeep.tap.press(emptyMap())
            x.screens.actions.turnOnOperatorRecovery(n, true, SAMPLE_WORD) {}
            x.screens.actions.closeOperatorRecoveryWarning(n)
            x.screens.actions.openOperatorRecoveryWarning()
            x.seen()
            assertEquals(1, x.asks.asked(), "$road: only the bed's choice")
            x.crashes.none()
        }

        // While an ask of the card is awaited.
        val a = Bed()
        a.api.fake.script.someoneAsksOperator(AppPlatform.ANDROID)
        a.seen()
        a.warning()
        val n = a.number()
        a.tick(true)
        val keptOn = a.press("$TURN_ON.$n")
        val keptKeep = a.press("$KEEP.$n")
        val held = CompletableDeferred<Unit>()
        a.asks.cancelGate = held
        a.tap(assertNotNull(a.card().firstOrNull { it.startsWith("$CANCEL.") }, "the bed: a request"))
        assertTrue(a.m.recoveryAwaited, "the bed: awaited")
        assertFalse(a.press("$TURN_ON.$n").enabled, "drawn off while awaited")
        assertFalse(a.press("$KEEP.$n").enabled, "drawn off while awaited")
        keptOn.tap.press(a.typed(SAMPLE_WORD, n))
        keptKeep.tap.press(emptyMap())
        a.direct(n, true, SAMPLE_WORD)
        a.screens.actions.closeOperatorRecoveryWarning(n)
        a.seen()
        assertEquals(1, a.asks.asked(), "nothing while awaited")
        held.complete(Unit)
        a.seen()
        a.crashes.none()

        // An awaited Turn on refuses a second one.
        val t = Bed()
        t.warning()
        val k = t.number()
        t.tick(true)
        val gate = CompletableDeferred<Unit>()
        t.asks.gate = gate
        t.asks.answer = RecoveryChangeResult.WRONG_PASSWORD
        val keptTwice = t.press("$TURN_ON.$k")
        t.tap("$TURN_ON.$k", t.typed(WRONG_WORD, k))
        assertTrue(t.m.recoveryAwaited)
        keptTwice.tap.press(t.typed(WRONG_WORD, k))
        t.direct(k, true, WRONG_WORD)
        assertEquals(1, t.asks.turnOns.size, "once while awaited")
        t.lock()
        assertFalse(t.m.recoveryAwaited, "a lock lets the mark go")
        t.direct(k, true, WRONG_WORD)
        assertEquals(1, t.asks.turnOns.size, "nothing while locked")
        gate.complete(Unit)
        t.seen()
        t.crashes.none()
    }

    /** Attack: a result said outside the card or by other words, an id outside the card or twice, a call with no fault row, or a road to a kit. */
    @Test
    fun eachResultIsSaidAsTurnOffSaysItAndEveryIdIsTheCardsOnce() {
        val b = Bed()
        b.warning()
        val n = b.number()
        b.tick(true)
        for (r in RecoveryChangeResult.entries.filter { !it.done }) {
            b.asks.answer = r
            b.tap("$TURN_ON.$n", b.typed(WRONG_WORD, n))
            val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.RECOVERY), "$r: said in the card")
            assertEquals(r, said.result, "$r")
            val line = assertIs<IphoneRow.Line>(b.row(SAID), "$r")
            assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), line.text.shown(), "$r")
            for (t in b.texts()) assertFalse(t.contains(WRONG_WORD), "$r: the word in $t")
        }
        val page = b.all().map { it.id }
        assertEquals(page.size, page.toSet().size, "no id twice")
        for (id in b.card()) assertTrue(id.startsWith(ROOT), id)
        assertEquals(0, b.asks.kits, "no kit")
        assertEquals(0, b.asks.turnOffs, "no Turn off")
        assertNull(b.api.snapshot.account?.kit, "no kit made")
        val table = faultRows.map { it.name }.toSet()
        for (call in listOf("actions.openOperatorRecoveryWarning", "actions.turnOnOperatorRecovery", "actions.closeOperatorRecoveryWarning", "actions.recoveryWarningNumber")) {
            assertTrue(call in table, call)
        }
        b.crashes.none()
    }
}
