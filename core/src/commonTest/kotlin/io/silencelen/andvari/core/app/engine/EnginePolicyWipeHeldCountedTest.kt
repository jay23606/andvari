package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The held copies a server's rule kept through its removal are the account's like the rest of its copy: the person's own
 * ends that would lose them say so first, and the person's own turn-off of the copy never takes them. A sign-out and
 * forgetting the server count the changes parked with them as they count the changes waiting in the copy (each change
 * once; a held copy with none adds nothing).
 */
class EnginePolicyWipeHeldCountedTest {
    private val crypto = createCryptoProvider()
    private val k = HeldWipeSteps(crypto)
    private val day = 86_400_000L

    /** Signed up, a held copy with [n] changes of its own parked in it, then the rule's removal: unlocked under the rule. */
    private suspend fun keptWithParked(n: Int): HeldWipeDevice {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val (origin, userId) = k.account(d)
        d.app.lock()
        val parked = (1..n).map { Mutation("held-change-$it", "put", "held-item-$it", "held-vault", 1L) }
        storeHeldCopy(d.app, d.files, origin, userId,
            HeldVaultRecord(WireVault("held-vault", "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, parked, d.home.instance.now + 30 * day))
        k.removalByRule(d)
        return d
    }

    /** The removal kept the held copy with its [n] parked changes, at rest, and its notice counts them. */
    private fun assertKeptWithParked(d: HeldWipeDevice, n: Int) {
        val (origin, userId) = k.account(d)
        assertEquals(n, parkedCountOf(assertNotNull(d.app.snapshot.policyWipe)), "the removal kept the held copy and its changes")
        assertTrue(heldCopiesAtRest(d.app, d.files, origin, userId).any { it.vault.vaultId == "held-vault" }, "kept at rest")
    }

    @Test fun aSignOutCountsTheChangesParkedWithTheHeldCopiesARulesRemovalKept() = runBlocking<Unit> {
        val d = keptWithParked(3)
        assertEquals(3, assertNotNull(d.app.signOutCheck()).unsentChanges, "the sign-out says the three changes it would lose")
        assertKeptWithParked(d, 3)
    }

    @Test fun forgettingTheServerCountsTheChangesParkedWithTheHeldCopiesARulesRemovalKept() = runBlocking<Unit> {
        val d = keptWithParked(2)
        val check = assertNotNull(d.app.instance.forgetServerCheck(assertNotNull(d.app.snapshot.instance)), "forgetting the server asks first")
        assertEquals(2, check.unsentChanges, "forgetting the server says the two changes it would lose")
        assertKeptWithParked(d, 2)
    }

    /** A process over [d]'s stores and files, as the steps start one, whose platform consents to a copy at rest while [keep]. */
    private fun startWithConsent(d: HeldWipeDevice, keep: () -> Boolean) {
        val caller = { runCatching { d.app.keeper.session?.userId }.getOrNull() }
        val wires = d.servers.associate { it.instance.origin to it.client(caller) }
        EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(wires), d.state, d.secure, crypto, { d.home.instance.now }, baked = null,
                storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = d.files,
                keepsAtRest = keep),
        ).also {
            d.app = it
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
    }

    /**
     * The person turns the copy off on this device (the platform's consent to a copy at rest) after a rule's removal kept a
     * held copy: the held copy stays at rest, opens at the next unlock under the rule, and is still at rest once the rule
     * allows a copy again while the person's own choice keeps it off.
     */
    @Test fun thePersonsOwnTurnOffNeverTakesTheHeldCopiesARulesRemovalKept() = runBlocking<Unit> {
        var keep = true
        val d = k.device(k.server())
        d.app.close()
        startWithConsent(d) { keep }
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        k.removalByRule(d)
        fun keptAtRest() = heldCopiesAtRest(d.app, d.files, origin, userId).any { it.vault.vaultId == f.vaultId }
        // The person's own turn-off, while the vault is open under the rule.
        keep = false
        d.app.atRestConsentChanged()
        assertTrue(keptAtRest(), "kept through the person's own turn-off")
        d.app.lock()
        k.unlock(d)
        k.runEnds(d)
        assertTrue(keptAtRest(), "still kept at the next opening with the copy off")
        assertTrue(k.heldRow(d, f.vaultId).readable, "and it opens")
        assertEquals(listOf(f.itemName), assertNotNull(d.app.content).heldItems(f.vaultId).map { it.name })
        // The rule allows a copy again; the person's choice keeps it off.
        d.home.forbid = false
        d.app.lock()
        k.unlock(d)
        k.runEnds(d)
        assertEquals(AppPhase.UNLOCKED, d.app.snapshot.phase)
        assertFalse(assertNotNull(d.app.vault).keptAtRest, "the copy stays off by the person's choice")
        assertTrue(keptAtRest(), "the held copy is still at rest")
    }
}
