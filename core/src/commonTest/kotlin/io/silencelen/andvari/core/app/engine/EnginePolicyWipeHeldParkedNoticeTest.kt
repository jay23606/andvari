package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The opening line of the notice that a server's rule removed the offline copy, when held copies stay:
 *
 * - with changes parked with a held copy, it never says that every change in the removed copy had synced (one of them did
 *   not); it says that every change for the vaults the person still has had synced, and the held lines follow;
 * - with held copies and nothing parked, it still says that every change in that copy had synced;
 * - with no held copy, it still says that nothing was lost; a lost change still opens with the lost line.
 */
class EnginePolicyWipeHeldParkedNoticeTest {
    private val k = HeldWipeSteps(createCryptoProvider())

    /** A shared vault "Family" made here with one login in it, synced; its id. */
    private suspend fun liveFamily(d: HeldWipeDevice): String {
        val a = d.app
        assertEquals(VaultActionResult.DONE, a.vaults.createVault("Family"))
        val vaultId = d.home.logs.keys.last()
        val c = assertNotNull(a.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, k.login("inside"), vaultId))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        return vaultId
    }

    /** The server withholds [vaultId] and its rule forbids a copy; the next unlock removes the copy. Its notice. */
    private suspend fun withheldAndForbidden(d: HeldWipeDevice, vaultId: String): PolicyWipeNotice {
        d.home.gone[vaultId] = "removed"
        d.home.forbid = true
        k.unlock(d)
        k.runEnds(d)
        return assertNotNull(d.app.snapshot.policyWipe)
    }

    @Test fun aChangeParkedWithAHeldCopyNeverOpensWithEveryChangeInThatCopyHadSynced() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val vaultId = liveFamily(d)
        d.home.down = true
        assertEquals(ActionResult.Ok, assertNotNull(d.app.content).saveLogin(null, k.login("parked"), vaultId))
        d.app.lock()
        d.home.down = false
        val notice = withheldAndForbidden(d, vaultId)
        assertEquals(1, heldCountOf(notice), "setup: held")
        assertEquals(1, parkedCountOf(notice), "setup: parked")
        assertEquals(0, notice.notSent, "setup: nothing lost")
        val keys = notice.lines.map { it.key.name }
        assertFalse("POLICY_COPY_REMOVED_ALL_SYNCED" in keys, "never 'every change in that copy had synced' while a change is parked: $keys")
        assertEquals(
            listOf("POLICY_COPY_REMOVED_SYNCED_FOR_YOUR_VAULTS", "POLICY_COPY_HELD_KEPT_ONE", "POLICY_COPY_HELD_UNSENT_ONE"),
            keys,
            "it opens with 'every change for the vaults you still have had synced', then the held lines",
        )
        val first = notice.lines.first()
        assertEquals(notice.serverName, first.values[1], "{1} is the server's name")
        assertTrue(notice.serverName in first.english && '{' !in first.english, "the opening line names the server: ${first.english}")
    }

    @Test fun heldCopiesWithNothingParkedStillOpenWithEveryChangeInThatCopyHadSynced() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val vaultId = liveFamily(d)
        d.app.lock()
        val notice = withheldAndForbidden(d, vaultId)
        assertEquals(1, heldCountOf(notice), "setup: held")
        assertEquals(0, parkedCountOf(notice), "setup: parked")
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_ALL_SYNCED, CopyKey.POLICY_COPY_HELD_KEPT_ONE), notice.lines.map { it.key })
    }

    /** No held copy, held copies with nothing parked, and a lost change beside parked ones: each opens as before. */
    @Test fun everyOtherCaseOpensAsBefore() {
        fun keys(n: PolicyWipeNotice) = n.lines.map { it.key }
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST), keys(PolicyWipeNotice.of("o", "S", 0, 0, cannotTell = false)))
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_ALL_SYNCED, CopyKey.POLICY_COPY_HELD_KEPT),
            keys(PolicyWipeNotice.of("o", "S", 0, 0, cannotTell = false, held = 2)))
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_ONE_LOST, CopyKey.POLICY_COPY_HELD_KEPT_ONE, CopyKey.POLICY_COPY_HELD_UNSENT),
            keys(PolicyWipeNotice.of("o", "S", 1, 0, cannotTell = false, held = 1, parked = 2)))
    }
}
