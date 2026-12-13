package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import io.silencelen.andvari.core.client.account.OperatorAcceptClientSeam as Seam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The operator's hand-over call with the incoming account's acceptance (spec 03 section 17.2: `accept` is required on a
 * handover; spec 01 section 5.8):
 *
 * 1. The call sends the acceptance with the handover card, byte for byte as it was handed in, under `accept`.
 * 2. Before anything is sent, the call refuses an acceptance that does not name the card it is about to sign: another
 *    target (`operator`), another key (`operatorSignKey`), another position (`instanceId`, `seq`, `prev`, including an
 *    acceptance made before the newest card), or bytes that are no acceptance. No card and no rotation is uploaded and
 *    the chain is unchanged; then the honest acceptance is taken.
 * 3. End to end: the acceptance the step made on the incoming account's device is the one the hand-over sends.
 *
 * Control: a rename sends no acceptance (the key is absent or null), as today.
 *
 * Change an assertion only with a written security review.
 */
class OperatorAcceptHandOverTest {
    private val crypto = createCryptoProvider()

    private fun acceptOf(
        heir: AcceptPerson, instanceId: String, seq: Long, prev: String, now: Long,
        operator: String = heir.userId, key: String = heir.signKeyB64,
    ): ByteArray = AcceptRig.frame(crypto, heir.signing, AcceptRig.statement(instanceId, seq, prev, operator, key, now, now + AcceptRig.DAY_MS).render())

    /** The `accept` of the one card upload's body, or null when the body carries none (absent or null). */
    private fun sentAccept(body: String): String? =
        WireJson.json.parseToJsonElement(body).jsonObject[Seam.ACCEPT_FIELD]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    @Test fun theHandOverSendsTheAcceptanceWithTheCard() = runBlocking<Unit> {
        val e = AcceptRig.operator(crypto)
        val heir = AcceptPerson(crypto, AcceptRig.HEIR)
        e.server.members[heir.userId] = heir.identityPubB64 to true
        val pin = e.trust.pinFor(e.instance.origin)!!
        val accept = acceptOf(heir, pin.instanceId, pin.seq + 1, pin.hash, e.instance.now)

        val r = Seam.handOver(e.cards, heir.userId, heir.signKeyB64, heir.identityPubB64, accept, e.pw())
        assertIs<CardChangeResult.Changed>(r, "the handover with its acceptance")
        assertEquals(1, e.spy.cardPuts.size, "one card upload")
        val body = e.spy.cardPuts.single()
        assertEquals(Bytes.toB64(accept), sentAccept(body), "the acceptance is sent with the card, byte for byte")
        assertEquals(Bytes.toB64(e.instance.cards.last()), WireJson.json.parseToJsonElement(body).jsonObject["card"]!!.jsonPrimitive.content, "the card beside it is the stored one")
        val newest = AcceptRig.newest(crypto, e)
        assertEquals(heir.userId, newest.operator, "the card sent names the incoming account")
        assertEquals(heir.signKeyB64, newest.operatorSignKey, "and its key")
        assertEquals(pin.seq + 1, newest.seq)
    }

