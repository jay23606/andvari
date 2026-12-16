package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The iPhone's plain calls ([IphoneActions]): every call that asks the engine answers its callback exactly once, with
 * the engine's answer or with null, whatever happens to the model meanwhile; every getter is the model's own value.
 */
class IphoneActionsTest {
    /** The fake, with the members the plain calls ask counted, held, made to throw or answered by the case. */
    private class Engine(val fake: FakeAppApi) : AppApi by fake {
        val asked = ArrayList<String>()
        var hold: CompletableDeferred<Unit>? = null
        var throws = false
        var snapshotThrowsOnce = false

        /** The answer every asked member gives instead of the fake's; null: the fake's own. */
        var scripted: IntentResult? = null

        /** What the last asked member answered. */
        var lastAnswer: IntentResult? = null

        override val snapshot: AppSnapshot
            get() {
                if (snapshotThrowsOnce) {
                    snapshotThrowsOnce = false
                    throw IllegalStateException("the snapshot cannot be read once")
                }
                return fake.snapshot
            }

        @Suppress("UNCHECKED_CAST")
        private suspend fun <R : IntentResult> asking(name: String, real: suspend () -> R): R {
            asked += name
            hold?.await()
            if (throws) throw IllegalStateException("the engine's fault")
            val r = (scripted as R?) ?: real()
            lastAnswer = r
            return r
        }

        override val entry: EntryApi = object : EntryApi by fake.entry {
            override suspend fun createAccountOnAndvari(screen: EntryScreen.FirstRun): ServerResult =
                asking("createAccountOnAndvari") { fake.entry.createAccountOnAndvari(screen) }

            override suspend fun resumeOperatorHelp(screen: EntryScreen.FirstRun): ServerResult =
                asking("resumeOperatorHelp") { fake.entry.resumeOperatorHelp(screen) }

            override suspend fun removeHeldOperatorAccount(account: HeldOperatorAccount): PlainResult =
                asking("removeHeldOperatorAccount") { fake.entry.removeHeldOperatorAccount(account) }

            override suspend fun choosePublicInstance(screen: EntryScreen.SignInServer): ServerResult =
                asking("choosePublicInstance") { fake.entry.choosePublicInstance(screen) }

            override suspend fun chooseOwnServer(screen: EntryScreen.SignInServer, address: String): ServerResult =
                asking("chooseOwnServer") { fake.entry.chooseOwnServer(screen, address) }

            override suspend fun submitServerAddress(screen: EntryScreen.OwnServer, input: String): ServerResult =
                asking("submitServerAddress") { fake.entry.submitServerAddress(screen, input) }

            override suspend fun submitSignIn(screen: EntryScreen.SignIn, email: String, password: String): SignInAnswer =
                asking("submitSignIn") { fake.entry.submitSignIn(screen, email, password) }

            override suspend fun submitSignInCode(screen: EntryScreen.SignIn, code: String): SignInAnswer =
                asking("submitSignInCode") { fake.entry.submitSignInCode(screen, code) }
        }

        override suspend fun unlock(screen: LockedScreen, password: String): VaultUnlockResult =
            asking("unlock") { fake.unlock(screen, password) }

        override suspend fun quickUnlock(screen: LockedScreen): QuickUnlockResult =
            asking("quickUnlock") { fake.quickUnlock(screen) }
    }

    private class Bed(scene: FakeScene, unreadable: Boolean = false) {
        val crashes = Crashes()
        val api = Engine(fake(scene))
        val m = model(api, crashes, unreadable = { unreadable })
        val actions = IphoneActions(m)

        inline fun <reified T : EntryScreen> entry(): T = assertIs<T>(api.snapshot.entry)

        fun seen() = m.onSnapshot(api.snapshot)
    }

    /** Every answer a callback got. */
    private class Got {
        val answers = ArrayList<IntentResult?>()
        val callback: (IntentResult?) -> Unit = { answers += it }
    }

