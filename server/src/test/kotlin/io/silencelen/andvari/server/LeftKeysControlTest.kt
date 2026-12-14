package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.core.trust.LogEntry
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Controls: requests refused today stay refused as today, and a refused request changes no grant row (harmless wrong
 * inputs, never a change to the product):
 *
 * 1. Someone who was never a member posts a leave and a self-wrap: `403 no_grant`, as today.
 * 2. A member who is not the owner posts a remove: `403 not_vault_owner`, as today.
 * 3. The owner removes someone who is not a member: refused by the shared verifier (`400 precondition`), as today.
 * 4. A member who was removed posts a self-wrap: `403 no_grant`, as today, and writes nothing into their kept row; nor
 *    does a second leave.
 *
 * Change an assertion only with a written security review.
 */
class LeftKeysControlTest {

    @Test fun refusedRequestsAreRefusedAsToday_andChangeNoRow() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val carol = member("carol@example.com")
        val o = vault(owner)
        join(o, alice)
        join(o, bob)
        val before = allRows()
        val headBefore = storedHead(o.vaultId)

        val leave = o.v.append(carol, LogEntry.Leave(o.vaultId, o.v.next, o.v.head, carol.userId, o.v.at))
        assertEquals(403, leave.status.value, leave.bodyAsText())
        assertEquals("no_grant", leave.errorCode(), "a leave by someone who was never a member")
        val wrap = selfWrap(o, carol, b32())
        assertEquals(403, wrap.status.value, wrap.bodyAsText())
        assertEquals("no_grant", wrap.errorCode(), "a self-wrap by someone who was never a member")

        val byWriter = o.v.append(bob, LogEntry.Remove(o.vaultId, o.v.next, o.v.head, bob.userId, o.v.at, alice.userId))
        assertEquals(403, byWriter.status.value, byWriter.bodyAsText())
        assertEquals("not_vault_owner", byWriter.errorCode(), "a remove by a member who is not the owner")

        val ofStranger = o.v.append(owner, LogEntry.Remove(o.vaultId, o.v.next, o.v.head, owner.userId, o.v.at, carol.userId))
        assertEquals(400, ofStranger.status.value, ofStranger.bodyAsText())
        assertEquals("precondition", ofStranger.errorCode(), "a remove of someone who is not a member")

        assertEquals(before, allRows(), "no grant row changed")
        assertEquals(headBefore, storedHead(o.vaultId), "nothing was appended")
    }

    @Test fun aRemovedMembersSelfWrapAndSecondLeaveAreRefused_andWriteNothingIntoTheirRow() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val o = vault(owner)
        join(o, alice)
        remove(o, alice)
        val kept = row(o.vaultId, alice.userId)
        val headBefore = storedHead(o.vaultId)

        val wrap = selfWrap(o, alice, b32())
        assertEquals(403, wrap.status.value, wrap.bodyAsText())
        assertEquals("no_grant", wrap.errorCode(), "a self-wrap by a member who was removed")
        val leave = o.v.append(alice, LogEntry.Leave(o.vaultId, o.v.next, o.v.head, alice.userId, o.v.at))
        assertEquals(403, leave.status.value, leave.bodyAsText())
        assertEquals("no_grant", leave.errorCode(), "a leave by a member who was removed")

        assertEquals(kept, row(o.vaultId, alice.userId), "the removed member's row is as the remove left it")
        assertEquals(headBefore, storedHead(o.vaultId), "nothing was appended")
    }
}
