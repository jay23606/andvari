package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.client.Account
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.RequiredInviteOldLineException
import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SessionSink
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.model.RegisterRequest
import io.silencelen.andvari.core.trust.AnswerRead
import io.silencelen.andvari.core.trust.AnswerToken
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.FpChange
import io.silencelen.andvari.core.trust.InstanceKind
import io.silencelen.andvari.core.trust.RecoveryRotation
import io.silencelen.andvari.core.trust.RotationFields
import kotlinx.coroutines.Dispatchers

/*
 * THE RECOVERY GAP TESTS' SEAM (core): the one file of these tests that names a product API that is not already named in
 * RecoveryCopyTestSeam (which these tests also use, by the same names). Spec 04 sections 4, 5 and 7; spec 01 section 6.8.
 *
 * Every entry marked PLACEHOLDER is a guess at a name or a shape the change may settle differently. Whoever builds it
 * replaces the RIGHT-HAND SIDE of an entry with the real call and changes nothing else, in this file or any other. Each
 * entry says what it must MEAN; a real API that cannot keep that meaning is a question for a written security review,
 * not an edit. Entries marked EXISTS TODAY name an API that exists in the tree these tests were written against.
 *
 * Rules for the mappings below (they are part of the tests):
 * - Each outcome comes from exactly ONE product type or value. Never catch `CryptoException`, `Exception` or
 *   `Throwable` here: an unexpected exception must reach the test and fail it.
 * - Nothing here may retry, re-shape, trim or check a frame, a key, a fingerprint, a token or a copy before it reaches
 *   the product.
 */

/** What the shared answer reader made of a text: [code] null when it read a token, then [parts] are the four it yields. */
class TokenRead(val code: String?, val namedRequest: String?, val parts: List<String>?)

/** A rotation's verdict: [code] null when it verified, then the fields it verified. */
class RotationCheck(val code: String?, val toFp: String?, val fromKem: String?, val hash: String?)

/** What the older enrol line did with an invite. */
sealed interface OldEnrol {
    class Enrolled(val request: RegisterRequest, val recoverySecret: ByteArray) : OldEnrol
    class Refused(val refusalType: String) : OldEnrol
}

/** An account registered through the onboarding engine: its id, and the kit secret the registration showed once. */
class EnrolledBed(val server: FakeInstance, val userId: String, val kitSecret: ByteArray, val session: EstablishedSession)

object RecoveryGapsSeam {

    // ---------------------------------------------------------------- the answer reader (spec 04 section 7 step 3)

    /** EXISTS TODAY: the one shared reader of an answer token, with the refusal's code and the id an other-request token names. */
    fun readAnswer(text: String, requestId: String, requestKey: String, emailNorm: String): TokenRead =
        when (val r = AnswerToken.read(text, requestId, requestKey, emailNorm)) {
            is AnswerRead.Ok -> TokenRead(null, null, listOf(r.requestId, r.requestKey, r.commitHash, r.sealed))
            is AnswerRead.Refused -> TokenRead(r.refusal.code, r.namedRequest, null)
        }

    // ---------------------------------------------------------------- rotations (spec 04 section 5)

    /** EXISTS TODAY: one rotation against the verifier's current fingerprint. */
    fun verifyRotation(crypto: CryptoProvider, frame: ByteArray, instanceId: String, currentFp: String): RotationCheck =
        when (val r = RecoveryRotation.verify(crypto, frame, instanceId, currentFp)) {
            is Checked.Ok -> RotationCheck(null, r.value.fields.toFp, r.value.fields.fromKem, r.value.hash)
            is Checked.Refused -> RotationCheck(r.verdict.code, null, null, null)
        }

    /** EXISTS TODAY: a chain as a re-seal carries it, oldest first; null when it holds, else the first failing link's code. */
    fun verifyChain(crypto: CryptoProvider, frames: List<ByteArray>, instanceId: String, fromFp: String, toFp: String): String? =
        RecoveryRotation.verifyChain(crypto, frames, instanceId, fromFp, toFp)?.code

    /** EXISTS TODAY: whether served rotations, in any order, lead from [fromFp] to [toFp]. */
    fun follows(crypto: CryptoProvider, rotations: List<ByteArray>, instanceId: String, fromFp: String, toFp: String): Boolean =
        RecoveryRotation.follows(crypto, rotations, instanceId, fromFp, toFp)

    /** EXISTS TODAY: the chain a re-seal would carry out of served rotations, oldest first; null when none links the two. */
    fun chainOf(crypto: CryptoProvider, rotations: List<ByteArray>, instanceId: String, fromFp: String, toFp: String): List<ByteArray>? =
        RecoveryRotation.chain(crypto, rotations, instanceId, fromFp, toFp)

