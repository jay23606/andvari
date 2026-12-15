package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.account.Reauth
import io.silencelen.andvari.core.client.account.ReauthSession
import io.silencelen.andvari.core.client.account.TestReauthKeys
import io.silencelen.andvari.core.client.account.WireAccountSettings
import io.silencelen.andvari.core.client.account.WireRecoverySettings
import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.OperatorRecovery
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SessionSink
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.pin.GatePin
import io.silencelen.andvari.core.client.pin.PinRoot
import io.silencelen.andvari.core.trust.AnswerRead
import io.silencelen.andvari.core.trust.AnswerToken
import io.silencelen.andvari.core.trust.AssistedRecovery
import io.silencelen.andvari.core.trust.AssistedRecoveryFields
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.OpenedAssistedRecovery
import io.silencelen.andvari.core.trust.RecoveryRotation
import io.silencelen.andvari.core.trust.RotationFields
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers

/*
 * THE RECOVERY COPIES' TEST SEAM (core): the ONE file of core's tests that names an API of the recovery copies sealed
 * with the hybrid seal before it exists (spec 04 sections 1, 2, 3, 4, 5 and 7; spec 01 sections 6.7 to 6.9).
 *
 * Every entry marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of
 * a placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must
 * MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit. Entries
 * marked EXISTS TODAY name an API that exists at the commit these tests were written against; they are here only so that
 * a later change to them is aligned in this one file.
 *
 * Rules for the mappings below (they are part of the tests):
 * - Each outcome comes from exactly ONE product type or value. Never catch `CryptoException`, `Exception` or
 *   `Throwable` here: an unexpected exception must reach the test and fail it.
 * - Nothing here may retry, re-shape, trim or CHECK a copy, a key, a fingerprint or a request code before it reaches the
 *   product. In particular no comparison of a served key with the card's recovery fingerprint, and no comparison of a
 *   request key with its request code, may be written in this file: those comparisons are what the tests test.
 */

/** The instance recovery key pair a sheet gives (spec 04 section 1): the X25519 pair and the ML-KEM-768 pair. */
class RecoverySheetKeys(box: KeyPairBytes, kem: KeyPairBytes) {
    private val boxPair = KeyPairBytes(box.publicKey.copyOf(), box.privateKey.copyOf())
    private val kemPair = KeyPairBytes(kem.publicKey.copyOf(), kem.privateKey.copyOf())
    val box: KeyPairBytes get() = KeyPairBytes(boxPair.publicKey.copyOf(), boxPair.privateKey.copyOf())
    val kem: KeyPairBytes get() = KeyPairBytes(kemPair.publicKey.copyOf(), kemPair.privateKey.copyOf())
}

/** The key pairs a requesting device makes for an assisted recovery (spec 04 section 7 step 1). */
class RequestKeys(box: KeyPairBytes, kem: KeyPairBytes) {
    private val boxPair = KeyPairBytes(box.publicKey.copyOf(), box.privateKey.copyOf())
    private val kemPair = KeyPairBytes(kem.publicKey.copyOf(), kem.privateKey.copyOf())
    val rPub: ByteArray get() = boxPair.publicKey.copyOf()
    val rSec: ByteArray get() = boxPair.privateKey.copyOf()
    val rKem: ByteArray get() = kemPair.publicKey.copyOf()
    val rKemSecret: ByteArray get() = kemPair.privateKey.copyOf()
}

/** What a sealer did with a recovery copy or an answer. */
sealed interface CopySeal {
    class Blob(val blob: ByteArray) : CopySeal
    class Refused(val kind: CopySealRefusal, val refusalType: String) : CopySeal
}

enum class CopySealRefusal {
    /** The keys are not the ones the account verified: the recovery fingerprint over both keys is not the verified one, or the ML-KEM key is not the one its anchor covers. */
    NOT_VERIFIED,

    /** The one FIPS 203 input refusal of the shared ML-KEM code (a wrong length, a coefficient of 3,329 or more). */
    KEM_INPUT,

    /** The X25519 key is not one a seal may go to (a wrong length, a point of small order, an all-zero shared secret). */
    RECIPIENT_KEY,

    /** Anything else the sealer refuses with its own argument check before any key is used (an address with no normal form, a wiped key). */
    ARGUMENT,
}

/** What an opener of a recovery copy said. */
sealed interface CopyOpen {
    class Opened(val opened: EscrowOpened) : CopyOpen
    class Refused(val code: String) : CopyOpen
}

/** What a requesting device said about an answer. */
sealed interface AnswerOpen {
    class Opened(val opened: OpenedAssistedRecovery) : AnswerOpen
    class Refused(val code: String) : AnswerOpen
}

/**
 * One account registered with operator recovery on a fake instance, with its settings engine: what the client tests
 * drive. [session] is the registered session as the onboarding handed it over.
 */