    /**
     * One call of the layer that asks the engine: [bind] reads the screen on show and answers the call, to be made with a
     * callback later. [guarded]: the model's own guard lets a second call ask nothing while the first is under way.
     */
    private class Ask(
        val name: String,
        val scene: FakeScene,
        val values: List<IntentResult>,
        val guarded: Boolean = false,
        val prepare: (Bed) -> Unit = {},
        val bind: (Bed) -> ((IntentResult?) -> Unit) -> Unit,
    )

    /** A call, to be made with its callback. */
    private fun call(f: ((IntentResult?) -> Unit) -> Unit): ((IntentResult?) -> Unit) -> Unit = f

    private val asks = listOf(
        Ask("createAccountOnAndvari", FakeScene.FIRST_RUN, ServerResult.entries) { b ->
            val s = b.entry<EntryScreen.FirstRun>()
            call { a -> b.actions.createAccountOnAndvari(s, a) }
        },
        Ask("resumeOperatorHelp", FakeScene.FIRST_RUN_HELP_WAITING, ServerResult.entries) { b ->
            val s = b.entry<EntryScreen.FirstRun>()
            call { a -> b.actions.resumeOperatorHelp(s, a) }
        },
        Ask("removeHeldOperatorAccount", FakeScene.VAULTS, PlainResult.entries, guarded = true, prepare = { b ->
            b.api.fake.script.handoverMadeThisAccountTheOperator()
            b.seen()
            b.actions.askRemoveHeldOperator()
            assertTrue(b.actions.removeHeldAsked, "the bed: the confirmation is open")
        }) { b -> { a -> b.actions.removeHeldOperator(a) } },
        Ask("choosePublicInstance", FakeScene.SIGN_IN_SERVER, ServerResult.entries) { b ->
            val s = b.entry<EntryScreen.SignInServer>()
            call { a -> b.actions.choosePublicInstance(s, a) }
        },
        Ask("chooseOwnServer", FakeScene.SIGN_IN_SERVER, ServerResult.entries) { b ->
            val s = b.entry<EntryScreen.SignInServer>()
            call { a -> b.actions.chooseOwnServer(s, "https://vault.example.com", a) }
        },
        Ask("submitServerAddress", FakeScene.OWN_SERVER, ServerResult.entries) { b ->
            val s = b.entry<EntryScreen.OwnServer>()
            call { a -> b.actions.submitServerAddress(s, "https://vault.example.com", a) }
        },
        Ask("submitSignIn", FakeScene.SIGN_IN, SignInAnswer.entries) { b ->
            val s = b.entry<EntryScreen.SignIn>()
            call { a -> b.actions.submitSignIn(s, "ada@example.com", FakeScenes.PASSWORD, a) }
        },
        Ask("submitSignInCode", FakeScene.SIGN_IN_CODE_NEEDED, SignInAnswer.entries, guarded = true) { b ->
            val s = b.entry<EntryScreen.SignIn>()
            call { a -> b.actions.submitSignInCode(s, "123456", a) }
        },
        Ask("unlock", FakeScene.LOCKED, VaultUnlockResult.entries) { b ->
            val s = assertNotNull(b.api.snapshot.locked)
            call { a -> b.actions.unlock(s, FakeScenes.PASSWORD, a) }
        },
        Ask("quickUnlock", FakeScene.LOCKED, QuickUnlockResult.entries, guarded = true) { b ->
            val s = assertNotNull(b.api.snapshot.locked)
            call { a -> b.actions.quickUnlock(s, a) }
        },
    )

    private fun bedFor(ask: Ask): Bed = Bed(ask.scene).also { ask.prepare(it) }

    /** Attack: a call made after the model's end is never answered, and the screen waits for ever. */
    @Test
    fun aCallAfterTheModelsEndIsAnsweredOnceWithNull() {
        for (ask in asks) {
            val b = bedFor(ask)
            val call = ask.bind(b)
            b.m.close()
            val got = Got()
            call(got.callback)
            assertEquals(listOf<IntentResult?>(null),got.answers, "${ask.name}: once, with null")
            assertEquals(emptyList(), b.api.asked, "${ask.name}: nothing is asked")
            b.crashes.none()
        }
    }

