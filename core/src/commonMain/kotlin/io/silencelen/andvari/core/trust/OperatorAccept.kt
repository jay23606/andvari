package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyFloor
import io.silencelen.andvari.core.crypto.KeyPairBytes

/**
 * Why an operator acceptance (purpose 0x0D, spec 01 §5.8) was refused, in the order [OperatorAccept.verify] checks.
 * On the wire every one of them is `400 bad_accept` (spec 03 §17.2).
 */
enum class OperatorAcceptVerdict(val code: String) {
    /** The §2 parse: see [FrameVerdict]. A frame of any other purpose code is `bad_frame`. */
    BAD_FRAME("bad_frame"),
    UNKNOWN_FORMAT("unknown_format"),
    NON_CANONICAL("non_canonical"),

    /** Canonical, but `v` is not 3, the literal is another purpose's, or the window rule fails. */
    BAD_STATEMENT("bad_statement"),

    /**
     * The signer is not byte-equal to all three keys: the statement's own `operatorSignKey`, the card's, and the key that
     * signed the genesis of the account the card names.
     */
    BAD_SIGNER("bad_signer"),

    /** The Ed25519 signature does not verify. */
    BAD_SIGNATURE("bad_signature"),

    /** `instanceId` is not the instance's. */
    INSTANCE_MISMATCH("instance_mismatch"),

    /** `seq` or `prev` is not the card's: the acceptance is for another position. */
    POSITION_MISMATCH("position_mismatch"),

    /** `operator` is not the account the card names. */
    OPERATOR_MISMATCH("operator_mismatch"),

    /** `issuedAt` is more than [OperatorAccept.SKEW_MS] ahead of the verifier's clock. */
    NOT_YET_VALID("not_yet_valid"),

    /** The verifier's clock is at or past `expiresAt`. */
    EXPIRED("expired"),
    ;

    companion object {
        internal fun of(v: FrameVerdict): OperatorAcceptVerdict = when (v) {
            FrameVerdict.BAD_FRAME -> BAD_FRAME
            FrameVerdict.UNKNOWN_FORMAT -> UNKNOWN_FORMAT
            FrameVerdict.NON_CANONICAL -> NON_CANONICAL
            FrameVerdict.BAD_STATEMENT -> BAD_STATEMENT
        }
    }
}

/**
 * An operator acceptance as its statement says it (spec 01 §5.1, version 3):
 * `{"v":3,"purpose":"operator-accept","instanceId":<uuid>,"seq":<int>,"prev":<hex64>,"operator":<uuid>,"operatorSignKey":<b64_32>,"issuedAt":<ms>,"expiresAt":<ms>}`.
 * [seq] and [prev] are the position the handover card will take (the stored head's `seq` plus one, and its hash);
 * [operatorSignKey] is the base64url of the Ed25519 key that signed [operator]'s genesis.
 */
data class OperatorAcceptFields(
    val instanceId: String,
    val seq: Long,
    val prev: String,
    val operator: String,
    val operatorSignKey: String,
    val issuedAt: Long,
    val expiresAt: Long,
)

/** An acceptance that passed [OperatorAccept.verify]. [hash] is `H(frame)`. */
class VerifiedOperatorAccept internal constructor(val fields: OperatorAcceptFields, val hash: String)

/**
 * The incoming operator's acceptance of the operator role (spec 01 §5.8, purpose 0x0D, version 3). A handover card is
 * stored only together with one, so whoever holds the operator key cannot make an account the operator without that
 * account's own signature.
 *
 * The frame has the layout of every signed statement ([SignedFrame]), with purpose code 0x0D in byte 4. The code is
 * not one of [TrustPurpose]: no verifier of those purposes splits a 0x0D frame (`bad_frame`), and [verify] refuses a
 * frame of any other code, so an acceptance never verifies as another statement and no other statement verifies as an
 * acceptance. The signed message `M` holds the purpose byte, as for every statement.
 */
object OperatorAccept {
    /** The purpose code in byte 4 of the frame. */
    const val PURPOSE_CODE = 0x0D

    /** The statement's `purpose` literal. */
    const val LITERAL = "operator-accept"

    /** The only template version. */
    const val VERSION = 3

    /** The longest window an acceptance may name: `expiresAt - issuedAt` at most 7 days. */
    const val WINDOW_MAX_MS = 604_800_000L

    /** How far ahead of the verifier's clock `issuedAt` may be (clock skew): five minutes. */
    const val SKEW_MS = 300_000L

    /**
     * Encode [accept] and sign it with [signer], the account's own Ed25519 pair (the one that signed its genesis). Refuses
     * (`IllegalArgumentException`) values outside the grammar or the window rule, and a signer whose public key is not
     * the statement's `operatorSignKey`.
     */
    fun sign(crypto: CryptoProvider, signer: KeyPairBytes, accept: OperatorAcceptFields): ByteArray {
        require(signer.publicKey.size == SignedFrame.SIGNER_BYTES) { "signer public key must be 32 bytes" }
        val named = runCatching { Bytes.fromB64(accept.operatorSignKey) }.getOrNull()
        require(named != null && Bytes.ctEquals(named, signer.publicKey)) { "an acceptance is signed by the key it names" }
        val statement = StatementCodec.encodeOperatorAccept(
            mapOf(
                "instanceId" to accept.instanceId, "seq" to accept.seq.toString(), "prev" to accept.prev, "operator" to accept.operator,
                "operatorSignKey" to accept.operatorSignKey, "issuedAt" to accept.issuedAt.toString(), "expiresAt" to accept.expiresAt.toString(),
            ),
        )
        KeyFloor.requireSigningKey(signer.privateKey)
        val sig = crypto.signDetached(signer.privateKey, SignedFrame.signedMessage(PURPOSE_CODE, signer.publicKey, statement))
        return SignedFrame.MAGIC + byteArrayOf(PURPOSE_CODE.toByte()) + signer.publicKey + sig + statement
    }

