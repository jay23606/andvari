package io.silencelen.andvari.core.client.passkey

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.P256PrivateKey
import io.silencelen.andvari.core.crypto.P256PublicKey
import io.silencelen.andvari.core.crypto.P256Spki
import io.silencelen.andvari.core.crypto.passkey.AttestedCredentialData
import io.silencelen.andvari.core.crypto.passkey.AuthenticatorData
import io.silencelen.andvari.core.crypto.passkey.Cbor
import io.silencelen.andvari.core.crypto.passkey.CborValue
import io.silencelen.andvari.core.crypto.passkey.ClientData
import io.silencelen.andvari.core.crypto.passkey.CoseKey

/**
 * What the authenticator needs of a stored passkey to sign with it: the credential id, the relying party id it was
 * made for (compared exactly, never normalised), the user handle, the private key as P-256 PKCS#8 DER, and the
 * COSE algorithm (only ES256, -7, is used). The caller maps its own vault record onto this; nothing here reads or
 * writes the vault. [wipe] zeroes this copy of the private key.
 *
 * The constructor is the one place a credential id's size is checked: it must be 1 to
 * [PasskeyAuthenticator.MAX_CREDENTIAL_ID] bytes, or it throws [IllegalArgumentException]. So no record with an empty
 * id exists, and an empty entry in an allow or exclude list can match none. A caller whose stored record breaks this
 * leaves that record out.
 */
class PasskeyKeyRecord(credentialId: ByteArray, val rpId: String, userHandle: ByteArray, privateKeyPkcs8: ByteArray, val alg: Long) {
    init {
        require(credentialId.size in 1..PasskeyAuthenticator.MAX_CREDENTIAL_ID) { "a credential id is 1 to 1023 bytes" }
    }

    private val id: ByteArray = credentialId.copyOf()
    private val handle: ByteArray = userHandle.copyOf()
    private val pkcs8: ByteArray = privateKeyPkcs8.copyOf()

    val credentialId: ByteArray get() = id.copyOf()
    val userHandle: ByteArray get() = handle.copyOf()

    /** A copy of the private key; the caller wipes it once it has sealed or used it. */
    fun privateKeyPkcs8(): ByteArray = pkcs8.copyOf()

    internal fun hasId(other: ByteArray): Boolean = id.contentEquals(other)

    internal fun userHandleBytes(): ByteArray = handle.copyOf()

    internal fun readKey(): P256PrivateKey? {
        val copy = pkcs8.copyOf()
        try {
            return P256.fromPkcs8(copy)
        } finally {
            copy.fill(0)
        }
    }

    fun wipe() {
        pkcs8.fill(0)
    }
}

/** One entry of a creation request's pubKeyCredParams. */
class PublicKeyCredentialParam(val type: String, val alg: Long)

/** Why a request was refused before anything was made or signed. */
enum class PasskeyRequestFault {
    /** The request names no relying party id: [PasskeyAuthenticator.create] and [PasskeyAuthenticator.get] alike. */
    RP_ID_EMPTY,

    /** The user handle is not 1 to 64 bytes. */
    USER_HANDLE_SIZE,

    /** The client data hash is not 32 bytes (SHA-256). */
    CLIENT_DATA_HASH_SIZE,

    /** The relying party id is not a plain site name, as the vault keeps one. */
    RP_ID_NOT_PLAIN,
}

/**
 * A request to create a passkey, as the platform hands it over. [clientDataHash] is SHA-256 of the client data JSON
 * ([ClientData.hash] makes it when the caller holds the JSON itself). [userVerified] is true only when the person
 * was verified for THIS request (a biometric, the device's code, the quick-unlock PIN, or the master password given
 * for it); an open vault alone is presence, not verification.
 */
