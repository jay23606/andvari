package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.devicelink.HybridLinkAddendumSeam as A
import io.silencelen.andvari.core.client.devicelink.HybridLinkTestSeam as S

/**
 * A device link in flight across the update (spec 03 sections 16.4 and 16.5): the server stored the claim before its own
 * update, so the row's nKem is empty (NULL), and the existing device that reads it already has the hybrid seal. Such a
 * claim comes from a new device older than this change, or from a current one whose claim reached a server not yet
 * updated (which kept the rest of the claim, its MAC over nKem included). Either way:
 *
 * - the existing device ends the link with the stop whose words tell the person to start a new link
 *   ([A.CLAIM_FROM_BEFORE_THE_UPDATE]), never `unreachable` (a network fault it is not) and never `bad_claim` or `bad_mac`
 *   (tampering it is not), whether the served claim leaves the member out or names it null;
 * - no nonce is posted, no approval is sent, nothing is encapsulated and nothing is sealed to nPub alone; the new device
 *   gets no outer and keeps nothing.
 *
 * Controls in the same rig: a claim whose nKem is there but is no sound key stays `bad_claim`, with nothing posted; a claim
 * with a good nKem goes on to the approval, sealed to exactly that key.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridLinkInFlightTest {

    /** [c] with its nKem member left out, or set to JSON null when [asNull]. */
    private fun withoutKem(c: JsonObject, asNull: Boolean): JsonObject =
        JsonObject(c.toMutableMap().also { if (asNull) it[S.CLAIM_KEM_FIELD] = JsonNull else it.remove(S.CLAIM_KEM_FIELD) })

    private class Shape(val what: String, val asNull: Boolean, val macOfAnOlderBuild: Boolean)

    private val shapes = listOf(
        Shape("no nKem member, the MAC as a build before the change makes it", asNull = false, macOfAnOlderBuild = true),
        Shape("nKem null, the MAC as a build before the change makes it", asNull = true, macOfAnOlderBuild = true),
        Shape("no nKem member, the MAC the current new device made over its nKem", asNull = false, macOfAnOlderBuild = false),
        Shape("nKem null, the MAC the current new device made over its nKem", asNull = true, macOfAnOlderBuild = false),
    )

    private fun assertNothingPostedOrSealed(v: LinkWorld, what: String) {
        assertEquals(0, v.calls(WireRoute.DEVICE_LINK_NONCE), "$what: no nonce posted")
        assertEquals(0, v.calls(WireRoute.DEVICE_LINK_APPROVE), "$what: no approval sent")
        assertEquals(0, v.eSpy.engineEncaps, "$what: nothing encapsulated")
        assertEquals(0, v.eSpy.sealTos, "$what: nothing sealed to nPub alone")
        assertTrue(v.encapsulatedTo.isEmpty(), "$what: no key encapsulated to")
        // The link may be cancelled (its row gone) or left to run out; either way no row holds an approval.
        assertTrue(v.server.rows.values.all { it.approve == null }, "$what: the server holds no approval, so the new device gets no outer")
    }

    @Test
    fun theStartAgainStopIsNoneOfTheStopsThatSayOtherwise() {
        val stop = A.CLAIM_FROM_BEFORE_THE_UPDATE
        for (other in listOf(
            DeviceLinkStop.UNREACHABLE, DeviceLinkStop.BAD_CLAIM, DeviceLinkStop.BAD_MAC, DeviceLinkStop.CLAIM_CHANGED,
            DeviceLinkStop.CANCELLED, DeviceLinkStop.STALE, DeviceLinkStop.TOO_MANY, DeviceLinkStop.EXPIRED,
        )) {
            assertNotEquals(other, stop, "the end for a claim made before the update is not ${other.code}")
        }
    }

    @Test
    fun aClaimStoredBeforeTheUpdate_endsWithTheStartAgainStop_andNothingIsPostedApprovedOrSealed() = runBlocking<Unit> {
        for (shape in shapes) {
            val v = LinkWorld().setUp()
            val n = v.n()
            val (shown, _) = v.start(n)
            // The positive signal: the claim N posted carries its nKem, so the missing key below is the case's own.
            assertEquals(Bytes.toB64(v.nKeys.nKem), JsonEdit.text(v.storedClaim(), S.CLAIM_KEM_FIELD), "${shape.what}: the posted claim carries nKem")
            val keys = v.keysOf(shown)
            v.eHooks.view = { view ->
                JsonEdit.claim(view) { c ->
                    val bare = withoutKem(c, shape.asNull)
                    if (!shape.macOfAnOlderBuild) bare
                    else JsonEdit.put(bare, "mac", v.byHand.oldClaimMac(keys, JsonEdit.text(c, "nPub")!!, JsonEdit.text(c, "name")!!, JsonEdit.text(c, "platform")!!, JsonEdit.text(c, "commitN")!!))
                }
            }
            v.eSpy.reset()
            val step = v.e.advance(shown)
            assertEquals(A.CLAIM_FROM_BEFORE_THE_UPDATE.code, step.stopCode(), shape.what)
            assertNothingPostedOrSealed(v, shape.what)
            // Handed back again, the ended link posts nothing either.
            v.e.advance(shown)
            assertNothingPostedOrSealed(v, "${shape.what}, handed back")
            v.assertNothingTakenOnN()
        }
    }

    @Test
    fun aClaimWhoseNKemIsThereButNoSoundKey_staysBadClaim_control() = runBlocking<Unit> {
        val cases: List<Pair<String, (ByteArray) -> ByteArray>> = listOf(
            "1,183 bytes, under a MAC over their hash" to { k: ByteArray -> k.copyOf(1_183) },
            "a key FIPS 203 refuses, under a MAC over its hash" to { k: ByteArray -> LinkBytes.withFirstCoefficient(k, 3_329) },
        )
        for ((what, make) in cases) {
            val v = LinkWorld().setUp()
            val n = v.n()
            val (shown, _) = v.start(n)
            val keys = v.keysOf(shown)
            val bad = make(v.nKeys.nKem)
            v.eHooks.view = { view ->
                JsonEdit.claim(view) { c ->
                    val mac = v.byHand.claimMac(keys, JsonEdit.text(c, "nPub")!!, bad, JsonEdit.text(c, "name")!!, JsonEdit.text(c, "platform")!!, JsonEdit.text(c, "commitN")!!)
                    JsonEdit.put(JsonEdit.put(c, S.CLAIM_KEM_FIELD, Bytes.toB64(bad)), "mac", mac)
                }
            }
            v.eSpy.reset()
            assertEquals("bad_claim", v.e.advance(shown).stopCode(), what)
            assertNothingPostedOrSealed(v, what)
        }
    }

    @Test
    fun aClaimWithAGoodNKem_goesOnToTheApproval_control() = runBlocking<Unit> {
        val v = LinkWorld().setUp()
        val n = v.n()
        val (_, _, next) = v.approve(n)
        assertIs<NewStep.PasswordNeeded>(next, "the new device reaches the password screen")
        assertEquals(1, v.calls(WireRoute.DEVICE_LINK_NONCE), "one nonce posted")
        assertEquals(1, v.calls(WireRoute.DEVICE_LINK_APPROVE), "one approval sent")
        assertContentEquals(v.nKeys.nKem, v.encapsulatedTo.single(), "sealed to exactly the claimed key")
    }
}
