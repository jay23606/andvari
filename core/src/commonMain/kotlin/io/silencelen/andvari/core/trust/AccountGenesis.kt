package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKem768

/**
 * The account genesis record as its version-3 statement says it (spec 01 §5.1, §5.4):
 *
 * ```
 * {"v":3,"purpose":"account-genesis","userId":<uuid>,"identityKey":<b64_32>,"kemKey":<hex64>,"pqSig":<pqsig>,
 *  "instanceId":<uuid>,"personalVaultId":<uuid>,"createdAt":<ms>}
 * ```
 *
 * [identityKey] is the account's X25519 identity key as `b64_32` text. [kemKey] is
 * `hexLower(SHA-256(ek))` of the account's ML-KEM-768 key, made by [AccountGenesis.kemKeyOf]. [pqSig]
 * is the empty post-quantum signature place, `none`, and is never handed in by a caller.
 * [personalVaultId] names the account's one personal vault forever (§5.3).
 */
data class GenesisFields(
    val userId: String,
    val identityKey: String,
    val kemKey: String,
    val instanceId: String,
    val personalVaultId: String,
    val createdAt: Long,
) {
    val pqSig: String get() = PQ_SIG_NONE

    companion object {
        /** The empty post-quantum signature place (spec 01 §5.6). */
        const val PQ_SIG_NONE = "none"
    }
}

/**
 * Why a genesis was refused (§5.2; names and order from §2.4 "Account genesis", VR-13): one verdict
 * per check. A client shows the same identity security fault for every one of them, and the server
 * answers `400 bad_genesis`. The order of the entries is the check order.
 */
enum class GenesisVerdict(val code: String) {
    /** The §2 parse: see [FrameVerdict]. */
    BAD_FRAME("bad_frame"),
    UNKNOWN_FORMAT("unknown_format"),
    NON_CANONICAL("non_canonical"),
    BAD_STATEMENT("bad_statement"),

    /** `pqSig` names a post-quantum signature key this version cannot check: never read as the empty place. */
    NEEDS_NEWER_ANDVARI("needs_newer_andvari"),

    /**
     * The signer is not the key the verifier was handed (§2.4, VR-9): on a client, not byte for byte the
     * seed-derived Ed25519 signing key; on the server, not mapping to `identityPub`.
     */
    SIGNER_NOT_PINNED_KEY("signer_not_pinned_key"),

    /** The Ed25519 signature does not verify. */
    BAD_SIGNATURE("bad_signature"),

    /** `identityKey` is not the expected identity key. */
    IDENTITY_MISMATCH("identity_mismatch"),

    /** `userId` is not the expected account. */
    USER_MISMATCH("user_mismatch"),

    /** `instanceId` is not the expected instance (the pinned card's; on the server, its own). */
    INSTANCE_MISMATCH("instance_mismatch"),

    /** `personalVaultId` is not the expected vault (the served personal wrap's; on the server, the body's). */
    PERSONAL_VAULT_MISMATCH("personal_vault_mismatch"),
    ;

    companion object {
        internal fun of(v: FrameVerdict): GenesisVerdict = when (v) {
            FrameVerdict.BAD_FRAME -> BAD_FRAME
            FrameVerdict.UNKNOWN_FORMAT -> UNKNOWN_FORMAT
            FrameVerdict.NON_CANONICAL -> NON_CANONICAL
            FrameVerdict.BAD_STATEMENT -> BAD_STATEMENT
        }
    }
}

/** A genesis that passed every check of [AccountGenesis.verify]. [hash] is `H(frame)`. */
class VerifiedGenesis internal constructor(val fields: GenesisFields, val hash: String)

/**
 * The account genesis record (design 2026-11-15 §5): signed once, at registration, by the account's own
 * identity key. It binds the account to its instance and to its one personal vault, so neither can be
 * swapped later by a server.
 */
object AccountGenesis {
    /**
     * Encode and sign the genesis with [signer], the account's joint Ed25519 key. The registering
     * client calls this exactly once (§5.2: "no client API can mint a second one"; that single call
     * site is the engine's to keep). Refuses (`IllegalArgumentException`) values outside the grammar
     * and a [signer] that does not map to `identityKey`.
     */
    fun sign(crypto: CryptoProvider, signer: KeyPairBytes, genesis: GenesisFields): ByteArray {
        val image = try {
            crypto.ed25519PkToCurve25519(signer.publicKey)
        } catch (e: CryptoException) {
            throw IllegalArgumentException("the signer is not a usable Ed25519 key", e)
        }
        require(Bytes.toB64(image) == genesis.identityKey) { "a genesis is signed by the identity key it names" }
        require(TrustGrammar.isHex64(genesis.kemKey)) { "a genesis names its ML-KEM key as 64 lower-case hex" }
        val statement = StatementCodec.encode(
            TrustPurpose.ACCOUNT_GENESIS,
            mapOf(
                "userId" to genesis.userId, "identityKey" to genesis.identityKey, "kemKey" to genesis.kemKey,
                "pqSig" to genesis.pqSig, "instanceId" to genesis.instanceId,
                "personalVaultId" to genesis.personalVaultId, "createdAt" to genesis.createdAt.toString(),
            ),
        )
        return SignedFrame.sign(crypto, signer, TrustPurpose.ACCOUNT_GENESIS, statement)
    }

