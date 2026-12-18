package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.UnlockForFilling
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.NamespaceMover
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A followed move whose platform data did not move locks the vault ([EngineAppApi.moveHeld]). That lock ends the ask as
 * every other lock does: the grace and the one fill of a fill unlock go, and an action waiting on its ask ends with
 * nothing and never comes back.
 *
 * The vault opens at the new address only after the move is finished ([EngineInstance.finish]), and the first unlock
 * there takes the master password (the move takes the quick-unlock key), so each case finishes the move and unlocks
 * with the master password, one second later: well inside the 30 seconds of a grace that a lock did not end.
 */
class AskEndsAtAHeldMoveTest {
    private val crypto = createCryptoProvider()

    /** The platform's move of its own data: it fails until [works]. */
    private class Mover : NamespaceMover {
        var works = false
        override fun onMoved(from: String, to: String): Boolean = works
    }

    /** A phone on a server reached at its first address and at [MOVED], with a monotonic clock that only the test moves. */
    private class World(val crypto: CryptoProvider) {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val clocks = TestClocks(wall = instance.now)
        val mover = Mover()
        val app: EngineAppApi

        init {
            val there = object : WireClient by server {
                override val origin: String = MOVED
            }
            val engine = AppEngine(
                AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server, MOVED to there)),
                MemoryDeviceState(), MemoryDeviceState(), crypto, { instance.now }, baked = null, storeBuild = false,
                stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, clocks = clocks,
                namespaceMover = mover,
            )
            app = EngineAppApi(engine).also { it.start() }
        }

        val gate: AskAgainApi get() = assertNotNull(app as? AskAgainApi, "the engine answers the ask")

        private inline fun <reified T : EntryScreen> at(): T = assertIs<T>(app.snapshot.entry, "on ${app.snapshot.entry}")

        /** Typed address, Trust Gate, sign-up, kit: the vault is open. */
        suspend fun signUp() {
            val a = app
            a.entry.openOwnServer(at())
            assertEquals(ServerResult.DONE, a.entry.submitServerAddress(at(), "h.example"))
            assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(at()))
            assertEquals(ServerResult.DONE, a.entry.createAccountHere(at()))
            assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(at(), "alice@example.com", true))
            assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(at(), "482915"))
            assertEquals(CreateAccountResult.DONE, a.entry.createAccount(at(), NewAccountInput("", "Alice", RestoredStopRig.STRONG, true)))
            val kit = at<EntryScreen.Kit>()
            val doc = assertNotNull(a.kit.kitDocument(kit.kit))
            a.kit.proceedToConfirm(kit.kit)
            val confirm = at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
            assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the rig: the vault is open")
        }

        /** A login "Bank" whose password is [AskCanary.PASSWORD], saved: its id. */
        suspend fun saveBank(): String {
            val c = assertNotNull(app.content, "the rig: the vault is open")
            val bank = LoginInput("Bank", "me", AskCanary.PASSWORD, listOf("https://bank.test"), "", "", false)
            assertEquals(ActionResult.Ok, c.saveLogin(null, bank, null), "the rig: the login is saved")
            return c.state.items.single { it.name == "Bank" }.itemId
        }

        /** What one show of [itemId]'s password handed over, in order, as it comes. */
        fun show(itemId: String): List<String?> =
            ArrayList<String?>().also { got -> gate.requestSecret(itemId, SecretField.PASSWORD, SecretUse.SHOW) { got += it } }

        fun asking(): AskState.Asking = assertIs<AskState.Asking>(app.snapshot.ask, "an ask is on show")

        fun yes() = gate.answerAskWithPassword(RestoredStopRig.STRONG.toCharArray())

        /** The server's operator signs the next card, naming [MOVED]; the person follows it, the platform's data does not move. */
        suspend fun followAHeldMove() {
            val s = instance
            s.cards += InstanceCard.sign(
                crypto, s.operatorSign,
                CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), MOVED, "Home", s.kind,
                    "99999999-9999-4999-8999-999999999999", Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
            )
            assertIs<CardStatus.Moved>((app.instance as EngineInstance).refresh(), "the rig: the app finds the move")
            val card = assertIs<InstanceCardState.Moved>(app.snapshot.instance?.card, "the rig: the move's card is on show")
            assertEquals(MoveResult.NOT_FINISHED, app.instance.followMove(card), "the rig: the platform's data did not move")
            assertEquals(AppPhase.LOCKED, app.snapshot.phase, "the rig: the held move locks the vault")
        }

        /** The platform moves its data and the move is finished; a second later the person unlocks with the master password. */
        suspend fun finishTheMoveAndUnlock() {
            mover.works = true
            val unfinished = assertNotNull(app.snapshot.instance?.unfinishedMove, "the rig: the move waits to be finished")
            assertEquals(MoveResult.DONE, app.instance.finishMove(unfinished), "the rig: the move is finished")
            instance.now += 1_000L
            clocks.advance(1_000L)
            assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked, "the rig: on the lock screen"), RestoredStopRig.STRONG))
            assertEquals(MOVED, app.keeper.established?.origin, "the rig: the vault is open at the new address")
        }
    }

    @Test fun aHeldMoveEndsTheGrace_anUnlockWithin30SecondsStillAsksBeforeAShow() = runBlocking<Unit> {
        val w = World(crypto)
        w.signUp()
        val bank = w.saveBank()
        val first = w.show(bank)
        w.asking()
        w.yes()
        assertEquals(listOf<String?>(AskCanary.PASSWORD), first, "the rig: the yes opens the grace and hands the value over once")
        w.followAHeldMove()
        w.finishTheMoveAndUnlock()
        val got = w.show(bank)
        assertTrue(got.isEmpty(), "the grace outlived the lock of a held move: handed $got")
        assertEquals(SecretUse.SHOW, w.asking().use, "the show is asked")
        w.yes()
        assertEquals(listOf<String?>(AskCanary.PASSWORD), got, "after the yes, once")
    }

    @Test fun aHeldMoveEndsTheOneFillOfAFillUnlock_aPickWithin30SecondsIsAsked() = runBlocking<Unit> {
        val w = World(crypto)
        w.signUp()
        val bank = w.saveBank()
        w.app.lock()
        val fill = assertNotNull(w.app as? UnlockForFilling)
        assertEquals(VaultUnlockResult.DONE, fill.unlockForFilling(assertNotNull(w.app.snapshot.locked), RestoredStopRig.STRONG, null), "the rig: the fill unlock")
        w.followAHeldMove()
        w.finishTheMoveAndUnlock()
        val picked = ArrayList<FillCredential?>()
        w.app.fillOnePick(bank) { picked += it }
        assertTrue(picked.isEmpty(), "the one fill of a fill unlock outlived the lock of a held move")
        assertEquals(SecretUse.FILL, w.asking().use, "the pick is asked")
        w.yes()
        assertEquals(AskCanary.PASSWORD, picked.single()?.password, "after the yes, once")
    }

    @Test fun aShowWaitingAtAHeldMoveEndsWithNothing_andTheUnlockDoesNotResumeIt() = runBlocking<Unit> {
        val w = World(crypto)
        w.signUp()
        val bank = w.saveBank()
        val waiting = w.show(bank)
        w.asking()
        w.followAHeldMove()
        assertEquals(listOf<String?>(null), waiting, "the waiting show ends with nothing at the lock")
        assertNull(w.app.snapshot.ask, "the ask on show goes with the lock")
        w.finishTheMoveAndUnlock()
        assertNull(w.app.snapshot.ask, "no ask comes back at the unlock")
        assertEquals(listOf<String?>(null), waiting, "nothing more is handed over after the unlock")
    }

    private companion object {
        const val MOVED = "https://moved.example"
    }
}
