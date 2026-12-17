package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The journey's own kit (the one an unlock makes because no kit was ever saved) keeps the vault shut whatever its answer
 * leaves open: a lost answer, or a success whose piece id does not read, shows no kit there, keeps the person in the
 * journey and opens no vault; the journey asks again, and only a clear answer shows a kit, still before the vault.
 * Settings shows a kit the server may hold; the journey does not, because a check on this device would open the vault on
 * a kit the server may not hold.
 */
class KitJourneyLostAnswerTest {
    private val crypto = createCryptoProvider()

    private fun RestoredStopRig.Env.journeyKit(): EntryScreen.Kit {
        assertEquals(AppPhase.ENTRY, app.snapshot.phase, "still in the journey: no vault is open")
        val kit = assertIs<EntryScreen.Kit>(app.snapshot.entry, "the journey's kit screen")
        assertEquals(KitReason.NEVER_SAVED, kit.kit.reason)
        return kit
    }

    @Test fun aLostAnswerInTheJourneyKeepsThePersonInTheJourneyAndOpensNoVault() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.signUp()
        assertEquals(PlainResult.DONE, e.app.recovery.openRecovery())
        // The server takes every kit sent from here on: a new piece, held not confirmed.
        e.server.during[WireRoute.RECOVERY_SELF_SETUP] = {
            val a = e.instance.accounts.values.last()
            a.pieceId = "piece-held-at-the-server"
            a.recoveryConfirmed = false
        }
        // A Settings kit whose answer was lost: the read lowers the mark, so the next unlock is the journey's.
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        assertEquals(RecoveryChangeResult.DONE, e.app.recovery.makeKit(STRONG))
        assertFalse(e.app.keeper.session!!.recoveryConfirmed, "rig check: the mark is low")

        // The journey's own kit request: its answer is lost too.
        e.app.lock()
        assertEquals(VaultUnlockResult.DONE, e.app.unlock(assertNotNull(e.app.snapshot.locked), STRONG))
        var kit = e.journeyKit()
        assertEquals(KitStep.NOT_MADE, kit.kit.step, "a lost answer shows no kit in the journey")
        assertNull(e.app.kit.kitDocument(kit.kit), "no kit to save or print")

        // Asked again: an answer whose piece id does not read is no clear answer either.
        e.server.override[WireRoute.RECOVERY_SELF_SETUP] = WireResult.Ok("{\"pieceId\":\"not-a-piece\"}", 200)
        assertEquals(KitConfirmResult.UNREACHABLE, e.app.kit.retryKit(kit.kit, STRONG))
        kit = e.journeyKit()
        assertEquals(KitStep.NOT_MADE, kit.kit.step, "an id that does not read shows no kit in the journey")
        assertNull(e.app.kit.kitDocument(kit.kit))

        // A clear answer: the kit is shown, and the vault stays shut until it is checked.
        e.server.override.remove(WireRoute.RECOVERY_SELF_SETUP)
        assertEquals(KitConfirmResult.DONE, e.app.kit.retryKit(kit.kit, STRONG))
        kit = e.journeyKit()
        assertEquals(KitStep.REVEAL, kit.kit.step)
        assertNotNull(e.app.kit.kitDocument(kit.kit))
    }
}