    /**
     * The ONE maker of a genesis `kemKey` (spec 01 §5.4, §5.6): `hexLower(SHA-256(ek))`. Refuses
     * (`IllegalArgumentException`, the one refusal) an [ek] that is not 1,184 bytes or fails the
     * encapsulation-key check, before anything is hashed.
     */
    fun kemKeyOf(crypto: CryptoProvider, ek: ByteArray): String {
        require(ek.size == MlKem768.EK_BYTES && MlKem768.ekPasses(ek)) { "not a usable ML-KEM-768 encapsulation key" }
        return Bytes.toHexLower(crypto.sha256(ek))
    }

    /**
     * §5.2 on a CLIENT, at every unlock (online, and offline against the genesis cached with the
     * AccountKeys, R14), in this order; the first failure is the verdict:
     *
     * 1. the genesis parses (`bad_frame`, `unknown_format`, `non_canonical`, `bad_statement`);
     * 2. `signerPub` is [signPub], byte for byte (`signer_not_pinned_key`; §2.4, the Signer binding
     *    row 0x05), and the signature verifies (`bad_signature`);
     * 3. `identityKey` equals [identityPub] (`identity_mismatch`);
     * 4. `userId` equals [userId] (`user_mismatch`);
     * 5. `instanceId` equals [instanceId] (`instance_mismatch`);
     * 6. when [personalVaultId] is given, `personalVaultId` equals it (`personal_vault_mismatch`).
     *
     * [signPub] is the Ed25519 signing key and [identityPub] the X25519 identity key, BOTH derived from
     * the identity SEED at this unlock (`crypto_sign_seed_keypair` and `crypto_box_seed_keypair`), never
     * the served `identityPub`; [userId] the session's; [instanceId] the pinned card's; [personalVaultId]
     * the served `personalWrap.vaultId`, or null when no wrap is served. Any refusal is the identity
     * security fault.
     *
     * Comparing the Ed25519 key itself, not its X25519 image, refuses a genesis validly signed under the
     * negated key, which shares the image (spec 01 §5.1). The server holds no seed and uses
     * [verifyAtRegistration] instead.
     */
    fun verify(
        crypto: CryptoProvider,
        frame: ByteArray,
        signPub: ByteArray,
        identityPub: ByteArray,
        ekSha256: ByteArray,
        userId: String,
        instanceId: String,
        personalVaultId: String?,
    ): Checked<VerifiedGenesis, GenesisVerdict> =
        verifyBound(crypto, frame, identityPub, ekSha256, userId, instanceId, personalVaultId) { parts -> SignedFrame.signerIs(parts, signPub) }

    /**
     * §5.2 on the SERVER, at registration, which holds no seed: the same checks and order as [verify],
     * except that the signer is bound to [identityPub] through its X25519 image (§2.4, the Signer binding
     * row 0x05). [identityPub] and [userId] come from the register body, [instanceId] is the server's own,
     * [personalVaultId] the body's (`400 bad_genesis`).
     *
     * This is the WEAKER binding: `A` and `-A` share an image, so a genesis signed under the negated key
     * passes here (it registers, and every device of the account then refuses it). No client calls it;
     * a client has the seed and calls [verify].
     */
    fun verifyAtRegistration(
        crypto: CryptoProvider,
        frame: ByteArray,
        identityPub: ByteArray,
        userId: String,
        instanceId: String,
        personalVaultId: String?,
    ): Checked<VerifiedGenesis, GenesisVerdict> =
        verifyBound(crypto, frame, identityPub, null, userId, instanceId, personalVaultId) { parts -> SignedFrame.signerMapsTo(crypto, parts, identityPub) }

