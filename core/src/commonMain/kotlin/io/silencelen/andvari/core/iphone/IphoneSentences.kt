package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskOperatorResult
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.ComparisonResult
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionOutcomeUnknownNotice
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.LinkCreateResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultChoiceOwner
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.VaultUnlockResult

// The iPhone's words for what its screen model hands ([IphoneTrustModel]). The model hands values; this file says each
// of them, as the Android app's sentence layer does. The design's sentences come from the shared code's copy
// ([CopyKey], [CopyLine]) as they are; where neither the design nor the owner gave words, the line is a visible
// placeholder ([IphonePlaceholder], shown as `⟦…⟧`), which may not ship. A name a server or a person chose goes into a
// slot as a name ([NameSlot]), never as words of its own.

/** A line of an iPhone screen, and whose words it is. */
sealed class IphoneText {
    /** Words the design or the owner gives (or values the state carries, such as an origin). */
    class Plain internal constructor(val text: String) : IphoneText()

    /**
     * A line of [IphonePlaceholder]: shown in its approved [IphonePlaceholder.words] where it has them, else as a
     * placeholder (its gloss). [ownGloss] is a gloss of the line's own ([IphoneSentences.placeholder]), in place of
     * the placeholder's; a line with one is always shown as a placeholder.
     */
    class Ph internal constructor(
        val placeholder: IphonePlaceholder,
        val args: List<String>,
        val ownGloss: String? = null,
        internal val unnamed: Set<Int> = emptySet(),
    ) : IphoneText()

    /**
     * The text as shown. A placeholder is marked so nobody mistakes it for final copy, once: a value that is itself a
     * placeholder's text loses its own marks inside it, so a placeholder never shows nested in another. Approved words
     * that quote a slot (“{0}”) lose those quotes around a slot in [Ph.unnamed]: the words that stand where no name is
     * known are not a name ([fillNames]).
     */
    fun shown(): String = when (this) {
        is Plain -> text
        is Ph -> if (ownGloss == null && placeholder.words != null) fillNames(placeholder.words, args, unnamed) else "⟦" + (ownGloss ?: placeholder.gloss) +
            (if (args.isEmpty()) "" else ": " + args.joinToString(", ") { unmarked(it) }) + "⟧"
    }

    val isPlaceholder: Boolean get() = this is Ph && (ownGloss != null || placeholder.words == null)

    internal companion object {
        /**
         * A key's sentence, from the shared code: the design's or the owner's approved words. No key of the shared code
         * has an empty sentence; one that did would need a line of its own here before it could be drawn.
         */
        fun of(key: CopyKey): IphoneText = Plain(key.english)

        fun of(line: CopyLine): IphoneText = Plain(line.english)

        /** A key's sentence with [values] in place of `{0}`, `{1}`, … (the way the shared code fills a [CopyLine]). */
        fun of(key: CopyKey, vararg values: String): IphoneText = Plain(fillTemplate(key.english, values.toList()))

        /** [s] without a placeholder's marks anywhere in it. */
        fun unmarked(s: String): String = s.replace("⟦", "").replace("⟧", "")

        fun ph(p: IphonePlaceholder, vararg args: String): IphoneText = Ph(p, args.toList())

        /** Approved words with [values] in place of `{0}`, `{1}`, … (filled the way the shared code fills a key). */
        fun approved(template: String, vararg values: String): IphoneText = Plain(fillTemplate(template, values.toList()))

        /**
         * Approved words whose slots may hold names ([NameSlot]): a name goes in as it is and is quoted once, by the
         * sentence; where no name is known, the words that say so stand there without the sentence's quotes.
         */
        fun approvedNamed(template: String, vararg slots: NameSlot): IphoneText =
            Plain(fillNames(template, slots.map { it.text }, unnamedOf(slots)))

        /** A key's sentence as [of] with values, with [approvedNamed]'s rule for its name slots. */
        fun ofNamed(key: CopyKey, vararg slots: NameSlot): IphoneText =
            Plain(fillNames(key.english, slots.map { it.text }, unnamedOf(slots)))

        /** A placeholder as [ph], with [approvedNamed]'s rule for its name slots once it has words. */
        fun phNamed(p: IphonePlaceholder, vararg slots: NameSlot): IphoneText = Ph(p, slots.map { it.text }, unnamed = unnamedOf(slots))

        private fun unnamedOf(slots: Array<out NameSlot>): Set<Int> = slots.indices.filter { !slots[it].named }.toSet()

        /**
         * What an intent's result says in place: null when it was done; the design's sentence when the result carries
         * one; the owner's approved words where they exist for it ([IphoneOutcomeWords]: a trouble, or the intent's
         * own refusal); otherwise the one refusal line. Never a type's name.
         */
        fun forResult(result: IntentResult, retryAfterSeconds: Int): IphoneText? {
            if (result.done) return null
            // The screen it moves to, or the rows beside it, say it already ([IphoneOutcomeWords.saysNothing]).
            if (result in IphoneOutcomeWords.saysNothing) return null
            result.sentence?.let { return of(it) }
            if (result == VaultActionResult.SENT_PENDING) return Plain(IphoneApproved.VAULT_CHANGE_WAITING)
            // An accept saved whose vault waits for its read: no trouble and nothing to try again.
            if (result == VaultActionResult.ACCEPT_WAITS) return Ph(IphonePlaceholder.INCOMING_ACCEPT_WAITS, emptyList())
            if (result == ComparisonResult.NOT_SAVED) return Plain(IphoneApproved.COMPARE_MATCHED_NOT_SAVED)
            // A move followed or tried again whose data on this device still has not reached the new address.
            if (result == MoveResult.NOT_FINISHED) return Ph(IphonePlaceholder.MOVE_NOT_FINISHED_AGAIN, emptyList())
            result.trouble?.let { return IphoneOutcomeWords.trouble(it, retryAfterSeconds) }
            return IphoneOutcomeWords.refusal(result) ?: Ph(IphonePlaceholder.REFUSAL, emptyList())
        }
    }
}

/**
 * One value of a sentence that may quote it: a name someone chose ([named]), or the words that stand where no name is
 * known, which are not a name to quote. As the shared code fills its own lines.
 */
internal class NameSlot(val text: String, val named: Boolean) {
    companion object {
        /** [name], or [missing]'s words where it is not known (null or blank). */
        fun of(name: String?, missing: IphoneText): NameSlot = if (name.isNullOrBlank()) NameSlot(missing.shown(), named = false) else NameSlot(name, named = true)

        /** A value that is no name (a count, a date, an address), quoted as the sentence quotes it. */
        fun said(text: String): NameSlot = NameSlot(text, named = true)
    }
}

/**
 * [template] filled as [fillTemplate] does, except that a slot in [unnamed] that the template quotes (“{n}”) goes in
 * without those quotes. One pass, so a value that itself reads "{0}" is copied and never filled in again.
 */
internal fun fillNames(template: String, values: List<String>, unnamed: Set<Int>): String {
    if (unnamed.isEmpty()) return fillTemplate(template, values)
    val out = StringBuilder(template.length + 32)
    var i = 0
    while (i < template.length) {
        val quoted = template[i] == '“' && i + 1 < template.length && template[i + 1] == '{'
        val open = if (quoted) i + 1 else i
        val close = if (template[open] == '{') template.indexOf('}', open) else -1
        val index = if (close > open + 1) template.substring(open + 1, close).toIntOrNull()?.takeIf { it in values.indices } else null
        if (index == null) {
            out.append(template[i])
            i++
            continue
        }
        val closed = quoted && close + 1 < template.length && template[close + 1] == '”'
        if (closed && index in unnamed) {
            out.append(values[index])
            i = close + 2
        } else {
            if (quoted) out.append('“')
            out.append(values[index])
            i = close + 1
        }
    }
    return out.toString()
}

/** [template] with [values] in place of `{0}`, `{1}`, …: one pass, so a value that itself reads "{0}" is copied. */
internal fun fillTemplate(template: String, values: List<String>): String {
    val out = StringBuilder(template.length + 32)
    var i = 0
    while (i < template.length) {
        val close = if (template[i] == '{') template.indexOf('}', i) else -1
        val index = if (close > i + 1) template.substring(i + 1, close).toIntOrNull() else null
        if (index != null && index in values.indices) {
            out.append(values[index])
            i = close + 1
        } else {
            out.append(template[i])
            i++
        }
    }
    return out.toString()
}

/**
 * Words the owner approved for the Android app where the design gave none, which an iPhone screen says too (decided on
 * 24 November 2026: the iPhone uses the Android app's approved words wherever they fit). Each is used exactly as
 * approved.
 */
internal object IphoneApproved {
    /** The codes matched and this device recorded it, but the account could not be told ([ComparisonResult.NOT_SAVED]). */
    const val COMPARE_MATCHED_NOT_SAVED =
        "The codes match, but andvari couldn't record it in your account, so your other devices don't know yet. Try again."

    /** Settings' note that old stores the first-launch wipe could not delete are still there ([io.silencelen.andvari.core.app.OldDataLeft]). */
    const val OLD_DATA_NOT_REMOVED_TITLE = "Some old andvari data is still on this device"

    /** The first notice's body under [OLD_DATA_NOT_REMOVED_TITLE], above whatever screen stands, until the person is told. */
    const val OLD_DATA_NOT_REMOVED_BODY =
        "andvari couldn't remove data that an earlier version left on this device. This version never opens it. andvari will try again each time it starts."

    /** {0} the contact's label. Beside this device's own code. */
    const val COMPARE_READ_THIS = "Read this to {0}."

    /** {0} the contact's label. Beside the field for the other person's six digits. */
    const val COMPARE_TYPE_THEIRS = "Ask {0} to read the code on their device, then type it here."

    const val VAULT_HISTORY_FORKED =
        "This shared vault's history has two versions that can't both be true. The server may be misbehaving. The vault is read-only on this device from now on. You can still read it, copy items out, or remove it from this device."

    const val VAULT_KEY_MISSING =
        "The server didn't give this device a key that opens this vault, so nothing in it can be shown here. Try again later. If it stays closed, ask the vault's owner to share it with you again. If you own it, open it on another of your devices and use Move everything to a new vault."

    /** Where the change was made ([VaultActionResult.SENT_PENDING]). */
    const val VAULT_CHANGE_WAITING =
        "andvari sent your change but got no answer from this server, so it can't tell yet whether it went through. It will keep sending the same change until the server confirms it. You don't need to do it again."

    /** The Trust Gate's title in the `kind`-change wording, which the design gives none for. */
    const val GATE_TITLE_KIND_CHANGE = "This server says it changed"

    /** The Trust Gate's confirm in the `kind`-change wording. */
    const val GATE_KIND_CHANGE_CONTINUE = "Continue"

    /** The Trust Gate's second press in the `kind`-change wording: the question is put off until the next unlock. */
    const val GATE_KIND_CHANGE_NOT_NOW = "Not now"

    /** A server's newer card that does not verify ([io.silencelen.andvari.core.app.InstanceCardState.NotVerified]). */
    const val CARD_NOT_VERIFIED =
        "This server showed an update to its identity card that andvari can't verify. andvari ignored it and kept the card it had already checked. If this message stays, ask the operator what happened."

    /** The title of a server whose record on this device does not decode ([io.silencelen.andvari.core.app.InstanceCardState.Damaged]). */
    const val CARD_RECORD_DAMAGED_TITLE = "andvari can't read its record of this server"

    /** {0} the server's address. Two paragraphs. */
    const val CARD_RECORD_DAMAGED_BODY =
        "The record this device keeps of the identity of {0} is damaged, or comes from a newer version of andvari. Without it andvari can't tell whether this is still the same server, so it has stopped using it on this device.\nIf you went back to an older version of andvari, update it. Otherwise choose Forget this server and connect again. That removes this server's data from this device, including changes that hadn't synced. Your account on the server is not affected."

    /** The title of a move to an address this device already pins, which is not followed. */
    const val CARD_MOVE_NOT_FOLLOWED_TITLE = "andvari didn't follow this move"

    /** {0} the address the server says it moved to. */
    const val CARD_MOVE_NOT_FOLLOWED_BODY =
        "This device already knows {0} as a server, and a move never replaces a server this device already knows. Nothing changed. If you set it up on this device yourself, as this server's new address, sign out and sign in there. If you didn't, ask this server's operator what happened."

    /** The title of the check of the account a recovery delivered, above its account ID. */
    const val RECOVERY_CHECK_ACCOUNT_TITLE = "Is this your account?"

    /** The check's press for an account ID that is not the person's. */
    const val RECOVERY_CHECK_ACCOUNT_DIFFERENT = "It's different"

    /** The check's quiet press that leaves it unanswered, the request kept. */
    const val RECOVERY_CHECK_ACCOUNT_NOT_NOW = "Not now"

    /** Under the line of a person another of the account's devices made, above its two presses. */
    const val PERSON_FROM_OTHER_DEVICE_HINT = "If you don't recognize them, choose Don't use."

    /** The press that makes such a person current on this device. */
    const val PERSON_USE_ON_THIS_DEVICE = "Use on this device"

    /** The quiet press that does not use such a person on this device. */
    const val PERSON_DONT_USE = "Don't use"

    /** The Trust Gate's caution for an internationalised address shown in its `xn--` form. */
    const val PUNYCODE_CAUTION =
        "This address uses international characters, shown above in their punycode (xn--) form. Check it is exactly the server you expect — lookalike letters are a known phishing trick."

    /** The Trust Gate's caution for a plain http address on this device (127.0.0.1). */
    const val HTTP_LOOPBACK_CAUTION =
        "This is an unencrypted http:// address on this device. Traffic to it never leaves the phone, so it isn't exposed to the network."

    /** The title of the screen where the address dialed served a card made for another address. */
    const val CARD_OTHER_ADDRESS_TITLE = "This address doesn't match what the server showed"

    /** {0} the address that was typed or scanned, whole; {1} the address the card names. */
    const val CARD_OTHER_ADDRESS_BODY =
        "The server at {0} showed what checks out as the identity of a server at a different address, {1}. andvari didn't connect, and nothing of yours was sent. The address may be wrong, the server may have moved, or someone may be imitating it. Check the address with the server's admin."

    /** {0} the sender's name as the server reports it. */
    const val INCOMING_CONFIRM_FIRST = "{0} wants to share a vault with you. Confirm them on this device first."

    /** {0} the sender's name as the server reports it. A contact whose keys can't be confirmed any more; no confirm button. */
    const val INCOMING_LINK_AGAIN = "{0} wants to share a vault with you. Connect with them again first: andvari can't confirm their keys any more. Then you can accept it."

    /** The same where the server names no sender. */
    const val INCOMING_LINK_AGAIN_UNNAMED =
        "Someone wants to share a vault with you, but andvari can't confirm their keys any more. Connect again with the person who shared it, then you can accept it."

    /** Under a vault shared by a contact who must be connected again: the contact's detail with no name. */
    const val LINK_AGAIN_DETAIL_NO_NAME =
        "andvari can't confirm this person's keys any more. Until you connect again with a new connect link, andvari shares nothing new with them and accepts nothing from them as theirs. Vaults you already share with them stay as they are."

    /** Stands in for the vault's name, which nothing decrypted. */
    const val VAULT_KEY_MISSING_TITLE = "A shared vault andvari can't open"

    /** The mark on the vault's row until the server confirms. */
    const val VAULT_CHANGE_WAITING_MARK = "waiting for the server"

    /** {0} the member's label, {1} the vault's name, {2} the day the offer ends. The note while the offer is open. */
    const val OWNERSHIP_OFFER_NOTE = "You asked {0} to take over “{1}”. They can accept until {2}."

    /** Entry 26, the dialog before the offer: {0} the member's label, {1} the vault's name. */
    const val OWNERSHIP_OFFER_TITLE = "Make {0} the owner of “{1}”?"

    /** {0} the member's label. The confirm button; the other is the existing [CopyKey.CANCEL]. */
    const val OWNERSHIP_OFFER_ASK = "Ask {0} to take over"

    /** The dialog's body. It names 14 days, which core's offer now lasts (`OwnershipOffer.DAYS`). */
    const val OWNERSHIP_OFFER_BODY =
        "Nothing changes until they accept in their app. They have 14 days, and you can cancel until then. Afterwards they manage the vault's members, and only they can rename it, hand it over or delete it. You stay in it as a writer."

    /** Under a vault's members while the list may be incomplete. */
    const val MEMBERS_MAY_BE_INCOMPLETE_WHY = "An item in this vault mentions history the server hasn't shown, so there may be members this device can't see."

    /** Under the people while this device put their list off; its press raises the list again. */
    const val PEOPLE_NOT_REVIEWED = "You haven't said which of these people to use on this device. Vaults they share with you wait until you do."

    /** The press under [PEOPLE_NOT_REVIEWED]. */
    const val PEOPLE_REVIEW_THE_LIST = "Review the list"
}

/** A line with a count before its noun: [one], whose words carry the 1 and the noun for one, when [n] is 1; otherwise [many] with [slots] and then the count, which is its last value. */
internal fun counted(n: Long, many: IphonePlaceholder, one: IphonePlaceholder, vararg slots: String): IphoneText =
    if (n == 1L) IphoneText.ph(one, *slots) else IphoneText.ph(many, *slots, n.toString())

/**
 * The lines of the iPhone's screens the design does not give. Each is shown as `⟦gloss⟧` until it has [words]; the
 * gloss says what the line is for and is not proposed wording. An entry of the same name as one of the Android app's
 * has that entry's gloss, and its words where that entry has words; some have approved words here that the Android
 * app's entry does not have yet. An entry carries its own gloss and words where the Android app's sentence is not true
 * of an iPhone.
 */
enum class IphonePlaceholder(val gloss: String, val words: String? = null) {
    // ---- generic ----
    INCOMING_ACCEPT_WAITS(
        "your accept is saved: the vault opens here once this device has read its history",
        words = "You accepted. The vault opens here once it has synced. You don't need to do anything.",
    ),
    // ---- under an offered vault whose sender's codes were not compared on this account (the short form of the line) ----
    INCOMING_UNCOMPARED("codes not compared: compare them before you accept", words = "codes not compared: compare them before you accept"),
    REFUSAL("result without wording", words = "andvari couldn't do that."),
    WORKING("working", words = "Working…"),

