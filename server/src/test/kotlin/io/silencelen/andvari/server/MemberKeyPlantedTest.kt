package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.core.trust.LogEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A member already added under a key that is not their own, by a server from before the change, is not left stuck.
 * They cannot sign any entry in that vault: every entry of theirs must be signed by the key the add named. So:
 *
 * - the owner can still remove them, as today;
 * - their own account deletion does not ask them for a leave in such a vault, and is not refused as "a vault log moved
 *   on" because of it. The membership goes with the account (the deletion drops every grant of the account), and the
 *   vault's log is left as it is, as the operator's deletion of an account leaves it.
 *
 * Their ordinary memberships still need their leave, as today.
 */
class MemberKeyPlantedTest {

    /** Control, green today: the owner removes a member added under another key; nothing about the key stands in the way. */
    @Test
    fun aMemberAddedUnderAnotherKeyBeforeTheChange_canBeRemovedByTheOwner_andThenDeletesTheirAccount() = memberKeyTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val v = sharedVault(owner)
        plantAdd(v, alice, owner.identity.identityPubB64)
        assertEquals(owner.identity.identityPubB64, keyInLog(v.vaultId, alice), "the verified log lists alice under the owner's key")
        assertEquals(MemberKeyGrant("writer", null, null), grantRow(v.vaultId, alice))
        assertEquals(1L, memberships(alice))

        v.remove(alice)
        assertEquals("member_remove", grantRow(v.vaultId, alice)?.revokedReason, "the removal revokes alice's grant")
        assertEquals(0L, memberships(alice), "alice's slot comes back")
        assertEquals(null, keyInLog(v.vaultId, alice), "the verified log no longer lists alice")
        assertTrue(pull(alice).removedGrantsInfo.any { it.vaultId == v.vaultId && it.reason == "removed" }, "alice's devices learn of the removal")

        assertEquals(emptyList(), preview(alice).memberships, "no leave is needed any more")
        val done = deleteAccount(alice, emptyList())
        assertEquals(200, done.status.value, done.bodyAsText())
        assertFalse(accountStored(alice))
    }

    @Test
    fun aMemberAddedUnderAnotherKeyBeforeTheChange_deletesTheirAccount_withALeaveOnlyWhereTheirOwnKeyIsListed() = memberKeyTest {
        val owner = member("owner@example.com")
        val bob = member("bob@example.com")
        val alice = member("alice@example.com")
        // A live vault and a vault in its grace, each listing alice under the owner's key; and an ordinary membership.
        val planted = sharedVault(owner)
        plantAdd(planted, alice, owner.identity.identityPubB64)
        val plantedInGrace = sharedVault(owner)
        plantAdd(plantedInGrace, alice, owner.identity.identityPubB64)
        plantedInGrace.ok(owner, LogEntry.Delete(plantedInGrace.vaultId, plantedInGrace.next, plantedInGrace.head, owner.userId, plantedInGrace.at, grantId()))
        assertEquals("vault_delete", grantRow(plantedInGrace.vaultId, alice)?.revokedReason, "the vault's delete revoked every grant")
        val honest = sharedVault(bob)
        honest.add(alice)
        val plantedLog = logCount(planted.vaultId)
        val inGraceLog = logCount(plantedInGrace.vaultId)
        val honestLog = logCount(honest.vaultId)

        // The preview asks for a leave only where alice can sign one.
        val p = preview(alice)
        assertEquals(
            setOf(honest.vaultId), p.memberships.map { it.vaultId }.toSet(),
            "only the membership under alice's own key needs her leave; a vault listing her under another key cannot take one",
        )

        // Leaving out the one leave that is needed is refused for that vault alone, as today.
        val stale = deleteAccount(alice, emptyList())
        assertEquals(409, stale.status.value, stale.bodyAsText())
        assertEquals("account_delete_log_stale", stale.errorCode())
        assertEquals(setOf(honest.vaultId), staleVaults(stale), "only the ordinary membership is named; the others need no leave")
        assertTrue(accountStored(alice), "a refused deletion deletes nothing")

        // Following the preview, as a client does, the deletion is taken.
        val done = deleteAccount(alice, p.memberships.map { leaveAt(alice, it) })
        assertEquals(200, done.status.value, done.bodyAsText())
        assertFalse(accountStored(alice), "the account is deleted")
        assertEquals(0L, grantRows(alice), "every grant of the account is gone, the memberships under another key included")
        assertEquals(honestLog + 1, logCount(honest.vaultId), "alice's own leave is stored in the ordinary vault")
        assertEquals(plantedLog, logCount(planted.vaultId), "nothing is appended to a vault whose log lists her under another key")
        assertEquals(inGraceLog, logCount(plantedInGrace.vaultId), "nor to such a vault in its grace")
        assertEquals(MemberKeyGrant("owner", null, null), grantRow(planted.vaultId, owner), "the owner's own grant is untouched")
    }
}
