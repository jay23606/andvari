package io.silencelen.andvari.core.crypto

import kotlinx.serialization.json.Json

/**
 * The canary (spec 04 section 4): the fixed blob that proves a recovery sheet opens what is sealed to its key. It keeps
 * its own older form, the X25519 sealed box to the X25519 part alone: it belongs to no member and holds no account's key.
 * It is kept apart from the recovery copy, which is sealed to both parts with the hybrid seal, so that nothing here can
 * seal anything but the canary's fixed payload.
 */
internal object Canary {
    private val json = Json { ignoreUnknownKeys = true }

    /** The canary blob sealed to [recoveryPub], the X25519 part of the recovery key. */
    fun seal(crypto: CryptoProvider, recoveryPub: ByteArray): ByteArray =
        Sealed.seal(crypto, recoveryPub, Escrow.canonicalPayload(Escrow.CANARY_USER_ID, Escrow.KEY_TYPE_CANARY, Escrow.CANARY_KEY, crypto))

    /** Opens [sealed] with the X25519 pair and proves it is the canary; throws [CryptoException] otherwise. */
    fun open(crypto: CryptoProvider, recoveryKeypair: KeyPairBytes, sealed: ByteArray) {
        val plaintext = Sealed.open(crypto, recoveryKeypair.publicKey, recoveryKeypair.privateKey, sealed)
        val payload = try {
            json.decodeFromString<EscrowPayload>(plaintext.decodeToString())
        } catch (e: Exception) {
            throw CryptoException("canary payload is not v1 JSON", e)
        }
        if (payload.v != 1 || payload.keyType != Escrow.KEY_TYPE_CANARY || payload.userId != Escrow.CANARY_USER_ID) {
            throw CryptoException("not the canary blob")
        }
        val key = Bytes.fromB64(payload.key)
        if (!key.contentEquals(Escrow.CANARY_KEY) || payload.sha256 != Bytes.toB64(crypto.sha256(key))) throw CryptoException("canary payload mismatch")
    }
}