    // ---- the eye beside a hidden field: spoken only, never drawn; {0} the field's own label as drawn ----
    SHOW_FIELD_NAMED("show the hidden value of (field)", words = "Show {0}"),
    HIDE_FIELD_NAMED("hide the shown value of (field)", words = "Hide {0}"),
    EDITOR_SECRET_KEPT_HINT("a stored secret field the editor keeps as it is (field)", words = "{0}, unchanged. Type a new one to replace it."),

    // ---- the model's own lines ----
    RECOVERY_IDLE_DROPPED("the recovery was left unattended and was dropped", words = "This recovery took too long, so it was stopped. Nothing changed. Start again."),
    LOCK_OVERTOOK("not done: andvari locked before this finished; do it again once unlocked", words = "andvari locked before this was done. Do it again once you've unlocked."),
    SESSION_ENDED_OVERTOOK("not done: the server ended this phone's session before this finished; it cannot be done again in this session (the screen says what you can do now)", words = "This wasn't done: your server signed this phone out before it finished, so it can't be done again until you sign in. The screen shows what you can do now."),
    PERSON_ENDED_OVERTOOK("not done: this was still under way when you signed out, deleted the account, forgot the server or switched to another server here; nothing of it was done", words = "This wasn't done: you signed out, deleted the account, forgot the server or switched servers before it finished."),
    VAULT_WENT_WRONG("something went wrong with this vault; your other vaults and the rest of andvari still work", words = "Something went wrong with this vault. Your other vaults and the rest of andvari still work."),
    WENT_WRONG("something went wrong here; nothing else is affected, and you can try again", words = "Something went wrong here. Nothing else is affected, and you can try again."),

    // ---- a second account while a server-ended one is kept ----
    KEPT_ACCOUNT_SIGN_OUT_FIRST("this phone keeps another account that its server signed out: sign out of it first (account, server, address)", words = "This device still keeps {0} on {1} ({2}), which its server signed out. Sign out of it first."),
    KEPT_ACCOUNT_PASSWORD_IN_FORCE("your new master password is in force, but this phone keeps another account that its server signed out: sign out of it, then sign in with the new password (account, server, address)", words = "Your new master password is set. This device still keeps {0} on {1} ({2}), which its server signed out. Sign out of it first, then sign in with your new master password."),
    KEPT_ACCOUNT_SIGN_OUT_FIRST_NOT_CONFIRMED("this phone keeps another account whose session it could not confirm with its server in time (nothing was sent again, so no other session ended): sign out of it first (account, server, address)", words = "This device still keeps {0} on {1} ({2}), and andvari couldn't reach its server in time to confirm that account's sign-in. Sign out of it first, then try again."),
    KEPT_ACCOUNT_PASSWORD_IN_FORCE_NOT_CONFIRMED("your new master password is in force, but this phone keeps another account whose session it could not confirm with its server in time: sign out of it, then sign in with the new password (account, server, address)", words = "Your new master password is set. This device still keeps {0} on {1} ({2}), and andvari couldn't reach its server in time to confirm that account's sign-in. Sign out of it first, then sign in with your new master password."),
    KEPT_ACCOUNT_SIGN_OUT("sign out of that account", words = "Sign out of that account"),
    /** {0} the kept account, {1} its server's name, {2} the server's address. */
    KEPT_ACCOUNT_SIGN_OUT_WARNING(
        "signing out deletes this phone's copy of (account) on (server, address), with any changes not yet sent; it cannot be undone",
        words = "Signing out removes {0} on {1} ({2}) from this device. Changes that haven't synced yet are lost for good. Your account on the server isn't affected.",
    ),

    // ---- the ways out of the keeper's own stops ----
    COPY_REMOVE("remove this phone's copy of the account (it says first how many changes were not sent, or that it cannot tell)", words = "Remove this device's copy"),
    /** {0} the kept account, {1} its server's name, {2} the server's address. */
    COPY_REMOVE_WARNING("removing deletes this phone's copy of (account) on (server, address), with any changes not yet sent; it cannot be undone; then sign in, or recover the account, again", words = "This deletes this device's copy of {0} on {1} ({2}). Changes on this device that haven't synced yet are lost, and that can't be undone. Afterwards, sign in or recover the account again."),

    // ---- the model's notices ----
    SAVED_SIGN_IN_UNREADABLE("this device's saved sign-in can't be read right now; it is kept, and andvari reads it again at its next start (signing in again replaces it)", words = "andvari couldn't read the sign-in saved on this device. Sign in again to use your account here."),
    SIGN_IN_CODE_STEP_SPENT(
        "this two-step step has ended: the server will not take another code for it; start the sign-in again with your master password",
        words = "That two-step code didn't work, and this step of the sign-in has ended. Start the sign-in again with your master password.",
    ),
    KIT_COVERED("the kit was hidden when andvari went to the background", words = "andvari hid your kit while it was in the background. Choose Show the kit again to see it."),

    /** The iPhone's own: the cover a fault in the kit's own work makes while the app stays on screen. */
    KIT_COVERED_BY_FAULT(
        "the kit was hidden and closed because something went wrong while it was on show; it cannot be shown again",
        words = "Something went wrong, so andvari hid your kit and closed it.",
    ),

    /** The iPhone's own: the line in the place of the kit's reveal while the phone's screen is captured. */
    KIT_HIDDEN_WHILE_CAPTURED(
        "the kit is hidden while the screen is recorded, mirrored or shown over AirPlay; it comes back when that ends",
        words = "Your recovery kit is hidden while your screen is recorded or shown on another screen.",
    ),

    /** The iPhone's own: the line on the kit's reveal after a screenshot of the kit, once. */
    KIT_SCREENSHOT_TAKEN(
        "a screenshot of the kit is a copy of it, perhaps already in Photos or iCloud, and with it alone the account can be taken; delete it, then print the kit and keep the paper",
        words = "That screenshot is a copy of your recovery kit, and it may already be in Photos or iCloud. With it alone, someone could take over your account, even with two-step sign-in on. Delete it from Photos, including Recently Deleted, then print the kit and keep the paper somewhere safe.",
    ),

    /** {0} the kit's day, as the phone writes a date in its own language: the month as a word, no time. */
    KIT_MADE_ON("made on", words = "Made on {0}"),
    LOCK_DELETION_OUTCOME_UNKNOWN("we cannot tell yet whether your account was deleted", words = "andvari asked the server to delete your account and got no answer, so it can't tell yet whether your account was deleted."),
    DELETION_CANNOT_TELL("andvari can't tell yet whether your account was deleted; this phone keeps its copy; sign in again to find out", words = "The server signed this device out while your account was being deleted, so andvari can't tell whether it was deleted, and the copy on this device is kept. Sign in again to find out: if your account still exists, you can."),
    DELETION_CANNOT_TELL_NO_COPY(
        "andvari can't tell yet whether your account was deleted; this phone keeps no copy of it; sign in again to find out: if your account still exists, you can",
        words = "andvari can't tell yet whether your account was deleted, and this phone keeps no copy of it. Sign in again to find out: if it opens, your account is still there.",
    ),

    // ---- the asks ----
    SIGN_OUT("sign out", words = "Sign out"),
    SIGN_OUT_CONFIRM("sign out of this device?", words = "Sign out of this device?"),
    STAY_SIGNED_IN("stay signed in", words = "Stay signed in"),
    SIGN_OUT_BODY("signing out removes this device's copy of the account and its quick unlock; signing in again needs the master password and the server", words = "Signing out removes your vault from this device, including changes that haven't synced. Your account on the server isn't affected."),
    SIGN_OUT_SECOND_CONFIRM("second confirmation's title: sign out of this phone although what was not sent is lost?", words = "Sign out anyway?"),
    SIGN_OUT_ALL_THE_SAME("second confirmation's button: sign out all the same, losing what was not sent", words = "Sign out anyway"),
    SWITCH_SECOND_CONFIRM("second confirmation's title: switch to the other server although what was not sent is lost?", words = "Switch servers anyway?"),
    SWITCH_ALL_THE_SAME("second confirmation's button: switch all the same, losing what was not sent", words = "Switch anyway"),
    FORGET_UNKNOWN_DELETION_CONFIRM("the button of the second step: forget this account on this phone now (the server is kept)", words = "Forget it on this phone"),
    OPERATOR_HELD_REMOVE_CONFIRM("remove it from this phone", words = "Remove it from this phone"),
    OPERATOR_HELD_REMOVE("remove this account from this phone", words = "Remove this account from this phone"),
    SIGN_IN_KEYS_WAY_OUT("what you can do: contact whoever runs this server; if you are sure, sign out of this phone's copy of the account (changes not sent go with it) and sign in again", words = "Ask the server's admin what changed. If you're sure the server is right, sign out and sign in again: signing out first says how many changes haven't synced, and they're lost."),

    // ---- the first two entry screens: their back and close buttons, their notices and the sign-up lines ----
    BACK("back", words = "Back"),
    START_OVER("start over", words = "Start over"),
    DISMISS("dismiss", words = "Close"),
    MOVE_STORED_COPY("copy them into the new vault", words = "Copy them into the new vault"),
    WAITING_UNDO_VAULT_GONE("this vault is not on this device now; nothing was changed", words = "This vault isn't on this device now. Nothing was changed."),
    WAITING_UNDO_MEMBER_NOT_LISTED("they are not a member of this vault now; nothing was changed", words = "They aren't a member of this vault now. Nothing was changed."),
    WAITING_UNDO_CONTACT_NOT_HERE("they are not a contact on this device; nothing was changed", words = "They aren't one of your contacts on this device now. Nothing was changed."),

    /** {0} the member the change names, {1} the role it gives. */
    WAITING_KIND_ADD("this change adds a member: (person), as (role)", words = "This change adds {0} as a {1}."),

    /** {0} the member the change names. */
    WAITING_KIND_REMOVE("this change removes a member: (person)", words = "This change removes {0}."),

    /** {0} the member the change names, {1} the role they hold now, {2} the role it gives. */
    WAITING_KIND_ROLE("this change gives a member another role: (person), from (role now) to (new role)", words = "This change makes {0} a {2} instead of a {1}."),

    /** {0} the member the change names, {1} the role it gives. */
    WAITING_KIND_ROLE_TO("this change gives a member another role: (person), to (new role)", words = "This change makes {0} a {1}."),

    /** {0} the member the change names. */
    WAITING_KIND_OFFER("this change offers a member the vault's ownership: (person)", words = "This change asks {0} to take over this vault."),

    /** The press under [io.silencelen.andvari.core.app.SharedVaultRow.frozenMoveClose], the shared code's line of what it does. */
    MOVE_FROZEN_CLOSE_BUTTON("close this move", words = "Close this move"),
    RESUME_OPERATOR_HELP("resume the request for the operator's help", words = "Check on your request for help"),
    NOTICE_SIGNED_OUT_BY_SERVER("notice: the server ended this device's session", words = "You were signed out on this device. This can happen when the device is removed from your account, when your master password is changed or reset on another device, when the server's admin turns your account off, or when the sign-in here has run out. Sign in again to carry on."),
    NOTICE_OPERATOR_NEEDS_COMPUTER("notice: this account now runs the server, so this phone signed it out; use the desktop app or the command-line tool", words = "This is the server's admin account. It can only be used in the andvari desktop app or in andvari-cli, so andvari doesn't keep it on this phone."),
    RECOVERY_CHECK_STOPPED("notice: the recovery stopped because the account the operator restored is not the person's own; nothing was changed", words = "andvari stopped. No password was set and nothing was changed. Tell the operator that the account they restored wasn't yours."),
    FIRST_SIGNUP_CLOSED("the first screen's second button while sign-up is closed", words = "Sign-up is closed right now"),
    FIRST_SIGNUP_CLOSED_LINE("the line under the first screen's second button while sign-up is closed", words = "You can still sign in to an account you already have."),
    FIRST_SIGNUP_INVITATION_ONLY("the first screen's second button while sign-up needs an invitation", words = "Sign-up is invitation-only right now"),
    FIRST_SIGNUP_INVITATION_ONLY_LINE("the line under the first screen's second button while sign-up needs an invitation (the first button's label)", words = "If someone sent you an invitation link, use {0}."),

    // ---- the sign-in's choice of a server ----
    PUBLIC_INSTANCE_CHOICE("the public instance", words = "andvari"),
    SERVER_ADDRESS_FIELD("server address", words = "Server address"),
    SUBMIT_ADDRESS("connect", words = "Connect"),

    // ---- linking this device ----
    CONTINUE("continue", words = "Continue"),
    LINK_FIELD("paste a link here", words = "Paste the link here"),
    SCAN_OPEN("scan the QR code with the camera", words = "Scan with the camera"),
    SCAN_STOP("stop scanning", words = "Stop scanning"),
    SCAN_POINT("point the camera at the QR code", words = "Point the camera at the QR code."),

    /** The iPhone's own: spoken only, never drawn: the name a screen reader hears on the camera's live picture. */
    SCAN_CAMERA_VIEW("the camera's live picture", words = "Camera view"),
    SCAN_NOT_ALLOWED("the camera is not allowed: use the field below instead", words = "andvari isn't allowed to use the camera. Use the field below, or allow the camera for andvari in your phone's settings."),
    SCAN_NO_CAMERA("this phone has no camera: use the field below instead", words = "This phone has no camera andvari can use. Use the field below."),
    SCAN_CAMERA_FAILED("the camera did not start: use the field below instead", words = "The camera didn't start. Use the field below, or try again."),

    // ---- a recovery kit ----
    KIT_TEXT_FIELD("recovery kit text", words = "Your kit's text"),
    KIT_GROUPS_FIELD("the eleven groups of your kit", words = "The 11 groups on your kit"),

    // ---- an invitation opened without an account on its server ----
    CREATE_ACCOUNT_BUTTON("create account", words = "Create account"),

    // ---- the sign-in ----
    EMAIL_FIELD("email address", words = "Email address"),
    PASSWORD_FIELD("master password", words = "Master password"),
    UNLOCK_BUTTON("unlock", words = "Unlock"),
    UNLOCKING("unlocking", words = "Unlocking…"),
    UNLOCK_STALE("the unlock did not run: another one was running, or the app locked meanwhile; try again", words = "That unlock didn't finish. Try again."),
    SIGNED_OUT_BY_SERVER("the server signed this device out; the master password opens this device's copy, read-only", words = "The server signed this device out. Your master password still opens the copy here, read-only. Sign in again to sync and make changes."),
    SIGN_IN_AGAIN("sign in again", words = "Sign in again"),
    LOCK_PREVIOUS_PASSWORD_OPENS("your master password was changed, but this device's copy still opens with the previous one", words = "Your master password was changed, but on this device andvari still opens with your previous one."),
    UNLOCK_WRONG_PASSWORD("the master password is wrong", words = "That master password isn't right."),
    LOCK("lock", words = "Lock"),
    VAULT_SEARCH("search vault", words = "Search your vault"),

    /** The vault list's large title, read as the page's heading. */
    VAULT_TITLE("the vault list's title", words = "Vault"),

    /** Spoken only: the words of the bar's sort-and-filter menu press, drawn as its symbol. */
    VAULT_SORT_FILTER("sort and filter the list", words = "Sort and filter"),