    /**
     * EXISTS TODAY: the first-consent walk over a verified card chain whose cards name [fps] in order (null: `none`), card 0
     * first; each change no served rotation covers, as (card seq, from, to).
     */
    fun unsignedChanges(crypto: CryptoProvider, instanceId: String, fps: List<String?>, rotations: List<ByteArray>): List<Triple<Long, String?, String?>> {
        val cards = fps.mapIndexed { i, fp ->
            CardFields(
                instanceId, i.toLong(), "0".repeat(64), "https://h.example", "Home", InstanceKind.PRIVATE,
                "99999999-9999-4999-8999-999999999999", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", fp, 1_794_000_000_000L + i,
            )
        }
        return RecoveryRotation.unsignedChanges(crypto, cards, rotations).map { c: FpChange -> Triple(c.seq, c.fromFp, c.toFp) }
    }

    /**
     * EXISTS TODAY: a rotation signed by [signer] with [fields] as given, through the product's own encoder (whatever key
     * order it writes). Refusals throw; a test that calls it expects it to sign.
     */
    fun signRotationFields(crypto: CryptoProvider, signer: KeyPairBytes, fields: RotationFields): ByteArray =
        RecoveryRotation.sign(crypto, signer, fields)

    // ---------------------------------------------------------------- copies (spec 04 section 4)

    /** EXISTS TODAY: the form an opener accepted, as its wire code (`v3`, `v2`). */
    fun formatOf(opened: EscrowOpened): String = opened.format.code

    /**
     * PLACEHOLDER (regenerated escrow rows): the recovery copy a regenerated row of the escrow vector files carries, AS THE
     * WHOLE COPY, its id byte first (0x02 for a hybrid copy, 0x01 for a copy of the old form). Today's guess: the row's
     * `sealedB64` is that whole copy. Null when the text is not canonical base64url or is empty.
     */
    fun f3RowCopy(sealedB64: String): ByteArray? = Bytes.fromB64Canonical(sealedB64)?.takeIf { it.isNotEmpty() }?.let { if (it[0].toInt() == HybridSeal.ID && it.size >= HybridSeal.OVERHEAD) it else withId01(it) }

    // ---------------------------------------------------------------- enrolment (spec 04 sections 2 to 4)

    /**
     * EXISTS TODAY: the older enrol line, handed an invite that names a recovery key ([recoveryPub], [recoveryFp]) or none
     * (both null, a waived invite). It seals no recovery copy: an invite that requires one is refused with its own type.
     */
    fun enrolOldLine(crypto: CryptoProvider, address: String, password: String, kdf: KdfParams, recoveryPub: ByteArray?, recoveryFp: String?): OldEnrol = try {
        val r = Account.enroll("invite-token", address, "Ann", password, kdf, recoveryPub, recoveryFp, "Pixel", crypto)
        OldEnrol.Enrolled(r.request, r.recoverySecret)
    } catch (e: RequiredInviteOldLineException) {
        OldEnrol.Refused(e::class.simpleName ?: "?")
    }

    /**
     * EXISTS TODAY: the onboarding engine's offer of operator recovery on [server] (the pinned card's fingerprint over both
     * keys, the served key checked against it); null when it offers none.
     */
    suspend fun operatorOffered(crypto: CryptoProvider, server: FakeInstance): Boolean = onboarding(crypto, server).operatorRecoveryOffer() != null

    /**
     * EXISTS TODAY: an account registered through the onboarding engine with operator recovery on [server] (the path an
     * invite that requires a recovery copy now takes), and the kit secret its registration showed once. Fails the test
     * when the instance offers no operator recovery.
     */
    suspend fun enrolWithOperatorRecovery(crypto: CryptoProvider, server: FakeInstance, address: String, password: () -> CharArray): EnrolledBed {
        val sessions = ArrayList<EstablishedSession>()
        val o = onboarding(crypto, server, sessions)
        o.signupStart(address, true)
        val t = o.signupVerify(address, "482915") as SignupVerify.Ticket
        val offer = o.operatorRecoveryOffer() ?: error("test bed: the instance offers no operator recovery")
        val form = RegistrationForm(address, "Ann", password(), true, RecoveryChoiceKind.OPERATOR, "Pixel", "android", offer, true)
        val reg = o.register(RegistrationAuth.Ticket(t), form)
        check(reg is Registration.Registered) { "test bed: the registration did not go through: $reg" }
        return EnrolledBed(server, reg.userId, reg.kit.secret.copyOf(), sessions.single())
    }

    private suspend fun onboarding(crypto: CryptoProvider, server: FakeInstance, sessions: MutableList<EstablishedSession> = ArrayList()): WireOnboarding {
        val state = MemoryDeviceState()
        val trust = server.pinnedTrust(state)
        return WireOnboarding(
            server.origin, server, trust, KnownDevices(state, crypto), SessionSink { sessions += it }, crypto, state,
            "android", "Pixel", { server.now }, work = Dispatchers.Unconfined,
        )
    }
}
