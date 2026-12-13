package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.HOpen
import io.silencelen.andvari.core.crypto.HVerdict
import io.silencelen.andvari.core.crypto.HybridSealTestSeam
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.DeviceLink
import io.silencelen.andvari.core.trust.DeviceLinkOuter
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.devicelink.HybridLinkTestSeam as S

/**
 * What a device link hands to the new device, and how it is sealed (spec 01 sections 6.7 and 6.8, spec 03 sections 16 and
 * 16.6):
 *
 * - `outer`, the one part sealed to the new device's keys, is a hybrid seal (id 0x02) under purpose `device-link-outer` to BOTH
 *   the new device's nPub and nKem: it opens only with both of the new device's keys, under no other purpose, and never as an
 *   X25519-only seal; its overhead is exactly 1,137 bytes and it fits the 2,851-character cap.
 * - The existing device encapsulates to nKem only after the claim's MAC verified, the reveal opened the commitment and the
 *   person typed the new device's digits; it encapsulates to exactly the key the new device claimed, and to nothing else.
 * - Nothing secret of the account crosses the link: the account key, the identity and signing keys, the account's ML-KEM key
 *   and the personal vault's key are in no part of the approval, sealed or opened (spec 03 section 16: "never the vault key").
 * - The sealer refuses an ML-KEM key the claim's MAC does not cover, a key FIPS 203 refuses and an nPub no seal may go to,
 *   before any encapsulation, and never falls back to X25519 alone.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridLinkSealTest {

    private val purposes = listOf("grant", "recovery-copy", "recovery-answer")

    @Test
    fun theOuterIsSealedAs02UnderTheDeviceLinkPurpose_toBothOfTheNewDevicesKeys() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val d = w.toDigits(n)
        // The claim carries the new device's ML-KEM key, as spec 03 section 16.4 names it.
        assertEquals(Bytes.toB64(w.nKeys.nKem), JsonEdit.text(w.storedClaim(), S.CLAIM_KEM_FIELD), "the claim carries nKem")
        w.eSpy.reset()
        w.encapsulatedTo.clear()
        val ok = assertIs<ExistingStep.Approvable>(w.e.typeDigits(d.type, d.code.code))
        assertIs<ExistingStep.Approved>(w.e.approve(ok))

        val outer = w.storedOuter()
        val plain = w.genuineOuterPlaintext()
        assertEquals(0x02, outer[0].toInt() and 0xff, "outer names the hybrid seal")
        assertEquals(plain.size + LinkBytes.OVERHEAD, outer.size, "exactly 1,137 bytes over the plaintext")
        assertTrue(Bytes.toB64(outer).length <= 2_851, "within the 2,851-character cap")
        assertEquals(0, w.eSpy.sealTos, "no X25519-only seal was made beside it or in its place")
        assertEquals(1, w.eSpy.engineEncaps, "one encapsulation")
        assertEquals(1, w.encapsulatedTo.size)
        assertContentEquals(w.nKeys.nKem, w.encapsulatedTo.single(), "to exactly the key the new device claimed")

        val k = w.nKeys
        val opened = HybridSealTestSeam.open(w.base, "device-link-outer", k.nSec, k.nPub, k.nDk, k.nKem, outer)
        assertContentEquals(plain, assertIs<HOpen.Opened>(opened).plaintext, "it opens with both of the new device's keys")
        val other = NewDeviceKeys(w.base, 77)
        for ((what, o) in listOf(
            "another ML-KEM pair" to HybridSealTestSeam.open(w.base, "device-link-outer", k.nSec, k.nPub, other.nDk, other.nKem, outer),
            "another X25519 pair" to HybridSealTestSeam.open(w.base, "device-link-outer", other.nSec, other.nPub, k.nDk, k.nKem, outer),
        )) {
            assertEquals(HVerdict.UNOPENABLE, assertIs<HOpen.Refused>(o, what).verdict, "with $what it does not open")
        }
        for (p in purposes) {
            val o = HybridSealTestSeam.open(w.base, p, k.nSec, k.nPub, k.nDk, k.nKem, outer)
            assertEquals(HVerdict.UNOPENABLE, assertIs<HOpen.Refused>(o, p).verdict, "under purpose $p it does not open")
        }
        assertTrue(w.base.runCatching { sealOpen(k.nPub, k.nSec, outer.copyOfRange(1, outer.size)) }.isFailure, "it is no bare X25519 seal")
    }

    @Test
    fun theExistingDeviceEncapsulatesNothingBeforeTheTypedDigitsMatch() = runBlocking<Unit> {
        // A wrong entry: the link ends, and nothing was ever encapsulated or approved.
        val w = LinkWorld().setUp()
        val n = w.n()
        w.eSpy.reset()
        val (shown, claimed) = w.start(n)
        val fixed = assertIs<ExistingStep.ClaimFixed>(w.e.advance(shown))
        assertEquals(0, w.eSpy.engineEncaps, "nothing when the claim is fixed")
        val code = assertIs<NewStep.ShowCode>(n.advance(claimed))
        val type = assertIs<ExistingStep.TypeDigits>(w.e.advance(fixed))
        assertEquals(0, w.eSpy.engineEncaps, "nothing after the reveal")
        val wrong = ((code.code.toInt() + 1) % 1_000_000).toString().padStart(6, '0')
        assertEquals("code_mismatch", w.e.typeDigits(type, wrong).stopCode())
        assertEquals(0, w.eSpy.engineEncaps, "nothing after a wrong entry")
        assertEquals(0, w.eSpy.sealTos)
        assertEquals(0, w.calls(WireRoute.DEVICE_LINK_APPROVE), "no approval was sent")

        // Control, in a world of its own: the right digits, and exactly one encapsulation, at the approval.
        val v = LinkWorld().setUp()
        val m = v.n()
        val d = v.toDigits(m)
        v.eSpy.reset()
        val ok = assertIs<ExistingStep.Approvable>(v.e.typeDigits(d.type, d.code.code))
        assertEquals(0, v.eSpy.engineEncaps, "typing the digits seals nothing yet")
        assertIs<ExistingStep.Approved>(v.e.approve(ok))
        assertEquals(1, v.eSpy.engineEncaps, "the approval seals once")
    }

    @Test
    fun nothingSecretOfTheAccountCrossesTheLink() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val (d, keys, next) = w.approve(n)
        assertIs<NewStep.PasswordNeeded>(next)
        val approval = w.row().approve!!
        val outer = Bytes.fromB64Canonical(approval.outer)!!
        val inner = Bytes.fromB64Canonical(approval.inner)!!
        val k = w.nKeys
        val outerPlain = assertIs<HOpen.Opened>(HybridSealTestSeam.open(w.base, "device-link-outer", k.nSec, k.nPub, k.nDk, k.nKem, outer)).plaintext
        // outer is exactly the four members, nothing more (spec 03 section 16.6).
        assertEquals(DeviceLinkOuter(w.acct.origin, w.acct.userId, w.acct.emailNorm), DeviceLink.decodeOuter(outerPlain))
        val claim = w.storedClaim().toString().encodeToByteArray()
        val publicParts = outer + inner + approval.approveMac.encodeToByteArray() + outerPlain + claim + d.code.code.encodeToByteArray()
        // Each check runs inside the key's own guarded use and hands back only a yes or no.
        val bundleCarries = w.acct.uvk.use { uvk ->
            val bundlePlain = Envelope.open(w.base, DeviceLink.bundleKey(w.base, uvk, keys.linkId), inner, Ad.deviceLinkBundle(keys.linkId))
            val hay = publicParts + bundlePlain
            listOf(LinkBytes.carries(hay, uvk), LinkBytes.carries(bundlePlain, uvk))
        }
        assertEquals(listOf(false, false), bundleCarries, "the account key is in no part of the link")
        val opened = w.acct.uvk.use { uvk -> Envelope.open(w.base, DeviceLink.bundleKey(w.base, uvk, keys.linkId), inner, Ad.deviceLinkBundle(keys.linkId)).size }
        assertTrue(opened > 0, "the bundle opened under the account key, so the checks above read it")
        val hay = publicParts
        assertFalse(w.acct.identity.use { LinkBytes.carries(hay, it.privateKey) }, "the identity secret key is in no part of the link")
        assertFalse(w.acct.signing.use { LinkBytes.carries(hay, it.privateKey) }, "the signing secret key is in no part of the link")
        assertFalse(w.eSession.account.kem.use { LinkBytes.carries(hay, it.privateKey) }, "the account's ML-KEM decapsulation key is in no part of the link")
        val vk = assertNotNull(w.eSession.account.personalVk, "the account has a personal vault in force")
        assertFalse(vk.use { LinkBytes.carries(hay, it) }, "the personal vault's key is in no part of the link")
    }

    @Test
    fun theSealerRefusesAKeyTheClaimsMacDoesNotCover_andNeverFallsBackToX25519Alone() {
        val w = LinkWorld()
        val k = w.nKeys
        val other = NewDeviceKeys(w.base, 77)
        val outer = DeviceLinkOuter("https://vault.example.org", LinkText.uuid('1'), LinkText.EMAIL)
        val anchor = w.base.sha256(k.nKem)
        val refusedEk = LinkBytes.withFirstCoefficient(k.nKem, 3_329)
        val shortEk = k.nKem.copyOf(1_183)
        val cases = listOf(
            Triple("another device's ML-KEM key under this device's hash", Triple(k.nPub, other.nKem, anchor), setOf(OuterSealRefusal.EK_NOT_ANCHORED)),
            Triple("this device's key under a hash one bit off", Triple(k.nPub, k.nKem, LinkBytes.flipBit(anchor, 0)), setOf(OuterSealRefusal.EK_NOT_ANCHORED)),
            Triple("a hash of 31 bytes", Triple(k.nPub, k.nKem, anchor.copyOf(31)), setOf(OuterSealRefusal.EK_NOT_ANCHORED)),
            Triple("a hash over the key's text", Triple(k.nPub, k.nKem, w.base.sha256(Bytes.toB64(k.nKem).encodeToByteArray())), setOf(OuterSealRefusal.EK_NOT_ANCHORED)),
            Triple("no key at all", Triple(k.nPub, ByteArray(0), w.base.sha256(ByteArray(0))), setOf(OuterSealRefusal.EK_INPUT, OuterSealRefusal.EK_NOT_ANCHORED)),
            Triple("a key FIPS 203 refuses, under its own hash", Triple(k.nPub, refusedEk, w.base.sha256(refusedEk)), setOf(OuterSealRefusal.EK_INPUT)),
            Triple("a key of 1,183 bytes, under its own hash", Triple(k.nPub, shortEk, w.base.sha256(shortEk)), setOf(OuterSealRefusal.EK_INPUT)),
            Triple("an nPub of small order", Triple(LinkBytes.SMALL_ORDER_POINT, k.nKem, anchor), setOf(OuterSealRefusal.RECIPIENT_KEY, OuterSealRefusal.BAD_VALUE)),
        )
        for ((what, inputs, kinds) in cases) {
            w.eSpy.reset()
            val r = S.sealOuter(w.eSpy, inputs.first, inputs.second, inputs.third, outer)
            val refused = assertIs<OuterSeal.Refused>(r, "$what: refused")
            assertTrue(refused.kind in kinds, "$what: refused as ${refused.kind} (${refused.refusalType}), one of $kinds")
            assertEquals(0, w.eSpy.engineEncaps, "$what: nothing encapsulated")
            assertEquals(0, w.eSpy.aeadEncrypts, "$what: nothing sealed")
            assertEquals(0, w.eSpy.sealTos, "$what: no X25519-only seal in its place")
        }
        // Control: this device's keys under the hash the MAC covers.
        w.eSpy.reset()
        val blob = assertIs<OuterSeal.Blob>(S.sealOuter(w.eSpy, k.nPub, k.nKem, anchor, outer)).blob
        assertEquals(0x02, blob[0].toInt() and 0xff)
        assertEquals(1, w.eSpy.engineEncaps)
        assertEquals(0, w.eSpy.sealTos)
        assertEquals(DeviceLink.encodeOuter(outer).toList(),
            assertIs<HOpen.Opened>(HybridSealTestSeam.open(w.base, "device-link-outer", k.nSec, k.nPub, k.nDk, k.nKem, blob)).plaintext.toList())
    }
}