    /**
     * The operator's anchor (spec 04 §4 step 2): the `kemKey` (32 bytes) of a STORED genesis served beside an identity
     * file, or null when [frame] is not a version-3 genesis with the empty post-quantum place, signed by a key whose
     * X25519 image is [identityPub], validly, and naming [identityPub] as its `identityKey`. Nothing else is read: the
     * account's F3 is made from this hash only, never from an ML-KEM key handed in.
     */
    fun anchorEkSha256(crypto: CryptoProvider, frame: ByteArray, identityPub: ByteArray): ByteArray? {
        if (identityPub.size != 32) return null
        val parsed = StatementCodec.parseFrame(frame, TrustPurpose.ACCOUNT_GENESIS).valueOrNull() ?: return null
        val raw = parsed.raw
        if (raw.str("pqSig") != GenesisFields.PQ_SIG_NONE) return null
        if (!SignedFrame.signerMapsTo(crypto, parsed.parts, identityPub)) return null
        if (!SignedFrame.signatureValid(crypto, parsed.parts)) return null
        val named = Bytes.fromB64Exact(raw.str("identityKey"), 32)
        if (named == null || !Bytes.ctEquals(named, identityPub)) return null
        return Bytes.fromHexLower(raw.str("kemKey"))?.takeIf { it.size == 32 }
    }

    /**
     * The `identityKey` and `kemKey` (32 bytes each) of a STORED genesis, from which the server makes the account's
     * ID (spec 01 §5.6: the server computes it from the stored genesis), or null when [frame] does not anchor under
     * its own `identityKey` as [anchorEkSha256] checks. A version-2 genesis names no ML-KEM key and gives null.
     */
    fun storedIdentityAndKemKey(crypto: CryptoProvider, frame: ByteArray): Pair<ByteArray, ByteArray>? {
        val parsed = StatementCodec.parseFrame(frame, TrustPurpose.ACCOUNT_GENESIS).valueOrNull() ?: return null
        val identityKey = Bytes.fromB64Exact(parsed.raw.str("identityKey"), 32) ?: return null
        val ekSha256 = anchorEkSha256(crypto, frame, identityKey) ?: return null
        return identityKey to ekSha256
    }

    /**
     * The `userId` a stored genesis of either template names (§5.1 steps 1 to 6, under the version-3 or the version-2
     * template), with its version, or the parse verdict. It verifies nothing; spec 01 §5.7.2 steps 1 to 3 read it to
     * choose the checks that follow.
     */
    fun versionAndUserOf(frame: ByteArray): Checked<Pair<Int, String>, GenesisVerdict> =
        when (val p = StatementCodec.parseStoredGenesisFrame(frame)) {
            is Checked.Ok -> Checked.Ok((if (p.value.raw.str("v") == "3") 3 else 2) to p.value.raw.str("userId"))
            is Checked.Refused -> Checked.Refused(GenesisVerdict.of(p.verdict))
        }

    /**
     * Spec 01 §5.7.2 step 4: a version-2 genesis passes §5.4's checks under its own template, each with §5.4's verdict:
     * the signer is byte for byte [signPub], the seed's Ed25519 key (`signer_not_pinned_key`); the signature
     * (`bad_signature`); `identityKey` is [identityPub] (`identity_mismatch`); `userId` is [userId] (`user_mismatch`);
     * `instanceId` is [instanceId] (`instance_mismatch`); when given, `personalVaultId` is [personalVaultId]
     * (`personal_vault_mismatch`). A version-2 genesis names no `kemKey`: the identity step supplies it, as [kemKey], into
     * the fields of the result.
     */
    fun verifyVersion2(
        crypto: CryptoProvider,
        frame: ByteArray,
        signPub: ByteArray,
        identityPub: ByteArray,
        userId: String,
        instanceId: String,
        personalVaultId: String?,
        kemKey: String,
    ): Checked<VerifiedGenesis, GenesisVerdict> {
        val parsed = when (val p = StatementCodec.parseStoredGenesisFrame(frame)) {
            is Checked.Ok -> p.value
            is Checked.Refused -> return Checked.Refused(GenesisVerdict.of(p.verdict))
        }
        val raw = parsed.raw
        if (raw.str("v") != "2") return Checked.Refused(GenesisVerdict.BAD_STATEMENT)
        if (!SignedFrame.signerIs(parsed.parts, signPub)) return Checked.Refused(GenesisVerdict.SIGNER_NOT_PINNED_KEY)
        if (!SignedFrame.signatureValid(crypto, parsed.parts)) return Checked.Refused(GenesisVerdict.BAD_SIGNATURE)
        val named = Bytes.fromB64Exact(raw.str("identityKey"), 32)
        if (named == null || !Bytes.ctEquals(named, identityPub)) return Checked.Refused(GenesisVerdict.IDENTITY_MISMATCH)
        if (raw.str("userId") != userId) return Checked.Refused(GenesisVerdict.USER_MISMATCH)
        if (raw.str("instanceId") != instanceId) return Checked.Refused(GenesisVerdict.INSTANCE_MISMATCH)
        if (personalVaultId != null && raw.str("personalVaultId") != personalVaultId) return Checked.Refused(GenesisVerdict.PERSONAL_VAULT_MISMATCH)
        val fields = GenesisFields(raw.str("userId"), raw.str("identityKey"), kemKey, raw.str("instanceId"), raw.str("personalVaultId"), raw.long("createdAt"))
        return Checked.Ok(VerifiedGenesis(fields, SignedFrame.hash(crypto, frame)))
    }