    @Test fun theHandOverRefusesHereAnAcceptanceThatDoesNotNameTheCardItWouldSign() = runBlocking<Unit> {
        val e = AcceptRig.operator(crypto)
        val heir = AcceptPerson(crypto, AcceptRig.HEIR)
        val other = AcceptPerson(crypto, AcceptRig.OTHER)
        e.server.members[heir.userId] = heir.identityPubB64 to true
        e.server.members[other.userId] = other.identityPubB64 to true
        // An acceptance of position 1, made before the operator's rename takes that position.
        val firstPin = e.trust.pinFor(e.instance.origin)!!
        val now = e.instance.now
        val stale = acceptOf(heir, firstPin.instanceId, firstPin.seq + 1, firstPin.hash, now)
        assertIs<CardChangeResult.Changed>(e.cards.rename("Second name", e.pw()))
        val pin = e.trust.pinFor(e.instance.origin)!!
        assertEquals(1L, pin.seq)
        val good = AcceptRig.statement(pin.instanceId, pin.seq + 1, pin.hash, heir.userId, heir.signKeyB64, now, now + AcceptRig.DAY_MS)
        fun signed(st: AcceptStatement, by: AcceptPerson = heir) = AcceptRig.frame(crypto, by.signing, st.render())

        class Row(val what: String, val accept: ByteArray, val to: AcceptPerson = heir, val toKey: String = heir.signKeyB64)
        val rows = listOf(
            Row("another account as operator", signed(good.with("operator", AcceptRig.q(other.userId)))),
            Row("another key as operatorSignKey", signed(good.with("operatorSignKey", AcceptRig.q(other.signKeyB64)))),
            Row("another instanceId", signed(good.with("instanceId", AcceptRig.q(AcceptRig.ANOTHER_INSTANCE)))),
            Row("seq one above the card's", signed(good.with("seq", (pin.seq + 2).toString()))),
            Row("seq of the newest card", signed(good.with("seq", pin.seq.toString()))),
            Row("prev of the card before the newest", signed(good.with("prev", AcceptRig.q(firstPin.hash)))),
            Row("prev of zeros", signed(good.with("prev", AcceptRig.q(TrustGrammar.ZERO_HASH)))),
            Row("an acceptance made before the newest card", stale),
            Row("bytes that are no acceptance", crypto.randomBytes(16)),
            // The acceptance is the heir's honest one; the card would name someone or something else.
            Row("the card would name another account", signed(good), to = other, toKey = other.signKeyB64),
            Row("the card would name another key for the same account", signed(good), toKey = other.signKeyB64),
        )
        val chain = ArrayList(e.instance.cards)
        for (row in rows) {
            e.spy.cardPuts.clear()
            e.spy.rotationPuts.clear()
            val r = Seam.handOver(e.cards, row.to.userId, row.toKey, null, row.accept, e.pw())
            assertTrue(Seam.refusedAcceptHere(r), "${row.what}: refused on this device, not $r")
            assertEquals(emptyList(), e.spy.cardPuts, "${row.what}: no card is sent")
            assertEquals(emptyList(), e.spy.rotationPuts, "${row.what}: no rotation is sent")
            assertEquals(chain.map { Bytes.toB64(it) }, e.instance.cards.map { Bytes.toB64(it) }, "${row.what}: the chain is unchanged")
        }
        // Control: every refusal above was the input's; the heir's honest acceptance of the next card is taken.
        val honest = signed(good)
        assertIs<CardChangeResult.Changed>(Seam.handOver(e.cards, heir.userId, heir.signKeyB64, heir.identityPubB64, honest, e.pw()))
        assertEquals(Bytes.toB64(honest), sentAccept(e.spy.cardPuts.single()))
        assertEquals(heir.userId, AcceptRig.newest(crypto, e).operator)
    }

    @Test fun theAcceptanceTheStepMadeOnTheIncomingDeviceIsTheOneTheHandOverSends() = runBlocking<Unit> {
        val e = AcceptRig.operator(crypto)
        val heir = AcceptPerson(crypto, AcceptRig.HEIR)
        e.server.members[heir.userId] = heir.identityPubB64 to true
        val account = heir.opened(e.instance.instanceId)
        val accept = try {
            assertNotNull(Seam.makeAcceptance(crypto, account, e.instance.pinnedTrust(MemoryDeviceState()), e.instance.origin) { e.instance.now })
        } finally {
            account.wipe()
        }
        // Passed on as text, as the incoming account would pass it to the operator.
        val passedOn = Bytes.fromB64(Bytes.toB64(accept))
        assertIs<CardChangeResult.Changed>(Seam.handOver(e.cards, heir.userId, heir.signKeyB64, heir.identityPubB64, passedOn, e.pw()))
        assertEquals(Bytes.toB64(accept), sentAccept(e.spy.cardPuts.single()), "the step's acceptance is sent byte for byte")
        val newest = AcceptRig.newest(crypto, e)
        assertEquals(heir.userId, newest.operator)
        assertEquals(SignedFrame.hash(crypto, e.instance.cards.last()), e.trust.pinFor(e.instance.origin)!!.hash, "the operator's pin follows the handover")
    }

    @Test fun aRenameSendsNoAcceptance_control() = runBlocking<Unit> {
        val e = AcceptRig.operator(crypto)
        assertIs<CardChangeResult.Changed>(e.cards.rename("Second name", e.pw()))
        assertEquals(1, e.spy.cardPuts.size)
        assertEquals(null, sentAccept(e.spy.cardPuts.single()), "a rename carries no acceptance")
    }
}
