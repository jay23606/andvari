package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CopyOpen
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.IdentityCheck
import io.silencelen.andvari.core.crypto.RecoveryClientBed
import io.silencelen.andvari.core.crypto.RecoveryCopyTestSeam
import io.silencelen.andvari.core.crypto.RecoverySpec
import io.silencelen.andvari.core.crypto.Sheet
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountRecoveryPut
import io.silencelen.andvari.core.model.wire.EscrowSelfPut
import io.silencelen.andvari.core.model.wire.RegisterRequest
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A client's recovery copies end to end against a fake instance (spec 04 sections 2, 3 and 5; spec 03 sections 3.1,
 * 3.2, 14.3 and 17.4): every copy it writes (at registration, when operator recovery is turned on, and at the re-seal
 * after a signed rotation) is the hybrid seal to the two keys the pinned card's recovery fingerprint covers, and to no
 * key the server serves on its own; a copy of the earlier key is replaced at the first unlock after the rotation, and
 * only by a copy the server took, so a failed re-seal leaves the account with its working copy and is tried again; no
 * request body carries the vault key in the clear.
 *
 * The wrong inputs are what a server can serve (another key, half of another key, the old one-key form, a refusal, no
 * answer); nothing in the product is changed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class RecoveryCopyClientTest {
    private val crypto = createCryptoProvider()
    private val seam = RecoveryCopyTestSeam
    private val a = Sheet(crypto)
    private val b = Sheet(crypto)
    private val other = Sheet(crypto)
    private val address = "ann@example.com"
    private val password = { listOf("Correct", "horse", "lantern", "staple", "47").joinToString(" ").toCharArray() }

    private fun serve(server: FakeInstance, text: String) {
        server.override[WireRoute.RECOVERY_PUBKEY] = WireResult.Ok(text, 200)
    }

    private suspend fun bed(): RecoveryClientBed {
        val server = FakeInstance(crypto, recoveryFp = a.fp)
        serve(server, RecoverySpec.servedText(a.pub, a.ek))
        return seam.registeredWithOperatorRecovery(crypto, server, address, password)
    }

    private fun identityOf(bed: RecoveryClientBed): IdentityCheck {
        val acc = bed.server.account(address)
        return IdentityCheck(acc.encryptedIdentitySeed, acc.identityPub, acc.genesis)
    }

    /** Every copy the client sent, in order, by the route that carried it. */
    private fun copiesSent(server: FakeInstance): List<Pair<WireRoute, ByteArray>> = server.calls.zip(server.bodies).mapNotNull { (route, body) ->
        val sealed = when (route) {
            WireRoute.REGISTER -> WireJson.json.decodeFromString(RegisterRequest.serializer(), body).recovery.escrow?.sealed
            WireRoute.ACCOUNT_RECOVERY_PUT -> WireJson.json.decodeFromString(AccountRecoveryPut.serializer(), body).escrow?.sealed
            WireRoute.ESCROW_SELF -> WireJson.json.decodeFromString(EscrowSelfPut.serializer(), body).sealed
            else -> null
        }
        sealed?.let { route to Bytes.fromB64(it) }
    }

    /** The copy opens with [sheet]'s two keys as this account's, and the vault key it holds: the account's own (its identity check passed). */
    private fun opensWith(bed: RecoveryClientBed, sheet: Sheet, copy: ByteArray): ByteArray {
        val r = seam.open(crypto, sheet.keys(), copy, bed.server.account(address).userId, null, identityOf(bed), Escrow.UNANCHORED_ACK)
        val o = assertIs<CopyOpen.Opened>(r, "the copy opens with the sheet's two keys").opened
        return o.uvk.also { o.wipe() }
    }

    /** Turned off and on again in Settings, so this device holds its own mirror of the operator choice (spec 04 section 2). */
    private suspend fun ownMirror(bed: RecoveryClientBed) {
        assertIs<Reauthed.Done<*>>(bed.settings.setPosture(RecoveryChoiceKind.PRIVATE, null, false, bed.password()))
        assertIs<Reauthed.Done<*>>(bed.settings.setPosture(RecoveryChoiceKind.OPERATOR, assertNotNull(bed.settings.operatorOffer()), true, bed.password()))
    }

    /** A signed rotation from key a to key b, and the card that names b. */
    private fun rotateToB(server: FakeInstance) {
        server.rotations += seam.signRotation(crypto, a.seed, server.instanceId, a.fp, b.fp, server.now)
        seam.newCardNaming(crypto, server, b.fp)
    }

    @Test
    fun everyCopyTheClientWritesIsTheHybridSealToTheKeysTheCardCovers() = runBlocking<Unit> {
        val bed = bed()
        ownMirror(bed)
        rotateToB(bed.server)
        serve(bed.server, RecoverySpec.servedText(b.pub, b.ek))
        assertIs<Fetched.Ok<*>>(bed.settings.posture())
        val sent = copiesSent(bed.server)
        assertEquals(listOf(WireRoute.REGISTER, WireRoute.ACCOUNT_RECOVERY_PUT, WireRoute.ESCROW_SELF), sent.map { it.first }, "one copy per place it is written")
        for ((i, pair) in sent.withIndex()) {
            val (route, copy) = pair
            assertEquals(HybridSeal.ID, copy[0].toInt(), "$route: id 0x02")
            assertEquals(RecoverySpec.copyBytes(address), copy.size, "$route: exactly 1,544 + E bytes")
            val sheet = if (i < 2) a else b
            val uvk = opensWith(bed, sheet, copy)
            // No body the client sent carries the vault key in the clear (the server never sees a plaintext key).
            for (body in bed.server.bodies) {
                assertFalse(Bytes.toB64(uvk) in body, "$route: no body carries the vault key in base64")
                assertFalse(Bytes.toHexLower(uvk) in body, "$route: nor in hex")
            }
        }
        assertEquals(b.fp, bed.server.account(address).escrowFp, "the re-sealed copy is the one on record")
    }

    /** The served key is the server's word: a key the pinned card's fingerprint does not cover is never sealed to. */
    @Test
    fun aServedKeyTheCardsFingerprintDoesNotCoverIsNeverSealedTo() = runBlocking<Unit> {
        val wrong = listOf(
            "both keys of another sheet" to RecoverySpec.servedText(other.pub, other.ek),
            "the right X25519 key with another ML-KEM key" to RecoverySpec.servedText(b.pub, other.ek),
            "another X25519 key with the right ML-KEM key" to RecoverySpec.servedText(other.pub, b.ek),
            "the right X25519 key alone, the old one-key form" to Bytes.toB64(b.pub),
            "the two keys in the other order" to (Bytes.toB64(b.ek) + "." + Bytes.toB64(b.pub)),
        )
        for ((what, text) in wrong) {
            val bed = bed()
            ownMirror(bed)
            rotateToB(bed.server)
            serve(bed.server, text)
            assertNull(seam.servedRecoveryKeys(bed.server, crypto, b.fp), "$what: not taken as the card's key")
            val before = copiesSent(bed.server).size
            bed.settings.posture()
            assertEquals(before, copiesSent(bed.server).size, "$what: nothing sealed or sent")
            assertFalse(WireRoute.ESCROW_SELF in bed.server.calls, "$what: no re-seal")
            assertEquals(a.fp, bed.server.account(address).escrowFp, "$what: the working copy stays")
            // Control: the right key, served now, is taken at the next look.
            serve(bed.server, RecoverySpec.servedText(b.pub, b.ek))
            assertNotNull(seam.servedRecoveryKeys(bed.server, crypto, b.fp), "$what: control")
        }
        // A card naming the old form of the fingerprint names no served key at all.
        val server = FakeInstance(crypto, recoveryFp = a.oldFp)
        serve(server, RecoverySpec.servedText(a.pub, a.ek))
        assertNull(seam.servedRecoveryKeys(server, crypto, a.oldFp), "the old form of the fingerprint covers no ML-KEM key")
    }

    /**
     * The copy of the earlier key is replaced at the first unlock after the rotation, and only by a copy the server took:
     * a refusal or a lost answer leaves the working copy on record, nothing is deleted, and the next look tries again.
     */
    @Test
    fun aCopyOfTheEarlierKeyIsReplacedAtTheFirstChanceAndOnlyOnceTheServerTookTheNew() = runBlocking<Unit> {
        val bed = bed()
        ownMirror(bed)
        rotateToB(bed.server)
        serve(bed.server, RecoverySpec.servedText(b.pub, b.ek))
        val server = bed.server
        val failures = listOf<WireResult<String>>(
            WireResult.Refused(503, WireError("unavailable", "down")),
            WireResult.NoAnswer(NoAnswerKind.TIMEOUT),
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT),
            WireResult.Refused(400, WireError(WireErrors.ESCROW_WRONG_FORM, "not the form the server stores")),
        )
        val putsBefore = server.calls.count { it == WireRoute.ACCOUNT_RECOVERY_PUT }
        for ((n, failure) in failures.withIndex()) {
            server.override[WireRoute.ESCROW_SELF] = failure
            bed.settings.posture()
            assertEquals(n + 1, server.calls.count { it == WireRoute.ESCROW_SELF }, "$failure: the re-seal is tried at this look, the first chance")
            assertEquals(a.fp, server.account(address).escrowFp, "$failure: the working copy stays on record")
            assertEquals("operator", server.account(address).posture, "$failure: operator recovery is not turned off")
            assertEquals(putsBefore, server.calls.count { it == WireRoute.ACCOUNT_RECOVERY_PUT }, "$failure: no request changes or deletes the copy")
        }
        server.override.remove(WireRoute.ESCROW_SELF)
        assertIs<Fetched.Ok<*>>(bed.settings.posture())
        assertEquals(failures.size + 1, server.calls.count { it == WireRoute.ESCROW_SELF })
        assertEquals(b.fp, server.account(address).escrowFp, "the new copy is on record once the server took it")
        val resealed = copiesSent(server).last { it.first == WireRoute.ESCROW_SELF }.second
        opensWith(bed, b, resealed)
        assertIs<CopyOpen.Refused>(seam.open(crypto, a.keys(), resealed, server.account(address).userId, null, identityOf(bed), Escrow.UNANCHORED_ACK), "not sealed to the earlier key")
        // Done once: the next look writes nothing.
        bed.settings.posture()
        assertEquals(failures.size + 1, server.calls.count { it == WireRoute.ESCROW_SELF }, "no second re-seal")
        assertTrue(copiesSent(server).all { it.second[0].toInt() == HybridSeal.ID }, "no copy of the old form was ever written")
    }
}
