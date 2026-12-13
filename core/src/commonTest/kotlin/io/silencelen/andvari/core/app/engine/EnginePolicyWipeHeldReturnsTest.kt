package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What a server's rule that removes the offline copy keeps stays the person's, and comes back whole:
 *
 * - the held copies are written only to a store that lasts; a store in memory leaves the copy as it is, its removal owed;
 * - the changes parked with a held copy go back to the queue and are sent once the server serves its vault again, even while
 *   the rule still forbids a copy, also after a restart, and never while the vault is still withheld;
 * - a held copy made from a vault the server withheld opens again once the rule allows a copy, also after a restart;
 * - a removal finished from a count kept before held copies were counted counts the held copies it carries.
 */
class EnginePolicyWipeHeldReturnsTest {
    private val crypto = createCryptoProvider()
    private val k = HeldWipeSteps(crypto)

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

    /** Cache files over [files] that hand every held store in memory only, as a platform that keeps nothing at rest would. */
    private class HeldStoresInMemory(private val files: HeldWipeFiles) : VaultCacheFiles {
        override fun open(fileName: String, userId: String): VaultCache =
            if (fileName.startsWith("held-")) InMemoryVaultCache() else files.open(fileName, userId)

        override fun delete(fileName: String): Boolean = files.delete(fileName)

        override fun rename(from: String, to: String): Boolean = files.rename(from, to)
    }

    /** A process over [d]'s stores, whose cache files are [files]. */
    private fun startOver(d: HeldWipeDevice, files: VaultCacheFiles) {
        val caller = { runCatching { d.app.keeper.session?.userId }.getOrNull() }
        val wires = d.servers.associate { it.instance.origin to it.client(caller) }
        EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(wires), d.state, d.secure, crypto, { d.home.instance.now }, baked = null,
                storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = files,
                keepsAtRest = { true }),
        ).also {
            d.app = it
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
    }

    @Test fun heldCopiesThatCanOnlyBeKeptInMemoryLeaveTheCopyAsItIs() = runBlocking<Unit> {
        val d = k.device(k.server())
        d.app.close()
        startOver(d, HeldStoresInMemory(d.files))
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        val copy = k.copyName(d, origin, userId)
        k.removalByRule(d)
        assertFalse(copy in d.files.deleted, "the copy is not removed while its held copy could only be kept in memory")
        assertTrue(heldCopiesAtRest(d.app, d.files, origin, userId).any { it.vault.vaultId == f.vaultId }, "the held copy stays in the copy at rest")
    }

    /** A vault with a change parked in it, withheld by the server under a rule that forbids the copy; restarted, unlocked. */
    private suspend fun parkedThenRestarted(d: HeldWipeDevice): Pair<String, Int> {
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
        val applied = d.home.pushed.count { it.first == vaultId && it.third == "applied" }
        d.app.lock()
        k.restart(d)
        k.unlock(d)
        k.runEnds(d)
        return vaultId to applied
    }

    @Test fun parkedChangesAreSentOnceTheVaultIsServedAgainWhileTheRuleStillForbids() = runBlocking<Unit> {
        val d = k.device(k.server())
        val (vaultId, applied) = parkedThenRestarted(d)
        val c = assertNotNull(d.app.content)
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(applied, d.home.pushed.count { it.first == vaultId && it.third == "applied" }, "nothing is sent while the vault is withheld")
        d.home.gone.remove(vaultId)
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val now = d.home.pushed.count { it.first == vaultId && it.third == "applied" }
        assertTrue(now > applied, "the parked change is sent once the vault is served again (applied before $applied, after $now)")
    }

    @Test fun aHeldCopyOfAWithheldVaultOpensOnceTheRuleAllowsAgain() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val vaultId = liveFamily(d)
        d.app.lock()
        d.home.gone[vaultId] = "removed"
        d.home.forbid = true
        k.unlock(d)
        k.runEnds(d)
        assertEquals(1, heldCountOf(assertNotNull(d.app.snapshot.policyWipe)), "setup: held")
        d.app.lock()
        k.restart(d)
        k.unlock(d)
        k.runEnds(d)
        assertTrue(k.heldRow(d, vaultId).readable, "setup: it opens under the rule")
        d.app.lock()
        d.home.forbid = false
        k.unlock(d)
        k.runEnds(d)
        d.app.lock()
        k.unlock(d)
        k.runEnds(d)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "setup: the copy is at rest again")
        assertTrue(k.heldRow(d, vaultId).readable, "the held copy opens once the rule allows a copy again")
        assertEquals(listOf("inside"), assertNotNull(d.app.content).heldItems(vaultId).map { it.name }, "its item is there")
        d.app.lock()
        k.restart(d)
        k.unlock(d)
        k.runEnds(d)
        assertTrue(k.heldRow(d, vaultId).readable, "and after a restart")
    }

    @Test fun aRemovalFinishedFromAnEarlierCountCountsTheHeldCopiesItCarries() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        val copy = k.copyName(d, origin, userId)
        d.app.lock()
        // The copy was counted under a rule that forbids it, with no held count kept, and the process ended before it went.
        KeptPolicies(d.state).record(origin, WireJson.json.decodeFromString(ClientPolicy.serializer(), d.home.policy(true)), d.home.instance.now)
        PolicyWipeMarks(d.state).counted(origin, userId, PolicyWipeMarks.Count(0, 0, false))
        d.home.forbid = true
        k.restart(d)
        d.app.policyWipe.counting?.join()
        assertTrue(copy in d.files.deleted, "setup: the removal was finished")
        assertTrue(heldCopiesAtRest(d.app, d.files, origin, userId).any { it.vault.vaultId == f.vaultId }, "setup: the held copy was kept")
        val notice = assertNotNull(d.app.snapshot.policyWipe, "the notice is there")
        assertEquals(1, heldCountOf(notice), "the notice counts the held copy it kept")
        assertTrue(notice.lines.none { it.key == CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST }, "never nothing was lost: ${notice.lines.map { it.key }}")
    }
}
