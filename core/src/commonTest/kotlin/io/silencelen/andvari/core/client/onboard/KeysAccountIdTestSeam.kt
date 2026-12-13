package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.trust.AccountGenesis
import io.silencelen.andvari.core.trust.GenesisFields

/*
 * THE SEAM OF THE ACCOUNT KEY TESTS: the ONE file of these tests that names an API before it exists (spec 01 §5, §5.4,
 * §5.6: the account's ML-KEM-768 key held for the session and wiped with it). The account ID as the short form of F3 is
 * not here: it moves with the version-3 genesis, which is where the operator's tool can first compute it (see
 * `GenesisV3TestSeam`).
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of a
 * placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must MEAN;
 * a real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - Nothing here copies, re-derives, trims or re-checks a key before it reaches the product or the test.
 * - The lists below (the files allowed to name a thing) are closed. A file added to one is a change of the tests, and
 *   needs a written security review like any assertion; renaming a listed file is an alignment.
 */

/**
 * A test's own holder of the very dk array an account holds (not a copy). The guard's escape check refuses a lend that
 * answers a key, a copy or a pair; a holder of the test's own making is the one shape it lets through, which is what a
 * test needs to watch the array be zeroed.
 */
class DkRef(val array: ByteArray)

internal object KeysAccountIdTestSeam {

    // ------------------------------------------------------------------ names the source guards read

    /**
     * PLACEHOLDER N1: the name of [OpenedAccount]'s property that holds the account's ML-KEM key pair (a guarded key pair
     * under the account's one guard). The source guards look for reads of it (`.<name>`) outside the account's own file.
     */
    const val KEM_FIELD = "kem"

    /**
     * Closed. The files that may name AccountKem: those that derive the pair from a seed, and those that use only its public
     * constants or input checks, each with its reason. (Paths from the repository root, besides core's crypto package and
     * `AccountOpen.kt`.)
     */
    val ACCOUNT_KEM_SITES: List<String> = listOf(
        // The registration: the new seed's ML-KEM key, before the seed is wiped (for the genesis that names it).
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/onboard/WireOnboarding.kt",
        // The content fake's pretend account, made from a fresh seed (it ships in the common code).
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/FakeVaultContent.kt",
        // The assisted recovery's account check: the ML-KEM key of the delivered seed, for the account ID it shows.
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/recovery/WireAssistedRecovery.kt",
        // the recovered seed's ML-KEM key, for the new kit's account ID before the commit
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/recovery/WireKitRecovery.kt",
        // EK_BYTES and ekPasses only, public key.
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/trust/Links.kt",
    )

    /**
     * Files, besides core's crypto package and `AccountOpen.kt`, that may name a decapsulation or a dk check
     * (`decaps(`, `dkPasses(`, `MlKem768.keypairFromSeed(`). Closed list; empty for this change: nothing outside them
     * opens anything with the account's dk yet.
     */
    val DECAPSULATION_SITES: List<String> = emptyList()

    /**
     * Files, besides `AccountOpen.kt`, that may read [KEM_FIELD] of an account, each with the one exact expression it may
     * read it by: that file holds that expression exactly once and no other read of [KEM_FIELD]. Closed. Each entry names
     * why it may read the account's KEM pair; a new entry needs a written security review.
     */
    val KEM_FIELD_SITES: Map<String, String> = mapOf(
        // The engine hands the account's guarded pair, as the object, to the vault logs that open grants sealed to it: the
        // constructor argument of StoredVaultLogs.
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/engine/EngineVault.kt" to "account.$KEM_FIELD",
        // StoredVaultLogs.forAccount: the same hand-over, as the object (no key bytes, no copy).
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/log/StoredVaultLogs.kt" to "account.$KEM_FIELD",
    )

    /**
     * PLACEHOLDER N2: the names of public members of [OpenedAccount] that the change adds and that return a `ByteArray`.
     * Only a COPY of the public `ek` may be handed out this way (its name goes here); never the dk, never the array the
     * guard holds. Empty when the change adds none.
     */
    val PUBLIC_BYTEARRAY_MEMBERS_ADDED: Set<String> = emptySet()

    // ------------------------------------------------------------------ the account's ML-KEM key pair

    /** PLACEHOLDER K1: a copy of the account's public ML-KEM key `ek` (1,184 bytes). Public: readable after a wipe too. */
    fun kemPublicKey(account: OpenedAccount): ByteArray = account.kem.publicKey.copyOf()

    /**
     * PLACEHOLDER K2: the very dk array the account holds (2,400 bytes), taken through the account's own guarded use, as
     * a holder of the test's own ([DkRef]). Refuses (`AccountWipedException`) once the account is wiped, as every use does.
     */
    fun liveKemPrivateKey(account: OpenedAccount): ByteArray = account.kem.use { DkRef(it.privateKey) }.array

    /** PLACEHOLDER K3: the guard the account's ML-KEM key pair is held under. It must be the account's one guard. */
    fun kemGuard(account: OpenedAccount): KeyGuard = account.kem.guard

    // ------------------------------------------------------------------ the genesis (EXISTS TODAY)

    /**
     * EXISTS TODAY: the account's genesis frame, as the registration signs it, with the version-3 fields: [ekSha256] is
     * the SHA-256 of the account's ek, named as the genesis `kemKey`.
     */
    fun genesisFrame(
        crypto: CryptoProvider, signing: KeyPairBytes, userId: String, identityKeyB64: String, instanceId: String,
        personalVaultId: String, createdAt: Long, ekSha256: ByteArray,
    ): ByteArray = AccountGenesis.sign(crypto, signing, io.silencelen.andvari.core.trust.GenesisFieldsRig.of(
        userId, identityKeyB64, instanceId, personalVaultId, createdAt, io.silencelen.andvari.core.crypto.Bytes.toHexLower(ekSha256),
    ))
}
