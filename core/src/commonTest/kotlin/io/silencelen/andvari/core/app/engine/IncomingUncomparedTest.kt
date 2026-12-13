package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * Someone shares a vault with this account. The sender is a contact current on this device, but the comparison codes
 * were never compared with them on this account: whoever answered the link first may be on the other end. The owner's
 * side never shares with such a contact without a warning; the accept side must say it too.
 *
 * Pinned here, on the engine both phone apps, the desktop and the iPhone build on:
 * - the incoming-vault prompt says the sender is not compared when this device's record of them says so, and says
 *   nothing of it for a compared sender;
 * - accepting stays the person's choice, from the prompt that said it;
 * - the state follows this device's record as it is now: a sender compared after the prompt was raised gets a prompt
 *   without it, and a prompt raised while the sender was compared accepts nothing once they are not;
 * - the state is this account's own record of the sender, never the sender's record of this account (and the server
 *   serves nothing that names it);
 * - controls: a compared sender's prompt, and the owner's side, which still refuses an uncompared contact unasked.
 *
 * Real: both accounts' engines (the log engine, the account state, the contact book), over a stand-in server.
 */
class IncomingUncomparedTest {
    private fun says(p: io.silencelen.andvari.core.app.AccountPrompt.IncomingVault) = IncomingUncomparedSeam.saysUncompared(p)

    /** Bob and Alice, each signed up; Bob knows Alice as [bobComparedAlice], Alice knows Bob as [aliceComparedBob]. */
    private suspend fun pair(rig: IncomingUncomparedRig, bobComparedAlice: Boolean, aliceComparedBob: Boolean): Pair<Pair<EngineAppApi, EngineAppApi>, Triple<io.silencelen.andvari.core.app.ContactRow, String, String>> {
        val bob = rig.appOn()
        rig.open(bob, "bob@example.com")
        val alice = rig.appOn()
        rig.open(alice, "alice@example.com")
        val (aliceId, aliceKey) = rig.me(alice)
        val (bobId, bobKey) = rig.me(bob)
        val aliceRow = rig.knows(bob, aliceId, aliceKey, "Alice", bobComparedAlice)
        rig.knows(alice, bobId, bobKey, "Bob", aliceComparedBob)
        return (bob to alice) to Triple(aliceRow, bobId, bobKey)
    }

    @Test
    fun anUncomparedSendersPromptSaysSoAndAcceptingItStaysPossible() = runBlocking<Unit> {
        val rig = IncomingUncomparedRig()
        // Bob compared codes with Alice on his side; Alice never did with Bob.
        val (apps, who) = pair(rig, bobComparedAlice = true, aliceComparedBob = false)
        val (bob, alice) = apps
        val v = rig.share(bob, who.first, "Bob and Alice")
        alice.content!!.refresh()
        val p = assertNotNull(rig.invitation(alice, v), "the invitation is on show")
        assertEquals("Bob", p.from)
        assertFalse(rig.live(alice, v), "never adopted unasked")
        assertTrue(says(p), "the prompt says Bob's codes were not compared on this account")

        // The person decides: Accept from that prompt takes the vault in.
        assertEquals(VaultActionResult.DONE, alice.vaults.acceptIncoming(p))
        assertTrue(rig.live(alice, v), "taken in at the person's word")
        assertEquals(VaultLogState.VERIFIED, rig.row(alice, "Bob and Alice").log)
    }

    @Test
    fun controlAComparedSendersPromptSaysNothingOfIt() = runBlocking<Unit> {
        val rig = IncomingUncomparedRig()
        val (apps, who) = pair(rig, bobComparedAlice = true, aliceComparedBob = true)
        val (bob, alice) = apps
        val v = rig.share(bob, who.first, "Family")
        alice.content!!.refresh()
        val p = assertNotNull(rig.invitation(alice, v), "the invitation is on show")
        assertFalse(says(p), "a compared sender: nothing said of it")
        assertEquals(VaultActionResult.DONE, alice.vaults.acceptIncoming(p))
        assertTrue(rig.live(alice, v))
    }

    /**
     * The state is this device's record of the sender, not the sender's of this account: Bob shared behind his own warning
     * (his record of Alice is not compared), while Alice's record of Bob is compared. Her prompt says nothing of it. (The
     * reverse, Bob compared and Alice not, is the first test: her prompt says it.)
     */
    @Test
    fun controlASenderWhoSharedBehindTheirOwnWarningIsNotMarkedWhereThisDeviceCompared() = runBlocking<Unit> {
        val rig = IncomingUncomparedRig()
        val (apps, who) = pair(rig, bobComparedAlice = false, aliceComparedBob = true)
        val (bob, alice) = apps
        val v = rig.share(bob, who.first, "Family")
        alice.content!!.refresh()
        val p = assertNotNull(rig.invitation(alice, v), "the invitation is on show")
        assertFalse(says(p), "Alice compared Bob: nothing said of it, whatever Bob's own record says")
    }