class RecoveryClientBed(
    val server: FakeInstance,
    val state: MemoryDeviceState,
    val session: EstablishedSession,
    val settings: WireRecoverySettings,
    val password: () -> CharArray,
)

object RecoveryCopyTestSeam {

    // ---------------------------------------------------------------- the vector file

    /** PLACEHOLDER (vector file): the path, under spec/test-vectors/, of the independent oracle's recovery copy file. */
    const val VECTOR_FILE = "recovery-hybrid.json"

    // ---------------------------------------------------------------- the recovery key set (spec 04 section 1)

    /**
     * PLACEHOLDER (recovery ML-KEM key): the instance recovery ML-KEM-768 key pair the product makes from a sheet's
     * 32-byte [seed] (HKDF-SHA-256 with info `andvari/v2|recovery-mlkem768`, 64 bytes, then FIPS 203 KeyGen_internal).
     */
    fun recoveryKemOf(crypto: CryptoProvider, seed: ByteArray): KeyPairBytes = RecoveryKeys.kemFromSeed(crypto, seed)

    /**
     * PLACEHOLDER (recovery fingerprint): the product's recovery fingerprint over BOTH keys, 64 lowercase hex
     * (spec 04 section 1). It must be the one function every client, the server's start-up check and the offline tool use.
     */
    fun recoveryFpOf(crypto: CryptoProvider, recoveryPub: ByteArray, recoveryEk: ByteArray): String =
        Escrow.recoveryFingerprint(crypto, recoveryPub, recoveryEk)

    /**
     * PLACEHOLDER (served key): the client's reading of `GET /recovery-pubkey` (spec 03 section 17.4, the text
     * `<x25519>.<mlkem>`): the X25519 key and the ML-KEM key ONLY when their recovery fingerprint is [fp] at full length,
     * null otherwise. [server] serves whatever a test put in its answer for the route.
     */
    suspend fun servedRecoveryKeys(server: FakeInstance, crypto: CryptoProvider, fp: String): Pair<ByteArray, ByteArray>? =
        OperatorRecovery.recoveryKey(server, crypto, fp)?.let { it.x25519 to it.mlKem }

    // ---------------------------------------------------------------- the recovery copy (spec 04 section 3)

    /**
     * PLACEHOLDER (copy sealer): the ONE sealer of a recovery copy. Seals the version-3 statement of [userId],
     * [emailNorm], [identityPub], [verifiedRecoveryFp], [issuedAt] and [uvk], signed by [signer], with the hybrid seal,
     * purpose `recovery-copy`, to [recoveryPub] and [recoveryEk]; it refuses unless the recovery fingerprint of both keys
     * is [verifiedRecoveryFp] in full.
     */
    fun sealCopy(
        crypto: CryptoProvider, recoveryPub: ByteArray, recoveryEk: ByteArray, verifiedRecoveryFp: String, userId: String, emailNorm: String,
        identityPub: ByteArray, signer: KeyPairBytes, uvk: ByteArray, issuedAt: Long,
    ): CopySeal = sealing {
        Escrow.sealUvkV3(crypto, recoveryPub, recoveryEk, verifiedRecoveryFp, userId, emailNorm, identityPub, signer, uvk, issuedAt)
    }

    /**
     * PLACEHOLDER (seal refusals): the product's refusal types for a recovery copy or an answer, one per kind. The first
     * arm names the change's own type for "the fingerprint over both keys is not the verified one"; if the change uses
     * [HybridKeyNotAnchoredException] for that too, the first arm is removed and nothing else changes.
     */
    private inline fun sealing(block: () -> ByteArray): CopySeal = try {
        CopySeal.Blob(block())
    } catch (e: RecoveryKeyNotVerifiedException) { // PLACEHOLDER: the change's own type, if any
        CopySeal.Refused(CopySealRefusal.NOT_VERIFIED, e::class.simpleName ?: "?")
    } catch (e: HybridKeyNotAnchoredException) { // exists today
        CopySeal.Refused(CopySealRefusal.NOT_VERIFIED, e::class.simpleName ?: "?")
    } catch (e: MlKemRefusedException) { // exists today
        CopySeal.Refused(CopySealRefusal.KEM_INPUT, e::class.simpleName ?: "?")
    } catch (e: HybridRecipientKeyRefusedException) { // exists today
        CopySeal.Refused(CopySealRefusal.RECIPIENT_KEY, e::class.simpleName ?: "?")
    } catch (e: IllegalArgumentException) {
        CopySeal.Refused(CopySealRefusal.ARGUMENT, e::class.simpleName ?: "?")
    } catch (e: KeysGoneException) { // exists today: a wiped key is never sealed
        CopySeal.Refused(CopySealRefusal.ARGUMENT, e::class.simpleName ?: "?")
    }

