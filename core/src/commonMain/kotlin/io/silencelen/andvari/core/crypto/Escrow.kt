package io.silencelen.andvari.core.crypto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** spec 04 §3 — sealed escrow payload (canonical JSON: exact key order, no whitespace). */
@Serializable
data class EscrowPayload(
    @SerialName("v") val v: Int,
    @SerialName("userId") val userId: String,
    @SerialName("keyType") val keyType: String,
    @SerialName("key") val key: String,
    @SerialName("sha256") val sha256: String,
)

/**
 * Which escrow format [Escrow.open] accepted; a pre-signed JSON copy is none (`unknown_format`). [V3] is the
 * only form a client seals (spec 04 §3): its statement names the account's address. [V2] does not; it is opened only
 * as the hybrid seal (id 0x02) too, never as the older one-key form (a 0x01 copy is `old_seal` at its id byte).
 */
enum class EscrowFormat(val code: String) { V3("v3"), V2("v2") }

/**
 * Why [Escrow.open] refused (spec 04 §4). The wire [code] is shared with the web twin and pinned by
 * `spec/test-vectors/escrow-v2.json`; the first failing step decides it.
 */
enum class EscrowVerdict(val code: String) {
    BAD_USER_ID("bad_user_id"),
    BAD_ANCHOR("bad_anchor"),
    UNANCHORED_NOT_ACKNOWLEDGED("unanchored_not_acknowledged"),
    IDENTITY_CHECK_REQUIRED("identity_check_required"),
    IDENTITY_FP_MISMATCH("identity_fp_mismatch"),

    /** The copy's first byte names no algorithm this build opens, or it has none ([Sealed]): a newer andvari's form. */
    NEEDS_NEWER_ANDVARI("needs_newer_andvari"),

    /** The copy's first byte is 0x01, the older seal: never opened, decided by the id byte before any key is used. */
    OLD_SEAL("old_seal"),
    UNOPENABLE("unopenable"),
    UNKNOWN_FORMAT("unknown_format"),
    BAD_FRAME("bad_frame"),
    NON_CANONICAL("non_canonical"),
    BAD_STATEMENT("bad_statement"),
    USER_MISMATCH("user_mismatch"),
    RECOVERY_FP_MISMATCH("recovery_fp_mismatch"),
    SIGNER_NOT_PINNED_KEY("signer_not_pinned_key"),
    BAD_SIGNATURE("bad_signature"),
    IDENTITY_MISMATCH("identity_mismatch"),
    IDENTITY_CHECK_FAILED("identity_check_failed"),

    // ---- [Escrow.openForAssist] only (spec 04 §4 steps 0, 7, 8) ----

    /** The address the operator typed has no `emailNorm` (step 0, before anything is opened). */
    BAD_EMAIL("bad_email"),

    /** The copy is of the old form (v2) and does not say whose it is: the account must seal a new one (step 7). */
    NO_ADDRESS("no_address"),

    /** The copy names another address than the one the operator typed (step 8): the server gave another account's copy. */
    EMAIL_MISMATCH("email_mismatch"),
    ;

    companion object {
        internal fun fromStatement(v: StatementVerdict): EscrowVerdict = when (v) {
            StatementVerdict.UNKNOWN_FORMAT -> UNKNOWN_FORMAT
            StatementVerdict.BAD_FRAME -> BAD_FRAME
            StatementVerdict.NON_CANONICAL -> NON_CANONICAL
            StatementVerdict.BAD_STATEMENT -> BAD_STATEMENT
            StatementVerdict.SIGNER_NOT_PINNED_KEY -> SIGNER_NOT_PINNED_KEY
            StatementVerdict.BAD_SIGNATURE -> BAD_SIGNATURE
            StatementVerdict.USER_MISMATCH -> USER_MISMATCH
            StatementVerdict.RECOVERY_FP_MISMATCH -> RECOVERY_FP_MISMATCH
            StatementVerdict.IDENTITY_MISMATCH -> IDENTITY_MISMATCH
        }
    }
}

