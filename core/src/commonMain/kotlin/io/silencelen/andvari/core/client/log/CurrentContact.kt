package io.silencelen.andvari.core.client.log

/**
 * What the contact book hands a vault-log host about one contact: the pinned identity key, its `compared` flag, the
 * record's ML-KEM key and the SHA-256 of the ML-KEM key that this device's own anchor covers, kept apart (a seal
 * compares them). A contact that must be linked again comes with neither key nor anchor, so the engine can say so
 * rather than "not a contact". A contact whose record names a key this build cannot check comes with neither key nor
 * anchor and [needsNewer] set, so the engine can say that instead. Each byte array is copied in and copied again on
 * every read.
 */
class CurrentContact(
    val identityPub: String,
    val compared: Boolean,
    ek: ByteArray? = null,
    anchorEkSha256: ByteArray? = null,
    val needsNewer: Boolean = false,
) {
    private val ekHeld: ByteArray? = ek?.copyOf()
    private val anchorHeld: ByteArray? = anchorEkSha256?.copyOf()

    /** The record's ML-KEM key (a fresh copy per read), or null. */
    val ek: ByteArray? get() = ekHeld?.copyOf()

    /** The SHA-256 of the ML-KEM key this device anchored (a fresh copy per read), or null. */
    val anchorEkSha256: ByteArray? get() = anchorHeld?.copyOf()
}
