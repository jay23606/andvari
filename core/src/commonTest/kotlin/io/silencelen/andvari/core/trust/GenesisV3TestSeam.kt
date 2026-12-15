package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.EscrowOpened
import io.silencelen.andvari.core.crypto.EscrowVerdict
import io.silencelen.andvari.core.crypto.IdentityCheck
import io.silencelen.andvari.core.crypto.KeyPairBytes

/*
 * THE SEAM OF THE VERSION-3 GENESIS TESTS (core): the ONE file of the core tests that names an API before it exists
 * (spec 01 §5.1 "Version-3 templates for F3", §5.4, §5.6; spec 01 §5 and §5.6, the account ID as the short form of F3;
 * spec 04 §4 step 2, the operator's anchor). The account ID and the escrow anchor move to F3 here, together, because the
 * operator's tool can compute an account's F3 only from that account's version-3 genesis (`kemKey`): there is never an
 * anchor of either form.
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds or changes. Whoever builds it replaces the RIGHT-HAND
 * SIDE of a placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it
 * must MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - Nothing here hashes, re-encodes, trims or re-checks a key, a frame or a field before it reaches the product.
 * - The lists below (the files allowed to name a thing) are closed. A file added to one is a change of the tests, and needs
 *   a written security review like any assertion; renaming a listed file is an alignment.
 * - The refusal mapping catches exactly one product type. Never widen it to `Exception` or `Throwable`: an unexpected
 *   exception must reach the test and fail it.
 */

/** What reading an account's ID came to. */
sealed interface AccountIdOutcome {
    class Value(val accountId: String) : AccountIdOutcome

    /** A named refusal: the product's own type (simple name) and message, so a test can prove two refusals are one. */
    class Refused(val refusalType: String, val message: String?) : AccountIdOutcome
}

/**
 * The parts of an operator's identity file (the escrow download) that a test hands the shared openers: the account's
 * sealed identity seed and X25519 key as the download carries them, and the account's STORED genesis frame in base64url
 * as `users.genesis` holds it, or null for a download that carries none. A test value, not a product type: the seam
 * makes the product's identity check from it.
 */
class IdentityFileParts(val encryptedIdentitySeedB64: String, val identityPubB64: String, val genesisB64: String?)

/** What asking for the genesis' `kemKey` of an ML-KEM key came to. */
sealed interface KemKeyOutcome {
    class Value(val kemKey: String) : KemKeyOutcome

    /** A named refusal: the product's own type (simple name) and message, so a test can prove several refusals are one. */
    class Refused(val refusalType: String, val message: String?) : KemKeyOutcome
}

internal object GenesisV3TestSeam {

    // ------------------------------------------------------------------ the genesis fields

    /**
     * PLACEHOLDER G1: the fields of a version-3 genesis, as the registration fills them: [kemKeyHex] is
     * `hexLower(SHA-256(ek))` of the account's ML-KEM-768 key, and `pqSig` is the empty place (`"none"`), which this
     * entry does not name because no caller may choose another value. If the real type carries `pqSig` as a field, it is
     * set to `"none"` here by its default, never by a value a test hands in.
     */
    fun fields(userId: String, identityKeyB64: String, kemKeyHex: String, instanceId: String, personalVaultId: String, createdAt: Long): GenesisFields =
        GenesisFields(userId, identityKeyB64, kemKeyHex, instanceId, personalVaultId, createdAt)

    /** PLACEHOLDER G2: the `kemKey` text a genesis' fields carry (64 lowercase hex), as the verifiers hand it out. */
    fun kemKeyOfFields(fields: GenesisFields): String = fields.kemKey

    /**
     * PLACEHOLDER G3: the product's ONE way from an account's ML-KEM-768 encapsulation key to the genesis' `kemKey` text:
     * `hexLower(SHA-256(ek))`, refusing an [ek] that is not exactly 1,184 bytes or fails `MlKem768.ekPasses` (FIPS 203
     * §7.2), so that no genesis ever names a key no engine may encapsulate to. The registration makes its genesis'
     * `kemKey` through this call and no other (source guard: [KEM_KEY_FOR_EK_CALL]).
     */
    fun kemKeyForEk(crypto: CryptoProvider, ek: ByteArray): String = AccountGenesis.kemKeyOf(crypto, ek)

    /** PLACEHOLDER N1: the call [kemKeyForEk] makes, as it is written in the registration's source (`WireOnboarding.kt`). */
    const val KEM_KEY_FOR_EK_CALL = "AccountGenesis.kemKeyOf"

    /**
     * The outcome of [kemKeyForEk]. PLACEHOLDER R1: the product's ONE refusal of an ek that fails the FIPS 203 check
     * (`IllegalArgumentException`, which is what this package's builders throw when a caller breaks their contract).
     * If the change gives that refusal a type of its own, name that type here instead; never widen.
     */
    fun kemKeyOutcome(crypto: CryptoProvider, ek: ByteArray): KemKeyOutcome = try {
        KemKeyOutcome.Value(kemKeyForEk(crypto, ek))
    } catch (e: IllegalArgumentException) { // PLACEHOLDER R1
        KemKeyOutcome.Refused(e::class.simpleName ?: "?", e.message)
    }