/**
 * [Escrow.open] / [Escrow.openForAssist] refused. [copyEmail] is set for [EscrowVerdict.EMAIL_MISMATCH] only: the
 * address the opened copy names, in its own account's signed statement, so the tool can say whose copy it is.
 */
class EscrowOpenException(val verdict: EscrowVerdict, detail: String, val copyEmail: String? = null) :
    Exception("escrow refused: ${verdict.code} ($detail)")

/**
 * A recovery copy was not sealed: the recovery fingerprint over the X25519 key and the ML-KEM key given is not the
 * verified one in full (spec 04 section 2 condition 3), or the keys cannot form one. Nothing was sealed.
 */
class RecoveryKeyNotVerifiedException internal constructor(detail: String) : CryptoException(detail)

/**
 * The server-supplied identity file from the admin escrow download (design §2.5): the account's
 * UVK-sealed identity seed, its claimed X25519 identity public key and the account's STORED genesis
 * ([genesisB64], base64url as the server keeps it; null when none was served). Never trusted on its own;
 * [Escrow.open] checks it against the out-of-band anchor and the escrowed key. An anchored open reads the
 * account ID (F3) from the genesis' `kemKey` only.
 */
class IdentityCheck(val encryptedIdentitySeedB64: String, val identityPubB64: String, val genesisB64: String? = null)

/** The checks [Escrow.open] ran and passed, in order (printed by the recovery CLI). */
enum class EscrowCheck {
    IDENTITY_ANCHOR,
    UNANCHORED_ACKNOWLEDGED,
    SEALED_TO_RECOVERY_KEY,
    USER_ID,
    RECOVERY_FP,
    SIGNER_IS_IDENTITY,
    SIGNATURE,
    IDENTITY_BOUND,
    IDENTITY_SEED,

    /** [Escrow.openForAssist]: the copy names the address the operator typed (spec 04 §4 step 8). */
    ADDRESS,
}

/**
 * A successfully opened escrow blob. Read-only: [uvk] and [identityKey] hand out copies; [wipe]
 * zeroes the held UVK once the caller has re-wrapped it. [userId] is always the caller's
 * `expectedUserId` (the blob was proven to be issued for it), never a value read from the payload.
 */
class EscrowOpened internal constructor(
    val format: EscrowFormat,
    val userId: String,
    uvk: ByteArray,
    identityKey: ByteArray,
    /** False only in the acknowledged unanchored mode (Q2): the bundle must then say UNANCHORED. */
    val anchored: Boolean,
    val checks: List<EscrowCheck>,
    /**
     * The account's `emailNorm` as the copy's own signed statement names it ([EscrowFormat.V3]); null for the old forms,
     * which name none. Read only after the signature verified.
     */
    val email: String? = null,
) {
    private val uvkBytes = uvk.copyOf()
    private val identityKeyBytes = identityKey.copyOf()
    val uvk: ByteArray get() = uvkBytes.copyOf()
    val identityKey: ByteArray get() = identityKeyBytes.copyOf()
    fun wipe() = uvkBytes.fill(0)
}

object Escrow {
    const val KEY_TYPE_UVK = "uvk"
    const val KEY_TYPE_CANARY = "canary"
    const val CANARY_USER_ID = "00000000-0000-0000-0000-000000000000"

    /** spec 04 §4 — the fixed canary key: 32 bytes of 0x5A. */
    val CANARY_KEY: ByteArray get() = ByteArray(32) { 0x5A }

    /**
     * Canonical bytes — built by string template to guarantee key order and no whitespace.
     *
     * [userId] is SERVER-SUPPLIED (it arrives on the session response), so the template is
     * composed under the same precondition [Ad.join] applies to its own separator: a conforming
     * id is a lowercase UUID and cannot contain `"` or `\`. Without it a hostile server could
     * return `x","keyType":"canary` and choose the JSON STRUCTURE of the blob the enrolling
     * client seals — no secret leaks (it is sealed to the org recovery public key the attacker
     * does not hold), but the member's recovery blob decodes as the wrong keyType or not at all,
     * and nobody finds out until the drill or the real recovery. Refusing to seal is the honest
     * failure: an availability denial the server could mount anyway (spec 05 T1), surfaced now
     * instead of at the worst possible moment.
     */
    fun canonicalPayload(userId: String, keyType: String, keyBytes: ByteArray, crypto: CryptoProvider): ByteArray {
        requireJsonSafe(userId, "escrow userId")
        requireJsonSafe(keyType, "escrow keyType")
        val keyB64 = Bytes.toB64(keyBytes)
        val shaB64 = Bytes.toB64(crypto.sha256(keyBytes))
        return """{"v":1,"userId":"$userId","keyType":"$keyType","key":"$keyB64","sha256":"$shaB64"}"""
            .encodeToByteArray()
    }