    /** The bar's New menu: its three items, and the words of its press, spoken only, drawn as its symbol. */
    NEW_LOGIN("new login", words = "New login"),
    NEW_CARD("new card", words = "New card"),
    NEW_NOTE("new note", words = "New note"),
    NEW_ITEM("new item: the menu of the three", words = "New item"),
    VAULT_EMPTY("no items", words = "Nothing here yet."),
    ITEM_WAITING("not on the server yet", words = "Not on the server yet"),
    KIND_LOGIN("login", words = "Login"),
    KIND_CARD("card", words = "Card"),
    KIND_NOTE("secure note", words = "Secure note"),
    KIND_OTHER("item", words = "Item"),
    VAULT_NO_MATCH("nothing matches", words = "Nothing matches."),
    SYNC_NOT_YET("showing this device's copy; not synced yet", words = "Showing the copy on this device. It hasn't synced yet."),
    SYNC_OFFLINE("offline; showing this device's copy; changes waiting", words = "Offline. Showing the copy on this device. Changes waiting to be sent: {0}"),
    SYNC_QUEUED("changes waiting to send", words = "Changes waiting to be sent: {0}"),
    SYNC_ROLLBACK("the server sent an older vault; nothing of it was used", words = "The server sent an older version of your vault, so andvari kept the one it has."),
    SYNC_REFUSED("the server refused the sync", words = "The server refused to sync, so you're seeing the copy on this device."),
    SYNC_STOPPED("server stopped on this device: readable, nothing can be saved", words = "andvari stopped using this server on this device. You can still read what's here, but nothing can be saved."),
    CLOSE("close", words = "Close"),
    LIST_SORT_NAME("sort: name", words = "Sort: name"),
    LIST_SORT_RECENT("sort: recently updated", words = "Sort: recently updated"),
    LIST_ALL_TYPES("all types", words = "All types"),
    LIST_LOGINS("logins", words = "Logins"),
    LIST_NOTES("notes", words = "Notes"),
    LIST_CARDS("cards", words = "Cards"),
    LIST_ALL_VAULTS("all vaults", words = "All vaults"),
    TRASH("trash", words = "Trash"),
    TRASH_DELETED_ON("deleted", words = "Deleted {0}"),
    TRASH_NOT_READ_YET("not read yet; restore reads it first", words = "Not read yet. Restore reads it first."),
    TRASH_UNREADABLE("no readable version: it can only be deleted forever", words = "No version of this item can be read, so it can only be deleted forever."),
    TRASH_PURGE("delete forever", words = "Delete forever"),
    TRASH_PURGE_CONFIRM("delete forever, now", words = "Delete it forever now"),
    SHARING("sharing: shared vaults, people, links", words = "Sharing"),
    SHARED_VAULTS("shared vaults", words = "Shared vaults"),
    VAULT_YOU("you", words = "You"),
    VAULT_OWNER("owner", words = "Owner: {0}"),
    VAULT_REMOVED_BY_OWNER("the owner removed you from this vault", words = "The owner removed you from this vault."),
    VAULT_DELETED_IN_GRACE("deleted; can be restored until", words = "Deleted. It can be restored until {0}."),
    RECENTLY_DELETED("recently deleted shared vaults", words = "Recently deleted shared vaults"),
    RECENTLY_DELETED_NONE("no shared vault deleted recently", words = "No shared vault was deleted recently."),
    VAULT_HELD_UNTIL("this device keeps a copy until", words = "This device keeps a copy until {0}."),
    VAULT_OFFER("ownership offered to", words = "{0} has been asked to become this vault's owner."),
    VAULT_OFFER_TO_YOU("you were offered this vault's ownership", words = "You've been asked to become this vault's owner. As its owner you would manage its members, and only you could rename it, hand it over or delete it."),
    VAULT_NAME_IN_LINE_NOT_KNOWN("a vault whose name this phone does not know", words = "a vault whose name this device doesn't know"),
    VAULT_NAME_NOT_KNOWN("a shared vault whose name you will see once you accept it", words = "You'll see this vault's name once you accept it."),
    VAULT_NAME_NOT_KNOWN_TITLE("a vault whose name this device does not know, as its name", words = "A vault whose name this device doesn't know"),
    VAULT_NAME_FIELD("vault name", words = "Vault name"),
    VAULT_RENAME("rename this vault", words = "Rename"),
    VAULT_RENAME_SAVE("save the new name", words = "Save name"),
    VAULT_RENAME_NOT_DONE("the vault was not renamed", words = "The vault wasn't renamed."),
    MOVE_CONNECT_FIRST("connect with this person first", words = "Connect with this person first."),
    MOVE_PROGRESS("copied (n) of (total)", words = "Copied {0} of {1}"),
    MOVE_REMOVING("being removed, and not added to the new vault", words = "{0} is removed from the old vault first, and isn't added to the new vault."),
    MOVE_STOPPED_REMOVING_MEMBER("the move stopped while removing the member from the old vault", words = "The move stopped while removing the member from the old vault."),
    MOVE_STOPPED_MAKING_VAULT("the move stopped while making the new vault", words = "The move stopped while making the new vault."),
    MOVE_STOPPED_COPYING("the move stopped while copying the items", words = "The move stopped while copying the items."),
    MOVE_STOPPED_ADDING_MEMBERS("the move stopped while adding the members to the new vault", words = "The move stopped while adding the members to the new vault."),
    MOVE_STOPPED_DELETING_OLD("the move stopped while deleting the old vault", words = "The move stopped while deleting the old vault."),
    MOVE_FINISHED_INTO("moved into the new vault (vault), items copied (n)", words = "Done. {1} items are in “{0}” now."),
    MOVE_FINISHED_INTO_ONE("done: one item is in the new vault now (vault)", words = "Done. 1 item is in “{0}” now."),
    VAULT_CREATE("create a shared vault", words = "Create a shared vault"),
    PROMPTS("waiting for your answer", words = "Waiting for your answer"),
    VAULT_RESTORE("restore", words = "Restore"),
    VAULT_DELETE("delete this vault", words = "Delete this vault"),
    VAULT_LEAVE("leave this vault", words = "Leave this vault"),
    VAULT_LEAVE_QUESTION("the question before leaving a shared vault, naming it (vault)", words = "Leave “{0}”?"),
    VAULT_LEAVE_QUESTION_UNNAMED("the question before leaving a shared vault whose name is not known", words = "Leave this vault?"),
    VAULT_LEAVE_UNDER("under the question before leaving: access is lost on every device, changes not synced are lost, only the owner can add you back", words = "You'll lose access to it on all your devices, and changes to it that haven't synced are lost. Everyone else keeps it, and only its owner can add you back."),
    VAULT_LEAVE_YES("the yes of the question before leaving a shared vault", words = "Leave vault"),
    VAULT_ACCEPT_OWNERSHIP("accept ownership", words = "Become the owner"),
    VAULT_CANCEL_OFFER("cancel the offer", words = "Cancel the offer"),
    VAULT_SAVE_ELSEWHERE("save its items in my own vault", words = "Copy its items to your personal vault"),
    HELD_REMOVE_CONFIRM("remove this device's copy? the server is not told", words = "Remove this vault's copy from this device? Nothing is sent to the server."),
    HELD_REMOVE_CONFIRM_WAITING_ONE("remove this device's copy? one change made on this device has not reached the server and is lost with the copy; nothing is sent to the server", words = "Remove this vault's copy from this device? 1 change you made in it hasn't synced yet. If you continue, it's lost with the copy. Nothing is sent to the server."),
    HELD_REMOVE_CONFIRM_WAITING("remove this device's copy? this many changes made on this device have not reached the server and are lost with the copy; nothing is sent to the server (count)", words = "Remove this vault's copy from this device? {0} changes you made in it haven't synced yet. If you continue, they're lost with the copy. Nothing is sent to the server."),
    RECENTLY_REMOVED("recently removed", words = "Recently removed"),
    COPYING("copying items", words = "Copying {0} of {1}…"),
    HELD_ITEM_COUNT("items", words = "Items: {0}"),
    HELD_COPY_TO_PERSONAL("copy its items to your personal vault", words = "Copy its items to your personal vault"),
    VAULT_MEMBERS("members", words = "Members"),
    VAULT_MEMBERS_OF("members of", words = "Members of {0}"),
    LINK_ROLE_SWITCH("switch between reader and writer", words = "Change role"),
    LINK_LIFETIME("how long the link works", words = "How long the link works"),
    LINK_CREATE("make a connect link", words = "Make a connect link"),
    LINK_LIFETIME_IN_PERSON("for while you are together: (n) minutes", words = "{0} minutes, while you're together"),
    LINK_LIFETIME_MINUTES("(n) minutes", words = "{0} minutes"),
    LINK_LIFETIME_HOURS("(n) hours", words = "{0} hours"),
    LINK_LIFETIME_A_DAY("a day", words = "1 day"),
    LINK_LIFETIME_DAYS("(n) days, the longest", words = "{0} days, the longest"),
    ROLE_CHANGE_ASK("change this person's role? (person), (new role)", words = "Make {0} a {1}?"),
    ROLE_CHANGE_CONFIRM("change role", words = "Change role"),
    ROLE_WRITER_ALLOWS("a writer can add, change and delete this vault's items", words = "A writer can add, change and delete the items in this vault."),
    ROLE_READER_ALLOWS("a reader can see this vault's items but not change them", words = "A reader can see the items in this vault but can't change them."),
    VAULT_REMOVE_MEMBER("remove", words = "Remove"),
    VAULT_REMOVE_MEMBER_ASK("remove this person from this vault? (person)", words = "Remove {0} from this vault?"),
    VAULT_OFFER_OWNERSHIP("offer ownership", words = "Make owner"),
    LINK_RELEASE_SHARE("share now", words = "Share now"),
    VAULT_ADD_MEMBER("add someone", words = "Add someone"),
    VAULT_ADD_THIS_PERSON("add (person) as a reader", words = "Add {0} as a reader"),
    LINK_CONNECTED("connected with (person)", words = "You're connected with {0}."),
    LINK_NAME_FIELD("the name your links carry, as the other person will see it", words = "Your name"),
    LINKS("links", words = "Links"),
    LINK_KIND_CONNECT("connect link (vaults to share)", words = "Connect link, sharing {0} vaults"),
    LINK_KIND_CONNECT_ONE("connect link sharing one vault", words = "Connect link, sharing 1 vault"),
    LINK_KIND_INVITATION("invitation (vaults to share)", words = "Invitation, sharing {0} vaults"),
    LINK_KIND_INVITATION_ONE("invitation sharing one vault", words = "Invitation, sharing 1 vault"),
    LINK_COPY("copy", words = "Copy"),
    LINK_TIME_LEFT("a link's time left (minutes:seconds)", words = "Time left: {0}"),
    LINK_REVOKE("revoke", words = "Cancel this link"),
    LINK_ANSWERED("answered by (person)", words = "{0} answered this link."),
    LINK_ANSWERED_KEY_CHANGED("answered by (person), whose key changed", words = "{0} answered this link, but their security details are different from before."),
    SYNC_NOW("sync now", words = "Sync now"),

    /** What a screen reader hears on the vault list's sync mark while a sync runs ([IphoneRowList.syncingSaid]). */
    SYNCING("a sync runs now: the sync mark's spoken words", words = "Syncing"),
    SETTINGS("settings", words = "Settings"),
    ACCOUNT_ID_TITLE("your account ID", words = "Your account ID"),
    ACCOUNT_ID_LINE("the same ID is on your recovery kit and in andvari's emails about this account, except those about a request for the operator's help", words = "The same ID is on your recovery kit and in andvari's emails about this account, except the emails about a request for the admin's help."),
    SETTINGS_ASKING_LEFT_OUT("settings that ask the server are hidden on a stopped copy", words = "andvari stopped using this server on this device, so the settings that ask it are hidden. They come back after you sign out and sign in again."),
    APPEARANCE("appearance", words = "Appearance"),
    APPEARANCE_LINE("auto follows this device's light or dark setting", words = "Auto follows this device's light or dark setting."),
    APPEARANCE_AUTO("auto (match this device)", words = "Auto"),
    APPEARANCE_LIGHT("light", words = "Light"),
    APPEARANCE_DARK("dark", words = "Dark"),
    PRIVACY_POLICY("the privacy policy", words = "Privacy policy"),
    IMPORT_CSV("import a CSV", words = "Import a CSV file"),
    IMPORT_COUNT("items to import", words = "Items to import: {0}"),
    IMPORT_PROGRESS("importing", words = "Importing {0} of {1}…"),
    IMPORT_CONFIRM("import", words = "Import"),
    IMPORT_TOO_LARGE("this file is larger than the import takes", words = "This file is too large to import. The most andvari takes is {0}."),
    IMPORT_CHOOSE_FILE("choose file…", words = "Choose a file"),
    IMPORT_SOURCES("works with exports from Chrome, Edge, Brave, Opera, Firefox, Bitwarden, 1Password 8 or newer, LastPass and Safari; the file itself decides how it is read", words = "Works with exports from Chrome, Edge, Brave, Opera, Firefox, Bitwarden, 1Password 8 or newer, LastPass and Safari. andvari reads each file by what's in it."),
    IMPORT_PLAIN_TEXT("this file holds every secret in plain text; nothing is uploaded, each item is encrypted on this device; afterwards delete the file and empty the trash", words = "This file holds every password in plain text. Nothing is uploaded: each item is encrypted on this device. When the import is done, delete the file, and empty your phone's trash if it keeps deleted files."),
    IMPORT_HELP("how do I export from…?", words = "How to export from another app"),
    IMPORT_HELP_HIDE("hide the export steps", words = "Hide the export steps"),
    EXPORT_BACKUP("export an encrypted backup", words = "Export an encrypted backup"),
    EXPORT_CSV("export a CSV", words = "Export a CSV file"),
    EXPORT_COUNT("items in the export", words = "{0} items in this export"),
    EXPORT_COUNT_ONE("one item in the export", words = "1 item in this export"),
    VAULT_BACKUP("vault backup", words = "Vault backup"),
    STORAGE("your account's storage on this server", words = "Your space on this server"),
    STORAGE_BYTES("stored: (used) of (limit)", words = "Space: {0} of {1}"),
    STORAGE_ITEMS("items: (used) of (limit)", words = "Items: {0} of {1}"),
    STORAGE_SHARED_VAULTS("shared vaults you own: (used) of (limit)", words = "Shared vaults you own: {0} of {1}"),
    STORAGE_LINKS("open links: (used) of (limit)", words = "Open links: {0} of {1}"),
    EXPORT_CHOOSE_PLACE("choose where to save it", words = "Choose where to save it"),
    EXPORT_FILES("include attached files", words = "Include attached files ({0})"),
    EXPORT_PASSPHRASE("backup passphrase", words = "Backup passphrase"),
    EXPORT_PASSPHRASE_AGAIN("backup passphrase again", words = "Type it again"),
    DELETE_ACCOUNT("delete account", words = "Delete account"),
    DELETION_WHAT_GOES("deleting the account deletes it on the server with every device's sign-in, its recovery kit, and links it made that nobody used; and on this phone, its copy", words = "Deleting your account removes it from the server for good, with your personal vault and every vault nobody else is in. Every device is signed out, your recovery kit and any admin recovery stop working, and links you made that nobody used stop working too. The copy on this device is removed."),
    DELETION_VAULT_GOES("deleted with the account: (vault)", words = "Deleted for good: “{0}”"),
    DELETION_VAULT_GOES_UNREADABLE("deleted with the account: a vault whose name this phone cannot read", words = "Deleted for good: a vault whose name can't be read on this device"),
    DELETION_VAULT_LEFT("left, with a signed leave; what you saved there stays for the others: (vault)", words = "You'll leave “{0}”. What you saved there stays for the others in it."),
    DELETION_VAULT_LEFT_UNREADABLE("left, with a signed leave: a shared vault whose name this phone cannot read", words = "You'll leave a shared vault whose name can't be read on this device. What you saved there stays for the others in it."),
    DELETION_CANNOT_UNDO("this cannot be undone", words = "This can't be undone."),
    DELETION_BLOCKER_SHARED("blocker: a shared vault others hold (vault, others)", words = "You own “{0}”, which {1} others also have. Hand it over, or remove them, first."),
    DELETION_BLOCKER_SHARED_UNREADABLE("blocker: a shared vault others hold, whose name this phone cannot read (others)", words = "You own a shared vault whose name can't be read on this device, and {0} others also have it."),
    DELETION_BLOCKER_SHARED_DO("first: delete that vault, or hand it over to one of its members, in its settings", words = "In that vault's settings, choose Delete this vault, or make one of its members the owner."),
    DELETION_BLOCKER_OPERATOR("blocker: this is the operator account", words = "This is the admin account. Hand the server over to another account first."),
    DELETION_BLOCKER_OPERATOR_DO("first: make another account the operator, from the desktop app or andvari-cli", words = "In the andvari desktop app or andvari-cli, make another account the server's admin."),
    DELETION_BLOCKER_UNKNOWN("blocker this build cannot explain", words = "Something is stopping this account from being deleted, and this version of andvari can't say what. Update andvari and try again."),
    DELETION_BLOCKER_UNKNOWN_DO("first: update andvari, or ask whoever runs your server", words = "Update andvari, or ask the server's admin."),
    DELETION_BLOCKER_SHARED_ONE("blocker: a shared vault one other person holds (vault)", words = "You own “{0}”, which 1 other person also has. Hand it over, or remove them, first."),
    DELETION_BLOCKER_SHARED_UNREADABLE_ONE("blocker: you own a shared vault whose name can't be read on this device, and one other person also has it", words = "You own a shared vault whose name can't be read on this device, and 1 other person also has it."),
    DELETION_TYPE_EMAIL("to confirm, type this account's email address (email)", words = "To confirm, type your email address, {0}."),
    DELETION_RUNNING("deleting the account", words = "Deleting your account…"),
    DELETION_RETRYING("a vault's history moved on; retrying by itself, nothing was deleted", words = "A shared vault changed meanwhile, so andvari is trying again. Nothing has been deleted."),
    DELETION_OUTCOME_UNKNOWN("andvari can't tell yet whether the account was deleted: the answer never came", words = "The server didn't answer, so your account may have been deleted."),
    DELETION_EMAIL_MISMATCH("that is not this account's email address; nothing was deleted", words = "That isn't this account's email address. Nothing was deleted."),
    DELETION_WRONG_PASSWORD("the master password is wrong; nothing was deleted", words = "That master password isn't right. Nothing was deleted."),
    DELETION_CODE_NEEDED("this account has two-step sign-in: type the current code; nothing was deleted", words = "This account uses two-step sign-in. Enter the code from your authenticator app: nothing was deleted yet."),
    DELETION_WRONG_CODE("the two-step code is wrong or was used already; nothing was deleted", words = "That code isn't right, or it was already used, so nothing was deleted. Wait for the next one and try again."),
    DELETION_BLOCKED("something now stands in the way (listed above); nothing was deleted", words = "Something now stands in the way, listed above. Nothing was deleted."),
    DELETION_STILL_CHANGING("your shared vaults kept changing while andvari tried; nothing was deleted; try again", words = "Your shared vaults kept changing, so nothing was deleted. Try again."),
    DELETION_CHANGED_ELSEWHERE("the master password was changed on another device meanwhile; nothing was deleted", words = "Your master password was changed on another device meanwhile, so nothing was deleted. Sign in again with the new one."),
    DELETION_CHECK("check whether the account still exists", words = "Check whether the account still exists"),
    DELETION_CHECKED_STILL_THERE("the account is still there; nothing was deleted", words = "Your account is still there. Nothing was deleted."),
    DEVICES("your devices", words = "Your devices"),
    DEVICE_THIS_ONE("this device", words = "This device"),
    DEVICE_JOINED_REGISTERED("joined: created the account", words = "Created the account"),
    DEVICE_JOINED_PASSWORD("joined: signed in with the password", words = "Signed in with the master password"),
    DEVICE_JOINED_LINKED("joined: linked from (device)", words = "Linked from {0}"),
    DEVICE_JOINED_RECOVERED("joined: through a recovery", words = "Added through a recovery"),
    DEVICE_JOINED_NOT_KNOWN("joined: not known", words = "How it joined isn't known"),
    DEVICE_LIVE("signed in (added, last seen, version)", words = "Signed in · added {0} · last seen {1} · andvari {2}"),
    DEVICE_NOT_LIVE("signed out (added, last seen, version)", words = "Signed out · added {0} · last seen {1} · andvari {2}"),
    DEVICE_REVOKE("sign this device out", words = "Sign this device out"),
    DEVICE_REQUIRE_LINK_TITLE("the setting's name: new devices must be linked", words = "New devices must be linked"),
    DEVICE_REQUIRE_LINK_BODY("what the setting does: a new device joins only by a link from one already used; a kit recovery still works and turns it off", words = "When this is on, a new device can join your account only by being linked from one you already use. Recovering with your recovery kit still works, and turns this off."),
    DEVICE_REQUIRE_LINK_ON("require new devices to be linked from one of mine", words = "Turn on"),
    DEVICE_REQUIRE_LINK_OFF("stop requiring new devices to be linked", words = "Turn off"),
    DEVICE_REQUIRE_LINK_UNKNOWN("new devices must be linked from one of mine: not known on this device (the server does not say); choose on or off", words = "andvari can't tell whether this is on, because the server doesn't say. Choose on or off."),
    DEVICE_REQUIRE_LINK_IS_ON("new devices must be linked from one of mine: on", words = "It's on."),
    DEVICE_REQUIRE_LINK_IS_OFF("new devices must be linked from one of mine: off", words = "It's off."),
    DEVICE_ADD("add a device", words = "Add a device"),
    DEVICE_LINK_TIME_LEFT("time left (seconds)", words = "{0} seconds left"),
    DEVICE_LINK_AS_TEXT("or paste this link on the new device's Link from your other device screen", words = "Or, on the new device, open andvari → Sign in → Link from your other device and paste this link."),
    DEVICE_LINK_QR("the link as a QR code, for the new device to scan", words = "QR code for your new device to scan"),
    DEVICE_LINK_COPY("copy the link", words = "Copy"),
    DEVICE_LINK_DIGITS_DIFFERED("the digits typed here were not the ones the new device showed", words = "The digits typed here weren't the ones the new device showed."),
    DEVICE_LINK_EXPIRED("the link ran out of time; nothing was linked", words = "The link ran out of time, and nothing was linked. To add the device, start again."),
    DEVICE_LINK_DID_NOT_CHECK_OUT("the new device's answers did not check out, so the link was stopped; nothing was linked", words = "The new device's answer didn't check out, so andvari stopped the link. Nothing was linked."),
    DEVICE_LINK_CLAIM_BEFORE_UPDATE("the request was made before an update; nothing was linked", words = "Nothing was linked: the new device's request was made before an update to andvari, so it can't be used. Make sure the new device has the latest andvari, then start a new link from this device."),
    DONE("done", words = "Done"),
    DEVICE_LINK_CLAIMED("a new device picked up the link (name, platform)", words = "A new device opened the link: {0} ({1})."),
    DEVICE_LINK_TIME_LEFT_ONE("one second left", words = "1 second left"),
    DEVICE_LINK_WRONG_PASSWORD("the master password is wrong; nothing was approved", words = "That master password isn't right. The new device is still waiting: try again."),
    DEVICE_LINK_CHANGED_ELSEWHERE("the master password was changed on another device meanwhile; nothing was approved", words = "Your master password was changed on another device meanwhile. Nothing was approved."),
    DEVICE_LINK_APPROVE("approve adding (name, platform)", words = "The digits matched. Add {0} ({1}) to your account? Enter your master password and press Add this device, or press Cancel and it isn't added."),
    DEVICE_LINK_APPROVE_BUTTON("approve", words = "Add this device"),
    DEVICE_LINK_APPROVED("approved, waiting for the new device's password", words = "Approved. Now enter your master password on {0}."),
    DEVICE_LINK_APPROVED_NEXT("the new device now asks for your master password; it shows in Your devices once it has signed in", words = "The new device shows in Your devices once it has signed in."),