    // ------------------------------------------------------------------ signing and the three readers

    /** EXISTS TODAY (G4): the registration's one signer of the genesis. After the change it writes version 3 only. */
    fun sign(crypto: CryptoProvider, signer: KeyPairBytes, fields: GenesisFields): ByteArray = AccountGenesis.sign(crypto, signer, fields)

    /**
     * PLACEHOLDER G5: the genesis check every unlock makes (spec 01 §5.4), with the SHA-256 of the ML-KEM key the opened
     * seed derives ([ekSha256], 32 bytes) beside the seed-derived Ed25519 [signPub] and X25519 [identityPub]. `kemKey`
     * is compared with [ekSha256] in the same step as `identityKey` (`identity_mismatch`).
     */
    fun verifyAtUnlock(
        crypto: CryptoProvider, frame: ByteArray, signPub: ByteArray, identityPub: ByteArray, ekSha256: ByteArray,
        userId: String, instanceId: String, personalVaultId: String?,
    ): Checked<VerifiedGenesis, GenesisVerdict> =
        AccountGenesis.verify(crypto, frame, signPub, identityPub, ekSha256, userId, instanceId, personalVaultId)

    /**
     * EXISTS TODAY (G6): the server's register check (the server's `CoreTrust.verifyGenesis` calls it). The server holds
     * no seed and no ML-KEM key; if the change adds a parameter, it is aligned here.
     */
    fun verifyAtRegistration(
        crypto: CryptoProvider, frame: ByteArray, identityPub: ByteArray, userId: String, instanceId: String, personalVaultId: String?,
    ): Checked<VerifiedGenesis, GenesisVerdict> = AccountGenesis.verifyAtRegistration(crypto, frame, identityPub, userId, instanceId, personalVaultId)

    /** EXISTS TODAY (G7): the signer of a STORED genesis, which the server's operator card check reads (version 2 too). */
    fun signerOf(frame: ByteArray): ByteArray? = AccountGenesis.signerOf(frame)

    // ------------------------------------------------------------------ the closed lists of the source guards

    /** Main files (paths from the repository root) that may call `AccountGenesis.sign`: the registration only. */
    val GENESIS_SIGN_SITES: List<String> = listOf(
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/onboard/WireOnboarding.kt",
    )

    /** Main files that may call the unlock check `AccountGenesis.verify`: the one open every unlock funnels into. */
    val GENESIS_UNLOCK_CHECK_SITES: List<String> = listOf(
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/onboard/AccountOpen.kt",
    )

    /** Main files that may call `AccountGenesis.verifyAtRegistration`: the server's binding of the shared verifiers. */
    val GENESIS_REGISTRATION_CHECK_SITES: List<String> = listOf(
        "server/src/main/kotlin/io/silencelen/andvari/server/CoreTrust.kt",
    )

    /**
     * Main files that may call `AccountGenesis.signerOf`, which reads a version-2 genesis too and verifies nothing: the
     * server's binding, for the operator card check only (`Instance.kt`, through `TrustVerifiers.genesisSigner`).
     */
    val GENESIS_SIGNER_OF_SITES: List<String> = listOf(
        "server/src/main/kotlin/io/silencelen/andvari/server/CoreTrust.kt",
    )

    // ------------------------------------------------------------------ the account ID (spec 01 §5, §5.6)

    /**
     * EXISTS once the account key change is in (A1): an account made directly from its keys, as the content fake makes its
     * pretend account and as `AccountOpen.check` makes a real one: the same constructor, with the ML-KEM pair [kem] beside
     * [identity] and [signing]. The arrays are taken (the account owns them). Aligned here if this change alters it.
     */
    fun openedAccountWith(
        userId: String, uvk: ByteArray, identity: KeyPairBytes, signing: KeyPairBytes, kem: KeyPairBytes,
        genesis: VerifiedGenesis, personalVaultId: String?, personalVk: ByteArray?,
    ): OpenedAccount = OpenedAccount(userId, uvk, identity, signing, kem, genesis, personalVaultId, personalVk)

    /**
     * The account built by [build], then its ID read with [crypto], and the account wiped. PLACEHOLDER A2: the product's ONE
     * refusal of an F3 over an ML-KEM key that fails the FIPS 203 check (`MlKem768.ekPasses`). Today
     * `IdentityF3.ofEmptyPlace` throws a bare `CryptoException` for it; if the change gives that refusal a type of its own,
     * name that type here instead. A refusal may come from the account's construction or from reading its ID: both are
     * inside the catch.
     */
    fun accountIdOf(crypto: CryptoProvider, build: () -> OpenedAccount): AccountIdOutcome = try {
        val account = build()
        try {
            AccountIdOutcome.Value(account.accountId(crypto))
        } finally {
            account.wipe()
        }
    } catch (e: CryptoException) { // PLACEHOLDER A2
        AccountIdOutcome.Refused(e::class.simpleName ?: "?", e.message)
    }

