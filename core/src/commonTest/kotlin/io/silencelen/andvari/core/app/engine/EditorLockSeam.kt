package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.iphone.IphoneRow
import io.silencelen.andvari.core.iphone.IphoneTrustModel

/**
 * THE SEAM OF THE CORE TESTS of this set: the only core test file that whoever makes the change may edit, and only to
 * align a name (a function, a parameter, a class, a field, a key) with the code the change adds. The tests were written
 * ahead of the change, from a written review; no assertion, fixture value or rig step outside this file
 * changes without that review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not have: today they compile against the real calls and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning. A body
 * holds no rule of its own (no `if` on the kind, no filter, no test of a name or a value): the rule is the product's. An
 * entry that cannot keep its meaning with the real code is a question for the written review, not an edit.
 */
internal object EditorLockSeam {

    // ---- the names the next unlock says it by ----

    /**
     * PLACEHOLDER. MEANING: the name of the [io.silencelen.andvari.core.app.content.LockCutKind] entry for "a lock closed
     * the editor of an existing item while it held work not saved". Told in the process that noted it, its
     * [io.silencelen.andvari.core.app.content.LockCut.name] is the item's name as the vault holds it (never a name typed
     * into the editor); told from the record at rest alone (the app ended while locked), it has no name.
     *
     * TODAY: a name no entry has. MUST BECOME: the entry's name (unchanged if the entry is called EDIT).
     */
    const val EDIT: String = "EDIT"

    /**
     * PLACEHOLDER. MEANING: the name of the entry for "a lock closed the editor of a new, never saved item while it held
     * something typed or picked". It never has a name: what was typed into the new item is never kept or said.
     *
     * TODAY: a name no entry has. MUST BECOME: the entry's name (unchanged if the entry is called NEW_ITEM).
     */
    const val NEW_ITEM: String = "ADDING"

    // ---- what the apps tell core of an editor ----

    /** MEANING: an editor opened on item [itemId] (null: a new item). TODAY: [VaultContent.openAttachmentDraft]. MUST BECOME: unchanged. */
    fun openEditor(c: VaultContent, itemId: String?) = c.openAttachmentDraft(itemId)

    /** MEANING: the person closed the editor (Cancel, Back, Done). TODAY: [VaultContent.closeAttachmentDraft]. MUST BECOME: unchanged. */
    fun closeEditor(c: VaultContent) = c.closeAttachmentDraft()

    /**
     * PLACEHOLDER. MEANING: the app tells core that the open editor holds work not saved yet ([unsaved] true: a typed
     * field, a generated password, a picked file) or none ([unsaved] false), the call the apps make whenever that turns.
     * It carries no name and no value of any field.
     *
     * TODAY: nothing (core has no such call). MUST BECOME: the product's call, `c.editorUnsaved(unsaved)`.
     */
    @Suppress("UNUSED_PARAMETER")
    fun editorUnsaved(c: VaultContent, unsaved: Boolean) = c.editorUnsaved(unsaved)

    // ---- the ends of a session ----

    /** MEANING: a lock of any kind (pressed, idle, the app leaving the screen). TODAY: [EngineAppApi.lock]. MUST BECOME: unchanged. */
    fun lock(a: EngineAppApi) = a.lock()

    /**
     * MEANING: the app ends because the person closed it (a computer's window closed, the app quit from its menu): the
     * call the apps make for that end. It is not a lock.
     *
     * TODAY: [EngineAppApi.close]. MUST BECOME: unchanged, or the call the apps make for that end.
     */
    fun closedByThePerson(a: EngineAppApi) = a.close()

    // ---- what the next unlock says ----

    /** One thing the content's notice says a lock cut short: its kind's entry name and the name it carries. */
    class Said(val kind: String, val name: String) {
        override fun toString(): String = "$kind<$name>"
    }

    /** MEANING: what the content's notice now says a lock cut short, one by one. TODAY: [io.silencelen.andvari.core.app.content.ContentState.lockCut], mapped. MUST BECOME: unchanged. */
    fun said(c: VaultContent): List<Said> = c.state.lockCut.map { Said(it.kind.name, it.name) }

    /** MEANING: the app reports the notice on show as shown. TODAY: [VaultContent.noticeShown] with its token. MUST BECOME: unchanged. */
    fun reportShown(c: VaultContent) {
        c.state.noticeToken?.let { c.noticeShown(it) }
    }

    // ---- what lies at rest ----

    /**
     * MEANING: the end of the name of the account's record at rest of what a lock cut short (the record an app ended
     * while locked reads at its next start). TODAY: [ContentStores.UNSAVED]. MUST BECOME: unchanged, or the record's name
     * if the editors' entries live in a record of their own.
     */
    const val RECORD: String = ContentStores.UNSAVED

    /**
     * MEANING: the kinds (entry names) of what that record holds, one per entry, as the product reads it; null where it
     * cannot be read. TODAY: [UnsavedAtLock.decode]'s cuts. MUST BECOME: unchanged, or the product's reader of the record.
     */
    fun kindsAtRest(bytes: ByteArray): List<String>? = UnsavedAtLock.decode(bytes)?.cuts?.map { it.first.name }

    // ---- the iPhone's offer of a new password (core's iPhone model) ----

    /** What the iPhone's page draws once the offer's save has answered. */
    class OfferSaid(
        /** The line that says the new password is saved and to change it on the site now. */
        val savedFirst: Boolean,
        /** Any line or press that tells the person to go and change it on the site. */
        val siteStep: Boolean,
        /** The save's own failure line. */
        val failure: Boolean,
    ) {
        override fun toString(): String = "OfferSaid(savedFirst=$savedFirst, siteStep=$siteStep, failure=$failure)"
    }

    /**
     * PLACEHOLDER. MEANING: what the iPhone's page draws now of the offer "make a new password" of a login that refused
     * its password ([IphoneTrustModel.makeBadOfferPassword]), read from the rows drawn ([rows]) and the model ([m]) by
     * row id or placeholder, never by words: the saved-first line, a site step, the save's own failure line.
     *
     * TODAY: none of them (the offer opens the editor with the password unsaved and draws no such line). MUST BECOME:
     * the rows' ids or placeholders the change adds, mapped one to one.
     */
    @Suppress("UNUSED_PARAMETER")
    fun iphoneOfferSaid(m: IphoneTrustModel, rows: List<IphoneRow>): OfferSaid = OfferSaid(savedFirst = false, siteStep = false, failure = false)
}