    /** The canary keeps its own older form (spec 04 section 4): it belongs to no member and holds no account's key. */
    fun sealCanary(crypto: CryptoProvider, recoveryPub: ByteArray): ByteArray = Canary.seal(crypto, recoveryPub)

    /**
     * The recovery copy every client seals (spec 04 section 3): an `escrow-uvk` [SignedStatement] in its version-3 form,
     * binding [userId], [emailNorm], the member's seed-derived X25519 identity key, the FULL recovery fingerprint and the
     * UVK, signed with the member's joint Ed25519 key ([signer]) and sealed with the hybrid seal, purpose
     * `recovery-copy`, to [recoveryPub] and [recoveryEk].
     *
     * REFUSES ([RecoveryKeyNotVerifiedException]) unless the recovery fingerprint over BOTH keys
     * ([recoveryFingerprint]) is [verifiedRecoveryFp] IN FULL (64 lowercase hex). [verifiedRecoveryFp] is always a value
     * a person anchored (the typed sheet check or the in-person code), never one the client took from a server answer on
     * its own. [identityPub] must be the key [signer] maps to. [emailNorm] must already be an `emailNorm`. [uvk] and the
     * signing key are used here only, so a caller that holds them lent seals inside the lend.
     */
    fun sealUvkV3(
        crypto: CryptoProvider,
        recoveryPub: ByteArray,
        recoveryEk: ByteArray,
        verifiedRecoveryFp: String,
        userId: String,
        emailNorm: String,
        identityPub: ByteArray,
        signer: KeyPairBytes,
        uvk: ByteArray,
        issuedAt: Long,
    ): ByteArray {
        if (io.silencelen.andvari.core.trust.TrustGrammar.emailNorm(emailNorm) != emailNorm) {
            throw CryptoException("the account's address is not an emailNorm; refusing to seal a recovery copy that names it")
        }
        return seal(crypto, recoveryPub, recoveryEk, verifiedRecoveryFp, userId, emailNorm, identityPub, signer, uvk, issuedAt)
    }

    private fun seal(
        crypto: CryptoProvider,
        recoveryPub: ByteArray,
        recoveryEk: ByteArray,
        verifiedRecoveryFp: String,
        userId: String,
        emailNorm: String,
        identityPub: ByteArray,
        signer: KeyPairBytes,
        uvk: ByteArray,
        issuedAt: Long,
    ): ByteArray {
        val pub = recoveryPub.copyOf()
        val ek = recoveryEk.copyOf()
        // The inputs first, before any key is used: the ML-KEM key's FIPS 203 checks (length, every coefficient below q),
        // then the X25519 key's (length, not a point of small order). Only then the fingerprint over both keys.
        if (!MlKem768.ekPasses(ek)) throw MlKemRefusedException()
        if (!X25519.isUsablePublicKey(pub)) throw HybridRecipientKeyRefusedException()
        val fp = recoveryFingerprintFromEkHash(crypto, pub, crypto.sha256(ek))
        if (!FULL_FP_RE.matches(verifiedRecoveryFp) || fp == null || fp != verifiedRecoveryFp) {
            throw RecoveryKeyNotVerifiedException("the recovery keys do not match the verified fingerprint (full compare); refusing to seal a recovery copy")
        }
        if (uvk.size != 32) throw CryptoException("escrow uvk must be 32 bytes")
        // No wiped key is wrapped: KeysGoneException.
        KeyFloor.requireKey(uvk)
        val mapped = try {
            crypto.ed25519PkToCurve25519(signer.publicKey)
        } catch (e: CryptoException) {
            throw CryptoException("escrow signer is not a usable Ed25519 key", e)
        }
        if (!Bytes.ctEquals(mapped, identityPub)) throw CryptoException("escrow signer does not map to the identity key it would name")
        val frame = SignedStatement.build(crypto, signer, Statement.EscrowUvk(userId, identityPub, verifiedRecoveryFp, issuedAt, uvk, emailNorm))
        return try {
            HybridSeal.seal(crypto, HybridPurpose.RECOVERY_COPY, pub, ek, crypto.sha256(ek), frame)
        } finally {
            frame.fill(0) // the frame carries the UVK in base64; the sealed copy is all that leaves
        }
    }

