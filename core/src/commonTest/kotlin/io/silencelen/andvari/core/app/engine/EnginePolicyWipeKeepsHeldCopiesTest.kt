package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A server's rule that forbids the offline copy removes the live copy and never a held one (spec 02 section 10.6: a held
 * copy is never dropped at a time the server names, and the server can never make a device drop it). The copies of
 * vaults the account no longer has (deleted, removed, withheld) stay on the device through the removal, sealed as
 * before, with the day they already had; the account's next unlock opens them; the notice counts them and never says
 * that nothing was lost while any is kept. Everything else the rule removes is still removed, and what waits is still sent
 * once and counted as before. Over the real engine and a server that keeps each vault's log and the items pushed.
 */
class EnginePolicyWipeKeepsHeldCopiesTest {
    private val k = HeldWipeSteps(createCryptoProvider())
    private val day = 86_400_000L
    private val hour = 3_600_000L

    private fun PolicyWipeNotice.keys(): List<CopyKey> = lines.map { it.key }

    /** The notice counts [held] kept copies, carries that number on a line, and never says that nothing was lost. */
    private fun assertSaysHeld(notice: PolicyWipeNotice, held: Int) {
        assertEquals(held, heldCountOf(notice), "the notice counts the held copies kept on this device")
        assertFalse(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST in notice.keys(), "never 'nothing was lost' while held copies are kept: ${notice.keys()}")
        assertTrue(notice.lines.none { it.english.contains("nothing was lost", ignoreCase = true) }, notice.lines.joinToString(" | ") { it.english })
        assertTrue(notice.lines.any { held.toString() in it.values }, "a line of the notice carries the number of held copies: ${notice.lines.map { it.values }}")
    }