class PasskeyCreateRequest(
    val rpId: String,
    val rpName: String?,
    userHandle: ByteArray,
    val userName: String,
    val userDisplayName: String?,
    pubKeyCredParams: List<PublicKeyCredentialParam>,
    excludeCredentials: List<ByteArray>,
    clientDataHash: ByteArray,
    val userVerified: Boolean,
) {
    internal val userHandle: ByteArray = userHandle.copyOf()
    internal val pubKeyCredParams: List<PublicKeyCredentialParam> = pubKeyCredParams.toList()
    internal val excludeCredentials: List<ByteArray> = excludeCredentials.map { it.copyOf() }
    internal val clientDataHash: ByteArray = clientDataHash.copyOf()
}

sealed class PasskeyCreateOutcome {
    /**
     * A new passkey. [record] holds its credential id (16 random bytes), the request's rpId and user handle, the new
     * key as PKCS#8 and alg -7: the caller stores it, with the request's names, and wipes the record afterwards.
     * [attestationObject] is CBOR {fmt: "none", attStmt: {}, authData: [authenticatorData]}.
     */
    class Created internal constructor(
        val record: PasskeyKeyRecord,
        val publicKey: P256PublicKey,
        authenticatorData: ByteArray,
        attestationObject: ByteArray,
    ) : PasskeyCreateOutcome() {
        private val authData: ByteArray = authenticatorData.copyOf()
        private val attObj: ByteArray = attestationObject.copyOf()

        val authenticatorData: ByteArray get() = authData.copyOf()
        val attestationObject: ByteArray get() = attObj.copyOf()

        /** The public key as X.509 SubjectPublicKeyInfo DER (what getPublicKey() answers). */
        fun publicKeySpki(): ByteArray = PasskeyAuthenticator.spki(publicKey)
    }

    /** The request does not offer ES256 (type "public-key", alg -7): WebAuthn's NotSupportedError. */
    object NotSupported : PasskeyCreateOutcome()

    /** One of the caller's records for this rpId is in the exclude list: WebAuthn's InvalidStateError. */
    object Excluded : PasskeyCreateOutcome()

    class Invalid internal constructor(val fault: PasskeyRequestFault) : PasskeyCreateOutcome()
}

/**
 * A request to sign in with a passkey. An empty [allowCredentials] means any discoverable passkey for [rpId].
 * [clientDataHash] and [userVerified] are as in [PasskeyCreateRequest].
 */
class PasskeyGetRequest(val rpId: String, allowCredentials: List<ByteArray>, clientDataHash: ByteArray, val userVerified: Boolean) {
    internal val allowCredentials: List<ByteArray> = allowCredentials.map { it.copyOf() }
    internal val clientDataHash: ByteArray = clientDataHash.copyOf()
}

sealed class PasskeyGetOutcome {
    /** An assertion: [signature] is ES256 in DER over authenticatorData ‖ clientDataHash. */
    class Signed internal constructor(
        credentialId: ByteArray,
        authenticatorData: ByteArray,
        signature: ByteArray,
        userHandle: ByteArray,
    ) : PasskeyGetOutcome() {
        private val id = credentialId.copyOf()
        private val authData = authenticatorData.copyOf()
        private val sig = signature.copyOf()
        private val handle = userHandle.copyOf()

        val credentialId: ByteArray get() = id.copyOf()
        val authenticatorData: ByteArray get() = authData.copyOf()
        val signature: ByteArray get() = sig.copyOf()
        val userHandle: ByteArray get() = handle.copyOf()
    }

    /**
     * The chosen record may not answer this request: its rpId is not exactly the request's, it is not in a non-empty
     * allow list, or its algorithm is not ES256. Nothing was signed.
     */
    object NotAllowed : PasskeyGetOutcome()

    /** The record's private key cannot be read (not P-256 PKCS#8, or its halves do not match). Nothing was signed. */
    object UnusableKey : PasskeyGetOutcome()

    class Invalid internal constructor(val fault: PasskeyRequestFault) : PasskeyGetOutcome()
}

