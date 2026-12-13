package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.server.OperatorAcceptSeam as Seam
import io.silencelen.andvari.server.OperatorAcceptWorld.Companion.q
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Which handovers are not stored (spec 01 section 5.8; spec 03 section 17.2):
 *
 * 1. A handover card with no acceptance, or with one that is not the named account's honest acceptance of exactly this
 *    card: `400 bad_accept`. The rows cover the frame's parse verdicts, another purpose, version 2, the window rules
 *    (`expiresAt > issuedAt`, at most 7 days), the signer (the named account's genesis key, the statement's and the
 *    card's `operatorSignKey`), the signature, `instanceId`, `seq`, `prev` and `operator`, and the server's clock at
 *    `expiresAt` exactly.
 * 2. A replay: an acceptance a stored handover was taken with, offered again with a later handover card to the same
 *    account. Its position is taken, so it is refused.
 * 3. An acceptance sent with a card that names the caller (card 0, a rename): `400 bad_accept`, even when it is a
 *    well-made acceptance.
 * 4. The order: the card checks and the handover target checks come before the acceptance, so a bad card is still
 *    `bad_card`, a stale one `card_head_moved`, and a target that may not be the operator `409 handover_target_invalid`,
 *    whatever acceptance comes with it.
 *
 * After every refusal nothing is stored: the chain head, the number of cards, every account's role, the card audit rows
 * and the handover mails are as they were. Then the honest acceptance is taken, so each refusal was the input's.
 *
 * Change an assertion only with a written security review.
 */
class OperatorAcceptRefusedTest {

    private suspend fun assertRefused(r: HttpResponse, status: Int, code: String, what: String) {
        assertEquals(status, r.status.value, "$what: ${r.bodyAsText()}")
        assertEquals(code, r.errorCode(), what)
    }

    private fun OperatorAcceptWorld.assertNothingStored(before: AcceptSnapshot, what: String) {
        assertEquals(before, snapshot(), "$what: nothing stored, no role changed, no audit row, no mail")
    }

    @Test fun aHandoverWhoseAcceptanceIsMissingOrNotGoodForThisCardIsRefused_andTheHonestOneIsTakenAfter() = operatorAcceptTest {
        val op = account("op@example.com", role = "operator")
        val bob = account("bob@example.com")
        val carol = account("carol@example.com")
        val opToken = token(op)
        card0(op, opToken)
        val hash0 = head()!!.second
        // Card 1 is a rename, so that the handover takes position 2 and both neighbours of its position exist.
        assertEquals(200, put(op, opToken, nextCard(op, op, nameB64 = otherName("Second name")), null).status.value)
        assertEquals(1L, head()!!.first)

        val card2 = nextCard(op, bob)
        val good = nextFields(bob)
        val now = clock.ms
        val negatedBobKey = bob.identity.edPub.copyOf().also { it[31] = (it[31].toInt() xor 0x80).toByte() }
        val rows: List<Pair<String, String?>> = listOf(
            "no acceptance" to null,
            "an empty acceptance" to "",
            "not base64url" to "%%%%",
            "padded base64url" to frame(good, bob.identity) + "=",
            "sixteen random bytes" to b16(),
            "another magic" to otherMagic(frame(good, bob.identity)),
            "fields out of order" to frame(good.moved("operator", after = "operatorSignKey"), bob.identity),
            "a key too many" to frame(good.plus("note", q("x")), bob.identity),
            "no expiresAt" to frame(good.without("expiresAt"), bob.identity),
            "seq as a string" to frame(good.with("seq", q("2")), bob.identity),
            "the fields under the identity step's purpose" to frame(good, bob.identity, purpose = 0x0B),
            "the fields under the card's purpose" to frame(good, bob.identity, purpose = OperatorAcceptWorld.CARD_PURPOSE),
            "the handover card itself" to card2,
            "another purpose literal" to frame(good.with("purpose", q("identity-step")), bob.identity),
            "version 2" to frame(good.with("v", "2"), bob.identity),
            "expiresAt equal to issuedAt" to frame(good.with("expiresAt", now.toString()), bob.identity),
            "expiresAt before issuedAt" to frame(good.with("expiresAt", (now - 1).toString()), bob.identity),
            "a window of 7 days and 1 ms" to frame(good.with("expiresAt", (now + Seam.WINDOW_MAX_MS + 1).toString()), bob.identity),
            "issuedAt more than five minutes ahead of the server's clock" to
                frame(good.with("issuedAt", (now + Seam.SKEW_MS + 1).toString()).with("expiresAt", (now + Seam.SKEW_MS + 1 + OperatorAcceptWorld.DAY_MS).toString()), bob.identity),
            "the server's clock at expiresAt exactly" to
                frame(good.with("issuedAt", (now - OperatorAcceptWorld.DAY_MS).toString()).with("expiresAt", now.toString()), bob.identity),
            "bob's fields signed by another member's key" to frame(good, carol.identity),
            "another member's own acceptance of this position" to frame(nextFields(carol), carol.identity),
            "bob's key, operatorSignKey naming another member's key" to frame(good.with("operatorSignKey", q(Bytes.toB64(carol.identity.edPub))), bob.identity),
            "bob's key, operatorSignKey naming the negation of bob's key" to frame(good.with("operatorSignKey", q(Bytes.toB64(negatedBobKey))), bob.identity),
            "bob's key, operator naming another member" to frame(good.with("operator", q(carol.userId)), bob.identity),
            "bob's key, operator naming the old operator" to frame(good.with("operator", q(op.userId)), bob.identity),
            "a signature that does not verify" to flipSignature(frame(good, bob.identity)),
            "another instanceId" to frame(good.with("instanceId", q(uuid())), bob.identity),
            "seq one above the card's" to frame(good.with("seq", "3"), bob.identity),
            "seq one below the card's" to frame(good.with("seq", "1"), bob.identity),
            "prev of the position before" to frame(good.with("prev", q(hash0)), bob.identity),
            "prev of zeros" to frame(good.with("prev", q(TestKit.ZERO64)), bob.identity),
            "the acceptance of the position before, card and all" to frame(acceptFields(bob, 1, hash0), bob.identity),
        )
        for ((what, accept) in rows) {
            val before = snapshot()
            assertRefused(put(op, opToken, card2, accept), Seam.BAD_ACCEPT_STATUS, Seam.BAD_ACCEPT, what)
            assertNothingStored(before, what)
        }
        // Control: every refusal above was the input's; the honest acceptance of the same card is taken.
        val honest = frame(good, bob.identity)
        val r = put(op, opToken, card2, honest)
        assertEquals(200, r.status.value, "the honest acceptance after the refused ones: ${r.bodyAsText()}")
        assertEquals(2L to sha256Hex(Bytes.fromB64(card2)), head(), "the handover card is the head")
        assertEquals("operator", roleOf(bob))
        assertEquals(honest, Seam.storedAccept(s, 2), "the acceptance it was taken with is kept")
    }

    @Test fun anAcceptanceAStoredHandoverWasTakenWith_isRefusedWhenOfferedAgain() = operatorAcceptTest {
        val op = account("op@example.com", role = "operator")
        val bob = account("bob@example.com")
        val opToken = token(op)
        card0(op, opToken)
        // op hands over to bob with bob's acceptance of position 1.
        val first = honestAccept(bob)
        assertEquals(200, put(op, opToken, nextCard(op, bob), first).status.value, "the first handover")
        // bob hands back to op with op's acceptance of position 2.
        val bobToken = token(bob)
        assertEquals(200, put(bob, bobToken, nextCard(bob, op), honestAccept(op)).status.value, "the handover back")
        assertEquals("operator", roleOf(op))

        // op hands over to bob again (position 3) and offers bob's first acceptance: its position is taken.
        val card3 = nextCard(op, bob)
        val before = snapshot()
        assertRefused(put(op, opToken, card3, first), Seam.BAD_ACCEPT_STATUS, Seam.BAD_ACCEPT, "a replayed acceptance")
        assertNothingStored(before, "a replayed acceptance")
        // Control: bob's acceptance of position 3 is taken.
        assertEquals(200, put(op, opToken, card3, honestAccept(bob)).status.value, "a fresh acceptance of the same card")
        assertEquals("operator", roleOf(bob))
    }

    @Test fun anAcceptanceWithACardThatNamesTheCallerIsRefused_card0AndARename() = operatorAcceptTest {
        val op = account("op@example.com", role = "operator")
        val bob = account("bob@example.com")
        val opToken = token(op)

        // Card 0 names the caller: an acceptance with it is refused, and card 0 without one is taken.
        val card0 = card(op, 0, TestKit.ZERO64, op)
        val ownAt0 = frame(acceptFields(op, 0, TestKit.ZERO64), op.identity)
        var before = snapshot()
        assertRefused(put(op, opToken, card0, ownAt0), Seam.BAD_ACCEPT_STATUS, Seam.BAD_ACCEPT, "card 0 with the caller's own acceptance")
        assertNothingStored(before, "card 0 with an acceptance")
        assertEquals(200, put(op, opToken, card0, null).status.value, "card 0 without an acceptance")

        // A rename: refused with the caller's own well-made acceptance, and with another member's; taken without one.
        val rename = nextCard(op, op, nameB64 = otherName("Renamed home"))
        for ((what, accept) in listOf("the caller's own acceptance" to honestAccept(op), "another member's acceptance" to honestAccept(bob))) {
            before = snapshot()
            assertRefused(put(op, opToken, rename, accept), Seam.BAD_ACCEPT_STATUS, Seam.BAD_ACCEPT, "a rename with $what")
            assertNothingStored(before, "a rename with $what")
        }
        assertEquals(200, put(op, opToken, rename, null).status.value, "the rename without an acceptance")
        assertEquals("operator", roleOf(op))
        assertEquals("member", roleOf(bob))
    }

    @Test fun theCardAndTargetChecksComeBeforeTheAcceptance() = operatorAcceptTest {
        val op = account("op@example.com", role = "operator")
        val bob = account("bob@example.com")
        val opToken = token(op)
        card0(op, opToken)
        val card1 = nextCard(op, bob)
        val accepts = listOf("no acceptance" to null, "sixteen random bytes" to b16(), "the honest acceptance" to honestAccept(bob))

        // A disabled target: 409 handover_target_invalid, whatever acceptance comes with the card.
        s.db.tx { it.exec("UPDATE users SET status='disabled', disabledAt=1 WHERE userId=?", bob.userId) }
        for ((what, accept) in accepts) {
            val before = snapshot()
            assertRefused(put(op, opToken, card1, accept), Seam.TARGET_INVALID_STATUS, Seam.TARGET_INVALID, "a disabled target, $what")
            assertNothingStored(before, "a disabled target, $what")
        }
        s.db.tx { it.exec("UPDATE users SET status='active', disabledAt=NULL WHERE userId=?", bob.userId) }

        // A target with operator recovery on: the same.
        s.db.tx { it.exec("UPDATE users SET recovery='operator' WHERE userId=?", bob.userId) }
        for ((what, accept) in accepts.take(2)) {
            val before = snapshot()
            assertRefused(put(op, opToken, card1, accept), Seam.TARGET_INVALID_STATUS, Seam.TARGET_INVALID, "a target with operator recovery, $what")
            assertNothingStored(before, "a target with operator recovery, $what")
        }
        s.db.tx { it.exec("UPDATE users SET recovery='private' WHERE userId=?", bob.userId) }

        // A card the previous operator did not sign is bad_card, and a card at a taken position card_head_moved, with no acceptance.
        val before = snapshot()
        assertRefused(put(op, opToken, card(bob, 1, head()!!.second, bob), null), 400, "bad_card", "a card bob signed, no acceptance")
        assertRefused(put(op, opToken, card(op, 0, TestKit.ZERO64, bob), null), 409, "card_head_moved", "a card at a taken position, no acceptance")
        assertNothingStored(before, "the card checks")

        // Control: the honest acceptance with the same card is taken.
        assertEquals(200, put(op, opToken, card1, honestAccept(bob)).status.value, "the honest handover")
        assertEquals("operator", roleOf(bob))
    }
}
