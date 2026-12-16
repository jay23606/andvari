package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.SyncEngineConflictCopySeam as Seam
import io.silencelen.andvari.core.model.Mutation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * How [SyncEngine] settles a conflict copy whose own put the server refuses ([SyncCopyRig.playConflict]): a put row
 * answered `rejected` gives the copy up once for every reason but `quota_exceeded` (it waits) and `unknown_attachment`
 * (its files go up once more first), a reason this build does not know included; a put answered 403 `no_write_grant` is
 * said to wait, as any waiting copy is, until a pull that started after that answer has shown the vault, and a run after
 * that pull gives it up once, in the form the vault takes.
 */
class SyncEngineConflictCopyRowReasonsTest {
    private fun isCopy(rig: SyncCopyRig, m: Mutation, itemId: String): Boolean =
        m.op == "put" && m.itemId != itemId && m.vaultId == rig.v && m.baseItemRev == 0L

    private fun copyPuts(rig: SyncCopyRig, itemId: String): List<String> =
        rig.server.trail.filter { it.startsWith("put:") && !it.startsWith("put:$itemId:") }

    /** Given up: nothing of the copy kept or said to wait, the given-up line said once, nothing in its place, the winner kept. */
    private fun givenUpOnce(rig: SyncCopyRig, p: PlayedSyncConflict, why: String) {
        assertTrue(Seam.versionsKept(rig).none { rig.carriesLosingText(it) }, "nothing of the copy waits once it is given up ($why)")
        assertFalse(Seam.toldCopyWaitsKept(rig.engine, rig.v), "no copy is said to wait once it is given up ($why)")
        assertFalse(Seam.toldCopyWaitsHeld(rig.engine, rig.v), "nor said to wait in this session ($why)")
        val line = assertNotNull(Seam.givenUpLine("Router"), "the given-up line exists in the approved wording ($why)")
        val said = Seam.linesSaid(rig.engine, rig.v)
        assertEquals(1, said.count { it == line }, "the person is told once that the copy could not be saved ($why): $said")
        assertTrue(rig.others(p.itemId).isEmpty(), "nothing landed in the copy's place ($why): ${rig.namesOf(rig.others(p.itemId))}")
        rig.assertWinnerKept(p, why)
    }

    @Test
    fun aCopyPutRejectedForAnyOtherReason_isGivenUpOnce() = runBlocking<Unit> {
        for (reason in listOf("item_purged", "a_reason_this_build_does_not_know")) {
            val rig = SyncCopyRig()
            val p = rig.playConflict { played -> rig.server.refuseRow = { m -> if (isCopy(rig, m, played.itemId)) reason else null } }
            rig.settle(3)
            assertEquals(1, copyPuts(rig, p.itemId).size, "the copy is put once and given up at that answer ($reason): ${rig.server.trail}")
            givenUpOnce(rig, p, "row $reason")
        }
    }

    @Test
    fun noWriteGrant_isSaidToWait_thenGivenUpOnceAfterALaterPull_inTheFormTheVaultTakes() = runBlocking<Unit> {
        val why = "push 403 no_write_grant"
        val rig = SyncCopyRig()
        val p = rig.playConflict { played -> rig.server.refusePush = { ms -> if (ms.any { isCopy(rig, it, played.itemId) }) 403 to "no_write_grant" else null } }
        assertTrue(copyPuts(rig, p.itemId).isEmpty() && "push-refused:403" in rig.server.trail, "rig: the push of the copy's put was answered 403 ($why): ${rig.server.trail}")
        assertTrue(Seam.toldCopyWaitsKept(rig.engine, rig.v), "said to wait before a pull showed the vault ($why): ${rig.engine.conflictCopyNotices().map { it.kind }}")
        assertTrue(Seam.versionsKept(rig).any { rig.carriesLosingText(it) }, "the losing version waits ($why)")
        val line = assertNotNull(Seam.givenUpLine("Router"), "the given-up line exists in the approved wording ($why)")
        assertEquals(0, Seam.linesSaid(rig.engine, rig.v).count { it == line }, "nothing given up at the answer ($why)")

        rig.settle(2)
        // The vault is still granted, to this account as a writer: the form that points to the item's history.
        givenUpOnce(rig, p, why)
    }
}
