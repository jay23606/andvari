package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockSetting
import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The quick-unlock question in front of the vault's list: when it stands, its one mark, its two answers and its end. */
class IphoneQuickUnlockFrontTest {
    /** The engine's settings, counting the question's mark and answers, able to hold or force Turn on's answer. */
    private class Counted(val fake: FakeAppApi, val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        val marks = ArrayList<QuickUnlockSetting>()
        val notNows = ArrayList<QuickUnlockSetting>()
        val turnOns = ArrayList<QuickUnlockSetting>()
        val standingAtTurnOn = ArrayList<Boolean>()
        var gate: CompletableDeferred<Unit>? = null
        var answer: QuickEnrolResult? = null

        /** The mark is counted but not passed on, so that the engine keeps asking in front after it. */
        var keepAsking = false

        override fun quickUnlockAskedInFront(setting: QuickUnlockSetting) {
            marks += setting
            if (!keepAsking) inner.quickUnlockAskedInFront(setting)
        }

        override fun quickUnlockNotNowInFront(setting: QuickUnlockSetting) {
            notNows += setting
            inner.quickUnlockNotNowInFront(setting)
        }

        override suspend fun turnOnQuickUnlock(setting: QuickUnlockSetting): QuickEnrolResult {
            turnOns += setting
            standingAtTurnOn += fake.snapshot.account?.quickUnlock === setting
            gate?.await()
            return answer ?: inner.turnOnQuickUnlock(setting)
        }

        fun answers(): Int = notNows.size + turnOns.size
    }

    /** The fake, whose snapshot can say busy. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        val counted = Counted(fake, fake.settings)

        override val settings: AccountSettingsApi get() = counted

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
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

        /** The first row of the page, the rows drawn above every screen and the list's large title (the bar draws it) left out. */
        fun first(): IphoneRow = screens.rows.rows.first { !it.id.startsWith("frame.") && it.id != IphoneVaultRows.TITLE }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun ask(): IphoneRow.Ask = assertIs<IphoneRow.Ask>(row(QUICK_FRONT))
        fun setting(): QuickUnlockSetting = assertNotNull(api.fake.snapshot.account).quickUnlock

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** Quick unlock can be had and is off, and the engine asks in front, as after the vault's first opening here. */
        fun asking() {
            api.fake.script.biometricAvailable = true
            api.fake.script.quickUnlock = false
            assertNotNull(api.fake.sessionServer).offlineCacheAllowed = true
            api.fake.script.quickAskInFront = true
            api.fake.publish()
            seen()
            assertTrue(setting().askInFront, "the bed: asking in front")
        }

