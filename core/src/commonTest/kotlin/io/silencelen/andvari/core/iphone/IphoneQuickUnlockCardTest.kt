package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.QuickUnlockSetting
import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.content.FakeVaultContent
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Settings' card Quick unlock: its rows by the state, Turn on, Not now and Turn off. */
class IphoneQuickUnlockCardTest {
    /** The engine's settings, counting every call of the card's three asks, able to hold or force Turn on's answer. */
    private class Counted(val fake: FakeAppApi, val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        val turnOns = ArrayList<QuickUnlockSetting>()
        val standingAtTurnOn = ArrayList<Boolean>()
        val notNows = ArrayList<QuickUnlockSetting>()
        val turnOffs = ArrayList<QuickUnlockSetting>()
        var gate: CompletableDeferred<Unit>? = null
        var answer: QuickEnrolResult? = null

        override suspend fun turnOnQuickUnlock(setting: QuickUnlockSetting): QuickEnrolResult {
            turnOns += setting
            standingAtTurnOn += fake.snapshot.account?.quickUnlock === setting
            gate?.await()
            return answer ?: inner.turnOnQuickUnlock(setting)
        }

        override fun quickUnlockNotNow(setting: QuickUnlockSetting) {
            notNows += setting
            inner.quickUnlockNotNow(setting)
        }

        override fun turnOffQuickUnlock(setting: QuickUnlockSetting) {
            turnOffs += setting
            inner.turnOffQuickUnlock(setting)
        }

        fun asked(): Int = turnOns.size + notNows.size + turnOffs.size
    }

    /** The fake, whose snapshot can say busy, counting every call of the lock screen's quick unlock. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var lockScreenQuick = 0
        val counted = Counted(fake, fake.settings)

        override val settings: AccountSettingsApi get() = counted

        override suspend fun quickUnlock(screen: LockedScreen): QuickUnlockResult {
            lockScreenQuick++
            return fake.quickUnlock(screen)
        }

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
        fun ids(): List<String> = all().map { it.id }
        fun card(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            press(SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun setting(): QuickUnlockSetting = assertNotNull(api.fake.snapshot.account).quickUnlock

        /** The engine's state made [state]; for OFF, offered now or not as [offered] says. */
        fun state(state: QuickUnlockState, offered: Boolean = false) {
            api.fake.script.biometricAvailable = state != QuickUnlockState.UNAVAILABLE
            api.fake.script.quickUnlock = state == QuickUnlockState.ON
            assertNotNull(api.fake.sessionServer).offlineCacheAllowed = state != QuickUnlockState.NOT_ALLOWED
            api.fake.publish()
            seen()
            if (state == QuickUnlockState.OFF && !offered && setting().offerNow) {
                api.fake.settings.quickUnlockNotNow(setting())
                seen()
            }
            assertEquals(state, setting().state, "the bed: the state")
            assertEquals(offered, setting().offerNow, "the bed: the offer")
        }

