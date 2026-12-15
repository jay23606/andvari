package io.silencelen.andvari.recovery

import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.IdentityCheck
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.IdentityF3
import io.silencelen.andvari.core.trust.AccountGenesis
import io.silencelen.andvari.core.trust.GenesisFields
import io.silencelen.andvari.core.model.AdminEscrowDownload

/**
 * An account as the overhaul's clients seal its recovery copy (spec 04 §3): the version-3 copy that names its address,
 * sealed with the hybrid seal to both keys of the sheet [org], and the operator's escrow download for it, which carries
 * the account's version-3 genesis. [identityFp] is the account's F3 in hex, whose short form is the kit's account ID.
 */
internal class Member(crypto: CryptoProvider, org: Sheet, val email: String) {
    private val seed = crypto.randomBytes(32)
    val userId: String = Bytes.uuidV4FromBytes(crypto.randomBytes(16))
    val uvk: ByteArray = crypto.randomBytes(32)
    val identityPub: ByteArray = crypto.boxKeypairFromSeed(seed).publicKey
    private val ek: ByteArray = AccountKem.fromIdentitySeed(crypto, seed).publicKey
    val identityFp: String = Bytes.toHexLower(IdentityF3.ofEmptyPlace(crypto, identityPub, ek))
    val genesis: String = Bytes.toB64(
        AccountGenesis.sign(
            crypto, crypto.signKeypairFromSeed(seed),
            GenesisFields(userId, Bytes.toB64(identityPub), AccountGenesis.kemKeyOf(crypto, ek), Bytes.uuidV4FromBytes(crypto.randomBytes(16)), Bytes.uuidV4FromBytes(crypto.randomBytes(16)), 1_791_590_400_000L),
        ),
    )
    val sealed: String = Bytes.toB64(
        Escrow.sealUvkV3(crypto, org.box.publicKey, org.kem.publicKey, org.fp, userId, email, identityPub, crypto.signKeypairFromSeed(seed), uvk, 1_791_590_400_000L),
    )
    val download = AdminEscrowDownload(userId, sealed, Envelope.sealB64(crypto, uvk, seed, Ad.idkey(userId)), Bytes.toB64(identityPub), genesis = genesis)
    val check get() = IdentityCheck(download.encryptedIdentitySeed, download.identityPub, download.genesis)
}

/** A made-up test sheet from a fresh random seed (both recovery keys from one seed, as [Sheet.of] makes them). */
internal fun randomSheet(crypto: CryptoProvider): Sheet = Sheet.of(crypto, crypto.randomBytes(32))

/**
 * The account ID (F3 in lowercase hex) and the stored version-3 genesis of the account whose identity file holds
 * [encryptedIdentitySeedB64] under [uvk]: what an honest operator types and what the server serves beside the file.
 */
internal fun accountIdAndGenesis(crypto: CryptoProvider, uvk: ByteArray, userId: String, encryptedIdentitySeedB64: String): Pair<String, String> {
    val seed = Envelope.openB64(crypto, uvk, encryptedIdentitySeedB64, Ad.idkey(userId))
    try {
        val identityPub = crypto.boxKeypairFromSeed(seed.copyOf()).publicKey
        val kem = AccountKem.fromIdentitySeed(crypto, seed.copyOf())
        kem.privateKey.fill(0)
        val signer = crypto.signKeypairFromSeed(seed.copyOf())
        val genesis = Bytes.toB64(
            AccountGenesis.sign(
                crypto, signer,
                GenesisFields(userId, Bytes.toB64(identityPub), AccountGenesis.kemKeyOf(crypto, kem.publicKey), "5d1f0c2e-7a3b-4c4d-9e5f-6a7b8c9d0e1f", "0f1e2d3c-4b5a-4968-8776-655443322110", 1_791_590_400_000L),
            ),
        )
        signer.privateKey.fill(0)
        return Bytes.toHexLower(IdentityF3.ofEmptyPlace(crypto, identityPub, kem.publicKey)) to genesis
    } finally {
        seed.fill(0)
    }
}
