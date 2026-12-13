package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The held copies kept through a rule's removal are the account's own: another account's removal on the same device never
 * touches them (nor that account's live copy), and the account's own ends take them (a sign-out, a confirmed deletion
 * of the account, "Forget this server", "Forget the earlier account on this device"). Over the real engine; the second account lives at a second server, and the device
 * keeps the first account's copy while the second is signed in (the platform lost the first one's session record).
 */
class EnginePolicyWipeHeldAccountsTest {
    private val k = HeldWipeSteps(createCryptoProvider())
    private val sweep = SweepSteps(k.crypto)

    /** The second server, other.example, an instance of its own. */
    private fun otherServer(): HeldWipeServer = k.server("https://other.example", "dddddddd-dddd-4ddd-8ddd-dddddddddddd")

    /**
     * Bob, made on a device of his own at [other], signed in on [d] (whose first account's copy stays on the device), his
     * copy at rest there; locked at the end. His (origin, user id).
     */
    private suspend fun bobSignedInBeside(d: HeldWipeDevice, other: HeldWipeServer): Pair<String, String> {
        k.signUp(k.otherDevice(other), "other.example", k.bob)
        k.loseSession(d)
        assertEquals(SignInAnswer.DONE, sweep.signInAt(d.app, other.instance.origin, k.bob), "rig: Bob signs in on the device")
        val bob = k.account(d)
        assertEquals(other.instance.origin, bob.first)
        d.app.lock()
        k.unlock(d)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "rig: Bob's copy is at rest")
        d.app.lock()
        return bob
    }

    /**
     * Guard: Alice's held copy and her live copy (one change waiting) stay on the device while Bob is signed in; Bob's
     * server forbids the copy and his removal runs. Alice's file is not deleted, her held copy keeps its day, her waiting
     * change stays, and Bob's notice counts none of her copies.
     */
    @Test fun anotherAccountsRemovalLeavesThisAccountsHeldAndLiveCopyAlone() = runBlocking<Unit> {
        val home = k.server()
        val other = otherServer()
        val d = k.device(home, other)
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (aOrigin, aUser) = k.account(d)
        k.waitingOffline(d, 1)
        val aliceFile = k.copyName(d, aOrigin, aUser)
        val (bOrigin, bUser) = bobSignedInBeside(d, other)
        val bobFile = k.copyName(d, bOrigin, bUser)
        k.removalByRule(d, other)
        assertTrue(bobFile in d.files.deleted, "rig: Bob's copy was removed by his server's rule")
        assertFalse(aliceFile in d.files.deleted, "Alice's copy was not touched")
        assertEquals(f.expungeAtMs, heldCopiesAtRest(d.app, d.files, aOrigin, aUser).firstOrNull { it.vault.vaultId == f.vaultId }?.expungeAt, "Alice's held copy stays with its day")
        assertEquals(1, liveCopyAtRest(d.app, d.files, aOrigin, aUser)?.queued, "Alice's waiting change stays")
        assertEquals(0, heldCountOf(assertNotNull(d.app.snapshot.policyWipe, "Bob's removal is said")), "Bob's notice counts none of Alice's copies")
    }

    /**
     * Alice's own server forbade the copy first: her held copy was kept through her removal. Then Bob is signed in and his
     * server's rule removes his copy: Alice's held copy is still there, with its day, and Bob's notice counts none of it.
     */
    @Test fun aHeldCopyKeptThroughItsOwnRemovalStaysThroughAnotherAccountsRemoval() = runBlocking<Unit> {
        val home = k.server()
        val other = otherServer()
        val d = k.device(home, other)
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (aOrigin, aUser) = k.account(d)
        k.removalByRule(d, home)
        assertEquals(f.expungeAtMs, heldCopiesAtRest(d.app, d.files, aOrigin, aUser).firstOrNull { it.vault.vaultId == f.vaultId }?.expungeAt, "kept through Alice's own removal")
        bobSignedInBeside(d, other)
        k.removalByRule(d, other)
        assertEquals(f.expungeAtMs, heldCopiesAtRest(d.app, d.files, aOrigin, aUser).firstOrNull { it.vault.vaultId == f.vaultId }?.expungeAt, "kept through Bob's removal")
        assertEquals(0, heldCountOf(assertNotNull(d.app.snapshot.policyWipe, "Bob's removal is said")))
    }

    /** Control: with no rule at all, a sign-out takes the account's held copies with its copy. */
    @Test fun withoutAnyRuleASignOutTakesTheHeldCopies() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        k.heldFamily(d)
        val (origin, userId) = k.account(d)
        assertEquals(PlainResult.DONE, d.app.signOutConfirmed(assertNotNull(d.app.signOutCheck())))
        assertEquals(emptyList(), heldCopiesAtRest(d.app, d.files, origin, userId).map { it.vault.vaultId })
        assertNull(liveCopyAtRest(d.app, d.files, origin, userId))
    }

    /** Control: after a rule's removal kept the held copy, the account's sign-out still takes it. */
    @Test fun aSignOutStillTakesTheHeldCopiesARulesRemovalKept() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        k.removalByRule(d)
        assertTrue(heldCopiesAtRest(d.app, d.files, origin, userId).any { it.vault.vaultId == f.vaultId }, "kept through the removal")
        assertEquals(PlainResult.DONE, d.app.signOutConfirmed(assertNotNull(d.app.signOutCheck())))
        assertEquals(emptyList(), heldCopiesAtRest(d.app, d.files, origin, userId).map { it.vault.vaultId }, "the sign-out takes them")
        assertNull(liveCopyAtRest(d.app, d.files, origin, userId))
    }

    /** Control: after a rule's removal kept the held copy, a deletion of the account the server confirmed still takes it. */
    @Test fun anAccountDeletionStillTakesTheHeldCopiesARulesRemovalKept() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        k.removalByRule(d)
        assertTrue(heldCopiesAtRest(d.app, d.files, origin, userId).any { it.vault.vaultId == f.vaultId }, "kept through the removal")
        val server = d.home.instance
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":[],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        try {
            assertEquals(PlainResult.DONE, d.app.settings.openDeletion())
            assertEquals(DeletionResult.DONE, d.app.settings.deleteAccount(assertNotNull(assertNotNull(d.app.snapshot.account).deletion), k.alice, k.strong, null))
        } finally {
            server.override.remove(WireRoute.ACCOUNT_DELETE_PREVIEW)
            server.override.remove(WireRoute.ACCOUNT_DELETE)
        }
        assertEquals(emptyList(), heldCopiesAtRest(d.app, d.files, origin, userId).map { it.vault.vaultId }, "the deletion takes them")
    }

    /** After a rule's removal kept the held copy, "Forget this server" takes it with everything else of that server. */
    @Test fun forgetThisServerTakesTheHeldCopiesARulesRemovalKept() = runBlocking<Unit> {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, userId) = k.account(d)
        k.removalByRule(d)
        assertTrue(heldCopiesAtRest(d.app, d.files, origin, userId).any { it.vault.vaultId == f.vaultId }, "kept through the removal")
        val shown = assertNotNull(d.app.snapshot.instance)
        val check = d.app.instance.forgetServerCheck(shown)
        assertEquals(PlainResult.DONE, if (check != null) d.app.instance.forgetServerConfirmed(check) else d.app.instance.forgetServer(shown))
        assertEquals(emptyList(), heldCopiesAtRest(d.app, d.files, origin, userId).map { it.vault.vaultId }, "forgetting the server takes them")
    }

    /**
     * After a rule's removal kept Alice's held copy, the platform lost her session record and the server serves another
     * account under her address; the person forgets the earlier account on this device. Its held copies go with it.
     */
    @Test fun forgettingTheEarlierAccountTakesTheHeldCopiesARulesRemovalKept() = runBlocking<Unit> {
        val home = k.server()
        val d = k.device(home)
        k.signedUpAtRest(d)
        val f = k.heldFamily(d)
        val (origin, earlier) = k.account(d)
        k.removalByRule(d)
        assertTrue(heldCopiesAtRest(d.app, d.files, origin, earlier).any { it.vault.vaultId == f.vaultId }, "kept through the removal")
        k.loseSession(d)
        home.instance.accounts.remove(k.alice)
        k.signUp(k.otherDevice(home), "h.example", k.alice)
        assertEquals(SignInAnswer.IDENTITY_FAULT, sweep.signInAt(d.app, home.instance.origin, k.alice), "rig: another account is served under the address")
        val offer = assertNotNull(d.app.snapshot.earlierAccount, "rig: the forgetting is offered")
        assertTrue(d.app.entry.askToForgetEarlierAccount(offer))
        assertEquals(ForgetEarlierResult.FORGOTTEN, d.app.entry.forgetEarlierAccount(assertNotNull(d.app.snapshot.earlierAccount)))
        assertEquals(emptyList(), heldCopiesAtRest(d.app, d.files, origin, earlier).map { it.vault.vaultId }, "forgetting the earlier account takes them")
    }
}
