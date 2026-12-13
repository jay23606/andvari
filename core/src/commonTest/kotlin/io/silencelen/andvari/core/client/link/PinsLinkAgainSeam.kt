package io.silencelen.andvari.core.client.link

import io.silencelen.andvari.core.client.log.CurrentContact
import io.silencelen.andvari.core.client.state.ContactRecord
import io.silencelen.andvari.core.crypto.Bytes

/*
 * THE SEAM OF THE CONTACT-PIN TESTS (core): the ONE file of these tests that names an API before it exists (spec 01
 * section 5.6, "contact pins ... keep identityPub, the full ek and pqSig, and compare all three", "the old F and the new
 * fingerprint are never compared: a contact pinned before it holds no ML-KEM key and is shown as link again"; spec 02
 * section 9, the `contacts` record and its merge rule; spec 03 section 15.9).
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds or changes. Whoever builds it replaces the
 * RIGHT-HAND SIDE of a placeholder with the real call and changes nothing else, in this file or any other. Each entry says
 * what it must MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit.
 * Entries marked EXISTS TODAY name an API that exists where these tests were written; they are here only so that a later
 * rename is aligned in this one file.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - Nothing here hashes, compares or re-checks a key, an anchor or a record before it reaches the product. In particular
 *   no entry compares a record's ML-KEM key with this device's anchor: that comparison is what the tests test.
 * - The lists at the end (files allowed to do a thing) are closed. A file added to one is a change of the tests and needs
 *   a written security review like any assertion; renaming a listed file is an alignment.
 */

/** How one contact stands on this device, as the tests read it. One product value maps to exactly one of these. */
enum class Standing {
    /**
     * Current here, and the record's three keys (identity key, ML-KEM key, post-quantum signature place) are the ones
     * this device anchored when a link, a bundle or the person made the contact current here. The only standing a seal
     * to the contact may use, and the only one whose grants and labels count as the contact's.
     */
    CURRENT,

    /** A record made on another device (or never confirmed here) that holds a key: one tap or a link makes it current. */
    NOT_CURRENT,

    /**
     * "Link again": the record holds no ML-KEM key (pinned before keys were bound), or it holds an ML-KEM key that this
     * device's anchor does not cover for the same identity key. Nothing is sealed to the contact and nothing from them
     * counts as theirs; only a fresh link clears it.
     */
    LINK_AGAIN,

    /** The record names a post-quantum signature key (`pqSig` other than "none"): kept as found and never used. */
    NEEDS_NEWER,
}

object PinsLinkAgainSeam {

    // ---------------------------------------------------------------- the record (spec 02 section 9)

    /** The JSON field names of a contact in the account-state document, as spec 02 section 9 spells them. */
    const val KEM_KEY_FIELD = "kemKey"
    const val PQ_SIG_FIELD = "pqSig"

    /** The literal of the empty post-quantum signature place (spec 01 section 5.1, the `pqsig` grammar). */
    const val PQ_SIG_NONE = "none"

    /**
     * PLACEHOLDER: a contact record with its keys. [kemKey] is the contact's full ML-KEM-768 key as the document holds it
     * (unpadded base64url of 1,184 bytes, 1,579 characters), or null for a record that holds none (pinned before keys were
     * bound). [pqSig] is the place as written, or null where the record has none. Nothing is checked here.
     */
    fun record(
        userId: String, identityPub: String, kemKey: String?, pqSig: String?, label: String, verifiedAt: Long,
        compared: Boolean, madeOn: String,
    ): ContactRecord =
        ContactRecord(userId, identityPub, label, ContactRecord.METHOD_LINK, verifiedAt, compared, madeOn, kemKey = kemKey, pqSig = pqSig)

    /** PLACEHOLDER: [r] with its ML-KEM key and place replaced, everything else as it was (a record rewritten by any holder of the account key). */
    fun withKeys(r: ContactRecord, kemKey: String?, pqSig: String?): ContactRecord = r.copy(kemKey = kemKey, pqSig = pqSig)

    /** PLACEHOLDER: the record's ML-KEM key as the document holds it, or null when it holds none. */
    fun kemKeyOf(r: ContactRecord): String? = r.kemKey

    /** PLACEHOLDER: the record's post-quantum signature place as written, or null when it has none. */
    fun pqSigOf(r: ContactRecord): String? = r.pqSig

    // ---------------------------------------------------------------- the contact book on one device

    /** EXISTS TODAY: [p]'s contact book over its account state and this device's own records. */
    fun book(p: LinkPerson, passwordOnly: Boolean = false): AccountContactBook =
        AccountContactBook(p.account, ContactCurrency(p.state, p.crypto, p.account.origin, p.userId), passwordOnly, clock = { p.server.instance.now })

