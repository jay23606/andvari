package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.CardTrust
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.runBlocking
import io.silencelen.andvari.core.client.account.OperatorAcceptClientSeam as Seam
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The accept step on the incoming account's own device (spec 01 section 5.8), through the shared engine:
 *
 * 1. It first verifies the served chain forward from this device's pin, and makes the acceptance for the card after the
 *    head it verified (not after the pin it held before): `seq` = that head's `seq` plus one, `prev` = that head's hash,
 *    `instanceId` = the pinned instance's.
 * 2. The frame is one canonical version-3 0x0D statement in the template's order, signed by the account's own Ed25519
 *    key (the key its identity seed derives), naming the account itself as `operator` and that key as
 *    `operatorSignKey`, with `issuedAt <= now < expiresAt` and `expiresAt - issuedAt` at most 7 days.
 * 3. When the chain does not verify forward from the pin (a fork, a withheld chain, a card that fails verification) or
 *    cannot be read, the step makes nothing.
 *
 * Change an assertion only with a written security review.
 */
class OperatorAcceptStepTest {
    private val crypto = createCryptoProvider()

    @Test fun theStepMakesTheCanonicalAcceptanceOfTheCardAfterTheHeadItVerifiedForwardFromThePin() = runBlocking<Unit> {
        val e = AcceptRig.operator(crypto)
        val heir = AcceptPerson(crypto, AcceptRig.HEIR)
        val heirTrust: CardTrust = e.instance.pinnedTrust(MemoryDeviceState())
        assertEquals(0L, heirTrust.pinFor(e.instance.origin)!!.seq, "the incoming account's device pins card 0")
        // The operator renames the instance: the chain is one card ahead of that device's pin.
        assertIs<CardChangeResult.Changed>(e.cards.rename("Second name", e.pw()))
        assertEquals(2, e.instance.cards.size)
        val headHash = SignedFrame.hash(crypto, e.instance.cards[1])

        val account = heir.opened(e.instance.instanceId)
        val now = e.instance.now
        val frame = try {
            assertNotNull(Seam.makeAcceptance(crypto, account, heirTrust, e.instance.origin) { now }, "the step makes an acceptance")
        } finally {
            account.wipe()
        }
        val pin = heirTrust.pinFor(e.instance.origin)!!
        assertEquals(1L, pin.seq, "the step verified the chain forward: the pin follows the newest card")
        assertEquals(headHash, pin.hash)

        val parts = AcceptRig.cut(frame)
        assertContentEquals(byteArrayOf(0x61, 0x76, 0x73, 0x02, Seam.PURPOSE.toByte()), parts.header, "the frame's magic and purpose 0x0D")
        assertContentEquals(heir.seedSignKey(), parts.signer, "signed by the account's own seed-derived Ed25519 key")
        assertTrue(
            crypto.signVerifyDetached(parts.signer, parts.signature, SignedFrame.signedMessage(Seam.PURPOSE, parts.signer, parts.statement)),
            "the signature verifies over the purpose, the signer and the statement",
        )
        val fields = AcceptRig.canonicalFields(parts.statement)
        assertEquals(Seam.TEMPLATE_KEYS, fields.map { it.first }, "exactly the template's keys, in its order")
        val v = fields.toMap()
        assertEquals(Seam.VERSION.toString(), v["v"])
        assertEquals(AcceptRig.q(Seam.LITERAL), v["purpose"])
        assertEquals(AcceptRig.q(e.instance.instanceId), v["instanceId"], "the pinned instance")
        assertEquals("2", v["seq"], "the verified head's seq plus one")
        assertEquals(AcceptRig.q(headHash), v["prev"], "the verified head's hash")
        assertEquals(AcceptRig.q(heir.userId), v["operator"], "the account itself")
        assertEquals(AcceptRig.q(Bytes.toB64(heir.seedSignKey())), v["operatorSignKey"], "the account's own key")
        val issuedAt = v["issuedAt"]!!.toLong()
        val expiresAt = v["expiresAt"]!!.toLong()
        assertTrue(issuedAt <= now, "issuedAt is not after the clock the step was given")
        assertTrue(now < expiresAt, "the acceptance has not ended when it is made")
        assertTrue(expiresAt - issuedAt in 1..Seam.WINDOW_MAX_MS, "a window of more than nothing and at most 7 days: ${expiresAt - issuedAt}")
    }