    /** Attack: the snapshot cannot be read at the tap: nothing is launched, and the callback is never called. */
    @Test
    fun aCallWhoseSnapshotCannotBeReadIsAnsweredOnceWithNull() {
        for (ask in asks) {
            val b = bedFor(ask)
            val call = ask.bind(b)
            b.api.snapshotThrowsOnce = true
            val got = Got()
            call(got.callback)
            assertEquals(listOf<IntentResult?>(null),got.answers, "${ask.name}: once, with null")
            b.crashes.none()
        }
    }

    /** Attack: the model ends, or its scope ends with it, while a call is under way: the callback is called twice or never. */
    @Test
    fun aCallUnderWayWhenTheModelEndsIsAnsweredOnce() {
        for (ask in asks) {
            for (scopeEnds in listOf(false, true)) {
                val b = bedFor(ask)
                b.api.hold = CompletableDeferred()
                b.api.scripted = ask.values.first()
                val got = Got()
                ask.bind(b)(got.callback)
                assertEquals(emptyList(), got.answers, "${ask.name}: the bed: under way")
                b.m.close()
                if (scopeEnds) b.crashes.scope.cancel()
                b.api.hold?.complete(Unit)
                assertEquals(1, got.answers.size, "${ask.name}, the scope ends $scopeEnds: once: ${got.answers}")
                if (scopeEnds) assertNull(got.answers.single(), "${ask.name}: a cancelled call answers null")
                b.crashes.none()
            }
        }
    }

    /** Attack: the engine's member throws: the fault escapes, or the callback is not called. */
    @Test
    fun aFaultOfTheEngineIsContainedAndAnsweredOnceWithNull() {
        for (ask in asks) {
            val b = bedFor(ask)
            b.api.throws = true
            val got = Got()
            ask.bind(b)(got.callback)
            assertEquals(listOf<IntentResult?>(null),got.answers, "${ask.name}: once, with null")
            assertEquals(1, b.api.asked.size, "${ask.name}: the bed: asked")
            b.seen()
            assertEquals(ModelLine.WENT_WRONG, ownSaid(b.api, b.m), "${ask.name}: said in place as a contained fault")
            b.crashes.none()
        }
    }

    /** Attack: the screen's own callback throws: the throw reaches the model's scope or Swift. */
    @Test
    fun aThrowOfTheCallbackIsContained() {
        for (ask in asks) {
            for (closed in listOf(false, true)) {
                val b = bedFor(ask)
                b.api.scripted = ask.values.first()
                val call = ask.bind(b)
                if (closed) b.m.close()
                var calls = 0
                val thrown = runCatching { call { calls++; throw IllegalStateException("the screen's fault") } }.exceptionOrNull()
                assertNull(thrown, "${ask.name}, closed $closed: nothing escapes")
                assertEquals(1, calls, "${ask.name}, closed $closed: called once")
                b.crashes.none()
            }
        }
    }

    /** Attack: a button pressed twice: a callback is called twice, or not at all, or the engine is asked past its guard. */
    @Test
    fun aCallMadeTwiceQuicklyAnswersEachCallbackOnce() {
        for (ask in asks) {
            val b = bedFor(ask)
            b.api.hold = CompletableDeferred()
            b.api.scripted = ask.values.first()
            val call = ask.bind(b)
            val first = Got()
            val second = Got()
            call(first.callback)
            call(second.callback)
            if (ask.guarded) assertEquals(listOf<IntentResult?>(null),second.answers, "${ask.name}: the guard sends nothing, answered at once")
            b.api.hold?.complete(Unit)
            assertEquals(listOf<IntentResult?>(ask.values.first()), first.answers, "${ask.name}: the first gets its answer")
            assertEquals(1, second.answers.size, "${ask.name}: the second once")
            if (!ask.guarded) assertEquals(listOf<IntentResult?>(ask.values.first()), second.answers, "${ask.name}: the second its own answer")
            assertEquals(if (ask.guarded) 1 else 2, b.api.asked.size, "${ask.name}: asked as often as the guard allows")
            b.crashes.none()
        }
    }