    // ---- open (spec 04 §4; design §2.2–§2.3) -------------------------------------------------------

    /** The typed acknowledgment an admin gives for an UNANCHORED recovery. */
    const val UNANCHORED_ACK = "I understand this recovery is UNANCHORED"

    private val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val ANCHOR_RE = Regex("^[0-9a-f]{32,64}$")
    private val FULL_FP_RE = Regex("^[0-9a-f]{64}$")

    /**
     * Open a member's escrow blob for recovery (or the fleet drill), FAIL CLOSED. This is the ONLY
     * opener for a member blob: the bare `open(…, sealed)` that adopted whatever account the payload
     * named is gone, so no caller can take the in-payload identity unchecked.
     *
     * Inputs that decide trust, all OUT OF BAND or checked here:
     * - [expectedUserId] (REQUIRED, lowercase uuid): the account the admin named. No overload without it.
     * - [expectedIdentityFpPrefix]: >= 32 lowercase hex of the account's F3 (spec 01 §5.6), from a human (the
     *   account ID on the member's kit, a co-member's pin). `null` ONLY in unanchored mode, which
     *   also needs [unanchoredAcknowledgment] == [UNANCHORED_ACK].
     * - [identityCheck] (REQUIRED): the server-supplied `{encryptedIdentitySeed, identityPub, genesis}` from the
     *   admin download. It is used only as something to check against: the anchor must vouch for its
     *   identityPub through the genesis' F3, and the escrowed UVK must open its seed to that same key.
     *
     * Order — the first failing step decides the [EscrowVerdict]:
     * 0. inputs: `bad_user_id`, `bad_anchor`, `identity_check_required`, `bad_email` ([openForAssist]),
     *    `identity_check_failed` (identityPub not 32 bytes);
     * 1. anchor: the F3 of `identityPub` and the `kemKey` of the served genesis (version 3, signed by the key whose
     *    X25519 image is `identityPub`, naming it) starts with the prefix; no such genesis, or another prefix, is
     *    `identity_fp_mismatch` (the old `SHA-256(identityPub)` form is never computed); unanchored,
     *    the acknowledgment (`unanchored_not_acknowledged`), after every input of step 0 (spec 04 §4 step 2).
     *    This is the ONLY place an identity enters the trust path, and it never comes from the blob;
     * 2. the seal's id byte: 0x01 is `old_seal` (never opened), any other id or none is `needs_newer_andvari`; then the
     *    hybrid seal's open, purpose `recovery-copy`, with the sheet's X25519 and ML-KEM keys (`unopenable`);
     *    3. format (`unknown_format`: only the signed statement is read);
     * 4-9. [SignedStatement.verifyEscrow] with the anchored identity, `expectedUserId` and the recovery fingerprint
     *    of the opening keys (`bad_frame`, `non_canonical`, `bad_statement`, `user_mismatch`,
     *    `recovery_fp_mismatch`, `signer_not_pinned_key`, `bad_signature`, `identity_mismatch`);
     * 10. identity check: open `encryptedIdentitySeed` under the escrowed key with `Ad.idkey(expectedUserId)`,
     *    derive the X25519 public key, require it == the anchored identity (`identity_check_failed`).
     */
    fun open(
        crypto: CryptoProvider,
        recoveryBox: KeyPairBytes,
        recoveryKem: KeyPairBytes,
        sealed: ByteArray,
        expectedUserId: String,
        expectedIdentityFpPrefix: String?,
        identityCheck: IdentityCheck?,
        unanchoredAcknowledgment: String? = null,
    ): EscrowOpened = openChecked(crypto, recoveryBox, recoveryKem, sealed, expectedUserId, expectedIdentityFpPrefix, identityCheck, unanchoredAcknowledgment, null)

