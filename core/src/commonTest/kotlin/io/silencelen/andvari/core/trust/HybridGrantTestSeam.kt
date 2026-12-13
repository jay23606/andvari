package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.client.Account
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.link.AccountContactBook
import io.silencelen.andvari.core.client.link.ContactCurrency
import io.silencelen.andvari.core.client.link.Currency
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam
import io.silencelen.andvari.core.client.log.Adoption
import io.silencelen.andvari.core.client.log.CurrentContact
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.log.VaultLogHost
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.onboard.GuardedKey
import io.silencelen.andvari.core.client.onboard.GuardedKeyPair
import io.silencelen.andvari.core.client.onboard.KeyGuard
import io.silencelen.andvari.core.client.state.AccountStateStore
import io.silencelen.andvari.core.client.state.ContactRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.HybridKeyNotAnchoredException
import io.silencelen.andvari.core.crypto.HybridRecipientKeyRefusedException
import io.silencelen.andvari.core.crypto.HybridSizes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKemRefusedException
import io.silencelen.andvari.core.model.RegisterRequest
import io.silencelen.andvari.core.model.wire.SyncGrant

/*
 * THE GRANTS' TEST SEAM (core): the ONE file of core's tests that names an API of the hybrid-sealed grants before it
 * exists (spec 01 sections 6.3, 6.7, 6.8 and 6.9 row 1).
 *
 * Every name marked PLACEHOLDER names an API the grants change adds, written before it existed. The builder replaces the RIGHT-HAND
 * SIDE of a placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it
 * must MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit.
 * Entries marked EXISTS TODAY name an API that exists at the commit the tests were written against (or that the
 * contact-pin change, which keeps each contact's ML-KEM key and says "link again", added before this change); they are
 * here only so that a later change to them is aligned in this one file.
 *
 * Rules for the mappings below (they are part of the tests):
 * - Each outcome comes from exactly ONE product type or value. Never catch `CryptoException`, `Exception` or
 *   `Throwable` here: an unexpected exception must reach the test and fail it.
 * - Nothing here may retry, re-shape, trim or CHECK a blob, a key, an anchor or a pin before it reaches the product. In
 *   particular no comparison of an `ek` with its anchor may be written in this file: that comparison is what the tests
 *   test, and it must be the product's.
 */

/** What the grant sealer did. */
sealed interface GSeal {
    class Blob(val blob: ByteArray) : GSeal
    class Refused(val kind: GSealRefusal, val refusalType: String) : GSeal
}

enum class GSealRefusal {
    /** The `ek` does not hash to the SHA-256 the member's pin anchors, or there is none: a security fault, no fall-back. */
    EK_NOT_ANCHORED,

    /** The one FIPS 203 input refusal of the shared ML-KEM code (a wrong length, a coefficient >= 3,329). */
    EK_INPUT,

    /** The member's X25519 key is not one a seal may go to (small order, all-zero `ssX`). */
    RECIPIENT_KEY,

    /** A key of the wrong length refused by a `require` before any seal (the grant sealer's own argument check). */
    KEY_LENGTH,
}

/**
 * A contact pin as the device holds it, handed to the log engine's host: [identityPub] (`b64_32`), [compared], the
 * contact's full ML-KEM key [ek] as the account's record of the contact holds it (null: a contact pinned before keys
 * were bound), and [anchorEkSha256], the SHA-256 of `ek` that the device's own anchor covers (what the identity
 * fingerprint compared through the link covered; null: none). The tests set the two apart on purpose; the product must
 * compare them.
 */
class PinAsHeld(val identityPub: String, val compared: Boolean, ek: ByteArray?, anchorEkSha256: ByteArray?) {
    private val ekBytes = ek?.copyOf()
    private val anchorBytes = anchorEkSha256?.copyOf()
    val ek: ByteArray? get() = ekBytes?.copyOf()
    val anchorEkSha256: ByteArray? get() = anchorBytes?.copyOf()
}

/** A reader's own keys: the X25519 identity pair and the account's ML-KEM pair (spec 01 section 5.6). */
class ReaderKeys(val userId: String, box: KeyPairBytes, kem: KeyPairBytes) {
    private val boxPair = KeyPairBytes(box.publicKey.copyOf(), box.privateKey.copyOf())
    private val kemPair = KeyPairBytes(kem.publicKey.copyOf(), kem.privateKey.copyOf())
    val pkX: ByteArray get() = boxPair.publicKey.copyOf()
    val skX: ByteArray get() = boxPair.privateKey.copyOf()
    val ek: ByteArray get() = kemPair.publicKey.copyOf()
    val dk: ByteArray get() = kemPair.privateKey.copyOf()
}