    /**
     * [frame] as the acceptance of the card that takes position ([seq], [prev]) on instance [instanceId] and names
     * [operator] with [operatorSignKey]; [genesisSignKey] is the key that signed the genesis of the account [operator]
     * names (null when it has none), [nowMs] the verifier's clock. The first failure is the verdict (spec 01 §5.8):
     * 1. the frame: shorter than the magic `bad_frame`, another magic `unknown_format`, a length outside 103..1125 or a
     *    purpose code other than 0x0D `bad_frame`; then the statement's parse ([StatementCodec.parseOperatorAccept]):
     *    `bad_frame`, `non_canonical`, `bad_statement` (`v` is 3, the literal, and the window rule);
     * 2. the signer is byte-equal to the statement's `operatorSignKey`, to [operatorSignKey] and to [genesisSignKey]
     *    (`bad_signer`);
     * 3. the signature (`bad_signature`);
     * 4. `instanceId` is [instanceId] (`instance_mismatch`); `seq` and `prev` are [seq] and [prev]
     *    (`position_mismatch`); `operator` is [operator] (`operator_mismatch`);
     * 5. `issuedAt <= nowMs + SKEW_MS` (`not_yet_valid`) and `nowMs < expiresAt` (`expired`).
     */
    fun verify(
        crypto: CryptoProvider,
        frame: ByteArray,
        instanceId: String,
        seq: Long,
        prev: String,
        operator: String,
        operatorSignKey: ByteArray,
        genesisSignKey: ByteArray?,
        nowMs: Long,
    ): Checked<VerifiedOperatorAccept, OperatorAcceptVerdict> {
        fun refuse(v: OperatorAcceptVerdict) = Checked.Refused(v)
        if (frame.size < SignedFrame.MAGIC.size) return refuse(OperatorAcceptVerdict.BAD_FRAME)
        if (!SignedFrame.hasMagic(frame)) return refuse(OperatorAcceptVerdict.UNKNOWN_FORMAT)
        if (frame.size < SignedFrame.STATEMENT_OFFSET + SignedFrame.MIN_STATEMENT_BYTES || frame.size > SignedFrame.MAX_FRAME_BYTES) {
            return refuse(OperatorAcceptVerdict.BAD_FRAME)
        }
        if ((frame[SignedFrame.HEADER_BYTES - 1].toInt() and 0xFF) != PURPOSE_CODE) return refuse(OperatorAcceptVerdict.BAD_FRAME)
        val signerPub = frame.copyOfRange(SignedFrame.HEADER_BYTES, SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES)
        val signature = frame.copyOfRange(SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES, SignedFrame.STATEMENT_OFFSET)
        val statement = frame.copyOfRange(SignedFrame.STATEMENT_OFFSET, frame.size)
        val raw = when (val p = StatementCodec.parseOperatorAccept(statement)) {
            is Checked.Ok -> p.value
            is Checked.Refused -> return refuse(OperatorAcceptVerdict.of(p.verdict))
        }
        // The signer: the key the statement names, the key the card names, and the key of the named account's genesis.
        val named = Bytes.fromB64(raw.str("operatorSignKey"))
        val signerHolds = Bytes.ctEquals(signerPub, named) &&
            operatorSignKey.size == SignedFrame.SIGNER_BYTES && Bytes.ctEquals(signerPub, operatorSignKey) &&
            genesisSignKey != null && genesisSignKey.size == SignedFrame.SIGNER_BYTES && Bytes.ctEquals(signerPub, genesisSignKey)
        if (!signerHolds) return refuse(OperatorAcceptVerdict.BAD_SIGNER)
        if (!crypto.signVerifyDetached(signerPub, signature, SignedFrame.signedMessage(PURPOSE_CODE, signerPub, statement))) {
            return refuse(OperatorAcceptVerdict.BAD_SIGNATURE)
        }
        if (raw.str("instanceId") != instanceId) return refuse(OperatorAcceptVerdict.INSTANCE_MISMATCH)
        if (raw.long("seq") != seq || raw.str("prev") != prev) return refuse(OperatorAcceptVerdict.POSITION_MISMATCH)
        if (raw.str("operator") != operator) return refuse(OperatorAcceptVerdict.OPERATOR_MISMATCH)
        val issuedAt = raw.long("issuedAt")
        val expiresAt = raw.long("expiresAt")
        if (issuedAt > nowMs + SKEW_MS) return refuse(OperatorAcceptVerdict.NOT_YET_VALID)
        if (nowMs >= expiresAt) return refuse(OperatorAcceptVerdict.EXPIRED)
        val fields = OperatorAcceptFields(raw.str("instanceId"), raw.long("seq"), raw.str("prev"), raw.str("operator"), raw.str("operatorSignKey"), issuedAt, expiresAt)
        return Checked.Ok(VerifiedOperatorAccept(fields, SignedFrame.hash(crypto, frame)))
    }
}