    /**
     * PLACEHOLDER (shared opener): the shared opener of a recovery copy (spec 04 section 4 "Two layers", steps 0 to 6)
     * with BOTH halves of the sheet's keys. Its verdict codes are kept; the change adds `old_seal` for a 0x01 copy.
     */
    fun open(
        crypto: CryptoProvider, sheet: RecoverySheetKeys, sealed: ByteArray, userId: String, anchor: String?, identity: IdentityCheck?,
        acknowledgment: String? = null,
    ): CopyOpen = opening { Escrow.open(crypto, sheet.box, sheet.kem, sealed, userId, anchor, identity, acknowledgment) }

    /** PLACEHOLDER (assist opener): `recovery-cli assist`'s whole check (steps 0 to 8), with both halves of the sheet's keys. */
    fun openForAssist(
        crypto: CryptoProvider, sheet: RecoverySheetKeys, sealed: ByteArray, userId: String, typedEmail: String, anchor: String?,
        identity: IdentityCheck?,
    ): CopyOpen = opening { Escrow.openForAssist(crypto, sheet.box, sheet.kem, sealed, userId, typedEmail, anchor, identity) }

    /** PLACEHOLDER (fleet opener): the fleet `verify`'s whole check (steps 0 to 7), with both halves of the sheet's keys. */
    fun openForFleet(crypto: CryptoProvider, sheet: RecoverySheetKeys, sealed: ByteArray, userId: String, identity: IdentityCheck?): CopyOpen =
        opening { Escrow.openForFleet(crypto, sheet.box, sheet.kem, sealed, userId, identity) }

    /** EXISTS TODAY: the openers refuse with [EscrowOpenException] and its verdict's code. */
    private inline fun opening(block: () -> EscrowOpened): CopyOpen = try {
        CopyOpen.Opened(block())
    } catch (e: EscrowOpenException) {
        CopyOpen.Refused(e.verdict.code)
    }

    // ---------------------------------------------------------------- the assisted-recovery answer (spec 04 section 7)

    /**
     * PLACEHOLDER (request code): the request code over BOTH request keys,
     * `hexLower(SHA-256("andvari/v2|recovery-request|code|" + b64url(rPub) + "|" + hexLower(SHA-256(rKem))))[0..24]`.
     */
    fun requestCodeOf(crypto: CryptoProvider, rPub: ByteArray, rKem: ByteArray): String = AssistedRecovery.requestCode(crypto, rPub, rKem)

    /** PLACEHOLDER (typed code): the tool's reading of a code a person typed, against both request keys. */
    fun requestCodeMatches(crypto: CryptoProvider, typed: String, rPub: ByteArray, rKem: ByteArray): Boolean =
        AssistedRecovery.requestCodeMatches(crypto, typed, rPub, rKem)

    /** EXISTS TODAY: the answer's statement, version 3, signed by the recovery key's signing key. */
    fun signAnswer(crypto: CryptoProvider, recoverySigner: KeyPairBytes, fields: AssistedRecoveryFields): ByteArray =
        AssistedRecovery.sign(crypto, recoverySigner, fields)

    /**
     * PLACEHOLDER (answer sealer): the ONE sealer of an answer: the hybrid seal, purpose `recovery-answer`, to [rPub] and
     * [rKem], returning the SEALED PART the token carries, which is the seal WITHOUT its id byte (spec 04 section 7).
     */
    fun sealAnswer(crypto: CryptoProvider, rPub: ByteArray, rKem: ByteArray, frame: ByteArray): CopySeal =
        sealing { AssistedRecovery.seal(crypto, rPub, rKem, frame) }

    /**
     * PLACEHOLDER (answer opener): the requesting device's checks on an answer (spec 04 section 7 step 4) with both of
     * its request key pairs. [sealedPart] is the token's sealed part (no id byte); [tokenVersion] is the version the token
     * named ("4" for the hybrid answer). [recoveryFp] is the PINNED card's; [servedRecoveryEkSha256] is the SHA-256 of
     * the ML-KEM key the server serves beside it, handed over UNCHECKED: the product must itself hold the signer's X25519
     * image and that hash to the card's fingerprint. The verdict codes are kept; a version-3 answer is `old_seal`.
     */
    fun openAnswer(
        crypto: CryptoProvider, req: RequestKeys, tokenVersion: String, sealedPart: ByteArray, recoveryFp: String, servedRecoveryEkSha256: ByteArray,
        instanceId: String, requestId: String, typedEmail: String, identity: IdentityCheck, userId: String?,
    ): AnswerOpen = when (
        val r = AssistedRecovery.openV4(
            crypto, req.rPub, req.rSec, req.rKem, req.rKemSecret, tokenVersion, sealedPart, recoveryFp, servedRecoveryEkSha256,
            instanceId, requestId, typedEmail, identity, userId,
        )
    ) {
        is Checked.Ok -> AnswerOpen.Opened(r.value)
        is Checked.Refused -> AnswerOpen.Refused(r.verdict.code)
    }

