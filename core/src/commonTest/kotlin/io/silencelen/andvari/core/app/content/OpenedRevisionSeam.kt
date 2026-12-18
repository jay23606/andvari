package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.MutationOp

/**
 * THE SEAM OF THE CORE TESTS of this set: the only core test file that whoever makes the change may edit, and only to
 * align a name (a function, a parameter, a class, a field) with the code the change adds. The tests were written ahead
 * of the change, from a written review; no assertion, fixture value or rig step outside this file changes without that
 * review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not do: today they compile against the real calls and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning (or
 * leaves it as it is, where the product's own code already gives it that meaning, as each entry says). A body only calls
 * product code with the test's values mapped: no `if` on a revision, no filter, no retry, no read of the server. An
 * entry that cannot keep its meaning with the real code is a question for the written review, not an edit.
 *
 * The defect these tests pin: every editor saves the values it read when it opened, on top of a change that reached
 * this device meanwhile. The put goes from the revision the device holds NOW, so the server sees no conflict, makes no
 * conflict copy, and the newer change is reverted without a word. The fix chosen: the editor's save goes from the
 * revision the editor OPENED ON, so a change made meanwhile meets the conflict handling that exists today (the server
 * keeps one version as the item and hands the other back, which becomes a conflict copy). Neither version is lost.
 */
internal object OpenedRevisionSeam {

    // ---- the test's model of what an editor shows and sends back (not product code) ----

    /** A login's fields as its editor shows them and sends them back. */
    class LoginValues(
        val name: String,
        val username: String,
        val password: String,
        val uris: List<String>,
        val notes: String,
        val totp: String,
        val favorite: Boolean,
    ) {
        fun with(name: String = this.name, username: String = this.username, password: String = this.password): LoginValues =
            LoginValues(name, username, password, uris, notes, totp, favorite)
    }

    /** A secure note's fields as its editor shows them and sends them back. */
    class NoteValues(val name: String, val text: String, val favorite: Boolean) {
        fun with(name: String = this.name, text: String = this.text): NoteValues = NoteValues(name, text, favorite)
    }

    /** A card's fields as its editor shows them and sends them back. */
    class CardValues(
        val name: String,
        val cardholder: String,
        val number: String,
        val expMonth: String,
        val expYear: String,
        val securityCode: String,
        val postalCode: String,
        val notes: String,
        val favorite: Boolean,
    ) {
        fun with(number: String = this.number, postalCode: String = this.postalCode): CardValues =
            CardValues(name, cardholder, number, expMonth, expYear, securityCode, postalCode, notes, favorite)
    }

    // ---- an editor of an existing item ----

    /**
     * What an editor holds from its opening that its save hands back: the item, and [rev], the revision of the item it
     * opened on, where the product hands one to the app (null where core keeps it itself).
     */
    class Opening(val itemId: String, val rev: Long?)

    /**
     * MEANING: an editor of item [itemId] opens, as each app's editor opens (Android, desktop and the iPhone all call
     * [VaultContent.openAttachmentDraft] as their editor opens). The values it shows are read right after, once, by the
     * rig, through [VaultContent.itemDetail] and [VaultContent.revealSecret].
     *
     * TODAY: [VaultContent.openAttachmentDraft], and no revision. MUST BECOME: unchanged where core keeps the revision
     * the editor opened on from this call itself; else the same call and the product's read of the revision the editor
     * opens on (for example a revision on [io.silencelen.andvari.core.app.ItemDetail]), put into [Opening.rev].
     */
    fun openEditor(c: VaultContent, itemId: String): Opening {
        c.openAttachmentDraft(itemId)
        return Opening(itemId, null)
    }

    /**
     * PLACEHOLDER. MEANING: the login editor of [opening] saves [v]: the put goes from the revision the editor OPENED ON,
     * never from the one the device holds at the save, so a change that reached this device meanwhile meets the conflict
     * handling and is kept.
     *
     * TODAY: [VaultContent.saveLogin], which passes no revision: the engine goes from the revision held now
     * ([io.silencelen.andvari.core.client.items.ItemEngine.save], `baseItemRev` null). MUST BECOME: the editors' save
     * as the change makes it: unchanged where core takes the revision from the opening itself; else the product's call
     * with [Opening.rev] passed.
     */
    suspend fun saveLogin(c: VaultContent, opening: Opening, v: LoginValues): ActionResult =
        c.saveLogin(opening.itemId, LoginInput(v.name, v.username, v.password, v.uris, v.notes, v.totp, v.favorite), null)