    /** {0} the new device's name: in place of [DEVICE_LINK_APPROVED] where a cancel came after the approval and was not confirmed. */
    DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED("the cancel was not confirmed: the new device (name) may be approved", words = "andvari couldn't confirm that canceling worked, so {0} may be approved. If it shows in Your devices and you didn't mean to add it, sign it out there."),
    KIT_MAKING("making your recovery kit", words = "Making your recovery kit…"),
    KIT_NOT_MADE("the recovery kit could not be saved", words = "andvari couldn't save your recovery kit to the server, so it won't work yet. Make it again."),
    KIT_REPLACED_ELSEWHERE("another device made a newer kit", words = "A newer recovery kit was made on another of your devices, so the one shown here doesn't work. Make a new one here, and throw away any copy of the old one."),
    KIT_RETRY("make the kit again", words = "Make the kit again"),
    KIT_SHOW_AGAIN("show the kit again", words = "Show the kit again"),
    KIT_SAVED_NEXT("I have saved it", words = "I've saved my kit"),
    KIT_PRINT("print or save as PDF", words = "Print or save as PDF"),
    // The Android app's sentence of this place names Android's print service, which is not true of an iPhone.
    KIT_PRINT_HANDS_OVER_IPHONE("what printing hands over: the kit goes to the phone's own print panel and to the printer or the PDF the person picks; a print job that waits or fails may keep a copy there until it is cancelled; andvari writes no file of its own", words = "Printing hands your kit to the phone's print panel, and from there to the printer, file or app you choose. If a print job waits or fails, the phone may keep a copy until you cancel the job."),
    KIT_GROUP_FIELD("group", words = "Group {0}"),
    KIT_CONFIRM("confirm", words = "Confirm"),
    KIT_FAILED_TRIES("wrong tries", words = "Tries used: {0} of 3"),
    POLICY_AUTO_LOCK("locks after N idle seconds (server policy)", words = "Locks after {0} seconds without use, as your server sets."),
    POLICY_AUTO_LOCK_ONE("locks after one idle second (server policy)", words = "Locks after 1 second without use, as your server sets."),
    POLICY_CLIPBOARD("clears a copied secret after N seconds (server policy)", words = "Clears a copied password after {0} seconds, as your server sets."),
    POLICY_CLIPBOARD_ONE("clears a copied secret after one second (server policy)", words = "Clears a copied password after 1 second, as your server sets."),
    POLICY_NOT_READ("the server's policy has not been read yet", words = "andvari hasn't read your server's rules yet."),
    LIST_SHARED_VAULT("shared vault", words = "Shared vault"),
    SIGNED_OUT_BY_SERVER_OPEN("signed out by the server: this is this device's copy, read-only, and nothing is sent; lock, then sign in again", words = "The server signed this device out. You're reading the copy on this device: nothing is sent, and nothing can be changed. To sync again, lock, then sign in."),
    ITEM_BACK("back", words = "Back"),
    ITEM_VIEW_ONLY("view only", words = "View only"),
    ITEM_USERNAME("user name", words = "Username"),
    ITEM_ADDRESS("web address", words = "Website"),

    /** The iPhone's own: the Website row's open press, spoken only (its symbol is drawn). */
    ITEM_OPEN_WEBSITE("open the saved website in the phone's browser", words = "Open website"),
    ITEM_CARDHOLDER("cardholder", words = "Name on card"),
    ITEM_EXPIRY("expiry", words = "Expiry"),
    ITEM_EXPIRED("expired", words = "Expired"),
    ITEM_POSTAL_CODE("postal code", words = "ZIP or postal code"),
    ITEM_PASSWORD("password", words = "Password"),
    ITEM_CARD_NUMBER("card number", words = "Card number"),
    ITEM_HIDDEN_VALUE_SPOKEN("said by a screen reader as a hidden field's value", words = "Hidden"),
    ITEM_CARD_NUMBER_HIDDEN_VALUE_SPOKEN("said by a screen reader as a hidden card number's value, with its last four digits", words = "ending in {0}"),
    ITEM_CARD_IDENTITY_SPOKEN("said by a screen reader as a card's line in the list, with its network and last four digits", words = "{0} ending in {1}"),
    ITEM_CARD_IDENTITY_UNKNOWN_SPOKEN("the same where the card's network is not known, with its last four digits", words = "Card ending in {0}"),
    ITEM_CARD_CODE("security code", words = "Security code"),
    ITEM_NOTES("notes", words = "Notes"),
    ITEM_REVEAL("show", words = "Show"),
    ITEM_HIDE("hide", words = "Hide"),
    PENDING_SAVES("logins autofill captured, to check", words = "Logins from autofill to check"),
    PENDING_SAVE_REPLACES("would replace the password of", words = "This would replace the password of {0}."),
    PENDING_SAVE_HTTP("captured on a plain-http page", words = "Captured on a page that isn't secure (http)."),
    PENDING_SAVE_SAVE("save it", words = "Save it"),
    PENDING_SAVE_DISCARD("discard it", words = "Don't save it"),
    PENDING_SAVE_SHOW("show its password", words = "Show its password"),
    APPLIED_SAVES("saved by itself from autofill", words = "Saved by autofill"),
    APPLIED_SAVE_REPLACED("replaced the password of", words = "Replaced the password of {0}."),
    APPLIED_SAVE_UNDO("take it back", words = "Undo"),
    APPLIED_SAVES_UNDO_ALL("take them all back", words = "Undo all"),
    APPLIED_SAVES_DISMISS("done", words = "Done"),
    ITEM_COPY("copy", words = "Copy"),
    ITEM_CODE("one-time code", words = "One-time code"),
    ITEM_COPIED("copied", words = "Copied"),
    ITEM_COPIED_NOTE("copied: it leaves the clipboard in (n) seconds and is not shared with other devices", words = "Copied. It leaves the clipboard in {0} seconds and is not shared with your other devices."),
    ITEM_COPIED_NOTE_ONE("copied: it leaves the clipboard in one second and is not shared with other devices", words = "Copied. It leaves the clipboard in 1 second and is not shared with your other devices."),
    ITEM_DELETE("delete", words = "Delete"),
    ITEM_DELETE_CONFIRM("move this item to the trash?", words = "Move this item to the trash?"),
    ITEM_KEEP("keep", words = "Keep"),
    ITEM_PASSKEY("passkey", words = "Passkey"),
    ITEM_PASSKEY_REMOVE("remove passkey", words = "Remove passkey"),
    ITEM_PASSKEY_REMOVE_CONFIRM("remove this passkey from the login?", words = "Remove this passkey?"),
    ITEM_EDIT("edit", words = "Edit {0}"),
    ITEM_EDIT_BUTTON("edit", words = "Edit"),
    ITEM_NAME("name", words = "Name"),
    ITEM_CANCEL("cancel", words = "Cancel"),
    ITEM_DISCARD_TITLE("leave without saving?", words = "Leave without saving?"),
    ITEM_DISCARD_BODY("if anything changed in this editor, it isn't saved", words = "If you changed anything here, it won't be saved."),
    ITEM_DISCARD("leave without saving", words = "Leave"),
    ITEM_KEEP_EDITING("keep editing", words = "Keep editing"),
    ITEM_SAVE("save", words = "Save"),
    ITEM_TOTP("one-time code key (otpauth:// or base32)", words = "One-time code setup key (otpauth:// link or text)"),
    ITEM_EXP_MONTH("expiry month (or MM/YY)", words = "Expiry month (MM, or MM/YY)"),
    ITEM_EXP_YEAR("expiry year", words = "Expiry year"),
    ITEM_ADD("add", words = "Add"),
    ITEM_NEW("new", words = "New {0}"),
    ITEM_VAULT("save in", words = "Save in"),
    ITEM_SHARED_VAULT_SEES("everyone in this vault will see it", words = "Everyone in this vault will see it."),
    /** Under a vault's name where a vault is chosen, for a vault another person owns: {0} the owner text core hands. */
    VAULT_OWNED_BY("the vault is owned by (owner's label, or the words for someone you're not connected with)", words = "Owned by {0}"),
    ITEM_GENERATE("generate a password", words = "Generate a password"),
    ITEM_GENERATE_REPLACE("replace it?", words = "Replace it?"),
    ITEM_GENERATE_REPLACE_NOTE("this replaces the password typed here: tap again to confirm, or change the field to cancel", words = "This replaces the password typed here. Tap again to confirm, or change the field to cancel."),
    ITEM_HEALTH_STRENGTH("strength of the password", words = "Password strength: {0}"),
    ITEM_HEALTH_LAST_USED("last used on", words = "Last used {0}"),
    ITEM_HEALTH_NO_USE_RECORD("no use of it recorded", words = "No use recorded yet"),
    HEALTH_REUSED("also used by this many other logins", words = "Also used by {0} other logins"),
    HEALTH_REUSED_ONE("also used by one other login", words = "Also used by 1 other login"),
    HEALTH_BREACHED("seen in breaches", words = "Seen in {0} breaches"),
    HEALTH_BREACHED_ONE("seen in one breach", words = "Seen in 1 breach"),
    HEALTH("vault health", words = "Password health"),
    HEALTH_TILE_LOGINS("logins", words = "Logins"),
    HEALTH_TILE_WEAK("weak", words = "Weak"),
    HEALTH_TILE_REUSED("reused", words = "Reused"),
    HEALTH_TILE_BREACHED("breached", words = "In a breach"),
    HEALTH_TILE_DUPLICATES("duplicates", words = "Duplicates"),
    HEALTH_TILE_UNCHECKED("unchecked", words = "Not checked"),
    HEALTH_TILE_FAILING("failing", words = "Not working"),
    HEALTH_REFRESH("check again", words = "Check again"),
    HEALTH_TAB_PASSWORDS("tab: passwords", words = "Passwords"),
    HEALTH_CHECKING("checking", words = "Checking {0} of {1}…"),
    HEALTH_CHECK_BREACHES("check for breaches", words = "Check for breaches"),
    HEALTH_TAB_DUPLICATES("tab: duplicates", words = "Duplicates"),
    HEALTH_DUPLICATES("duplicates for", words = "Possible duplicates for {0}"),
    HEALTH_KEEP_THIS("keep this one", words = "Keep this one"),
    HEALTH_MERGE("merge", words = "Merge"),
    HEALTH_NOT_DUPLICATES("not duplicates", words = "Not duplicates"),
    HEALTH_MARKED_NOT_DUPLICATES("copies marked as not duplicates", words = "Marked as not duplicates"),
    HEALTH_PUT_BACK("put back on the list", words = "Put back on the list"),
    HEALTH_TAB_STALENESS("tab: when last checked", words = "Last checked"),
    HEALTH_STALENESS("logins by when they were last checked", words = "Logins by when you last checked them"),
    HEALTH_SHOW_SNOOZED("show snoozed logins too", words = "Show snoozed logins too"),
    HEALTH_ALL_SNOOZED("every login is snoozed for now", words = "Every login is snoozed for now."),
    HEALTH_UNSNOOZE("unsnooze", words = "Stop snoozing"),
    HEALTH_RUN_ALL("check every login, worst first", words = "Check every login, most urgent first"),
    HEALTH_RUN_NEVER_CHECKED("check the never-checked only", words = "Check only those never checked"),
    HEALTH_CHECK_THIS("check this login", words = "Check this login"),
    HEALTH_RUN_POSITION("checking login, of", words = "Login {0} of {1}"),
    HEALTH_VERDICT_OK("what happened: ok", words = "Signed in fine"),
    HEALTH_VERDICT_BAD("what happened: bad", words = "Password didn't work"),
    HEALTH_VERDICT_GONE("what happened: gone", words = "Account is gone"),
    HEALTH_VERDICT_BLOCKED("what happened: blocked", words = "Site blocked me"),
    HEALTH_SKIP("skip", words = "Skip"),
    HEALTH_STOP("stop the check", words = "Stop checking"),
    HEALTH_OPEN_SITE("open the site to sign in", words = "Open the site to sign in"),
    OPEN_SITE_REFUSED("not opened: the address carries a user name or password before the host, which can hide where it really goes", words = "andvari didn't open this address. It has a user name or password in front of the site's name, which can hide where it really goes."),
    HEALTH_OFFER_GONE("marked as gone; move it to the trash?", words = "You said the account for {0} is gone. Move it to the trash?"),
    HEALTH_KEEP_IT("keep it", words = "Keep it"),
    HEALTH_TO_TRASH("move to the trash", words = "Move to trash"),
    HEALTH_OFFER_BAD("marked as refusing its password; change it?", words = "You said the site refused the password for {0}. Change it now?"),
    HEALTH_OPEN_ITEM("open the item", words = "Open the item"),
    LATER("later", words = "Later"),
    HEALTH_NEW_PASSWORD("generate a new password", words = "Make a new password"),
    HEALTH_NEW_PASSWORD_SAVED("the new password is saved; change it on the site", words = "The new password is saved. Now change it on the site. If the site doesn't take it, the old one is in this item's earlier versions."),
    HEALTH_NEW_PASSWORD_SITE_STEP("now change it on the site", words = "Now change it on the site."),
    GENERATE_SAVED_ELSEWHERE("the new password for (name) is saved; change it on the site", words = "The new password for “{0}” is saved. Now change it on the site. If the site doesn't take it, the old one is in that item's earlier versions."),
    GENERATE_SAVED_ELSEWHERE_UNNAMED("the new password for a login with no name is saved; change it on the site", words = "The new password for a login with no name is saved. Now change it on the site. If the site doesn't take it, the old one is in that item's earlier versions."),
    TWO_STEP_TITLE("two-step sign-in", words = "Two-step sign-in"),
    TWO_STEP_OPEN("show two-step sign-in", words = "Show two-step sign-in"),
    TWO_STEP_ON("two-step sign-in is on", words = "Two-step sign-in is on."),
    TWO_STEP_OFF("two-step sign-in is off", words = "Two-step sign-in is off."),
    TURN_OFF("turn off", words = "Turn off"),
    TWO_STEP_WAIT("try again in (seconds) seconds", words = "Too many tries. Wait {0} seconds, then try again."),
    TWO_STEP_WAIT_ONE("too many tries: wait one second", words = "Too many tries. Wait 1 second, then try again."),
    TWO_STEP_TYPE_KEY("or type this key", words = "Or type this key:"),
    TWO_STEP_SCAN("scan this with your authenticator app", words = "Scan this with your authenticator app."),
    TWO_STEP_KEY_GONE("the key's ten minutes are up: close and turn it on again for a new key", words = "This key expired after 10 minutes. Close this, then turn on two-step sign-in again for a new key."),
    TURN_ON("turn on", words = "Turn on"),
    TWO_STEP_NEW_KEY("get a new key for the authenticator app", words = "Get a new key for your authenticator app"),
    CHANGE_PASSWORD("change master password", words = "Change master password"),
    CHANGE_PASSWORD_EFFECT("every other session ends; your recovery kit and any operator recovery stay valid", words = "This signs you out on your other devices. Your recovery kit, and admin recovery if you use it, keep working."),
    PASSWORD_CHANGE_WRONG("the current master password is wrong; nothing changed", words = "That master password isn't right. Nothing was changed."),
    PASSWORD_CHANGE_WEAK("the new master password is too weak; nothing was sent", words = "The new master password is too weak, and nothing was sent. Choose a longer one."),
    PASSWORD_CHANGE_CHANGED_ELSEWHERE("the master password was changed on another device or by a recovery meanwhile; nothing changed here", words = "Your master password was changed on another device, or by a recovery, while you were changing it here, so nothing was changed here. Sign in again with the new one."),
    PASSWORD_CHANGE_NO_ANSWER("the server did not answer; try again", words = "The server didn't answer, so andvari can't tell whether your master password changed. Next time you sign in, try the new one: if it doesn't work, the old one still does."),
    PASSWORD_CHANGED("master password changed; your other devices were signed out", words = "Your master password is changed. Your other devices were signed out. They need the new master password to sign in again."),
    PASSWORD_CHANGED_NO_KIT("no new recovery kit: the one you have stays valid, and so does any operator recovery", words = "Your recovery kit, and admin recovery if you use it, still work. You don't need a new kit."),
    PASSWORD_CHANGED_THIS_PHONE("this phone opens with the new master password from now on; the old one no longer opens it", words = "From now on, andvari on this device opens with the new master password, not the old one."),
    PASSWORD_CHANGED_PREVIOUS_OPENS_HERE("changed: the new password is in force for your account, but this phone's copy still opens with the previous one until it is wrapped again", words = "Your master password is changed, but andvari on this device couldn't switch to it. Here, your previous master password still opens andvari. Everywhere else, use the new one."),
    RECOVERY_SETTINGS("recovery", words = "Recovery"),
    RECOVERY_ME_OR_OPERATOR("you or the operator can recover this account", words = "You or the server's admin can recover this account."),
    RECOVERY_REQUEST_ROW("request (stage, asked, hold ends, platform as reported)", words = "Request for help: {0} · asked {1} · wait ends {2} · from {3}, as that device reported it"),
    RECOVERY_ROW_STAGE_HOLDING("the request is in its wait", words = "In its wait"),
    RECOVERY_ROW_STAGE_AWAITING_OPERATOR("the request's wait is over and it waits for the operator", words = "Waiting for the server's admin"),
    KIT_AFTER_MOVE("the server moved: make a new recovery kit", words = "This server has moved, and your recovery kit names its old address. Make a new recovery kit."),
    KIT_AFTER_MOVE_MAKE("make a new kit", words = "Make a new kit"),
    MOVE_FINISH("finish the move", words = "Finish the move"),
    AUTOFILL_TITLE("Settings: the card of the phone's AutoFill", words = "AutoFill and Safari"),
    AUTOFILL_ON("andvari is the phone's AutoFill provider", words = "On"),
    AUTOFILL_OFF("andvari is not the phone's AutoFill provider", words = "Off"),
    AUTOFILL_NOT_KNOWN("the phone has not said yet whether andvari is its AutoFill provider", words = "–"),
    AUTOFILL_OPEN_SETTINGS("open the phone's own AutoFill settings", words = "Open AutoFill settings"),
    QUICK_UNLOCK_TITLE("quick unlock", words = "Quick unlock"),
    QUICK_UNLOCK_OFFER("offer: unlock with fingerprint or face next time", words = "Unlock with your fingerprint or face next time?"),
    QUICK_UNLOCK_FRONT_FACE_ID("question in front of the vault: unlock with Face ID next time", words = "Unlock with Face ID next time?"),
    QUICK_UNLOCK_FRONT_TOUCH_ID("question in front of the vault: unlock with Touch ID next time", words = "Unlock with Touch ID next time?"),
    QUICK_UNLOCK_FRONT_LATER("under that question: it can be changed any time in Settings", words = "You can change this any time in Settings."),
    QUICK_UNLOCK_UNAVAILABLE("quick unlock: no strong fingerprint or face on this device", words = "This device has no fingerprint or face unlock that andvari can use. A screen lock code isn't enough."),
    QUICK_UNLOCK_NOT_ALLOWED("quick unlock: your server does not allow it", words = "Quick unlock isn't allowed: your server doesn't permit it, or this device hasn't checked your server's rules for a week."),
    QUICK_UNLOCK_OFF("quick unlock is off", words = "Quick unlock is off."),
    QUICK_UNLOCK_ON("quick unlock is on", words = "Quick unlock is on."),
    NOT_NOW("not now", words = "Not now"),
    QUICK_UNLOCK_BUTTON("unlock with fingerprint or face", words = "Unlock with fingerprint or face"),
    QUICK_UNLOCK_BUTTON_FACE_ID("lock screen: unlock with Face ID", words = "Unlock with Face ID"),
    QUICK_UNLOCK_BUTTON_TOUCH_ID("lock screen: unlock with Touch ID", words = "Unlock with Touch ID"),
    QUICK_UNLOCK_USE_PASSWORD("enter your master password: quick unlock needs it this time", words = "Enter your master password. Quick unlock needs it this time."),
    QUICK_UNLOCK_TURNED_OFF("quick unlock is off now; turn it on again in Settings", words = "Quick unlock is off because the fingerprints or face on this device changed. You can turn it back on in Settings."),
    TIME_NOT_KNOWN("not known", words = "Not known"),
    HISTORY("earlier versions", words = "Earlier versions"),
    HISTORY_HIDE("hide the earlier versions", words = "Hide earlier versions"),
    HISTORY_RESTORE_CONFIRM("restore this version?", words = "Restore this version?"),
    HISTORY_RESTORE_CONFIRM_BODY("the item's current version is replaced by the one from (date); the replaced version stays in its history", words = "The item's current version is replaced by the one from {0}. The replaced version stays in its earlier versions."),
    TRASH_RESTORE("restore", words = "Restore"),
    MOVE_OR_COPY("move or copy to another vault", words = "Move or copy to another vault"),
    MOVE_NO_TARGETS("no other vault can take it", words = "There's no other vault this item can go to."),
    COPY_TO_VAULT("copy here", words = "Copy here"),
    MOVE_TO_VAULT("move here", words = "Move here"),
    ATTACHMENTS("files", words = "Files"),
    ATTACHMENT_SAVE("save to device", words = "Save a copy"),
    ATTACHMENT_SAVE_COPY_STOPPED("a file cannot be fetched: this copy stopped using its server", words = "andvari can't fetch this file: it stopped using this server on this device."),
    ATTACHMENT_REMOVE("remove", words = "Remove"),
    ATTACHMENT_LIMITS("used, per-file limit, per-item limit", words = "{0} used. Each file can be up to {1}, and each item can hold up to {2}."),
    ATTACHMENT_UPLOADING("sending files", words = "Sending files: {0} of {1}"),
    ATTACHMENT_ADD("add a file", words = "Add a file"),
    ATTACHMENT_NOT_READ("the picked file could not be read", words = "andvari couldn't read that file."),
    TWO_STEP_CODE_FIELD("two-step sign-in code", words = "Code from your authenticator app"),
    SIGN_IN_START_AGAIN("start the sign-in again", words = "Start the sign-in again"),

