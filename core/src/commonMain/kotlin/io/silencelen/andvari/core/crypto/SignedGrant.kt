package io.silencelen.andvari.core.crypto

/**
 * The §1.4 verdict codes for a vault grant (security review 2026-10, root cause A, branch A6). The wire [code] is shared
 * with the web twin and pinned by `spec/test-vectors/sharedgrant-v2.json`. [anomaly] verdicts raise the "the server may
 * be misbehaving — tell your admin" notice. The account still records [VK_MISMATCH] when a key it holds contradicts the
 * key this device remembers for that vault; grants themselves are opened by `trust.VaultGrant`.
 */
enum class GrantVerdict(val code: String, val anomaly: Boolean) {
    /** Step 12: every check passed; the key is adopted. */
    ADOPT("adopt", false),

    /** Step 1: the sealed blob's first byte names no algorithm this build opens, or it has none ([Sealed]): a newer andvari's form. */
    NEEDS_NEWER_ANDVARI("needs_newer_andvari", false),

    /** Step 1: the seal does not open under our identity key (ignore the field, log). */
    UNOPENABLE("unopenable", false),

    /** Step 2: not a v2 frame, or not purpose `vault-grant`. */
    BAD_FRAME("bad_frame", false),

    /** Step 3: the statement is not its canonical encoding. */
    NON_CANONICAL("non_canonical", false),

    /** Step 4: `v != 2`, a purpose literal that is not the code's, or `from == to`. */
    BAD_STATEMENT("bad_statement", false),

    /** Step 5: `to` is not this account, or `toKey` is not our seed-derived identity key. */
    MISADDRESSED("misaddressed", true),

    /** Step 6: the statement names another vault than the grant row it arrived on. */
    VAULT_MISMATCH("vault_mismatch", true),

    /** Step 7: the named sender is not pinned here, or the pin is not current on this device. Not adopted. */
    PENDING_INVITATION("pending_invitation", false),

    /** Step 8: the signer key does not map to the pinned identity of the NAMED sender. */
    SIGNER_NOT_PINNED_KEY("signer_not_pinned_key", true),

    /** Step 9: the signature does not verify. */
    BAD_SIGNATURE("bad_signature", true),

    /** Step 10: the vault key is not 32 bytes (unreachable through the strict parse; kept for the table). */
    BAD_VK("bad_vk", false),

    /** Step 11: a valid grant carries a different key than the one held from our own UVK wrap; ours is kept. */
    VK_MISMATCH("vk_mismatch", true),
}

/**
 * The signed frame of a `vault-grant` statement (spec 01 §6). Grants are sealed and opened only by `trust.VaultGrant`
 * with the hybrid seal; the frame builder stays for the vector tools and tests that build a frame to seal.
 */
object SignedGrant {
    /** Build the signed frame (no seal). Core-internal callers sign with the account's joint key. */
    fun buildFrame(crypto: CryptoProvider, signer: KeyPairBytes, statement: Statement.VaultGrant): ByteArray =
        SignedStatement.build(crypto, signer, statement)
}