    /** PLACEHOLDER (token version): the version the answer token names for the hybrid answer: "4". */
    val ANSWER_TOKEN_VERSION: String get() = AnswerToken.VERSION

    /** EXISTS TODAY (its value changes): the one size of a sealed part for an address, 1,613 + E bytes. */
    fun answerSealedBytes(emailNorm: String): Int = AnswerToken.sealedBytes(emailNorm)

    /** EXISTS TODAY: the shared reader of an answer token; null for a token it reads, else the refusal's code. */
    fun readToken(text: String, requestId: String, requestKey: String, emailNorm: String): String? =
        when (val r = AnswerToken.read(text, requestId, requestKey, emailNorm)) {
            is AnswerRead.Ok -> null
            is AnswerRead.Refused -> r.refusal.code
        }

    // ---------------------------------------------------------------- rotations and cards (spec 04 section 5)

    /**
     * PLACEHOLDER (rotation): the version-3 rotation statement from the outgoing key of [outgoingSeed] to [toFp], signed by
     * the outgoing seed's signing key; it names the outgoing ML-KEM key's hash as `fromKem` and `fromPqSig` `none`.
     */
    fun signRotation(crypto: CryptoProvider, outgoingSeed: ByteArray, instanceId: String, fromFp: String, toFp: String, issuedAt: Long): ByteArray {
        val signer = crypto.signKeypairFromSeed(outgoingSeed.copyOf())
        try {
            val kem = recoveryKemOf(crypto, outgoingSeed)
            kem.privateKey.fill(0)
            return RecoveryRotation.sign(crypto, signer, RotationFields(instanceId, fromFp, toFp, issuedAt, fromKem = Bytes.toHexLower(crypto.sha256(kem.publicKey))))
        } finally {
            signer.privateKey.fill(0)
        }
    }

    /** EXISTS TODAY: a new card on [server] naming the recovery fingerprint [fp], signed by the server's operator key. */
    fun newCardNaming(crypto: CryptoProvider, server: FakeInstance, fp: String) {
        val last = server.cards.last()
        server.cards += InstanceCard.sign(
            crypto, server.operatorSign,
            CardFields(
                server.instanceId, server.cards.size.toLong(), SignedFrame.hash(crypto, last), server.origin, "Home", server.kind,
                "99999999-9999-4999-8999-999999999999", Bytes.toB64(server.operatorSign.publicKey), fp, server.now,
            ),
        )
    }

    // ---------------------------------------------------------------- the client bed

    /**
     * EXISTS TODAY (aligned to the signing sign-in): an account registered with operator recovery on [server], whose card
     * names [fp] and which serves the recovery key text a test put in its answer for `GET /recovery-pubkey`, and the
     * account's settings engine. On a head without the signing sign-in, the re-authentication below is the older
     * `deriveCurrentAuthKey` form that the commit these tests were written against uses in its escrow tests.
     */
    suspend fun registeredWithOperatorRecovery(crypto: CryptoProvider, server: FakeInstance, address: String, password: () -> CharArray): RecoveryClientBed {
        val state = MemoryDeviceState()
        val trust = server.pinnedTrust(state)
        val sessions = ArrayList<EstablishedSession>()
        val o = WireOnboarding(
            server.origin, server, trust, KnownDevices(state, crypto), SessionSink { sessions += it }, crypto, state,
            "android", "Pixel", { server.now }, work = Dispatchers.Unconfined,
        )
        o.signupStart(address, true)
        val t = o.signupVerify(address, "482915") as SignupVerify.Ticket
        val offer = o.operatorRecoveryOffer() ?: error("test bed: the instance offers no operator recovery")
        val form = RegistrationForm(address, "Ann", password(), true, RecoveryChoiceKind.OPERATOR, "Pixel", "android", offer, true)
        val reg = o.register(RegistrationAuth.Ticket(t), form)
        check(reg is Registration.Registered) { "test bed: the registration did not go through: $reg" }
        val s = sessions.single()
        val reauth = Reauth(object : ReauthSession {
            override val origin = server.origin
            override val emailNorm = s.emailNorm
            override suspend fun proveCurrentAuthKey(password: CharArray) =
                TestReauthKeys.served(server, crypto, emailNorm, { server.account(emailNorm).userId }, password)
        }) { listOf(GatePin(server.origin, PinRoot.TRUST_GATE)) }
        val kit = WireAccountSettings(server.origin, s.emailNorm, server.card0Hash, s.account, server, crypto, reauth, KdfParams.DEFAULT)
        val settings = WireRecoverySettings(server.origin, s.account, server, crypto, state, trust, reauth, kit, { server.now })
        return RecoveryClientBed(server, state, s, settings, password)
    }
}