    // ---- sign-up by email ----
    SEND_CODE("send code", words = "Send me a code"),
    CODE_FIELD("six-digit code", words = "6-digit code"),
    RESEND_CODE("send another code", words = "Send another code"),
    VERIFY_CODE("verify", words = "Verify"),
    COMPARE_WAITING("waiting: no code exists yet", words = "Waiting for the code…"),
    COMPARE_OWN_CODE_REFUSED("that is your own code: type the one they read out", words = "That's your own code. Type the one they read to you."),
    COMPARE_LINK_FAILED("the connection could not be checked", words = "The connection didn't check out, so andvari didn't use it. Connect again with a new link."),
    COMPARE_MATCHED("the codes match", words = "The codes match."),
    PEOPLE("people", words = "People"),
    CONTACT_COMPARED("(person): codes compared", words = "{0} · codes compared"),
    CONTACT_NOT_COMPARED("(person): codes not compared yet", words = "{0} · codes not compared yet"),
    CONTACT_REMOVE("remove this person", words = "Remove this person"),
    PEOPLE_EMPTY("nobody is on the people page yet: how to connect", words = "No one here yet. To connect with someone, make a connect link and send it to them, or open one they send you."),
    OPERATOR_HELP_CODE_NEEDED("type the code sent to this email address", words = "If your account uses admin recovery, an email with a 6-digit code is on its way. Enter it here."),
    OPERATOR_HELP_HOLDING("the request is waiting: your signed-in devices can cancel it until", words = "Your request is in its wait. Until it ends, your signed-in devices can cancel it."),
    OPERATOR_HELP_AWAITING_OPERATOR("the wait is over: the operator has yet to act", words = "The wait is over. The server's admin will contact you. Read them the code above."),
    OPERATOR_HELP_EXPIRED("the request expired", words = "This request has expired. You can ask again."),
    OPERATOR_HELP_DID_NOT_CHECK_OUT("the operator's answer did not check out: nothing was applied", words = "The admin's answer didn't check out, so nothing changed. Ask the server's admin what happened."),

    /** A kept request made before the hybrid answer, dropped at its stop: the short form, and the full one. */
    OPERATOR_HELP_OLD_SEAL("made with an earlier version; use your recovery kit", words = "This request for help was made with an earlier version of andvari, so it can't be finished. It's gone from this device. To get back in, use your recovery kit."),
    TRY_AGAIN("try again", words = "Try again"),

    /** {0} the person whose link this account answered, {1} why the answer was not posted. */
    CONNECTION_NOT_MADE("your answer to this person's link did not reach them: only a new link from them helps (person, why)", words = "Your answer to {0}'s link didn't reach them. Only a new link from them can connect you now."),

    /** {0} the person whose link this account answered, {1} why the answer was not posted. */
    CONNECTION_NOT_MADE_RETRY("your answer to this person's link was not sent yet: you can send it again (person, why)", words = "Your account was made, but the connection with {0} wasn't, because the server didn't answer."),

    /** {0} how far the proof of work is, as a percent. */
    PROVING_WORK("preparing sign-up", words = "Getting ready to send your code… {0}%"),

    // ---- the new account's form ----
    NEW_PASSWORD_FIELD("new master password", words = "New master password"),
    NEW_PASSWORD_AGAIN_FIELD("new master password again", words = "Type it again"),

    // ---- the lines under a new master password, while it is typed ([IphoneStrengthLines]) ----

    /** {0} the strength's label ([io.silencelen.andvari.core.client.Strength.label]): the text is below the master-password floor. */
    STRENGTH_TOO_WEAK("Too weak for a master password (label) — mix length with upper/lower case, digits, or symbols.", words = "Too weak for a master password ({0}). Make it longer, or mix upper- and lower-case letters, digits and symbols."),

    /** {0} the strength's label: above the floor, but a repeated block or a run cost it a score. */
    STRENGTH_WEAKER_THAN_IT_LOOKS("strength: label — weaker than it looks", words = "strength: {0} — weaker than it looks"),

    /** {0} the strength's label: above the floor, with no pattern. */
    STRENGTH_LABEL("strength: label", words = "strength: {0}"),

    /** A character outside ASCII in the text. */
    STRENGTH_NON_ASCII("contains non-ASCII characters — fine here, but they can be hard to type on some devices; make sure you can reproduce it", words = "This password has characters that can be hard to type on some devices. andvari accepts them, but make sure you can type it everywhere you'll need it."),
    PASSWORDS_DIFFER("the two passwords differ", words = "The two passwords don't match."),
    DISPLAY_NAME_FIELD("your name, as people you connect with will see it", words = "Your name"),
    DISPLAY_NAME_UNDER("under the name field: people you connect with see this name", words = "People you connect with see this name."),
    INVITED_BY("invited by", words = "Invited by {0} (as they call themselves)"),

    // ---- the Trust Gate ----
    TRUST_GATE_CONNECT("connect (Trust Gate confirm)", words = "Connect"),
    OPERATOR_KEY("operator key", words = "Admin key"),
    SERVER_SECTION("server", words = "Server"),
    CARD_SEQ("the server's identity card, number (n) in its chain", words = "Version {0} of this server's details"),
    FOLLOW_MOVE("follow the move", words = "Use the new address"),
    MOVE_UNFINISHED("the server moved, and this device's copy has not reached its new address yet; nothing opens until it has (from, to)", words = "{0} moved to {1}, but the data on this device hasn't moved with it yet. Your vault won't open here until it has."),
    MOVE_NOT_FINISHED_AGAIN("after Try again under a move not finished: this device's data still has not reached the new address; nothing changed, and the vault stays shut until it has", words = "andvari tried again, but the data on this device still hasn't moved to the new address. Try again later."),
    FORGET_OTHER_SERVER("forget the server at the new address", words = "Forget the server at the new address"),
    KIND_CHANGE_PUT_OFF("put off: andvari asks about this server's change again the next time you unlock; until then the server's old kind stays in force", words = "andvari asks about this change to the server again next time you unlock. Until then, andvari treats the server as the kind it was."),
    KIND_CHANGE_ANSWER_NOW("answer it now", words = "Answer it now"),
    HTTP_OTHER_DEVICE_CAUTION("caution: a plain http address that is not on this phone", words = "The iPhone will refuse this connection: it doesn't allow unencrypted http:// to other devices. Put the server behind https (a reverse proxy, or Tailscale Serve) first; connecting will fail until you do."),

    // ---- the address dialed served a card made for another address ----
    ADDRESS_MISMATCH_INVITE("the link cannot be used: ask the person who sent it for a new one", words = "You can't use this invite. Ask the person who sent it for a new one."),
    ADDRESS_MISMATCH_DEVICE_LINK("start again from your other device", words = "Nothing was linked. Start again on your other device."),
    RECOVER_THERE("recover at the address the card names", words = "Recover at the verified address"),
    ADDRESS_YOU_TYPED("the address you typed", words = "The address you typed"),
    ADDRESS_THE_LINK_NAMES("the address the link names", words = "The address in the link"),
    ADDRESS_DEVICE_LINK_NAMES("the address your other device's link names", words = "The address in your other device's link"),
    ADDRESS_THE_KIT_NAMES("the address your recovery kit names", words = "The address on your recovery kit"),
    ADDRESS_CARD_NAMES("the address the server's identity card gave", words = "The address this server showed, checked as genuine"),

    // ---- linking this device ----
    LINK_DEVICE_WAITING("waiting for your other device", words = "Waiting for your other device…"),
    LINK_CODE_TYPE_THERE("type these digits on your other device", words = "Type these digits on your other device."),

    // ---- a shared vault's state ----
    VAULT_REMOVED_UNVERIFIED("you no longer have this vault (not verified as the owner's act)", words = "You no longer have this vault, and andvari couldn't confirm that its owner removed you."),

    // ---- no internal name on a screen: each trouble its own line ----
    TROUBLE_STALE("this screen was out of date, so nothing was done: look again and retry", words = "That screen changed before andvari could act. Try again."),
    TROUBLE_UNREACHABLE("the server did not answer: check the connection and try again", words = "The server didn't answer. Check your connection and try again."),
    TROUBLE_RATE_LIMITED("the server asks you to wait before trying again (seconds)", words = "The server asks you to wait {0} seconds before trying again."),
    TROUBLE_RATE_LIMITED_ONE("the server asks you to wait one second", words = "The server asks you to wait 1 second before trying again."),

    /** The iPhone's own. {0} how long, as [IphoneOutcomeWords.waitLength] says a wait the server did not name; no count. */
    TROUBLE_RATE_LIMITED_NO_WAIT("the server asks you to wait before trying again and named no length of time (how long)", words = "The server asks you to wait {0} before trying again."),

    // A wait the server named, as a length of time inside a sentence of the shared code's ([IphoneOutcomeWords.waitLength]).
    // {0} the count.
    WAIT_A_WHILE("a wait the server did not name: a while", words = "a while"),
    WAIT_ONE_SECOND("a wait of one second", words = "1 second"),
    WAIT_SECONDS("a wait in seconds (n)", words = "{0} seconds"),
    WAIT_ONE_MINUTE("a wait of one minute", words = "1 minute"),
    WAIT_MINUTES("a wait in whole minutes, rounded up (n)", words = "{0} minutes"),
    WAIT_ONE_HOUR("a wait of one hour", words = "1 hour"),
    WAIT_HOURS("a wait in whole hours, rounded up (n)", words = "{0} hours"),
    TROUBLE_UPDATE_REQUIRED("this build is too old for this server: update andvari", words = "This version of andvari is too old for this server. Update andvari."),
    TROUBLE_FAILED("that did not work: try again", words = "That didn't work. Try again later."),

    // ---- the ask before a secret is shown or copied, and its setting ----
    ASK_TITLE_SHOW("ask again: title, show", words = "Confirm it's you to show this"),
    ASK_TITLE_COPY("ask again: title, copy", words = "Confirm it's you to copy this"),
    ASK_TITLE_SETTING_OFF("ask again: title, turning the setting off", words = "Confirm it's you to turn this off"),
    ASK_TITLE_EXPORT("ask again: title, export", words = "Confirm it's you to export this"),
    ASK_LINE("ask again: line under the title", words = "You won't be asked again for 30 seconds."),
    ASK_PASSWORD_FIELD("ask again: password field label", words = "Master password"),
    ASK_CONFIRM("ask again: the password dialog's yes", words = "Confirm"),
    ASK_WRONG_ANSWER("ask again: wrong password", words = "That master password isn't right. Try again."),
    /** {0} the whole seconds left. */
    ASK_WAIT("ask again: the wait after wrong answers", words = "Too many wrong tries. Try again in {0} seconds."),
    ASK_WAIT_ONE("ask again: the wait, one second", words = "Too many wrong tries. Try again in 1 second."),
    ASK_SETTING_ROW("ask again: Settings row", words = "Ask before showing or copying"),
    ASK_SETTING_LINE_MASTER("ask again: Settings explanation, password apps", words = "andvari asks for your master password before it shows or copies a password or other secret. After you enter it, it won't ask again for 30 seconds."),
    ASK_LOCKED_WRONG("ask again: the vault locked after 5 wrong master passwords", words = "andvari locked because the master password was wrong 5 times. Unlock with your master password to carry on."),