    /** Another device of Alice's account compares codes with Bob after the prompt was raised: the prompt on show no longer says it. */
    @Test
    fun aContactComparedAfterThePromptWasRaisedGetsAPromptWithoutTheMark() = runBlocking<Unit> {
        val rig = IncomingUncomparedRig()
        val (apps, who) = pair(rig, bobComparedAlice = true, aliceComparedBob = false)
        val (bob, alice) = apps
        val (_, bobId, bobKey) = who
        val v = rig.share(bob, who.first, "Family")
        alice.content!!.refresh()
        val first = assertNotNull(rig.invitation(alice, v), "the invitation is on show")
        assertTrue(says(first), "raised while Bob is not compared: it says so")

        rig.rewrite(alice, bobId, bobKey, "Bob", compared = true)
        alice.content!!.refresh()
        val now = assertNotNull(rig.invitation(alice, v), "the invitation still stands")
        assertFalse(says(now), "Bob is compared now: the prompt on show says nothing of it")
        assertEquals(VaultActionResult.DONE, alice.vaults.acceptIncoming(now))
        assertTrue(rig.live(alice, v))
    }

    /**
     * A prompt raised while Bob was compared, and then Alice's record of Bob says not compared (Bob was removed and made again
     * through a new link that answered under the same key, on another device of the account, and the two changes arrive
     * here together). The prompt that said nothing of it accepts nothing; the prompt now on show says it, and accepts.
     */
    @Test
    fun aPromptRaisedWhileTheSenderWasComparedAcceptsNothingOnceTheyAreNot() = runBlocking<Unit> {
        val rig = IncomingUncomparedRig()
        val (apps, who) = pair(rig, bobComparedAlice = true, aliceComparedBob = true)
        val (bob, alice) = apps
        val (_, bobId, bobKey) = who
        val v = rig.share(bob, who.first, "Family")
        alice.content!!.refresh()
        val earlier = assertNotNull(rig.invitation(alice, v), "the invitation is on show")
        assertFalse(says(earlier), "the bed: raised while Bob is compared")

        rig.rewrite(alice, bobId, bobKey, "Bob", compared = false)
        alice.content!!.refresh()
        val now = assertNotNull(rig.invitation(alice, v), "an invitation still stands")
        assertTrue(says(now), "the prompt on show says Bob is not compared")
        assertNotSame(earlier, now, "not the prompt that said nothing of it")

        assertNotEquals(VaultActionResult.DONE, alice.vaults.acceptIncoming(earlier), "the earlier prompt accepts nothing")
        assertFalse(rig.live(alice, v), "nothing taken in from it")
        val still = assertNotNull(rig.invitation(alice, v), "the invitation stands to be answered")
        assertTrue(says(still))
        assertEquals(VaultActionResult.DONE, alice.vaults.acceptIncoming(still))
        assertTrue(rig.live(alice, v), "taken in from the prompt that said it")
    }

    /** The owner's side as it is: an add for a contact whose codes were not compared is refused until the person confirms the warning. */
    @Test
    fun controlTheOwnerStillCannotShareWithAnUncomparedContactUnasked() = runBlocking<Unit> {
        val rig = IncomingUncomparedRig()
        val (apps, who) = pair(rig, bobComparedAlice = false, aliceComparedBob = true)
        val (bob, alice) = apps
        assertEquals(VaultActionResult.DONE, bob.vaults.createVault("Family"))
        val v = rig.row(bob, "Family").vaultId
        assertEquals(VaultActionResult.DONE, bob.vaults.openMembers(rig.row(bob, "Family")))
        assertEquals(VaultActionResult.NEEDS_UNCOMPARED_WARNING,
            bob.vaults.addMember(bob.snapshot.account!!.members!!, who.first, io.silencelen.andvari.core.trust.MemberRole.READER))
        assertNotNull(bob.snapshot.account!!.shareWarning, "the warning is raised")
        bob.vaults.cancelUncomparedShare(bob.snapshot.account!!.shareWarning!!)
        bob.vaults.closeMembers()
        assertEquals(1, rig.logs.getValue(v).size, "nothing signed beyond the genesis")
        alice.content!!.refresh()
        assertEquals(null, rig.invitation(alice, v), "nothing offered to Alice")
    }
}