        /** Every road into the card's three asks that does not go through a drawn press. */
        fun direct() {
            screens.actions.turnOnQuickUnlock {}
            screens.actions.quickUnlockNotNow()
            screens.actions.turnOffQuickUnlock()
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }
    }

    private companion object {
        const val ROOT = "vault.settings.quick."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val TITLE = "vault.settings.quick.title"
        const val LINE = "vault.settings.quick.line"
        const val SAID = "vault.settings.quick.said"
        const val TURN_ON = "vault.settings.quick.turnOn"
        const val NOT_NOW = "vault.settings.quick.notNow"
        const val TURN_OFF = "vault.settings.quick.turnOff"
        const val BACKUP_CSV = "vault.settings.backup.csv"
        val QUIET_ANSWERS = setOf(QuickEnrolResult.DONE, QuickEnrolResult.CANCELLED, QuickEnrolResult.NOT_AVAILABLE)
    }

    private fun lineOf(b: Bed): IphoneRow.Line = assertIs<IphoneRow.Line>(b.row(LINE))

    /** Attack: a press drawn in a state that has none, Not now without the offer, the wrong line, or the card out of place. */
    @Test
    fun eachStateDrawsItsRowsInOrderBeforeTwoStep() {
        val cases = listOf(
            Triple(QuickUnlockState.UNAVAILABLE, false, listOf(TITLE, LINE)),
            Triple(QuickUnlockState.NOT_ALLOWED, false, listOf(TITLE, LINE)),
            Triple(QuickUnlockState.OFF, false, listOf(TITLE, LINE, TURN_ON)),
            Triple(QuickUnlockState.OFF, true, listOf(TITLE, LINE, TURN_ON, NOT_NOW)),
            Triple(QuickUnlockState.ON, false, listOf(TITLE, LINE, TURN_OFF)),
        )
        val lines = mapOf(
            QuickUnlockState.UNAVAILABLE to IphonePlaceholder.QUICK_UNLOCK_UNAVAILABLE,
            QuickUnlockState.NOT_ALLOWED to IphonePlaceholder.QUICK_UNLOCK_NOT_ALLOWED,
            QuickUnlockState.OFF to IphonePlaceholder.QUICK_UNLOCK_OFF,
            QuickUnlockState.ON to IphonePlaceholder.QUICK_UNLOCK_ON,
        )
        for ((state, offered, expected) in cases) {
            val b = Bed()
            b.open()
            b.state(state, offered)
            assertEquals(expected, b.card(), "$state $offered")
            val title = assertIs<IphoneRow.Title>(b.row(TITLE))
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.QUICK_UNLOCK_TITLE).shown(), title.text.shown())
            val words = if (offered) IphonePlaceholder.QUICK_UNLOCK_OFFER else assertNotNull(lines[state])
            assertEquals(IphoneSentences.placeholder(words).shown(), lineOf(b).text.shown(), "$state $offered")
            if (TURN_ON in expected) {
                assertEquals(IphonePressStyle.QUIET, b.press(TURN_ON).style)
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.TURN_ON).shown(), b.press(TURN_ON).label.shown())
                assertTrue(b.press(TURN_ON).enabled)
            }
            if (NOT_NOW in expected) {
                assertEquals(IphonePressStyle.QUIET, b.press(NOT_NOW).style)
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.NOT_NOW).shown(), b.press(NOT_NOW).label.shown())
                assertTrue(b.press(NOT_NOW).enabled)
            }
            if (TURN_OFF in expected) {
                assertEquals(IphonePressStyle.QUIET, b.press(TURN_OFF).style)
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.TURN_OFF).shown(), b.press(TURN_OFF).label.shown())
                assertTrue(b.press(TURN_OFF).enabled)
            }
            val ids = b.ids()
            assertTrue(ids.indexOf(BACKUP_CSV) < ids.indexOf(TITLE), "after the backup: $ids")
            assertEquals(ids.indexOf(IphoneAutofillRows.LINE) + 1, ids.indexOf(TITLE), "directly after the AutoFill card: $ids")
            assertEquals(ids.indexOf(expected.last()) + 1, ids.indexOf(IphoneTwoStepRows.TITLE), "before two-step: $ids")
            b.crashes.none()
        }

        // A copy stopped at a jump of the server's counter: the card still stands, where two-step is left out.
        val c = Bed()
        assertNotNull(c.api.fake.fakeContent).stopAtJump()
        c.seen()
        assertTrue(assertNotNull(c.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: stopped")
        c.open()
        val ids = c.ids()
        assertFalse(IphoneTwoStepRows.TITLE in ids, "$ids")
        assertEquals(listOf(TITLE, LINE, TURN_OFF), c.card())
        assertTrue(ids.indexOf(BACKUP_CSV) < ids.indexOf(TITLE), "after the backup: $ids")
        assertEquals(ids.indexOf(IphoneAutofillRows.LINE) + 1, ids.indexOf(TITLE), "directly after the AutoFill card: $ids")
        assertTrue(ids.indexOf(TURN_OFF) < ids.indexOf(IphoneVaultRows.SETTINGS_LOCK), "before the lock: $ids")
        c.crashes.none()
    }

    /** Attack: Turn on asking twice, for a setting that no longer stands, while awaited, or saying a quiet answer. */
    @Test
    fun turnOnAsksOnceWithTheStandingSettingAndSaysOnlyTheOtherAnswers() {
        val b = Bed()
        b.open()
        b.state(QuickUnlockState.OFF, offered = true)
        val standing = b.setting()
        val held = CompletableDeferred<Unit>()
        b.asks.gate = held
        b.asks.answer = QuickEnrolResult.DONE
        val kept = b.press(TURN_ON)
        val keptNotNow = b.press(NOT_NOW)
        b.tap(TURN_ON)
        assertEquals(1, b.asks.turnOns.size, "once")
        assertSame(standing, b.asks.turnOns.single(), "the standing setting")
        assertTrue(b.asks.standingAtTurnOn.single())
        assertFalse(b.press(TURN_ON).enabled, "awaited")
        assertFalse(b.press(NOT_NOW).enabled, "awaited")
        b.press(TURN_ON).tap.press(emptyMap())
        kept.tap.press(emptyMap())
        keptNotNow.tap.press(emptyMap())
        b.direct()
        b.seen()
        assertEquals(1, b.asks.asked(), "nothing more while awaited")
        held.complete(Unit)
        b.seen()
        assertFalse(SAID in b.card(), "a quiet answer")
        assertTrue(b.press(TURN_ON).enabled, "the ask ended")
        b.crashes.none()

        // Every answer of the engine, one bed each: the three quiet ones say nothing, every other one is said on the card.
        val answers = QuickEnrolResult.entries
        assertTrue(answers.size in 4..64, "a bound")
        for (r in answers) {
            val x = Bed()
            x.open()
            x.state(QuickUnlockState.OFF)
            x.asks.answer = r
            x.tap(TURN_ON)
            assertEquals(1, x.asks.turnOns.size, "$r")
            if (r in QUIET_ANSWERS) {
                assertFalse(SAID in x.card(), "$r: ${x.card()}")
            } else {
                assertEquals(listOf(TITLE, LINE, SAID, TURN_ON), x.card(), "$r")
                assertEquals(IphoneLineLook.ERROR, assertIs<IphoneRow.Line>(x.row(SAID)).look, "$r")
            }
            assertEquals(0, x.api.lockScreenQuick, "$r")
            x.crashes.none()
        }
    }

    /** Attack: Not now asking twice, for another setting, or from a press kept after the offer went. */
    @Test
    fun notNowAsksOnceAndAKeptOneAfterTheOfferAsksNothing() {
        val b = Bed()
        b.open()
        b.state(QuickUnlockState.OFF, offered = true)
        val standing = b.setting()
        val kept = b.press(NOT_NOW)
        b.tap(NOT_NOW)
        assertSame(standing, b.asks.notNows.single(), "once, the standing setting")
        assertFalse(b.setting().offerNow, "the offer went")
        assertEquals(listOf(TITLE, LINE, TURN_ON), b.card())
        kept.tap.press(emptyMap())
        b.screens.actions.quickUnlockNotNow()
        b.seen()
        assertEquals(1, b.asks.asked(), "a kept Not now")
        assertEquals(0, b.api.lockScreenQuick)
        b.crashes.none()

        // The offer goes by the engine's own hand while the press is kept.
        val c = Bed()
        c.open()
        c.state(QuickUnlockState.OFF, offered = true)
        val keptToo = c.press(NOT_NOW)
        c.api.fake.settings.quickUnlockNotNow(c.setting())
        keptToo.tap.press(emptyMap())
        c.seen()
        keptToo.tap.press(emptyMap())
        assertEquals(0, c.asks.asked(), "no offer standing")
        c.crashes.none()
    }

    /** Attack: Turn off asking twice, or a press kept from one state that asks in the other. */
    @Test
    fun turnOffAsksOnceAndAKeptPressAsksNothingInTheOtherState() {
        val b = Bed()
        b.open()
        b.state(QuickUnlockState.ON)
        val standing = b.setting()
        val kept = b.press(TURN_OFF)
        b.tap(TURN_OFF)
        assertSame(standing, b.asks.turnOffs.single(), "once, the standing setting")
        assertEquals(QuickUnlockState.OFF, b.setting().state, "the bed: off")
        kept.tap.press(emptyMap())
        b.screens.actions.turnOffQuickUnlock()
        b.seen()
        assertEquals(1, b.asks.asked(), "a kept Turn off while off")
        b.crashes.none()

        val c = Bed()
        c.open()
        c.state(QuickUnlockState.OFF)
        val keptOn = c.press(TURN_ON)
        c.state(QuickUnlockState.ON)
        keptOn.tap.press(emptyMap())
        c.screens.actions.turnOnQuickUnlock {}
        c.screens.actions.quickUnlockNotNow()
        c.seen()
        assertEquals(0, c.asks.asked(), "a kept Turn on while on")
        assertEquals(0, c.api.lockScreenQuick)
        c.crashes.none()

        // Neither state without a press asks anything.
        for (state in listOf(QuickUnlockState.UNAVAILABLE, QuickUnlockState.NOT_ALLOWED)) {
            val x = Bed()
            x.open()
            x.state(state)
            x.direct()
            x.seen()
            assertEquals(0, x.asks.asked(), "$state")
            x.crashes.none()
        }
    }

    /** Attack: a tap, a kept tap or a direct call that asks while awaited, busy, left, covered or locked. */
    @Test
    fun nothingIsAskedWhereThePressesAreNotOffered() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "an ask awaited" to { x ->
                // With it on, the engine turns it off and on again around the ask, so that Turn on can be awaited.
                val on = x.setting().state == QuickUnlockState.ON
                x.asks.gate = CompletableDeferred()
                if (on) {
                    x.api.fake.script.quickUnlock = false
                    x.api.fake.publish()
                }
                x.screens.actions.turnOnQuickUnlock {}
                assertTrue(x.m.quickUnlockAwaited, "the bed: awaited")
                if (on) {
                    x.api.fake.script.quickUnlock = true
                    x.api.fake.publish()
                }
            },
            "the engine busy" to { x -> x.api.busy = true },
            "Settings left" to { x -> assertIs<IphoneRow.Back>(x.row(BACK)).tap.press(emptyMap()) },
            "an item over the page" to { x ->
                val item = assertNotNull(x.api.fake.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k9-unseen-word", "https://bank.example")
                x.seen()
                x.screens.actions.openItem(item)
            },
            "a lock" to { x -> x.screens.actions.lock() },
        )
        for ((road, change) in roads) {
            for (state in listOf(QuickUnlockState.OFF, QuickUnlockState.ON)) {
                val x = Bed()
                x.open()
                x.state(state, offered = state == QuickUnlockState.OFF)
                val kept = x.card().filter { it == TURN_ON || it == NOT_NOW || it == TURN_OFF }.map { x.press(it) }
                assertTrue(kept.isNotEmpty(), "the bed: presses")
                change(x)
                val before = x.asks.asked()
                for (p in kept) p.tap.press(emptyMap())
                x.direct()
                x.seen()
                for (p in kept) p.tap.press(emptyMap())
                x.direct()
                assertEquals(before, x.asks.asked(), "$road, $state")
                assertEquals(0, x.api.lockScreenQuick, "$road, $state")
                x.crashes.none()
            }
        }
    }

    /** Attack: a press drawn enabled while the engine or the content is busy or an ask of the card is awaited. */
    @Test
    fun thePressesAreDrawnOffWhileBusyOrAwaited() {
        val b = Bed()
        val form = IphoneForm(b.m, null, {}, {})
        val off = setting(QuickUnlockState.OFF, true)
        val on = setting(QuickUnlockState.ON, false)
        for (s in listOf(off, on)) {
            val free = IphoneQuickUnlockRows.card(form, s, false, false, false, null, b.screens.actions).filterIsInstance<IphoneRow.Press>()
            assertTrue(free.isNotEmpty() && free.all { it.enabled }, "free")
            for ((appBusy, contentBusy, awaited) in listOf(Triple(true, false, false), Triple(false, true, false), Triple(false, false, true))) {
                val rows = IphoneQuickUnlockRows.card(form, s, appBusy, contentBusy, awaited, null, b.screens.actions).filterIsInstance<IphoneRow.Press>()
                assertEquals(free.map { it.id }, rows.map { it.id })
                assertTrue(rows.none { it.enabled }, "$appBusy $contentBusy $awaited")
            }
        }
        b.crashes.none()
    }

    /** Attack: a Turn on cut by a lock that leaves the card off or refusing after the next unlock, or its late answer said there. */
    @Test
    fun aLockWhileTurnOnIsAwaitedLeavesTheCardFreeAfterTheNextUnlock() {
        val b = Bed()
        b.open()
        b.state(QuickUnlockState.OFF)
        val held = CompletableDeferred<Unit>()
        b.asks.gate = held
        b.tap(TURN_ON)
        assertTrue(b.m.quickUnlockAwaited, "the bed: awaited")
        b.lock()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        b.open()
        b.state(QuickUnlockState.OFF)
        assertFalse(b.m.quickUnlockAwaited, "not awaited after the lock")
        assertTrue(b.press(TURN_ON).enabled, "Turn on is on")
        b.asks.gate = null
        b.asks.answer = QuickEnrolResult.CANCELLED
        b.tap(TURN_ON)
        assertEquals(2, b.asks.turnOns.size, "a new Turn on asks")
        b.asks.answer = QuickEnrolResult.FAILED
        held.complete(Unit)
        b.seen()
        assertEquals(listOf(TITLE, LINE, TURN_ON), b.card(), "the late answer of the first says nothing on the card")
        b.crashes.none()
    }

    /** Attack: an id outside the card's root, an id drawn twice, or a said line out of place. */
    @Test
    fun everyIdIsTheCardsOwnAndNoneStandsTwice() {
        val names = listOf(
            IphoneQuickUnlockRows.TITLE, IphoneQuickUnlockRows.LINE, IphoneQuickUnlockRows.SAID,
            IphoneQuickUnlockRows.TURN_ON, IphoneQuickUnlockRows.NOT_NOW, IphoneQuickUnlockRows.TURN_OFF,
        )
        assertEquals(listOf(TITLE, LINE, SAID, TURN_ON, NOT_NOW, TURN_OFF), names)
        assertEquals(names.size, names.toSet().size)
        assertTrue(names.all { it.startsWith(ROOT) })
        val b = Bed()
        val form = IphoneForm(b.m, null, {}, {})
        val said = IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN)
        for (state in QuickUnlockState.entries) {
            for (offered in listOf(false, true)) {
                val ids = IphoneQuickUnlockRows.card(form, setting(state, offered), false, false, false, said, b.screens.actions).map { it.id }
                assertEquals(ids.size, ids.toSet().size, "$state $offered")
                assertTrue(ids.all { it.startsWith(ROOT) }, "$ids")
                assertEquals(listOf(TITLE, LINE, SAID), ids.take(3), "$state $offered")
            }
        }
        b.crashes.none()
    }

    private fun setting(state: QuickUnlockState, offered: Boolean): QuickUnlockSetting = QuickUnlockSetting(state, offered)
}