/**
 * The passkey authenticator of every platform: it makes a credential for a creation request and signs a sign-in
 * request with a record the caller passes. It stores nothing; the caller keeps the records, chooses which ones to
 * pass (the personal vault only, duplicates removed), and calls only after the person pressed andvari's own prompt
 * for this request, which is why UP is always set. The rules (spec 08): ES256 only; UV only when the person was
 * verified for the request; BE always, and BS always but at a creation whose caller says the passkey is not backed up
 * yet; AT at creation only; the counter is always 0; attestation "none"; the one AAGUID [AAGUID]; a record is signed
 * with only for a request whose rpId equals its own exactly.
 */
object PasskeyAuthenticator {
    const val ALG_ES256 = -7L
    const val CREDENTIAL_ID_BYTES = 16
    const val MAX_USER_HANDLE = 64

    /** The longest credential id a record may hold, in bytes (WebAuthn's limit). */
    const val MAX_CREDENTIAL_ID = 1023
    private const val PUBLIC_KEY = "public-key"

    private val aaguid: ByteArray = Bytes.fromHexLower("6d7d2a6603b5451a8df2548cef2f342a")!!

    /** 6d7d2a66-03b5-451a-8df2-548cef2f342a, the same on every platform. */
    val AAGUID: ByteArray get() = aaguid.copyOf()

    /**
     * Makes a new passkey for [request], or declines. [existing] are the caller's records (any rpId); one whose rpId
     * equals the request's and whose credential id is in the exclude list declines the creation.
     *
     * The request's rpId must ALREADY have been checked against the calling origin or app by the platform that
     * calls this (the browser or the operating system's credential service). Nothing here checks it: the
     * authenticator trusts its caller for which site is asking, and only refuses an empty rpId.
     *
     * [backedUp] false leaves the BS flag out of the new passkey's authenticator data (BE stays set): for a caller that
     * answers the site before the server holds the passkey.
     */
    fun create(crypto: CryptoProvider, request: PasskeyCreateRequest, existing: List<PasskeyKeyRecord>, backedUp: Boolean = true): PasskeyCreateOutcome {
        precheck(request, existing)?.let { return it }
        return make(request, crypto.randomBytes(CREDENTIAL_ID_BYTES), P256.generate(), backedUp)
    }

    /** [create] with a given credential id and key, for known-answer tests. The key is wiped. */
    internal fun create(
        request: PasskeyCreateRequest,
        existing: List<PasskeyKeyRecord>,
        credentialId: ByteArray,
        key: P256PrivateKey,
        backedUp: Boolean = true,
    ): PasskeyCreateOutcome {
        precheck(request, existing)?.let {
            key.wipe()
            return it
        }
        return make(request, credentialId, key, backedUp)
    }

    private fun precheck(request: PasskeyCreateRequest, existing: List<PasskeyKeyRecord>): PasskeyCreateOutcome? {
        if (request.rpId.isEmpty()) return PasskeyCreateOutcome.Invalid(PasskeyRequestFault.RP_ID_EMPTY)
        if (request.userHandle.size !in 1..MAX_USER_HANDLE) return PasskeyCreateOutcome.Invalid(PasskeyRequestFault.USER_HANDLE_SIZE)
        if (request.clientDataHash.size != 32) return PasskeyCreateOutcome.Invalid(PasskeyRequestFault.CLIENT_DATA_HASH_SIZE)
        // WebAuthn's order: the algorithm first, then the exclude list.
        if (request.pubKeyCredParams.none { it.type == PUBLIC_KEY && it.alg == ALG_ES256 }) return PasskeyCreateOutcome.NotSupported
        val excluded = existing.any { r -> r.rpId == request.rpId && request.excludeCredentials.any { r.hasId(it) } }
        if (excluded) return PasskeyCreateOutcome.Excluded
        return null
    }