    // ---- above every screen ----
    /** The notice above the lock screen and the open vault while the server needs a newer build. */
    UPDATE_REQUIRED(
        "update required: this build is too old for this server; update andvari. Until then this device's copy is read-only: you can read and fill from it, but not change it",
        words = "This server needs a newer version of andvari. Update to keep using it. Until then, you can read and fill from what's on this device, but not change it.",
    ),

    // ---- the rows of a screen ([IphoneRow]) ----
    /** The one line of a screen whose rows are not built yet. */
    SCREEN_NOT_DRAWN("this screen is not drawn yet", words = "This isn't in andvari for iPhone yet."),

    /**
     * The line in place of the yes of "Forget this server" where the check offers a backup file and the question is drawn
     * outside the open vault's own pages, so no backup press can stand beside it: there is no yes there, and the server's
     * card on the vault's own pages draws the question with the backup press and the yes.
     */
    FORGET_SERVER_YES_ELSEWHERE("no yes here while a backup is offered: the vault's own page has it", words = "You can't forget this server here while a backup is offered. In your vault, Forget this server on the server's card offers the backup first."),

    /** The one line of a screen whose rows could not be built when it was read: the fault is said above the screen. */
    SCREEN_DRAW_FAILED("this screen could not be drawn", words = "andvari couldn't show this screen."),

    /**
     * The one line of the iPhone app where its screen model could not be built, so that no screen can be drawn. The app
     * reaches it without a model, through [IphoneSentences.placeholder]; the fault's own text is never shown with it.
     */
    APP_NOT_STARTED("the app could not start its screens", words = "andvari couldn't start. It tries again by itself when you unlock your iPhone or come back to andvari."),
}

/**
 * What the iPhone says for a result, a trouble or a state that the shared code gives no sentence for. A person never
 * reads a type's name: an outcome is said in its approved words, drawn as nothing, or said in the one refusal line. Its
 * test walks every result type of the shared code, so a new result fails until it has words or says nothing.
 */
internal object IphoneOutcomeWords {

    /** A trouble any intent can have. */
    fun trouble(t: Trouble, retryAfterSeconds: Int): IphoneText = when (t) {
        Trouble.STALE -> IphoneText.ph(IphonePlaceholder.TROUBLE_STALE)
        Trouble.UNREACHABLE -> IphoneText.ph(IphonePlaceholder.TROUBLE_UNREACHABLE)
        // No wait named (0): said as the wait rule says it, never as a count the server did not give.
        Trouble.RATE_LIMITED -> if (retryAfterSeconds <= 0) IphoneText.ph(IphonePlaceholder.TROUBLE_RATE_LIMITED_NO_WAIT, waitLength(0).shown()) else counted(retryAfterSeconds.coerceAtLeast(1).toLong(), IphonePlaceholder.TROUBLE_RATE_LIMITED, IphonePlaceholder.TROUBLE_RATE_LIMITED_ONE)
        Trouble.UPDATE_REQUIRED -> IphoneText.ph(IphonePlaceholder.TROUBLE_UPDATE_REQUIRED)
        Trouble.FAILED -> IphoneText.ph(IphonePlaceholder.TROUBLE_FAILED)
        // This device's copy is stopped and nothing was sent: the shared code's own line for it, as its results name it.
        Trouble.SERVER_STOPPED -> IphoneText.of(CopyKey.RESTORED_NOT_ASKED)
    }

    /**
     * An intent's own refusal with no sentence of the design's: its approved words ([words]), or null where it has
     * none, so that [IphoneText.forResult] says the one refusal line.
     */
    fun refusal(r: IntentResult): IphoneText? = (r as? Enum<*>)?.let { e -> words[e]?.let { IphoneText.Plain(it) } }

    /**
     * Results drawn as nothing in place ([IphoneText.forResult]): nothing draws a cancelled prompt; the others move the
     * person to a screen of their own, or come with that screen's own rows (the server-changed and the address-mismatch
     * screens, the Trust Gate, a device link's end, the compare page's line, the new address's card, the sign-up
     * status, the uncompared-codes warning, the deletion's own lines), which say it already. Each keeps its entry in
     * [refusals]; the model keeps the result itself.
     */
    val saysNothing: Set<IntentResult> = setOf(
        QuickUnlockResult.CANCELLED,
        QuickEnrolResult.CANCELLED,
        SignInAnswer.LINK_REQUIRED,
        SignInAnswer.TRUST_GATE_FIRST,
        SignInAnswer.SERVER_MOVED,
        LinkPasswordResult.ENDED,
        ProofResult.PROOF_REFUSED_LINK_ENDED,
        ComparisonResult.LINK_FAILED,
        ServerResult.SERVER_CHANGED,
        InviteResult.SERVER_CHANGED,
        DeviceLinkScanResult.SERVER_CHANGED,
        KitScanResult.SERVER_CHANGED,
        DeviceLinkScanResult.OTHER_ADDRESS,
        KitScanResult.OTHER_ADDRESS,
        ServerResult.NOT_TAKING_ACCOUNTS,
        MoveResult.ALREADY_PINNED_THERE,
        VaultActionResult.NEEDS_UNCOMPARED_WARNING,
        DeletionResult.BLOCKED,
        DeletionResult.OUTCOME_UNKNOWN,
    )

    /**
     * A sentence of the shared code that may carry the server's wait in its slot ({0}: a link refused as one of too many
     * requests): filled with the wait where the server named one, empty where it did not. [tooMany] false: the sentence
     * as it is. Null where there is no sentence.
     */
    fun tooManyLine(sentence: CopyKey?, tooMany: Boolean, retryAfterSeconds: Int): IphoneText? = when {
        sentence == null -> null
        tooMany -> IphoneText.of(sentence, waitLength(retryAfterSeconds).shown())
        else -> IphoneText.of(sentence)
    }

    /**
     * A wait the server named, in seconds, as a length of time a person reads: seconds under a minute, else whole minutes
     * under an hour, else whole hours, each rounded up so a wait is never said shorter than the server asked; "a while"
     * where it named none (0). The one place a wait in seconds becomes words of time.
     */
    fun waitLength(seconds: Int): IphoneText = when {
        seconds <= 0 -> IphoneText.ph(IphonePlaceholder.WAIT_A_WHILE)
        seconds < 60 -> counted(seconds.toLong(), IphonePlaceholder.WAIT_SECONDS, IphonePlaceholder.WAIT_ONE_SECOND)
        seconds < 3600 -> counted(((seconds + 59) / 60).toLong(), IphonePlaceholder.WAIT_MINUTES, IphonePlaceholder.WAIT_ONE_MINUTE)
        else -> counted(((seconds.toLong() + 3599) / 3600), IphonePlaceholder.WAIT_HOURS, IphonePlaceholder.WAIT_ONE_HOUR)
    }

    /**
     * How a link of this device to another ended: the design's sentence, or the approved words of an end that has none.
     * Every end is named here, so a new one does not compile until it has its line.
     */
    fun linkDeviceEnd(e: LinkDeviceEnd, retryAfterSeconds: Int = 0): IphoneText = when (e) {
        LinkDeviceEnd.EXPIRED -> IphoneText.Plain("The link ran out of time: each step lasts 5 minutes. Start again on your other device.")
        LinkDeviceEnd.ALREADY_CLAIMED -> IphoneText.Plain("Another device used this link first, so nothing was linked here. Start again on your other device.")
        LinkDeviceEnd.DID_NOT_CHECK_OUT -> IphoneText.Plain("Something in the link didn't pass andvari's checks, so nothing was linked, and this device signed out. Start again on your other device.")
        LinkDeviceEnd.NO_ANSWER -> IphoneText.Plain("The server didn't answer, so nothing was linked. Start a new link on your other device.")
        LinkDeviceEnd.OLD_SEAL -> IphoneText.Plain("Nothing was linked: your other device has an older version of andvari. Update andvari there, then start again on your other device.")
        LinkDeviceEnd.NEEDS_NEWER_ANDVARI -> IphoneText.Plain("Nothing was linked: your other device has a different version of andvari. Update andvari on both devices, then link again.")
        LinkDeviceEnd.CANCELLED,
        LinkDeviceEnd.WRONG_SERVER,
        LinkDeviceEnd.SERVER_KEYS_NOT_KNOWN_HERE,
        LinkDeviceEnd.ANOTHER_SESSION_KEPT,
        LinkDeviceEnd.IDENTITY_FAULT,
        LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL,
        LinkDeviceEnd.OPERATOR_ACCOUNT_HELD,
        LinkDeviceEnd.KEPT_COPY_DAMAGED,
        LinkDeviceEnd.REFUSED_AFTER_CODE,
        LinkDeviceEnd.TOO_MANY,
        -> tooManyLine(e.sentence, e == LinkDeviceEnd.TOO_MANY, retryAfterSeconds) ?: IphoneText.ph(IphonePlaceholder.REFUSAL)
    }

    /**
     * A shared vault's history state: the design's sentence, or the owner's approved words of a state that has none.
     * Every state is named here, so a new one does not compile until it has its line.
     */
    fun vaultLogState(s: VaultLogState): IphoneText? = when (s) {
        VaultLogState.VERIFIED -> null
        VaultLogState.FROZEN -> IphoneText.Plain(IphoneApproved.VAULT_HISTORY_FORKED)
        VaultLogState.KEY_MISSING -> IphoneText.Plain(IphoneApproved.VAULT_KEY_MISSING)
        VaultLogState.REMOVED -> IphoneText.ph(IphonePlaceholder.VAULT_REMOVED_UNVERIFIED)
        VaultLogState.NOT_CHECKED_YET -> IphoneText.Plain("andvari is still checking this shared vault, so it isn't open here yet.")
        VaultLogState.CONNECT_FIRST -> IphoneText.Plain("Someone wants to share a vault with you. Connect with them first.")
        VaultLogState.CONFIRM_FIRST -> IphoneText.Plain("Someone wants to share a vault with you. Confirm them on this device first.")
        VaultLogState.LINK_AGAIN -> IphoneText.Plain(IphoneApproved.INCOMING_LINK_AGAIN_UNNAMED)
        VaultLogState.NEEDS_NEWER -> IphoneText.Plain("Someone wants to share a vault with you, but they use something this version of andvari can't check yet, so it can't accept the vault. Update andvari.")
        VaultLogState.FAILED,
        VaultLogState.WITHHELD,
        VaultLogState.PURGED,
        VaultLogState.KEY_REFUSED,
        VaultLogState.OLD_SEAL,
        -> s.sentence?.let { IphoneText.of(it) } ?: IphoneText.ph(IphonePlaceholder.REFUSAL)
    }

    /**
     * The approved words of a refusal with no sentence of the design's, by the result it is. A result here is said in
     * these words; one that is only in [refusals] keeps its placeholder.
     */
    val words: Map<Enum<*>, String> = mapOf(
        QuickEnrolResult.NOT_AVAILABLE to "This device has no fingerprint or face unlock that andvari can use. A screen lock code isn't enough.",
        QuickUnlockResult.USE_PASSWORD to "Enter your master password. Quick unlock needs it this time.",
        QuickUnlockResult.TURNED_OFF to "Quick unlock is off because the fingerprints or face on this device changed. You can turn it back on in Settings.",
        QuickUnlockResult.SERVER_BLOCKED to "andvari can't use what this device has saved about this server, so it didn't open your vault. Nothing was sent.",
        QuickUnlockResult.IDENTITY_FAULT to "andvari couldn't confirm your account's security details, so it didn't open your vault and turned quick unlock off on this device. Unlock with your master password. If that fails the same way, the server may be misbehaving: ask the server's admin what changed.",
        VaultUnlockResult.WRONG_PASSWORD to "That master password isn't right.",
        VaultUnlockResult.SERVER_BLOCKED to "andvari can't use what this device has saved about this server, so it didn't open your vault. Nothing was sent.",
        VaultUnlockResult.IDENTITY_FAULT to "andvari couldn't confirm your account's security details with this server, so it didn't open your vault and changed nothing. The server may be misbehaving: ask the server's admin what changed.",
        TwoStepResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        TwoStepResult.WRONG_CODE to "That code didn't work. A code works only once: wait for the next one and try again.",
        TwoStepResult.NOT_PENDING to "Two-step sign-in changed meanwhile. This screen now shows how it stands.",
        PasswordChangeResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        PasswordChangeResult.WEAK_PASSWORD to "This master password is too weak. Choose a longer one.",
        PasswordChangeResult.CHANGED_ELSEWHERE to "Your master password was changed on another device. Sign in again with the new one.",
        PasswordChangeResult.CHANGED_PREVIOUS_OPENS_HERE to "Your master password is changed, but andvari on this device couldn't switch to it. Here, your previous master password still opens andvari. Everywhere else, use the new one.",
        RecoveryChangeResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        RecoveryChangeResult.NOT_TICKED to "Tick the box to show you understand, then try again.",
        RecoveryChangeResult.OPERATOR_RECOVERY_UNAVAILABLE to "This server doesn't offer admin recovery.",
        RecoveryChangeResult.CHANGED_ELSEWHERE to "Your master password was changed on another device. Sign in again with the new one.",
        DeletionResult.EMAIL_MISMATCH to "That isn't this account's email address.",
        DeletionResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        DeletionResult.CODE_NEEDED to "Enter the code from your authenticator app.",
        DeletionResult.WRONG_CODE to "That code isn't right.",
        DeletionResult.STILL_CHANGING to "Your shared vaults kept changing, so nothing was deleted. Try again.",
        DeletionResult.CHANGED_ELSEWHERE to "Your master password was changed on another device. Sign in again with the new one.",
        ProofResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        ProofResult.BIOMETRICS_NOT_USED to "Enter your master password instead.",
        ProofResult.CHANGED_ELSEWHERE to "Your master password was changed on another device. Sign in again with the new one.",
        ProofResult.NOT_POSSIBLE to "That device is already signed out, or it's this one.",
        InviteResult.NOT_AN_INVITE to "This isn't an andvari invite link.",
        InviteResult.EXPIRED to "This invite has expired. Ask the person who sent it for a new one.",
        InviteResult.ALREADY_USED to "Someone has already used this invite. Ask the person who sent it for a new one.",
        InviteResult.NOT_FOUND to "This invite doesn't work any more, maybe because it was cancelled. Ask the person who sent it for a new one.",
        InviteResult.OWN_LINK to "This is an invite you made. Send it to the person you want to connect with.",
        InviteResult.DOES_NOT_CHECK_OUT to "This invite didn't pass andvari's checks, so andvari didn't use it, and nothing was sent. Ask the person who sent it for a new one.",
        InviteResult.OTHER_ADDRESS to "This invite doesn't match its server, so andvari didn't use it and sent nothing. Ask the sender for a new one.",
        InviteResult.IDENTITY_CONFLICT to "andvari has stopped using this server on this device: its identity changed in a way andvari can't verify, or what this device keeps about it is damaged. Nothing was sent; Settings shows what to do.",
        InviteResult.SETUP_ALREADY_DONE to "This server is already set up, so this setup link can't be used.",
        InviteResult.NOT_USABLE_SIGNED_IN to "This link creates a new account on a server you're already signed in to. andvari didn't use the link, so it still works for whoever it was meant for.",
        ServerResult.NOT_SET_UP_YET to "This server isn't set up yet, so andvari can't connect to it. Ask the person who runs it.",
        ServerResult.IDENTITY_CONFLICT to "andvari has stopped using this server on this device: its identity changed in a way andvari can't verify, or what this device keeps about it is damaged. Nothing was sent; Settings shows what to do.",
        ServerResult.CARD_NOT_ACCEPTED to "andvari couldn't confirm this server is genuine, so it didn't connect. Nothing of yours was sent.",
        ServerResult.OTHER_ADDRESS to "This invite doesn't match its server, so andvari didn't use it and sent nothing. Ask the sender for a new one.",
        ServerResult.NO_OPERATOR_RECOVERY to "This server doesn't offer help from its admin. Your recovery kit is the only way back into your account.",
        ServerResult.SETUP_LINK_NOT_USABLE to "This setup link can't be used, maybe because it expired or was used already. Make a new one on the server.",
        ServerResult.SETUP_ALREADY_DONE to "This server already has an admin account, so this setup link can't be used.",
        ServerResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        SignUpStartResult.INVALID_EMAIL to "That doesn't look like an email address.",
        SignUpStartResult.EMAIL_DOMAIN_NOT_ACCEPTED to "This server doesn't take sign-ups from addresses at that email domain.",
        SignUpStartResult.AGE_CONFIRMATION_NEEDED to "To create an account, confirm that you are 13 or older.",
        SignUpStartResult.SIGNUP_CLOSED to "This server isn't taking new accounts right now.",
        SignUpStartResult.SIGNUP_FULL to "Sign-up is full right now.",
        CodeResult.WRONG_CODE to "That code didn't work. Check it, or send another code: a code lasts 15 minutes.",
        CreateAccountResult.WEAK_PASSWORD to "This master password is too weak. Choose a longer one.",
        CreateAccountResult.INVALID_EMAIL to "That doesn't look like an email address.",
        CreateAccountResult.EMAIL_TAKEN to "An account with this email address already exists. Sign in instead.",
        CreateAccountResult.EMAIL_NOT_THE_LINKS to "This invitation is for a different email address. Use the address it was sent to.",
        CreateAccountResult.AGE_CONFIRMATION_NEEDED to "To create an account, confirm that you are 13 or older.",
        CreateAccountResult.SIGNUP_CLOSED to "This server isn't taking new accounts right now.",
        CreateAccountResult.SIGNUP_FULL to "Sign-up is full right now.",
        CreateAccountResult.DAILY_LIMIT to "This server has taken all the new accounts it can for today. Try again tomorrow.",
        CreateAccountResult.VERIFICATION_EXPIRED to "Your email check ran out before the account was made: it lasts 30 minutes. Start again.",
        CreateAccountResult.LINK_GONE to "Your account wasn't made: the invitation stopped working, maybe because it expired, was used or was cancelled. Ask for a new one.",
        CreateAccountResult.SERVER_NOT_SET_UP to "This server isn't set up yet, so it can't take accounts. Ask the person who runs it.",
        CreateAccountResult.SETUP_ALREADY_DONE to "This server already has an admin account, so this setup link can't be used.",
        CreateAccountResult.OPERATOR_RECOVERY_UNAVAILABLE to "This server doesn't offer admin recovery. Choose Only me and try again.",
        CreateAccountResult.MAY_EXIST to "The server didn't answer, so andvari can't tell whether your account was made. Try signing in with the email address and master password you just chose.",
        SignInAnswer.CODE_NEEDED to "Enter the code from your authenticator app.",
        SignInAnswer.WRONG to "The email address, master password or code isn't right. Check them and try again.",
        SignInAnswer.OPERATOR_NEEDS_COMPUTER to "This is the server's admin account. It can only be used in the andvari desktop app or in andvari-cli, so andvari doesn't keep it on this phone.",
        DeviceLinkScanResult.NOT_A_DEVICE_LINK to "This isn't a device link. On your other device, open Settings → Your devices → Add a device, and scan the code it shows.",
        DeviceLinkScanResult.IDENTITY_CONFLICT to "andvari has stopped using this server on this device: its identity changed in a way andvari can't verify, or what this device keeps about it is damaged. Nothing was sent; Settings shows what to do.",
        DeviceLinkScanResult.CARD_NOT_ACCEPTED to "andvari couldn't confirm this server is genuine, so it didn't connect. Nothing of yours was sent.",
        LinkPasswordResult.CODE_NEEDED to "Enter the code from your authenticator app.",
        LinkPasswordResult.WRONG to "The email address, master password or code isn't right. Check them and try again.",
        LinkPasswordResult.OPERATOR_NEEDS_COMPUTER to "This is the server's admin account. It can only be used in the andvari desktop app or in andvari-cli, so andvari doesn't keep it on this phone.",
        KitScanResult.NOT_A_KIT to "This isn't a recovery kit. Scan the QR code on your kit, or type its 11 groups.",
        KitScanResult.INVALID_EMAIL to "That doesn't look like an email address.",
        KitScanResult.IDENTITY_CONFLICT to "andvari has stopped using this server on this device: its identity changed in a way andvari can't verify, or what this device keeps about it is damaged. Nothing was sent; Settings shows what to do.",
        KitScanResult.CARD_NOT_ACCEPTED to "andvari couldn't confirm this server is genuine, so it didn't connect. Nothing of yours was sent.",
        KitRecoverResult.KIT_NOT_ACCEPTED to "This kit doesn't open an account on this server. It may be for another account, or a newer kit may have replaced it.",
        KitRecoverResult.OPERATOR_NEEDS_COMPUTER to "This is the server's admin account. It can only be used in the andvari desktop app or in andvari-cli, so andvari doesn't keep it on this phone.",
        ReplacePasswordResult.WEAK_PASSWORD to "This master password is too weak. Choose a longer one.",
        ReplacePasswordResult.TOO_LATE to "This recovery took too long, or was already used. Start again.",
        ReplacePasswordResult.ACCOUNT_DISABLED to "This account is turned off on this server, so it can't be recovered yet. Ask the server's admin to turn it on again.",
        ReplacePasswordResult.MAY_HAVE_WORKED to "The server didn't answer, so andvari can't tell whether your new master password was set. Try signing in with the new one: if it was set, your old master password and kit no longer work.",
        ReplacePasswordResult.OPERATOR_NEEDS_COMPUTER to "Your new master password is set, and your old recovery kit no longer works. This is the server's admin account, so andvari doesn't keep it on this phone. Sign in with the new master password in the andvari desktop app or in andvari-cli, then make a new recovery kit there.",
        AskOperatorResult.INVALID_EMAIL to "That doesn't look like an email address.",
        MoveResult.MOVED_NOT_VERIFIED to "andvari followed the move, but can't confirm the server at the new address is genuine, so it isn't sending it anything.",
        KitConfirmResult.MISMATCH to "Those groups don't match. Check them against the copy you saved, then try again.",
        KitConfirmResult.REPLACED to "A newer recovery kit was made on another of your devices, so the one shown here doesn't work. Make a new one here, and throw away any copy of the old one.",
        KitConfirmResult.WRONG_PASSWORD to "That master password isn't right, so no kit was made. Try again.",
        LinkCreateResult.NOT_ALLOWED to "This link can't be made here. This server may not let members send invitations, or a vault you chose isn't yours.",
        LinkCreateResult.TOO_MANY_OPEN_LINKS to "You have 20 links open, the most you can have. Cancel one first.",
        LinkCreateResult.TOO_MANY_CONTACTS to "You're connected with 1,000 people, the most an account can have. Remove someone from People first.",
        LinkCreateResult.BAD_LIFETIME to "Choose one of the times offered.",
        ConnectResult.ALREADY_USED to "Someone answered this link before you. Ask the person who sent it for a new one, and compare codes once you're connected.",
        ConnectResult.EXPIRED to "This link has expired. Ask the person who sent it for a new one.",
        ConnectResult.TOO_MANY_CONTACTS to "You're connected with 1,000 people, the most an account can have. Remove someone from People first.",
        VaultActionResult.NOT_OWNER to "Only the vault's owner can do this.",
        VaultActionResult.NOT_ALLOWED to "This vault's rules don't allow that right now. Nothing changed.",
        VaultActionResult.READ_ONLY to "This vault is read-only on this device, so nothing can be changed in it. You can still leave it.",
        VaultActionResult.CHANGED_MEANWHILE to "Someone else changed this vault at the same moment, so your change wasn't made. Try again.",
        VaultActionResult.OFFER_EXPIRED to "This offer has ended.",
        VaultActionResult.NOT_CONNECTED to "The server has no connection between you and this person. Connect with them again first.",
        VaultActionResult.NOT_A_CONTACT_HERE to "You can only add someone you've confirmed on this device. Confirm them in People first.",
        VaultActionResult.LINK_AGAIN to io.silencelen.andvari.core.client.link.ContactWords.PICK_LINK_AGAIN,
        VaultActionResult.NEEDS_NEWER to io.silencelen.andvari.core.client.link.ContactWords.PICK_NEEDS_NEWER,
        VaultActionResult.MEMBER_LIMIT to "They're already in 500 shared vaults, the most anyone can be in.",
    )