    /**
     * PLACEHOLDER: how [userId] stands in [book] (see [Standing]); null when the book lists no such contact (no record,
     * or a record the decoder dropped). The right-hand side maps the product's one value to the seam's, one to one.
     */
    fun standing(book: AccountContactBook, userId: String): Standing? =
        book.list().firstOrNull { it.record.userId == userId }?.let { e ->
            when (e.use) {
                ContactUse.CURRENT -> Standing.CURRENT
                ContactUse.NOT_CURRENT -> Standing.NOT_CURRENT
                ContactUse.LINK_AGAIN -> Standing.LINK_AGAIN
                ContactUse.NEEDS_NEWER -> Standing.NEEDS_NEWER
            }
        }

    /**
     * PLACEHOLDER: the ONE shared reader of a pin that every vault-log host (the app engine's and the command-line tool's)
     * hands to the engine: the pin's identity key, its `compared` flag, the record's ML-KEM key and the SHA-256 of the
     * ML-KEM key that THIS DEVICE's own anchor covers, kept apart (the seal compares them). Null when [userId] is no
     * contact of this book at all. A record that holds no ML-KEM key gives a value with no key and no anchor, so the
     * engine can say "link again" rather than "not a contact".
     */
    fun currentContact(book: AccountContactBook, userId: String): CurrentContact? = book.currentContact(userId)

    /** PLACEHOLDER: the four parts of what [currentContact] hands over. Each byte array must be a fresh copy per read. */
    fun identityPubOf(c: CurrentContact): String = c.identityPub
    fun comparedOf(c: CurrentContact): Boolean = c.compared
    fun ekOf(c: CurrentContact): ByteArray? = c.ek
    fun anchorOf(c: CurrentContact): ByteArray? = c.anchorEkSha256

    // ---------------------------------------------------------------- the comparison record (device state)

    /** EXISTS TODAY: the device-state key under which the comparison records of [userId]'s account are kept as JSON. */
    fun codeStoreKey(origin: String, userId: String): String = "ovh.codes|$origin|$userId"

    /** PLACEHOLDER: the JSON field of a comparison record that holds the other side's full ML-KEM key (the pending pin). */
    const val CODE_EK_FIELD = "contactKem"

    /** PLACEHOLDER: the key bytes a comparison record's [CODE_EK_FIELD] value holds; null when it holds none that decode. */
    fun codeEkOf(fieldValue: String): ByteArray? = Bytes.fromB64Canonical(fieldValue)

    /** PLACEHOLDER: [ek] written as a comparison record's [CODE_EK_FIELD] value (the inverse of [codeEkOf]). */
    fun codeEkField(ek: ByteArray): String = Bytes.toB64(ek)

    // ---------------------------------------------------------------- words

    /**
     * PLACEHOLDER: the line a person sees beside a contact that must be linked again. The words are the approved product wording;
     * the tests only hold it to plain language (no internal names).
     */
    val LINK_AGAIN_LINE: String get() = ContactWords.LINK_AGAIN

    // ---------------------------------------------------------------- closed lists for the source guards

    private const val CORE = "core/src/commonMain/kotlin/io/silencelen/andvari/core/"

    /** The vault-log hosts that answer `currentContact`: each must call [SHARED_READER_CALL] and compute nothing itself. */
    val HOST_FILES: List<String> = listOf(
        CORE + "app/engine/EngineVault.kt",
        "tools/andvari-cli/src/main/kotlin/io/silencelen/andvari/cli/AccountSession.kt",
    )

    /** PLACEHOLDER: the text of the call by which a host reaches the one shared reader ([currentContact]). */
    const val SHARED_READER_CALL = "contacts.currentContact("

    /**
     * The only main sources that may construct a `ContactRecord` (its definition and merge, the document decoder, and the
     * link engine, whose every pin goes through the checks under test). A new pin site elsewhere needs a written security review.
     */
    val CONTACT_RECORD_SITES: List<String> = listOf(
        CORE + "client/state/AccountRecords.kt",
        CORE + "client/state/AccountDocumentCodec.kt",
        CORE + "client/link/WireLinkFlows.kt",
    )

    /** EXISTS TODAY: the two places that hand the account's own ML-KEM public key to a link account or a new identity. */
    const val ONBOARDING_SOURCE = CORE + "client/onboard/WireOnboarding.kt"
    const val ENGINE_VAULT_SOURCE = CORE + "app/engine/EngineVault.kt"

    /** EXISTS TODAY: the link account's definition, whose key field's KDoc may instead say the bytes are a shared view. */
    const val LINK_STORES_SOURCE = CORE + "client/link/LinkStores.kt"

    /** EXISTS TODAY: the independent oracle's account-state code and the file writer for `next/accountstate.json`. */
    const val ORACLE_ACCOUNT_STATE = "tools/vector-gen/oracle/src/accountstate.mjs"
    const val ORACLE_ACCOUNT_STATE_FILE = "tools/vector-gen/oracle/src/files/accountstate.mjs"
}
