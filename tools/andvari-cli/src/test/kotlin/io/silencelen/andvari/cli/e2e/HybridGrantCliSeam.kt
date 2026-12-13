package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.core.client.log.Adoption
import io.silencelen.andvari.core.crypto.Bytes

/*
 * THE GRANTS' TEST SEAM (command-line tool): the one file of the tool's grant tests that names an API the change adds.
 * Whoever builds the change replaces the RIGHT-HAND SIDE of a placeholder with the real call and changes nothing else.
 * Each entry says what it must MEAN; a real API that cannot keep that meaning is a question for a written security
 * review, not an edit. Nothing here may check a key against its anchor: that is what the tests test.
 */
object HybridGrantCliSeam {
    /** PLACEHOLDER (the adoption reason): the reason code the engine gives for a share it did not adopt; `"old_seal"` for a 0x01 grant. */
    fun adoptionCode(a: Adoption): String? = (a as? Adoption.Refused)?.reason?.code

    /**
     * PLACEHOLDER (the "link again" reason): the `NotAllowed` reason of an addition to a contact whose pin holds no
     * ML-KEM key, or one this device's anchor does not cover ("link again").
     */
    const val LINK_AGAIN = "link_again"

    /**
     * EXISTS TODAY (the contact-pin change: `ContactRecord.kemKey`): the account's record of contact [userId] now holds
     * [ek] as its ML-KEM key, as a writer that holds the account's key (a web bundle, another device) could write it,
     * while this device's own anchor (what the identity fingerprint it compared at the link covered) stays as it was.
     * Through the account-state store, as any such writer's change arrives.
     */
    suspend fun replaceContactEk(s: AccountSession, userId: String, ek: ByteArray) {
        s.store.update { d -> d.copy(contacts = d.contacts + (userId to d.contacts.getValue(userId).copy(kemKey = Bytes.toB64(ek)))) }
    }

    /**
     * EXISTS TODAY (the contact-pin change): the account's record of contact [userId] holds no ML-KEM key, as a contact
     * pinned before keys were bound holds none (spec 01 section 5.6: the old fingerprint and the new one are never
     * compared).
     */
    suspend fun dropContactEk(s: AccountSession, userId: String) {
        s.store.update { d -> d.copy(contacts = d.contacts + (userId to d.contacts.getValue(userId).copy(kemKey = null))) }
    }

    /** EXISTS TODAY: the account's X25519 identity key. */
    fun identityPub(s: AccountSession): ByteArray = s.held.session.account.identityPub()
}