    /** PLACEHOLDER. As [saveLogin], for the note editor. TODAY: [VaultContent.saveNote], no revision. */
    suspend fun saveNote(c: VaultContent, opening: Opening, v: NoteValues): ActionResult =
        c.saveNote(opening.itemId, NoteInput(v.name, v.text, v.favorite), null)

    /** PLACEHOLDER. As [saveLogin], for the card editor. TODAY: [VaultContent.saveCard], no revision. */
    suspend fun saveCard(c: VaultContent, opening: Opening, v: CardValues): ActionResult =
        c.saveCard(opening.itemId, CardInput(v.name, v.cardholder, v.number, v.expMonth, v.expYear, v.securityCode, v.postalCode, v.notes, v.favorite), null)

    // ---- a new item (no editor of an existing item, so no revision) ----

    /** MEANING: a new login saved into the personal vault. TODAY and after: [VaultContent.saveLogin] with no item. */
    suspend fun addLogin(c: VaultContent, v: LoginValues): ActionResult =
        c.saveLogin(null, LoginInput(v.name, v.username, v.password, v.uris, v.notes, v.totp, v.favorite), null)

    /** MEANING: a new secure note. TODAY and after: [VaultContent.saveNote] with no item. */
    suspend fun addNote(c: VaultContent, v: NoteValues): ActionResult = c.saveNote(null, NoteInput(v.name, v.text, v.favorite), null)

    /** MEANING: a new card. TODAY and after: [VaultContent.saveCard] with no item. */
    suspend fun addCard(c: VaultContent, v: CardValues): ActionResult =
        c.saveCard(null, CardInput(v.name, v.cardholder, v.number, v.expMonth, v.expYear, v.securityCode, v.postalCode, v.notes, v.favorite), null)

    // ---- what the tests read ----

    /**
     * MEANING: the base revision of the put of item [itemId] that waits in this device's queue (the engine queues every
     * save's put before it sends it; offline, it stays there), the last one where there are several; null where none
     * waits.
     *
     * TODAY and after: [VaultCache.pending], read as it is.
     */
    fun queuedBase(cache: VaultCache, itemId: String): Long? =
        cache.pending().lastOrNull { it.itemId == itemId && it.op == MutationOp.PUT }?.baseItemRev

    /**
     * MEANING: the conflict copies of item [itemId] that the person can see on this device: the rows of the vault list
     * ([ContentState.items]) whose id is a conflict copy's id of the item at a revision up to [upToRev], by the shared
     * derivation ([ConflictCopy.id]). Ids, in the list's order.
     *
     * TODAY and after: the list, read as it is.
     */
    fun copiesOf(c: VaultContent, crypto: CryptoProvider, itemId: String, upToRev: Long): List<String> {
        val ids = (1L..upToRev).mapTo(HashSet()) { ConflictCopy.id(crypto, itemId, it) }
        return c.state.items.map { it.itemId }.filter { it in ids }
    }

    /**
     * MEANING: the person on this device is told that item [itemId] met a change made elsewhere, the way a conflict copy
     * is told today: the copy stands in the vault list as an item of its own, beside the item. A conflict copy raises no
     * notice of its own today (no [io.silencelen.andvari.core.client.items.ItemNotice] kind and no [ContentNoticeKind]
     * is about one), so no other notice is asked.
     *
     * TODAY and after: whether [copiesOf] lists one. MUST BECOME: unchanged, unless a written decision adds a notice for
     * a conflict copy; then the read of that notice for [itemId].
     */
    fun told(c: VaultContent, crypto: CryptoProvider, itemId: String, upToRev: Long): Boolean =
        copiesOf(c, crypto, itemId, upToRev).isNotEmpty()
}
