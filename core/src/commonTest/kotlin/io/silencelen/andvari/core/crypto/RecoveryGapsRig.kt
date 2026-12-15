package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.trust.AssistedRecoveryFields
import io.silencelen.andvari.core.trust.SignedFrame

/*
 * Support for the recovery gap tests: no placeholder here. Frames are cut and signed by hand from the layout of spec 01
 * section 5.1 (magic, purpose code, signer, signature over M, statement), so that a test can put exactly ONE thing wrong
 * in an otherwise honest frame. Honest answers are made with the product's own signer and sealer, named in
 * RecoveryCopyTestSeam. Every API named here exists before the change.
 */

/** Signed frames made by hand (spec 01 section 5.1). */
internal object HandFrames {
    val MAGIC: ByteArray get() = byteArrayOf(0x61, 0x76, 0x73, 0x02)
    const val SIGNER_AT = 5
    const val SIGNATURE_AT = 37
    const val STATEMENT_AT = 101

    /** `magic || code || signerPub || Ed25519(M) || statement`, M as spec 01 section 5.1 writes it. */
    fun sign(crypto: CryptoProvider, signer: KeyPairBytes, code: Int, statement: ByteArray): ByteArray {
        val sig = crypto.signDetached(signer.privateKey, SignedFrame.signedMessage(code, signer.publicKey, statement))
        return MAGIC + byteArrayOf(code.toByte()) + signer.publicKey + sig + statement
    }

    fun statementText(frame: ByteArray): String = frame.copyOfRange(STATEMENT_AT, frame.size).decodeToString()

    /** [frame]'s statement, edited as text by [edit], signed again by [signer] under [code] (the frame's own code by default). */
    fun resigned(crypto: CryptoProvider, signer: KeyPairBytes, frame: ByteArray, code: Int = frame[4].toInt() and 0xFF, edit: (String) -> String = { it }): ByteArray =
        sign(crypto, signer, code, edit(statementText(frame)).encodeToByteArray())

    /** [frame] with its first four bytes replaced by [magic]. */
    fun withMagic(frame: ByteArray, magic: ByteArray): ByteArray = frame.copyOf().also { magic.copyInto(it, 0) }

    /** True when [frame]'s signature verifies over spec 01 section 5.1's M under its own signer. */
    fun signatureHolds(crypto: CryptoProvider, frame: ByteArray): Boolean {
        val signer = frame.copyOfRange(SIGNER_AT, SIGNATURE_AT)
        val statement = frame.copyOfRange(STATEMENT_AT, frame.size)
        return crypto.signVerifyDetached(signer, frame.copyOfRange(SIGNATURE_AT, STATEMENT_AT), SignedFrame.signedMessage(frame[4].toInt() and 0xFF, signer, statement))
    }
}

/**
 * One assisted-recovery request with everything around it (spec 04 section 7): the instance's sheet (the pinned card's
 * recovery key) and another sheet, two accounts, the request's keys and another request's, and the commit value. The
 * honest answer is [frame] sealed by [seal]; every test changes exactly one thing.
 */
internal class AnswerBench(val crypto: CryptoProvider) {
    val sheet = Sheet(crypto)
    val otherSheet = Sheet(crypto)
    val ann = CopyAccount(crypto, "ann@example.com")
    val bob = CopyAccount(crypto, "bob@example.com")
    val instanceId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    val otherInstanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    val requestId: String = Bytes.toB64(crypto.randomBytes(16))
    val otherRequestId: String = Bytes.toB64(crypto.randomBytes(16))
    val req = requestKeys()
    val otherReq = requestKeys()
    val commit: ByteArray = crypto.randomBytes(32)
    val issuedAt = 1_794_000_000_000L

    fun requestKeys(): RequestKeys =
        RequestKeys(crypto.boxKeypairFromSeed(crypto.randomBytes(32)), MlKem768.keypairFromSeed(crypto, crypto.randomBytes(64)))

    /** Request keys put together from parts, any of them wrong. */
    fun keys(rPub: ByteArray = req.rPub, rSec: ByteArray = req.rSec, rKem: ByteArray = req.rKem, rKemSecret: ByteArray = req.rKemSecret): RequestKeys =
        RequestKeys(KeyPairBytes(rPub, rSec), KeyPairBytes(rKem, rKemSecret))

    /** The version-3 answer statement (spec 04 section 7 step 3 item 4), signed by [signer]; the honest one by default. */
    fun frame(
        signer: KeyPairBytes = sheet.signer, instance: String = instanceId, userId: String = ann.userId, request: String = requestId,
        requestKey: ByteArray = req.rPub, uvk: ByteArray = ann.uvk, email: String = ann.emailNorm,
    ): ByteArray = RecoveryCopyTestSeam.signAnswer(
        crypto, signer, AssistedRecoveryFields(instance, userId, request, Bytes.toB64(requestKey), uvk, issuedAt, email, commit),
    )

    /** The same answer in the version-2 statement (no address, no commit value), signed by [signer]. */
    fun v2Frame(signer: KeyPairBytes = sheet.signer): ByteArray = RecoveryCopyTestSeam.signAnswer(
        crypto, signer, AssistedRecoveryFields(instanceId, ann.userId, requestId, Bytes.toB64(req.rPub), ann.uvk, issuedAt),
    )

    /** [frame] sealed as an answer to [to] with the product's sealer: the sealed part (the seal without its id byte). */
    fun seal(frame: ByteArray, to: RequestKeys = req): ByteArray =
        (RecoveryCopyTestSeam.sealAnswer(crypto, to.rPub, to.rKem, frame) as? CopySeal.Blob)?.blob ?: error("test bench: the answer was not sealed")

    /** The device's open of [part], every input the honest one unless a test names it. */
    fun open(
        with: CryptoProvider, part: ByteArray, version: String = "4", r: RequestKeys = req, pin: String = sheet.fp,
        servedEkSha256: ByteArray = sheet.ekSha256.copyOf(), instance: String = instanceId, request: String = requestId,
        typed: String = ann.emailNorm, identity: IdentityCheck = ann.identity, userId: String? = null,
    ): AnswerOpen = RecoveryCopyTestSeam.openAnswer(with, r, version, part, pin, servedEkSha256, instance, request, typed, identity, userId)
}
