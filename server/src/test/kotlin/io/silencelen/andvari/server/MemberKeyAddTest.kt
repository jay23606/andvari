package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An `add` names the key the member's grant is sealed to, and from then on the key every entry of that member must be
 * signed with (spec 03 section 10.3). The server must take an add only when that key is the added account's own stored
 * identity key. Under any other key the member could never open the grant, decline, leave, or delete their own
 * account, and the vault would hold one of their membership slots for as long as the owner kept it.
 *
 * A refused add stores nothing: no log entry, no grant row, no rev, and the member's count of memberships does not move.
 */
class MemberKeyAddTest {

    @Test
    fun anAddUnderAKeyThatIsNotTheMembers_isRefused_andStoresNothing() = memberKeyTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val carol = member("carol@example.com")
        val v = sharedVault(owner)
        connect(owner, alice)
        val keys = listOf(
            "the owner's own key" to owner.identity.identityPubB64,
            "another account's key" to carol.identity.identityPubB64,
            "a key no account holds" to TestKit.Identity().identityPubB64,
        )
        for ((what, key) in keys) {
            val logBefore = logCount(v.vaultId)
            val seqBefore = storedSeq(v.vaultId)
            val revBefore = globalRev()
            val membershipsBefore = memberships(alice)
            val r = postAdd(v, alice, key)
            assertEquals(MemberKeySeam.refusedStatus, r.status.value, "an add of alice under $what must be refused: ${r.bodyAsText()}")
            assertEquals(MemberKeySeam.refusedCode, r.errorCode(), "$what: the refusal names its cause")
            assertEquals(logBefore, logCount(v.vaultId), "$what: nothing is appended to the log")
            assertEquals(seqBefore, storedSeq(v.vaultId), "$what: the stored head does not move")
            assertEquals(null, grantRow(v.vaultId, alice), "$what: no grant row is written for alice")
            assertEquals(membershipsBefore, memberships(alice), "$what: alice's count of memberships does not move")
            assertEquals(revBefore, globalRev(), "$what: a refusal takes no rev")
            assertEquals(null, keyInLog(v.vaultId, alice), "$what: the verified log does not list alice")
        }
        assertTrue(MemberKeySeam.refusedCode !in MemberKeySeam.otherCauses, "the refusal has a name of its own, not ${MemberKeySeam.refusedCode}")

        // The refusal was the key and nothing else: the same add under alice's own key is then taken.
        addTaken(v, alice, alice.identity.identityPubB64)
        assertEquals(MemberKeyGrant("writer", null, null), grantRow(v.vaultId, alice))
        assertEquals(alice.identity.identityPubB64, keyInLog(v.vaultId, alice))
    }

    @Test
    fun aReAddUnderAnotherKey_ofAMemberWhoWasRemoved_isRefused_andTheGrantStaysRevoked() = memberKeyTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val v = sharedVault(owner)
        v.add(alice)
        v.remove(alice)
        val revoked = assertNotNull(grantRow(v.vaultId, alice), "the removal leaves alice's grant row, revoked")
        assertEquals("member_remove", revoked.revokedReason)
        val logBefore = logCount(v.vaultId)
        val revBefore = globalRev()

        val r = postAdd(v, alice, owner.identity.identityPubB64)
        assertEquals(MemberKeySeam.refusedStatus, r.status.value, "a re-add of alice under the owner's key must be refused: ${r.bodyAsText()}")
        assertEquals(MemberKeySeam.refusedCode, r.errorCode())
        assertEquals(logBefore, logCount(v.vaultId), "nothing is appended to the log")
        assertEquals(revoked, grantRow(v.vaultId, alice), "the revoked grant is not brought back")
        assertEquals(0L, memberships(alice), "alice is in no shared vault")
        assertEquals(revBefore, globalRev(), "a refusal takes no rev")
        assertEquals(null, keyInLog(v.vaultId, alice))
    }

    /** Control, green today: an add under the member's own key is taken as before, a first add and a re-add alike. */
    @Test
    fun anAddUnderTheMembersOwnKey_isTakenAsToday() = memberKeyTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val v = sharedVault(owner)
        connect(owner, alice)
        val logBefore = logCount(v.vaultId)
        val membershipsBefore = memberships(alice)

        addTaken(v, alice, alice.identity.identityPubB64)
        assertEquals(logBefore + 1, logCount(v.vaultId), "the add is appended")
        assertEquals(MemberKeyGrant("writer", null, null), grantRow(v.vaultId, alice), "alice holds an active grant")
        assertEquals(membershipsBefore + 1, memberships(alice), "alice's count of memberships moves by one")
        assertEquals(alice.identity.identityPubB64, keyInLog(v.vaultId, alice))
        val sync = pull(alice)
        assertTrue(sync.vaults.any { it.vaultId == v.vaultId }, "alice sees the vault")
        assertTrue(sync.grants.any { it.vaultId == v.vaultId }, "alice sees her grant")

        v.remove(alice)
        addTaken(v, alice, alice.identity.identityPubB64)
        assertEquals(MemberKeyGrant("writer", null, null), grantRow(v.vaultId, alice), "a re-add under alice's own key re-activates her grant")
        assertEquals(membershipsBefore + 1, memberships(alice))
    }
}