    private fun make(request: PasskeyCreateRequest, credentialId: ByteArray, key: P256PrivateKey, backedUp: Boolean): PasskeyCreateOutcome {
        try {
            val publicKey = key.publicKey
            val attested = AttestedCredentialData(aaguid, credentialId, CoseKey.encodeEs256(publicKey))
            val flags = AuthenticatorData.FLAG_UP or AuthenticatorData.FLAG_BE or AuthenticatorData.FLAG_AT or
                (if (backedUp) AuthenticatorData.FLAG_BS else 0) or
                (if (request.userVerified) AuthenticatorData.FLAG_UV else 0)
            val authData = AuthenticatorData.build(AuthenticatorData.rpIdHash(request.rpId), flags, 0, attested)
            val attestation = Cbor.encode(
                CborValue.Map(
                    listOf(
                        CborValue.Text("fmt") to CborValue.Text("none"),
                        CborValue.Text("attStmt") to CborValue.Map(emptyList()),
                        CborValue.Text("authData") to CborValue.Bytes(authData),
                    ),
                ),
            )
            val pkcs8 = key.pkcs8()
            val record = try {
                PasskeyKeyRecord(credentialId, request.rpId, request.userHandle, pkcs8, ALG_ES256)
            } finally {
                pkcs8.fill(0)
            }
            return PasskeyCreateOutcome.Created(record, publicKey, authData, attestation)
        } finally {
            key.wipe()
        }
    }

    /**
     * The records of [records] that may answer [request], in the caller's order: rpId exactly the request's, alg
     * ES256, and, when the allow list is not empty, a credential id on it. The person picks one of these.
     */
    fun candidates(request: PasskeyGetRequest, records: List<PasskeyKeyRecord>): List<PasskeyKeyRecord> =
        records.filter { allowed(request, it) }

    /**
     * Signs [request] with [chosen], after checking again that [chosen] may answer it ([candidates]).
     *
     * As in [create], the request's rpId must ALREADY have been checked against the calling origin or app by the
     * platform that calls this; nothing here checks it. An empty rpId is [PasskeyGetOutcome.Invalid] with
     * [PasskeyRequestFault.RP_ID_EMPTY], the same answer [create] gives, since it is a malformed request rather than
     * a record that does not match. A signature the platform answers that is not strict DER throws
     * [IllegalStateException] with a fixed message; the key is wiped all the same.
     */
    fun get(request: PasskeyGetRequest, chosen: PasskeyKeyRecord): PasskeyGetOutcome =
        get(request, chosen) { key, message -> key.sign(message) }

    /** [get] with the signing step given, so a test can stand in a platform that answers a malformed signature. */
    internal fun get(request: PasskeyGetRequest, chosen: PasskeyKeyRecord, sign: (P256PrivateKey, ByteArray) -> ByteArray): PasskeyGetOutcome {
        if (request.rpId.isEmpty()) return PasskeyGetOutcome.Invalid(PasskeyRequestFault.RP_ID_EMPTY)
        if (request.clientDataHash.size != 32) return PasskeyGetOutcome.Invalid(PasskeyRequestFault.CLIENT_DATA_HASH_SIZE)
        if (!allowed(request, chosen)) return PasskeyGetOutcome.NotAllowed
        val key = chosen.readKey() ?: return PasskeyGetOutcome.UnusableKey
        try {
            val flags = AuthenticatorData.FLAG_UP or AuthenticatorData.FLAG_BE or AuthenticatorData.FLAG_BS or
                (if (request.userVerified) AuthenticatorData.FLAG_UV else 0)
            val authData = AuthenticatorData.build(AuthenticatorData.rpIdHash(chosen.rpId), flags, 0, null)
            val signature = sign(key, ClientData.signedBytes(authData, request.clientDataHash))
            return PasskeyGetOutcome.Signed(chosen.credentialId, authData, signature, chosen.userHandleBytes())
        } finally {
            key.wipe()
        }
    }

    private fun allowed(request: PasskeyGetRequest, record: PasskeyKeyRecord): Boolean =
        record.rpId == request.rpId &&
            record.alg == ALG_ES256 &&
            (request.allowCredentials.isEmpty() || request.allowCredentials.any { record.hasId(it) })

    /**
     * X.509 SubjectPublicKeyInfo DER of a P-256 key: the fixed id-ecPublicKey/prime256v1 header, then 04 || x || y
     * ([P256Spki], whose reader takes exactly this shape back).
     */
    internal fun spki(key: P256PublicKey): ByteArray = P256Spki.write(key)
}
