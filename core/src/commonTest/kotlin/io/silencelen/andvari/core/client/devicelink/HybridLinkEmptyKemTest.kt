package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.devicelink.HybridLinkTestSeam as S

/**
 * A served claim whose nKem is there but empty ("") is present and malformed: the existing device ends the link with
 * `bad_claim`, never `claim_before_update` (only an absent or null nKem is a claim stored before the server's update).
 * The link is cancelled; no nonce is posted, no approval is sent and nothing is sealed.
 */
class HybridLinkEmptyKemTest {

    @Test
    fun anEmptyServedNKem_endsBadClaim_cancelsTheLink_andNothingIsPostedApprovedOrSealed() = runBlocking<Unit> {
        val v = LinkWorld().setUp()
        val n = v.n()
        val (shown, _) = v.start(n)
        val keys = v.keysOf(shown)
        // An honest MAC over the empty key's hash, so the claim's grammar is what refuses it.
        v.eHooks.view = { view ->
            JsonEdit.claim(view) { c ->
                val mac = v.byHand.claimMac(keys, JsonEdit.text(c, "nPub")!!, ByteArray(0), JsonEdit.text(c, "name")!!, JsonEdit.text(c, "platform")!!, JsonEdit.text(c, "commitN")!!)
                JsonEdit.put(JsonEdit.put(c, S.CLAIM_KEM_FIELD, ""), "mac", mac)
            }
        }
        v.eSpy.reset()
        assertEquals("bad_claim", v.e.advance(shown).stopCode(), "an empty nKem is a malformed claim")
        assertEquals(1, v.calls(WireRoute.DEVICE_LINK_CANCEL), "the link is cancelled")
        assertEquals(0, v.calls(WireRoute.DEVICE_LINK_NONCE), "no nonce posted")
        assertEquals(0, v.calls(WireRoute.DEVICE_LINK_APPROVE), "no approval sent")
        assertEquals(0, v.eSpy.engineEncaps, "nothing encapsulated")
        assertEquals(0, v.eSpy.sealTos, "nothing sealed to nPub alone")
        assertTrue(v.encapsulatedTo.isEmpty(), "no key encapsulated to")
        assertTrue(v.server.rows.values.all { it.approve == null }, "the server holds no approval")
        v.assertNothingTakenOnN()
    }
}
