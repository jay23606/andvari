package io.silencelen.andvari.server

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * A member who went and is added again gets fresh rows: the new add writes the owner's new signed grant and the empty
 * wrap (as every add does), and the member's next self-wrap writes their new wrap. Nothing of the old texts comes back,
 * from the row or from anywhere else. A second exit blanks the new texts the same way.
 *
 * The first part (the fresh rows) holds today; the last assertion (the second exit) is red today.
 *
 * Change an assertion only with a written security review.
 */
class LeftKeysReAddTest {

    @Test fun reAddingAMemberWhoWasRemovedWritesFreshRows_andAnExitAgainBlanksThem() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val o = vault(owner)
        val old = join(o, alice)
        remove(o, alice)

        val grant = reAdd(o, alice)
        val added = row(o.vaultId, alice.userId)!!
        assertNull(added["revokedAt"], "active again")
        assertNull(added["revokedReason"], "no reason while active")
        assertEquals(grant, added["signedGrant"], "the new add's signed grant is stored")
        assertEquals("", added["wrappedVk"], "an add stores no wrap until the member puts one")
        val wrap = b32()
        assertEquals(200, selfWrap(o, alice, wrap).status.value)
        assertEquals(wrap, row(o.vaultId, alice.userId)!!["wrappedVk"], "the member's new wrap is stored")

        val served = pull(alice)["grants"]!!.jsonArray.map { it.jsonObject }.single { it["vaultId"]!!.jsonPrimitive.content == o.vaultId }
        assertEquals(grant, served["signedGrant"]!!.jsonPrimitive.content, "the pull serves the new grant")
        assertEquals(wrap, served["wrappedVk"]!!.jsonPrimitive.content, "the pull serves the new wrap")
        for ((name, text) in answers(alice, o.vaultId)) {
            assertFalse(text.contains(old.grant) || text.contains(old.wrap), "alice's $name answer carries none of the old texts")
        }

        val before = row(o.vaultId, alice.userId)!!
        remove(o, alice)
        assertBlanked(o, alice, LeftKeysSeam.REASON_REMOVED, before, "alice removed a second time")
    }

    @Test fun reAddingAMemberWhoLeftWritesFreshRows_andAnExitAgainBlanksThem() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val o = vault(owner)
        join(o, alice)
        leave(o, alice)

        val grant = reAdd(o, alice)
        assertEquals(grant, row(o.vaultId, alice.userId)!!["signedGrant"], "the new add's signed grant is stored")
        val wrap = b32()
        assertEquals(200, selfWrap(o, alice, wrap).status.value)
        assertEquals(wrap, row(o.vaultId, alice.userId)!!["wrappedVk"], "the member's new wrap is stored")

        val before = row(o.vaultId, alice.userId)!!
        leave(o, alice)
        assertBlanked(o, alice, LeftKeysSeam.REASON_LEFT, before, "alice left a second time")
    }
}
