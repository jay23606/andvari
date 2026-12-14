package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the server serves after a remove or a leave (spec 03 sections 4, 10.6, 10.7, 11.2):
 *
 * 1. No answer to anyone (the member who went, the owner, a member who stays) carries the key texts of the member who
 *    went. This holds today, because every route serves only active rows; it must keep holding.
 * 2. The vault log is untouched by the change: every stored frame still verifies from the genesis with the shared
 *    verifier, the stored head is the replay's head, and the frames before the remove are byte for byte as they were.
 * 3. The member who went still reads the log up to and including the entry that cut them off, and their pull still says
 *    why the vault went. Both read the grant row, which is why the row is blanked, never deleted.
 *
 * Change an assertion only with a written security review.
 */
class LeftKeysNeverServedTest {

    @Test fun noAnswerToAnyoneCarriesTheKeyTextsOfTheMemberWhoWent() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val carol = member("carol@example.com")
        val o = vault(owner)
        val aliceKeys = join(o, alice)
        val bobKeys = join(o, bob)
        val carolKeys = join(o, carol)
        // Control: before anyone goes, alice's own pull does carry her texts, so the search below can find them.
        val aliceBefore = answers(alice, o.vaultId)["pull"]!!
        assertTrue(aliceBefore.contains(aliceKeys.grant) && aliceBefore.contains(aliceKeys.wrap), "alice's pull carries her grant and wrap while she is a member")

        remove(o, alice)
        leave(o, bob)

        val gone = mapOf("alice's grant" to aliceKeys.grant, "alice's wrap" to aliceKeys.wrap, "bob's grant" to bobKeys.grant, "bob's wrap" to bobKeys.wrap)
        val found = ArrayList<String>()
        for ((who, me) in listOf("owner" to owner, "alice" to alice, "bob" to bob, "carol" to carol)) {
            for ((route, text) in answers(me, o.vaultId)) {
                for ((name, value) in gone) if (text.contains(value)) found += "$who's $route answer carries $name"
            }
        }
        assertEquals(emptyList(), found, found.joinToString("\n"))
        // Control: carol, who stays, still gets her own texts.
        val carolPull = answers(carol, o.vaultId)["pull"]!!
        assertTrue(carolPull.contains(carolKeys.grant) && carolPull.contains(carolKeys.wrap), "carol's pull still carries her own grant and wrap")
    }

    @Test fun theLogStillVerifiesFromItsGenesis_andItsFramesAreUnchanged() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val o = vault(owner)
        join(o, alice)
        join(o, bob)
        val framesBefore = frames(o.vaultId)

        remove(o, alice)
        leave(o, bob)

        val framesAfter = frames(o.vaultId)
        assertEquals(framesBefore, framesAfter.take(framesBefore.size), "every frame stored before is byte for byte as it was")
        assertEquals(framesBefore.size + 2, framesAfter.size, "exactly the remove and the leave were appended")
        val (verdict, seq, hash) = replay(o.vaultId)
        assertNull(verdict, "every stored frame verifies from the genesis with the shared verifier")
        assertEquals(storedHead(o.vaultId), seq to hash, "the stored head is the head the replay reaches")
    }

    @Test fun theMemberWhoWentStillReadsTheLogUpToTheirExit_andIsToldWhy() = leftKeysTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val o = vault(owner)
        join(o, alice)
        join(o, bob)

        remove(o, alice)
        val removedAt = o.v.seq
        leave(o, bob)
        val leftAt = o.v.seq
        // One more entry after both, so that "up to their exit" is not simply the head.
        join(o, member("dave@example.com"))

        for ((me, upto, reason) in listOf(Triple(alice, removedAt, "removed"), Triple(bob, leftAt, "left"))) {
            val r = c.call(HttpMethod.Get, "/api/v1/vaults/${o.vaultId}/log", token = me.token)
            assertEquals(200, r.status.value, "${me.email} still reads the log up to the entry that cut them off: ${r.bodyAsText()}")
            val page = WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject
            assertEquals(upto, page["head"]!!.jsonObject["seq"]!!.jsonPrimitive.content.toLong(), "${me.email}: the head they see is their exit")
            assertEquals(frames(o.vaultId).take((upto + 1).toInt()), page["entries"]!!.jsonArray.map { it.jsonPrimitive.content }, "${me.email}: the entries")
            val info = pull(me)["removedGrantsInfo"]!!.jsonArray.map { it.jsonObject }.filter { it["vaultId"]!!.jsonPrimitive.content == o.vaultId }
            assertEquals(listOf(reason), info.map { it["reason"]!!.jsonPrimitive.content }, "${me.email} is told why the vault went")
            assertFalse(pull(me)["grants"]!!.jsonArray.any { it.jsonObject["vaultId"]!!.jsonPrimitive.content == o.vaultId }, "${me.email} has no grant served")
        }
    }
}