    /**
     * True when [frame] parses as a genesis, which only the version-3 template does (§5.1); a version-2 genesis, or
     * anything that does not parse, is false. It reads and verifies nothing else.
     */
    fun isVersion3(frame: ByteArray): Boolean = StatementCodec.parseFrame(frame, TrustPurpose.ACCOUNT_GENESIS) is Checked.Ok

    private inline fun verifyBound(
        crypto: CryptoProvider,
        frame: ByteArray,
        identityPub: ByteArray,
        ekSha256: ByteArray?,
        userId: String,
        instanceId: String,
        personalVaultId: String?,
        signerBound: (FrameParts) -> Boolean,
    ): Checked<VerifiedGenesis, GenesisVerdict> {
        val parsed = when (val p = StatementCodec.parseFrame(frame, TrustPurpose.ACCOUNT_GENESIS)) {
            is Checked.Ok -> p.value
            is Checked.Refused -> return Checked.Refused(GenesisVerdict.of(p.verdict))
        }
        val raw = parsed.raw
        // A filled post-quantum place is a newer version's genesis: decided with the parse, before the signer.
        if (raw.str("pqSig") != GenesisFields.PQ_SIG_NONE) return Checked.Refused(GenesisVerdict.NEEDS_NEWER_ANDVARI)
        // The helper is handed the key the context says signed (§2.4): the signer binds to it, then the signature.
        if (!signerBound(parsed.parts)) return Checked.Refused(GenesisVerdict.SIGNER_NOT_PINNED_KEY)
        if (!SignedFrame.signatureValid(crypto, parsed.parts)) return Checked.Refused(GenesisVerdict.BAD_SIGNATURE)
        // The field checks, one verdict each, in §2.4's order.
        val named = Bytes.fromB64Exact(raw.str("identityKey"), 32)
        if (named == null || !Bytes.ctEquals(named, identityPub)) return Checked.Refused(GenesisVerdict.IDENTITY_MISMATCH)
        // At unlock, `kemKey` is the hash of the seed-derived ML-KEM key (§5.4); the server holds no ek and checks the grammar only.
        if (ekSha256 != null) {
            val namedKem = Bytes.fromHexLower(raw.str("kemKey"))
            if (namedKem == null || ekSha256.size != 32 || !Bytes.ctEquals(namedKem, ekSha256)) return Checked.Refused(GenesisVerdict.IDENTITY_MISMATCH)
        }
        if (raw.str("userId") != userId) return Checked.Refused(GenesisVerdict.USER_MISMATCH)
        if (raw.str("instanceId") != instanceId) return Checked.Refused(GenesisVerdict.INSTANCE_MISMATCH)
        if (personalVaultId != null && raw.str("personalVaultId") != personalVaultId) return Checked.Refused(GenesisVerdict.PERSONAL_VAULT_MISMATCH)
        val fields = GenesisFields(raw.str("userId"), raw.str("identityKey"), raw.str("kemKey"), raw.str("instanceId"), raw.str("personalVaultId"), raw.long("createdAt"))
        return Checked.Ok(VerifiedGenesis(fields, SignedFrame.hash(crypto, frame)))
    }

    /**
     * The Ed25519 key that signed a genesis the caller ALREADY VERIFIED and stored: the frame's
     * `signerPub` (32 bytes), or null when [frame] does not parse as a genesis.
     *
     * This is the account's signing key as the server knows it (§4.1, spec 03 §17.2): the server
     * verified the genesis at registration ([verifyAtRegistration]) and kept the frame, and it hands this key to
     * [InstanceCard.verify] through [OperatorKeys], so that a card's `operatorSignKey` is compared with
     * the Ed25519 key itself and never through the X25519 `identityPub`, which a key shares with its
     * negation.
     *
     * It reads the key and verifies NOTHING: no signature, no signer binding, no field. So it is for a
     * stored frame only, never for one that just arrived, and its result is never the key to verify
     * that same frame against.
     */
    fun signerOf(frame: ByteArray): ByteArray? =
        StatementCodec.parseStoredGenesisFrame(frame).valueOrNull()?.parts?.signerPub
}
