package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.OperatorRecoveryWarning
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.RecoveryQuestion
import io.silencelen.andvari.core.app.RecoveryRequestRow
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.content.FakeVaultContent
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Settings' card Recovery: the one field with Turn off and Make a new kit, what they ask, and what they never reach. */
class IphoneRecoveryChangeTest {
    /** The engine's recovery, counting every call, able to hold, force or fail the two changes. */
    private class Counted(val fake: FakeAppApi, val inner: RecoveryApi) : RecoveryApi by inner {
        val turnOffScreens = ArrayList<RecoveryScreen>()
        val turnOffWords = ArrayList<String>()
        val standingAtTurnOff = ArrayList<Boolean>()
        val kitWords = ArrayList<String>()
        var cancels = 0
        var forbidden = 0
        var gate: CompletableDeferred<Unit>? = null
        var answer: RecoveryChangeResult? = null
        var fault = false

        /** As the real engine answers a refused new kit: the kit's page stands at not made, and this result is answered. */
        var notMadeThen: RecoveryChangeResult? = null

        override suspend fun turnOffOperatorRecovery(screen: RecoveryScreen, password: String): RecoveryChangeResult {
            turnOffScreens += screen
            turnOffWords += password
            standingAtTurnOff += fake.snapshot.account?.recovery === screen
            gate?.await()
            if (fault) throw IllegalStateException("fault-$password")
            return answer ?: inner.turnOffOperatorRecovery(screen, password)
        }

        override suspend fun makeKit(password: String): RecoveryChangeResult {
            kitWords += password
            gate?.await()
            if (fault) throw IllegalStateException("fault-$password")
            notMadeThen?.let { r ->
                fake.script.kitCommitFails = true
                inner.makeKit(FakeScenes.PASSWORD)
                return r
            }
            return answer ?: inner.makeKit(password)
        }

        override suspend fun cancelRecoveryRequest(request: RecoveryRequestRow): PlainResult {
            cancels++
            return inner.cancelRecoveryRequest(request)
        }

        override fun reviewOperatorRecovery(screen: RecoveryScreen) {
            forbidden++
            inner.reviewOperatorRecovery(screen)
        }

        override suspend fun turnOnOperatorRecovery(warning: OperatorRecoveryWarning, understood: Boolean, password: String): RecoveryChangeResult {
            forbidden++
            return inner.turnOnOperatorRecovery(warning, understood, password)
        }

        override fun keepRecoveryPrivate(warning: OperatorRecoveryWarning) {
            forbidden++
            inner.keepRecoveryPrivate(warning)
        }

        fun asked(): Int = turnOffWords.size + kitWords.size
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
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun input(): IphoneRow.Input = assertIs<IphoneRow.Input>(row(FIELD), FIELD)

        fun tap(id: String, typed: Map<String, String> = emptyMap()) {
            press(id).tap.press(typed)
            seen()
        }

