package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.DeviceLink
import io.silencelen.andvari.core.trust.DeviceLinkKeys
import io.silencelen.andvari.core.trust.DeviceLinkOuter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.devicelink.HybridLinkTestSeam as S

/**
 * Device links of the form before the hybrid seal, as an older build makes them, are refused and never downgraded
 * (spec 01 section 6.7, spec 03 sections 16.4 and 16.6):
 *
 * - an `outer` of the old form (0x01 || crypto_box_seal), even a working one, is `old_seal`: nothing is opened, no key of the
 *   new device is used, no password is asked for;
 * - any other id, a bare seal with no id and an empty outer are `needs_newer_andvari`, with no key used;
 * - a claim without nKem (one made before the update), or with a MAC in the form before nKem, never gets an outer at all: the existing
 *   device refuses it (a claim without nKem with its own stop, telling the person to start a new link; otherwise `bad_claim`) and seals
 *   nothing, to nPub alone least of all;
 * - an nKem outside its type (1,183 or 1,185 bytes, a key FIPS 203 refuses, padding, a spare bit, the key's hash, empty) is
 *   `bad_claim`, whatever MAC it carries.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridLinkOldFormTest {
    private val w = LinkWorld()
    private val crypto = w.nSpy
    private val k = w.nKeys
    private val origin = "https://vault.example.org"
    private val plain = DeviceLink.encodeOuter(DeviceLinkOuter(origin, LinkText.uuid('1'), LinkText.EMAIL))
    private val keys: DeviceLinkKeys = DeviceLink.deriveKeys(w.base, ByteArray(32) { (it + 1).toByte() })

    private fun verdict(blob: ByteArray): String =
        S.openOuter(crypto, keys, k.nPub, k.nSec, k.nKem, k.nDk, blob, w.byHand.approveMac(keys, blob), origin).code

    private fun assertNoKeyUsed(what: String) {
        assertEquals(0, crypto.sealOpens, "$what: nothing opened as a bare seal")
        assertEquals(0, crypto.engineDecaps, "$what: nothing decapsulated")
        assertEquals(0, crypto.aeadDecrypts, "$what: no AEAD tried")
        assertEquals(0, crypto.x25519Calls, "$what: the X25519 key was not used")
    }

    @Test
    fun anOuterOfTheOldForm_isOldSeal_andIsNeverOpened_evenAWorkingOne() {
        val box = w.base.sealTo(k.nPub, plain)
        // The positive signal: this old-form outer is a working one, a reader of the old form would take it.
        assertContentEquals(plain, w.base.sealOpen(k.nPub, k.nSec, box))
        crypto.reset()
        assertEquals(S.OLD_SEAL, verdict(byteArrayOf(1) + box))
        assertNoKeyUsed("a working old-form outer")
        crypto.reset()
        assertEquals(S.OLD_SEAL, verdict(byteArrayOf(1) + ByteArray(10)), "the id decides before any length check")
        assertNoKeyUsed("0x01 and ten bytes")
    }

    @Test
    fun anyOtherId_aBareSeal_andAnEmptyOuter_needANewerAndvari_withNoKeyUsed() {
        val hybrid = io.silencelen.andvari.core.crypto.HybridSeal.seal(w.base, io.silencelen.andvari.core.crypto.HybridPurpose.DEVICE_LINK_OUTER, k.nPub, k.nKem, w.base.sha256(k.nKem), plain)
        for (id in listOf(0x00, 0x03, 0x80, 0xff)) {
            crypto.reset()
            assertEquals("needs_newer_andvari", verdict(byteArrayOf(id.toByte()) + hybrid.copyOfRange(1, hybrid.size)), "id $id")
            assertNoKeyUsed("id $id")
        }
        var bare = w.base.sealTo(k.nPub, plain)
        while ((bare[0].toInt() and 0xff) == 1 || (bare[0].toInt() and 0xff) == 2) bare = w.base.sealTo(k.nPub, plain)
        crypto.reset()
        assertEquals("needs_newer_andvari", verdict(bare), "a bare seal is refused by its first byte, never opened as a bare seal")
        assertNoKeyUsed("a bare seal")
        crypto.reset()
        assertEquals("needs_newer_andvari", verdict(ByteArray(0)), "an empty outer")
        assertNoKeyUsed("an empty outer")
    }

    @Test
    fun anOldFormOuterServedToTheNewDevice_endsTheLinkBeforeThePassword() = runBlocking<Unit> {
        val v = LinkWorld().setUp()
        val nBefore = v.snapshot(v.nState)
        val n = v.n()
        val d = v.toDigits(n)
        val linkKeys = v.keysOf(d.shown)
        val old = byteArrayOf(1) + v.base.sealTo(v.nKeys.nPub, v.genuineOuterPlaintext())
        v.nHooks.poll = { p ->
            if (JsonEdit.text(p, "outer") == null) p
            else JsonEdit.put(JsonEdit.put(p, "outer", Bytes.toB64(old)), "approveMac", v.byHand.approveMac(linkKeys, old))
        }
        val ok = assertIs<ExistingStep.Approvable>(v.e.typeDigits(d.type, d.code.code))
        assertIs<ExistingStep.Approved>(v.e.approve(ok))
        v.nSpy.reset()
        assertEquals(S.OLD_SEAL, n.advance(d.code).stopCode())
        assertEquals(0, v.nSpy.sealOpens, "never opened")
        assertEquals(0, v.nSpy.engineDecaps)
        assertEquals(0, v.calls(WireRoute.PRELOGIN), "no password asked for")
        v.assertNothingTakenOnN()
        assertEquals(nBefore, v.snapshot(v.nState))
    }

    private suspend fun refusedClaim(what: String, edit: (LinkWorld, DeviceLinkKeys) -> (JsonObject) -> JsonObject, codes: Set<String>) {
        val v = LinkWorld().setUp()
        val n = v.n()
        val (shown, _) = v.start(n)
        v.eHooks.view = edit(v, v.keysOf(shown))
        v.eSpy.reset()
        val stop = v.e.advance(shown).stopCode()
        assertTrue(stop in codes, "$what: the existing device stops ($stop), one of $codes")
        assertEquals(0, v.eSpy.engineEncaps, "$what: nothing encapsulated")
        assertEquals(0, v.eSpy.sealTos, "$what: nothing sealed to nPub alone")
        assertEquals(0, v.calls(WireRoute.DEVICE_LINK_NONCE), "$what: no nonce sent")
        assertEquals(0, v.calls(WireRoute.DEVICE_LINK_APPROVE), "$what: no approval sent")
    }

    @Test
    fun aClaimOfAnOlderBuild_getsNoOuterAtAll() = runBlocking<Unit> {
        refusedClaim("a claim without nKem, its MAC in the old form", { v, keys ->
            { view ->
                JsonEdit.claim(view) { c ->
                    val mac = v.byHand.oldClaimMac(keys, JsonEdit.text(c, "nPub")!!, JsonEdit.text(c, "name")!!, JsonEdit.text(c, "platform")!!, JsonEdit.text(c, "commitN")!!)
                    JsonEdit.put(JsonEdit.put(c, S.CLAIM_KEM_FIELD, null), "mac", mac)
                }
            }
        }, setOf(HybridLinkAddendumSeam.CLAIM_FROM_BEFORE_THE_UPDATE.code))
        refusedClaim("nKem there, the MAC in the old form", { v, keys ->
            { view ->
                JsonEdit.claim(view) { c ->
                    JsonEdit.put(c, "mac", v.byHand.oldClaimMac(keys, JsonEdit.text(c, "nPub")!!, JsonEdit.text(c, "name")!!, JsonEdit.text(c, "platform")!!, JsonEdit.text(c, "commitN")!!))
                }
            }
        }, setOf("bad_mac"))
        refusedClaim("an nKem FIPS 203 refuses, under a MAC over its hash", { v, keys ->
            val refused = LinkBytes.withFirstCoefficient(v.nKeys.nKem, 3_329)
            val edit: (JsonObject) -> JsonObject = { view ->
                JsonEdit.claim(view) { c ->
                    val mac = v.byHand.claimMac(keys, JsonEdit.text(c, "nPub")!!, refused, JsonEdit.text(c, "name")!!, JsonEdit.text(c, "platform")!!, JsonEdit.text(c, "commitN")!!)
                    JsonEdit.put(JsonEdit.put(c, S.CLAIM_KEM_FIELD, Bytes.toB64(refused)), "mac", mac)
                }
            }
            edit
        }, setOf("bad_claim"))
    }

    @Test
    fun anNKemOutsideItsType_isBadClaim_whateverMacItCarries() {
        val nPub = Bytes.toB64(k.nPub)
        val name = io.silencelen.andvari.core.trust.TrustGrammar.encodeName("Pixel 9")!!
        val commitN = "c".repeat(64)
        val text = Bytes.toB64(k.nKem)
        // 1,184 bytes end in a character with two spare bits, zero in the canonical text; setting one keeps the bytes, not the text.
        val alphabet = (('A'..'Z') + ('a'..'z') + ('0'..'9') + listOf('-', '_')).joinToString("")
        val spare = text.dropLast(1) + alphabet[alphabet.indexOf(text.last()) + 1]
        val cases = listOf(
            "1,183 bytes" to Bytes.toB64(k.nKem.copyOf(1_183)),
            "1,185 bytes" to Bytes.toB64(k.nKem + byteArrayOf(0)),
            "a key FIPS 203 refuses" to Bytes.toB64(LinkBytes.withFirstCoefficient(k.nKem, 3_329)),
            "a padded text" to "$text=",
            "the key's hex hash" to Bytes.toHexLower(w.base.sha256(k.nKem)),
            "an empty text" to "",
            "a spare bit set in the last character" to spare,
        )
        for ((what, kem) in cases) {
            val bytes = Bytes.fromB64Canonical(kem)
            val mac = if (bytes != null) w.byHand.claimMac(keys, nPub, bytes, name, "android", commitN) else w.byHand.claimMac(keys, nPub, kem.encodeToByteArray(), name, "android", commitN)
            assertEquals("bad_claim", S.verifyClaim(w.base, keys, S.claim(nPub, kem, name, "android", commitN, mac)), what)
        }
        assertEquals("bad_claim", S.verifyClaim(w.base, keys, S.claim(nPub, null, name, "android", commitN, w.byHand.oldClaimMac(keys, nPub, name, "android", commitN))),
            "no nKem at all")
        // Control: the true key under the MAC the spec defines verifies, and names exactly that key.
        val good = S.claim(nPub, text, name, "android", commitN, w.byHand.claimMac(keys, nPub, k.nKem, name, "android", commitN))
        assertEquals("ok", S.verifyClaim(w.base, keys, good))
        assertContentEquals(k.nKem, S.verifiedKem(w.base, keys, good))
    }
}