    /** Attack: a screen no longer on show (the person moved on): what the engine answers for it is changed on the way. */
    @Test
    fun aScreenNoLongerShownGetsTheEnginesAnswerUnchanged() {
        for (ask in asks.filter { it.scene != FakeScene.LOCKED && !it.guarded }) {
            val b = bedFor(ask)
            val call = ask.bind(b)
            val before = b.api.snapshot.entry
            when (before) {
                is EntryScreen.FirstRun -> b.actions.openSignIn(before)
                else -> b.actions.back()
            }
            b.seen()
            assertTrue(b.api.snapshot.entry !== before, "${ask.name}: the bed: moved on")
            val got = Got()
            call(got.callback)
            assertEquals(listOf(b.api.lastAnswer), got.answers, "${ask.name}: the engine's answer")
            assertNotNull(b.api.lastAnswer, "${ask.name}: the engine answered")
            b.crashes.none()
        }
    }

    /** Attack: a value of a result type is lost or turned into another on the way to its callback. */
    @Test
    fun everyValueOfEveryResultReachesItsCallback() {
        for (ask in asks) {
            for (value in ask.values) {
                val b = bedFor(ask)
                b.api.scripted = value
                val got = Got()
                ask.bind(b)(got.callback)
                assertEquals(listOf<IntentResult?>(value), got.answers, "${ask.name}: $value")
                b.crashes.none()
            }
        }
    }

    /**
     * Attack: a method that only moves between screens moves another way than the contract's member, or lets a fault of
     * the shared code out into Swift.
     */
    @Test
    fun aMoveGoesThroughTheContractAndAFaultIsContained() {
        val b = Bed(FakeScene.FIRST_RUN)
        b.actions.openSignIn(b.entry())
        b.seen()
        b.actions.openPasswordSignIn(b.entry())
        b.seen()
        b.entry<EntryScreen.SignInServer>()
        b.actions.back()
        b.seen()
        b.entry<EntryScreen.SignInChoice>()
        b.actions.startOver()
        b.seen()
        b.crashes.none()

        // The snapshot cannot be read at the tap: the move returns, and the fault is said.
        b.api.snapshotThrowsOnce = true
        val thrown = runCatching { b.actions.back() }.exceptionOrNull()
        assertNull(thrown, "a move lets no fault out")
        assertNotNull(b.actions.wentWrong, "the fault is said")
        b.crashes.none()
    }

    // ---- the parts a screen watches ----

    private fun partsOf(a: IphoneActions): Map<IphoneScreenPart, Any?> = mapOf(
        IphoneScreenPart.SNAPSHOT to a.snapshot,
        IphoneScreenPart.SAID to a.said,
        IphoneScreenPart.WENT_WRONG to a.wentWrong,
        IphoneScreenPart.CONTENT to a.content,
        IphoneScreenPart.CONTENT_STATE to a.contentState,
        IphoneScreenPart.ITEM to a.itemOnShow,
        IphoneScreenPart.SAVED_SIGN_IN_UNREADABLE to a.savedSignInUnreadable,
        IphoneScreenPart.KIT_COVERED to a.kitCovered,
        IphoneScreenPart.KIT_COVERED_BY_FAULT to a.kitCoveredByFault,
        IphoneScreenPart.KIT_IDLE_WARNING to a.kitIdleWarning,
        IphoneScreenPart.KEEP_SCREEN_ON to a.keepScreenOn,
        IphoneScreenPart.KIT_REFUSAL to a.kitRefusal,
        IphoneScreenPart.SIGN_IN_CODE_SPENT to a.signInCodeSpent,
        IphoneScreenPart.REMOVE_HELD_ASKED to a.removeHeldAsked,
        IphoneScreenPart.SIGN_OUT_ASK to a.signOutAskShown,
        IphoneScreenPart.FORGET_UNKNOWN_ASKED to a.forgetUnknownAsked,
        IphoneScreenPart.NAME_ASK to a.nameAsk,
        IphoneScreenPart.FORGET_SERVER_ASK to a.forgetServerAsked,
        IphoneScreenPart.FORGET_OTHER_SERVER_ASK to a.forgetOtherServerAsked,
        IphoneScreenPart.HEALTH_TAB to a.healthTab,
    )