    /**
     * The held copy of a deleted and purged vault, two changes waiting: the rule forbids the copy. The two are sent once and
     * the notice says so; the held copy stays at rest with its day and its one sealed item, the notice counts it, and after
     * a restart the account's next unlock opens it with the same day and its item.
     */
    @Test fun aHeldCopyOutlivesTheRulesRemovalWithItsDayAndOpensAtTheNextUnlock() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        k.waitingOffline(d, 2)
        val before = d.home.pushed.size
        k.removalByRule(d)
        // The rule still does its part: what waited was sent once, and only that.
        val sent = d.home.pushed.drop(before)
        assertEquals(2, sent.size, "the two waiting changes were sent once: $sent")
        assertTrue(sent.all { it.third == "applied" && it.first != f.vaultId }, "$sent")
        val notice = assertNotNull(d.app.snapshot.policyWipe, "the removal is said")
        assertEquals(0, notice.notSent)
        assertEquals(0, notice.unsure)
        assertFalse(notice.cannotTell)
        assertSaysHeld(notice, 1)
        // At rest: the held copy is there, with the day it had and its one item, sealed.
        val kept = assertNotNull(heldCopiesAtRest(d.app, d.files, origin, userId).firstOrNull { it.vault.vaultId == f.vaultId }, "the held copy is kept at rest")
        assertEquals(f.expungeAtMs, kept.expungeAt, "the rule does not change its day")
        assertEquals(1, kept.items.size)
        assertTrue(kept.items.none { (it.blob ?: "").contains(f.itemName) || (it.blob ?: "").contains("pw-${f.itemName}") }, "kept sealed")
        // The process ends; the next one says the same notice, and the account's next unlock opens the held copy.
        d.app.lock()
        k.restart(d)
        assertEquals(1, heldCountOf(assertNotNull(d.app.snapshot.policyWipe, "the notice is kept until it is read")))
        k.unlock(d)
        k.runEnds(d)
        val row = k.heldRow(d, f.vaultId)
        assertTrue(row.readable, "the held copy opens")
        assertEquals(f.expungeAtMs, row.expungeAtMs, "with the same day")
        assertEquals(listOf(f.itemName), assertNotNull(d.app.content).heldItems(f.vaultId).map { it.name })
        // The rule still forbids: the opening keeps nothing at rest of the live vaults.
        assertFalse(assertNotNull(d.app.vault).keptAtRest, "the live vaults are opened in memory under the rule")
    }

    /**
     * Control: everything else the rule removes is still removed: nothing of the live copy (its items, grants or queue)
     * stays at rest after the removal or after the next opening under the same rule, and nothing more is owed.
     */
    @Test fun everythingElseTheRuleRemovesIsStillRemoved() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        k.heldFamily(d)
        val (origin, userId) = k.account(d)
        k.waitingOffline(d, 2)
        k.removalByRule(d)
        assertNotNull(d.app.snapshot.policyWipe, "the removal is said")
        assertNull(liveCopyAtRest(d.app, d.files, origin, userId), "nothing of the live copy stays at rest")
        assertFalse(d.app.policyWipeOwed(origin, userId), "nothing more is owed")
        assertFalse(assertNotNull(d.app.vault).keptAtRest)
        d.app.lock()
        k.unlock(d)
        k.runEnds(d)
        assertNull(liveCopyAtRest(d.app, d.files, origin, userId), "nor after the next opening under the same rule")
        assertFalse(assertNotNull(d.app.vault).keptAtRest)
    }

    /** Nothing waits, one held copy: the notice is never "nothing was lost"; it counts the one held copy. */
    @Test fun theNoticeCountsTheHeldCopyAndNeverSaysNothingWasLost() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        k.heldFamily(d)
        k.removalByRule(d)
        val notice = assertNotNull(d.app.snapshot.policyWipe)
        assertEquals(0, notice.notSent)
        assertEquals(0, notice.unsure)
        assertFalse(notice.cannotTell)
        assertSaysHeld(notice, 1)
    }

    /** Control: with no held copy the notice is as before: one change sent, "nothing was lost", no held copy counted. */
    @Test fun withNoHeldCopyTheNoticeIsAsBefore() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        k.waitingOffline(d, 1)
        val before = d.home.pushed.size
        k.removalByRule(d)
        assertEquals(1, d.home.pushed.drop(before).count { it.third == "applied" })
        val notice = assertNotNull(d.app.snapshot.policyWipe)
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST), notice.keys())
        assertEquals(0, heldCountOf(notice))
    }

    /**
     * A held copy with three changes of its own parked in it (made on this device, never taken by the server): the removal
     * sends none of them (the vault is not the account's any more), and they stay with the held copy, at rest and at the
     * next unlock, where the copy keeps them unsaved. They are not counted as not sent (nothing of them is lost): the
     * notice counts them beside the held copies, also after a restart. The change that waited for the personal vault is
     * sent as before.
     */
    @Test fun aHeldCopysOwnParkedChangesAreNotSentAndStayWithIt() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        k.heldFamily(d)
        val (origin, userId) = k.account(d)
        k.waitingOffline(d, 1)
        d.app.lock()
        val parked = (1..3).map { Mutation("held-change-$it", "put", "held-item-$it", "held-vault", 1L) }
        val until = d.home.instance.now + 30 * day
        storeHeldCopy(d.app, d.files, origin, userId,
            HeldVaultRecord(WireVault("held-vault", "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, parked, until))
        val before = d.home.pushed.size
        k.removalByRule(d)
        val sent = d.home.pushed.drop(before)
        assertEquals(1, sent.count { it.third == "applied" }, "the personal vault's change was sent: $sent")
        assertTrue(sent.none { it.second.startsWith("held-change") }, "no parked change was sent: $sent")
        assertTrue(d.home.taken.none { it.startsWith("held-change") })
        val notice = assertNotNull(d.app.snapshot.policyWipe)
        assertEquals(0, notice.notSent, "the parked changes are not counted as not sent: they stay with their held copy")
        assertEquals(3, parkedCountOf(notice), "the notice counts them beside the held copies")
        assertTrue(heldCountOf(notice) >= 1, "the held copies are counted")
        assertFalse(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST in notice.keys())
        val kept = assertNotNull(heldCopiesAtRest(d.app, d.files, origin, userId).firstOrNull { it.vault.vaultId == "held-vault" }, "kept at rest")
        assertEquals(parked.map { it.mutationId }, kept.parked.map { it.mutationId }, "its changes stay with it")
        assertEquals(until, kept.expungeAt)
        d.app.lock()
        k.restart(d)
        val again = assertNotNull(d.app.snapshot.policyWipe, "the notice is kept until it is read")
        assertEquals(0, again.notSent)
        assertEquals(3, parkedCountOf(again), "the count is kept with the notice")
        k.unlock(d)
        k.runEnds(d)
        assertTrue(k.heldRow(d, "held-vault").keepsUnsaved, "the held copy keeps its unsaved changes")
        assertTrue(d.home.pushed.none { it.second.startsWith("held-change") }, "and none of them was sent after the unlock either")
    }

    /**
     * Spec 05 R11: under the rule the account's keys are not kept on the device, so the held copies kept through the
     * removal never open without the server. After a restart with no connection at all, whatever an unlock attempt does,
     * no held copy is read; once the server answers, the unlock opens it.
     */
    @Test fun anOfflineUnlockNeverOpensAHeldCopyKeptUnderTheRule() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        k.removalByRule(d)
        assertTrue(heldCopiesAtRest(d.app, d.files, origin, userId).any { it.vault.vaultId == f.vaultId }, "kept through the removal")
        d.app.lock()
        k.restart(d)
        d.home.offline = true
        d.app.unlock(assertNotNull(d.app.snapshot.locked), k.strong)
        k.runEnds(d)
        d.app.content?.let { c ->
            assertTrue(c.state.held.none { it.vaultId == f.vaultId && it.readable }, "no held copy is read without the server")
            assertEquals(emptyList(), runCatching { c.heldItems(f.vaultId).map { it.name } }.getOrDefault(emptyList()), "nothing of it is read")
        }
        if (d.app.snapshot.phase == AppPhase.UNLOCKED) d.app.lock()
        d.home.offline = false
        k.unlock(d)
        k.runEnds(d)
        assertTrue(k.heldRow(d, f.vaultId).readable, "with the server's answer the unlock opens it")
        assertEquals(listOf(f.itemName), assertNotNull(d.app.content).heldItems(f.vaultId).map { it.name })
    }

    /**
     * Control: held copies still go on their own day. A held copy whose day is an hour away and the purged vault's copy
     * (thirty days) are both kept through the removal; two hours later the next opening drops the first, at rest too, and
     * keeps the other.
     */
    @Test fun aHeldCopyStillGoesOnItsOwnDayAfterTheRulesRemoval() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        d.app.lock()
        val soon = d.home.instance.now + hour
        assertTrue(f.expungeAtMs > soon + hour, "rig: the purged vault's copy is kept well past the test's clock")
        storeHeldCopy(d.app, d.files, origin, userId,
            HeldVaultRecord(WireVault("soon-vault", "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, emptyList(), soon))
        k.removalByRule(d)
        val atRest = heldCopiesAtRest(d.app, d.files, origin, userId)
        assertEquals(soon, atRest.firstOrNull { it.vault.vaultId == "soon-vault" }?.expungeAt, "kept through the removal with its day")
        assertEquals(f.expungeAtMs, atRest.firstOrNull { it.vault.vaultId == f.vaultId }?.expungeAt, "kept through the removal with its day")
        d.app.lock()
        d.home.instance.now = soon + hour
        k.unlock(d)
        k.runEnds(d)
        val held = assertNotNull(d.app.content).state.held
        assertTrue(held.none { it.vaultId == "soon-vault" }, "its day is past: it goes")
        assertTrue(held.any { it.vaultId == f.vaultId }, "the other stays")
        assertTrue(heldCopiesAtRest(d.app, d.files, origin, userId).none { it.vault.vaultId == "soon-vault" }, "gone from rest too")
    }
}
