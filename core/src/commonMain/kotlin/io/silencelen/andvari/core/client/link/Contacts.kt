package io.silencelen.andvari.core.client.link

import io.silencelen.andvari.core.client.log.CurrentContact
import io.silencelen.andvari.core.client.state.AccountDocumentCodec
import io.silencelen.andvari.core.client.state.AccountMerge
import io.silencelen.andvari.core.client.state.AccountStateWrite
import io.silencelen.andvari.core.client.state.ContactRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.TrustGrammar

/**
 * When a contact counts on this device (design §6.9): it is CURRENT when (a) this device processed or
 * answered the link, (b) it arrived in a device-link bundle with the same key hash, (c) the person
 * confirmed it here, or (d) the person confirmed the one-tap list on a password-only device (§8.5).
 * Only current contacts make grants adoptable (design §3.6) and labels shown (design §3.9).
 */
enum class Currency(val code: String) { LINK("link"), BUNDLE("bundle"), CONFIRMED("confirmed"), ONE_TAP("one_tap") }

/**
 * How one contact stands on this device. [CURRENT]: the record's three keys are the ones this device anchored; the only
 * standing whose grants and labels count and that anything is sealed to. [NOT_CURRENT]: a keyed record made elsewhere
 * (or never confirmed here); one tap or a link makes it current. [LINK_AGAIN]: the record holds no ML-KEM key, or one
 * this device's anchor does not cover for the same identity key; only a fresh link clears it. [NEEDS_NEWER]: the
 * record names a post-quantum signature key this build cannot check; kept as found and never used.
 */
enum class ContactUse { CURRENT, NOT_CURRENT, LINK_AGAIN, NEEDS_NEWER }

/**
 * One contact as this device sees it (named apart from the app API's `core.app.ContactView`). [current] is how it
 * became current here, set only when [use] is [ContactUse.CURRENT].
 */
data class ContactEntry(val record: ContactRecord, val current: Currency?, val labelText: String, val use: ContactUse)

/** A contact made elsewhere and not yet current here: "New person from your *device*: *label* — Use on this device?" */
class ContactPrompt internal constructor(val record: ContactRecord, val madeOnName: String?, val labelText: String)

/**
 * The account's contacts (design §6.9), merged from account state, with this device's own
 * `pins.confirmed = {userId, keyHash}` records. No contact is ever made from a typed value, a QR other
 * than a link, an email or a server lookup.
 */
interface ContactBook {
    fun list(): List<ContactEntry>

    /** The contact for [userId] whose key equals [identityPub] and is current here; the only source of a label. */
    fun currentFor(userId: String, identityPub: String): ContactEntry?

    /** Contacts that came from other devices and wait for one tap each. */
    fun prompts(): List<ContactPrompt>

    /** The person confirmed [prompt] on this device. */
    suspend fun confirmHere(prompt: ContactPrompt): Boolean

    /** True on a device that signed in with only the password and has not shown the one-tap list yet (design §8.5). */
    fun oneTapListDue(): Boolean

    /** The person ticked [userIds] on the one-tap list; the rest stay not current. */
    suspend fun confirmOneTap(userIds: Set<String>): Boolean

    /** Remove a contact: writes a tombstone (newest act wins). */
    suspend fun remove(userId: String): Boolean
}

/**
 * [ContactBook] over the account's merged account state ([LinkAccount.store]) and this device's [ContactCurrency].
 *
 * Trust: a contact record in account state may have been written by any holder of the UVK (a hostile web bundle
 * included, T-R6), so a record alone makes nothing current: only this device's own records do, keyed by the hash of
 * the exact key. Every confirmation is re-derived from the account state as it is now ([confirmHere] refuses a
 * prompt whose record changed). [passwordOnly] is true when this device's session came from a password sign-in
 * (design §8.5): the one-tap list is then due once.
 */