        fun openSettings() {
            press(SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings")
        }

        fun backToList() {
            assertIs<IphoneRow.Back>(row(BACK)).tap.press(emptyMap())
            seen()
            assertFalse(m.settingsOnShow(), "the bed: the list")
        }

        fun lockAndUnlock() {
            screens.actions.lock()
            seen()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        /** A link of this account's own server opened while signed in: its line stands above the list. */
        fun linkNotUsed() {
            val link = api.fake.script.enrolLink(api.fake.script.publicInstance, null)
            crashes.scope.launch { api.fake.links.openInvite(link, PayloadSource.PASTED) }
            seen()
            assertNotNull(api.snapshot.account?.inviteNotUsed, "the bed: the link was not used")
        }

        /** Quick unlock turned on by Settings' card, the fake enrolling at once, and the list on show again. */
        fun turnOnInSettings() {
            openSettings()
            tap(CARD_TURN_ON)
            assertEquals(QuickUnlockState.ON, setting().state, "the bed: on")
            backToList()
        }

        /** Signed out through the model. */
        fun signOut() {
            m.run({ signOut() })
            seen()
            assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the bed: signed out")
        }

        /** From the first screen, through the model, signed in again to the account that was open, on the same server. */
        fun signInAgain() {
            var steps = 0
            while (api.snapshot.phase != AppPhase.UNLOCKED && steps++ < 8) {
                when (val e = api.snapshot.entry) {
                    is EntryScreen.FirstRun -> m.act { entry.openSignIn(e) }
                    is EntryScreen.SignInChoice -> m.act { entry.openPasswordSignIn(e) }
                    is EntryScreen.SignInServer -> m.run({ entry.choosePublicInstance(e) })
                    is EntryScreen.SignIn -> m.run({ entry.submitSignIn(e, FakeScenes.EMAIL, FakeScenes.PASSWORD) })
                    else -> error("the sign-in went to ${e?.let { it::class.simpleName }}")
                }
                seen()
            }
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: signed in again")
            assertEquals(FakeScenes.EMAIL, api.snapshot.account?.email, "the bed: the same account")
        }
    }

    private companion object {
        const val QUICK_FRONT = "vault.quickFront"
        const val LATER = "vault.quickFront.later"
        const val YES = "vault.quickFront.yes"
        const val NO = "vault.quickFront.no"
        const val SAID = "vault.quickFront.said"
        const val SEARCH = "vault.search"
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val CARD_TURN_ON = "vault.settings.quick.turnOn"
        const val CARD_TURN_OFF = "vault.settings.quick.turnOff"
        const val FACE_ID_WORDS = "Unlock with Face ID next time?"
        const val TOUCH_ID_WORDS = "Unlock with Touch ID next time?"
        const val NO_KIND_WORDS = "Unlock with your fingerprint or face next time?"
        val QUIET_ANSWERS = listOf(QuickEnrolResult.DONE, QuickEnrolResult.CANCELLED, QuickEnrolResult.NOT_AVAILABLE)
    }

    /** Attack: the question out of place, with other words or presses, marked twice, or gone once the engine's flag goes. */
    @Test
    fun theQuestionStandsFirstOnTheListAndIsMarkedOnce() {
        val b = Bed()
        b.asking()
        val standing = b.setting()
        val ask = assertIs<IphoneRow.Ask>(b.first(), "the first row")
        assertEquals(QUICK_FRONT, ask.id)
        assertFalse(ask.over, "in place")
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.QUICK_UNLOCK_OFFER).shown(), ask.question.shown())
        val later = assertIs<IphoneRow.Line>(ask.body.single())
        assertEquals(LATER, later.id)
        assertEquals(IphoneLineLook.QUIET, later.look)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.QUICK_UNLOCK_FRONT_LATER).shown(), later.text.shown())
        assertEquals(YES, ask.yes.id)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.TURN_ON).shown(), ask.yes.label.shown())
        assertTrue(ask.yes.enabled)
        assertEquals(NO, ask.no.id)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.NOT_NOW).shown(), ask.no.label.shown())
        assertTrue(ask.no.enabled)
        assertEquals(IphonePressStyle.MAIN, ask.yes.style)
        assertEquals(IphonePressStyle.QUIET, ask.no.style)
        assertSame(standing, b.asks.marks.single(), "marked once, with the standing setting")
        assertFalse(b.setting().askInFront, "the engine's flag went")
        for (n in 2..3) {
            b.seen()
            assertEquals(QUICK_FRONT, b.first().id, "build $n")
            val ids = b.ids()
            assertTrue(ids.indexOf(QUICK_FRONT) < ids.indexOf(SEARCH), "before the search: $ids")
        }
        assertEquals(1, b.asks.marks.size, "nothing more marked")
        assertEquals(0, b.asks.answers())
        b.crashes.none()
    }

    /** Attack: the question names a biometric the phone did not say, or keeps the old one after the phone said another. */
    @Test
    fun theQuestionNamesTheKindThePhoneSaid() {
        val cases = listOf(
            IphoneBiometryKind.FACE_ID to FACE_ID_WORDS,
            IphoneBiometryKind.TOUCH_ID to TOUCH_ID_WORDS,
            IphoneBiometryKind.UNKNOWN to NO_KIND_WORDS,
        )
        for ((kind, words) in cases) {
            val b = Bed()
            b.m.quickUnlockKindIs(kind)
            b.asking()
            assertEquals(words, b.ask().question.shown(), "$kind")
            b.crashes.none()
        }
        val c = Bed()
        c.asking()
        assertEquals(NO_KIND_WORDS, c.ask().question.shown())
        c.m.quickUnlockKindIs(IphoneBiometryKind.FACE_ID)
        assertEquals(FACE_ID_WORDS, c.ask().question.shown())
        c.m.quickUnlockKindIs(IphoneBiometryKind.TOUCH_ID)
        assertEquals(TOUCH_ID_WORDS, c.ask().question.shown())
        assertEquals(1, c.asks.marks.size)
        c.m.close()
        c.m.quickUnlockKindIs(IphoneBiometryKind.FACE_ID)
        assertEquals(IphoneBiometryKind.TOUCH_ID, c.m.quickUnlockKind, "a closed model takes nothing")
        c.crashes.none()
    }

    /** Attack: Not now asking twice, for another setting, leaving the question up, or the question back later. */
    @Test
    fun notNowTakesTheQuestionDownForGood() {
        val b = Bed()
        b.asking()
        val kept = b.ask().no
        val standing = b.setting()
        b.tap(NO)
        assertSame(standing, b.asks.notNows.single(), "once, the standing setting")
        assertFalse(QUICK_FRONT in b.ids(), "taken down")
        assertFalse(SAID in b.ids(), "nothing said")
        kept.tap.press(emptyMap())
        b.screens.actions.quickUnlockNotNowInFront()
        b.screens.actions.turnOnQuickUnlockInFront {}
        b.seen()
        assertEquals(1, b.asks.answers(), "a kept Not now and a direct call ask nothing")
        assertFalse(QUICK_FRONT in b.ids())
        b.lockAndUnlock()
        assertFalse(QUICK_FRONT in b.ids(), "not after a new unlock")
        assertEquals(1, b.asks.marks.size, "nothing more marked")
        assertEquals(1, b.asks.answers())
        b.crashes.none()
    }

    /** Attack: Turn on asking twice or with another setting, the card free while awaited, a quiet answer said, a failure lost. */
    @Test
    fun turnOnAsksOnceAndSaysAFailureOnTheList() {
        val b = Bed()
        b.asking()
        val kept = b.ask().yes
        val standing = b.setting()
        val held = CompletableDeferred<Unit>()
        b.asks.gate = held
        b.asks.answer = QuickEnrolResult.DONE
        b.tap(YES)
        assertSame(standing, b.asks.turnOns.single(), "once, the standing setting")
        assertTrue(b.asks.standingAtTurnOn.single())
        assertTrue(b.m.quickUnlockAwaited, "awaited")
        assertFalse(QUICK_FRONT in b.ids(), "taken down")
        kept.tap.press(emptyMap())
        b.screens.actions.turnOnQuickUnlockInFront {}
        b.screens.actions.quickUnlockNotNowInFront()
        b.seen()
        assertEquals(1, b.asks.answers(), "nothing more while awaited")
        b.openSettings()
        assertFalse(b.press(CARD_TURN_ON).enabled, "the card's Turn on is off while awaited")
        held.complete(Unit)
        b.seen()
        assertTrue(b.press(CARD_TURN_ON).enabled, "the ask ended")
        b.backToList()
        assertFalse(QUICK_FRONT in b.ids())
        assertFalse(SAID in b.ids(), "a done says nothing")
        assertEquals(1, b.asks.marks.size)
        b.crashes.none()

        for (r in QUIET_ANSWERS) {
            val x = Bed()
            x.asking()
            x.asks.answer = r
            x.tap(YES)
            assertEquals(1, x.asks.turnOns.size, "$r")
            assertFalse(SAID in x.ids(), "$r says nothing")
            assertFalse(QUICK_FRONT in x.ids(), "$r")
            x.crashes.none()
        }

        val c = Bed()
        c.asking()
        c.asks.answer = QuickEnrolResult.FAILED
        c.tap(YES)
        val said = assertIs<IphoneRow.Line>(c.first(), "said where the question stood")
        assertEquals(SAID, said.id)
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertFalse(QUICK_FRONT in c.ids())
        c.crashes.none()
    }

    /** Attack: the question drawn, or marked, while something else above the list asks for the person. */
    @Test
    fun aRowAboveTheListHoldsTheQuestionBackUnmarked() {
        val b = Bed()
        b.asking()
        b.linkNotUsed()
        val ids = b.ids()
        assertTrue(IphoneVaultRows.LINK_NOT_USED in ids, "the bed: a row above: $ids")
        assertFalse(QUICK_FRONT in ids, "held back: $ids")
        b.seen()
        assertFalse(QUICK_FRONT in b.ids())
        assertEquals(0, b.asks.marks.size, "nothing marked")
        assertTrue(b.setting().askInFront, "the engine still asks")
        assertIs<IphoneRow.Press>(b.all().single { it.id.startsWith(IphoneVaultRows.LINK_NOT_USED_DISMISS) }).tap.press(emptyMap())
        b.seen()
        assertEquals(QUICK_FRONT, b.first().id, "the row went: the question comes")
        assertEquals(1, b.asks.marks.size, "and is marked then")
        b.crashes.none()
    }

    /** Attack: the presses on while busy, the question marked while busy, or drawn where the engine does not ask. */
    @Test
    fun busyTurnsThePressesOffAndNoAskNoQuestion() {
        val b = Bed()
        b.asking()
        b.ask()
        b.api.busy = true
        b.seen()
        val ask = b.ask()
        assertFalse(ask.yes.enabled, "busy")
        assertFalse(ask.no.enabled, "busy")
        ask.yes.tap.press(emptyMap())
        ask.no.tap.press(emptyMap())
        b.screens.actions.turnOnQuickUnlockInFront {}
        b.screens.actions.quickUnlockNotNowInFront()
        b.seen()
        assertEquals(0, b.asks.answers(), "nothing asked while busy")
        b.api.busy = false
        b.seen()
        assertTrue(b.ask().yes.enabled && b.ask().no.enabled, "free again")
        b.crashes.none()

        val d = Bed()
        d.api.busy = true
        d.asking()
        assertFalse(QUICK_FRONT in d.ids(), "not while busy")
        assertEquals(0, d.asks.marks.size, "nothing marked while busy")
        d.api.busy = false
        d.seen()
        assertEquals(QUICK_FRONT, d.first().id)
        assertEquals(1, d.asks.marks.size)
        d.crashes.none()

        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "quick unlock on" to { x ->
                x.api.fake.script.quickUnlock = true
                x.api.fake.script.quickAskInFront = true
            },
            "not allowed" to { x ->
                assertNotNull(x.api.fake.sessionServer).offlineCacheAllowed = false
                x.api.fake.script.quickAskInFront = true
            },
            "not a first opening" to { x -> x.api.fake.script.quickAskInFront = false },
        )
        for ((road, change) in roads) {
            val x = Bed()
            change(x)
            x.api.fake.publish()
            x.seen()
            assertFalse(x.setting().askInFront, "the bed: $road")
            assertFalse(QUICK_FRONT in x.ids(), road)
            x.seen()
            assertFalse(QUICK_FRONT in x.ids(), road)
            assertEquals(0, x.asks.marks.size, road)
            x.crashes.none()
        }
    }

    /** Attack: the question kept over a lock, marked again after it, or lost when another page opens and closes. */
    @Test
    fun aLockEndsTheQuestionAndAnotherPageKeepsIt() {
        val b = Bed()
        b.asking()
        b.ask()
        b.openSettings()
        assertFalse(QUICK_FRONT in b.ids(), "the list's alone")
        b.backToList()
        assertEquals(QUICK_FRONT, b.first().id, "still standing")
        assertEquals(1, b.asks.marks.size)
        b.lockAndUnlock()
        assertFalse(QUICK_FRONT in b.ids(), "ended by the lock")
        b.seen()
        assertFalse(QUICK_FRONT in b.ids())
        assertEquals(1, b.asks.marks.size, "nothing more marked")
        assertEquals(0, b.asks.answers())
        b.crashes.none()
    }

    /** Attack: the question left standing, its presses alive but doing nothing, once Settings turned quick unlock on. */
    @Test
    fun quickUnlockTurnedOnInSettingsEndsTheQuestion() {
        val b = Bed()
        b.asking()
        b.ask()
        b.turnOnInSettings()
        assertFalse(QUICK_FRONT in b.ids(), "ended: ${b.ids()}")
        b.seen()
        assertFalse(QUICK_FRONT in b.ids())
        assertEquals(1, b.asks.marks.size, "nothing more marked")
        assertEquals(0, b.asks.notNows.size, "no Not now")
        b.crashes.none()
    }

    /** Attack: the question back, marked again or put off, once quick unlock is off again in the same opening. */
    @Test
    fun quickUnlockOffAgainInTheSameOpeningBringsNoQuestionBack() {
        val b = Bed()
        b.asking()
        b.ask()
        b.turnOnInSettings()
        b.openSettings()
        b.tap(CARD_TURN_OFF)
        assertEquals(QuickUnlockState.OFF, b.setting().state, "the bed: off again")
        b.backToList()
        assertFalse(QUICK_FRONT in b.ids(), "not back: ${b.ids()}")
        b.seen()
        assertFalse(QUICK_FRONT in b.ids())
        assertEquals(1, b.asks.marks.size, "no second mark")
        assertEquals(0, b.asks.notNows.size, "no Not now")
        b.crashes.none()
    }

    /** Attack: the question standing beside a row that came above the vault later, or lost or answered dead after it. */
    @Test
    fun aRowAboveTheVaultHidesTheQuestionUntilItGoes() {
        val b = Bed()
        b.asking()
        b.ask()
        b.linkNotUsed()
        val ids = b.ids()
        assertTrue(IphoneVaultRows.LINK_NOT_USED in ids, "the bed: a row above: $ids")
        assertFalse(QUICK_FRONT in ids, "one thing asks at a time: $ids")
        b.seen()
        assertFalse(QUICK_FRONT in b.ids())
        assertIs<IphoneRow.Press>(b.all().single { it.id.startsWith(IphoneVaultRows.LINK_NOT_USED_DISMISS) }).tap.press(emptyMap())
        b.seen()
        assertEquals(QUICK_FRONT, b.first().id, "back once the row went")
        assertTrue(b.ask().yes.enabled && b.ask().no.enabled, "its presses work")
        assertEquals(1, b.asks.marks.size, "nothing marked by the hiding or the return")
        assertEquals(0, b.asks.answers(), "nothing answered by the hiding or the return")
        val standing = b.setting()
        b.tap(NO)
        assertSame(standing, b.asks.notNows.single(), "once, the setting standing then")
        assertFalse(QUICK_FRONT in b.ids())
        b.crashes.none()
    }

    /** Attack: the question of the old opening back after a sign-out and a new sign-in to the same account. */
    @Test
    fun aSignOutEndsTheQuestionForTheSameAccountSignedInAgain() {
        val b = Bed()
        b.asking()
        b.ask()
        b.signOut()
        b.signInAgain()
        assertFalse(b.setting().askInFront, "the bed: the engine does not ask in front anew")
        assertFalse(QUICK_FRONT in b.ids(), "nothing from the old flag: ${b.ids()}")
        b.seen()
        assertFalse(QUICK_FRONT in b.ids())
        assertEquals(1, b.asks.marks.size, "nothing more marked")
        assertEquals(0, b.asks.answers())
        b.api.fake.script.quickAskInFront = true
        b.api.fake.publish()
        b.seen()
        assertEquals(QUICK_FRONT, b.first().id, "only where the engine asks in front anew")
        assertEquals(2, b.asks.marks.size, "marked for the new opening")
        b.crashes.none()
    }

    /** Attack: the question of one account standing in front of another account's vault. */
    @Test
    fun anotherAccountGetsNoQuestionFromTheFirstOnesOpening() {
        val b = Bed()
        b.asking()
        b.ask()
        b.signOut()
        signInThroughTheModel(b.api.fake, b.m)
        b.seen()
        assertFalse(b.setting().askInFront, "the bed: the engine does not ask in front")
        assertFalse(QUICK_FRONT in b.ids(), "nothing from the old flag: ${b.ids()}")
        b.seen()
        assertFalse(QUICK_FRONT in b.ids())
        assertEquals(1, b.asks.marks.size, "nothing more marked")
        assertEquals(0, b.asks.answers())
        b.crashes.none()
    }

    /** Attack: the model marking the question again while the engine still asks in front after the mark. */
    @Test
    fun theModelMarksOnceWhileTheEngineKeepsAsking() {
        val b = Bed()
        b.asks.keepAsking = true
        b.asking()
        assertEquals(QUICK_FRONT, b.first().id)
        assertEquals(QUICK_FRONT, b.first().id)
        assertTrue(b.setting().askInFront, "the bed: the engine still asks in front")
        b.seen()
        assertEquals(QUICK_FRONT, b.first().id)
        assertEquals(1, b.asks.marks.size, "marked once")
        assertEquals(0, b.asks.answers())
        b.crashes.none()
    }
}