object HybridGrantTestSeam {

    // ---------------------------------------------------------------- the vector file

    /**
     * PLACEHOLDER (the grant vector file): the path, under spec/test-vectors/, of the grant vector file the independent
     * oracle writes for the hybrid grant (its shape is written in the vector tests). It replaces
     * `next/sharedgrant-v2.json` as the file `VaultGrant` is graded on. The web reads the same file.
     */
    const val GRANT_VECTOR_FILE = "next/sharedgrant-hybrid.json"

    // ---------------------------------------------------------------- sizes

    /**
     * PLACEHOLDER (the client's grant cap): the one constant the CLIENT checks a grant's sealed text against, the served
     * `signedGrant` before it is decoded and the `grant` side data before it is posted (spec 01 section 6.9 row 1,
     * spec 03 section 10.2): 3,551 characters.
     */
    val CLIENT_GRANT_MAX_CHARS: Int get() = HybridSizes.GRANT_SEALED_MAX_CHARS

    // ---------------------------------------------------------------- the grant sealer and reader

    /**
     * PLACEHOLDER (the grant sealer): the ONE grant sealer. Seals the signed grant [frame] with the hybrid seal, purpose
     * `grant`, to the member's X25519 identity key [memberKey] and ML-KEM key [memberEk], where [anchorEkSha256] is the
     * SHA-256 of `ek` that the member's pin on this device anchors. If the product's parameters are not nullable, a null
     * is passed as `ByteArray(0)`: an empty key or anchor is what "none" is at this level. Nothing else is changed.
     */
    fun seal(crypto: CryptoProvider, memberKey: ByteArray, memberEk: ByteArray?, anchorEkSha256: ByteArray?, frame: ByteArray): GSeal =
        sealing { VaultGrant.seal(crypto, memberKey, memberEk, anchorEkSha256, frame) }

    /** PLACEHOLDER (the grant sealer's refusals): the product's refusal types for a grant seal, one per kind. */
    private inline fun sealing(block: () -> ByteArray): GSeal = try {
        GSeal.Blob(block())
    } catch (e: HybridKeyNotAnchoredException) {
        GSeal.Refused(GSealRefusal.EK_NOT_ANCHORED, e::class.simpleName ?: "?")
    } catch (e: MlKemRefusedException) {
        GSeal.Refused(GSealRefusal.EK_INPUT, e::class.simpleName ?: "?")
    } catch (e: HybridRecipientKeyRefusedException) {
        GSeal.Refused(GSealRefusal.RECIPIENT_KEY, e::class.simpleName ?: "?")
    } catch (e: IllegalArgumentException) {
        GSeal.Refused(GSealRefusal.KEY_LENGTH, e::class.simpleName ?: "?")
    }

    /**
     * PLACEHOLDER (the grant reader): the ONE grant reader (spec 01 section 6.3, the ten checks), with the reader's own
     * X25519 identity pair and ML-KEM pair. Its verdicts keep their codes; the change adds `old_seal` (code `"old_seal"`)
     * for a 0x01 blob.
     */
    fun open(crypto: CryptoProvider, me: ReaderKeys, rowVaultId: String, sealed: ByteArray, state: VaultState?): Checked<OpenedGrant, VaultGrantVerdict> =
        VaultGrant.open(crypto, me.userId, me.pkX, me.skX, me.ek, me.dk, rowVaultId, sealed, state)

    // ---------------------------------------------------------------- the log engine

    /**
     * PLACEHOLDER (the engine with the account's ML-KEM pair): the vault-log engine over a test's own keys, with the
     * account's ML-KEM pair [kem] beside its X25519 pair [box] (both under one guard of their own, as the shim in
     * `GuardedKeyShims.kt` does for the others).
     */
    fun engine(
        me: String, sign: KeyPairBytes, box: KeyPairBytes, kem: KeyPairBytes, uvk: ByteArray, client: WireClient, crypto: CryptoProvider,
        device: DeviceState, account: AccountStateStore, host: VaultLogHost, clock: () -> Long,
    ): StoredVaultLogs {
        val guard = KeyGuard()
        return StoredVaultLogs(
            me, GuardedKeyPair(sign, guard), GuardedKeyPair(box, guard), GuardedKeyPair(kem, guard), GuardedKey(uvk, guard),
            client, crypto, device, account, host, clock, { null },
        )
    }

