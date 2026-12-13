package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.core.model.wire.MutationStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Role changes and the vault download (spec 03 section 4, the pull). Today every `role` entry moves the member's grant
 * `rev`, and the pull sends every item of a grant whose `rev` moved, so each role change makes each of the member's
 * devices download the whole vault again. [LogBoundSeam.ROLE_CHANGE_RESENDS_VAULT] says whether the change keeps that:
 * - kept (true): the first test is a fence on today's behaviour, and the bound is the cap: role entries count against
 *   it, so the number of downloads a vault's owner can cause is bounded by the cap;
 * - ended (false): a role change sends the new grant row and no item.
 * Either way the member's devices learn the new role, and an add (also an add again after a remove) still sends the
 * whole vault.
 *
 * Change an assertion only with a written security review.
 */
class LogBoundRoleChurnTest {
    private val items = 3

    @Test fun eachRoleChange_resendsTheVaultOrNot_asTheChangeSays_andTheMemberLearnsTheRole() = logBoundTest {
        val owner = member("owner@example.com")
        val m = member("member@example.com")
        val v = vault(owner)
        add(v, m)
        repeat(items) { assertEquals(MutationStatus.APPLIED, c.putItem(owner, v.vaultId).status) }
        val first = pull(m, 0)
        assertEquals(items, itemsOf(first, v.vaultId), "control: the member's first pull carries the vault")
        var cursor = revOf(first)

        val counts = ArrayList<Int>()
        repeat(4) {
            val (frame, to) = nextRole(v, m)
            ok(v, owner, frame)
            roleStored(v, m, to)
            val p = pull(m, cursor)
            assertEquals(to.literal, roleOf(p, v.vaultId), "the member's pull carries the new role")
            counts += itemsOf(p, v.vaultId)
            cursor = revOf(p)
        }
        val expected = if (LogBoundSeam.ROLE_CHANGE_RESENDS_VAULT) List(4) { items } else List(4) { 0 }
        assertEquals(expected, counts, "the items each pull after a role change carries")

        // Control: a pull with nothing new carries no item.
        assertEquals(0, itemsOf(pull(m, cursor), v.vaultId), "control: nothing new, no item")
        // Control: an add again after a remove sends the whole vault, either way.
        remove(v, m)
        cursor = revOf(pull(m, cursor))
        reAdd(v, m)
        assertEquals(items, itemsOf(pull(m, cursor), v.vaultId), "an add again sends the whole vault")
    }

    @Test fun roleChurn_isBoundedByTheCap() = logBoundTest(LogBoundSeam.withLogCap(TestKit.config(), LogBoundSeam.testCap())) {
        val owner = member("owner@example.com")
        val m = member("member@example.com")
        val v = vault(owner)
        add(v, m)
        repeat(items) { assertEquals(MutationStatus.APPLIED, c.putItem(owner, v.vaultId).status) }
        var cursor = revOf(pull(m, 0))

        var stored = 0
        var downloads = 0
        var refused = false
        for (i in 0 until 200) {
            val (frame, to) = nextRole(v, m)
            val r = post(v, owner, frame)
            if (r.status.value == LogBoundSeam.LOG_FULL_STATUS && r.errorCode() == LogBoundSeam.LOG_FULL) {
                refused = true
                break
            }
            assertEquals(200, r.status.value, r.bodyAsText())
            val head = headAt(v.vaultId, v.next)
            v.seq = head.seq
            v.head = head.hash
            v.lastAt = head.at
            roleStored(v, m, to)
            stored++
            val p = pull(m, cursor)
            if (itemsOf(p, v.vaultId) > 0) downloads++
            cursor = revOf(p)
        }
        assertTrue(refused, "role changes stop at the cap ($stored were stored)")
        assertTrue(used(v.vaultId) <= LogBoundSeam.testCap(), "the role changes stayed within the cap")
        assertEquals(if (LogBoundSeam.ROLE_CHANGE_RESENDS_VAULT) stored else 0, downloads, "downloads of the whole vault caused by role changes")
        assertEquals(0, itemsOf(pull(m, cursor), v.vaultId), "the refused role change sends nothing")
    }
}
