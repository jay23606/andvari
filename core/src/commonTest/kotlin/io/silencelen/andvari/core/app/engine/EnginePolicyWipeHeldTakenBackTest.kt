package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Every held copy a copy at rest takes back from the held store opens, whatever made it, and a held copy that goes leaves
 * no mark behind:
 *
 * - a held copy of a vault its owner deleted while the rule forbids a copy opens once the rule allows it again, read-only,
 *   with nothing sent for it, also after a restart;
 * - a held copy brought back while the rule forbids leaves no mark in the held store, and a later held copy of the same
 *   vault starts without one and opens once the rule allows a copy, read-only;
 * - a held copy at rest that ends by its day, is brought back, or is removed from the device leaves no mark in the copy.
 */
class EnginePolicyWipeHeldTakenBackTest {
    private val k = HeldWipeSteps(createCryptoProvider())
    private val day = 24L * 3600 * 1000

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

    /** The rule turns to [forbid]; locked and opened twice, so the second opening is under the rule as last read. */
    private suspend fun rule(d: HeldWipeDevice, forbid: Boolean) {
        d.app.lock()
        d.home.forbid = forbid
        k.unlock(d)
        k.runEnds(d)
        d.app.lock()
        k.unlock(d)
        k.runEnds(d)
    }

    /** Locked, the app starts again, opened. */
    private suspend fun restarted(d: HeldWipeDevice) {
        d.app.lock()
        k.restart(d)
        k.unlock(d)
        k.runEnds(d)
    }

    /** Signed up at rest, "Family" made, then withheld by the server as the rule turns to forbid a copy: its id. */
    private suspend fun withheldUnderTheRule(d: HeldWipeDevice): String {
        k.signedUpAtRest(d)
        val vaultId = liveFamily(d)
        d.app.lock()
        d.home.gone[vaultId] = "removed"
        d.home.forbid = true
        k.unlock(d)
        k.runEnds(d)
        assertEquals(1, heldCountOf(assertNotNull(d.app.snapshot.policyWipe)), "setup: held")
        return vaultId
    }

    /** The owner deletes [vaultId] in this opening and the server stops serving it: a held copy of it is made. */
    private suspend fun ownerDeletes(d: HeldWipeDevice, vaultId: String) {
        val c = assertNotNull(d.app.content)
        val row = assertNotNull(d.app.snapshot.account).vaults.single { it.vaultId == vaultId }
        assertEquals(VaultActionResult.DONE, d.app.vaults.deleteVault(row), "setup: the owner deletes it")
        assertEquals(ActionResult.Ok, c.syncQuietly())
        d.home.gone[vaultId] = "deleted"
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertTrue(c.state.held.any { it.vaultId == vaultId }, "setup: a held copy of it ${c.state.held.map { it.vaultId }}")
    }

    /** Every held.* record of [vaultId] in every file on the device, as file:key=value. */
    private fun heldStates(d: HeldWipeDevice, vaultId: String): List<String> =
        d.files.caches.flatMap { (name, c) -> c.clientStates("held.").filter { it.first.endsWith(vaultId) }.map { "$name:${it.first}=${it.second}" } }

    /** The marks to open again for [vaultId] in the account's held store. */
    private fun storeMarks(d: HeldWipeDevice, vaultId: String): List<String> {
        val (o, u) = k.account(d)
        val name = EngineHeldStore.fileName(d.app, o, u)
        return d.files.caches[name]?.clientStates("held.reopens.")?.filter { it.first.endsWith(vaultId) }?.map { "${it.first}=${it.second}" }.orEmpty()
    }

    private fun applied(d: HeldWipeDevice, vaultId: String) = d.home.pushed.count { it.first == vaultId && it.third == "applied" }

    /** The held copy of [vaultId] reads, takes no write, and nothing of it is sent. */
    private suspend fun readOnly(d: HeldWipeDevice, vaultId: String, what: String) {
        val before = applied(d, vaultId)
        val c = assertNotNull(d.app.content)
        val r = c.saveLogin(null, k.login("not-$what"), vaultId)
        assertTrue(r != ActionResult.Ok, "saving into the held copy is refused ($what): $r")
        repeat(2) { c.syncQuietly() }
        assertEquals(before, applied(d, vaultId), "nothing is sent for it ($what): ${d.home.pushed}")
        assertTrue(c.heldItems(vaultId).none { it.name.startsWith("not-") }, "the held copy took no write ($what)")
    }

