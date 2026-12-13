package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A server that wants a device's held copy gone cannot get it gone with the rule that forbids the offline copy: not by
 * turning the rule off and on again, within one opening or across openings, and not by withholding a vault and forbidding
 * the copy in the same moment. Over the real engine and a server that answers as told.
 */
class EnginePolicyWipeHeldServerTest {
    private val k = HeldWipeSteps(createCryptoProvider())

    /** A shared vault "Family" made here with one login [itemName] in it, still served; its id. Unlocked at the end. */
    private suspend fun liveFamily(d: HeldWipeDevice, itemName: String = "inside"): String {
        val a = d.app
        assertEquals(VaultActionResult.DONE, a.vaults.createVault("Family"))
        val vaultId = d.home.logs.keys.last()
        val c = assertNotNull(a.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, k.login(itemName), vaultId))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        return vaultId
    }

    /** The held copy of [vaultId] is at rest for the account, with [day]. */
    private fun assertKeptAtRest(d: HeldWipeDevice, origin: String, userId: String, vaultId: String, day: Long, what: String) {
        val kept = heldCopiesAtRest(d.app, d.files, origin, userId).firstOrNull { it.vault.vaultId == vaultId }
        assertEquals(day, kept?.expungeAt, "$what: the held copy is at rest with its day")
    }

    /**
     * Within one opening the server's rule is read as forbidding, allowing, forbidding, three times over: each forbidding
     * read removes what it removes, and the held copy stays at rest with its day; the next unlock opens it.
     */
    @Test fun aRuleTurnedOffOnAndOffWithinOneOpeningNeverRemovesAHeldCopy() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        for (round in 1..3) {
            d.home.forbid = true
            d.app.policies.fetch(d.app.clientFor(origin), d.home.instance.now)
            k.runEnds(d)
            assertKeptAtRest(d, origin, userId, f.vaultId, f.expungeAtMs, "round $round, forbidden")
            d.home.forbid = false
            d.app.policies.fetch(d.app.clientFor(origin), d.home.instance.now)
            k.runEnds(d)
            assertKeptAtRest(d, origin, userId, f.vaultId, f.expungeAtMs, "round $round, allowed again")
        }
        d.home.forbid = true
        d.app.policies.fetch(d.app.clientFor(origin), d.home.instance.now)
        k.runEnds(d)
        assertKeptAtRest(d, origin, userId, f.vaultId, f.expungeAtMs, "forbidden at the end")
        d.app.lock()
        k.restart(d)
        k.unlock(d)
        k.runEnds(d)
        val row = k.heldRow(d, f.vaultId)
        assertTrue(row.readable)
        assertEquals(f.expungeAtMs, row.expungeAtMs)
        assertEquals(listOf(f.itemName), assertNotNull(d.app.content).heldItems(f.vaultId).map { it.name })
    }

    /**
     * Across openings: the rule forbids (a change waits at the first, so that removal has something to send), is lifted,
     * and forbids again, three times. The held copy is kept through each removal with its day, and opens at the end.
     */
    @Test fun aRuleTurnedOffAndOnAgainAcrossOpeningsNeverRemovesAHeldCopy() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        k.waitingOffline(d, 1)
        for (round in 1..3) {
            k.removalByRule(d)
            assertKeptAtRest(d, origin, userId, f.vaultId, f.expungeAtMs, "removal $round")
            d.app.lock()
            d.home.forbid = false
            k.unlock(d)
            k.runEnds(d)
            d.app.lock()
            k.unlock(d)
            k.runEnds(d)
            assertKeptAtRest(d, origin, userId, f.vaultId, f.expungeAtMs, "lifted after removal $round")
        }
        d.app.lock()
        k.restart(d)
        k.removalByRule(d)
        val row = k.heldRow(d, f.vaultId)
        assertTrue(row.readable)
        assertEquals(f.expungeAtMs, row.expungeAtMs)
        assertEquals(listOf(f.itemName), assertNotNull(d.app.content).heldItems(f.vaultId).map { it.name })
    }

    /**
     * Control (the road the next cases take): a vault the server stops serving with no verified reason is withheld. The
     * device keeps its copy in place, read-only (spec 02 section 10.6): the vault is still listed, its item is still there
     * under it, the copy at rest marks it taken away, the person is told it was withheld, and nothing of it is in the
     * holding area (that is for a verified departure only).
     */
    @Test fun aVaultTheServerStopsServingStaysOnTheDeviceReadOnly() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val vaultId = liveFamily(d)
        val (origin, userId) = k.account(d)
        d.home.gone[vaultId] = "removed"
        val c = assertNotNull(d.app.content)
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertTrue(c.state.vaults.any { it.vaultId == vaultId }, "the vault is still listed")
        assertEquals(listOf("inside"), c.state.items.filter { it.vaultId == vaultId }.map { it.name }, "its item is still there, under it")
        val copy = assertNotNull(d.files.caches[k.copyName(d, origin, userId)], "the copy is at rest")
        assertEquals("1", copy.clientState(ItemStore.TAKEN_AWAY_PREFIX + vaultId), "the copy marks the vault taken away: read-only")
        assertTrue(assertNotNull(d.app.vault).items.notices().any { it.vaultId == vaultId && it.kind == ItemNotice.WITHHELD }, "the person is told it was withheld")
        assertTrue(c.state.vaultNotices.any { it.warning }, "the notice shows as a warning")
        assertTrue(c.state.held.none { it.vaultId == vaultId }, "nothing of it is in the holding area")
    }

    /**
     * While the device is locked the server, in one change, stops serving a vault (naming it among the vaults the account
     * lost) and forbids the copy. The next unlock reads both, in whichever order the engine reads them: the vault's copy is
     * held, kept through the removal, counted by the notice, and opened by the unlock after a restart.
     */
    @Test fun aServerThatStopsServingAVaultAndForbidsTheCopyAtOnceStillLeavesAHeldCopy() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val vaultId = liveFamily(d)
        val (origin, userId) = k.account(d)
        d.app.lock()
        d.home.gone[vaultId] = "removed"
        d.home.forbid = true
        k.unlock(d)
        k.runEnds(d)
        val notice = assertNotNull(d.app.snapshot.policyWipe, "the removal is said")
        assertEquals(1, heldCountOf(notice), "the held copy is counted")
        val kept = assertNotNull(heldCopiesAtRest(d.app, d.files, origin, userId).firstOrNull { it.vault.vaultId == vaultId }, "the vault's copy is held at rest")
        assertEquals(1, kept.items.size)
        d.app.lock()
        k.restart(d)
        k.unlock(d)
        k.runEnds(d)
        assertTrue(k.heldRow(d, vaultId).readable)
        assertEquals(listOf("inside"), assertNotNull(d.app.content).heldItems(vaultId).map { it.name })
    }

    /**
     * The same change at the server, and the rule is read BEFORE the device learns that the vault is no longer served:
     * the unlock's pull gets no answer, the read of the rules forbids the copy and the network comes back with it. The
     * live copy is not wiped before the device learns of the withholding (spec 02 section 10.6): the vault's copy is held,
     * kept through the removal, counted, and opened by the unlock after a restart.
     */
    @Test fun theRuleReadBeforeThePullThatNamesTheVaultGoneStillLeavesAHeldCopy() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val vaultId = liveFamily(d)
        val (origin, userId) = k.account(d)
        d.app.lock()
        d.home.gone[vaultId] = "removed"
        d.home.forbid = true
        d.home.down = true
        d.home.upAfterPolicy = true
        k.unlock(d)
        k.runEnds(d)
        val notice = assertNotNull(d.app.snapshot.policyWipe, "the removal is said")
        assertEquals(1, heldCountOf(notice), "the held copy is counted")
        val kept = assertNotNull(heldCopiesAtRest(d.app, d.files, origin, userId).firstOrNull { it.vault.vaultId == vaultId }, "the vault's copy is held at rest")
        assertEquals(1, kept.items.size)
        d.app.lock()
        k.restart(d)
        k.unlock(d)
        k.runEnds(d)
        assertTrue(k.heldRow(d, vaultId).readable)
        assertEquals(listOf("inside"), assertNotNull(d.app.content).heldItems(vaultId).map { it.name })
    }

    /**
     * The rule forbids first (its removal runs while the vault is still served); later in the same opening the server
     * stops serving the vault and the opening's pull learns it. The held copy is written sealed to the device's held store
     * at once, outlives a restart, and opens at the next unlock.
     */
    @Test fun aVaultTheServerStopsServingAfterTheRulesRemovalIsHeldAtRestAtOnce() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val vaultId = liveFamily(d)
        val (origin, userId) = k.account(d)
        k.removalByRule(d)
        assertNotNull(d.app.snapshot.policyWipe, "rig: the removal ran")
        assertTrue(heldCopiesAtRest(d.app, d.files, origin, userId).none { it.vault.vaultId == vaultId }, "rig: nothing of it is held yet")
        d.home.gone[vaultId] = "removed"
        assertEquals(ActionResult.Ok, assertNotNull(d.app.content).syncQuietly())
        val kept = assertNotNull(heldCopiesAtRest(d.app, d.files, origin, userId).firstOrNull { it.vault.vaultId == vaultId }, "held at rest at once")
        assertEquals(1, kept.items.size)
        assertTrue(kept.items.none { (it.blob ?: "").contains("inside") }, "kept sealed")
        d.app.lock()
        k.restart(d)
        k.unlock(d)
        k.runEnds(d)
        assertTrue(k.heldRow(d, vaultId).readable)
        assertEquals(kept.expungeAt, k.heldRow(d, vaultId).expungeAtMs)
        assertEquals(listOf("inside"), assertNotNull(d.app.content).heldItems(vaultId).map { it.name })
    }
}