    /**
     * `recovery-cli assist`'s opener (spec 04 §4): [open]'s steps, with the address of
     * the person the operator is helping, [typedEmail], as the operator TYPED it from their own knowledge (never a value
     * the console showed). It is checked in step 0, before anything is opened (`bad_email`: it has no `emailNorm`); after
     * the identity check the copy must be the version-3 form, which says whose it is (`no_address` otherwise: the
     * account must seal a new one), and the address its own signed statement names must be `emailNorm(typedEmail)`
     * exactly (`email_mismatch`, with [EscrowOpenException.copyEmail] naming whose copy it is). The fleet `verify` has no
     * address and uses [open], then refuses an old form itself.
     *
     * A refusal after the seal opened wipes the escrowed key before it throws.
     */
    fun openForAssist(
        crypto: CryptoProvider,
        recoveryBox: KeyPairBytes,
        recoveryKem: KeyPairBytes,
        sealed: ByteArray,
        expectedUserId: String,
        typedEmail: String,
        expectedIdentityFpPrefix: String?,
        identityCheck: IdentityCheck?,
        unanchoredAcknowledgment: String? = null,
    ): EscrowOpened = openChecked(crypto, recoveryBox, recoveryKem, sealed, expectedUserId, expectedIdentityFpPrefix, identityCheck, unanchoredAcknowledgment, typedEmail, tool = true)

    /**
     * The fleet `verify`'s whole check (spec 04 §4 steps 0 to 7): unanchored by design, so it supplies the
     * acknowledgment itself and asks for nothing; it reads nothing that does not start with the magic (`unknown_format`)
     * and refuses a copy that is not version 3 (`no_address`). There is no address to compare.
     */
    fun openForFleet(crypto: CryptoProvider, recoveryBox: KeyPairBytes, recoveryKem: KeyPairBytes, sealed: ByteArray, expectedUserId: String, identityCheck: IdentityCheck?): EscrowOpened =
        openChecked(crypto, recoveryBox, recoveryKem, sealed, expectedUserId, null, identityCheck, UNANCHORED_ACK, null, tool = true)