    /** Forbid, allow, forbid, allow: the held copy of the withheld vault is at rest in the copy and reads. */
    private suspend fun heldAtRestAfterTwoAllows(d: HeldWipeDevice): String {
        val vaultId = withheldUnderTheRule(d)
        rule(d, forbid = false)
        rule(d, forbid = true)
        rule(d, forbid = false)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "setup: the copy is at rest")
        assertTrue(k.heldRow(d, vaultId).readable, "setup: the held copy reads")
        return vaultId
    }

    @Test fun aHeldCopyOfAVaultItsOwnerDeletedUnderTheRuleOpensOnceAllowed() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val vaultId = liveFamily(d)
        rule(d, forbid = true)
        ownerDeletes(d, vaultId)
        assertTrue(k.heldRow(d, vaultId).readable, "setup: it reads under the rule")
        rule(d, forbid = false)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "setup: the copy is at rest again")
        assertTrue(k.heldRow(d, vaultId).readable, "the held copy of a vault its owner deleted under the rule opens once the rule allows a copy")
        assertEquals(listOf("inside"), assertNotNull(d.app.content).heldItems(vaultId).map { it.name }, "its item is there")
        readOnly(d, vaultId, "allowed")
        restarted(d)
        assertTrue(k.heldRow(d, vaultId).readable, "and after a restart")
        readOnly(d, vaultId, "after a restart")
    }

    /** A held copy of the withheld vault taken back once, then brought back while the rule forbids a copy again: its id. */
    private suspend fun broughtBackUnderTheRule(d: HeldWipeDevice): String {
        val vaultId = withheldUnderTheRule(d)
        rule(d, forbid = false)
        rule(d, forbid = true)
        d.home.gone.remove(vaultId)
        val c = assertNotNull(d.app.content)
        repeat(3) { c.syncQuietly() }
        assertTrue(c.state.held.none { it.vaultId == vaultId }, "setup: brought back under the rule")
        return vaultId
    }

    @Test fun aHeldCopyBroughtBackUnderTheRuleLeavesNoMarkInTheHeldStore() = runBlocking<Unit> {
        val d = k.device(k.server())
        val vaultId = broughtBackUnderTheRule(d)
        assertEquals(emptyList(), storeMarks(d, vaultId), "a held copy brought back under the rule leaves no mark in the held store")
    }

    @Test fun aLaterHeldCopyOfTheSameVaultStartsWithoutAMarkAndOpensOnceAllowed() = runBlocking<Unit> {
        val d = k.device(k.server())
        val vaultId = broughtBackUnderTheRule(d)
        ownerDeletes(d, vaultId)
        assertEquals(emptyList(), storeMarks(d, vaultId), "a later held copy of the same vault starts without a mark")
        rule(d, forbid = false)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "setup: the copy is at rest again")
        assertTrue(k.heldRow(d, vaultId).readable, "the later held copy opens once the rule allows a copy")
        readOnly(d, vaultId, "the later held copy")
    }

    @Test fun aHeldCopyAtRestThatEndsByItsDayLeavesNoMark() = runBlocking<Unit> {
        val d = k.device(k.server())
        val vaultId = heldAtRestAfterTwoAllows(d)
        d.home.instance.now += 31 * day
        val c = assertNotNull(d.app.content)
        repeat(2) { c.syncQuietly() }
        d.app.lock()
        k.unlock(d)
        k.runEnds(d)
        assertTrue(assertNotNull(d.app.content).state.held.none { it.vaultId == vaultId }, "setup: it ended by its day")
        assertEquals(emptyList(), heldStates(d, vaultId), "a held copy that ended by its day leaves no mark")
    }

    @Test fun aHeldCopyAtRestBroughtBackLeavesNoMark() = runBlocking<Unit> {
        val d = k.device(k.server())
        val vaultId = heldAtRestAfterTwoAllows(d)
        d.home.gone.remove(vaultId)
        val c = assertNotNull(d.app.content)
        repeat(3) { c.syncQuietly() }
        assertTrue(c.state.held.none { it.vaultId == vaultId }, "setup: brought back ${c.state.held.map { it.vaultId }}")
        assertEquals(emptyList(), heldStates(d, vaultId), "a held copy brought back at rest leaves no mark")
    }

    @Test fun aHeldCopyAtRestRemovedFromTheDeviceLeavesNoMark() = runBlocking<Unit> {
        val d = k.device(k.server())
        val vaultId = heldAtRestAfterTwoAllows(d)
        val c = assertNotNull(d.app.content)
        assertEquals(ActionResult.Ok, c.removeFromDevice(vaultId), "setup: removed from this device")
        assertTrue(c.state.held.none { it.vaultId == vaultId }, "setup: removed ${c.state.held.map { it.vaultId }}")
        assertEquals(emptyList(), heldStates(d, vaultId), "a held copy removed from the device leaves no mark")
    }
}