    /**
     * The engine's host, as a test drives it. [rowOf]: this account's grant row by vault. [pinOf]: the pin of a contact.
     *
     * EXISTS TODAY (the contact-pin change): `currentContact` hands the product the pin's identity key, its `compared`
     * flag, the record's `ek` and the device's anchor as a [CurrentContact], UNCHECKED. The host contract of that change
     * says a contact that must be linked again comes with no key and is not current: so `isCurrentContact` is true only
     * for a pin of the same identity key that holds an `ek` (whether that `ek` is the anchored one is NOT checked here:
     * the product compares). The other members EXIST TODAY; align them here if the contract changes.
     */
    fun host(rowOf: (String) -> SyncGrant?, pinOf: (String) -> PinAsHeld?): VaultLogHost = object : VaultLogHost {
        override fun grantRow(vaultId: String): SyncGrant? = rowOf(vaultId)
        override fun isCurrentContact(userId: String, identityPub: String): Boolean =
            pinOf(userId)?.let { it.identityPub == identityPub && it.ek != null } == true
        override fun currentContact(userId: String): CurrentContact? = pinOf(userId)?.let {
            CurrentContact(it.identityPub, it.compared, it.ek, it.anchorEkSha256)
        }
        override fun labelFor(userId: String, identityPub: String): String? = if (pinOf(userId)?.identityPub == identityPub) "Alice" else null
        override fun vaultName(vaultId: String, vk: ByteArray): String? = "Family"
        override fun sealMeta(vaultId: String, vk: ByteArray, name: String): String = "meta"
        override fun serverOwnerName(vaultId: String): String? = "someone"
    }

    /**
     * PLACEHOLDER (the adoption reason): the reason code the engine gives for a share it did not adopt, as the app and
     * the command-line tool read it. For a grant row in the 0x01 form it must be `"old_seal"`.
     */
    fun adoptionCode(a: Adoption): String? = (a as? Adoption.Refused)?.reason?.code

    /**
     * PLACEHOLDER (the "link again" reason): the `NotAllowed` reason of an addition to a contact whose pin holds no
     * ML-KEM key, or one this device's anchor does not cover, or one the seal refuses ("link again").
     */
    const val LINK_AGAIN = "link_again"

    /** EXISTS TODAY: the `NotAllowed` reason of an addition to a contact that is not current here for want of a tap. */
    const val NOT_CURRENT = "not_a_current_contact"

    // ---------------------------------------------------------------- the contact book (EXISTS TODAY, the contact-pin change)

    /**
     * EXISTS TODAY: [userId]'s contact book on one device, over the account state [store] and this device's own
     * records [device], made as the app engine and the command-line tool make it (their link account and this device's
     * currency, the same origin for both).
     */
    fun contactBook(
        crypto: CryptoProvider, origin: String, userId: String, store: AccountStateStore, device: DeviceState,
        sign: KeyPairBytes, box: KeyPairBytes, kem: KeyPairBytes, uvk: ByteArray,
    ): AccountContactBook {
        val guard = KeyGuard()
        val account = LinkAccount(
            origin, "me@example.com", userId, "dev", "Me", GuardedKey(uvk.copyOf(), guard), GuardedKeyPair(box, guard),
            GuardedKeyPair(sign, guard), kem.publicKey.copyOf(), store,
        )
        return AccountContactBook(account, ContactCurrency(device, crypto, origin, userId), passwordOnly = false, clock = { 0L })
    }

    /**
     * EXISTS TODAY: the engine's host as the app engine's and the command-line tool's hosts answer, through the book's
     * one shared reader (`currentContact`) and its currency (`currentFor`). Nothing here decides anything itself.
     */
    fun bookHost(rowOf: (String) -> SyncGrant?, book: AccountContactBook): VaultLogHost = object : VaultLogHost {
        override fun grantRow(vaultId: String): SyncGrant? = rowOf(vaultId)
        override fun isCurrentContact(userId: String, identityPub: String): Boolean = book.currentFor(userId, identityPub) != null
        override fun currentContact(userId: String): CurrentContact? = book.currentContact(userId)
        override fun labelFor(userId: String, identityPub: String): String? = book.currentFor(userId, identityPub)?.labelText
        override fun vaultName(vaultId: String, vk: ByteArray): String? = "Family"
        override fun sealMeta(vaultId: String, vk: ByteArray, name: String): String = "meta"
        override fun serverOwnerName(vaultId: String): String? = "someone"
    }