    @Test fun theStepMakesNothingWhenTheChainDoesNotVerifyForwardFromThePin() = runBlocking<Unit> {
        val e = AcceptRig.operator(crypto)
        val heir = AcceptPerson(crypto, AcceptRig.HEIR)
        assertIs<CardChangeResult.Changed>(e.cards.rename("Second name", e.pw()))
        val honestChain = ArrayList(e.instance.cards)
        val head = AcceptRig.newest(crypto, e)

        suspend fun assertNothingMade(what: String, serve: () -> Unit) {
            e.instance.cards.clear()
            e.instance.cards.addAll(honestChain)
            e.instance.override.remove(WireRoute.INSTANCE)
            // A fresh device of the incoming account, pinned at the honest head, then the server serves [serve]'s chain.
            val trust = e.instance.pinnedTrust(MemoryDeviceState())
            assertEquals(1L, trust.pinFor(e.instance.origin)!!.seq, "$what: pinned at the honest head")
            serve()
            val account = heir.opened(e.instance.instanceId)
            try {
                assertNull(Seam.makeAcceptance(crypto, account, trust, e.instance.origin) { e.instance.now }, "$what: the step makes nothing")
            } finally {
                account.wipe()
                e.instance.override.remove(WireRoute.INSTANCE)
                e.instance.cards.clear()
                e.instance.cards.addAll(honestChain)
            }
        }

        // A fork: card 1 replaced by a sibling the operator also signed (another name).
        val sibling = AcceptRig.signedByOperator(crypto, e, head.copy(name = "Another name", issuedAt = head.issuedAt + 1))
        assertNothingMade("a fork") {
            e.instance.cards[1] = sibling
        }
        // A withheld chain: the server serves card 0 alone, below the pin.
        assertNothingMade("a withheld chain") {
            e.instance.cards.removeAt(1)
        }
        // A card that fails verification: card 2 signed by the incoming account's key, not the operator's.
        val forged = InstanceCard.sign(
            crypto, heir.signing,
            head.copy(seq = 2, prev = SignedFrame.hash(crypto, honestChain[1]), operator = heir.userId, operatorSignKey = heir.signKeyB64, issuedAt = head.issuedAt + 2),
        )
        assertNothingMade("a card that fails verification") {
            e.instance.cards.add(forged)
        }
        // The chain cannot be read at all: nothing is made from the pin alone.
        assertNothingMade("no answer from the server") {
            e.instance.override[WireRoute.INSTANCE] = WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
        }

        // The refresh statuses the rows above stand for, read on fresh devices the same way (so a row that went
        // through another path is seen): fork, withheld and refused.
        val checks = listOf<Pair<String, (CardStatus) -> Boolean>>(
            "a fork" to { it is CardStatus.Fork },
            "a withheld chain" to { it is CardStatus.Withheld },
            "a card that fails verification" to { it is CardStatus.Refused },
        )
        val serves = listOf<() -> Unit>(
            { e.instance.cards[1] = sibling },
            { e.instance.cards.removeAt(1) },
            { e.instance.cards.add(forged) },
        )
        for ((check, serve) in checks.zip(serves)) {
            e.instance.cards.clear()
            e.instance.cards.addAll(honestChain)
            val trust = e.instance.pinnedTrust(MemoryDeviceState())
            serve()
            val status = trust.refresh(e.instance.origin)
            assertTrue(check.second(status), "${check.first}: the device's refresh reads it as such, not $status")
        }
        e.instance.cards.clear()
        e.instance.cards.addAll(honestChain)

        // Control: on the honest chain the same step makes an acceptance.
        val account = heir.opened(e.instance.instanceId)
        try {
            assertNotNull(Seam.makeAcceptance(crypto, account, e.instance.pinnedTrust(MemoryDeviceState()), e.instance.origin) { e.instance.now })
        } finally {
            account.wipe()
        }
    }
}
