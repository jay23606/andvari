package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * An answer that arrives after a lock and a new opening of the same account: one that says the work was done says
 * nothing (the work was made, and doing it again would make it twice); one that is not done is said as the lock that
 * overtook it, once for the earlier opening; another account's answer says and shows nothing.
 */
class IphoneLaterOpeningDoneTest {
    /** The fake, whose create of a shared vault records each name asked and waits for the case's answer when held. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val asked = ArrayList<String>()
        val gates = ArrayDeque<CompletableDeferred<VaultActionResult>>()

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun createVault(name: String): VaultActionResult {
                asked += name
                val gate = gates.removeFirstOrNull() ?: return VaultActionResult.DONE
                return gate.await()
            }
        }

        override val vaults: SharedVaultsApi get() = Vaults(fake.vaults)

        /** The next create not yet held waits until the case answers it. */
        fun hold(): CompletableDeferred<VaultActionResult> = CompletableDeferred<VaultActionResult>().also { gates.addLast(it) }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)

        fun open() {
            screens.actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        /** The create pressed on the Sharing page with [typed] in the name field. */
        fun create(typed: String) {
            press(CREATE).tap.press(mapOf(NAME to typed))
            seen()
        }

        /** A create asked through the model's plain road, as the older screens ask it; [step] is its screen's step. */
        fun runCreate(step: (VaultActionResult) -> Unit = {}) {
            m.run({ vaults.createVault("Trips") }, step)
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        /** A lock, then a new opening of the same account. */
        fun reopen() {
            screens.actions.lock()
            seen()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
            unlock()
        }

        /** Signed out, then another account's vault opened. */
        fun anotherAccount() {
            m.run({ signOut() })
            seen()
            signInThroughTheModel(api.fake, m)
            seen()
        }

        fun own(): ModelLine? = m.said.value?.words?.own
    }

    private companion object {
        const val NAME = "vault.sharing.create.name"
        const val CREATE = "vault.sharing.create"
    }

    /** Attack: a create that was done, answered after a lock and a new opening, is told to be done again. */
    @Test
    fun aDoneInALaterOpeningSaysNothing() {
        // The Sharing page's create.
        run {
            val b = Bed()
            b.open()
            val gate = b.api.hold()
            b.create("Team")
            b.reopen()
            b.open()
            assertNull(b.m.said.value, "the bed: nothing said before the answer")
            gate.complete(VaultActionResult.DONE)
            b.seen()
            assertNull(b.m.said.value, "a done answer in a later opening")
            b.create("Two")
            assertEquals(listOf("Team", "Two"), b.api.asked, "the next press asks")
            b.crashes.none()
        }
        // An older action on the plain road.
        run {
            val b = Bed()
            val gate = b.api.hold()
            b.runCreate()
            b.reopen()
            assertNull(b.m.said.value, "the bed: nothing said before the answer")
            gate.complete(VaultActionResult.DONE)
            b.seen()
            assertNull(b.m.said.value, "a done answer in a later opening")
            b.crashes.none()
        }
    }

    /** Attack: work that was not done, answered in a later opening, says nothing, says twice, or a done answer used up the once. */
    @Test
    fun aNotDoneInALaterOpeningIsTheLocksLineOnceEvenAfterADone() {
        val b = Bed()
        val first = b.api.hold()
        val second = b.api.hold()
        val third = b.api.hold()
        b.runCreate()
        b.runCreate()
        b.runCreate()
        b.reopen()
        first.complete(VaultActionResult.DONE)
        b.seen()
        assertNull(b.m.said.value, "the done answer says nothing")
        second.complete(VaultActionResult.NOT_ALLOWED)
        b.seen()
        assertEquals(ModelLine.LOCK_OVERTOOK, b.own(), "not done, after a done of the same earlier opening")
        assertNull(b.m.said.value?.result, "never the answer itself")
        b.m.say(ModelLine.WENT_WRONG)
        third.complete(VaultActionResult.CHANGED_MEANWHILE)
        b.seen()
        assertEquals(ModelLine.WENT_WRONG, b.own(), "said once for the earlier opening")
        b.crashes.none()
    }

    /** Attack: a lock or a contained fault thrown into a later opening is said otherwise, runs the step, or locks the new opening. */
    @Test
    fun aLockOrAFaultThrownIntoALaterOpeningIsSaidAsBefore() {
        for (thrown in listOf<Throwable>(KeysGoneException(), IllegalStateException("k9-fault"))) {
            val b = Bed()
            var stepped = false
            val gate = b.api.hold()
            b.runCreate { stepped = true }
            b.reopen()
            gate.completeExceptionally(thrown)
            b.seen()
            assertEquals(ModelLine.LOCK_OVERTOOK, b.own(), "$thrown")
            assertFalse(stepped, "no step for a throw: $thrown")
            assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the new opening stays open: $thrown")
            b.crashes.none()
        }
    }

    /** Attack: another account's late answer is said or shown there, or its step runs there. */
    @Test
    fun anotherAccountsAnswerSaysAndShowsNothingAndItsStepDoesNotRun() {
        for (r in listOf(VaultActionResult.DONE, VaultActionResult.NOT_ALLOWED)) {
            val b = Bed(FakeScene.LOCKED)
            b.unlock()
            var stepped = false
            val gate = b.api.hold()
            b.runCreate { stepped = true }
            b.anotherAccount()
            val before = b.m.said.value
            gate.complete(r)
            b.seen()
            assertSame(before, b.m.said.value, "$r")
            assertFalse(stepped, "$r")
            b.crashes.none()
        }
    }

    /** Attack: the screen's step is skipped for an answer in a later opening of the same account. */
    @Test
    fun theStepRunsForAnAnswerInALaterOpeningOfTheSameAccount() {
        for (r in listOf(VaultActionResult.DONE, VaultActionResult.NOT_ALLOWED)) {
            val b = Bed()
            var got: VaultActionResult? = null
            val gate = b.api.hold()
            b.runCreate { got = it }
            b.reopen()
            gate.complete(r)
            b.seen()
            assertEquals(r, got, "the step ran")
            b.crashes.none()
        }
    }

    /** Attack: in the opening it was asked in, a done answer is said otherwise, or a stale one under a lock is not the lock. */
    @Test
    fun inTheSameOpeningNothingChanges() {
        val b = Bed()
        val gate = b.api.hold()
        b.runCreate()
        gate.complete(VaultActionResult.DONE)
        b.seen()
        val expected = b.m.wordsFor(VaultActionResult.DONE)
        val said = b.m.said.value
        if (expected == null) {
            assertNull(said, "done says what it says")
        } else {
            assertEquals(expected.own, said?.words?.own)
            assertEquals(expected.key, said?.words?.key)
        }
        val stale = b.api.hold()
        b.runCreate()
        b.screens.actions.lock()
        b.seen()
        stale.complete(VaultActionResult.STALE)
        b.seen()
        assertEquals(ModelLine.LOCK_OVERTOOK, b.own(), "stale under a lock")
        b.crashes.none()
    }

    /** A line another action said in the later opening stays when a late done answer arrives. */
    @Test
    fun aLineSaidInTheLaterOpeningStaysWhenALateDoneArrives() {
        val b = Bed()
        val gate = b.api.hold()
        b.runCreate()
        b.reopen()
        b.m.say(ModelLine.WENT_WRONG)
        gate.complete(VaultActionResult.DONE)
        b.seen()
        assertEquals(ModelLine.WENT_WRONG, b.own())
        b.crashes.none()
    }

    /** A caller's own words for a done answer: said in the opening it was asked in, nothing in a later one; the step runs. */
    @Test
    fun aCallersOwnWordsForADoneAreSaidOnlyInItsOwnOpening() {
        val b = Bed()
        val same = b.api.hold()
        b.m.runSaying({ vaults.createVault("A") }, { _: VaultActionResult -> Words.own(ModelLine.WENT_WRONG) })
        b.seen()
        same.complete(VaultActionResult.DONE)
        b.seen()
        assertEquals(ModelLine.WENT_WRONG, b.own(), "same opening: the caller's line")
        val late = b.api.hold()
        var stepped = false
        b.m.runSaying({ vaults.createVault("B") }, { _: VaultActionResult -> Words.own(ModelLine.WENT_WRONG) }) { stepped = true }
        b.seen()
        b.reopen()
        assertNull(b.m.said.value, "the bed: nothing before")
        late.complete(VaultActionResult.DONE)
        b.seen()
        assertNull(b.m.said.value, "later opening: nothing")
        assertTrue(stepped, "the step ran")
        b.crashes.none()
    }
}
