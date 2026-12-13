package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.client.items.HeldVault
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.Mutation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A held copy made from a vault the server withheld opens again every time a rule allows a copy, not only the first time:
 * writing that held copy again never loses what says it was withheld.
 *
 * - forbid, allow, forbid and allow again: it opens after the second allow, and after a restart;
 * - with a change parked in it, carried across a lock while the rule forbids: it opens once the rule allows;
 * - a change that ripens into it while the rule forbids (written with it again): it opens once the rule allows.
 */
class EnginePolicyWipeHeldOpensEveryTimeTest {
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

    /** The rule allows a copy again: the copy is at rest, and the held copy of [vaultId] opens with its item ([what]). */
    private suspend fun opensOnceAllowed(d: HeldWipeDevice, vaultId: String, what: String) {
        rule(d, forbid = false)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "setup: the copy is at rest again")
        assertTrue(k.heldRow(d, vaultId).readable, "the held copy opens once the rule allows a copy again ($what)")
        assertEquals(listOf("inside"), assertNotNull(d.app.content).heldItems(vaultId).map { it.name }, "its item is there ($what)")
        restarted(d)
        assertTrue(k.heldRow(d, vaultId).readable, "and after a restart ($what)")
    }

    @Test fun aHeldCopyOfAWithheldVaultOpensAgainAfterEveryAllow() = runBlocking<Unit> {
        val d = k.device(k.server())
        val vaultId = withheldUnderTheRule(d)
        rule(d, forbid = false)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "setup: at rest again (1)")
        assertTrue(k.heldRow(d, vaultId).readable, "setup: it opens after the first allow")
        rule(d, forbid = true)
        assertTrue(k.heldRow(d, vaultId).readable, "setup: it opens under the second forbid")
        opensOnceAllowed(d, vaultId, "after the second allow")
    }

    @Test fun aHeldCopyWithAParkedChangeCarriedAcrossALockOpensOnceAllowed() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val vaultId = liveFamily(d)
        d.home.down = true
        assertEquals(ActionResult.Ok, assertNotNull(d.app.content).saveLogin(null, k.login("parked"), vaultId))
        d.app.lock()
        d.home.down = false
        d.home.gone[vaultId] = "removed"
        d.home.forbid = true
        k.unlock(d)
        k.runEnds(d)
        val notice = assertNotNull(d.app.snapshot.policyWipe)
        assertEquals(1, heldCountOf(notice), "setup: held")
        assertEquals(1, parkedCountOf(notice), "setup: parked")
        restarted(d)
        // Under the rule: the lock keeps the held copy with its parked change, and the next opening writes it again.
        assertEquals(1, assertNotNull(d.app.vault).queued().held.single { it.vault.vaultId == vaultId }.parked.size, "setup: its change is parked")
        d.app.lock()
        k.unlock(d)
        k.runEnds(d)
        assertTrue(k.heldRow(d, vaultId).readable, "setup: it opens under the rule")
        opensOnceAllowed(d, vaultId, "a parked change carried across a lock")
    }

    @Test fun aChangeThatRipensIntoAHeldCopyUnderTheRuleKeepsItOpeningOnceAllowed() = runBlocking<Unit> {
        val d = k.device(k.server())
        val vaultId = withheldUnderTheRule(d)
        restarted(d)
        // A denied change of the vault ripens while the rule forbids: it is parked with the held copy, which is written
        // again with it, as the item engine writes it.
        val cache = assertIs<HeldBackedCache>(assertNotNull(d.app.vault).copyForRun(), "setup: the opening is under the rule")
        val store = ItemStore(cache)
        val held = assertNotNull(store.getHeld(vaultId), "setup: the held copy shows")
        val ripe = Mutation("ripe-1", "delete", held.items.first().itemId, vaultId, held.items.first().rev)
        store.atomically {
            store.putHeld(HeldVault(held.vault, held.grant, held.items, held.reason, (held.parked + ripe).distinctBy { it.mutationId }, held.expungeAt))
        }
        assertEquals(listOf("ripe-1"), assertNotNull(store.getHeld(vaultId)).parked.map { it.mutationId }, "setup: the change is parked with it")
        opensOnceAllowed(d, vaultId, "a change ripened into it")
    }
}