        fun open() {
            press(SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun openCard() {
            if (!m.settingsOnShow()) open()
            if (OPEN in card()) tap(OPEN)
            assertTrue(TITLE in card(), "the bed: the card is open: ${card()}")
        }

        /** The account can be recovered by the operator too, and the card is open. */
        fun operator() {
            assertNotNull(api.fake.session).account.whoCanRecover = WhoCanRecover.ME_OR_OPERATOR
            publish()
            openCard()
            assertEquals(WhoCanRecover.ME_OR_OPERATOR, screen()?.whoCanRecover, "the bed: you or the operator")
        }

        fun onlyYou() {
            assertNotNull(api.fake.session).account.whoCanRecover = WhoCanRecover.ONLY_ME
            publish()
            assertEquals(WhoCanRecover.ONLY_ME, screen()?.whoCanRecover, "the bed: only you")
        }

        fun warning() {
            val server = assertNotNull(api.fake.sessionServer)
            server.kind = ServerKind.PRIVATE_SERVER
            server.recoveryKey = true
            publish()
            api.fake.recovery.reviewOperatorRecovery(assertNotNull(screen()))
            seen()
            assertNotNull(screen()?.warning, "the bed: a warning")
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

        fun over() {
            m.run({ contacts.openContacts() })
            seen()
            assertNotNull(api.snapshot.account?.contacts, "the bed: contacts over Settings")
        }

        fun gone() {
            api.contacts.closeContacts()
            seen()
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun publish() {
            api.fake.publish()
            seen()
        }

        fun screen(): RecoveryScreen? = api.snapshot.account?.recovery

        fun turnOffDirect(word: String) {
            screens.actions.turnOffOperatorRecovery(word) {}
            seen()
        }

        fun makeKitDirect(word: String) {
            screens.actions.makeRecoveryKit(word) {}
            seen()
        }

        /** Every text drawn now, ids included. */
        fun texts(): List<String> = all().flatMap { r -> listOfNotNull(r.id, textOf(r)?.shown()) }
    }

    private companion object {
        const val ROOT = "vault.settings.recovery."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val OPEN = "vault.settings.recovery.open"
        const val SAID = "vault.settings.recovery.said"
        const val TITLE = "vault.settings.recovery.title"
        const val CANCEL = "vault.settings.recovery.cancel"
        const val CLOSE = "vault.settings.recovery.close"
        const val NOT_DRAWN = "vault.settings.recovery.notDrawn"
        const val NOTE = "vault.settings.recovery.turnOffNote"
        const val FIELD = "vault.settings.recovery.password"
        const val TURN_OFF = "vault.settings.recovery.turnOff"
        const val KIT_VOIDS = "vault.settings.recovery.kitVoids"
        const val MAKE_KIT = "vault.settings.recovery.makeKit"
        const val KIT_PAGE = "vault.kit."
        const val NOT_MADE = "vault.kit.notMade"
        const val NOT_MADE_LINE = "vault.kit.notMadeSaid"
        const val KIT_RETRY = "vault.kit.retry"
        const val KIT_FIELD = "vault.kit.password"
        const val FRAME_SAID = "frame.said"
        const val SAMPLE_WORD = FakeScenes.PASSWORD
        const val WRONG_WORD = " not the word 7 "
        const val DAY_MS = 86_400_000L

        fun label(kind: ServerKind = ServerKind.PRIVATE_SERVER): InstanceLabel = InstanceLabel("Home", "https://home.example", kind, false)

        fun request(id: String): RecoveryRequestRow =
            RecoveryRequestRow(id, OperatorHelpStage.HOLDING, 1_800_000_000_000L, 1_800_000_000_000L, 1_800_000_000_000L + 7 * DAY_MS, AppPlatform.WINDOWS)

        /** The kind of a row of the card: its id with the card's root and every number dropped. */
        fun kind(id: String): String = id.removePrefix(ROOT).split('.').filter { part -> part.toLongOrNull() == null }.joinToString(".")

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            else -> null
        }

        fun typed(word: String): Map<String, String> = mapOf(FIELD to word)
    }

    private fun built(b: Bed, screen: RecoveryScreen, awaited: Boolean = false, appBusy: Boolean = false): List<IphoneRow> =
        IphoneRecoveryRows.card(IphoneForm(b.m, null, {}, {}), screen, appBusy, false, awaited, null, b.screens.actions)

    /** Attack: a row out of Android's order, the not-drawn line where Android draws what is built, Turn off for only you, or a field under a warning. */
    @Test
    fun theCardDrawsAndroidsRowsForEachOffer() {
        val b = Bed()
        val l = label()
        val req = request("r-1")
        val withField = listOf("password", "kitVoids", "makeKit", "close")
        val withTurnOff = listOf("turnOffNote", "password", "turnOff", "kitVoids", "makeKit", "close")
        val cases = listOf(
            Triple("only you", RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, emptyList()), listOf("title", "who") + withField),
            Triple("you or the operator", RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, null, null, emptyList()), listOf("title", "who") + withTurnOff),
            Triple("you or the operator, with a question", RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, RecoveryQuestion(l, false), null, emptyList()), listOf("title", "who") + withTurnOff),
            Triple("a choice", RecoveryScreen(WhoCanRecover.ONLY_ME, RecoveryQuestion(l, false), null, emptyList()), listOf("title", "who", "choice") + withField),
            Triple(
                "a choice under a takeover",
                RecoveryScreen(WhoCanRecover.ONLY_ME, RecoveryQuestion(l, true), null, emptyList()),
                listOf("title", "takeover.title", "takeover.body", "who", "choice") + withField,
            ),
            Triple("a warning", RecoveryScreen(WhoCanRecover.ONLY_ME, RecoveryQuestion(l, true), OperatorRecoveryWarning(l, true), emptyList()), listOf("title", "who", "warning.takeover", "warning.takeoverBody", "warning.title", "warning.p", "warning.tick", "warning.password", "warning.turnOn", "warning.keepPrivate", "close")),
            Triple("a warning for you or the operator", RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, RecoveryQuestion(l, false), OperatorRecoveryWarning(l, false), emptyList()), listOf("title", "who", "warning.title", "warning.p", "warning.tick", "warning.password", "warning.turnOn", "warning.keepPrivate", "close")),
            Triple("you or the operator, with a request", RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, null, null, listOf(req)), listOf("title", "who", "alert", "request", "cancel") + withTurnOff),
        )
        for ((name, screen, kinds) in cases) {
            val rows = built(b, screen)
            assertEquals(kinds, rows.map { kind(it.id) }, name)
            for (r in rows) assertTrue(r.id.startsWith(ROOT), "$name: ${r.id}")
            assertEquals(0, rows.count { it.id == NOT_DRAWN }, "$name: no not-drawn line")
            rows.singleOrNull { it.id == NOTE }?.let { line ->
                val note = assertIs<IphoneRow.Line>(line)
                assertEquals(IphoneLineLook.QUIET, note.look, name)
                assertEquals(IphoneSentences.key(CopyKey.RECOVERY_TURN_OFF_NOTE).shown(), note.text.shown(), name)
            }
            val changes = screen.warning == null
            val offered = changes && screen.whoCanRecover == WhoCanRecover.ME_OR_OPERATOR
            assertEquals(changes, rows.any { it.id == FIELD }, "$name: the field stands with no warning, as on Android")
            assertEquals(changes, rows.any { it.id == MAKE_KIT }, name)
            assertEquals(offered, rows.any { it.id == TURN_OFF }, name)
            if (!changes) continue
            val field = assertIs<IphoneRow.Input>(rows.single { it.id == FIELD }, name)
            assertEquals(IphoneInputKind.MASTER_PASSWORD, field.kind, name)
            assertFalse(field.echo, "$name: never echoed")
            assertEquals(IphonePlaceholder.PASSWORD_FIELD, assertIs<IphoneText.Ph>(field.label).placeholder, name)
            assertNull(field.returnKey, "$name: no return key")
            val voids = assertIs<IphoneRow.Line>(rows.single { it.id == KIT_VOIDS }, name)
            assertEquals(IphoneLineLook.QUIET, voids.look, name)
            assertEquals(IphoneSentences.key(CopyKey.KIT_NEW_VOIDS_OLD).shown(), voids.text.shown(), name)
            val make = assertIs<IphoneRow.Press>(rows.single { it.id == MAKE_KIT }, name)
            assertEquals(IphonePressStyle.SECOND, make.style, name)
            assertEquals(IphonePlaceholder.KIT_AFTER_MOVE_MAKE, assertIs<IphoneText.Ph>(make.label).placeholder, name)
            assertEquals(listOf(FIELD), make.sends, name)
            assertTrue(make.enabled, name)
            for (flag in listOf(true to false, false to true)) {
                val drawn = built(b, screen, awaited = flag.first, appBusy = flag.second)
                for (id in listOf(TURN_OFF, MAKE_KIT)) drawn.singleOrNull { it.id == id }?.let { assertFalse(assertIs<IphoneRow.Press>(it).enabled, "$name: $id off while awaited or busy") }
            }
            if (!offered) continue
            val off = assertIs<IphoneRow.Press>(rows.single { it.id == TURN_OFF }, name)
            assertEquals(IphonePressStyle.SECOND, off.style, name)
            assertEquals(IphonePlaceholder.TURN_OFF, assertIs<IphoneText.Ph>(off.label).placeholder, name)
            assertEquals(listOf(FIELD), off.sends, name)
            assertTrue(off.enabled, name)
        }
        assertEquals(0, b.asks.asked() + b.asks.forbidden)
        b.crashes.none()
    }

    /** Attack: Turn off sending another screen, a changed word, asking twice, or a field that keeps the word after any end. */
    @Test
    fun turnOffAsksOnceWithTheStandingScreenAndTheWordAsTyped() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "done" to { _ -> },
            "a wrong word" to { x -> x.asks.answer = RecoveryChangeResult.WRONG_PASSWORD },
            "a fault" to { x -> x.asks.fault = true },
            "a stale answer" to { x -> x.asks.answer = RecoveryChangeResult.STALE },
        )
        for ((road, setUp) in roads) {
            val x = Bed()
            x.operator()
            setUp(x)
            val standing = assertNotNull(x.screen())
            val word = if (road == "done") SAMPLE_WORD else WRONG_WORD
            val before = x.input().reset
            x.tap(TURN_OFF, typed(word))
            assertEquals(listOf(word), x.asks.turnOffWords, "$road: once, as typed")
            assertSame(standing, x.asks.turnOffScreens.single(), "$road: the standing screen")
            assertEquals(listOf(true), x.asks.standingAtTurnOff, road)
            assertEquals(0, x.asks.kitWords.size, road)
            assertFalse(x.m.recoveryAwaited, "$road: answered")
            if (road == "done") {
                assertEquals(WhoCanRecover.ONLY_ME, x.screen()?.whoCanRecover, "the bed: turned off")
                assertFalse(TURN_OFF in x.card(), "only you: no Turn off")
            }
            assertTrue(x.input().reset > before, "$road: the field is emptied")
            for (t in x.texts()) assertFalse(t.contains(word), "$road: the word in $t")
            x.crashes.none()
        }
    }

    /** Attack: a typed word and a return in the field, or any other press of the card, that reaches the engine's new kit. */
    @Test
    fun theFieldHasNoReturnKeyAndNoOtherPressMakesAKit() {
        val flavours = listOf<Pair<String, (Bed) -> Unit>>(
            "only you" to { x -> x.openCard() },
            "you or the operator" to { x -> x.operator() },
            "a choice" to { x ->
                val server = assertNotNull(x.api.fake.sessionServer)
                server.kind = ServerKind.PRIVATE_SERVER
                server.recoveryKey = true
                x.publish()
                x.openCard()
            },
            "a warning" to { x ->
                x.openCard()
                x.warning()
            },
        )
        for ((name, setUp) in flavours) {
            val x = Bed()
            setUp(x)
            val inputs = x.all().filterIsInstance<IphoneRow.Input>().filter { it.id == FIELD }
            for (input in inputs.take(2)) assertNull(input.returnKey, "$name: no return key")
            x.asks.answer = RecoveryChangeResult.WRONG_PASSWORD
            for (p in x.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(ROOT) && it.id != CLOSE && it.id != MAKE_KIT }.take(10)) {
                p.tap.press(typed(WRONG_WORD))
                x.seen()
            }
            x.turnOffDirect(WRONG_WORD)
            assertEquals(0, x.asks.kitWords.size, "$name: no kit asked")
            assertNull(x.api.snapshot.account?.kit, "$name: no kit made")
            x.crashes.none()
        }
    }

    /** Attack: an empty word that asks, a second ask while one is awaited, or a mark that outlives an answer, a fault or a lock. */
    @Test
    fun anEmptyWordOrAnAwaitedAskAsksNothing() {
        val b = Bed()
        b.operator()
        b.tap(TURN_OFF, typed(""))
        b.turnOffDirect("")
        assertEquals(0, b.asks.asked(), "an empty word")
        b.crashes.none()

        for (first in listOf(TURN_OFF)) {
            val x = Bed()
            x.api.fake.script.someoneAsksOperator(AppPlatform.ANDROID)
            x.seen()
            x.operator()
            val cancel = assertNotNull(x.card().firstOrNull { kind(it) == "cancel" && it.startsWith(CANCEL) }, "the bed: a request")
            val keptOff = x.press(TURN_OFF)
            val gate = CompletableDeferred<Unit>()
            x.asks.gate = gate
            x.asks.answer = RecoveryChangeResult.WRONG_PASSWORD
            x.tap(first, typed(WRONG_WORD))
            assertEquals(1, x.asks.asked(), first)
            assertTrue(x.m.recoveryAwaited, "$first: awaited")
            assertFalse(x.press(TURN_OFF).enabled, "$first: drawn off")
            x.tap(TURN_OFF, typed(WRONG_WORD))
            keptOff.tap.press(typed(WRONG_WORD))
            x.tap(cancel)
            x.turnOffDirect(WRONG_WORD)
            x.screens.actions.cancelRecoveryRequest(1L) {}
            x.seen()
            assertEquals(1, x.asks.asked(), "$first: nothing more while awaited")
            assertEquals(0, x.asks.cancels, "$first: no cancel while awaited")
            gate.complete(Unit)
            x.seen()
            assertFalse(x.m.recoveryAwaited, "$first: answered")
            x.asks.gate = null

            // After an answer.
            x.tap(first, typed(WRONG_WORD))
            assertEquals(2, x.asks.asked(), "$first: again after an answer")

            // After a fault.
            x.asks.fault = true
            x.tap(first, typed(WRONG_WORD))
            x.asks.fault = false
            assertFalse(x.m.recoveryAwaited, "$first: a fault")
            x.tap(first, typed(WRONG_WORD))
            assertEquals(4, x.asks.asked(), "$first: again after a fault")

            // After a lock while awaited.
            val held = CompletableDeferred<Unit>()
            x.asks.gate = held
            x.tap(first, typed(WRONG_WORD))
            assertTrue(x.m.recoveryAwaited, "$first: awaited again")
            x.lock()
            assertFalse(x.m.recoveryAwaited, "$first: a lock lets the mark go")
            keptOff.tap.press(typed(WRONG_WORD))
            x.turnOffDirect(WRONG_WORD)
            assertEquals(5, x.asks.asked(), "$first: nothing while locked")
            held.complete(Unit)
            x.asks.gate = null
            x.seen()
            x.unlock()
            x.openCard()
            x.tap(first, typed(WRONG_WORD))
            assertEquals(6, x.asks.asked(), "$first: again after a lock")
            x.crashes.none()
        }
    }

    /** Attack: a direct call that asks where the press is not offered, or a kept Turn off that asks after the screen says only you. */
    @Test
    fun aDirectCallAsksNothingWhereThePressIsNotOffered() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "the card closed" to { x ->
                x.tap(CLOSE)
                assertNull(x.screen(), "the bed: closed")
            },
            "not offered" to { x ->
                x.fakeContent().stopAtJump()
                x.seen()
                assertEquals(emptyList(), x.card(), "the bed: not offered")
            },
            "Settings not drawn" to { x ->
                x.back()
                assertFalse(x.m.settingsOnShow(), "the bed: Settings left")
            },
            "an engine screen over the vault's pages" to { x -> x.over() },
            "a page over Settings" to { x ->
                x.screens.actions.openExport(ExportKind.CSV) {}
                x.seen()
                assertNotNull(x.fakeContent().state.exporting, "the bed: an export over the page")
            },
            "the engine busy" to { x ->
                x.api.busy = true
                x.seen()
            },
            "a warning" to { x ->
                x.onlyYou()
                x.warning()
            },
            "only you" to { x -> x.onlyYou() },
        )
        for ((road, change) in roads) {
            val x = Bed()
            x.operator()
            change(x)
            x.turnOffDirect(SAMPLE_WORD)
            assertEquals(0, x.asks.asked(), road)
            x.crashes.none()
        }

        // A Turn off kept from a drawing, tapped after the screen says only you; and the same press drawn now asks.
        val k = Bed()
        k.operator()
        val kept = k.press(TURN_OFF)
        k.onlyYou()
        assertFalse(TURN_OFF in k.card(), "only you: no Turn off drawn")
        kept.tap.press(typed(SAMPLE_WORD))
        k.seen()
        assertEquals(0, k.asks.asked(), "a kept Turn off")
        k.operator()
        k.asks.answer = RecoveryChangeResult.WRONG_PASSWORD
        k.turnOffDirect(WRONG_WORD)
        assertEquals(1, k.asks.asked(), "the bed: a direct call asks where the press is offered")
        k.crashes.none()
    }

    /** Attack: a result said by its words, outside the card, or the typed word in a said line or a fault's text. */
    @Test
    fun eachResultIsSaidInTheCardByItsKey() {
        for (press in listOf(TURN_OFF)) {
            val b = Bed()
            b.operator()
            for (r in RecoveryChangeResult.entries.filter { !it.done }) {
                b.asks.answer = r
                b.tap(press, typed(WRONG_WORD))
                val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.RECOVERY), "$press $r: said in the card")
                assertEquals(r, said.result, "$press $r")
                val line = assertIs<IphoneRow.Line>(b.row(SAID), "$press $r")
                assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), line.text.shown(), "$press $r")
                for (t in b.texts()) assertFalse(t.contains(WRONG_WORD), "$press $r: the word in $t")
            }
            b.asks.answer = null
            b.asks.fault = true
            b.tap(press, typed(WRONG_WORD))
            b.asks.fault = false
            assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.RECOVERY), "$press: a fault said in the card")
            for (t in b.texts()) assertFalse(t.contains(WRONG_WORD), "$press: the word in a fault's text $t")
            for (id in b.ids()) assertFalse(id.contains(WRONG_WORD.trim()), "$press: the word in $id")
            b.crashes.none()
        }
    }

    /** Attack: a road to another change of the recovery, a new id outside the card or twice, or a new call with no fault row. */
    @Test
    fun noRoadReachesAnotherChangeAndEveryIdIsTheCardsOnce() {
        val flavours = listOf<Pair<String, (Bed) -> Unit>>(
            "only you" to { x -> x.openCard() },
            "you or the operator" to { x -> x.operator() },
            "a question" to { x ->
                val server = assertNotNull(x.api.fake.sessionServer)
                server.kind = ServerKind.PRIVATE_SERVER
                server.recoveryKey = true
                x.publish()
                x.openCard()
                assertNotNull(x.screen()?.question, "the bed: a question")
            },
            "a warning" to { x ->
                x.openCard()
                x.warning()
            },
        )
        for ((name, setUp) in flavours) {
            val x = Bed()
            setUp(x)
            x.asks.answer = RecoveryChangeResult.WRONG_PASSWORD
            val presses = x.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(ROOT) && it.id != CLOSE && it.id != MAKE_KIT && !it.id.startsWith(ROOT + "choice") && !it.id.startsWith(ROOT + "warning.") }
            for (p in presses) {
                p.tap.press(typed(WRONG_WORD))
                x.seen()
            }
            x.turnOffDirect(WRONG_WORD)
            assertEquals(0, x.asks.forbidden, name)
            assertEquals(0, x.asks.kitWords.size, name)
            x.crashes.none()
        }

        val b = Bed()
        b.open()
        repeat(50) { b.api.fake.script.someoneAsksOperator(AppPlatform.ANDROID) }
        b.seen()
        b.operator()
        val page = b.ids()
        assertEquals(page.size, page.toSet().size, "distinct with fifty requests")
        for (id in listOf(NOTE, FIELD, TURN_OFF, KIT_VOIDS, MAKE_KIT)) assertEquals(1, page.count { it == id }, id)
        assertEquals(0, page.count { it == NOT_DRAWN }, "no not-drawn line")
        for (id in b.card()) assertTrue(id.startsWith(ROOT), id)
        val table = faultRows.map { it.name }.toSet()
        for (call in listOf("actions.turnOffOperatorRecovery", "actions.makeRecoveryKit")) assertTrue(call in table, call)
        b.crashes.none()
    }

    /** Attack: a second tap while the first is awaited, a tap while busy, or a press of the card still reached once the kit's page stands. */
    @Test
    fun makeANewKitAsksOnceAndThenTheKitsPageIsDrawn() {
        val x = Bed()
        x.openCard()
        val kept = x.press(MAKE_KIT)
        val gate = CompletableDeferred<Unit>()
        x.asks.gate = gate
        x.tap(MAKE_KIT, typed(SAMPLE_WORD))
        assertEquals(listOf(SAMPLE_WORD), x.asks.kitWords, "once, as typed")
        assertTrue(x.m.recoveryAwaited, "awaited")
        assertFalse(x.press(MAKE_KIT).enabled, "drawn off while awaited")
        x.tap(MAKE_KIT, typed(SAMPLE_WORD))
        kept.tap.press(typed(SAMPLE_WORD))
        x.seen()
        x.makeKitDirect(SAMPLE_WORD)
        assertEquals(1, x.asks.kitWords.size, "nothing more while awaited")
        gate.complete(Unit)
        x.asks.gate = null
        x.seen()
        assertFalse(x.m.recoveryAwaited, "answered")
        assertNotNull(x.api.snapshot.account?.kit, "the bed: a kit made")
        val ids = x.ids()
        assertTrue(ids.isNotEmpty(), "something drawn")
        for (id in ids) assertTrue(id.startsWith(KIT_PAGE), "the kit's page only: $ids")
        assertEquals(emptyList(), x.card(), "no row of the card")
        kept.tap.press(typed(SAMPLE_WORD))
        x.seen()
        x.makeKitDirect(SAMPLE_WORD)
        assertEquals(1, x.asks.kitWords.size, "nothing reaches the card under the kit")
        x.crashes.none()

        val y = Bed()
        y.openCard()
        y.api.busy = true
        y.seen()
        assertTrue(y.api.snapshot.busy, "the bed: the snapshot is busy")
        val busyRows = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(built(y, assertNotNull(y.screen()), appBusy = y.api.snapshot.busy)) { out += it } }
        assertFalse(assertIs<IphoneRow.Press>(busyRows.single { it.id == MAKE_KIT }).enabled, "drawn off while busy")
        y.press(MAKE_KIT).tap.press(typed(SAMPLE_WORD))
        y.seen()
        y.makeKitDirect(SAMPLE_WORD)
        assertEquals(0, y.asks.kitWords.size, "nothing while busy")
        y.crashes.none()
    }

    /** Attack: a press kept from the card, or the action called directly, that asks once the card is no longer the one on show. */
    @Test
    fun aKeptMakeANewKitAsksNothingOnceTheCardIsNotOnShow() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "Settings closed" to { x ->
                x.back()
                assertFalse(x.m.settingsOnShow(), "the bed: Settings left")
            },
            "a lock and an unlock" to { x ->
                x.lock()
                x.unlock()
            },
            "a kit over Settings" to { x ->
                x.m.run({ x.api.fake.recovery.makeKit(SAMPLE_WORD) })
                x.seen()
                assertNotNull(x.api.snapshot.account?.kit, "the bed: a kit stands")
            },
            "another account screen over Settings" to { x -> x.over() },
        )
        for ((road, change) in roads) {
            val x = Bed()
            x.openCard()
            val kept = x.press(MAKE_KIT)
            change(x)
            kept.tap.press(typed(SAMPLE_WORD))
            x.seen()
            x.makeKitDirect(SAMPLE_WORD)
            assertEquals(0, x.asks.kitWords.size, road)
            x.crashes.none()
        }
    }

    /** Attack: a refused password that brings a kit, changes the card's kit or is not said, or a second try that cannot ask. */
    @Test
    fun aWrongPasswordForANewKitIsSaidOnTheCardAndTheNextTryWorks() {
        val x = Bed()
        x.openCard()
        val account = assertNotNull(x.api.fake.session).account
        val serial = account.kitSerial
        val saved = account.kitSaved
        val before = x.card()
        x.tap(MAKE_KIT, typed(WRONG_WORD))
        assertEquals(listOf(WRONG_WORD), x.asks.kitWords)
        val said = assertNotNull(x.m.saidIn(x.api.snapshot, SaidSection.RECOVERY), "said in the card")
        assertEquals(RecoveryChangeResult.WRONG_PASSWORD, said.result)
        assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), assertIs<IphoneRow.Line>(x.row(SAID)).text.shown())
        assertNull(x.api.snapshot.account?.kit, "no kit screen")
        assertTrue(x.ids().none { it.startsWith(KIT_PAGE) }, "no kit's page")
        assertEquals(serial, account.kitSerial, "the old kit stands")
        assertEquals(saved, account.kitSaved, "the old kit stands")
        assertEquals(before, x.card().filter { it != SAID }, "the card as it was")
        x.tap(MAKE_KIT, typed(SAMPLE_WORD))
        assertEquals(listOf(WRONG_WORD, SAMPLE_WORD), x.asks.kitWords)
        assertNotNull(x.api.snapshot.account?.kit, "the second try made a kit")
        x.crashes.none()
    }

    /** Attack: the typed password in an id or a said line, or a field that keeps it after done, a refusal, a fault or a lock. */
    @Test
    fun theTypedPasswordForANewKitStandsNowhereAndTheFieldIsEmptiedAfterEveryAnswer() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "done" to { _ -> },
            "a wrong word" to { x -> x.asks.answer = RecoveryChangeResult.WRONG_PASSWORD },
            "a fault" to { x -> x.asks.fault = true },
            "a lock" to { x -> x.asks.gate = CompletableDeferred() },
        )
        for ((road, setUp) in roads) {
            val x = Bed()
            x.openCard()
            setUp(x)
            val word = if (road == "done") SAMPLE_WORD else WRONG_WORD
            val before = x.input().reset
            x.tap(MAKE_KIT, typed(word))
            assertEquals(listOf(word), x.asks.kitWords, road)
            for (t in x.texts()) assertFalse(t.contains(word), "$road: the word in $t")
            for (id in x.ids()) assertFalse(id.contains(word.trim()), "$road: the word in $id")
            when (road) {
                "done" -> {
                    assertNotNull(x.api.snapshot.account?.kit, "the bed: a kit made")
                    assertNotNull(x.api.fake.session).kit = null
                    x.publish()
                    assertTrue(x.m.settingsOnShow(), "Settings again")
                }
                "a lock" -> {
                    x.lock()
                    assertTrue(x.all().none { it.id == FIELD }, "$road: the field's view is gone with the page")
                    assertNotNull(x.asks.gate).complete(Unit)
                    x.asks.gate = null
                    x.seen()
                    assertTrue(x.all().none { it.id == FIELD }, "$road: no field while locked")
                    x.unlock()
                    x.openCard()
                }
                else -> Unit
            }
            for (t in x.texts()) assertFalse(t.contains(word), "$road: the word in $t")
            if (road != "a lock") assertTrue(x.input().reset > before, "$road: the field is emptied")
            x.crashes.none()
        }
    }

    /** Attack: no answer from the server that is not said, that leaves the press off, or that changes the kit. */
    @Test
    fun aServerThatDoesNotAnswerIsSaidAndTheNewKitCanBeAskedAgain() {
        val x = Bed()
        x.openCard()
        val account = assertNotNull(x.api.fake.session).account
        val serial = account.kitSerial
        x.asks.answer = RecoveryChangeResult.UNREACHABLE
        x.tap(MAKE_KIT, typed(SAMPLE_WORD))
        val said = assertNotNull(x.m.saidIn(x.api.snapshot, SaidSection.RECOVERY), "said in the card")
        assertEquals(RecoveryChangeResult.UNREACHABLE, said.result)
        assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), assertIs<IphoneRow.Line>(x.row(SAID)).text.shown())
        assertNull(x.api.snapshot.account?.kit, "no kit")
        assertEquals(serial, account.kitSerial, "the kit unchanged")
        assertTrue(x.press(MAKE_KIT).enabled, "the press works again")
        x.asks.answer = null
        x.tap(MAKE_KIT, typed(SAMPLE_WORD))
        assertEquals(2, x.asks.kitWords.size, "asked again")
        assertNotNull(x.api.snapshot.account?.kit, "the bed: a kit made")
        x.crashes.none()
    }

    /** Attack: a kit made and left by a lock before it was seen, after which the next unlock opens an account with no way to its kit. */
    @Test
    fun aNewKitLeftBeforeItWasSeenIsAskedForAtTheNextUnlock() {
        val x = Bed()
        x.openCard()
        x.tap(MAKE_KIT, typed(SAMPLE_WORD))
        val made = assertNotNull(x.api.snapshot.account?.kit, "the bed: a kit made")
        assertEquals(KitStep.REVEAL, made.step, "the bed: not yet seen")
        x.lock()
        x.unlock()
        val s = x.api.snapshot
        assertEquals(AppPhase.ENTRY, s.phase, "the vault stays shut")
        val kit = assertIs<EntryScreen.Kit>(s.entry, "the kit to confirm").kit
        // The same kit, held at its reveal across the lock, comes back on its reveal.
        assertEquals(KitReason.MADE_IN_SETTINGS, kit.reason)
        assertEquals(KitStep.REVEAL, kit.step)
        assertEquals(CopyKey.KIT_REVEAL_RESUMED, kit.resumedLine)
        val ids = x.ids()
        assertTrue(ids.isNotEmpty(), "something drawn")
        for (id in ids) assertTrue(id.startsWith(IphoneKitRows.ENTRY), "the kit's page only: $ids")
        x.crashes.none()
    }

    /** The kit's page with the vault open stands at not made, as the real engine leaves it after a refused new kit. */
    private fun notMadeBed(word: String = WRONG_WORD, answer: RecoveryChangeResult = RecoveryChangeResult.WRONG_PASSWORD): Bed {
        val x = Bed()
        x.openCard()
        x.asks.notMadeThen = answer
        x.tap(MAKE_KIT, typed(word))
        x.asks.notMadeThen = null
        assertEquals(KitStep.NOT_MADE, x.api.snapshot.account?.kit?.step, "the bed: the kit's page at not made")
        assertTrue(NOT_MADE in x.ids(), "the bed: the not-made sentence: ${x.ids()}")
        return x
    }

    /** How many rows, the frame's included, draw [text]. */
    private fun drawn(x: Bed, text: String): Int = x.all().count { r -> textOf(r)?.shown() == text }

    /** Attack: the journey's kit page drawing a refusal held for the recovery section. */
    @Test
    fun theJourneysKitPageNeverDrawsTheLine() {
        val crashes = Crashes()
        val api = fake(FakeScene.KIT_NOT_MADE)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        m.onSnapshot(api.snapshot)
        val kit = assertIs<EntryScreen.Kit>(api.snapshot.entry, "the bed: the journey's kit").kit
        assertEquals(KitStep.NOT_MADE, kit.step, "the bed: not made")
        m.runIn(SaidSection.RECOVERY, { RecoveryChangeResult.WRONG_PASSWORD })
        m.onSnapshot(api.snapshot)
        val said = assertNotNull(m.saidIn(api.snapshot, SaidSection.RECOVERY), "the bed: a refusal held for the recovery section")
        val text = assertNotNull(IphoneSentences.said(said)).shown()
        val rows = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        assertTrue(rows.any { it.id == IphoneKitRows.ENTRY + "notMade" }, "the bed: the journey's page: ${rows.map { it.id }}")
        assertTrue(rows.none { it.id.endsWith("notMadeSaid") }, "no line: ${rows.map { it.id }}")
        assertTrue(rows.none { r -> textOf(r)?.shown() == text }, "the refusal drawn nowhere")
        crashes.none()
    }

    /** Attack: what another section said, drawn on the kit's page as if it were why the kit was not made. */
    @Test
    fun whatAnotherSectionSaidIsNeverDrawnOnTheKitsPage() {
        val x = Bed()
        x.openCard()
        x.api.fake.script.kitCommitFails = true
        x.tap(MAKE_KIT, typed(SAMPLE_WORD))
        assertEquals(KitStep.NOT_MADE, x.api.snapshot.account?.kit?.step, "the bed: the kit's page at not made")
        x.m.runIn(SaidSection.TWO_STEP, { RecoveryChangeResult.WRONG_PASSWORD })
        x.seen()
        val said = assertNotNull(x.m.saidIn(x.api.snapshot, SaidSection.TWO_STEP), "the bed: said in the two-step section")
        assertNull(x.m.saidIn(x.api.snapshot, SaidSection.RECOVERY))
        assertTrue(x.all().none { it.id == NOT_MADE_LINE }, "no line: ${x.ids()}")
        assertEquals(0, drawn(x, assertNotNull(IphoneSentences.said(said)).shown()), "drawn nowhere on the kit's page")
        x.crashes.none()
    }

    /** Attack: a refusal of the page's own press said twice, by the frame's line and by the line under the sentence. */
    @Test
    fun aRefusalOfThePagesOwnPressIsSaidOnce() {
        val x = notMadeBed()
        val first = assertNotNull(x.m.saidIn(x.api.snapshot, SaidSection.RECOVERY), "the bed: held for the recovery section")
        val firstText = assertNotNull(IphoneSentences.said(first)).shown()
        assertTrue(x.all().none { it.id == FRAME_SAID }, "the frame says nothing of it")
        assertEquals(1, drawn(x, firstText), "said once: ${x.texts()}")
        x.tap(KIT_RETRY, mapOf(KIT_FIELD to WRONG_WORD))
        assertEquals(KitStep.NOT_MADE, x.api.snapshot.account?.kit?.step, "the bed: still not made")
        val own = assertNotNull(x.m.saidOn(x.api.snapshot), "the bed: the press's refusal is said")
        assertNull(own.section, "the bed: said by the frame")
        val ownText = assertNotNull(IphoneSentences.said(own)).shown()
        assertTrue(x.all().none { it.id == NOT_MADE_LINE }, "the card's refusal went at the press: ${x.ids()}")
        assertEquals(1, x.all().count { it.id == FRAME_SAID }, "the frame says it")
        assertEquals(1, drawn(x, ownText), "said once: ${x.texts()}")
        x.tap(KIT_RETRY, mapOf(KIT_FIELD to SAMPLE_WORD))
        assertEquals(KitStep.REVEAL, x.api.snapshot.account?.kit?.step, "the kit is made")
        assertTrue(x.all().none { it.id == NOT_MADE_LINE || it.id == FRAME_SAID }, "nothing said of a refusal at the reveal: ${x.ids()}")
        x.crashes.none()
    }

    /** Attack: the typed password copied into the line, its id or any other row of the kit's page. */
    @Test
    fun theLineHoldsNoTypedPasswordAndItsIdNoValue() {
        val marker = "marker word 41"
        val x = notMadeBed(marker)
        assertEquals(listOf(marker), x.asks.kitWords, "the bed: asked as typed")
        assertTrue(x.all().any { it.id == NOT_MADE_LINE }, "the bed: the line stands")
        val ids = x.all().map { it.id }
        assertEquals(ids.size, ids.toSet().size, "every id once: $ids")
        for (t in x.texts()) assertFalse(t.contains(marker.trim()), "the word in $t")
        x.tap(KIT_RETRY, mapOf(KIT_FIELD to marker))
        for (t in x.texts()) assertFalse(t.contains(marker.trim()), "after the press: the word in $t")
        x.crashes.none()
    }
}
