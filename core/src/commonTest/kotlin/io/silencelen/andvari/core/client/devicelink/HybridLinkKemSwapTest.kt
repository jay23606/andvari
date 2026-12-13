package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.HybridPurpose
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import io.silencelen.andvari.core.client.devicelink.HybridLinkTestSeam as S

/**
 * A malicious server cannot put its own ML-KEM key where the new device's belongs, nor swap the approval, without the link
 * failing closed (spec 01 section 6.8, the device-link anchor; spec 03 sections 16.1, 16.3 and 16.6):
 *
 * - a claim whose nKem the server swapped is `bad_mac` on the existing device, which then cancels the link with nothing
 *   encapsulated and no nonce or approval sent;
 * - a swap after the existing device fixed the claim is `claim_changed`, before anything is sealed;
 * - even a party that holds the link secret (and so can make the claim's MAC over its own key) is caught by the typed digits:
 *   the comparison code covers nKem, so the new device's digits do not match the code the existing device computed, and the
 *   link ends with nothing sealed; swapping both keys stops the new device before it shows any digits. The same party
 *   re-making the MAC over the TRUE key reaches the approval (control);
 * - an outer the server made itself, sealed to the keys it saw in the claim, with the genuine approveMac, is `bad_mac` on the
 *   new device before any password prompt.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridLinkKemSwapTest {
    private fun swapKem(kem: String): (JsonObject) -> JsonObject = { view -> JsonEdit.claim(view) { JsonEdit.put(it, S.CLAIM_KEM_FIELD, kem) } }

    @Test
    fun aClaimWhoseMlKemKeyTheServerSwapped_failsTheMac_andNothingIsSealed() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val attacker = NewDeviceKeys(w.base, 66)
        val (shown, claimed) = w.start(n)
        // Read the positive signal first: the new device put its own key in the claim.
        assertEquals(Bytes.toB64(w.nKeys.nKem), JsonEdit.text(w.storedClaim(), S.CLAIM_KEM_FIELD))
        w.eHooks.view = swapKem(Bytes.toB64(attacker.nKem))
        w.eSpy.reset()
        assertEquals("bad_mac", w.e.advance(shown).stopCode())
        assertEquals(0, w.eSpy.engineEncaps, "nothing encapsulated")
        assertEquals(0, w.eSpy.sealTos, "no X25519-only seal")
        assertEquals(0, w.calls(WireRoute.DEVICE_LINK_NONCE), "no nonce sent")
        assertEquals(0, w.calls(WireRoute.DEVICE_LINK_APPROVE), "no approval sent")
        assertEquals(1, w.calls(WireRoute.DEVICE_LINK_CANCEL), "the link is cancelled")
        // The new device finds the link gone and ends with nothing taken.
        assertIs<NewStep.Stopped>(n.advance(claimed))
        w.assertNothingTakenOnN()
    }

    @Test
    fun aKeySwappedAfterTheClaimWasFixed_endsTheLinkAsClaimChanged() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val d = w.toDigits(n)
        val ok = assertIs<ExistingStep.Approvable>(w.e.typeDigits(d.type, d.code.code))
        w.eHooks.view = swapKem(Bytes.toB64(NewDeviceKeys(w.base, 66).nKem))
        w.eSpy.reset()
        assertEquals("claim_changed", w.e.approve(ok).stopCode())
        assertEquals(0, w.eSpy.engineEncaps, "nothing encapsulated")
        assertEquals(0, w.calls(WireRoute.DEVICE_LINK_APPROVE), "no approval sent")
    }

    /** E's view with the claim's keys replaced by [nPub]/[nKem] and a MAC re-made over them by a holder of the link secret. */
    private fun remade(w: LinkWorld, nPub: ByteArray?, nKem: ByteArray, keys: io.silencelen.andvari.core.trust.DeviceLinkKeys): (JsonObject) -> JsonObject = { view ->
        JsonEdit.claim(view) { c ->
            val pub = nPub?.let { Bytes.toB64(it) } ?: JsonEdit.text(c, "nPub")!!
            val mac = w.byHand.claimMac(keys, pub, nKem, JsonEdit.text(c, "name")!!, JsonEdit.text(c, "platform")!!, JsonEdit.text(c, "commitN")!!)
            JsonEdit.put(JsonEdit.put(JsonEdit.put(c, "nPub", pub), S.CLAIM_KEM_FIELD, Bytes.toB64(nKem)), "mac", mac)
        }
    }

    private suspend fun withTheSecret(nPub: (NewDeviceKeys) -> ByteArray?, nKem: (LinkWorld, NewDeviceKeys) -> ByteArray): Pair<LinkWorld, ExistingStep> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val attacker = NewDeviceKeys(w.base, 66)
        val shown = assertIs<ExistingStep.Shown>(w.e.create())
        val keys = w.keysOf(shown)
        w.eHooks.view = remade(w, nPub(attacker), nKem(w, attacker), keys)
        val claimed = assertIs<NewStep.Claimed>(n.start(shown.url, io.silencelen.andvari.core.client.pin.GateEntry.LINK_DEVICE_SCREEN))
        val fixed = assertIs<ExistingStep.ClaimFixed>(w.e.advance(shown), "the MAC was re-made with the link secret, so it verifies")
        val code = assertIs<NewStep.ShowCode>(n.advance(claimed))
        val type = assertIs<ExistingStep.TypeDigits>(w.e.advance(fixed))
        w.eSpy.reset()
        return w to w.e.typeDigits(type, code.code)
    }

    @Test
    fun aHolderOfTheLinkSecretWhoSwapsTheKey_isCaughtByTheTypedDigits_andNothingIsSealed() = runBlocking<Unit> {
        // The new device's digits, computed by hand over the attacker's key, differ from its own (else the case proves nothing).
        val probe = LinkWorld()
        val attacker = NewDeviceKeys(probe.base, 66)
        val nonce = ByteArray(32) { 9 }
        assertNotEquals(
            probe.byHand.code("A".repeat(22), probe.nKeys.nPub, probe.nKeys.nKem, nonce, nonce),
            probe.byHand.code("A".repeat(22), probe.nKeys.nPub, attacker.nKem, nonce, nonce),
            "the code covers nKem",
        )

        val (w, step) = withTheSecret({ null }, { _, a -> a.nKem })
        assertEquals("code_mismatch", step.stopCode(), "the ML-KEM key alone swapped: the typed digits do not match")
        assertEquals(0, w.eSpy.engineEncaps, "the ML-KEM key alone: nothing encapsulated")
        assertEquals(0, w.eSpy.sealTos, "the ML-KEM key alone: no X25519-only seal")
        assertEquals(0, w.calls(WireRoute.DEVICE_LINK_APPROVE), "the ML-KEM key alone: no approval sent")

        // Both keys swapped: the existing device's pickup proof is then made over the swapped nPub, so the new device's own
        // poll is refused and it stops before any digits are shown. Nothing is linked: no digits to type, nothing sealed.
        val b = LinkWorld().setUp()
        val bn = b.n()
        val other = NewDeviceKeys(b.base, 66)
        val bShown = assertIs<ExistingStep.Shown>(b.e.create())
        b.eHooks.view = remade(b, other.nPub, other.nKem, b.keysOf(bShown))
        val bClaimed = assertIs<NewStep.Claimed>(bn.start(bShown.url, io.silencelen.andvari.core.client.pin.GateEntry.LINK_DEVICE_SCREEN))
        val bFixed = assertIs<ExistingStep.ClaimFixed>(b.e.advance(bShown), "both keys: the re-made MAC verifies")
        b.eSpy.reset()
        assertIs<NewStep.Stopped>(bn.advance(bClaimed), "both keys swapped: the new device stops before showing any digits")
        b.assertNothingTakenOnN()
        b.e.advance(bFixed)
        assertEquals(0, b.eSpy.engineEncaps, "both keys: nothing encapsulated")
        assertEquals(0, b.eSpy.sealTos, "both keys: no X25519-only seal")
        assertEquals(0, b.calls(WireRoute.DEVICE_LINK_APPROVE), "both keys: no approval sent")
        // Control: the same re-made MAC over the new device's TRUE keys reaches the approval.
        val (v, ok) = withTheSecret({ null }, { world, _ -> world.nKeys.nKem })
        assertIs<ExistingStep.Approvable>(ok, "the by-hand MAC is the spec's, so the refusal above is the key's")
        assertEquals(0, v.eSpy.engineEncaps)
    }

    @Test
    fun anOuterTheServerMadeItself_isBadMac_beforeAnyPasswordPrompt() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val d = w.toDigits(n)
        // The server saw nPub and nKem in the claim: it seals an outer naming an address of its choosing, keeps the genuine MAC.
        val k = w.nKeys
        val forged = HybridSeal.seal(w.base, HybridPurpose.DEVICE_LINK_OUTER, k.nPub, k.nKem, w.base.sha256(k.nKem),
            """{"v":2,"origin":"${w.acct.origin}","userId":"${w.acct.userId}","email":"mallory@example.com"}""".encodeToByteArray())
        w.nHooks.poll = { p -> if (JsonEdit.text(p, "outer") == null) p else JsonEdit.put(p, "outer", Bytes.toB64(forged)) }
        val ok = assertIs<ExistingStep.Approvable>(w.e.typeDigits(d.type, d.code.code))
        assertIs<ExistingStep.Approved>(w.e.approve(ok))
        w.nSpy.reset()
        assertEquals("bad_mac", n.advance(d.code).stopCode())
        assertEquals(0, w.nSpy.engineDecaps, "nothing was opened")
        assertEquals(0, w.calls(WireRoute.PRELOGIN), "no prelogin")
        w.assertNothingTakenOnN()
    }
}