    /**
     * The product files allowed to make an account-ID-shaped value the old way: a short form over a bare SHA-256, the old
     * identity fingerprint helpers, or a SHA-256 of an identity key cut to 32 hex. Every other main source that does is a
     * site the change missed. Closed list, path to the reason it stays. The server's `Mail.kt` is not on it: the server's
     * short form moves to F3 from the stored genesis with this change (spec 03 §18.6).
     */
    val OLD_FORM_SITES: Map<String, String> = mapOf(
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/pin/CardTrust.kt" to
            "the operator key's short form in the Trust Gate names the card's Ed25519 key, not an account's F3 (spec 01 §5.6)",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/EnrollLink.kt" to
            "old path: the in-person enrol link, retiring with the old account",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/Account.kt" to "old path: the old account",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/Contacts.kt" to "old path: the identity QR and the old contact pins",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/SessionController.kt" to "old path: the old session controller",
        "app-android/src/main/kotlin/io/silencelen/andvari/app/AndvariViewModel.kt" to "old path: the Android autofill's old account",
    )

    // ------------------------------------------------------------------ the operator's anchor (spec 04 §4 step 2)

    /**
     * PLACEHOLDER E1: the identity check the operator's tool hands the shared openers, made from the download's parts
     * [parts], the account's stored genesis included (null: no identity file at all). The anchor F3 is computed from the
     * `kemKey` of that genesis, read only when the genesis is a version-3 one signed by the key whose X25519 image is the
     * identity file's `identityPub` and naming that same key; never from an ML-KEM key served beside it, and never as the
     * old `SHA-256(identityPub)` when the genesis gives none.
     */
    fun identityCheckOf(parts: IdentityFileParts?): IdentityCheck? =
        parts?.let { IdentityCheck(it.encryptedIdentitySeedB64, it.identityPubB64, it.genesisB64) }

    /**
     * EXISTS TODAY (E2): the shared opener (`recover`, the vectors), with [anchor] the operator's typed account ID prefix
     * (32 to 64 lowercase hex) or null for the acknowledged unanchored mode. Aligned here only if the change hands the
     * genesis to the opener another way than inside the identity check.
     */
    fun open(
        crypto: CryptoProvider, recoveryBox: KeyPairBytes, recoveryKem: KeyPairBytes, sealed: ByteArray, expectedUserId: String, anchor: String?,
        parts: IdentityFileParts?, unanchoredAck: String? = null,
    ): EscrowOpened = Escrow.open(crypto, recoveryBox, recoveryKem, sealed, expectedUserId, anchor, identityCheckOf(parts), unanchoredAck)

    /** EXISTS TODAY (E3): `recovery-cli assist`'s opener, with the address the operator typed. Aligned as [open] is. */
    fun openForAssist(
        crypto: CryptoProvider, recoveryBox: KeyPairBytes, recoveryKem: KeyPairBytes, sealed: ByteArray, expectedUserId: String, typedEmail: String,
        anchor: String?, parts: IdentityFileParts?, unanchoredAck: String? = null,
    ): EscrowOpened =
        Escrow.openForAssist(crypto, recoveryBox, recoveryKem, sealed, expectedUserId, typedEmail, anchor, identityCheckOf(parts), unanchoredAck)

    /**
     * PLACEHOLDER E4: the ONE verdict of an anchored open whose identity file gives no F3: no genesis, a version-2 genesis,
     * one that does not read, one of another purpose, one not signed by the key whose image is the file's `identityPub`,
     * one naming another identity key. Decided at the anchor step, before the seal is opened. Today's guess is the
     * anchor's own verdict; a verdict of its own is fine. Never `ok`.
     */
    val NO_F3_ANCHOR: EscrowVerdict = EscrowVerdict.IDENTITY_FP_MISMATCH

    /**
     * PLACEHOLDER E5: the regenerated vector file of the old copy's layout (`member`, `identityCheck`, `open` rows with
     * `expectedIdentityFpPrefix`), whose anchors are now F3. Today's guess: the same name, regenerated in place.
     */
    const val ESCROW_OLD_LAYOUT_VECTORS = "escrow-v2.json"

    /**
     * PLACEHOLDER E6: the regenerated vector file of the version-3 copy's layout (`accounts`, `identityFiles`, `open` rows
     * with `input.identityFp`, the `assist` table), whose anchors are now F3. Today's guess: the same name.
     */
    const val ESCROW_V3_LAYOUT_VECTORS = "escrow-v3.json"

    /** PLACEHOLDER E7: the key under which a regenerated file's identity file carries the account's genesis (base64url). */
    const val VECTOR_GENESIS_KEY = "genesisB64"
}