class AccountContactBook(
    private val account: LinkAccount,
    private val currency: ContactCurrency,
    private val passwordOnly: Boolean,
    private val clock: () -> Long,
) : ContactBook {
    private fun records(): List<ContactRecord> = account.store.local().contacts.values.sortedBy { it.userId }

    /** The record's ML-KEM key as bytes, or null when it holds none or it does not decode to a key FIPS 203 passes. */
    private fun ekOf(r: ContactRecord): ByteArray? =
        r.kemKey?.let { Bytes.fromB64Canonical(it) }?.takeIf(AccountDocumentCodec::ekInGrammar)

    /**
     * How [r] stands here: a filled signature place is NEEDS_NEWER; no usable ML-KEM key is LINK_AGAIN; an anchor of
     * this identity key that covers another ML-KEM key is LINK_AGAIN (no tap clears it); an anchor covering exactly
     * this ML-KEM key is CURRENT; no anchor, or one written before keys were bound, is NOT_CURRENT.
     */
    private fun useOf(r: ContactRecord, ek: ByteArray?): Pair<ContactUse, Currency?> {
        if (r.pqSig != null && r.pqSig != ContactRecord.PQ_SIG_NONE) return ContactUse.NEEDS_NEWER to null
        if (ek == null) return ContactUse.LINK_AGAIN to null
        val a = currency.anchor(r.userId, r.identityPub) ?: return ContactUse.NOT_CURRENT to null
        val held = a.ekHash ?: return ContactUse.NOT_CURRENT to null
        return if (held == currency.ekHash(ek)) ContactUse.CURRENT to a.how else ContactUse.LINK_AGAIN to null
    }

    private fun entry(r: ContactRecord): ContactEntry {
        val (use, how) = useOf(r, ekOf(r))
        return ContactEntry(r, how, TrustGrammar.decodeName(r.label) ?: "", use)
    }

    override fun list(): List<ContactEntry> = records().map(::entry)

    override fun currentFor(userId: String, identityPub: String): ContactEntry? {
        val r = account.store.local().contacts[userId] ?: return null
        if (r.identityPub != identityPub) return null
        return entry(r).takeIf { it.use == ContactUse.CURRENT }
    }

    /**
     * The one shared reader every vault-log host hands to the engine: null when [userId] is no contact here, or its
     * record is not current here only for want of a tap (NOT_CURRENT). A record that names a key this build cannot check
     * (NEEDS_NEWER) gives a value with no key, no anchor and `needsNewer` set. A contact that must be linked again gives
     * a value with no key and no anchor; a current one gives
     * the record's ML-KEM key and the SHA-256 this device's anchor covers, kept apart.
     */
    fun currentContact(userId: String): CurrentContact? {
        val r = account.store.local().contacts[userId] ?: return null
        val ek = ekOf(r)
        return when (useOf(r, ek).first) {
            ContactUse.CURRENT -> {
                val anchor = currency.anchor(r.userId, r.identityPub)?.ekHash?.let { Bytes.fromHexLower(it) }
                CurrentContact(r.identityPub, r.compared, ek, anchor)
            }
            ContactUse.LINK_AGAIN -> CurrentContact(r.identityPub, r.compared, null, null)
            ContactUse.NEEDS_NEWER -> CurrentContact(r.identityPub, r.compared, null, null, needsNewer = true)
            ContactUse.NOT_CURRENT -> null
        }
    }

    override fun prompts(): List<ContactPrompt> = records()
        .filter { entry(it).use == ContactUse.NOT_CURRENT }
        .map { ContactPrompt(it, null, TrustGrammar.decodeName(it.label) ?: "") }

    override suspend fun confirmHere(prompt: ContactPrompt): Boolean {
        val now = account.store.local().contacts[prompt.record.userId] ?: return false
        if (!now.sameKeys(prompt.record)) return false
        val ek = ekOf(now) ?: return false
        if (useOf(now, ek).first != ContactUse.NOT_CURRENT) return false
        return currency.mark(now.userId, now.identityPub, ek, Currency.CONFIRMED)
    }

    override fun oneTapListDue(): Boolean = passwordOnly && !currency.oneTapShown()

    override suspend fun confirmOneTap(userIds: Set<String>): Boolean {
        if (!oneTapListDue()) return false
        val contacts = account.store.local().contacts
        for (id in userIds) {
            val r = contacts[id] ?: continue
            val ek = ekOf(r) ?: continue
            if (useOf(r, ek).first == ContactUse.NOT_CURRENT) currency.mark(r.userId, r.identityPub, ek, Currency.ONE_TAP)
        }
        currency.setOneTapShown()
        return true
    }

    override suspend fun remove(userId: String): Boolean {
        val w = account.store.update { AccountMerge.removeContact(it, userId, clock()) }
        val ok = w is AccountStateWrite.Written || w is AccountStateWrite.Unchanged
        if (ok) currency.drop(userId)
        return ok
    }
}