    private fun openChecked(
        crypto: CryptoProvider,
        recoveryBox: KeyPairBytes,
        recoveryKem: KeyPairBytes,
        sealed: ByteArray,
        expectedUserId: String,
        expectedIdentityFpPrefix: String?,
        identityCheck: IdentityCheck?,
        unanchoredAcknowledgment: String?,
        /** Non-null for [openForAssist]: the address the operator typed. */
        typedEmail: String?,
        /** The tools' whole check ([openForAssist], [openForFleet]): signed copies only, version 3 only (spec 04 §4 steps 4 and 7). */
        tool: Boolean = false,
    ): EscrowOpened {
        val checks = mutableListOf<EscrowCheck>()
        // 0. inputs
        if (!UUID_RE.matches(expectedUserId)) refuse(EscrowVerdict.BAD_USER_ID, "expectedUserId is not a lowercase uuid")
        val anchored = expectedIdentityFpPrefix != null
        if (anchored && !ANCHOR_RE.matches(expectedIdentityFpPrefix!!)) refuse(EscrowVerdict.BAD_ANCHOR, "identity anchor must be 32..64 lowercase hex")
        if (identityCheck == null) refuse(EscrowVerdict.IDENTITY_CHECK_REQUIRED, "recovery needs the identity file (encryptedIdentitySeed + identityPub)")
        val wantEmail = typedEmail?.let {
            io.silencelen.andvari.core.trust.TrustGrammar.emailNorm(it) ?: refuse(EscrowVerdict.BAD_EMAIL, "the address of the person you are helping is not an address")
        }
        val identityPub = runCatching { Bytes.fromB64(identityCheck.identityPubB64) }.getOrNull()
        if (identityPub == null || identityPub.size != 32) refuse(EscrowVerdict.IDENTITY_CHECK_FAILED, "identity file identityPub is not a 32-byte key")

        // 1. anchor — the identity is vouched for out of band, before anything is read from the blob; unanchored, the typed
        // acknowledgment instead (spec 04 §4 step 2, after every input of step 0: comparison V4-K1).
        if (!anchored && unanchoredAcknowledgment != UNANCHORED_ACK) {
            refuse(EscrowVerdict.UNANCHORED_NOT_ACKNOWLEDGED, "an unanchored recovery needs the typed acknowledgment")
        }
        if (anchored) {
            val f3 = anchorF3(crypto, identityPub, identityCheck.genesisB64)
                ?: refuse(EscrowVerdict.IDENTITY_FP_MISMATCH, "the identity file gives no account ID (no version-3 genesis of this identity)")
            if (!f3.startsWith(expectedIdentityFpPrefix!!)) {
                refuse(EscrowVerdict.IDENTITY_FP_MISMATCH, "identity does not match the account ID you were given")
            }
            checks += EscrowCheck.IDENTITY_ANCHOR
        } else {
            checks += EscrowCheck.UNANCHORED_ACKNOWLEDGED
        }

        // 2. seal: its algorithm id first, before any key is used. 0x01 (the older seal) is never opened; another id, or
        // none, is a newer andvari's; then the hybrid seal's open with both halves of the sheet's keys.
        val plaintext = openRecoverySeal(crypto, recoveryBox, recoveryKem, sealed)
        checks += EscrowCheck.SEALED_TO_RECOVERY_KEY
        val orgFp = recoveryFingerprintOrNull(crypto, recoveryBox.publicKey, recoveryKem.publicKey)
            ?: run {
                plaintext.fill(0)
                refuse(EscrowVerdict.UNOPENABLE, "not sealed to this recovery key")
            }

        try {
            // 3. format
            val format: EscrowFormat
            val uvk: ByteArray
            var email: String? = null
            when (SignedStatement.formatOf(plaintext)) {
                BlobFormat.V2_SIGNED -> {
                    val verified = try {
                        SignedStatement.verifyEscrow(crypto, plaintext, expectedUserId, identityPub, orgFp)
                    } catch (e: SignedStatementException) {
                        refuse(EscrowVerdict.fromStatement(e.verdict), e.message ?: e.verdict.code)
                    }
                    checks += listOf(EscrowCheck.USER_ID, EscrowCheck.RECOVERY_FP, EscrowCheck.SIGNER_IS_IDENTITY, EscrowCheck.SIGNATURE, EscrowCheck.IDENTITY_BOUND)
                    val st = verified.statement as Statement.EscrowUvk
                    // The signed address, when the statement is the version-3 form (spec 04 §3).
                    email = st.email
                    format = if (email != null) EscrowFormat.V3 else EscrowFormat.V2
                    uvk = st.key
                }
                // Nothing a hybrid seal holds is the pre-signed form: only the signed statement is read.
                BlobFormat.UNKNOWN -> refuse(EscrowVerdict.UNKNOWN_FORMAT, "unknown backstop key format")
            }

            // 10. identity check (both formats).
            try {
                // A copy that holds an all-zero key holds no account's key: refused here, by the identity check's own verdict,
                // and nothing is opened under it (the key floor would otherwise answer for the opener).
                if (KeyFloor.allZero(uvk)) refuse(EscrowVerdict.IDENTITY_CHECK_FAILED, "the copy holds an all-zero key, not this account's")
                val derived = try {
                    val seed = Envelope.openB64(crypto, uvk, identityCheck.encryptedIdentitySeedB64, Ad.idkey(expectedUserId))
                    try {
                        crypto.boxKeypairFromSeed(seed)
                    } finally {
                        seed.fill(0)
                    }
                } catch (e: CryptoException) {
                    refuse(EscrowVerdict.IDENTITY_CHECK_FAILED, "the escrowed key does not open this account's identity")
                }
                derived.privateKey.fill(0)
                if (!Bytes.ctEquals(derived.publicKey, identityPub)) {
                    refuse(EscrowVerdict.IDENTITY_CHECK_FAILED, "the escrowed key does not open this account's identity")
                }
                checks += EscrowCheck.IDENTITY_SEED
                // 7. The copy says whose it is (the tools only).
                if (tool && (format != EscrowFormat.V3 || email == null)) {
                    refuse(EscrowVerdict.NO_ADDRESS, "this recovery copy does not say whose it is; the account must seal a new one")
                }
                if (typedEmail != null) {
                    // 8. It is the copy of the person the operator is helping.
                    if (email != wantEmail) throw EscrowOpenException(EscrowVerdict.EMAIL_MISMATCH, "this recovery copy is another account's", copyEmail = email)
                    checks += EscrowCheck.ADDRESS
                }
                return EscrowOpened(format, expectedUserId, uvk, identityPub, anchored, checks.toList(), email)
            } finally {
                uvk.fill(0)
            }
        } finally {
            plaintext.fill(0)
        }
    }

