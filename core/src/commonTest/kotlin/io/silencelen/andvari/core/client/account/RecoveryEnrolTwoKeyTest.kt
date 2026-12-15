package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CopyOpen
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.HybridSealTestSeam
import io.silencelen.andvari.core.crypto.IdentityCheck
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.MemberRecovery
import io.silencelen.andvari.core.crypto.OldEnrol
import io.silencelen.andvari.core.crypto.RecoveryClientBed
import io.silencelen.andvari.core.crypto.RecoveryCopyTestSeam
import io.silencelen.andvari.core.crypto.RecoveryGapsSeam
import io.silencelen.andvari.core.crypto.RecoverySheetKeys
import io.silencelen.andvari.core.crypto.RecoverySpec
import io.silencelen.andvari.core.crypto.Sheet
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.EscrowSelfPut
import io.silencelen.andvari.core.model.wire.RegisterRequest
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Enrolment when the instance requires a recovery copy, under the recovery fingerprint over both keys (spec 04 sections
 * 2, 3 and 5; spec 03 sections 3.1, 3.2 and 17.4). The older enrol line seals no copy and refuses such an invite before
 * any key is made; the onboarding engine takes it: at registration the recovery copy (the hybrid seal to the two keys the
 * pinned card covers) and the kit's wrapped copy hold the one vault key; a served key the card's fingerprint does not
 * cover is never offered; and the re-seal after a version-3 rotation opens under the new pair and carries that rotation.
 *
 * The wrong inputs are what a server can serve; nothing in the product is changed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class RecoveryEnrolTwoKeyTest {
    private val crypto = createCryptoProvider()
    private val seam = RecoveryCopyTestSeam
    private val gaps = RecoveryGapsSeam
    private val a = Sheet(crypto)
    private val b = Sheet(crypto)
    private val other = Sheet(crypto)
    private val address = "ann@example.com"
    private val password = { listOf("Correct", "horse", "lantern", "staple", "47").joinToString(" ").toCharArray() }

    private fun serve(server: FakeInstance, text: String) {
        server.override[WireRoute.RECOVERY_PUBKEY] = WireResult.Ok(text, 200)
    }

    private fun bodiesOf(server: FakeInstance, route: WireRoute): List<String> = server.calls.zip(server.bodies).filter { it.first == route }.map { it.second }

    private fun registerBody(server: FakeInstance): RegisterRequest =
        WireJson.json.decodeFromString(RegisterRequest.serializer(), bodiesOf(server, WireRoute.REGISTER).single())

    private fun identityOf(server: FakeInstance): IdentityCheck {
        val acc = server.account(address)
        return IdentityCheck(acc.encryptedIdentitySeed, acc.identityPub, acc.genesis)
    }

    private fun open(server: FakeInstance, keys: RecoverySheetKeys, copy: ByteArray): CopyOpen =
        seam.open(crypto, keys, copy, server.account(address).userId, null, identityOf(server), Escrow.UNANCHORED_ACK)

    private fun vaultKeyOf(server: FakeInstance, sheet: Sheet, copy: ByteArray): ByteArray {
        val o = assertIs<CopyOpen.Opened>(open(server, sheet.keys(), copy), "the copy opens with the sheet's two keys").opened
        return o.uvk.also { o.wipe() }
    }

    @Test
    fun theOlderEnrolLineRefusesAnInviteThatRequiresACopy_beforeAnyKeyIsMade() {
        val kdf = KdfParams(ops = 1, memBytes = 8192)
        // Control: a waived invite enrols, with its kit copy and no recovery copy.
        val waived = assertIs<OldEnrol.Enrolled>(gaps.enrolOldLine(crypto, address, "Correct horse lantern staple 47", kdf, null, null), "control: a waived invite")
        assertNull(waived.request.escrow, "a waived invite seals no copy")
        val uvk = MemberRecovery.openUvk(crypto, waived.recoverySecret, assertNotNull(waived.request.memberRecovery, "the request carries the member-recovery piece").recoveryWrappedUvk, waived.request.userId)
        Envelope.openB64(crypto, uvk, waived.request.encryptedIdentitySeed, Ad.idkey(waived.request.userId)).fill(0)
        for ((what, pub, fp) in listOf(
            Triple("both keys' fingerprint and the X25519 key", a.pub, a.fp),
            Triple("the X25519 key alone", a.pub, null),
            Triple("the fingerprint alone", null, a.fp),
        )) {
            val spy = HybridSealTestSeam.Spy(crypto)
            val r = assertIs<OldEnrol.Refused>(gaps.enrolOldLine(spy, address, "Correct horse lantern staple 47", kdf, pub, fp), what)
            assertEquals("RequiredInviteOldLineException", r.refusalType, what)
            assertEquals(emptyList(), spy.secrets.map { it.first }, "$what: no key was made (nothing drawn from the generator)")
            assertEquals(0, spy.aeadEncrypts + spy.sealTos + spy.engineCalls(), "$what: nothing sealed")
        }
    }

    @Test
    fun atRegistrationTheRecoveryCopyAndTheKitCopyHoldTheOneVaultKey() = runBlocking<Unit> {
        val server = FakeInstance(crypto, recoveryFp = a.fp)
        serve(server, RecoverySpec.servedText(a.pub, a.ek))
        val bed = gaps.enrolWithOperatorRecovery(crypto, server, address, password)
        val body = registerBody(server)
        assertEquals(bed.userId, body.userId)
        val escrow = assertNotNull(body.recovery.escrow, "operator recovery: the registration carries a copy")
        assertEquals(a.fp, escrow.fingerprint, "the copy is named by the pinned card's fingerprint")
        assertEquals(RecoverySpec.recoveryFp(crypto, a.pub, a.ek), escrow.fingerprint, "which is the fingerprint over both keys")
        val copy = Bytes.fromB64(escrow.sealed)
        assertEquals(HybridSeal.ID, copy[0].toInt(), "id 0x02")
        assertEquals(RecoverySpec.copyBytes(address), copy.size, "exactly 1,544 + E bytes")
        val fromCopy = vaultKeyOf(server, a, copy)
        val fromKit = MemberRecovery.openUvk(crypto, bed.kitSecret, assertNotNull(body.memberRecovery, "the registration carries the member-recovery piece").recoveryWrappedUvk, bed.userId)
        assertContentEquals(fromCopy, fromKit, "the recovery copy and the kit copy hold the same vault key")
        assertEquals("unopenable", assertIs<CopyOpen.Refused>(open(server, a.keysWithKemOf(other), copy)).code, "not with the X25519 half alone")
        assertEquals("unopenable", assertIs<CopyOpen.Refused>(open(server, a.keysWithBoxOf(other), copy)).code, "not with the ML-KEM half alone")
    }

    @Test
    fun aServedKeyTheCardsFingerprintDoesNotCoverIsNeverOffered() = runBlocking<Unit> {
        val good = FakeInstance(crypto, recoveryFp = a.fp)
        serve(good, RecoverySpec.servedText(a.pub, a.ek))
        assertTrue(gaps.operatorOffered(crypto, good), "control: the pinned card's two keys are offered")
        for ((what, text) in listOf(
            "both keys of another sheet" to RecoverySpec.servedText(other.pub, other.ek),
            "the right X25519 key with another ML-KEM key" to RecoverySpec.servedText(a.pub, other.ek),
            "another X25519 key with the right ML-KEM key" to RecoverySpec.servedText(other.pub, a.ek),
            "the X25519 key alone, the one-key form" to Bytes.toB64(a.pub),
            "the two keys in the other order" to (Bytes.toB64(a.ek) + "." + Bytes.toB64(a.pub)),
        )) {
            val server = FakeInstance(crypto, recoveryFp = a.fp)
            serve(server, text)
            assertFalse(gaps.operatorOffered(crypto, server), "$what: not offered")
            assertFalse(WireRoute.REGISTER in server.calls, "$what: nothing registered")
        }
        val oldForm = FakeInstance(crypto, recoveryFp = a.oldFp)
        serve(oldForm, RecoverySpec.servedText(a.pub, a.ek))
        assertFalse(gaps.operatorOffered(crypto, oldForm), "a card naming the one-key form covers no ML-KEM key")
    }

    /** Turned off and on again in Settings, so this device holds its own mirror of the operator choice (spec 04 section 2). */
    private suspend fun ownMirror(bed: RecoveryClientBed) {
        assertIs<Reauthed.Done<*>>(bed.settings.setPosture(RecoveryChoiceKind.PRIVATE, null, false, bed.password()))
        assertIs<Reauthed.Done<*>>(bed.settings.setPosture(RecoveryChoiceKind.OPERATOR, assertNotNull(bed.settings.operatorOffer()), true, bed.password()))
    }

    @Test
    fun theReSealAfterAVersion3RotationOpensUnderTheNewPair_andCarriesThatRotation() = runBlocking<Unit> {
        val server = FakeInstance(crypto, recoveryFp = a.fp)
        serve(server, RecoverySpec.servedText(a.pub, a.ek))
        val bed = seam.registeredWithOperatorRecovery(crypto, server, address, password)
        ownMirror(bed)
        val rotation = seam.signRotation(crypto, a.seed, server.instanceId, a.fp, b.fp, server.now)
        server.rotations += rotation
        seam.newCardNaming(crypto, server, b.fp)
        serve(server, RecoverySpec.servedText(b.pub, b.ek))
        assertIs<Fetched.Ok<*>>(bed.settings.posture())
        val registered = Bytes.fromB64(assertNotNull(registerBody(server).recovery.escrow).sealed)
        val put = WireJson.json.decodeFromString(EscrowSelfPut.serializer(), bodiesOf(server, WireRoute.ESCROW_SELF).single())
        assertEquals(b.fp, put.fingerprint, "the re-seal names the new fingerprint over both keys")
        val carried = put.rotations.map { Bytes.fromB64(it) }
        assertEquals(1, carried.size, "the chain from the copy's fingerprint: one rotation")
        assertContentEquals(rotation, carried.single(), "the version-3 rotation itself")
        assertNull(gaps.verifyChain(crypto, carried, server.instanceId, a.fp, b.fp), "and it verifies from the old copy's fingerprint to the new")
        val resealed = Bytes.fromB64(put.sealed)
        assertEquals(HybridSeal.ID, resealed[0].toInt(), "id 0x02")
        assertEquals(RecoverySpec.copyBytes(address), resealed.size, "exactly 1,544 + E bytes")
        assertContentEquals(vaultKeyOf(server, a, registered), vaultKeyOf(server, b, resealed), "the new copy opens under the new pair to the same vault key")
        assertEquals("unopenable", assertIs<CopyOpen.Refused>(open(server, a.keys(), resealed)).code, "not under the old pair")
        assertEquals("unopenable", assertIs<CopyOpen.Refused>(open(server, b.keysWithKemOf(a), resealed)).code, "not with the old ML-KEM half")
        assertEquals(b.fp, server.account(address).escrowFp, "the re-sealed copy is the one on record")
    }
}
