package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.link.ContactCurrency
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.HybridPurpose
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.DeviceLink
import io.silencelen.andvari.core.trust.DeviceLinkBundle
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A device link that a server (or anyone between the devices) damages, misdirects or replays never opens and leaves nothing
 * behind on either device (spec 03 sections 16.6 and 16.9):
 *
 * - a served `outer` under another purpose, with a changed byte, cut short, sealed to an earlier link's keys or replayed with
 *   an earlier link's approveMac: the new device stops before any password prompt, sends no prelogin and no pickup, keeps no
 *   session, and its device state is exactly as it was before the link; the existing device's state is unchanged;
 * - a served `inner` from an earlier link of the same account, or one sealed under another account's key: `bundle_unopenable`
 *   after the pickup; the session is ended at once, no session reaches the keeper, no device id is remembered, no contact is
 *   made current and no checkpoint is kept.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridLinkNoPartialStateTest {

    /** The poll answer with its outer and approveMac replaced. */
    private fun serve(outer: ByteArray, approveMac: String): (JsonObject) -> JsonObject = { p ->
        if (JsonEdit.text(p, "outer") == null) p else JsonEdit.put(JsonEdit.put(p, "outer", Bytes.toB64(outer)), "approveMac", approveMac)
    }

    private suspend fun refusedOuter(what: String, expect: String, make: (LinkWorld, io.silencelen.andvari.core.trust.DeviceLinkKeys) -> Pair<ByteArray, String>) {
        val w = LinkWorld().setUp()
        val eBefore = w.snapshot(w.eState)
        val nBefore = w.snapshot(w.nState)
        val n = w.n()
        val d = w.toDigits(n)
        val keys = w.keysOf(d.shown)
        val (outer, mac) = make(w, keys)
        w.nHooks.poll = serve(outer, mac)
        val ok = assertIs<ExistingStep.Approvable>(w.e.typeDigits(d.type, d.code.code))
        assertIs<ExistingStep.Approved>(w.e.approve(ok))
        assertEquals(expect, n.advance(d.code).stopCode(), what)
        assertEquals(0, w.calls(WireRoute.PRELOGIN), "$what: no prelogin")
        assertEquals(0, w.calls(WireRoute.DEVICE_LINK_PICKUP), "$what: no pickup")
        w.assertNothingTakenOnN()
        assertEquals(nBefore, w.snapshot(w.nState), "$what: the new device's state is as it was before the link")
        assertEquals(eBefore, w.snapshot(w.eState), "$what: the existing device's state is as it was before the link")
    }

    @Test
    fun aRefusedOuterLeavesNothingOnEitherDevice() = runBlocking<Unit> {
        refusedOuter("an outer under another purpose", "outer_unopenable") { w, keys ->
            val k = w.nKeys
            val blob = HybridSeal.seal(w.base, HybridPurpose.GRANT, k.nPub, k.nKem, w.base.sha256(k.nKem), w.genuineOuterPlaintext())
            blob to w.byHand.approveMac(keys, blob)
        }
        refusedOuter("an outer with a changed byte", "outer_unopenable") { w, keys ->
            val k = w.nKeys
            val blob = LinkBytes.flipBit(HybridSeal.seal(w.base, HybridPurpose.DEVICE_LINK_OUTER, k.nPub, k.nKem, w.base.sha256(k.nKem), w.genuineOuterPlaintext()), 600)
            blob to w.byHand.approveMac(keys, blob)
        }
        refusedOuter("an outer cut short", "outer_unopenable") { w, keys ->
            val k = w.nKeys
            val whole = HybridSeal.seal(w.base, HybridPurpose.DEVICE_LINK_OUTER, k.nPub, k.nKem, w.base.sha256(k.nKem), w.genuineOuterPlaintext())
            val blob = whole.copyOf(LinkBytes.OVERHEAD - 1)
            blob to w.byHand.approveMac(keys, blob)
        }
        refusedOuter("an earlier link's outer under this link's MAC", "outer_unopenable") { w, keys ->
            val earlier = NewDeviceKeys(w.base, 90)
            val blob = HybridSeal.seal(w.base, HybridPurpose.DEVICE_LINK_OUTER, earlier.nPub, earlier.nKem, w.base.sha256(earlier.nKem), w.genuineOuterPlaintext())
            blob to w.byHand.approveMac(keys, blob)
        }
        refusedOuter("an earlier link's outer with that link's MAC", "bad_mac") { w, _ ->
            val earlierKeys = DeviceLink.deriveKeys(w.base, ByteArray(32) { (it + 101).toByte() })
            val earlier = NewDeviceKeys(w.base, 90)
            val blob = HybridSeal.seal(w.base, HybridPurpose.DEVICE_LINK_OUTER, earlier.nPub, earlier.nKem, w.base.sha256(earlier.nKem), w.genuineOuterPlaintext())
            blob to w.byHand.approveMac(earlierKeys, blob)
        }
    }

    @Test
    fun theGenuineOuterGoesOn_inTheSameRig_control() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val (_, _, next) = w.approve(n)
        assertIs<NewStep.PasswordNeeded>(next, "the honest link reaches the password prompt")
        assertIs<NewStep.Linked>(n.pickup(next, LinkText.password.toCharArray()))
        assertEquals(1, w.nSink.sessions.size)
    }

    private suspend fun refusedInner(what: String, swap: suspend (LinkWorld, String, DeviceLinkBundle) -> String) {
        val w = LinkWorld().setUp()
        val n = w.n()
        val (d, keys, next) = w.approve(n)
        val need = assertIs<NewStep.PasswordNeeded>(next, "$what: the outer is genuine")
        val inner = Bytes.fromB64Canonical(w.row().approve!!.inner)!!
        val bundle = assertIs<Checked.Ok<DeviceLinkBundle>>(w.acct.uvk.use { DeviceLink.openBundle(w.base, it, keys.linkId, inner) }).value
        assertTrue(bundle.contacts.any { it.userId == w.bob }, "$what: the genuine bundle would have made Bob current")
        w.server.swapInner = swap(w, keys.linkId, bundle)
        assertEquals("bundle_unopenable", n.pickup(need, LinkText.password.toCharArray()).stopCode(), what)
        assertEquals(1, w.discarded.size, "$what: the session the pickup opened is ended at once")
        w.assertNothingTakenOnN()
        assertNull(ContactCurrency(w.nState, w.base, w.instance.origin, w.acct.userId).anchor(w.bob, w.bobKey), "$what: no contact made current")
        for (v in bundle.vaults) {
            assertNull(BundleCheckpoints(w.nState).get(w.instance.origin, w.acct.userId, v.vaultId), "$what: no checkpoint kept for ${v.vaultId}")
        }
        assertEquals(1, w.calls(WireRoute.DEVICE_LINK_PICKUP), "$what: the one pickup ${d.shown.origin} answered")
    }

    @Test
    fun aSwappedInnerFromAnEarlierLinkOrAnotherAccount_isBundleUnopenable_andNothingIsKept() = runBlocking<Unit> {
        refusedInner("an inner of an earlier link of the same account") { w, _, bundle ->
            val earlierLinkId = DeviceLink.deriveKeys(w.base, ByteArray(32) { (it + 101).toByte() }).linkId
            Bytes.toB64(w.acct.uvk.use { DeviceLink.sealBundle(w.base, it, earlierLinkId, bundle) })
        }
        refusedInner("an inner sealed under another account's key") { w, linkId, bundle ->
            val otherUvk = ByteArray(32) { (it * 7 + 3).toByte() }
            Bytes.toB64(DeviceLink.sealBundle(w.base, otherUvk, linkId, bundle))
        }
    }
}
