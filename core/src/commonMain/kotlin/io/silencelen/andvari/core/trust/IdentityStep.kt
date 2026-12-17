package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes

/**
 * The operator account's identity step (purpose 0x0B, spec 01 §5.7): the one statement by which the operator account of
 * an instance whose card 0 names it, and whose stored genesis is version 2, binds its ML-KEM key. The one
 * implementation for its three readers: the command makes it with [sign] and runs its own frame through [checkAtOpen]
 * before it sends it (§5.7.1 step 4), every open of a version-2 genesis checks it with [checkAtOpen] (§5.7.2 steps 6 to
 * 9), and the server with [checkAtServer] (§5.7.4).
 *
 * The code is not a [TrustPurpose]: the generic split ([SignedFrame.split]) refuses a 0x0B frame as `bad_frame`, so a
 * step never passes as any other purpose. [SignedFrame.splitCode] makes the frame checks of [SignedFrame.split], and
 * [StatementCodec.parseIdentityStep] the statement checks. The statement is
 * `{"v":3,"purpose":"identity-step","userId":...,"identityKey":...,"kemKey":...,"pqSig":"none","genesisHash":...,"issuedAt":...}`.
 */
object IdentityStep {
    const val CODE = 0x0B
    const val LITERAL = "identity-step"
    const val VERSION = 3

    /** A filled `pqSig` (§5.7.2 step 6). */
    const val NEEDS_NEWER_ANDVARI = "needs_newer_andvari"

    /** The signer is not the seed's Ed25519 key and the naming card's `operatorSignKey` (§5.7.2 step 7). */
    const val SIGNER_NOT_PINNED_KEY = "signer_not_pinned_key"

    /** The signature does not verify over M (§5.7.2 step 8). */
    const val BAD_SIGNATURE = "bad_signature"

    /** The step names another genesis, account or key (§5.7.2 step 9), or is not the kept step (step 10). */
    const val IDENTITY_MISMATCH = "identity_mismatch"

    /** The statement text of a step with these values, keys in the template's order. */
    fun statement(userId: String, identityKeyB64: String, kemKeyHex: String, genesisHash: String, issuedAt: Long): ByteArray =
        StatementCodec.encodeIdentityStep(
            mapOf(
                "userId" to userId, "identityKey" to identityKeyB64, "kemKey" to kemKeyHex, "pqSig" to GenesisFields.PQ_SIG_NONE,
                "genesisHash" to genesisHash, "issuedAt" to issuedAt.toString(),
            ),
        )

    /** The step frame over [statement] ([IdentityStep.statement]), signed under 0x0B by [signer], the account's joint Ed25519 key. */
    fun sign(crypto: CryptoProvider, signer: KeyPairBytes, statement: ByteArray): ByteArray = SignedFrame.signCode(crypto, signer, CODE, statement)

    /** A step frame whose frame and statement parse; NOT verified. */
    class Parsed internal constructor(internal val parts: SignedFrame.CodeParts, internal val raw: RawStatement) {
        fun str(name: String): String = raw.str(name)
    }

    /**
     * §5.7.2 step 6: the frame (§5.1 step 1 with 0x0B as the expected purpose: `bad_frame`, `unknown_format`) and the
     * statement ([StatementCodec.parseIdentityStep]). The verdict is its code.
     */
    fun parse(frame: ByteArray): Checked<Parsed, String> {
        val parts = when (val p = SignedFrame.splitCode(frame, CODE)) {
            is Checked.Ok -> p.value
            is Checked.Refused -> return Checked.Refused(p.verdict.code)
        }
        return when (val r = StatementCodec.parseIdentityStep(parts.statement)) {
            is Checked.Ok -> Checked.Ok(Parsed(parts, r.value))
            is Checked.Refused -> r
        }
    }

    /**
     * §5.7.2 steps 6 to 9 at an open, in order; the first failure is the verdict. [signPub] and [identityPub] are the
     * keys derived from the identity seed at this open, [kemKeyHex] the hex of SHA-256 over the seed's ML-KEM key,
     * [operatorSignKeys] the `operatorSignKey` of every pair this device holds that names the account, [genesisFrame]
     * the served genesis, [userId] the session's. On success, the parsed step.
     */
    fun checkAtOpen(
        crypto: CryptoProvider,
        frame: ByteArray,
        signPub: ByteArray,
        identityPub: ByteArray,
        kemKeyHex: String,
        operatorSignKeys: List<ByteArray>,
        genesisFrame: ByteArray,
        userId: String,
    ): Checked<Parsed, String> {
        val step = when (val p = parse(frame)) {
            is Checked.Ok -> p.value
            is Checked.Refused -> return p
        }
        val signer = step.parts.signerPub
        if (!Bytes.ctEquals(signer, signPub) || operatorSignKeys.none { it.size == signer.size && Bytes.ctEquals(it, signer) }) {
            return Checked.Refused(SIGNER_NOT_PINNED_KEY)
        }
        if (!runCatching { SignedFrame.signatureValid(crypto, CODE, step.parts) }.getOrDefault(false)) return Checked.Refused(BAD_SIGNATURE)
        if (step.str("genesisHash") != SignedFrame.hash(crypto, genesisFrame) || step.str("userId") != userId ||
            step.str("identityKey") != Bytes.toB64(identityPub) || step.str("kemKey") != kemKeyHex
        ) {
            return Checked.Refused(IDENTITY_MISMATCH)
        }
        return Checked.Ok(step)
    }

    /**
     * The `identityKey` and `kemKey` (32 bytes each) a STORED step names, from which the server makes the account's ID
     * once the step is stored (spec 03 §18.6); null when [frame] does not parse. It verifies nothing: the server checked
     * the step when it stored it ([checkAtServer]).
     */
    fun storedIdentityAndKemKey(frame: ByteArray): Pair<ByteArray, ByteArray>? {
        val step = parse(frame).valueOrNull() ?: return null
        val identityKey = Bytes.fromB64Exact(step.str("identityKey"), 32) ?: return null
        val kemKey = Bytes.fromHexLower(step.str("kemKey"))?.takeIf { it.size == 32 } ?: return null
        return identityKey to kemKey
    }

    /**
     * §5.7.4 (3), the server's check, which holds no seed: the frame and the statement parse; the signer is byte for
     * byte one of [operatorSignKeys] (the `operatorSignKey` of every stored card naming the account) AND its X25519
     * image is [storedIdentityPub], so a step validly signed under the negated key is refused; the signature;
     * `genesisHash` is H([storedGenesisFrame]); `userId` is [userId]; `identityKey` is [storedIdentityPub]. It cannot check
     * `kemKey`. True only for a good step, never a throw.
     */
    fun checkAtServer(
        crypto: CryptoProvider,
        frame: ByteArray,
        storedIdentityPub: ByteArray,
        operatorSignKeys: List<ByteArray>,
        storedGenesisFrame: ByteArray,
        userId: String,
    ): Boolean = runCatching {
        val step = parse(frame).valueOrNull() ?: return false
        val signer = step.parts.signerPub
        if (operatorSignKeys.none { it.size == signer.size && Bytes.ctEquals(it, signer) }) return false
        if (!SignedFrame.signerMapsTo(crypto, step.parts, storedIdentityPub)) return false
        if (!SignedFrame.signatureValid(crypto, CODE, step.parts)) return false
        step.str("genesisHash") == SignedFrame.hash(crypto, storedGenesisFrame) && step.str("userId") == userId &&
            step.str("identityKey") == Bytes.toB64(storedIdentityPub)
    }.getOrDefault(false)
}