    /**
     * What each refusal with no sentence of the design's means, by the result it is: a note for the reader of the code,
     * never drawn. A result is said in its [words], drawn as nothing ([saysNothing]), or said in the one refusal line.
     * The refusals said by a line before the result is (another account kept), and those the iPhone never asks (the
     * operator's panel), have no note here.
     */
    val refusals: Map<Enum<*>, String> = mapOf(
        // ---- quick unlock and its set-up ----
        QuickEnrolResult.CANCELLED to "cancelled; quick unlock was not turned on",
        QuickEnrolResult.NOT_AVAILABLE to "quick unlock cannot be turned on here now",
        QuickUnlockResult.CANCELLED to "cancelled; use your master password",
        QuickUnlockResult.USE_PASSWORD to "enter your master password: quick unlock needs it this time",
        QuickUnlockResult.TURNED_OFF to "quick unlock is off now; turn it on again in Settings",
        QuickUnlockResult.SERVER_BLOCKED to "this device's record of the server is damaged or gone, so the account was not opened",
        QuickUnlockResult.IDENTITY_FAULT to "this device's keys do not match the account's record; nothing was opened, and quick unlock is off",
        VaultUnlockResult.WRONG_PASSWORD to "the master password is wrong",
        VaultUnlockResult.SERVER_BLOCKED to "this device's record of the server is damaged or gone, so the account was not opened",
        VaultUnlockResult.IDENTITY_FAULT to "this device's keys do not match the account's record; nothing was opened",

        // ---- Settings: two-step sign-in, the password, recovery, deletion ----
        TwoStepResult.WRONG_PASSWORD to "the master password is wrong; nothing changed",
        TwoStepResult.WRONG_CODE to "the code is wrong or was used already; wait for the next one",
        TwoStepResult.NOT_PENDING to "two-step sign-in changed meanwhile; the screen now shows where it stands",
        PasswordChangeResult.WRONG_PASSWORD to "the current master password is wrong; nothing changed",
        PasswordChangeResult.WEAK_PASSWORD to "the new master password is too weak; nothing was sent",
        PasswordChangeResult.CHANGED_ELSEWHERE to "the master password was changed on another device or by a recovery meanwhile; nothing changed here",
        PasswordChangeResult.CHANGED_PREVIOUS_OPENS_HERE to "changed: the new password is in force for your account, but this phone's copy still opens with the previous one",
        RecoveryChangeResult.WRONG_PASSWORD to "the master password is wrong; nothing changed",
        RecoveryChangeResult.NOT_TICKED to "tick the box first; nothing was sent",
        RecoveryChangeResult.OPERATOR_RECOVERY_UNAVAILABLE to "this server offers no recovery by its operator for this account",
        RecoveryChangeResult.CHANGED_ELSEWHERE to "the master password was changed on another device meanwhile; nothing changed",
        DeletionResult.EMAIL_MISMATCH to "that is not this account's email address; nothing was deleted",
        DeletionResult.WRONG_PASSWORD to "the master password is wrong; nothing was deleted",
        DeletionResult.CODE_NEEDED to "this account has two-step sign-in: type the current code; nothing was deleted",
        DeletionResult.WRONG_CODE to "the two-step code is wrong or was used already; nothing was deleted",
        DeletionResult.BLOCKED to "something now stands in the way (listed above); nothing was deleted",
        DeletionResult.STILL_CHANGING to "your shared vaults kept changing while andvari tried; nothing was deleted; try again",
        DeletionResult.CHANGED_ELSEWHERE to "the master password was changed on another device meanwhile; nothing was deleted",
        DeletionResult.OUTCOME_UNKNOWN to "andvari can't tell yet whether the account was deleted: the answer never came",

        // ---- people, devices ----
        ComparisonResult.LINK_FAILED to "the connection could not be checked",
        ProofResult.WRONG_PASSWORD to "the master password is wrong; nothing was approved",
        ProofResult.BIOMETRICS_NOT_USED to "fingerprint or face cannot be used for this now: enter your master password",
        ProofResult.CHANGED_ELSEWHERE to "the master password was changed on another device meanwhile; nothing was approved",
        ProofResult.NOT_POSSIBLE to "that device is gone already, or it is this one",
        ProofResult.PROOF_REFUSED_LINK_ENDED to "the server did not accept the proof of the master password; nothing was approved, and the link has ended",

        // ---- links someone sent ----
        InviteResult.NOT_AN_INVITE to "this is not a link andvari knows",
        InviteResult.EXPIRED to "this link has expired: ask the person who sent it for a new one",
        InviteResult.ALREADY_USED to "someone used this link already: ask the person who sent it for a new one",
        InviteResult.NOT_FOUND to "this link is unknown, or whoever made it took it back",
        InviteResult.OWN_LINK to "this is a link you made yourself",
        InviteResult.DOES_NOT_CHECK_OUT to "this link did not check out; nothing was sent",
        InviteResult.OTHER_ADDRESS to "this link's server names another address than the link; nothing was sent",
        InviteResult.IDENTITY_CONFLICT to "the link's server is not the one this device knows at that address; nothing was sent",
        InviteResult.SERVER_CHANGED to "the link's server changed since this device last saw it",
        InviteResult.SETUP_ALREADY_DONE to "this server is set up already; the set-up link is no longer needed",
        InviteResult.NOT_USABLE_SIGNED_IN to "this link cannot be used while you are signed in to this server",

        // ---- choosing a server ----
        ServerResult.NOT_SET_UP_YET to "this server is not set up yet",
        ServerResult.IDENTITY_CONFLICT to "this server is not the one this device knows at that address",
        ServerResult.CARD_NOT_ACCEPTED to "this server's identity card was not accepted; nothing was sent",
        ServerResult.OTHER_ADDRESS to "this server's identity card names another address",
        ServerResult.NOT_TAKING_ACCOUNTS to "this server takes no new accounts right now",
        ServerResult.NO_OPERATOR_RECOVERY to "this server offers no recovery by its operator",
        ServerResult.SETUP_LINK_NOT_USABLE to "this set-up link expired, was used, or did not check out",
        ServerResult.SETUP_ALREADY_DONE to "this server is set up already",
        ServerResult.WRONG_PASSWORD to "the master password is wrong; nothing was sent",
        ServerResult.SERVER_CHANGED to "this server changed since this device last saw it",

        // ---- sign-up ----
        SignUpStartResult.INVALID_EMAIL to "that is not an email address",
        SignUpStartResult.EMAIL_DOMAIN_NOT_ACCEPTED to "this server takes no addresses of that domain",
        SignUpStartResult.AGE_CONFIRMATION_NEEDED to "confirm that you are 13 or older",
        SignUpStartResult.SIGNUP_CLOSED to "sign-up is closed on this server",
        SignUpStartResult.SIGNUP_FULL to "this server takes no more accounts",
        CodeResult.WRONG_CODE to "that code is wrong, expired or used up: ask for another",
        CreateAccountResult.WEAK_PASSWORD to "the master password is too weak; nothing was sent",
        CreateAccountResult.INVALID_EMAIL to "that is not an email address",
        CreateAccountResult.EMAIL_TAKEN to "an account with this address exists already: sign in",
        CreateAccountResult.EMAIL_NOT_THE_LINKS to "this link was made for another email address",
        CreateAccountResult.AGE_CONFIRMATION_NEEDED to "confirm that you are 13 or older",
        CreateAccountResult.SIGNUP_CLOSED to "sign-up is closed on this server",
        CreateAccountResult.SIGNUP_FULL to "this server takes no more accounts",
        CreateAccountResult.DAILY_LIMIT to "this server takes no more new accounts today: try again tomorrow",
        CreateAccountResult.VERIFICATION_EXPIRED to "the confirmed address ran out of time: start again",
        CreateAccountResult.LINK_GONE to "the link expired, was used or was taken back meanwhile",
        CreateAccountResult.SERVER_NOT_SET_UP to "this server is not set up yet",
        CreateAccountResult.SETUP_ALREADY_DONE to "this server already has its operator",
        CreateAccountResult.OPERATOR_RECOVERY_UNAVAILABLE to "this server offers no recovery by its operator",
        CreateAccountResult.MAY_EXIST to "the account may exist: sign in",

        // ---- sign-in, linking this device ----
        SignInAnswer.CODE_NEEDED to "type the code from your authenticator app",
        SignInAnswer.WRONG to "the email address, the master password or the code is wrong",
        SignInAnswer.LINK_REQUIRED to "this account takes new devices only when one of its devices links them",
        SignInAnswer.OPERATOR_NEEDS_COMPUTER to "the operator account signs in only on a computer",
        SignInAnswer.TRUST_GATE_FIRST to "confirm this server first",
        SignInAnswer.SERVER_MOVED to "the server moved, and this device verified the signed move: the screen of that server names the new address",
        DeviceLinkScanResult.NOT_A_DEVICE_LINK to "this is not a link from your other device",
        DeviceLinkScanResult.IDENTITY_CONFLICT to "the link's server is not the one this device knows at that address",
        DeviceLinkScanResult.SERVER_CHANGED to "the link's server changed since this device last saw it",
        DeviceLinkScanResult.CARD_NOT_ACCEPTED to "the link's server's identity card was not accepted; nothing was sent",
        DeviceLinkScanResult.OTHER_ADDRESS to "the link's server names another address; start again from your other device",
        LinkPasswordResult.CODE_NEEDED to "type the code from your authenticator app",
        LinkPasswordResult.WRONG to "the master password or the code is wrong",
        LinkPasswordResult.ENDED to "the link ended",
        LinkPasswordResult.OPERATOR_NEEDS_COMPUTER to "the operator account signs in only on a computer",

        // ---- recovery ----
        KitScanResult.NOT_A_KIT to "this is not a recovery kit",
        KitScanResult.INVALID_EMAIL to "that is not an email address; nothing was sent",
        KitScanResult.IDENTITY_CONFLICT to "the kit's server is not the one this device knows at that address",
        KitScanResult.SERVER_CHANGED to "the kit's server changed since this device last saw it",
        KitScanResult.CARD_NOT_ACCEPTED to "the kit's server's identity card was not accepted; nothing was sent",
        KitScanResult.OTHER_ADDRESS to "the kit's server names another address",
        KitRecoverResult.KIT_NOT_ACCEPTED to "this kit was not accepted: it may be another account's, or a newer kit replaced it",
        KitRecoverResult.OPERATOR_NEEDS_COMPUTER to "this is the operator account's kit: recover it on a computer; nothing was changed",
        ReplacePasswordResult.WEAK_PASSWORD to "the new master password is too weak; nothing was sent",
        ReplacePasswordResult.TOO_LATE to "the recovery ran out of time or was used: start again",
        ReplacePasswordResult.ACCOUNT_DISABLED to "this account is disabled: the operator turns it on again first",
        ReplacePasswordResult.MAY_HAVE_WORKED to "no answer came: the new password may be in force; sign in with it",
        ReplacePasswordResult.OPERATOR_NEEDS_COMPUTER to "the new password is set and the old kit no longer works: sign in on a computer and make a new kit there",
        AskOperatorResult.INVALID_EMAIL to "that is not an email address",

        // ---- the server moved; the kit ----
        MoveResult.ALREADY_PINNED_THERE to "this device already knows a server at the new address; nothing moved",
        MoveResult.MOVED_NOT_VERIFIED to "this device followed the move, but the new address did not check out",
        KitConfirmResult.MISMATCH to "a group does not match your kit",
        KitConfirmResult.REPLACED to "another device made a newer kit meanwhile, so this one no longer works",
        KitConfirmResult.WRONG_PASSWORD to "the master password is wrong; no kit was made",

        // ---- links this account makes, and answering one ----
        LinkCreateResult.NOT_ALLOWED to "this account may not make this link here",
        LinkCreateResult.TOO_MANY_OPEN_LINKS to "you have as many open links as the server allows: take one back first",
        LinkCreateResult.TOO_MANY_CONTACTS to "you are connected with as many people as an account can be",
        LinkCreateResult.BAD_LIFETIME to "a link cannot last that long",
        ConnectResult.ALREADY_USED to "someone answered this link first",
        ConnectResult.EXPIRED to "this link has expired",
        ConnectResult.TOO_MANY_CONTACTS to "you are connected with as many people as an account can be",

        // ---- shared vaults ----
        VaultActionResult.NEEDS_UNCOMPARED_WARNING to "you have not compared codes with this person yet; nothing was shared",
        VaultActionResult.NOT_OWNER to "only the vault's owner can do this",
        VaultActionResult.NOT_ALLOWED to "the vault's rules do not allow this now; nothing was changed",
        VaultActionResult.READ_ONLY to "this vault is read-only on this device; nothing was changed",
        VaultActionResult.CHANGED_MEANWHILE to "the vault changed meanwhile; nothing was changed: try again",
        VaultActionResult.OFFER_EXPIRED to "the offer has expired",
        VaultActionResult.NOT_CONNECTED to "the server does not know you two as connected",
        VaultActionResult.NOT_A_CONTACT_HERE to "this person is not confirmed on this device",
        VaultActionResult.LINK_AGAIN to "connect with this person again first: their keys can't be confirmed any more",
        VaultActionResult.NEEDS_NEWER to "update andvari first: this version can't check this person yet",
        VaultActionResult.MEMBER_LIMIT to "this person is in as many shared vaults as an account can be",
    )
}

