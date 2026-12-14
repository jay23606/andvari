package io.silencelen.andvari.server

import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * A member who is removed, or who leaves, takes the vault key with them on their own devices; the server must keep no
 * copy of it sealed or wrapped for them (spec 03 section 10.3, the effect of `remove` and `leave`). Their grant row stays,
 * with its reason, and its two key texts are blanked in the same form the vault purge writes ([LeftKeysSeam]).
 *
 * Every other row is byte for byte as it was: the change touches only the row of the member who went.
 *
 * Change an assertion only with a written security review.
 */
class LeftKeysBlankedTest {

    @Test fun aRemovedMembersWrapAndGrantAreBlanked_andEveryOtherRowIsUnchanged() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val o = vault(owner)
        join(o, alice)
        join(o, bob)
        val aliceBefore = row(o.vaultId, alice.userId)!!
        val ownerBefore = row(o.vaultId, owner.userId)!!
        val bobBefore = row(o.vaultId, bob.userId)!!
        // A second vault where alice stays a member: her row there must not move either.
        val other = vault(owner)
        join(other, alice)
        val aliceElsewhere = row(other.vaultId, alice.userId)!!

        remove(o, alice)

        assertBlanked(o, alice, LeftKeysSeam.REASON_REMOVED, aliceBefore, "alice removed")
        assertEquals(ownerBefore, row(o.vaultId, owner.userId), "the owner's row is byte for byte as it was")
        assertEquals(bobBefore, row(o.vaultId, bob.userId), "bob's row is byte for byte as it was")
        assertEquals(aliceElsewhere, row(other.vaultId, alice.userId), "alice's row in a vault she stays in is byte for byte as it was")
    }

    @Test fun aLeavingMembersWrapAndGrantAreBlanked_andEveryOtherRowIsUnchanged() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val o = vault(owner)
        join(o, alice)
        join(o, bob)
        val aliceBefore = row(o.vaultId, alice.userId)!!
        val ownerBefore = row(o.vaultId, owner.userId)!!
        val bobBefore = row(o.vaultId, bob.userId)!!
        // A second vault where alice stays a member: her row there must not move either.
        val other = vault(owner)
        join(other, alice)
        val aliceElsewhere = row(other.vaultId, alice.userId)!!

        leave(o, alice)

        assertBlanked(o, alice, LeftKeysSeam.REASON_LEFT, aliceBefore, "alice left")
        assertEquals(ownerBefore, row(o.vaultId, owner.userId), "the owner's row is byte for byte as it was")
        assertEquals(bobBefore, row(o.vaultId, bob.userId), "bob's row is byte for byte as it was")
        assertEquals(aliceElsewhere, row(other.vaultId, alice.userId), "alice's row in a vault she stays in is byte for byte as it was")
    }

    @Test fun aMemberWhoLeavesWhileTheVaultIsDeleted_isBlanked_andTheRestoreDoesNotBringTheirKeysBack() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val o = vault(owner)
        join(o, alice)
        val bobKeys = join(o, bob)
        val ownerBefore = row(o.vaultId, owner.userId)!!
        val bobBefore = row(o.vaultId, bob.userId)!!
        val deleteId = delete(o)
        // In the grace every grant is revoked by the delete, and the delete keeps every key text (a restore needs them).
        val aliceInGrace = row(o.vaultId, alice.userId)!!
        assertEquals("vault_delete", aliceInGrace["revokedReason"])
        assertEquals(bobKeys.wrap, row(o.vaultId, bob.userId)!!["wrappedVk"], "the delete keeps the members' wraps for a restore")

        leave(o, alice)
        assertBlanked(o, alice, LeftKeysSeam.REASON_LEFT, aliceInGrace, "alice left in the grace")

        restore(o, deleteId)
        assertBlanked(o, alice, LeftKeysSeam.REASON_LEFT, aliceInGrace, "after the restore, alice who left in the grace")
        // The restore brings back exactly the rows the delete revoked, with their key texts.
        val ownerAfter = row(o.vaultId, owner.userId)!!
        val bobAfter = row(o.vaultId, bob.userId)!!
        assertEquals(null, ownerAfter["revokedAt"])
        assertEquals(null, bobAfter["revokedAt"])
        assertEquals(ownerBefore["wrappedVk"], ownerAfter["wrappedVk"], "the owner's wrap is back as it was")
        assertEquals(bobBefore["wrappedVk"], bobAfter["wrappedVk"], "bob's wrap is back as it was")
        assertEquals(bobBefore["signedGrant"], bobAfter["signedGrant"], "bob's grant is back as it was")
    }

    @Test fun theQuotaMetersOfEveryoneAreTheSameAfterTheRemoveAndTheLeave() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val o = vault(owner)
        join(o, alice)
        join(o, bob)
        val quotaOf = { p: kotlinx.serialization.json.JsonObject -> p["quota"]!!.jsonObject }
        val before = listOf(owner, alice, bob).map { quotaOf(pull(it)) }
        remove(o, alice)
        leave(o, bob)
        val after = listOf(owner, alice, bob).map { quotaOf(pull(it)) }
        // The key texts are not item bytes, and no meter counts a grant row's texts.
        assertEquals(before, after, "every meter of every account is unchanged")
        // Control: the meters are read from live state (a new vault moves the owner's count of owned vaults).
        vault(owner)
        assertNotEquals(before[0], quotaOf(pull(owner)), "the owner's meters do move when the owner's state moves")
    }
}