    /** Every getter is its flow's value now: the very object, or the same flag. The values, by part. */
    private fun gettersAreTheFlows(b: Bed, label: String): Map<IphoneScreenPart, Any?> {
        val parts = partsOf(b.actions)
        val watched = watchedOf(b.m)
        val modelParts = IphoneScreenPart.entries.filter { it != IphoneScreenPart.FORM }.toSet()
        assertEquals(modelParts, watched.map { it.first }.toSet(), "every part of the model's is watched")
        // The one-time code's beat, a device link's and the move run's flag are parts only to build the page again; a screen reads no value of them here.
        // So is whether andvari is the phone's AutoFill provider (the rows read it), and the ask of the phone's own
        // AutoFill settings, which Swift takes from the model ([IphoneTrustModel.takeAutofillSettingsAsk]), never reads,
        // and whether the lock screen's quick unlock is awaited (the lock screen's rows read it), and the sign of
        // Settings' last copy (Settings' rows read it), and the sign of the Password health page's last copy (the page's
        // rows read it, through [IphoneActions.healthCopied], only while the page stands).
        val redrawOnly = setOf(
            IphoneScreenPart.CODE_BEAT, IphoneScreenPart.DEVICE_LINK_BEAT, IphoneScreenPart.MOVE_RUN,
            IphoneScreenPart.AUTOFILL_PROVIDER, IphoneScreenPart.AUTOFILL_SETTINGS_ASK, IphoneScreenPart.LINKS_BEAT,
            IphoneScreenPart.LOCK_QUICK, IphoneScreenPart.SETTINGS_COPIED, IphoneScreenPart.HEALTH_COPIED,
        )
        assertEquals(modelParts - redrawOnly, parts.keys, "every other part of the model's has a getter")
        for ((part, flow) in watched.filter { it.first !in redrawOnly }) {
            val v = flow.value
            if (v is Boolean) assertEquals(v, parts[part], "$label: $part") else assertSame(v, parts[part], "$label: $part")
        }
        return parts
    }

    /**
     * Attack: a getter reads another part than its own, or a value of its own. Each getter is checked against its flow
     * in states where the flags a screen draws stand differently, so that no flag can stand in for another unseen.
     */
    @Test
    fun everyGetterIsItsPartsValueNow() {
        val seen = ArrayList<Map<IphoneScreenPart, Any?>>()

        val unreadable = Bed(FakeScene.FIRST_RUN, unreadable = true)
        seen += gettersAreTheFlows(unreadable, "saved sign-in unreadable")

        val code = Bed(FakeScene.SIGN_IN_CODE_NEEDED)
        code.api.scripted = SignInAnswer.UNREACHABLE
        code.actions.submitSignInCode(code.entry(), "123456") {}
        code.seen()
        seen += gettersAreTheFlows(code, "the code spent")

        val held = bedFor(asks.single { it.name == "removeHeldOperatorAccount" })
        seen += gettersAreTheFlows(held, "removal asked")

        val kit = Bed(FakeScene.KIT_REVEAL)
        seen += gettersAreTheFlows(kit, "a kit on show")

        val away = Bed(FakeScene.KIT_REVEAL)
        away.m.wentAway()
        seen += gettersAreTheFlows(away, "a kit covered as the app went away")

        val fault = Bed(FakeScene.KIT_REVEAL)
        fault.api.snapshotThrowsOnce = true
        fault.m.tick()
        seen += gettersAreTheFlows(fault, "a kit covered by a fault")

        val open = Bed(FakeScene.LOCKED)
        open.actions.unlock(assertNotNull(open.api.snapshot.locked), FakeScenes.PASSWORD) {}
        open.seen()
        assertNotNull(open.actions.content, "the bed: the vault's content")
        seen += gettersAreTheFlows(open, "the vault open")
        listOf(unreadable, code, held, kit, away, fault, open).forEach { it.crashes.none() }

        // The flags stand apart: for every two of them, one state where they differ.
        val flags = IphoneScreenPart.entries.filter { p -> seen.first()[p] is Boolean }
        assertEquals(6, flags.size, "the flags: $flags")
        for (x in flags) for (y in flags) {
            if (x != y) assertTrue(seen.any { it[x] != it[y] }, "$x and $y stand apart in one state")
        }
    }
}