/**
 * What an ask of the person's says: its [title] where the ask has one of its own (null: the place's own title), its
 * [lines] in order, its confirming button's label ([confirm]; null: the place's own label), and [tryAgain].
 */
class IphoneAskWords internal constructor(
    val title: IphoneText?,
    val lines: List<IphoneText>,
    val confirm: IphoneText?,
    /** The first answer where the ask has two; null: none. */
    val tryAgain: IphoneText? = null,
)

/**
 * The sentence of each value the iPhone's screen model hands, one function each, named for the value. Each says the
 * engine's keys and lines in their own words ([CopyKey.english]), the model's own lines and notices by
 * [IphonePlaceholder], and a name a server or a person chose only inside its slot.
 */
object IphoneSentences {
    /** What a [Said] says: its model line, its engine key or line, or else its result's own words; null when the result was done. */
    fun said(said: Said): IphoneText? = words(said.words, said.result, said.retryAfterSeconds)

    /** A contained fault's line; its vault id is never said. */
    fun wentWrong(wentWrong: WentWrong): IphoneText = modelLine(wentWrong.line, null)

    /** What stands beside the kit for its refusal; null where the kit's own line already says it. */
    fun kitRefusal(refusal: KitRefusal): IphoneText? = refusal.words?.let { words(it, refusal.result, 0) }

    /** One of the model's own lines; a kept-account line names [kept] (the account, its server's name, its address). */
    fun modelLine(line: ModelLine, kept: MasterPasswordPrompt?): IphoneText = when (line) {
        ModelLine.LOCK_OVERTOOK -> IphoneText.ph(IphonePlaceholder.LOCK_OVERTOOK)
        ModelLine.PERSON_ENDED_OVERTOOK -> IphoneText.ph(IphonePlaceholder.PERSON_ENDED_OVERTOOK)
        ModelLine.SESSION_ENDED_OVERTOOK -> IphoneText.ph(IphonePlaceholder.SESSION_ENDED_OVERTOOK)
        ModelLine.WENT_WRONG -> IphoneText.ph(IphonePlaceholder.WENT_WRONG)
        ModelLine.VAULT_WENT_WRONG -> IphoneText.ph(IphonePlaceholder.VAULT_WENT_WRONG)
        ModelLine.RECOVERY_IDLE_DROPPED -> IphoneText.ph(IphonePlaceholder.RECOVERY_IDLE_DROPPED)
        ModelLine.KEPT_ACCOUNT_SIGN_OUT_FIRST -> IphoneText.phNamed(IphonePlaceholder.KEPT_ACCOUNT_SIGN_OUT_FIRST, *keptSlots(kept))
        ModelLine.KEPT_ACCOUNT_SIGN_OUT_FIRST_NOT_CONFIRMED -> IphoneText.phNamed(IphonePlaceholder.KEPT_ACCOUNT_SIGN_OUT_FIRST_NOT_CONFIRMED, *keptSlots(kept))
        ModelLine.KEPT_ACCOUNT_PASSWORD_IN_FORCE -> IphoneText.phNamed(IphonePlaceholder.KEPT_ACCOUNT_PASSWORD_IN_FORCE, *keptSlots(kept))
        ModelLine.KEPT_ACCOUNT_PASSWORD_IN_FORCE_NOT_CONFIRMED -> IphoneText.phNamed(IphonePlaceholder.KEPT_ACCOUNT_PASSWORD_IN_FORCE_NOT_CONFIRMED, *keptSlots(kept))
        ModelLine.PASSWORDS_DIFFER -> IphoneText.ph(IphonePlaceholder.PASSWORDS_DIFFER)
    }

    /** An engine key's sentence, as the shared code gives it (a key awaiting the owner's words is a placeholder). */
    fun key(key: CopyKey): IphoneText = IphoneText.of(key)

    /**
     * The line of one [IphonePlaceholder]: its approved words, or its gloss marked where it has none. An entry whose
     * words hold a part (`{`) cannot be shown bare, so it is given as its marked gloss; its own function fills the part.
     */
    fun placeholder(placeholder: IphonePlaceholder): IphoneText =
        if (placeholder.words?.contains('{') == true) IphoneText.Ph(placeholder, emptyList(), ownGloss = placeholder.gloss)
        else IphoneText.ph(placeholder)

    /**
     * The line straight under a vault's name wherever a vault is chosen, saying who owns it ([VaultChoiceView.owner]):
     * the person's own vaults (the personal vault, a shared vault this account owns) say [CopyKey.VAULT_OWNER_YOURS]
     * alone, told apart by [VaultChoiceOwner.yours] and never by its words (a contact's label can read "Yours"); any
     * other vault says [IphonePlaceholder.VAULT_OWNED_BY] around the owner text core hands, as it hands it. Null where
     * the choice carries no owner (the older session path builds its choices without one): nothing is drawn then.
     */
    fun vaultOwner(owner: VaultChoiceOwner?): IphoneText? = when {
        owner == null -> null
        owner.yours -> IphoneText.of(CopyKey.VAULT_OWNER_YOURS)
        else -> IphoneText.ph(IphonePlaceholder.VAULT_OWNED_BY, owner.text)
    }

    /**
     * The line under the first screen's second button while sign-up needs an invitation. Its part is the first
     * button's label, which on the iPhone is the shared sentence [CopyKey.FIRST_SCAN_INVITE].
     */
    fun firstSignupInvitationOnlyLine(): IphoneText =
        IphoneText.ph(IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY_LINE, key(CopyKey.FIRST_SCAN_INVITE).shown())

    /** An engine line, its slots filled by the engine, as the shared code gives it. */
    fun line(line: CopyLine): IphoneText = IphoneText.of(line)

    /** The notice that this device's saved sign-in cannot be read ([IphoneTrustModel.savedSignInUnreadable]); null without it. */
    fun savedSignInUnreadable(unreadable: Boolean): IphoneText? = if (unreadable) IphoneText.ph(IphonePlaceholder.SAVED_SIGN_IN_UNREADABLE) else null

    /** The line that the two-step code's step has ended ([IphoneTrustModel.signInCodeSpent]); null while it has not. */
    fun signInCodeSpent(spent: Boolean): IphoneText? = if (spent) IphoneText.ph(IphonePlaceholder.SIGN_IN_CODE_STEP_SPENT) else null

    /** The cover over a kit ([IphoneTrustModel.kitCovered]): the background's, or a fault's ([byFault]); null while none. */
    fun kitCovered(covered: Boolean, byFault: Boolean): IphoneText? = when {
        !covered -> null
        byFault -> IphoneText.ph(IphonePlaceholder.KIT_COVERED_BY_FAULT)
        else -> IphoneText.ph(IphonePlaceholder.KIT_COVERED)
    }

    /** The engine's warning before a kit is locked away ([IphoneTrustModel.kitIdleWarning]); null while none. */
    fun kitIdleWarning(warning: CopyLine?): IphoneText? = warning?.let { IphoneText.of(it) }

    /** The kit's date line: [date] is the kit's day ([KitHold.madeAtMs]) as the phone writes a date in its own language. */
    fun kitMadeOn(date: String): IphoneText = IphoneText.ph(IphonePlaceholder.KIT_MADE_ON, date)

    /**
     * The line of the lock screen or the first screen for a deletion whose outcome nobody can tell yet, from the
     * snapshot [s] and the model's own [cannotTell] ([IphoneTrustModel.deletionCannotTell]) and [copyKept]
     * ([IphoneTrustModel.deletionCopyKept]); null where nothing is to be said. On a lock screen the person's own lock
     * reached, the engine's flag ([io.silencelen.andvari.core.app.LockedScreen.deletionOutcomeUnknown]) says andvari
     * asked and got no answer; a lock screen of a session the server ended keeps the line that the server signed this
     * device out. On the first screen, the engine's notice ([EntryScreen.FirstRun.deletionOutcomeUnknown], dismissed with
     * `dismissNotice`) where it gives one, else the model's own line: never both. Never "deleted".
     */
    fun deletionCannotTell(s: AppSnapshot, cannotTell: Boolean, copyKept: Boolean): IphoneText? {
        val locked = s.locked
        return deletionLine(
            lockedUnknown = locked != null && locked.deletionOutcomeUnknown && (!locked.signedOutByServer || locked.sessionNotConfirmed),
            notice = (s.entry as? EntryScreen.FirstRun)?.deletionOutcomeUnknown,
            cannotTell = cannotTell,
            copyKept = copyKept,
        )
    }

    /** [deletionCannotTell] over the values it reads: the lock screen's flag of the person's own lock, then the engine's notice, then the model's own line. */
    internal fun deletionLine(lockedUnknown: Boolean, notice: DeletionOutcomeUnknownNotice?, cannotTell: Boolean, copyKept: Boolean): IphoneText? = when {
        lockedUnknown -> IphoneText.ph(IphonePlaceholder.LOCK_DELETION_OUTCOME_UNKNOWN)
        notice != null -> IphoneText.of(notice.line)
        else -> deletionCannotTell(cannotTell, copyKept)
    }

    /**
     * Where the deletion's outcome cannot be told ([IphoneTrustModel.deletionCannotTell]): that this phone keeps the
     * account's copy, or keeps none ([copyKept], [IphoneTrustModel.deletionCopyKept]); null where it can be told.
     */
    internal fun deletionCannotTell(cannotTell: Boolean, copyKept: Boolean): IphoneText? = when {
        !cannotTell -> null
        copyKept -> IphoneText.ph(IphonePlaceholder.DELETION_CANNOT_TELL)
        else -> IphoneText.ph(IphonePlaceholder.DELETION_CANNOT_TELL_NO_COPY)
    }

    /** The warning before the kept account [kept] is signed out: what is deleted from this phone, and that it cannot be undone. */
    fun keptSignOutWarning(kept: MasterPasswordPrompt): IphoneText = IphoneText.phNamed(IphonePlaceholder.KEPT_ACCOUNT_SIGN_OUT_WARNING, *keptSlots(kept))

    /** The warning before this phone's own copy of the kept account [kept] is removed: what is deleted, and that it cannot be undone. */
    fun copyRemovalWarning(kept: MasterPasswordPrompt): IphoneText = IphoneText.phNamed(IphonePlaceholder.COPY_REMOVE_WARNING, *keptSlots(kept))

    /**
     * A sign-out's confirmation where it stands ([SignOutAsk.state]); null while it is closed. The first step: the
     * engine's line of the changes not sent, what sending them first answered, and the sign-out button (a switch's
     * first step is its own place, with the engine's label). The second: its title and button, by [SignOutAskState.switching].
     * Over a copy that cannot be opened ([SignOutCheck.unopenableCopy]), at either step and for a switch too: the engine's
     * line alone (with the working mark while the opening is tried again), the first answer that tries it again
     * ([IphoneAskWords.tryAgain]) and the second that deletes the copy ([IphoneAskWords.confirm]).
     */
    fun signOutAsk(state: SignOutAskState): IphoneAskWords? = when {
        state.step == SignOutStep.CLOSED -> null
        state.check?.unopenableCopy == true -> unopenableAsk(state.check, state.trying)
        else -> ordinarySignOutAsk(state)
    }

    private fun unopenableAsk(check: SignOutCheck, trying: Boolean): IphoneAskWords = IphoneAskWords(
        title = null,
        lines = listOfNotNull(
            check.unopenableLine?.let { IphoneText.of(it) },
            if (trying) IphoneText.ph(IphonePlaceholder.WORKING) else null,
        ),
        confirm = check.deleteCopyLabel?.let { IphoneText.of(it) },
        tryAgain = check.tryAgainLabel?.let { IphoneText.of(it) },
    )

    private fun ordinarySignOutAsk(state: SignOutAskState): IphoneAskWords? = when (state.step) {
        SignOutStep.CLOSED -> null
        SignOutStep.FIRST -> IphoneAskWords(
            title = null,
            lines = listOfNotNull(
                state.check?.restoredLine?.let { IphoneText.of(it) },
                state.check?.line?.let { IphoneText.of(it) },
                state.sendAnswer?.let { IphoneText.forResult(it, 0) },
                if (state.sending) IphoneText.ph(IphonePlaceholder.WORKING) else null,
            ),
            confirm = if (state.switching) null else IphoneText.ph(IphonePlaceholder.SIGN_OUT),
        )
        SignOutStep.SECOND -> IphoneAskWords(
            title = IphoneText.ph(if (state.switching) IphonePlaceholder.SWITCH_SECOND_CONFIRM else IphonePlaceholder.SIGN_OUT_SECOND_CONFIRM),
            lines = listOfNotNull(state.check?.restoredLine?.let { IphoneText.of(it) }, state.check?.line?.let { IphoneText.of(it) }),
            confirm = IphoneText.ph(if (state.switching) IphonePlaceholder.SWITCH_ALL_THE_SAME else IphonePlaceholder.SIGN_OUT_ALL_THE_SAME),
        )
    }

    /** The second step of forgetting an account whose deletion got no answer ([IphoneTrustModel.forgetUnknownAsked]); null while closed. */
    fun forgetUnknownAsk(ask: ForgetUnknownAsk?): IphoneAskWords? = ask?.let {
        IphoneAskWords(null, listOfNotNull(it.check.restoredLine?.let { r -> IphoneText.of(r) }, IphoneText.of(it.check.confirmLine), IphoneText.of(it.check.unsentLine)), IphoneText.ph(IphonePlaceholder.FORGET_UNKNOWN_DELETION_CONFIRM))
    }

    /** The question for the name a link carries ([IphoneTrustModel.nameAsk]), with the engine's reason a name was not kept; null while closed. */
    fun nameAsk(ask: NameAsk?): IphoneAskWords? = ask?.let {
        IphoneAskWords(null, listOfNotNull(IphoneText.of(CopyKey.LINK_NAME_NEEDED), it.refused?.let { r -> IphoneText.of(r) }), null)
    }

    /** The confirmation to remove the operator's account [held] from this phone ([IphoneTrustModel.removeHeldAsked]); null while closed. */
    fun removeHeldAsked(asked: Boolean, held: HeldOperatorAccount?): IphoneAskWords? =
        if (!asked || held == null) null else IphoneAskWords(null, listOf(IphoneText.of(held.removeLine)), IphoneText.ph(IphonePlaceholder.OPERATOR_HELD_REMOVE_CONFIRM))

    /** A wait the server named, in seconds, as a length of time ("a while" for none). */
    fun waitLength(seconds: Int): IphoneText = IphoneOutcomeWords.waitLength(seconds)

    /** How a link of this device to another ended, with the server's wait where it names one. */
    fun linkDeviceEnd(end: LinkDeviceEnd, retryAfterSeconds: Int): IphoneText = IphoneOutcomeWords.linkDeviceEnd(end, retryAfterSeconds)

    /** A shared vault's history state; null where it is verified. */
    fun vaultLogState(state: VaultLogState): IphoneText? = IphoneOutcomeWords.vaultLogState(state)

    private fun words(w: Words, result: IntentResult?, retryAfterSeconds: Int): IphoneText? {
        w.own?.let { return modelLine(it, w.kept) }
        w.placeholder?.let { return IphoneText.ph(it) }
        w.key?.let { return IphoneText.of(it) }
        w.line?.let { return IphoneText.of(it) }
        return result?.let { unlockAnswer(it) ?: IphoneText.forResult(it, retryAfterSeconds) }
    }

    /**
     * An unlock's answers that the lock screen says in words of its own, as the phone's lock screen says them: an unlock
     * that did not finish, and a wrong master password; null for every other result, which is said in its own words.
     */
    private fun unlockAnswer(r: IntentResult): IphoneText? = when (r) {
        VaultUnlockResult.STALE -> IphoneText.ph(IphonePlaceholder.UNLOCK_STALE)
        VaultUnlockResult.WRONG_PASSWORD -> IphoneText.ph(IphonePlaceholder.UNLOCK_WRONG_PASSWORD)
        else -> null
    }

    /** The kept account, its server's name and its address, in that order: each goes into its slot as it is; none without [kept]. */
    private fun keptSlots(kept: MasterPasswordPrompt?): Array<NameSlot> =
        if (kept == null) emptyArray() else arrayOf(NameSlot(kept.email.orEmpty(), named = true), NameSlot(kept.instance.name, named = true), NameSlot.said(kept.instance.origin))
}