    /**
     * Open the fixed canary blob (spec 04 §4) and prove the sheet works. A canary belongs to no
     * member and yields no key anyone uses, so it has its own opener; [open] refuses a canary.
     */
    fun openCanary(crypto: CryptoProvider, recoveryKeypair: KeyPairBytes, sealed: ByteArray) = Canary.open(crypto, recoveryKeypair, sealed)


    private fun refuse(verdict: EscrowVerdict, detail: String): Nothing = throw EscrowOpenException(verdict, detail)

    /**
     * The anchor's F3 (spec 01 §5.6, spec 04 §4 step 2) as lowercase hex: from [pub] and the `kemKey` of the stored
     * genesis [genesisB64] ([AccountGenesis.anchorEkSha256]), with the empty place. Null when the file gives none. The
     * operator's tool shows this, and nothing else, as the account's ID.
     */
    fun accountF3Of(crypto: CryptoProvider, check: IdentityCheck): String? {
        val pub = Bytes.fromB64Exact(check.identityPubB64, 32) ?: return null
        return anchorF3(crypto, pub, check.genesisB64)
    }

    private fun anchorF3(crypto: CryptoProvider, pub: ByteArray, genesisB64: String?): String? {
        val frame = genesisB64?.let { Bytes.fromB64Canonical(it) } ?: return null
        val ekSha256 = io.silencelen.andvari.core.trust.AccountGenesis.anchorEkSha256(crypto, frame, pub) ?: return null
        return when (val v = IdentityF3.fromEkHash(crypto, pub, ekSha256, IdentityF3.EMPTY_PLACE)) {
            is F3Verdict.Value -> Bytes.toHexLower(v.f3)
            else -> null
        }
    }

    private const val RECOVERY_FP_LABEL = "andvari/v2|recovery-f3"

    /**
     * The recovery fingerprint over BOTH keys (spec 04 section 1), 64 lowercase hex:
     * `SHA-256("andvari/v2|recovery-f3" 00 pub (32) SHA-256(ek) (32) 00 00 00)`. Refuses ([CryptoException]) a [pub]
     * that is not 32 bytes and an [ek] the FIPS 203 checks refuse. Every client, the server's start-up check and the
     * offline tool use this one function.
     */
    fun recoveryFingerprint(crypto: CryptoProvider, pub: ByteArray, ek: ByteArray): String =
        recoveryFingerprintOrNull(crypto, pub, ek) ?: throw CryptoException("not a recovery key pair: an X25519 key of 32 bytes and an ML-KEM-768 key the FIPS 203 checks pass")

    /** [recoveryFingerprint], or null for keys it refuses. */
    fun recoveryFingerprintOrNull(crypto: CryptoProvider, pub: ByteArray, ek: ByteArray): String? {
        val key = ek.copyOf()
        if (pub.size != 32 || !MlKem768.ekPasses(key)) return null
        return recoveryFingerprintFromEkHash(crypto, pub, crypto.sha256(key))
    }