    /**
     * EXISTS TODAY: a contact record of [userId] (identity key [identityPub], ML-KEM key [ek] or none, signature place
     * [pqSig] as written), through the contact-pin tests' own seam so that one alignment serves both.
     */
    fun contactRecord(userId: String, identityPub: String, ek: ByteArray?, pqSig: String?, compared: Boolean): ContactRecord =
        PinsLinkAgainSeam.record(
            userId, identityPub, ek?.let { Bytes.toB64(it) }, pqSig, requireNotNull(TrustGrammar.encodeName("Bob")), 1L, compared, "dev",
        )

    /** EXISTS TODAY: [record] written into the account state, as any holder of the account key could write it. */
    suspend fun putContact(store: AccountStateStore, record: ContactRecord) {
        store.update { d -> d.copy(contacts = d.contacts + (record.userId to record)) }
    }

    /**
     * EXISTS TODAY: this device anchors contact [userId] under [identityPub] and the ML-KEM key [ek], as a link or a
     * confirm on this device does.
     */
    fun anchorHere(crypto: CryptoProvider, device: DeviceState, origin: String, me: String, userId: String, identityPub: String, ek: ByteArray) {
        check(ContactCurrency(device, crypto, origin, me).mark(userId, identityPub, ek, Currency.LINK)) { "test bug: the anchor was not written" }
    }

    /**
     * EXISTS TODAY: this device's anchor of contact [userId] as a build from before keys were bound wrote it: the
     * identity key alone, no ML-KEM key covered.
     */
    fun anchorIdentityOnly(crypto: CryptoProvider, device: DeviceState, origin: String, me: String, userId: String, identityPub: String) {
        val c = ContactCurrency(device, crypto, origin, me)
        c.markHash(userId, requireNotNull(c.keyHash(identityPub)), null, Currency.LINK)
    }

    // ---------------------------------------------------------------- the old account line (until addGrant is retired)

    /** EXISTS TODAY: an enrolled account of the old line, as `AccountZeroVaultKeyTest` makes one. */
    fun enroll(crypto: CryptoProvider, email: String): Pair<RegisterRequest, Account> {
        val recovery = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        val fp = Escrow.fingerprint(crypto, recovery.publicKey)
        val password = "word".repeat(6)
        val (reg, account) = Account.enroll("inv", email, email, password, KdfParams(ops = 1, memBytes = 8192), recovery.publicKey, fp, "dev", crypto)
        return reg to account
    }

    /**
     * The v1 grant, unsigned, as a server acting against the account makes one:
     * `0x01 || crypto_box_seal(memberPub, {"v":1,"vaultId":...,"vk":...})`, the old writer's canonical payload, made at
     * the provider so that it does not depend on the old writer staying.
     */
    fun v1Seal(crypto: CryptoProvider, memberPub: ByteArray, vaultId: String, vk: ByteArray): ByteArray =
        byteArrayOf(1) + crypto.sealTo(memberPub, """{"v":1,"vaultId":"$vaultId","vk":"${Bytes.toB64(vk)}"}""".encodeToByteArray())

    /**
     * EXISTS TODAY: this device's vouch for the v1 key of [vaultId] ([tagHex] = SHA-256 of the key, [frozen]: the
     * pre-upgrade evidence). If the change removes the vouch API, the body becomes `Unit` (a vouch that cannot be given
     * is the stronger state) and the commit message says so.
     */
    fun vouch(account: Account, vaultId: String, tagHex: String, frozen: Boolean) = account.authorizeLegacyKey(vaultId, tagHex, frozen)

    /**
     * EXISTS TODAY: a signed grant of the old line's statement form (purpose `vault-grant`, signed by [signer]) in the
     * 0x01 form, `0x01 || crypto_box_seal(toKey, frame)`, made at the provider as the old writer made it.
     */
    fun oldFormSignedGrant(
        crypto: CryptoProvider, signer: KeyPairBytes, from: String, to: String, toKey: ByteArray, vaultId: String, vk: ByteArray,
    ): ByteArray {
        val frame = io.silencelen.andvari.core.crypto.SignedStatement.build(
            crypto, signer,
            io.silencelen.andvari.core.crypto.Statement.VaultGrant(from, to, toKey, vaultId, ByteArray(16) { (it + 1).toByte() }, 1_763_164_800_000L, vk),
        )
        try {
            return byteArrayOf(1) + crypto.sealTo(toKey, frame)
        } finally {
            frame.fill(0)
        }
    }

    /**
     * EXISTS TODAY: the old line's pins for its grant verifier. If the change removes them, the body becomes `Unit`
     * and the commit message says so.
     */
    fun pinOnOldLine(account: Account, userId: String, identityPub: ByteArray) {
        Unit
    }
}
