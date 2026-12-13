package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.server.OperatorAcceptSeam as Seam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A handover stored with the incoming account's acceptance (spec 01 section 5.8; spec 03 section 17.2):
 *
 * 1. The operator sends a card naming another account together with that account's honest acceptance of exactly that
 *    card's position: the card is stored, the operator role moves to the named account and the old operator becomes a
 *    member, in the same request.
 * 2. The stored handover is audited `instance_card_update` with the meta `seq=<n> handover from=<old> to=<new>`.
 * 3. The new operator is mailed at once: one `operator_handover` mail, to its address.
 * 4. The acceptance is kept with the card, as sent, and `GET /instance` does not serve it.
 * 5. The new operator signs the next card as before (a rename, no acceptance).
 * 6. The window's bounds: an acceptance of exactly 7 days, one millisecond before its end, is taken.
 *
 * Control: a card that names the caller (a rename) is stored as today, without an acceptance: its audit meta is
 * `seq=<n>`, no role changes and no handover mail is sent.
 *
 * Change an assertion only with a written security review.
 */
class OperatorAcceptStoredTest {

    @Test fun aHandoverWithItsHonestAcceptanceIsStored_theRoleMoves_itIsAudited_andTheNewOperatorIsMailed() = operatorAcceptTest {
        val op = account("op@example.com", role = "operator")
        val bob = account("bob@example.com")
        val opToken = token(op)
        card0(op, opToken)
        val auditsBefore = cardAuditMetas()
        assertEquals(0, handoverMails().size, "no handover mail before the handover")

        val card1 = nextCard(op, bob)
        val accept = honestAccept(bob)
        val r = put(op, opToken, card1, accept)
        assertEquals(200, r.status.value, "the handover with its acceptance is stored: ${r.bodyAsText()}")
        val hash1 = sha256Hex(Bytes.fromB64(card1))
        assertEquals(1L to hash1, head(), "the chain head is the handover card")
        assertEquals("operator", roleOf(bob), "the named account is the operator")
        assertEquals("member", roleOf(op), "the old operator is a member")

        assertEquals(auditsBefore + Seam.handoverMeta(1, op.userId, bob.userId), cardAuditMetas(), "one audit row, naming both accounts")
        val mails = handoverMails()
        assertEquals(1, mails.size, "one handover mail")
        assertEquals(bob.email, mails.single().first, "to the new operator")

        assertEquals(accept, Seam.storedAccept(s, 1), "the acceptance is kept with its card, as sent")
        val served = servedChain()
        assertTrue(served.contains(card1), "the handover card is served")
        assertFalse(served.contains(accept), "the acceptance is not served")

        // The new operator signs the next card as before: a rename, which takes no acceptance.
        val bobToken = token(bob)
        val rename = put(bob, bobToken, nextCard(bob, bob, nameB64 = otherName("Bob home")), null)
        assertEquals(200, rename.status.value, "the new operator's rename: ${rename.bodyAsText()}")
        assertEquals(Seam.cardMeta(2), cardAuditMetas().last(), "a rename is audited as today")
        assertEquals(1, handoverMails().size, "a rename sends no handover mail")
    }

    @Test fun anAcceptanceOfExactlySevenDays_oneMillisecondBeforeItsEnd_isTaken() = operatorAcceptTest {
        val op = account("op@example.com", role = "operator")
        val bob = account("bob@example.com")
        val opToken = token(op)
        card0(op, opToken)
        val expiresAt = clock.ms + 1
        val issuedAt = expiresAt - Seam.WINDOW_MAX_MS
        val r = put(op, opToken, nextCard(op, bob), honestAccept(bob, issuedAt = issuedAt, expiresAt = expiresAt))
        assertEquals(200, r.status.value, "a window of exactly 7 days, the server's clock one millisecond before its end: ${r.bodyAsText()}")
        assertEquals("operator", roleOf(bob))
    }

    @Test fun aCardThatNamesTheCaller_isStoredAsToday_withoutAnAcceptance_control() = operatorAcceptTest {
        val op = account("op@example.com", role = "operator")
        val bob = account("bob@example.com")
        val opToken = token(op)
        card0(op, opToken)
        assertEquals(listOf<String?>(Seam.cardMeta(0)), cardAuditMetas(), "card 0 is audited as today")

        val rename = nextCard(op, op, nameB64 = otherName("Renamed home"))
        val r = put(op, opToken, rename, null)
        assertEquals(200, r.status.value, "a rename with no acceptance: ${r.bodyAsText()}")
        assertEquals(1L, head()!!.first)
        assertEquals("operator", roleOf(op))
        assertEquals("member", roleOf(bob))
        assertEquals(listOf<String?>(Seam.cardMeta(0), Seam.cardMeta(1)), cardAuditMetas(), "audited `seq=<n>`, as today")
        assertEquals(0, handoverMails().size, "no handover mail")
        assertTrue(servedChain().contains(rename), "the rename is served")
    }
}