    /** The recovery fingerprint from the hash of the ML-KEM key, for a verifier that holds only the hash; null for a wrong length. */
    fun recoveryFingerprintFromEkHash(crypto: CryptoProvider, pub: ByteArray, ekSha256: ByteArray): String? {
        if (pub.size != 32 || ekSha256.size != 32) return null
        val label = RECOVERY_FP_LABEL.encodeToByteArray()
        val input = ByteArray(label.size + 1 + 32 + 32 + 3)
        label.copyInto(input, 0)
        pub.copyInto(input, label.size + 1)
        ekSha256.copyInto(input, label.size + 1 + 32)
        return Bytes.toHexLower(crypto.sha256(input))
    }

    /**
     * The recovery copy's seal opened with both halves of the sheet's keys (spec 04 section 4 step 2): the id byte
     * decides first, so a 0x01 copy is `old_seal` and no key is used.
     */
    private fun openRecoverySeal(crypto: CryptoProvider, box: KeyPairBytes, kem: KeyPairBytes, sealed: ByteArray): ByteArray = try {
        HybridSeal.open(crypto, HybridPurpose.RECOVERY_COPY, box.privateKey, box.publicKey, kem.privateKey, kem.publicKey, sealed)
    } catch (e: SealedOldFormException) {
        refuse(EscrowVerdict.OLD_SEAL, "sealed in an older form this andvari no longer opens")
    } catch (e: SealedAlgorithmUnknownException) {
        refuse(EscrowVerdict.NEEDS_NEWER_ANDVARI, "sealed with an algorithm this andvari does not open")
    } catch (e: HybridUnopenableException) {
        refuse(EscrowVerdict.UNOPENABLE, "not sealed to this recovery key")
    }

    /**
     * Whether [sealed] opens with the sheet's [box] and [kem] keys (the two-sheet check): a trial open whose plaintext
     * is wiped unread. A 0x01 copy is never opened, so it is false here too.
     */
    fun opensWith(crypto: CryptoProvider, box: KeyPairBytes, kem: KeyPairBytes, sealed: ByteArray): Boolean = try {
        openRecoverySeal(crypto, box, kem, sealed).fill(0)
        true
    } catch (e: EscrowOpenException) {
        false
    }

    /**
     * The old one-key form: lowercase hex SHA-256 of a 32-byte public key alone. It is NOT the recovery fingerprint,
     * which covers both recovery keys ([recoveryFingerprint], spec 04 §1 "never the one-key form"). Kept for the test
     * vectors and for history only; no recovery caller may use it to choose, serve or check a recovery key.
     */
    fun fingerprint(crypto: CryptoProvider, publicKey: ByteArray): String =
        Bytes.toHexLower(crypto.sha256(publicKey))

    /**
     * The old one-key form's 16-hex (64-bit) short id: the first 16 hex of [fingerprint]. Kept for the test vectors
     * only; it is not the recovery fingerprint nor its short form. Nothing compares or displays it: the recovery-cli
     * sheet prints the 32-hex short form of the two-key fingerprint, and the sheet-confirm and the in-person `rfp` are
     * full 64-hex compares ([Fingerprint.matchesFull]). No recovery caller may use it.
     */
    fun shortFingerprint(crypto: CryptoProvider, publicKey: ByteArray): String =
        fingerprint(crypto, publicKey).take(16)

    /**
     * spec 04 §2(3): the user TYPES the first 32 hex chars (128 bits) of the org recovery
     * fingerprint from the PRINTED sheet (the UI must NOT display them first, so a compromised
     * server can't get a lazy eyeball-match). Separators / whitespace / case are tolerated; exactly
     * 32 hex chars required. One shared helper ([Fingerprint.matchesShort]) backs both the recovery
     * (here) and identity short forms; the web twin is `web/src/crypto/escrow.ts`.
     */
    fun shortFormMatches(entry: String, fullFingerprintHex: String): Boolean =
        Fingerprint.matchesShort(entry, fullFingerprintHex)
}
