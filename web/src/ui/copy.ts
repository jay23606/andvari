/**
 * The design's copy as the web shows it (design 2026-11-15 §4.4, §7.7, §10, §12.2, §12.3), word for word as core's
 * `AppCopy` holds it. Values are filled in once, as plain text, and rendered as text, never markup.
 *
 * Sentences the design gives no wording for are marked `PLACEHOLDER` below, each with what it must say: a copy pass
 * is writing them. Never ship one as final copy.
 */
import { type KdfPolicyError, WEAK_KDF_MESSAGE } from "../crypto/keys";
import type { Adoption, HeldKnown, ResendOutcome } from "../vault/logstore";

/** `{0}`, `{1}`, … in [template] replaced by [values] in one pass (a value reading "{0}" is copied, not filled). */
export function fill(template: string, ...values: string[]): string {
  return template.replace(/\{(\d+)\}/g, (m, i: string) => {
    const v = values[Number(i)];
    return v === undefined ? m : v;
  });
}

/**
 * [text] less its last sentence, with the end of the sentence before it kept ("A. B. C." -> "A. B."). A sentence ends
 * at ".", "!" or "?" (with any closing quote or bracket after it) followed by a space. Throws on a single sentence, so
 * a line built from another can never come out empty.
 */
export function withoutLastSentence(text: string): string {
  let cut = -1;
  for (const m of text.matchAll(/[.!?][”"’)]*(?= +\S)/g)) cut = (m.index ?? 0) + m[0].length;
  if (cut < 0) throw new Error(`one sentence only: ${text}`);
  return text.slice(0, cut);
}

// §12.2: the web's first screen.
export const CREATE_ACCOUNT_HERE = "Create an account here";
export const SIGN_IN = "Sign in";
export const USE_THE_APP = "Joining with an invite or connecting with someone? Use the andvari app.";
export const SIGNUP_FULL = "Sign-up is full right now";
export const SIGN_IN_FORGOT = "Forgot your master password?";

// §4.4, §12.3: the Trust Gate and the card.
export const GATE_TITLE_CONNECT = "Connect to this server?";
export const GATE_BASELINE = "This server will store your encrypted vault and see your account activity (email, sign-ins, item counts). Only continue if you trust it.";
export const GATE_CALLS_ITSELF = "It calls itself “{0}” — nobody you know has vouched for it";
export const GATE_ENTERING_PASSWORD = "You're about to enter your master password for this server.";
export const GATE_KIND_CHANGE = "{0} ({1}) now says it is a {2} server. This changes who can be offered operator recovery. Continue only if you expected this.";
export const MASTER_PASSWORD_FOR = "Master password for {0} on {1} ({2})";
export const CARD_FORK = "This server's identity changed in a way andvari can't verify. Don't continue. If you trust the operator, ask them what happened.";
export const FORGET_THIS_SERVER = "Forget this server";
/** §4.4 "'Forget this server' says plainly that it deletes this copy". */
export const FORGET_DELETES_COPY = "What andvari has in this browser stays readable until you forget this server. Forget this server removes it from this browser, including changes that haven't synced. Your account on the server is not affected.";
/**
 * Approved wording: in place of FORGET_DELETES_COPY on a forked server's card, for the account this browser's stored card
 * names as the operator: no browser opens that account, so nothing of its copy is said to stay readable.
 */
export const FORGET_DELETES_COPY_OPERATOR = "Forget this server removes the copy from this browser, including changes that haven't synced. Your account on the server is not affected.";
/** §4.4, the copy under a fork stays readable. */
export const FORKED_COPY_READ = "This browser still has a copy of your vault. You can open it to read, copy and export what's in it. Nothing is sent to this server, and nothing can be changed.";
/**
 * Approved wording: in place of FORKED_COPY_READ on the copy form of a forked or stopped copy, for the account this
 * browser's stored card names as the operator: no browser opens that account, so the form offers no open.
 */
export const FORKED_COPY_READ_OPERATOR = "This browser still has a copy of your vault. Nothing is sent to this server, and nothing can be changed.";
/** The button that opens that copy. */
export const FORKED_COPY_OPEN = "Open the copy in this browser";
/** There is no copy to open. */
export const FORKED_NO_COPY = "There's no copy of this account in this browser to open.";
/**
 * The first line of a browser whose copy stopped after a jump of the
 * server's counter (vault/restorestop.ts), above the vault and on the unlock card, and the first screen's refusal of the
 * kit's recovery and of the sign-up for its address.
 */
export const RESTORED_STOPPED = "This server looks as if it was restored from an earlier backup, so andvari stopped using it on this device and took none of its items.";
/**
 * The second line of a stopped copy, under {@link RESTORED_STOPPED}, and
 * the first line of its sign-out ask. The browser's backup file holds the items, not their attached files.
 */
export const RESTORED_KEEP_SAVES = "This device may hold saves the server no longer has. To keep them, make a backup file before you sign out; it holds your items, not their attached files. Then sign out and sign in again to see what the server holds.";
/**
 * Approved wording: in place of RESTORED_KEEP_SAVES as the second line of a stopped copy, for the account this browser's
 * stored card names as the operator: a backup file needs the copy opened, and no browser opens that account.
 */
export const RESTORED_KEEP_SAVES_OPERATOR = "This device may hold saves the server no longer has. If you need them, make them again in the desktop app or andvari-cli.";
/** The third line of a stopped copy, under {@link RESTORED_KEEP_SAVES}. */
export const RESTORED_ASK_OPERATOR = "If nobody told you about a restore, ask the server's admin before you sign out: the server may be misbehaving.";
/**
 * The app bar's status of a stopped copy, in place of the sync's own
 * states: it syncs nothing, and sends only the routes a stopped copy still sends (api/sends.ts).
 */
export const RESTORED_STATUS = "andvari stopped using this server on this device";
/**
 * Where the stop of a copy after a jump of the server's counter kept a
 * change from leaving (a rename, a sharing action of the signed vault log), in place of {@link LOG_NOT_SENT}, whose way
 * on, loading the page again, does not help there.
 */
export const RESTORED_NOT_ASKED = "andvari didn't send this, because it stopped using this server on this device. Nothing was changed. You can do it after you sign out and sign in again.";

// ---- The first screen's way out of a stopped copy: under the refusal of the kit's recovery or of the sign-up ----

/** The button under {@link RESTORED_STOPPED} where the first screen refuses the kit's recovery or the sign-up of a stopped account's address. */
export const STOPPED_COPY_REMOVE = "Remove this browser's copy";
/**
 * That button's question, first paragraph. {0} the address that was
 * typed. The count of changes not sent follows it ({@link unsentLine}), then {@link STOPPED_COPY_REMOVE_KEEP_HINT}.
 */
export const STOPPED_COPY_REMOVE_ASK = "Remove this browser's copy of {0}? Without your master password, andvari can't open it, so no backup file can be made from it. What only this copy holds is lost, such as saves the server may no longer have. Nothing is sent to the server.";
/**
 * Approved wording: in place of {@link STOPPED_COPY_REMOVE_ASK} for the account this browser's stored card names as the
 * operator, whose copy no browser opens, with the master password or without it: the question less its sentence about
 * that password. {0} the address that was typed. The count follows in that account's words ({@link operatorUnsentLine}),
 * and no {@link STOPPED_COPY_REMOVE_KEEP_HINT}.
 */
export const STOPPED_COPY_REMOVE_ASK_OPERATOR = "Remove this browser's copy of {0}? What only this copy holds is lost, such as saves the server may no longer have. Nothing is sent to the server.";
/**
 * Said after {@link STOPPED_COPY_REMOVE_ASK}, in its paragraph, only where something is held for that account (held
 * copies kept in this browser); left out where nothing is.
 */
export const STOPPED_COPY_REMOVE_ASK_HELD = "Anything under Recently removed or Items set aside stays here, sealed, until its 30 days end.";
/** The question's last paragraph. */
export const STOPPED_COPY_REMOVE_KEEP_HINT = "If you may still remember your password, keep the copy: it opens with your master password, and then you can make a backup file.";
/** The question's first button, which closes it and removes nothing. */
export const STOPPED_COPY_KEEP = "Keep it";
/** The question's second button, which removes the copy. */
export const STOPPED_COPY_REMOVE_CONFIRM = "Remove the copy";
/**
 * After "Remove the copy", where the removal can't run because another
 * tab of this browser has the account open. Nothing is removed and nothing is sent.
 */
export const STOPPED_COPY_NOT_REMOVED_OPEN = "This browser's copy wasn't removed, because andvari has this account open in another tab of this browser. Nothing was sent to the server. Close that tab, then try again.";
/**
 * After "Remove the copy", where the removal can't run because this
 * browser can't tell whether another tab has the account open (it has no Web Locks). Nothing is removed and nothing is sent.
 */
export const STOPPED_COPY_NOT_REMOVED_CANNOT_TELL = "This browser's copy wasn't removed, because this browser can't tell whether andvari has this account open in another tab. Nothing was sent to the server. To remove it, clear this site's data in the browser; that removes every account andvari keeps in this browser.";
/** After the removal. On "Create an account" its first two sentences only ({@link withoutLastSentence}). */
export const STOPPED_COPY_REMOVED = "This browser's copy is removed. Nothing was sent to the server. You can go on with your recovery kit.";
/**
 * After "Remove the copy" (the first screen, a stopped copy), Settings' "Remove the offline copy now" or Settings'
 * switch turning the copy off, where the removal stops because the held copies couldn't be moved aside first
 * (ui/session.ts wipeUnderLock): in place of the removed line, which is false then. One line for every place where
 * nothing was sent; the switch says {@link COPY_NOT_REMOVED_HELD_MOVE_SENT_ONE} or the plural where it sent changes first.
 */
export const COPY_NOT_REMOVED_HELD_MOVE = "This browser's copy wasn't removed, because andvari couldn't first move what's under Recently removed and Items set aside out of it. Nothing was sent or lost. andvari tries again the next time you open it in this browser, and doesn't use the copy until then.";
/**
 * Settings' switch turning the copy off, where the changes that waited in it were sent first and then the removal
 * stopped because the held copies couldn't be moved aside: in place of {@link COPY_NOT_REMOVED_HELD_MOVE}, whose
 * "Nothing was sent" is false then. For 1 change sent.
 */
export const COPY_NOT_REMOVED_HELD_MOVE_SENT_ONE =
  "1 change was sent to the server first. This browser's copy wasn't removed, though, because andvari couldn't move what's under Recently removed and Items set aside out of it. Nothing is lost. andvari tries again the next time you open it in this browser, and doesn't use the copy until then.";
/** As {@link COPY_NOT_REMOVED_HELD_MOVE_SENT_ONE}, for {0} changes sent (2 or more). */
export const COPY_NOT_REMOVED_HELD_MOVE_SENT =
  "{0} changes were sent to the server first. This browser's copy wasn't removed, though, because andvari couldn't move what's under Recently removed and Items set aside out of it. Nothing is lost. andvari tries again the next time you open it in this browser, and doesn't use the copy until then.";

// ---- The alert of a request for the operator's help (design §9.3 step 2), drawn above every view of the vault ----

/** The alert's line, while the account has a request the person did not mark as theirs. */
export const RECOVERY_ALERT = "Someone asked the server's admin to reset your account. If this wasn't you, cancel it.";
/** The button under each request of the alert, which sends that request's Cancel. */
export const RECOVERY_ALERT_CANCEL = "Cancel";
/** Directly under {@link RECOVERY_ALERT}, on a copy stopped after a jump of the server's counter only. */
export const RECOVERY_ALERT_STOPPED = "You can still cancel it here, although andvari stopped using this server on this device.";
/**
 * The approved words for the shared code's `CopyKey.RECOVERY_REQUEST_DETAILS`; the shared code's key follows them, and until
 * it does its text may differ. Under the alert's line, one per request: {0} when it was asked, {1} the kind of device the
 * server says, {2} when the wait ends.
 */
export const RECOVERY_REQUEST_DETAILS = "Asked on {0}, from a device the server says is {1}. The wait ends on {2}. After that, the server's admin will be asked to help whoever made this request set a new master password for this account.";
/**
 * The approved words for the shared code's `CopyKey.RECOVERY_REQUEST_ANSWERED`; the shared code's key follows them, and until
 * it does its text may differ. Under a request the server's admin already answered.
 */
export const RECOVERY_REQUEST_ANSWERED = "The server's admin has already answered this request, so whoever made it may already be able to open your vault. If it wasn't you, change your master password now, move what matters to a new account, and tell the admin.";
/**
 * The approved words for the shared code's `CopyKey.RECOVERY_REQUEST_HOLD_CUT_SHORT`; the shared code's key follows them, and
 * until it does its text may differ. Under a request whose wait the server cut short.
 */
export const RECOVERY_REQUEST_HOLD_CUT_SHORT = "The server says this request's wait ends sooner than the 7 days every request must wait. This device can't stop that. If it wasn't you, cancel it and tell the server's admin.";
/**
 * The shared code's `CopyKey.RECOVERY_REQUEST_CANCEL_NOT_TAKEN`, word for word: the phone's words as they stand, not yet put
 * to the owner for the browser. Under a request the server said it cancelled and still lists.
 */
export const RECOVERY_REQUEST_CANCEL_NOT_TAKEN = "The server said this request was canceled, but it still lists it. Try again, and tell the server's admin.";
/**
 * The shared code's `CopyKey.RECOVERY_REQUEST_WAS_ME`, word for word: the phone's words as they stand, not yet put to the
 * owner for the browser. The alert's second button, kept in this browser only.
 */
export const RECOVERY_REQUEST_WAS_ME = "This was me";
/**
 * Under the alert's line, with no button, where a request is listed with
 * a state or a kind of device this browser doesn't know, or a row of the list could not be read, or the last sync counted
 * more requests than the list holds.
 */
export const RECOVERY_REQUEST_UNREADABLE_HERE = "The server says someone asked its admin to reset this account, but this device couldn't read the request, so it can't cancel it. Ask the admin to stop it.";
/**
 * Under the alert's line, in place of {@link RECOVERY_REQUEST_UNREADABLE_HERE},
 * where a read of the list failed while a request is listed or after a sync counted one, a Cancel's own read included;
 * the requests shown before keep their Cancel.
 */
export const RECOVERY_REQUESTS_NOT_READ = "The server says someone asked its admin to reset this account, but this device couldn't read the list of requests just now. If a request shown here wasn't you, cancel it. If none is shown and it wasn't you, ask the admin to stop it.";
/**
 * Approved wording: under the alert, after a Cancel the server answered 404 `request_unknown`. Must say:
 * the server says it doesn't know this request, so nothing was cancelled; if it is still shown here, ask the server's
 * admin to stop it.
 */
export const RECOVERY_CANCEL_REQUEST_UNKNOWN = "The server says it doesn't know this request, so nothing was canceled. If it's still shown here, ask the server's admin to stop it.";
/**
 * Approved wording: under the alert, after a Cancel refused as `bad_statement` (the server's 400 for the
 * signed statement, or this browser's own failure to sign it). Must say: this device's cancel was refused, so the request
 * wasn't cancelled; ask the server's admin to stop it.
 */
export const RECOVERY_CANCEL_REFUSED = "andvari couldn't cancel this request from this browser, so it wasn't canceled. Ask the server's admin to stop it.";
/**
 * Approved wording: under the alert, after a Cancel the server answered 426. Must say: this version of
 * andvari is too old for this server, so the request wasn't cancelled; load the page again to update andvari, then
 * cancel it.
 */
export const RECOVERY_CANCEL_UPDATE_REQUIRED = "This version of andvari is too old for this server, so the request wasn't canceled. Load this page again to update andvari, then cancel it.";
/**
 * CARD_RECORD_DAMAGED, title and body: this browser's pin record of the origin does not decode, and
 * (as core's engine shows its orphan) a kept session whose origin holds no pin record. {0} the origin. Two paragraphs,
 * split at the line break. Its one button is {@link FORGET_THIS_SERVER}.
 */
export const CARD_RECORD_DAMAGED_TITLE = "andvari can't read its record of this server";
export const CARD_RECORD_DAMAGED =
  "The record this device keeps of the identity of {0} is damaged, or comes from a newer version of andvari. Without it andvari can't tell whether this is still the same server, so it has stopped using it on this device.\nIf you went back to an older version of andvari, update it. Otherwise choose Forget this server and connect again. That removes this server's data from this device, including changes that hadn't synced. Your account on the server is not affected.";
/**
 * CARD_OTHER_ADDRESS, title and body: a first pin refused with `origin_mismatch`. {0} the address
 * this browser dialed (the one that served it), {1} the address the card names. No buttons.
 */
export const CARD_OTHER_ADDRESS_TITLE = "This address doesn't match the server's identity card";
export const CARD_OTHER_ADDRESS =
  "The server at {0} showed an identity card made for a different address, {1}. andvari didn't connect, and nothing of yours was sent. The address may be wrong, the server may have moved, or someone may be imitating it. Check the address with the person who runs the server.";
/** CARD_NOT_VERIFIED: under a pin, a newer card failed verification. A notice where CARD_WITHHELD shows. */
export const CARD_NOT_VERIFIED =
  "This server showed an update to its identity card that andvari can't verify. andvari ignored it and kept the card it had already checked. If this message stays, ask the operator what happened.";
/** GATE_TITLE_KIND_CHANGE: the kind-change gate's title and its two buttons. The body is GATE_KIND_CHANGE. */
export const GATE_TITLE_KIND_CHANGE = "This server says it changed";
export const GATE_KIND_CONTINUE = "Continue";
export const GATE_KIND_NOT_NOW = "Not now";
/** Core's CARD_MOVED_UPDATE: CARD_OTHER_ADDRESS says the baked public instance shows this in its place. */
export const CARD_MOVED_UPDATE = "This server says it moved. Update andvari.";
/** Approved wording: §4.4, the unlock card of a session the server ended, with the offline copy kept. */
export const SESSION_ENDED_HELD = "The server signed this browser out. Your master password still opens the copy in this browser, read-only. Sign in again to sync and make changes.";
/**
 * Approved wording: a session this browser could not confirm (a refresh whose answer never came had no try left, spec 03 §2),
 * said where the session ends and on the card the person lands on. No server ended it, so it is never said as ended by
 * the server, nor as revoked. Must say: andvari could not confirm this browser's session with its server in time; it sent
 * nothing again, so no other session was ended; sign in again on this browser, which also ends the session that could
 * not be confirmed (the server may still hold it).
 */
export const SESSION_NOT_CONFIRMED =
  "andvari couldn't confirm this browser's session with your server in time. It didn't try again, so none of your other sessions was ended. Sign in again on this browser: that also ends the session that couldn't be confirmed.";
/**
 * Approved wording: where a session this browser could not confirm ends on a browser without the offline copy, and changes
 * made here were not sent (they go with the session: there is no copy to keep them). {0} the count. Never says the
 * session expired. Must say: how many changes made in this browser were not sent before it ended its session, and that
 * they are lost.
 */
export const UNSENT_LOST_NOT_CONFIRMED = "{0} changes made in this browser weren't sent before andvari ended this browser's session, and they are lost.";
/**
 * Approved wording: as UNSENT_LOST_NOT_CONFIRMED, for exactly one change. Never says the session expired. Must say: one
 * change made in this browser was not sent before it ended its session, and it is lost.
 */
export const UNSENT_LOST_NOT_CONFIRMED_ONE = "1 change made in this browser wasn't sent before andvari ended this browser's session, and it is lost.";
/**
 * Approved wording: the sign-out that deletes this browser's copy after its session ended (not revoked, not one this
 * browser could not confirm), where one change made here was not sent. Counts only the person's own changes.
 */
export const UNSENT_LOST_SESSION_ENDED_ONE = "1 change made in this browser wasn't sent before your session ended, and it is lost.";
/** Approved wording: as above, more than one. {0} the count. */
export const UNSENT_LOST_SESSION_ENDED_MANY = "{0} changes made in this browser weren't sent before your session ended, and they are lost.";
/**
 * PLACEHOLDER: a request that needed the session renewed, where this browser could not save the mark that a renewal is
 * on its way (its storage refused the write), so nothing was sent. Must say: this browser could not save what it needs to
 * renew the session, so nothing was sent; free some space in the browser's storage, or sign in again.
 */
/**
 * Approved wording: on the card after a person's own sign-out of an account whose session this browser could not confirm
 * with its server (a refresh that got no answer; the token kept for the next sign-in's name goes with the sign-out).
 * Must say: the end of that session could not be confirmed with the server; to end it, sign in again on this browser and
 * then sign out, or remove this browser from the list of devices on another device. (A sign-in again alone does not end
 * it: a browser's entry at the server ends only what a sign-in names, and the token is no longer kept to be named.)
 */
export const SIGN_OUT_NOT_CONFIRMED =
  "You're signed out, but andvari couldn't confirm with your server that this browser's session ended. To end it, sign in again on this browser and then sign out, or remove this browser from your devices on another of your devices: Settings → Your devices. Otherwise it stays listed until it runs out.";
/**
 * Approved wording: on the card after a person's own sign-out of an account whose session this browser could not confirm
 * with its server, where removing what this browser kept of that session could not be written (tried twice). Must say:
 * the end of that session could not be confirmed with the server, and this browser still holds data of that session and
 * could not remove it; to end it, remove this browser from the list of devices on another device (the only way that
 * then works).
 */
export const SIGN_OUT_KEPT_NOT_REMOVED =
  "You're signed out, but andvari couldn't confirm with your server that this browser's session ended, and this browser still holds data of that session that it couldn't remove. To end it, remove this browser from your devices on another of your devices: Settings → Your devices.";
/**
 * Approved wording: on the card a tab lands on when its session ended because another account was signed in on this browser
 * (with the offline copy on, a browser holds one account's session at a time; nothing was sent, and this account was not
 * signed out by anyone). Must say: another account is signed in on this browser now, so this tab's session ended here; to
 * go on with this account, sign in again (which takes this browser's session from the other account).
 */
export const ANOTHER_ACCOUNT_SIGNED_IN =
  "Another account is signed in on this browser now, so this tab's session ended here. To go on with your account, sign in again: the other account's session on this browser then ends.";
/** Approved wording: a renewal of the session whose new keys this browser could not save where every tab shares them; nothing was sent. */
export const RENEWAL_NOT_SAVED = "This browser couldn't store what andvari needs to renew your session, so nothing was sent. Free some space in the browser's storage, or sign in again.";
/**
 * Approved wording: the vault's notice while the copy of that session is open to read (in place of SESSION_ENDED_COPY, which
 * says the server signed the browser out). Must say: this browser could not confirm its session with the server in time
 * and ended it itself; you're reading the copy in this browser: nothing is sent, and nothing can be changed; to sync
 * again, lock, then sign in.
 */
export const SESSION_NOT_CONFIRMED_COPY =
  "andvari couldn't confirm this browser's session with your server in time, so it ended the session itself. You're reading the copy in this browser: nothing is sent, and nothing can be changed. To sync again, lock, then sign in.";
/** Approved wording: §4.4, the line above the read-only open of that copy. */
export const ENDED_COPY_READ = "You can open the copy in this browser with your master password to read, copy and export what's in it. Nothing is sent, and nothing can be changed until you sign in again.";
/** Approved wording: the button that opens it. */
export const ENDED_COPY_OPEN = "Open the copy";
/** Approved wording: §4.4 "with a notice in view", the vault's notice while that copy is open. */
export const SESSION_ENDED_COPY = "The server signed this browser out. You're reading the copy in this browser: nothing is sent, and nothing can be changed. To sync again, lock, then sign in.";
/** Approved wording: the changes the queue still holds when the server ended the session. {0} the count. */
export const KEPT_CHANGES_ONE = "1 change hasn't been sent yet. It stays in this browser and is sent when you sign in again.";
/** Approved wording: as above, more than one. {0} the count. */
export const KEPT_CHANGES_MANY = "{0} changes haven't been sent yet. They stay in this browser and are sent when you sign in again.";

// The conflict copies this browser owes: each one a newer version held here that a served older one displaced, waiting
// for its own put to be taken. They are no change made in this browser (they may be another member's edits), so they
// are counted apart from the changes, by where they are and what the moment does with them (owedCopiesLine).
/** Approved wording: at an end of the session, the owed copies held only in this page's memory, which go with the page. */
export const OWED_COPIES_IN_PAGE_ONE = "1 newer version of an item was waiting to be saved as a copy. It was only in this page, so it's removed with this session.";
/** Approved wording: as above, more than one. {0} the count. */
export const OWED_COPIES_IN_PAGE_MANY = "{0} newer versions of items were waiting to be saved as copies. They were only in this page, so they're removed with this session.";
/** Approved wording: at an end of the session that deletes this browser's copy, the owed copies it kept. */
export const OWED_COPIES_AT_REST_REMOVED_ONE = "1 newer version of an item was waiting to be saved as a copy. It's removed with this browser's copy.";
/** Approved wording: as above, more than one. {0} the count. */
export const OWED_COPIES_AT_REST_REMOVED_MANY = "{0} newer versions of items were waiting to be saved as copies. They're removed with this browser's copy.";
/** Approved wording: at an end of the session where this browser's copy stays, the owed copies it keeps: the next sign-in sends them. */
export const OWED_COPIES_AT_REST_STAY_ONE = "1 newer version of an item is waiting to be saved as a copy. It stays in this browser and is sent when you sign in again.";
/** Approved wording: as above, more than one. {0} the count. */
export const OWED_COPIES_AT_REST_STAY_MANY = "{0} newer versions of items are waiting to be saved as copies. They stay in this browser and are sent when you sign in again.";
/** Approved wording: the person's own sign-out's question, the owed copies it removes, wherever they are kept. */
export const OWED_COPIES_SIGN_OUT_ONE = "1 newer version of an item is waiting to be saved as a copy. Signing out removes it.";
/** Approved wording: as above, more than one. {0} the count. */
export const OWED_COPIES_SIGN_OUT_MANY = "{0} newer versions of items are waiting to be saved as copies. Signing out removes them.";
/**
 * Approved wording: the question before a removal of this browser's copy that is not a sign-out (Forget this server,
 * Forget the earlier account, the removal of a stopped copy, Settings' turn-off and remove), after the changes' line: the
 * owed copies kept in the copy that the removal takes with it.
 */
export const OWED_COPIES_REMOVE_ONE = "1 newer version of an item is waiting to be saved as a copy. It's removed with this browser's copy.";
/** Approved wording: as above, more than one. {0} the count. */
export const OWED_COPIES_REMOVE_MANY = "{0} newer versions of items are waiting to be saved as copies. They're removed with this browser's copy.";
/**
 * Approved wording: the question of Settings' turn-off and remove, after the changes' line and OWED_COPIES_REMOVE_*: the
 * owed copies this page holds, which it keeps in its memory once the copy goes and sends at its later syncs.
 */
export const OWED_COPIES_CARRIED_ONE =
  "1 newer version of an item is waiting to be saved as a copy. Without the offline copy, it stays only in this page until it's saved, so closing or reloading the page first removes it.";
/** Approved wording: as above, more than one. {0} the count. */
export const OWED_COPIES_CARRIED_MANY =
  "{0} newer versions of items are waiting to be saved as copies. Without the offline copy, they stay only in this page until they're saved, so closing or reloading the page first removes them.";
/**
 * Approved wording: after a removal of this browser's copy that sent the owed copies once first, those whose put left in
 * that send and got no answer in time, and went with the copy. {0} the server's name, {1} how many.
 */
export const OWED_COPIES_UNSURE_ONE = "1 newer version of an item was sent to be saved as a copy, but no answer came in time: it may or may not have reached {0}. Look for it in your vault.";
/** Approved wording: as above, more than one. {0} the server's name, {1} how many. */
export const OWED_COPIES_UNSURE_MANY =
  "{1} newer versions of items were sent to be saved as copies, but no answer came in time: they may or may not have reached {0}. Look for them in your vault.";
/**
 * Approved wording: on the first screen of a start whose own wipe of a copy marked to be wiped on an earlier visit
 * completed and removed owed copies kept in it, in place of OWED_COPIES_AT_REST_REMOVED_*. Never for a count of 0, never
 * while that wipe is still owed.
 */
export const OWED_COPIES_REMOVED_AT_START_ONE = "This browser's copy has now been removed, with 1 newer version of an item that was waiting to be saved as a copy.";
/** Approved wording: as above, more than one. {0} the count. */
export const OWED_COPIES_REMOVED_AT_START_MANY = "This browser's copy has now been removed, with {0} newer versions of items that were waiting to be saved as copies.";
/** Approved wording: the armed "Forget this server" in place of FORGET_ARMED_LABEL, where no change is counted and owed copies are. */
export const FORGET_ANYWAY_LABEL = "Forget anyway";
/** Approved wording: the armed turn-off in place of OFFLINE_COPY_OFF_ARMED_LABEL, where no change is counted and owed copies are. */
export const OFFLINE_COPY_OFF_ANYWAY_LABEL = "Turn off anyway";
/** Approved wording: the armed "Remove the offline copy now" in place of its press over changes, where no change is counted and owed copies are. */
export const OFFLINE_COPY_REMOVE_ANYWAY_LABEL = "Remove anyway";
// The newer versions whose conflict copies were given up (kept, never sent): counted apart from the copies still
// waiting, by where they are and what the moment does with them (givenUpLine), each line right after the line of the
// copies still waiting, with its own count.
/** Approved wording: at an end of the session, the given-up versions held only in this page's memory, which go with the page. */
export const GIVEN_UP_IN_PAGE_ONE = "1 newer version of an item couldn't be saved as a copy. It was only in this page, so it's removed with this session.";
/** Approved wording: as above, more than one. {0} the count. */
export const GIVEN_UP_IN_PAGE_MANY = "{0} newer versions of items couldn't be saved as copies. They were only in this page, so they're removed with this session.";
/**
 * Approved wording: at an end or a removal that deletes this browser's copy, and in the question before a removal that
 * takes it, the given-up versions that go with it.
 */
export const GIVEN_UP_REMOVED_ONE = "1 newer version of an item couldn't be saved as a copy. It's removed with this browser's copy.";
/** Approved wording: as above, more than one. {0} the count. */
export const GIVEN_UP_REMOVED_MANY = "{0} newer versions of items couldn't be saved as copies. They're removed with this browser's copy.";
/** Approved wording: at an end where this browser's copy, or a held copy, keeps them: the given-up versions that stay. */
export const GIVEN_UP_STAY_ONE = "1 newer version of an item couldn't be saved as a copy. It stays in this browser.";
/** Approved wording: as above, more than one. {0} the count. */
export const GIVEN_UP_STAY_MANY = "{0} newer versions of items couldn't be saved as copies. They stay in this browser.";
/** Approved wording: the person's own sign-out's question, the given-up versions it removes, wherever they are kept. */
export const GIVEN_UP_SIGN_OUT_ONE = "1 newer version of an item couldn't be saved as a copy. Signing out removes it.";
/** Approved wording: as above, more than one. {0} the count. */
export const GIVEN_UP_SIGN_OUT_MANY = "{0} newer versions of items couldn't be saved as copies. Signing out removes them.";
/**
 * Approved wording: the question of Settings' turn-off and remove, the given-up versions this page holds, which it
 * keeps in its memory once the copy goes.
 */
export const GIVEN_UP_CARRIED_ONE = "1 newer version of an item couldn't be saved as a copy. Without the offline copy, it stays only in this page, so locking andvari, signing out, or closing or reloading the page removes it.";
/** Approved wording: as above, more than one. {0} the count. */
export const GIVEN_UP_CARRIED_MANY = "{0} newer versions of items couldn't be saved as copies. Without the offline copy, they stay only in this page, so locking andvari, signing out, or closing or reloading the page removes them.";
/**
 * Approved wording: on the first screen after a made wipe of a copy that removed given-up versions its end did not
 * say, after OWED_COPIES_REMOVED_AT_START_* where both are said. Never for a count of 0.
 */
export const GIVEN_UP_REMOVED_AT_START_ONE = "This browser's copy has now been removed, with 1 newer version of an item that couldn't be saved as a copy.";
/** Approved wording: as above, more than one. {0} the count. */
export const GIVEN_UP_REMOVED_AT_START_MANY = "This browser's copy has now been removed, with {0} newer versions of items that couldn't be saved as copies.";
/**
 * Approved wording: "Remove from this device" of a held copy that keeps given-up versions, said right after
 * HELD_REMOVE_CONFIRM. Never at the held copy's own end on its day.
 */
export const HELD_REMOVE_GIVEN_UP_ONE = "This also removes 1 newer version of an item that couldn't be saved as a copy.";
/** Approved wording: as above, more than one. {0} the count. */
export const HELD_REMOVE_GIVEN_UP_MANY = "This also removes {0} newer versions of items that couldn't be saved as copies.";

// Design §4.4: this browser's copy is never deleted over changes that were not sent without the
// person having been told how many. Said before "Sign out", "Forget this server" and turning the offline copy off or
// removing it; the act then needs a second click. Filled by unsentLine (session.ts counts them).
/** Before an act that deletes this browser's copy, when one change made here was not sent. */
export const UNSENT_LOST_ONE = "1 change made in this browser hasn't been sent to the server yet. It is lost with this browser's copy.";
/** As above, more than one. {0} the count. */
export const UNSENT_LOST_MANY = "{0} changes made in this browser haven't been sent to the server yet. They are lost with this browser's copy.";
/** As above, when this browser cannot read its copy to count them. Never said as none. */
export const UNSENT_UNKNOWN = "This browser can't tell whether changes made in it haven't been sent to the server yet. Any that haven't are lost with this browser's copy.";
/**
 * Approved wording: in place of UNSENT_LOST_ONE after this browser ended the operator account's sign-in, on the card it
 * lands on (OPERATOR_NOT_ON_WEB before it, SIGN_IN_ENDED_KEPT_OPERATOR after it), and in the Sign out question of each
 * card of the account this browser's stored card names as the operator (that card, the same card after a reload, the
 * card of its stopped copy): no browser opens that account, its copy here included, so a change made here can be
 * neither sent nor opened from here. Picked by operatorUnsentLine.
 */
export const OPERATOR_UNSENT_ONE = "1 change made in this browser wasn't sent to the server, and a browser can't open this account to send it. If you need it, make it again in the desktop app or andvari-cli.";
/** Approved wording: as above, in place of UNSENT_LOST_MANY. {0} the count. */
export const OPERATOR_UNSENT_MANY = "{0} changes made in this browser weren't sent to the server, and a browser can't open this account to send them. If you need them, make them again in the desktop app or andvari-cli.";
/** Approved wording: as above, in place of UNSENT_UNKNOWN, when this browser cannot read its copy to count them. */
export const OPERATOR_UNSENT_UNKNOWN = "This browser can't tell whether changes made in it were all sent to the server, and a browser can't open this account to send any that weren't. If you need one, make it again in the desktop app or andvari-cli.";
/** Under that line on the unlock card, where sending them needs the vault open: the way to send them first. */
export const UNSENT_SEND_FIRST_UNLOCK = "To try sending them first, unlock instead: they're sent once the vault is open and the server answers.";
/** Under that line where the server ended the session, or a sign-in is asked for: the way to send them first. */
export const UNSENT_SEND_FIRST_SIGN_IN = "To try sending them first, sign in again instead: they're sent once the server answers.";
/**
 * After the browser itself ended a sign-in (the recovery kit was not confirmed in time; the account is the
 * operator's) while its copy holds changes not sent, or it cannot tell: said after the count line, on the card the
 * person lands on. Nothing is deleted until they sign out there.
 */
export const SIGN_IN_ENDED_KEPT = "No session is open in this browser now. Its copy of your account, with anything not sent yet, stays here until you sign out of it below.";
/**
 * Approved wording: in place of SIGN_IN_ENDED_KEPT on the card after this browser ended the operator account's sign-in,
 * after its count line: it says no later send, since no browser opens that account.
 */
export const SIGN_IN_ENDED_KEPT_OPERATOR = "No session is open in this browser now. Its copy of your account stays here until you sign out of it below.";
/**
 * Approved wording: SIGN_IN_ENDED_KEPT in its place where the same line says that owed copies held only in this page are
 * removed with the session (OWED_COPIES_IN_PAGE_ONE, _MANY): only the copy kept at rest stays.
 */
export const SIGN_IN_ENDED_KEPT_COPY = "No session is open in this browser now. Its copy of your account stays here until you sign out of it below.";
/** The button beside that line in Settings, where the vault is open. */
export const UNSENT_SEND_FIRST = "Try sending them first";
/** After that button, when every change was sent: nothing is lost now, and the act needs one click again. */
export const UNSENT_ALL_SENT = "Every change was sent to the server.";
/** After that button, when not every change could be sent now; the line above says how many remain. */
export const UNSENT_SEND_FIRST_FAILED = "Not every change could be sent. The ones that weren't are still only in this browser.";
/** The "Forget this server" button once armed by unsent changes; the second click forgets. */
export const FORGET_ARMED_LABEL = "Forget and lose unsent changes";
/** Beside it, the button that leaves things as they are. */
export const FORGET_KEEP = "Keep this server";
/**
 * Approved wording: the first click of "Forget this server" where nothing is unsent but copies are kept in this
 * browser under Recently removed or Items set aside (they go with the forgetting). With unsent changes the count line
 * and FORGET_ARMED_LABEL apply as before.
 */
export const FORGET_HELD_ASK ="Forgetting this server also removes everything under Recently removed and Items set aside from this browser. The server may no longer have those, so copy out anything you still need first. Your account on the server is not affected.";
/** Approved wording: the armed button in that case, in place of FORGET_ARMED_LABEL. */
export const FORGET_HELD_ARMED_LABEL = "Forget and remove kept copies";
/** Approved wording: Settings, after this account's own offline copy was turned off and the one send try sent the one change that waited: the copy is removed. Also once in the vault's bar when a turn-off that waited ends so. */
export const OFFLINE_COPY_OFF_SENT_ONE = "1 change waiting in this browser was sent to the server, and the offline copy is removed.";
/** Approved wording: As above, more than one. {0} how many were sent. */
export const OFFLINE_COPY_OFF_SENT_MANY = "{0} changes waiting in this browser were sent to the server, and the offline copy is removed.";
/** Approved wording: Turning the copy off while the server can't be reached, with changes waiting: above the count line and the buttons. */
export const OFFLINE_COPY_OFF_WAITS = "The server can't be reached, so nothing was sent and the offline copy stays for now. It's removed once andvari, opened here again, has sent the changes waiting in it.";
/** Approved wording: The turn-off button once armed by unsent changes; the second click removes the copy. */
export const OFFLINE_COPY_OFF_ARMED_LABEL = "Turn off and lose unsent changes";
/** Approved wording: Beside it: leaves the copy on (where a turn-off waits, it no longer does). */
export const OFFLINE_COPY_OFF_KEEP = "Keep the offline copy";
/** Approved wording: The first line of the bar at the top of the opened vault, when a turn-off asked for while offline still finds unsent changes after this opening's send; then UNSENT_SEND_FIRST_FAILED, the count line and the two buttons. */
export const OFFLINE_COPY_OFF_PENDING_LEAD = "You asked to turn off this browser's offline copy while the server couldn't be reached.";
/** Approved wording: Settings, after "Remove the offline copy now" removed the copy (the held copies a server's rule kept stay for their days). Without its last sentence where nothing is held for the account (offlineCopyRemovedNowText). */
export const OFFLINE_COPY_REMOVED_NOW =
  "Offline copy removed. andvari makes it again at your next unlock, unless you turn Offline copy off. Anything under Recently removed or Items set aside stays until its 30 days end.";
/**
 * Settings' line after "Remove the offline copy now": {@link OFFLINE_COPY_REMOVED_NOW} whole where the account has held
 * copies kept in this browser ([heldKept]), and without its last sentence (the one on Recently removed and Items set
 * aside) where it has none.
 */
export function offlineCopyRemovedNowText(heldKept: boolean): string {
  if (heldKept) return OFFLINE_COPY_REMOVED_NOW;
  const last = OFFLINE_COPY_REMOVED_NOW.lastIndexOf(" Anything under Recently removed or Items set aside");
  return last < 0 ? OFFLINE_COPY_REMOVED_NOW : OFFLINE_COPY_REMOVED_NOW.slice(0, last);
}

// ---- "Forget this server" over a copy stopped after a jump of the server's counter (it
// first asks, with the way to a backup file and the count of the changes not sent). The sign-out's own question names
// signing out, so it is not said here. The count follows each question ({@link unsentLine}) where there are any.

/**
 * Approved wording: the first click of "Forget this server" on the fork card, where this browser keeps a
 * session and its copy stopped after a jump of the server's counter, and the copy can be opened here read-only. Must
 * say: this browser's copy may hold saves the server no longer has; to keep them, make a backup file first, and the way
 * to it (open the copy in this browser with the button above, then export); the file holds the items, not their
 * attached files; forgetting this server then removes the copy from this browser; nothing is sent to the server.
 */
export const FORGET_STOPPED_EXPORT_FIRST = "This browser's copy may hold changes the server doesn't have. To keep them, open the copy above and export a backup before you forget this server. The backup doesn't include attached files. Forgetting then removes the copy from this browser.";
/**
 * The first click of "Forget this server" on the fork card, where this browser keeps a session whose copy is NOT
 * stopped after a jump of the server's counter, and changes made here were not sent (or this browser can't tell). The
 * copy can be opened here read-only with the button above it. Followed by the count line. A stopped copy keeps
 * {@link FORGET_STOPPED_EXPORT_FIRST}.
 */
export const FORGET_FORK_EXPORT_FIRST = "To keep most of the changes that haven't synced, open the copy above and export a backup first. It won't include attached files. Forgetting then removes the copy from this browser.";
/**
 * Approved wording: the first click of "Forget this server" under a damaged record of the server, or a
 * kept session with no record of it, where this browser keeps a session whose copy stopped after a jump of the server's
 * counter. No copy can be opened there. Must say: this browser's copy may hold saves the server no longer has; it can't
 * be opened from this screen, so no backup file can be made from it here; forgetting this server removes the copy from
 * this browser, and what only the copy holds is lost; nothing is sent to the server.
 */
export const FORGET_STOPPED_NO_BACKUP = "This browser's copy may hold saves the server no longer has. It can't be opened from this screen, so no backup file can be made from it here. Forgetting this server removes the copy from this browser, and what only the copy holds is lost. Nothing is sent to the server.";
/**
 * Approved wording: the "Forget this server" button once armed over such a stopped copy, where no change
 * was counted as not sent (or this browser can't tell), in place of {@link FORGET_ARMED_LABEL}, which names unsent
 * changes. Must say: the second click forgets the server and removes this browser's copy.
 */
export const FORGET_STOPPED_ARMED_LABEL = "Forget and remove the copy";
/**
 * Approved wording: on the fork card where this browser keeps no session, in place of
 * {@link FORGET_DELETES_COPY}: forgetting the server there removes this browser's record of it only. Must say: Forget
 * this server removes this browser's record of the server, so that it can be connected to again; what andvari keeps in
 * this browser for accounts on it stays; the account on the server is not affected.
 */
export const FORGET_KEEPS_COPIES = "Forget this server removes this browser's record of it, so that you can connect again. What andvari keeps in this browser for accounts on this server stays. Your account on the server is not affected.";
/**
 * Approved wording: the second paragraph of {@link CARD_RECORD_DAMAGED} where this
 * browser keeps no session, in its place: forgetting the server there removes this browser's record of it only, so the
 * entry's "removes this server's data from this device, including changes that hadn't synced" is not said. Must say:
 * what the entry's second paragraph says of an older version (update it) and of Forget this server (choose it, then
 * connect again); that this removes this browser's record of the server, and what andvari keeps in this browser for
 * accounts on it stays; the account on the server is not affected.
 */
export const CARD_RECORD_DAMAGED_FORGET_NO_SESSION = "If you went back to an older version of andvari, update it. Otherwise choose Forget this server and connect again. That removes this browser's record of this server; what andvari keeps in this browser for accounts on it stays. Your account on the server is not affected.";

/**
 * The paragraphs of {@link STOPPED_COPY_REMOVE}'s question for [email], with today's count of [unsent] changes not sent
 * (null: cannot tell); where something is held for the account ([held]), the first paragraph ends with
 * {@link STOPPED_COPY_REMOVE_ASK_HELD}. For the account this browser's stored card names as the operator ([operator]):
 * {@link STOPPED_COPY_REMOVE_ASK_OPERATOR} in place of the first line, the count in that account's words, and no hint
 * to keep the copy.
 */
export function stoppedCopyRemoveAsk(email: string, unsent: number | null, held = false, operator = false): string[] {
  const ask = fill(operator ? STOPPED_COPY_REMOVE_ASK_OPERATOR : STOPPED_COPY_REMOVE_ASK, email);
  const first = held ? `${ask} ${STOPPED_COPY_REMOVE_ASK_HELD}` : ask;
  const lines = operator ? [first, operatorUnsentLine(unsent)] : [first, unsentLine(unsent), STOPPED_COPY_REMOVE_KEEP_HINT];
  return lines.filter((l): l is string => l !== undefined);
}

/** The line for [unsent] changes not sent: null = this browser cannot tell; none for 0. */
export function unsentLine(unsent: number | null): string | undefined {
  if (unsent === null) return UNSENT_UNKNOWN;
  if (unsent <= 0) return undefined;
  return unsent === 1 ? UNSENT_LOST_ONE : fill(UNSENT_LOST_MANY, String(unsent));
}

/**
 * As {@link unsentLine}, for the account this browser's stored card names as the operator (after its end, at its Sign out
 * and at Forget this server): its one, many and unknown forms, picked the same way.
 */
export function operatorUnsentLine(unsent: number | null): string | undefined {
  if (unsent === null) return OPERATOR_UNSENT_UNKNOWN;
  if (unsent <= 0) return undefined;
  return unsent === 1 ? OPERATOR_UNSENT_ONE : fill(OPERATOR_UNSENT_MANY, String(unsent));
}

/**
 * Where owed conflict copies are, and what the moment does with them: only in this page's memory, at an end of the
 * session ("inPage"); in this browser's copy, at an end or a removal that deletes it ("removed") or an end where it stays
 * ("stays"); the person's own sign-out's question, which removes them wherever they are ("signOut"); the question before
 * a removal of the copy that is not a sign-out, those the copy keeps that go with it ("remove"); the question of
 * Settings' turn-off and remove, those this page holds, which it keeps in its memory once the copy goes ("carried"); and
 * after a removal that sent them once first, those whose put left in that send and got no answer ("unsure"); and on the
 * first screen of a start whose own wipe of a copy marked to be wiped earlier removed them with it ("removedAtStart").
 */
export type OwedCopiesWhere = "inPage" | "removed" | "stays" | "signOut" | "remove" | "carried" | "unsure" | "removedAtStart";

const OWED_COPIES_LINES: Readonly<Record<OwedCopiesWhere, readonly [string, string]>> = {
  inPage: [OWED_COPIES_IN_PAGE_ONE, OWED_COPIES_IN_PAGE_MANY],
  removed: [OWED_COPIES_AT_REST_REMOVED_ONE, OWED_COPIES_AT_REST_REMOVED_MANY],
  stays: [OWED_COPIES_AT_REST_STAY_ONE, OWED_COPIES_AT_REST_STAY_MANY],
  signOut: [OWED_COPIES_SIGN_OUT_ONE, OWED_COPIES_SIGN_OUT_MANY],
  remove: [OWED_COPIES_REMOVE_ONE, OWED_COPIES_REMOVE_MANY],
  carried: [OWED_COPIES_CARRIED_ONE, OWED_COPIES_CARRIED_MANY],
  unsure: [OWED_COPIES_UNSURE_ONE, OWED_COPIES_UNSURE_MANY],
  removedAtStart: [OWED_COPIES_REMOVED_AT_START_ONE, OWED_COPIES_REMOVED_AT_START_MANY],
};

/**
 * The line for [n] owed conflict copies that are [where] (none for 0): the one place their words are chosen. [server]:
 * the server's name, which only the "unsure" line says.
 */
export function owedCopiesLine(n: number, where: OwedCopiesWhere, server = ""): string | undefined {
  if (n <= 0) return undefined;
  const [one, many] = OWED_COPIES_LINES[where];
  if (where === "unsure") return n === 1 ? fill(one, server) : fill(many, server, String(n));
  return n === 1 ? one : fill(many, String(n));
}

/**
 * Where newer versions whose conflict copies were given up are, and what the moment does with them, as for the copies
 * still waiting ({@link OwedCopiesWhere}): a removal's question and the line after it ("remove", "removed") say the same
 * words; none is ever sent, so none is "unsure".
 */
export type GivenUpWhere = "inPage" | "removed" | "remove" | "stays" | "signOut" | "carried" | "removedAtStart";

const GIVEN_UP_LINES: Readonly<Record<GivenUpWhere, readonly [string, string]>> = {
  inPage: [GIVEN_UP_IN_PAGE_ONE, GIVEN_UP_IN_PAGE_MANY],
  removed: [GIVEN_UP_REMOVED_ONE, GIVEN_UP_REMOVED_MANY],
  remove: [GIVEN_UP_REMOVED_ONE, GIVEN_UP_REMOVED_MANY],
  stays: [GIVEN_UP_STAY_ONE, GIVEN_UP_STAY_MANY],
  signOut: [GIVEN_UP_SIGN_OUT_ONE, GIVEN_UP_SIGN_OUT_MANY],
  carried: [GIVEN_UP_CARRIED_ONE, GIVEN_UP_CARRIED_MANY],
  removedAtStart: [GIVEN_UP_REMOVED_AT_START_ONE, GIVEN_UP_REMOVED_AT_START_MANY],
};

/** The line for [n] given-up versions that are [where] (none for 0): the one place their words are chosen. */
export function givenUpLine(n: number, where: GivenUpWhere): string | undefined {
  if (n <= 0) return undefined;
  const [one, many] = GIVEN_UP_LINES[where];
  return n === 1 ? one : fill(many, String(n));
}

/**
 * The lines of one note of a made wipe of a copy (the first screen after it): the [n] copies still waiting that it
 * removed, then the [g] given-up versions; none for 0.
 */
export function removedAtStartLines(n: number, g: number): string[] {
  return [owedCopiesLine(n, "removedAtStart"), givenUpLine(g, "removedAtStart")].filter((l): l is string => l !== undefined);
}

/** The line "Remove from this device" adds after its question for the [n] given-up versions the held copy keeps (none for 0). */
export function heldRemoveGivenUpLine(n: number): string | undefined {
  if (n <= 0) return undefined;
  return n === 1 ? HELD_REMOVE_GIVEN_UP_ONE : fill(HELD_REMOVE_GIVEN_UP_MANY, String(n));
}

/**
 * The owed conflict copies a removal of this browser's copy that is not a sign-out meets, as its question counts them:
 * [remove], those the copy keeps that go with it; [carried], those the open page holds and keeps in its memory (only
 * Settings' turn-off and remove, where a vault is open, has any). The given-up versions, counted apart the same way
 * ([givenUpRemove], [givenUpCarried]; absent counts none).
 */
export type OwedAtRemoval = { readonly remove: number; readonly carried: number; readonly givenUpRemove?: number; readonly givenUpCarried?: number };

/**
 * The lines of [owed] in a question before a removal, after the changes' line: those that go, then those the page keeps;
 * each given-up line right after the line of the copies still waiting of its kind.
 */
export function owedAtRemovalLines(owed: OwedAtRemoval | null | undefined): string[] {
  if (owed == null) return [];
  return [owedCopiesLine(owed.remove, "remove"), givenUpLine(owed.givenUpRemove ?? 0, "remove"), owedCopiesLine(owed.carried, "carried"), givenUpLine(owed.givenUpCarried ?? 0, "carried")].filter(
    (l): l is string => l !== undefined,
  );
}

/**
 * The lines after a removal of this browser's copy for the owed conflict copies that went with it ([gone.gone]), then
 * the given-up versions that went with it ([gone.givenUpGone]), then those whose put left in the one send before it and
 * got no answer ([gone.unsure], with the [server]'s name). Copies the open page kept in its memory are not said: its
 * later syncs send them.
 */
export function owedAfterRemovalLines(gone: { readonly gone: number; readonly unsure: number; readonly givenUpGone?: number } | null | undefined, server: string): string[] {
  if (gone == null) return [];
  return [owedCopiesLine(gone.gone, "removed"), givenUpLine(gone.givenUpGone ?? 0, "removed"), owedCopiesLine(gone.unsure, "unsure", server)].filter((l): l is string => l !== undefined);
}

/** Whether [owed] counts any owed copy or given-up version: a question is then asked before the removal, also with no change counted. */
export function owedAtRemovalCounted(owed: OwedAtRemoval | null | undefined): boolean {
  return owed != null && (owed.remove > 0 || owed.carried > 0 || (owed.givenUpRemove ?? 0) > 0 || (owed.givenUpCarried ?? 0) > 0);
}

/** Whether [a] and [b] count the same owed copies and given-up versions (none counted is the same as no count). */
export function sameOwedCount(a: OwedAtRemoval | null | undefined, b: OwedAtRemoval | null | undefined): boolean {
  return (
    (a?.remove ?? 0) === (b?.remove ?? 0) &&
    (a?.carried ?? 0) === (b?.carried ?? 0) &&
    (a?.givenUpRemove ?? 0) === (b?.givenUpRemove ?? 0) &&
    (a?.givenUpCarried ?? 0) === (b?.givenUpCarried ?? 0)
  );
}

/**
 * [ask], the paragraphs of {@link stoppedCopyRemoveAsk}, with the [owed] copies the removal takes said after the count of
 * the changes, then the [givenUp] versions it takes, before the hint that closes the question; as it was for none.
 */
export function stoppedCopyRemoveAskWithOwed(ask: readonly string[], owed: number, givenUp = 0): string[] {
  const lines = [owedCopiesLine(owed, "remove"), givenUpLine(givenUp, "remove")].filter((l): l is string => l !== undefined);
  if (lines.length === 0) return [...ask];
  const at = ask.lastIndexOf(STOPPED_COPY_REMOVE_KEEP_HINT);
  return at < 0 ? [...ask, ...lines] : [...ask.slice(0, at), ...lines, ...ask.slice(at)];
}
/** The line said once this account's own copy is removed after its one send try sent all of the [sent] changes that waited (none: no line). */
export function offlineCopyOffSentLine(sent: number): string | undefined {
  if (sent <= 0) return undefined;
  return sent === 1 ? OFFLINE_COPY_OFF_SENT_ONE : fill(OFFLINE_COPY_OFF_SENT_MANY, String(sent));
}
/**
 * The line said where a removal of this account's own copy stops because the held copies couldn't be moved aside first,
 * after [sent] changes that waited in the copy were sent to the server (Settings' switch sends them first): the count of
 * them for 1 or more, {@link COPY_NOT_REMOVED_HELD_MOVE} only where none was sent.
 */
export function copyNotRemovedHeldMoveLine(sent: number): string {
  if (sent <= 0) return COPY_NOT_REMOVED_HELD_MOVE;
  return sent === 1 ? COPY_NOT_REMOVED_HELD_MOVE_SENT_ONE : fill(COPY_NOT_REMOVED_HELD_MOVE_SENT, String(sent));
}
/**
 * The lines of the ask when turning this account's own copy off left changes not sent, or meets owed conflict copies
 * ([owed]): the vault bar's lead-in where [lead] (a turn-off asked for while the server couldn't be reached, found at a
 * later opening), then, where changes are not sent, the offline line where nothing reached the server ([unreachable]) or
 * the not-every-change line, and the count line; then the owed copies, counted apart from the changes.
 */
export function offlineCopyOffAsk(notSent: number | null, unreachable: boolean, lead: boolean, owed: OwedAtRemoval | null = null): string[] {
  const changes = notSent === 0 && owedAtRemovalCounted(owed) ? [] : [unreachable ? OFFLINE_COPY_OFF_WAITS : UNSENT_SEND_FIRST_FAILED, unsentLine(notSent)];
  return [lead ? OFFLINE_COPY_OFF_PENDING_LEAD : undefined, ...changes, ...owedAtRemovalLines(owed)].filter((l): l is string => l !== undefined);
}

/** The armed turn-off's label: {@link OFFLINE_COPY_OFF_ANYWAY_LABEL} where no change is counted and owed copies are. */
export function offlineCopyOffArmedLabel(notSent: number | null, owed: OwedAtRemoval | null = null): string {
  return notSent === 0 && owedAtRemovalCounted(owed) ? OFFLINE_COPY_OFF_ANYWAY_LABEL : OFFLINE_COPY_OFF_ARMED_LABEL;
}
export const CARD_WITHHELD = "This server is showing an older version of its identity card";
/** §13: the web cannot follow a move. {0} the new origin. */
export const CARD_MOVED_WEB = "This server says it moved to {0}";
/**
 * Approved wording (core SIGN_IN_SERVER_MOVED_UNCONFIRMED): the sign-in met the server's moved answer and no card this browser
 * verified names where the server went. It names no address and never says the password was wrong.
 */
export const SIGN_IN_SERVER_MOVED_UNCONFIRMED = "This server says it has moved to a new address, but andvari can't confirm the move yet, so it hasn't changed anything. Your master password wasn't the problem. Try again later, or ask the person who runs your server.";
export const CARD_CHANGED_UPDATE = "This server says it changed. Update andvari.";
/**
 * PLACEHOLDER: at the first screen's check, the server's newest identity card verified and says the server changed its
 * kind (and no update is needed), which this page must show the person before going on; it reaches this stop only when
 * another tab moved the record meanwhile. Must say: the server's card says it changed; nothing of this person's was sent;
 * load the page again to see the change and decide. Must not say the card could not be verified.
 */
export const CARD_KIND_CHANGED_RELOAD = "This server's identity card says the server changed. Nothing of yours was sent. Load this page again to see the change before you go on.";
export const AS_THE_SERVER_NAMES_ITSELF = "(as the server names itself)";
/** The label beside the operator key's short form on the Trust Gate (§4.4 names the value, not its label). */
export const GATE_OPERATOR_KEY = "Operator key";
/** The gate's confirm and cancel buttons (§12.3 gives none for the typed-address wording). */
export const GATE_CONTINUE = "Connect";
export const GATE_CANCEL = "Cancel";
/** The served card chain failed to verify, or does not belong to this address. */
export const CARD_REFUSED = "andvari couldn't verify this server's identity card, so it didn't connect. Nothing of yours was sent.";
/**
 * PLACEHOLDER: the password rule refused an act of a signed-in person because this
 * browser must confirm the server first (the Trust Gate). No identity card failed: CARD_REFUSED is not true here.
 */
export const CONFIRM_SERVER_REFUSED = "This browser needs you to confirm this server first, so nothing was sent. Sign in again to see it.";
/** PLACEHOLDER: the same, when this browser has stopped using the server (the rule refuses entry). */
export const SERVER_STOPPED_REFUSED = "andvari has stopped using this server in this browser, so nothing was sent.";

/**
 * PLACEHOLDER: the password rule refused a recovery with the kit because this browser must
 * confirm the server first (the Trust Gate). The person forgot their master password, so "sign in again" is not open to
 * them. Must say: nothing was sent (the old kit and password still stand); load this page again, confirm the server
 * there, and start the recovery with the kit again.
 */
export const KIT_RECOVERY_CONFIRM_SERVER_REFUSED =
  "This browser needs you to confirm this server first, so nothing was sent and your recovery kit still works. Load this page again, confirm the server, then start the recovery again.";

/**
 * PLACEHOLDER: the password rule refused a sign-up (its emailed code, or the registration) because this browser must
 * confirm the server first (the Trust Gate). The person has no account yet, so "sign in again" is not open to them.
 * Must say: nothing was sent (no account was made); load this page again, confirm the server there, and sign up again.
 * Must not say an identity card failed.
 */
export const SIGNUP_CONFIRM_SERVER_REFUSED = "This browser needs you to confirm this server first, so nothing was sent and no account was made. Load this page again, confirm the server, then sign up again.";

/** The line for an act the password rule refused, by the rule's decision: never the card's refusal, which did not happen. */
export function passwordRuleText(decision: "trust_gate" | "refuse_entry"): string {
  return decision === "trust_gate" ? CONFIRM_SERVER_REFUSED : SERVER_STOPPED_REFUSED;
}

// §7.2, §7.6, §11.4: sign-up.
export const AGE_13_OR_OLDER = "I am 13 or older";
export const MAIL_UNAVAILABLE = "We can't send email right now. Try again in a while.";
export const EMAIL_CHECK_SPAM = "If no email arrives in a few minutes, check spam or try again.";
/**
 * Draft text; final wording to come: the line above the emailed-code field. {0} the address. Not true as it stands for an
 * address that already has an account: the server answers alike and mails that address a different email, on purpose.
 * A replacement is being drafted; do not ship this one.
 */
export const CODE_SENT = "If {0} can be used for a new account, a 6-digit code is on its way there. If you already have an account with it, you'll get an email that says so instead.";
/**
 * PLACEHOLDER: shown in CODE_SENT's place: the server mails the "you already have an account" email at most once a day per
 * address (and answers alike every time), so a second start that day for such an address sends nothing. {0} the address.
 */
export const CODE_SENT_DAILY = "If {0} can be used for a new account, a 6-digit code is on its way there. If you already have an account with it, you'll get an email that says so instead (at most one such email a day).";
/** The proof-of-work progress line. */
export const POW_PROGRESS = "Getting ready to send your code…";

// §7.7: recovery at sign-up (the only choice the web offers there; operator recovery is turned on in Settings).
export const RECOVERY_KIT_ONLY = "You'll save a recovery kit now. If you lose both your master password and your recovery kit, nobody can get your vault back.";
export const RECOVERY_ONLY_ME_DETAIL = "You'll save a recovery kit now. If you lose both your master password and your recovery kit, nobody can get your vault back, not even the people who run this server.";
export const RECOVERY_ONLY_ME_DETAIL_HAS_KIT = "Your recovery kit is your way back if you forget your master password. If you lose both, nobody can get your vault back, not even the people who run this server.";

// §10: the kit.
export const KIT_TITLE = "andvari recovery kit";
export const KIT_KEEP_PRIVATE = "Keep this private. Anyone with this kit and your email address can reset your master password and open your vault.";
export const KIT_ACCOUNT_ID = "Your account ID: {0}";
export const KIT_HOW_TO_RECOVER = "To recover: open andvari → Sign in → Forgot your master password? → Scan your recovery kit";
export const KIT_TYPE_GROUPS = "Type groups {0}, {1} and {2}";
export const KIT_RECOVER = "Recover {0} on {1} ({2})";
/** What the recovery screen says this does (§10 asks for it, gives no words). */
export const KIT_RECOVER_SETS_PASSWORD = "This sets a new master password for that account, signs it out on its other devices and turns off two-step sign-in. You'll save a new recovery kit afterwards.";
/** The field for a typed or pasted kit on the web (the web has no scanner). */
export const KIT_PASTE_LABEL = "Your kit's text";
/** The three tries are used up: a new kit was made, and this line is shown with it at its reveal step. */
export const KIT_SHOWN_AGAIN = "Those groups didn't match three times, so andvari made a new kit. The earlier one no longer works: destroy any copy of it, and save this one.";
/** Above the groups when a Settings-made kit's check comes back after an unlock. */
export const KIT_CHECK_RESUMED = "Finish checking your new recovery kit.";
/** Above the password form after three wrong entries at a check brought back after an unlock (no password is kept). */
export const KIT_THREE_WRONG_ENTER_PASSWORD = "Those groups didn't match three times. Enter your master password to make a new kit: it replaces the one you just saw.";
/** Beside the tries line on the kit's check after groups that did not match. */
export const KIT_WRONG_ENTRY = "Those groups don't match. Check them against the copy you saved, then try again.";
/** Beside the spinner while a new kit is made after three wrong entries. */
export const KIT_MAKING_NEW = "Making your new kit…";
/** Before the reason when the new kit after three wrong entries could not be made (a retry is offered). */
export const KIT_NEW_NOT_MADE = "No new kit was made.";
/** Beside the spinner while a check held across a lock is opened again after the unlock. */
export const KIT_CHECK_OPENING = "Getting your kit check back…";
/**
 * The Settings kit card before a new kit is made: a lock before the new kit's check is finished leads back to that check on
 * an unlock within 24 hours, unless the page was closed or reloaded in between.
 */
export const KIT_NEW_VOIDS_OLD = "If andvari locks before you've finished checking the new kit, unlocking within 24 hours brings you back to the check, as long as this page wasn't closed or reloaded in between.";
/**
 * What stays after three wrong entries at the check of a kit the server holds without a session: each goes with the card's
 * idle-limit line of the same flow and outcome (KIT_RECOVERY_STORED_KIT_GONE and the others below), and keeps its caution.
 */
export const KIT_THREE_WRONG_RECOVERY_STORED = "Those groups didn't match three times, so the new recovery kit was taken off the screen. Your new master password is set and your old kit no longer works. When the person who runs this server has told you what happened, sign in with your new master password: andvari then asks you to make a new kit.";
export const KIT_THREE_WRONG_RECOVERY_UNKNOWN = "Those groups didn't match three times, so the new recovery kit was taken off the screen. Sign in with the new master password first: if that works, andvari asks you to make a new kit. If it's refused, nothing was changed: your old master password and your old recovery kit work as before.";
export const KIT_THREE_WRONG_SIGNUP_STORED = "Those groups didn't match three times, so the recovery kit was taken off the screen. Your account exists with this email and master password. When the person who runs this server has told you what happened, sign in: andvari then asks you to make a new kit.";
export const KIT_THREE_WRONG_SIGNUP_UNKNOWN = "Those groups didn't match three times, so the recovery kit was taken off the screen. Try to sign in with this email and master password: if the account exists, andvari asks you to make a new kit. If there's no such account, nothing was made.";
/** A kit made for another server or another identity card than this one. */
export const KIT_WRONG_SERVER = "This kit was made for a different server.";
/** The kit was replaced (409 recovery_piece_stale). */
export const KIT_REPLACED = "A newer recovery kit was made on another of your devices, so the one shown here doesn't work. Make a new one here, and throw away any copy of the old one.";

// §8.7, spec 03 §16.8: an account that allows only linked devices.
/** `403 link_required` on the web, which cannot be linked (§13). The approved wording
 *  (copy key `LINK_REQUIRED_CANNOT_LINK`): a title, and a body whose {0} is the account's email. */
export const LINK_REQUIRED_WEB_TITLE = "This account only allows linked devices";
export const LINK_REQUIRED_WEB =
  "{0} has “New devices must be linked” turned on, and andvari in a browser can't be linked. Your master password was right. To sign in here, open andvari on one of your devices → Settings → Your devices, and turn that setting off. You can turn it on again once this browser has signed in.";
/** The web never signs in as the operator account (§9.1, §13). */
export const OPERATOR_NOT_ON_WEB = "This is the server's operator account. It can only be used in the andvari desktop app or in andvari-cli, not in a browser.";
/**
 * An operator's kit recovery refused after its commit (a pin behind a handover): the password was reset
 * and the kit replaced without being shown here, so the operator signs in natively and makes a new kit there.
 */
export const OPERATOR_KIT_RESET_NOT_ON_WEB =
  "Your master password was changed. The operator account can't be used in a browser, so your new recovery kit wasn't shown here. Sign in with the new master password in the andvari desktop app or andvari-cli, and make a new recovery kit there straight away.";
/**
 * PLACEHOLDER: a kit recovery the server STORED (it answered the commit with success) and whose answer this browser then
 * refused (another account's id, keys other than the ones sent, keys that do not open as this account, or an answer it
 * could not read). Shown above the new kit, which is shown before anything is wiped, and again once the kit was saved.
 * The old kit no longer works; the new password and the new kit do.
 */
export const KIT_RECOVERY_STORED_UNCHECKED =
  "The server stored your recovery, then gave an answer this browser couldn't check, so andvari didn't open your vault here. Your new master password is set and your old recovery kit no longer works: keep this new kit. Don't enter your master password on this page again until the person who runs this server tells you what happened.";
/** PLACEHOLDER: the same, at a registration the server stored: the account exists, with the kit shown before anything is wiped. */
export const SIGNUP_STORED_UNCHECKED =
  "The server created your account, then gave an answer this browser couldn't check, so andvari didn't open it here. Your account exists with this email and master password: keep this recovery kit with them. Don't enter your master password on this page again until the person who runs this server tells you what happened.";
/**
 * PLACEHOLDER: a kit recovery's commit that got NO answer: whether the server stored it cannot be told. Shown above the new
 * kit (which works only if it was stored) and alone once the kit was saved. Must say: no answer came; keep both kits (this
 * new one and the old one); try the new master password first; if it is refused, nothing was changed and the old kit and
 * the old master password are as before.
 */
export const KIT_RECOVERY_UNKNOWN =
  "The server didn't answer, so andvari can't tell whether your new master password was set. Keep both recovery kits: this new one and your old one. Sign in with the new master password first: if that works, the new kit is the one that works, and andvari asks you to make another. If it's refused, nothing was changed: your old master password and your old recovery kit work as before.";
/** PLACEHOLDER: the same, when the answer was an error (a 5xx, from the server or something in front of it). Same content otherwise. */
export const KIT_RECOVERY_UNKNOWN_SERVER_ERROR =
  "The server answered with an error, so andvari can't tell whether your new master password was set. Keep both recovery kits: this new one and your old one. Sign in with the new master password first: if that works, the new kit is the one that works, and andvari asks you to make another. If it's refused, nothing was changed: your old master password and your old recovery kit work as before.";
/**
 * PLACEHOLDER: the same, when an answer came that this browser could not take as the server's (a page from something between
 * the browser and the server, a redirect, or an answer it set aside because its record of the server changed). Same content otherwise.
 */
export const KIT_RECOVERY_UNKNOWN_UNREADABLE =
  "An answer came back, but this browser couldn't take it as the server's, so andvari can't tell whether your new master password was set. Keep both recovery kits: this new one and your old one. Sign in with the new master password first: if that works, the new kit is the one that works, and andvari asks you to make another. If it's refused, nothing was changed: your old master password and your old recovery kit work as before.";
/**
 * PLACEHOLDER: a registration that got NO answer: whether the account was made cannot be told. Shown above the account's kit
 * and alone once it was saved. Must say: no answer came; keep this kit; try to sign in with this email and master password,
 * and if there is no such account, nothing was made.
 */
export const SIGNUP_UNKNOWN =
  "The server didn't answer, so andvari can't tell whether your account was created. Keep this recovery kit with your email and master password, and sign in with them: if there's no such account, nothing was made, and you can start again with a new code.";
/** PLACEHOLDER: the same, when the answer was an error (a 5xx, from the server or something in front of it). */
export const SIGNUP_UNKNOWN_SERVER_ERROR =
  "The server answered with an error, so andvari can't tell whether your account was created. Keep this recovery kit with your email and master password, and sign in with them: if there's no such account, nothing was made, and you can start again with a new code.";
/** PLACEHOLDER: the same, when an answer came that this browser could not take as the server's. */
export const SIGNUP_UNKNOWN_UNREADABLE =
  "An answer came back, but this browser couldn't take it as the server's, so andvari can't tell whether your account was created. Keep this recovery kit with your email and master password, and sign in with them: if there's no such account, nothing was made, and you can start again with a new code.";
/**
 * PLACEHOLDER: a kit recovery whose commit this browser stopped before sending it (its record of this server was forgotten
 * or found forked meanwhile, in this tab or another). Must say: nothing was sent and nothing changed; the old master
 * password and the old recovery kit work as before; and the way on: load the page again (this browser has set the server
 * aside, so trying again in the same form would send nothing again).
 */
export const KIT_RECOVERY_NOT_SENT =
  "This browser stopped before sending your new master password, because its record of this server changed meanwhile (in this tab or another). Nothing was sent and nothing changed: your old master password and your old recovery kit work as before. To go on, load this page again: trying again here would send nothing.";
/** PLACEHOLDER: the same, at a registration: nothing was sent, so no account was made; load the page again to go on. */
export const SIGNUP_NOT_SENT =
  "This browser stopped before sending your registration, because its record of this server changed meanwhile (in this tab or another). Nothing was sent, so no account was made. To go on, load this page again: trying again here would send nothing.";
/**
 * PLACEHOLDER: the idle limit's warning on a screen that shows a recovery kit (as the vault's lock warns before it acts):
 * the kit leaves the screen soon unless the person does something on the page. Must name only what resets the limit
 * (useAutoLock counts a click, a tap or a key: moving the pointer does not).
 */
export const KIT_IDLE_WARNING = "This recovery kit leaves the screen in 30 seconds unless you click, tap, or press a key.";
/** The kit's "Try again" view, 30 seconds before its idle limit takes it away and brings back the form. */
export const KIT_RETRY_IDLE_WARNING = "This screen closes in 30 seconds unless you click, tap, or press a key. Then you'll need to sign in again.";
/**
 * PLACEHOLDER: what stays after the idle limit took the new kit off the screen, after a kit recovery the server stored and
 * whose answer this browser refused. Must say: the kit was taken off the screen; the new master password is set; the
 * next sign-in with it offers a new kit (after the server's operator has said what happened).
 */
export const KIT_RECOVERY_STORED_KIT_GONE =
  "The new recovery kit was taken off the screen after 5 minutes without activity, so it was not saved. Your new master password is set and your old kit no longer works. When the person who runs this server has told you what happened, sign in with your new master password: andvari then asks you to make a new kit.";
/** PLACEHOLDER: the same after a kit recovery whose outcome cannot be told: try the new password; its sign-in offers a new kit. */
export const KIT_RECOVERY_UNKNOWN_KIT_GONE =
  "The new recovery kit was taken off the screen after 5 minutes without activity, so it was not saved. Sign in with the new master password first: if that works, andvari asks you to make a new kit. If it's refused, nothing was changed: your old master password and your old recovery kit work as before.";
/** PLACEHOLDER: the same after a registration the server stored: the account exists; its next sign-in offers a new kit. */
export const SIGNUP_STORED_KIT_GONE =
  "The recovery kit was taken off the screen after 5 minutes without activity, so it was not saved. Your account exists with this email and master password. When the person who runs this server has told you what happened, sign in: andvari then asks you to make a new kit.";
/** PLACEHOLDER: the same after a registration whose outcome cannot be told: a sign-in says whether the account exists. */
export const SIGNUP_UNKNOWN_KIT_GONE =
  "The recovery kit was taken off the screen after 5 minutes without activity, so it was not saved. Try to sign in with this email and master password: if the account exists, andvari asks you to make a new kit. If there's no such account, nothing was made.";

/**
 * PLACEHOLDER: said once, after a server's policy that forbids the offline copy made this browser
 * remove its copy, when every change that waited in it was sent first. {0}: the server's name. Must say: the copy was
 * removed because this server asks for it; nothing was lost.
 */
export const POLICY_WIPE_NOTHING_LOST =
  "This browser removed its offline copy of your vault, because {0} asks browsers not to keep one. Every change waiting in it was sent first: nothing was lost.";
/**
 * PLACEHOLDER: the same, when one change could not be sent before the copy was removed. {0}: the server's name. Must not
 * say that a send was tried: with no session there was nothing to try with.
 */
export const POLICY_WIPE_UNSENT_ONE =
  "This browser removed its offline copy of your vault, because {0} asks browsers not to keep one. 1 change waiting in it could not be sent first, and it is lost.";
/** PLACEHOLDER: the same, for several. {0}: the server's name; {1}: how many changes could not be sent. */
export const POLICY_WIPE_UNSENT_MANY =
  "This browser removed its offline copy of your vault, because {0} asks browsers not to keep one. {1} changes waiting in it could not be sent first, and they are lost.";
/** PLACEHOLDER: the same, when this browser could not read how many changes waited. {0}: the server's name. */
export const POLICY_WIPE_UNSENT_UNKNOWN =
  "This browser removed its offline copy of your vault, because {0} asks browsers not to keep one. It could not read the copy first, so it cannot tell whether changes made here were lost.";
/**
 * PLACEHOLDER: the notice's opening when no change was lost and some may or may not have arrived
 * (followed by the sentence below). {0}: the server's name. Must say: the copy was removed because this server asks for
 * it; the browser tried once to send what waited in it first. Must not say that nothing was lost.
 */
export const POLICY_WIPE_TRIED =
  "This browser removed its offline copy of your vault, because {0} asks browsers not to keep one. It tried once to send the changes waiting in it first.";
/**
 * Approved wording: a sentence of its own after the notice, for one change whose request went out in the one send and
 * whose answer did not come in time. {0}: the server's name.
 */
export const POLICY_WIPE_UNSURE_ONE =
  "1 change was sent, but no answer came in time: it may or may not have reached {0}. Look for it in your vault.";
/** Approved wording: the same, for several. {0}: the server's name; {1}: how many. */
export const POLICY_WIPE_UNSURE_MANY =
  "{1} changes were sent, but no answer came in time: they may or may not have reached {0}. Look for them in your vault.";
/** Approved wording: in place of POLICY_WIPE_NOTHING_LOST when the removal kept held copies. {0}: the server's name. */
export const POLICY_WIPE_ALL_SENT =
  "This browser removed its offline copy of your vault, because {0} asks browsers not to keep one. Every change waiting in it was sent first.";
/** Approved wording: in place of POLICY_WIPE_ALL_SENT when changes stay parked with the held copies kept (nothing lost, nothing unsure); the held lines follow. {0}: the server's name. */
export const POLICY_WIPE_SENT_FOR_YOUR_VAULTS =
  "This browser removed its offline copy of your vault, because {0} asks browsers not to keep one. The changes waiting for vaults you still have were sent first.";
/** Approved wording: after the notice's other lines, when the removal kept 1 held copy (a removed vault's copy or a vault's items set aside). */
export const POLICY_WIPE_HELD_KEPT_ONE =
  "This browser still keeps 1 copy from Recently removed or Items set aside, sealed, for the rest of its 30 days. It opens again only when you unlock while andvari can reach the server.";
/** Approved wording: the same, for several. {0}: how many held copies were kept. */
export const POLICY_WIPE_HELD_KEPT =
  "This browser still keeps {0} copies from Recently removed and Items set aside, sealed, for the rest of their 30 days. They open again only when you unlock while andvari can reach the server.";
/** Approved wording: after the held line, when 1 change parked with the held copies stays with them, unsent. */
export const POLICY_WIPE_HELD_UNSENT_ONE =
  "1 change that hadn't synced stays with what's kept, unsent.";
/** Approved wording: the same, for several. {0}: how many. No line when there is none. */
export const POLICY_WIPE_HELD_UNSENT_MANY =
  "{0} changes that hadn't synced stay with what's kept, unsent.";
/**
 * Approved wording: for the account this browser's stored card names as the operator, in place of
 * POLICY_WIPE_NOTHING_LOST, POLICY_WIPE_ALL_SENT and POLICY_WIPE_SENT_FOR_YOUR_VAULTS when no change waited: their first
 * sentence alone, since no browser sends that account's changes. {0}: the server's name.
 */
export const POLICY_WIPE_REMOVED_OPERATOR =
  "This browser removed its offline copy of your vault, because {0} asks browsers not to keep one.";
/**
 * Approved wording: for that account, in place of POLICY_WIPE_HELD_KEPT_ONE: its first sentence alone, since no browser
 * unlocks that account.
 */
export const POLICY_WIPE_HELD_KEPT_ONE_OPERATOR =
  "This browser still keeps 1 copy from Recently removed or Items set aside, sealed, for the rest of its 30 days.";
/** Approved wording: the same, in place of POLICY_WIPE_HELD_KEPT. {0}: how many held copies were kept. */
export const POLICY_WIPE_HELD_KEPT_OPERATOR =
  "This browser still keeps {0} copies from Recently removed and Items set aside, sealed, for the rest of their 30 days.";

/**
 * The notice for a copy a server's policy removed (vault/policywipe.ts): the lost changes and those that may or may not
 * have arrived, each number with a sentence of its own. "Cannot tell" when the copy could not be read. Then the owed
 * conflict copies the copy kept that went with it ([owed]), counted apart from the changes: never "nothing was lost"
 * while one went. [owedUnsure]: those whose put left in the one send and got no answer, said as such. [givenUp]: the
 * newer versions whose conflict copies were given up that went with the copy, counted apart again, right after the
 * owed copies that went. [operator]: the notice counts a copy of the account this browser's stored card names as the
 * operator, which no browser opens or sends from: no line says that a change was sent first, or that a held copy opens
 * again at an unlock.
 */
export function policyWipeText(
  n: { server: string; unsent: number | null; unsure: number; held?: number; parked?: number; owed?: number; owedUnsure?: number; givenUp?: number },
  operator = false,
): string {
  const owedLines = [owedCopiesLine(n.owed ?? 0, "removed"), givenUpLine(n.givenUp ?? 0, "removed"), owedCopiesLine(n.owedUnsure ?? 0, "unsure", n.server)].filter((l): l is string => l !== undefined);
  if (owedLines.length > 0) {
    // The changes' notice as it would be, with "every change was sent first" in place of "nothing was lost".
    const changes = policyWipeText({ server: n.server, unsent: n.unsent, unsure: n.unsure, held: n.held, parked: n.parked }, operator);
    const said = changes === fill(POLICY_WIPE_NOTHING_LOST, n.server) ? fill(POLICY_WIPE_ALL_SENT, n.server) : changes;
    return [said, ...owedLines].join(" ");
  }
  const held = n.held ?? 0;
  const parked = n.parked ?? 0;
  // The held copies kept through the removal, and the changes parked with them, each said after the family's line;
  // never "nothing was lost" while any held copy is kept, and never "every change was sent" while changes stay parked
  // with them (they were never tried).
  const keptOne = operator ? POLICY_WIPE_HELD_KEPT_ONE_OPERATOR : POLICY_WIPE_HELD_KEPT_ONE;
  const keptMany = operator ? POLICY_WIPE_HELD_KEPT_OPERATOR : POLICY_WIPE_HELD_KEPT;
  const kept = [
    held === 0 ? null : held === 1 ? keptOne : fill(keptMany, String(held)),
    parked === 0 ? null : parked === 1 ? POLICY_WIPE_HELD_UNSENT_ONE : fill(POLICY_WIPE_HELD_UNSENT_MANY, String(parked)),
  ].filter((s): s is string => s !== null);
  const withKept = (text: string): string => [text, ...kept].join(" ");
  if (n.unsent === null) return withKept(fill(POLICY_WIPE_UNSENT_UNKNOWN, n.server));
  const unsure = n.unsure === 0 ? null : n.unsure === 1 ? fill(POLICY_WIPE_UNSURE_ONE, n.server) : fill(POLICY_WIPE_UNSURE_MANY, n.server, String(n.unsure));
  const noneWaited = operator ? POLICY_WIPE_REMOVED_OPERATOR : held === 0 ? POLICY_WIPE_NOTHING_LOST : parked === 0 ? POLICY_WIPE_ALL_SENT : POLICY_WIPE_SENT_FOR_YOUR_VAULTS;
  const lead =
    n.unsent === 0
      ? unsure === null
        ? fill(noneWaited, n.server)
        : fill(POLICY_WIPE_TRIED, n.server)
      : n.unsent === 1
        ? fill(POLICY_WIPE_UNSENT_ONE, n.server)
        : fill(POLICY_WIPE_UNSENT_MANY, n.server, String(n.unsent));
  return withKept(unsure === null ? lead : `${lead} ${unsure}`);
}

/**
 * PLACEHOLDER: a change refused because the server's policy is removing this browser's offline
 * copy at that moment. Must say: the change was not made, because this server asks browsers not to keep an offline copy
 * and this browser is removing it now; make the change again in a moment.
 */
export const SAVE_COPY_BEING_REMOVED =
  "This change wasn't made: this server asks browsers not to keep an offline copy, and this browser is removing its copy now. Make the change again in a moment.";

/**
 * PLACEHOLDER: a change refused because the server's policy is removing this browser's offline
 * copy and the removal is held up: another tab of andvari in this browser keeps the copy open. Must say: the change was
 * not made; this browser can't finish removing its offline copy while andvari is open in another tab; close andvari's
 * other tabs in this browser, then make the change again.
 */
export const SAVE_COPY_REMOVAL_BLOCKED =
  "This change wasn't made: this browser can't finish removing its offline copy while andvari is open in another tab. Close andvari's other tabs in this browser, then make the change again.";

/**
 * A change refused while the server's policy would remove this browser's offline copy, but the removal's one try waits
 * for the server's card to verify: nothing is sent or wiped until then, however long, and the copy stays closed for
 * changes. Once the card verifies and the rules still forbid the copy, what waits is sent, the copy goes and the notice
 * says what became of it.
 */
export const SAVE_COPY_REMOVAL_HELD =
  "This change wasn't made. Your server doesn't allow a copy in this browser, but andvari couldn't verify the server, so the copy stays here, read-only. Once the server checks out, and if its rules still say so, andvari sends what's waiting, removes the copy and tells you what happened.";
/** Approved wording: a change refused while a server's rule would remove the copy and the removal is held, because the server's answer about the vaults it no longer serves could not be read (nothing sent or removed; the next read of the rules tries again). In place of SAVE_COPY_BEING_REMOVED in that case only. */
export const SAVE_COPY_REMOVAL_WAITS =
  "This change wasn't made: this server asks browsers not to keep an offline copy, and this browser is waiting to hear from the server before it removes its copy. Make the change again later.";
/**
 * Approved wording: a change refused while this browser's offline copy is sealed, because its removal could not first
 * move what is under Recently removed and Items set aside out of it; the removal is made at the next start in this
 * browser (vault/copyseal.ts). Nothing of the change was kept or sent. In place of the lines above in that case.
 */
export const SAVE_COPY_SEALED_REMOVING =
  "This change wasn't saved, here or on the server: this browser is still removing its offline copy. Nothing you already had is lost. Reload andvari to finish that, then make the change again.";

/**
 * PLACEHOLDER: an answer whose size grows with the vault or a file (a sync, a file's upload or
 * download, an import) was ended because nothing came from the server for 30 seconds. Must say: the server stopped
 * answering in the middle; what it was doing may or may not have been done; try again (it is not the person's password).
 */
export const ANSWER_STALLED =
  "The server stopped answering, so andvari can't tell whether this was done. Try again in a moment.";
/**
 * PLACEHOLDER: an answer that is small by its nature took longer than its limit of one minute.
 * Must say: this took too long, so andvari stopped waiting; it may or may not have been done; try again.
 */
export const ANSWER_TOO_LONG =
  "This took too long: the server had not answered after a minute, so andvari stopped waiting. It may or may not have been done. Try again in a moment.";

// ---- The recovery choice on a private (family) instance: design §7.7's exact copy, normative ----

export const RECOVERY_QUESTION = "How should this account be recovered if you forget your master password?";
export const RECOVERY_ONLY_ME = "Only me";
export const RECOVERY_FAMILY_OPTION = "Me, or the person who runs {instance name}";
export const RECOVERY_FAMILY_OPTION_DETAIL = "They can restore your account if you forget your master password.";
export const RECOVERY_FAMILY_CONFIRM_TITLE = "Let the person who runs {instance name} ({origin}) restore your account?";
export const RECOVERY_FAMILY_CONFIRM_BODY =
  "With this on, they keep a key that can restore your account. Restoring it means they could open your vault, every password, note and card in it, and act as you. Anyone who gets into your email can ask them to reset your account; a request waits 7 days, and your signed-in devices can cancel it. Choose this only if you trust the person who runs this server with your passwords. You will still get your own recovery kit.";
export const RECOVERY_FAMILY_UNDERSTAND = "I understand that the person who runs this server could open my vault and act as me.";
/** §4.5's unsigned-change warning (T2-R-f). `{name}` and `{origin}` are the pinned card's, as plain text. */
export const RECOVERY_UNSIGNED_TITLE = "The recovery key for {name} ({origin}) changed without the old key's signature.";
export const RECOVERY_UNSIGNED_BODY =
  "This can happen when the operator moves the server to a new form of its recovery key, or has lost the old key. It can also mean someone has taken over this server's identity. Keep operator recovery only if the operator has told you why it changed.";
export const RECOVERY_KEEP_NEW_KEY = "Keep it with the new key";

/** The operator-recovery choice at sign-up was refused before anything was sent (stale offer, box not ticked). */
export const RECOVERY_CHOICE_REFUSED = "andvari couldn't use your recovery choice, so nothing was sent. Check your choice and try again.";

// ---- The account's own devices (design §8.6) ----

/** The devices card's heading. */
export const DEVICES_TITLE = "Your devices";
export const DEVICES_CURRENT = "This browser";
export const DEVICES_REVOKE = "Sign this device out";
/** PLACEHOLDER: {0} is the device's name as plain text (filled with the common `fill`). */
export const DEVICES_REVOKE_CONFIRM = "Enter your master password to sign out “{0}”. It stops syncing and needs to sign in again as a new device. If it keeps a copy, changes it hasn't sent stay on it until then.";
export const DEVICES_REVOKED = "The device was signed out.";
/** PLACEHOLDER: the mark on a device that was removed (no longer live); it stays listed. */
export const DEVICES_REMOVED_TAG = "Removed";
/** PLACEHOLDER: §4.4 "The cost is stated on the Devices screen": a revoke stops syncing and wipes nothing. */
export const DEVICES_REVOKE_KEEPS_COPY = "Removing a device stops it syncing. It doesn't erase it: any copy of your vault on it stays encrypted under your master password.";
/** PLACEHOLDER: how each device joined (§8.6 `how`), in place of the raw wire value. */
export const DEVICES_HOW: Record<string, string> = {
  registered: "Created the account",
  password: "Signed in with the master password",
  linked: "Linked from another device",
  recovered: "Signed in by a recovery",
};
/** PLACEHOLDER: a `how` this version does not know. */
export const DEVICES_HOW_OTHER = "Joined another way";
/** PLACEHOLDER: the platform of each device (§8.6 `platform`), in place of the raw wire value. */
export const DEVICES_PLATFORM: Record<string, string> = {
  web: "Browser",
  android: "Android",
  ios: "iPhone or iPad",
  windows: "Windows",
  macos: "Mac",
  linux: "Linux",
  cli: "Command line",
  extension: "Browser extension",
};
/** A platform this version does not know. */
export const DEVICES_PLATFORM_OTHER = "Another kind of device";
/** {0} the date and time the device was last seen. */
export const DEVICES_LAST_SEEN = "Last seen {0}";
export const DEVICES_WRONG_PASSWORD = "That master password isn't right. Nothing was changed.";
/** No clear answer to the revoke. */
export const DEVICES_UNKNOWN = "andvari couldn't tell whether the device was signed out. Check the list again in a moment.";
export const DEVICES_UNAVAILABLE = "Your devices couldn't be loaded or changed right now.";
/** PLACEHOLDER: after a revoke the server confirmed, the list could not be loaded again (the device WAS signed out). */
export const DEVICES_RELOAD_FAILED = "The list couldn't be loaded again just now.";

// ---- Shared vaults and contacts on this browser (design §3.6, §6.9, §8.5) ----

/** §8.5, the design's words: the one-tap list of a device that signed in with only the password, shown once. */
export const ONE_TAP_TITLE = "People you've connected with";
/**
 * §8.5, the design's words, without its braced clause ", or the operator, because you chose operator recovery", which
 * belongs only to an account whose recovery record says `operator`: the one-tap list does not read the recovery record
 * on the web yet, so that clause is still to be wired.
 */
export const ONE_TAP_BODY =
  "You signed in without linking from another device, so andvari can't check this list yet. It may be missing people, or show someone you removed or don't know. Untick anyone you don't recognize.";
export const ONE_TAP_CONFIRM = "Use these on this device";
export const ONE_TAP_LATER = "Later";
/** PLACEHOLDER: a contact made on another device, waiting for one tap here. `{name}` is plain text. §6.9 words it
 *  "New person from your *iPhone*: *label* — Use on this device?", which needs the device that made the contact: the
 *  web does not resolve `madeOn` to a device name yet, so this line is still open. */
export const CONTACT_PROMPT = "{name} was added as a contact on another of your devices. Is this someone you know?";
/** PERSON_FROM_OTHER_DEVICE_HINT's first button. */
export const CONTACT_PROMPT_YES = "Use on this device";
/** §3.6, the design's words: the acceptance prompt of a shared vault. `{name}` and `{vault}` are plain text. */
export const SHARE_ASK = "{name} wants to share “{vault}” with you.";
/**
 * Approved wording: under {@link SHARE_ASK} when this account's record of the sender says the comparison codes were not
 * compared. It names nobody: the label may be the one whoever answered the link chose.
 */
export const SHARE_ASK_UNCOMPARED = "You haven't compared codes with this person. Anyone who saw the link first could be on the other end. Compare codes before you accept.";
/**
 * Approved wording: under the acceptance prompt of a vault the person was removed from and added to again, when changes they
 * made before the removal wait on this browser (kept with the vault's sealed copy). Must say how many, and that accepting
 * sends them to the vault. `{0}`: the number; `{1}`: the vault's name, plain text.
 */
export const SHARE_ASK_WAITING = "{0} changes you made in “{1}” before you were removed are waiting in this browser. If you accept, they're sent to the vault.";
/** Approved wording: {@link SHARE_ASK_WAITING} for one change. `{0}`: the vault's name, plain text. */
export const SHARE_ASK_WAITING_ONE = "1 change you made in “{0}” before you were removed is waiting in this browser. If you accept, it's sent to the vault.";
export const SHARE_ACCEPT = "Accept";
export const SHARE_DECLINE = "Decline";
/** An answer the account state could not record: nothing changed. */
export const SHARE_NOT_RECORDED = "Your answer wasn't saved. Try again.";
/**
 * PLACEHOLDER: an answer to an incoming share whose write to the account state got no answer, an answer cut off, a 5xx
 * or an answer that is not the server's: it may be saved, and then the vault is adopted at the next sync. Must say what
 * to do: if the vault doesn't appear, answer again.
 */
export const SHARE_ANSWER_UNKNOWN = "andvari can't tell whether your answer was saved. If it was, the vault appears after the next sync; if it doesn't, answer again.";
/**
 * After the person accepted a shared vault whose history this browser has not yet read from the server since the
 * accept: the answer is saved and the vault opens once that read is made. Shown only for that outcome.
 */
export const SHARE_ACCEPT_WAITS = "Your answer is saved. andvari checks the vault's history with the server before it opens the vault here. You don't need to do anything.";
/**
 * PLACEHOLDER: the person declined a shared vault; the decline is saved on their account, but the message that tells
 * the owner (it also takes back their access) got no answer from the server, and is sent again the next time they
 * unlock. Must say: you declined it; the owner may still see you as invited until it goes through; nothing to do.
 */
export const SHARE_DECLINE_WAITING = "You declined it. The owner may still see you as invited until andvari can tell the server, which it tries again the next time you unlock.";
/**
 * Approved wording: the person declined a shared vault; the decline is saved on their account, but the server did not take
 * the message that tells the owner; andvari signs it again at a later unlock while the vault still lists them through
 * that invitation. Must say: you declined it; the owner may still see the invitation until it goes through; nothing to
 * do. Must say nothing more (no "try again", no "ask them to remove you": the share is no longer offered here).
 */
export const SHARE_DECLINE_NOT_STORED = "You declined it. The owner may still see you as invited until your answer goes through.";
/**
 * Approved wording: as SHARE_DECLINE_NOT_STORED, on a shared vault frozen on this browser (the server's record of it
 * contradicts itself), where no answer told whether the server got the decline (no answer, an answer cut off), and andvari
 * never sends it again. Must say: you declined it here; andvari can't tell whether the server got the answer and will not
 * send it again, so the owner may still see you as invited. Never "until it goes through", never that it is tried again.
 */
export const SHARE_DECLINE_FROZEN_UNKNOWN = "You declined it here. andvari can't tell whether the server got your answer, and won't send it again, so the owner may still see you as invited.";
/**
 * Approved wording: the notice when this browser learns that the person no longer has access to a shared vault frozen on this
 * browser (the server's record of it contradicts itself), after the person left that vault on this browser. {0} the
 * vault's name. Must say: you left this vault on this browser; for this vault, this browser can't check whether anything
 * else happened since; a sealed copy of the vault's data, as the server served it when this was learned, is kept on this
 * device for 30 days, and where to find it (as the notice of an unexpected removal says). Nothing more.
 */
export const VAULT_LEFT_FROZEN_NOTICE = "You left “{0}” from this browser. Its history has two versions that can't both be true, so this browser can't check whether anything else happened to it since. A sealed copy of its data, as the server last served it, is kept on this device for 30 days (Sharing, the trash icon).";
/**
 * Approved wording: the notice when this browser, holding nothing of it (the first sync after a sign-in, a reload with no
 * offline copy), learns that the server no longer gives this account a shared vault that was frozen on this browser (what
 * the server served of it did not match what this browser or this account had recorded of it, so this browser could not
 * check what happened to it), or that the person had left on this browser. No name: this browser does not know the vault's name. Must say: the server no longer gives
 * you a shared vault that this browser could not check; this browser does not know its name; nothing of it is kept on
 * this device. Nothing more (no "tell your admin": it may be the person's own leave).
 */
export const VAULT_GONE_UNCHECKED_NOTICE = "The server no longer gives you a shared vault whose history this browser couldn't check. This browser doesn't know its name, and nothing of it is kept on this device.";
/**
 * Approved wording: the notice when this browser synced again from the start (the server told it to) and the full list the
 * server sent neither held in the personal vault nor marked as deleted items this browser held of it (an item the list
 * served only under another vault counts too). {0} how many ("1 item", "3 items"). What the browser knows: the list did
 * not hold them in that vault and did not say they were deleted; it cannot tell why (another device may have deleted
 * them long ago, or the server may be misbehaving). Must say: {0} from your personal vault were not in the server's list
 * for that vault and the server did not say they were deleted; this browser can't tell why; a sealed copy of them is
 * kept on this device for 30 days, and where to find it (as the notice of an unexpected removal says); if the server
 * sends them again unchanged they go back on their own. Never that they were deleted.
 */
export const ITEMS_SET_ASIDE_PERSONAL_NOTICE = "The server's list for your personal vault left out {0} that this browser held, without saying it deleted any. This browser can't tell why. A sealed copy is kept on this device for 30 days (Sharing, the trash icon), and what the server sends again unchanged goes back on its own.";
/**
 * Approved wording: as ITEMS_SET_ASIDE_PERSONAL_NOTICE, for items of a shared vault this browser still lists and that is not
 * frozen here, whatever this browser could read of the vault's history at that moment (checked, or not checkable just
 * then). {0} how many ("1 item", "3 items"), {1} the vault's name. What the browser knows: the list did not hold the
 * items in that vault (an item it served only under another vault counts too) and did not say they were deleted;
 * nothing about why, nor about whether the person still has access. Must say: {0} from “{1}” were not in the server's
 * list for that vault and the server did not say they were deleted; this browser can't tell why; a sealed copy is kept
 * on this device for 30 days, and where; they go back on their own if the server sends them again unchanged.
 */
export const ITEMS_SET_ASIDE_SHARED_NOTICE = "The server's list for “{1}” left out {0} that this browser held, without saying it deleted any. This browser can't tell why. A sealed copy is kept on this device for 30 days (Sharing, the trash icon), and what the server sends again unchanged goes back on its own.";
/**
 * Approved wording: as ITEMS_SET_ASIDE_SHARED_NOTICE, for a shared vault frozen on this browser (what the server served of
 * it did not match what this browser or this account had recorded, so this browser cannot check its history). {0} how
 * many, {1} the vault's name. What the browser knows less of: it cannot tell whether the person still has access to the
 * vault, nor whether the items were deleted. Must say what ITEMS_SET_ASIDE_SHARED_NOTICE says (also that they go back
 * on their own if the server sends them again unchanged), and that for this vault this browser can't check its
 * history, so it can't tell whether you still have access to it.
 */
export const ITEMS_SET_ASIDE_FROZEN_NOTICE = "The server's list for “{1}” left out {0} that this browser held, without saying it deleted any. This vault's history has two versions that can't both be true, so this browser can't check it: it can't tell why, or whether you still have access to the vault. A sealed copy is kept on this device for 30 days (Sharing, the trash icon), and what the server sends again unchanged goes back on its own.";
/**
 * Approved wording: the notice when items set aside (see ITEMS_SET_ASIDE_PERSONAL_NOTICE) were sent again by the server, in
 * their own vault, with other content than the copy kept on this device. Told once per item. {0} how many ("1 item",
 * "3 items"), {1} the vault: ITEMS_SET_ASIDE_PERSONAL_NAME for the personal vault, else the vault's name. What the
 * browser knows: only that the server sent these items again with other content than the copy kept here; not which is
 * newer, nor why. The item as the server sent it is in the vault; the copy kept here stays set aside. Must say: the
 * server sent {0} of {1} again with other content than the copy kept on this device; the copy kept here stays set
 * aside, and where to find it. Never which one is right or newer.
 */
export const ITEMS_SET_ASIDE_OTHER_NOTICE = "The server sent {0} from “{1}” again, with other content than the copy kept on this device. That copy stays set aside (Sharing, the trash icon).";
/** Approved wording: the heading of the list of items set aside, beside "Recently removed" (Sharing → the trash icon). */
export const ITEMS_SET_ASIDE_TITLE = "Items set aside";
/**
 * Approved wording: the line under ITEMS_SET_ASIDE_TITLE. Must say: items this browser held that the server's list left out
 * of their vault without saying they were deleted; a sealed copy is kept on this device for 30 days; an item the server
 * sends again unchanged goes back to its vault on its own (one sent again with other content stays here). Nothing about
 * why (the browser does not know).
 */
export const ITEMS_SET_ASIDE_INTRO = "Items this browser held that the server's list left out of their vault, without saying they were deleted. A sealed copy is kept on this device for 30 days. An item the server sends again unchanged goes back to its vault on its own; one sent again with other content stays here.";
/** Approved wording: one vault's row in that list. {0} how many ("1 item", "3 items"), {1} the day the copy leaves this device. */
export const ITEMS_SET_ASIDE_LINE = "{0} · kept until {1}";
/** Approved wording: the name shown for the personal vault in that list. */
export const ITEMS_SET_ASIDE_PERSONAL_NAME = "Your personal vault";
/** Approved wording: the button that copies a vault's items set aside into the personal vault, each as a new item. */
export const ITEMS_SET_ASIDE_COPY = "Copy them to your personal vault";
/**
 * Approved wording: the confirmation before "Remove from this device" on items set aside. {0} the vault's name (or
 * ITEMS_SET_ASIDE_PERSONAL_NAME). Must say: this browser's copy of the items set aside from {0} goes; nothing is sent.
 */
export const ITEMS_SET_ASIDE_REMOVE_CONFIRM = "Remove this browser's copy of the items set aside from “{0}”? They can't be brought back here afterwards. Nothing is sent to the server.";
/**
 * Approved wording: as SHARE_DECLINE_FROZEN_UNKNOWN, where the server refused the decline (or it was never sent), so this
 * browser knows it was not stored; andvari never sends it again. Must say: you declined it here; the server did not take
 * your answer and andvari won't send it again, so the owner may still see you as invited. Never "can't tell", never that
 * it is tried again.
 */
export const SHARE_DECLINE_FROZEN_REFUSED = "You declined it here, but the server didn't take your answer, and andvari won't send it again, so the owner may still see you as invited.";
/**
 * Approved wording: as SHARE_DECLINE_FROZEN_UNKNOWN, where the server answered naming the decline as stored. This browser can
 * no longer read the vault's history, so it cannot see the decline there itself. Must say: you declined it; the server
 * says it took your answer; this browser can no longer check this vault's history. Never "can't tell".
 */
export const SHARE_DECLINE_FROZEN_STORED = "You declined it. The server says it took your answer; this browser can no longer check this vault's history.";
/**
 * PLACEHOLDER: a vault's new name whose outcome cannot be told (no answer, an answer cut off, a 5xx, an answer that is
 * not the server's). Must say: it may be stored; look at the vault's name after the next sync before renaming again.
 */
export const RENAME_UNKNOWN = "andvari can't tell whether the server stored the new name. Look at the vault's name after the next sync before you rename it again.";
/** §3.6, the design's words: a share from someone who is not a current contact here. {0} the sender's name as the
 *  server reports it; [SHARE_CONNECT_FIRST_UNNAMED] when the server gave none. */
export const SHARE_CONNECT_FIRST = "{0} wants to share a vault with you. Connect with them first.";
/** The same when the server reported no name for the sender. */
export const SHARE_CONNECT_FIRST_UNNAMED = "Someone wants to share a vault with you. Connect with them first.";
/** Approved wording, the same in every app: the question before a member leaves a shared vault. `{0}`: the vault's name, plain text. */
export const LEAVE_QUESTION = "Leave “{0}”?";
/** Approved wording: {@link LEAVE_QUESTION} where the vault's name can't be shown. */
export const LEAVE_QUESTION_UNNAMED = "Leave this vault?";
/** Approved wording: the line under the leave question. */
export const LEAVE_LINE = "You'll lose access to it on all your devices, and changes to it that haven't synced are lost. Everyone else keeps it, and only its owner can add you back.";
// ---- §3 ownership offer (OWNERSHIP_OFFER), word for word ----
/** {0} the member's label, {1} the vault's name. */
export const OWNERSHIP_OFFER_TITLE = "Make {0} the owner of “{1}”?";
export const OWNERSHIP_OFFER_BODY = "Nothing changes until they accept in their app. They have 14 days, and you can cancel until then. Afterwards they manage the vault's members, and only they can rename it, hand it over or delete it. You stay in it as a writer.";
/** {0} the member's label. */
export const OWNERSHIP_OFFER_ASK = "Ask {0} to take over";
/** The note on the vault while the offer is open: {0} the member's label, {1} the vault's name, {2} the day the offer ends. */
export const OWNERSHIP_OFFER_OPEN = "You asked {0} to take over “{1}”. They can accept until {2}.";

/** The Settings card holding §7.7's recovery choice after sign-up. */
export const POSTURE_TITLE = "Who can recover your account";
/** The choice was saved (account state, mirror and escrow). */
export const POSTURE_SAVED = "Saved.";
/** The offer could not be made now (the card chain did not verify, the key did not match, or no answer). */
export const POSTURE_UNAVAILABLE = "This server's recovery setting can't be checked right now, so it can't be changed here.";

/**
 * The sign-in back-off's own sentence (Welcome's `rate_limited`, a placeholder there since sign-up), also for every action
 * that asks for the master password again when the server's back-off of password proofs holds (spec 03, 2026-11-16: a
 * back-off of its own, per account; wrong proofs never block a sign-in).
 */
export const SIGNIN_BACKOFF = "Too many tries. Wait a little and try again.";
/**
 * PLACEHOLDER: the sign-in's own back-off, apart from a wait a signed-in session is told. The
 * server answers a sign-in, whose caller has proven nothing, with a fixed 60 seconds, which says nothing about the tries
 * made for the address; so the line says "at least a minute", never "a minute", and never the number.
 */
export const SIGN_IN_WAIT = "Too many tries. Wait at least a minute, then sign in again.";
/**
 * Sign-up, the display name has a character the server refuses in a name (spec 03 §0.1 `text`), found before
 * anything was sent, said by its kind (crypto/trust/grammar.ts RefusedCharacterKind): a control character. {0} the code
 * point ("U+0009").
 */
export const NAME_BAD_CONTROL = "This name has a control character ({0}), such as a tab or a line break, which andvari can't use in a name. Type it again without it.";
/** As above, a line or paragraph separator. {0} the code point. */
export const NAME_BAD_LINE_BREAK = "This name has a line or paragraph separator ({0}), which andvari can't use in a name. Type it again on one line.";
/** As above, a mark that changes the direction of the text. {0} the code point. */
export const NAME_BAD_DIRECTION = "This name has an invisible character that changes the direction of the text ({0}), which andvari can't use in a name. Type it again without it.";
/** As above, any other invisible character (a zero-width space or joiner, a soft hyphen…). {0} the code point. */
export const NAME_BAD_INVISIBLE = "This name has an invisible character ({0}), such as a zero-width space, which andvari can't use in a name. Type it again without it.";
/** As above, a broken character (half of a pair the keyboard or a paste left behind). */
export const NAME_BAD_BROKEN = "This name has a broken character, half of one that didn't paste whole. Type it again.";
/** As above, a name longer than 256 characters. */
export const NAME_TOO_LONG = "This name is too long. Use 256 characters or fewer.";
/**
 * The account-deletion preview, one line per vault the person already deleted that is still restorable
 * (spec 03 §13, 2026-11-16). {0} its name, {1} the day it could be restored until.
 */
export const DELETE_ALREADY_DELETED = "“{0}”, which you already deleted: it could still be restored until {1}, and it goes for good with your account now.";
/** As above, for one whose name this browser could not read. {0} the day. */
export const DELETE_ALREADY_DELETED_UNNAMED = "A vault you already deleted: it could still be restored until {0}, and it goes for good with your account now.";
/** No clear answer to a password change: it may have landed. */
export const PASSWORD_CHANGE_UNKNOWN = "andvari couldn't tell whether your master password changed. Next time you sign in, try the new one. If it doesn't work, the old one still does.";
/**
 * After a change the server made, when this browser's offline copy could not take the new keys (a failed
 * write is said, never swallowed). The next online unlock writes them.
 */
export const PASSWORD_CHANGED_COPY_STALE = "This browser's offline copy couldn't be updated just now, so until you next unlock andvari online, it may still open with your old master password.";

/** The add-member list of a log-governed vault (design §6.9: current contacts only). */
export const LOG_ADD_TITLE = "Add someone you're connected with";
export const LOG_ADD_NONE = "Nobody you're connected with can be added from this browser. Connect with someone in the andvari app first.";

/** A sharing action the signed vault log did not take (design §3.7), by outcome. Nothing changed in each. */
export const LOG_NOT_CURRENT_CONTACT = "You can only add someone you've confirmed in this browser. Connect with them in the andvari app first.";
export const LOG_NOT_COMPARED = "You haven't compared codes with this person yet. Compare codes in the andvari app first.";
export const LOG_READ_ONLY = "This vault's history can't be checked in this browser right now, so nothing can be changed in it here. Nothing changed.";
/**
 * Approved wording: a change to a shared vault ended because the vault froze on this browser after the change was sent and
 * the server answered (its own follow-up read, or the moment the server's word was recorded, found the server's record
 * of the vault contradicting itself; also a waiting deletion the freeze dropped). Must say: the server's record of this
 * vault contradicts itself, and andvari has stopped changing this vault in this browser, for good. Never says whether
 * the change was made, never "nothing changed", never "right now".
 */
export const LOG_FROZEN = "This vault's history has two versions that can't both be true, so andvari has stopped changing it in this browser, for good.";
/**
 * Approved wording: a change to a shared vault refused because the vault was frozen on this browser before it (the server's
 * record of the vault contradicts itself); nothing of the change was sent. Must say: the server's record of this vault
 * contradicts itself, andvari has stopped changing this vault in this browser, for good, and this change was not sent.
 * Never "right now".
 */
export const LOG_FROZEN_NOT_SENT = "This vault's history has two versions that can't both be true, so andvari has stopped changing it in this browser, for good. This change wasn't sent.";
/**
 * Approved wording: the person left a shared vault that was frozen on this browser (the server's record of it contradicts
 * itself), and the server answered that it took the leave. Must say: the server says it took the leave, and this browser
 * can no longer check this vault's history. Never "nothing changed", never "right now".
 */
export const LOG_LEAVE_FROZEN_TAKEN = "The server says it took your leave. This browser can no longer check this vault's history.";
/**
 * Approved wording: as LOG_LEAVE_FROZEN_TAKEN, where the server refused the leave. Must say: the server refused the leave, and
 * andvari has stopped changing this vault in this browser because the server's record of it contradicts itself. Never
 * "right now", never that it is sent again.
 */
export const LOG_LEAVE_FROZEN_REFUSED = "The server refused your leave. This vault's history has two versions that can't both be true, so andvari has stopped changing it in this browser.";
/**
 * Approved wording: as LOG_LEAVE_FROZEN_TAKEN, where no answer told whether the server took the leave (no answer, an answer cut
 * off, a 5xx, or an answer that named no leave). Must say: andvari can't tell whether the server took the leave, and this
 * browser can no longer check this vault's history. Never that it is sent again, never "nothing changed".
 */
export const LOG_LEAVE_FROZEN_UNKNOWN = "andvari can't tell whether the server took your leave. This browser can no longer check this vault's history.";
export const LOG_HEAD_MOVED = "Someone else changed this vault at the same time, so your change wasn't made. Try again.";
/** §3.3, the design's words: a vault change refused because this device's clock is ahead of the server's. */
export const LOG_CLOCK_AHEAD ="Your device's clock is ahead. Set the correct time and try again.";
/** A change still waiting to reach the server is held; nothing new is signed until it does. */
export const LOG_APPEND_PENDING = "An earlier change to this vault hasn't reached the server yet. Try again once it has.";
/** This change was signed but the server never answered: it is held and sent again, and is not shown as made. */
export const LOG_NOT_STORED = "The server didn't confirm this change, so it isn't made yet. andvari sends it again the next time you unlock.";
/** Any other refusal; {0} is the reason code. */
export const LOG_NOT_TAKEN = "This change wasn't made ({0}).";
/**
 * PLACEHOLDER: a signed change to a shared vault whose outcome cannot be told (no answer, an answer cut off, a 5xx, an
 * answer that is not the server's). Must say: andvari can't tell whether the server stored it; it is sent again the next
 * time the person unlocks and is never made twice; look at the vault before changing it again. Never "it isn't made".
 */
export const LOG_UNKNOWN =
  "andvari can't tell whether the server stored this change. It sends it again the next time you unlock, and the change is never made twice. Look at this vault before you change it again.";
/**
 * PLACEHOLDER: the same, after ADDING a member: the person may already be a member and hold the vault's key. Must say:
 * look at the member list before trying again.
 */
export const LOG_UNKNOWN_ADD =
  "andvari can't tell whether the server stored this addition, so this person may already be a member and hold this vault's key. Look at the member list before you try again. andvari sends the change again the next time you unlock, and it is never made twice.";
/**
 * PLACEHOLDER: LOG_UNKNOWN_ADD where the vault could not be read from the server again afterwards: the member list on
 * the screen may be old. Must not send the person to a list that may be old as if it were the server's.
 */
export const LOG_UNKNOWN_ADD_UNREAD =
  "andvari can't tell whether the server stored this addition, so this person may already be a member and hold this vault's key. andvari couldn't read the vault from the server just now, so the member list on the screen may be old. andvari sends the change again the next time you unlock, and it is never made twice.";
/** PLACEHOLDER: LOG_UNKNOWN where the vault could not be read from the server again afterwards. */
export const LOG_UNKNOWN_UNREAD =
  "andvari can't tell whether the server stored this change, and couldn't read the vault from the server just now, so what the screen shows of it, its members included, may be old. It sends the change again the next time you unlock, and the change is never made twice.";
/** PLACEHOLDER: the same, after CREATING a shared vault: it may exist; don't make it again before the next unlock. */
export const LOG_UNKNOWN_CREATE =
  "andvari can't tell whether the server made this vault. It sends it again the next time you unlock, and it is never made twice, so don't make it again before then.";
/**
 * PLACEHOLDER: a signed change the server's own complete answer said it stored, which this browser couldn't read back
 * (the follow-up read failed): it is made; it shows once the vault is read again.
 */
export const LOG_STORED_UNREAD =
  "The server stored this change, but this browser couldn't read the vault again just now, so it may not show here yet. It shows once andvari reads the vault again, at the latest the next time you unlock.";
/**
 * PLACEHOLDER: a change this browser stopped before sending it (its record of this server changed meanwhile, in this
 * tab or another). Must say: nothing was sent, nothing changed; the way on is to load the page again.
 */
export const LOG_NOT_SENT =
  "This browser stopped before sending this change, because its record of this server changed meanwhile (in this tab or another). Nothing was sent and nothing changed. To go on, load this page again: trying again here would send nothing.";
/**
 * PLACEHOLDER: the server's answer to a change named no record of it (its head lay beyond the change), and the vault as
 * read from the server right afterwards does not hold the change: it was not made, and nothing of it is kept. Must say:
 * not made; nothing changed; the way on is to make it again.
 */
export const LOG_NOT_MADE =
  "The server answered, but the vault as read from it now doesn't hold this change, so it wasn't made. Nothing changed. Make the change again if you still want it.";

/**
 * PLACEHOLDER (a notice, at the unlock that sent it again): an ADDITION that was kept to be sent again did not happen
 * (the server refused it then, another change took its place, or the vault does not hold it). {0} the person (a
 * contact's label, or {@link RESEND_SOMEONE}), {1} the vault. Must say: not made; they were not given the vault.
 */
export const RESEND_NOT_MADE_ADD = "Adding {0} to “{1}” didn't happen. andvari kept it to send again, and it wasn't made, so {0} wasn't given this vault. Add them again if you still want to.";
/** PLACEHOLDER: the same for a REMOVAL. Must say: not made; the person is still a member and can still open the vault. */
export const RESEND_NOT_MADE_REMOVE = "Removing {0} from “{1}” didn't happen. andvari kept it to send again, and it wasn't made, so {0} is still a member and can still open this vault. Remove them again if you still want to.";
/** PLACEHOLDER: the same for any other change of a shared vault (a role, an ownership offer, a deletion...). {0} the vault. */
export const RESEND_NOT_MADE_CHANGE = "A change to “{0}” that andvari kept to send again didn't happen. Nothing changed. Make it again if you still want it.";
/**
 * Approved wording: why a contact whose keys can no longer be confirmed cannot be picked to share with or to add, on the
 * add-member picker's row and when an add is refused for it. The web cannot connect people, so it names the app.
 */
export const PICK_LINK_AGAIN = "Connect with this person again in the andvari app first: andvari can't confirm their keys any more.";
/**
 * Approved wording: a contact that uses something this version cannot check yet, on the add-member picker's row and when
 * an add or a share is refused for it. The web's build comes from its server: a reload, then the server's operator.
 */
export const LOG_NEEDS_NEWER_CONTACT = "This person uses something this version of andvari can't check yet. Reload this page, and if it still says this, ask the operator to update this server.";
/** Approved wording: a vault offered by a contact whose keys can no longer be confirmed. {0} the sender as named. */
export const SHARE_FROM_LINK_AGAIN = "{0} wants to share a vault with you. Connect with them again first: andvari can't confirm their keys any more. Then you can accept it.";
/** Approved wording: the same, where the sender is not named. */
export const SHARE_FROM_LINK_AGAIN_UNNAMED = "Someone wants to share a vault with you, but andvari can't confirm their keys any more. Connect again with the person who shared it, then you can accept it.";
/** Approved wording: a shared vault whose grant is in the old form, which this version no longer reads. */
export const SHARE_OLD_FORM = "andvari can't open this shared vault: it was shared with you by an early test version of andvari, in a form this version no longer reads. The owner still has everything in it. Ask them to share it with you again.";
/** Approved wording: the short form of the same. */
export const SHARE_OLD_FORM_SHORT = "Shared in an older form. Ask the owner to share it again.";
/** Approved wording: a held addition in the old form, let go, known not made. {0} the vault's name as shown. */
export const HELD_OLD_FORM_NOT_MADE = "Your addition to {0} wasn't sent: you made it in an early test version of andvari, in a form this version no longer sends. Nothing in {0} changed, and the person wasn't added. Add them again now to share it with them.";
/** Approved wording: the same, where an earlier try may have reached the server. {0} the vault's name as shown. */
export const HELD_OLD_FORM_MAY_BE_MADE = "Your addition to {0} wasn't sent: you made it in an early test version of andvari, in a form this version no longer sends. An earlier try may have reached the server, so the person may already be added, but in that older form, which they can't open. If they were added, they'll show in {0}'s members: remove them, then add them again. Its items haven't changed.";
/** Approved wording: a held addition let go because the contact it names changed, where an earlier try may have reached the server. {0} the vault. */
export const RESEND_CONTACT_CHANGED = "Your addition to {0} couldn't be sent: the contact it names has changed or is gone from this device. An earlier try may have reached the server, so they may already be added. If they were, they'll show in {0}'s members as an unverified member, and you can remove them there.";
/** Approved wording: the same, where it is known not made. {0} the vault. */
export const RESEND_CONTACT_CHANGED_NOT_MADE = "Your addition to {0} couldn't be sent: the contact it names has changed or is gone from this device. It wasn't made.";

/**
 * The line the shared-vault prompts show for an adoption outcome ([short]: the short form), or null where the outcome
 * has none of these lines. [senderName] is the sender as named, or null where no name may be shown.
 */
export function adoptionText(o: Adoption, senderName: string | null, short: boolean): string | null {
  if (o.kind === "refused" && (o.reason as string) === "old_seal") return short ? SHARE_OLD_FORM_SHORT : SHARE_OLD_FORM;
  if (o.kind !== "connect_first") return null;
  if ((o as unknown as { readonly linkAgain?: boolean }).linkAgain === true) {
    return senderName ? fill(SHARE_FROM_LINK_AGAIN, senderName) : SHARE_FROM_LINK_AGAIN_UNNAMED;
  }
  return senderName ? fill(SHARE_CONNECT_FIRST, senderName) : SHARE_CONNECT_FIRST_UNNAMED;
}

/**
 * The notice of a held addition let go at a resend, with the vault's name as shown, or null for any other outcome. The
 * line says it was not made only where that is known ([known] `not_stored`); otherwise it says an earlier try may have
 * reached the server.
 */
export function resendText(o: ResendOutcome, vaultName: string, known: HeldKnown = "unknown"): string | null {
  if (o.kind !== "not_allowed") return null;
  if (o.reason === "old_form_not_made") return fill(HELD_OLD_FORM_NOT_MADE, vaultName);
  if (o.reason === "old_form_may_be_made") return fill(HELD_OLD_FORM_MAY_BE_MADE, vaultName);
  if (o.reason === "contact_changed") return fill(known === "not_stored" ? RESEND_CONTACT_CHANGED_NOT_MADE : RESEND_CONTACT_CHANGED, vaultName);
  return null;
}

/**
 * The line and the chip the add-member picker shows on the row of a contact of [standing], or null where the standing
 * shows none. The web has no contact page: the picker is where a contact to connect with again, or one that uses
 * something this version cannot check yet, is shown with why it cannot be added rather than left out. The picker's own
 * line says why, so no chip is shown beside it.
 */
export function contactStandingText(
  standing: "current" | "not_current" | "link_again" | "needs_newer",
): { readonly detail: string | null; readonly chip: string | null } {
  if (standing === "link_again") return { detail: PICK_LINK_AGAIN, chip: null };
  if (standing === "needs_newer") return { detail: LOG_NEEDS_NEWER_CONTACT, chip: null };
  return { detail: null, chip: null };
}
/**
 * PLACEHOLDER: an ADDITION whose outcome could not be told waited a day and was given up (not sent again); whether it
 * was made still cannot be told. {0} the person, {1} the vault.
 */
export const RESEND_GIVEN_UP_ADD = "andvari stopped sending your addition of {0} to “{1}”: a day went by without the server confirming it. It can't tell whether it was made, so {0} may hold this vault's key. Look at the vault's members once andvari has read it again.";
/** PLACEHOLDER: the same for a REMOVAL: the person may still be a member. */
export const RESEND_GIVEN_UP_REMOVE = "andvari stopped sending your removal of {0} from “{1}”: a day went by without the server confirming it. It can't tell whether it was made, so {0} may still be a member. Look at the vault's members once andvari has read it again.";
/** PLACEHOLDER: the person a held change names when this browser has no contact label for them. */
export const RESEND_SOMEONE = "a person who isn't among your contacts here";

/**
 * PLACEHOLDER (the vault's member panel): an addition or removal waits to be sent; the server's own answer said it is
 * not made yet (it asked andvari to slow down). {0} the person. Must say: not made yet; sent again at the next unlock,
 * for a day at most; can be withdrawn until then.
 */
export const RESEND_WAITING_ADD_NOT_STORED = "Adding {0} waits to be sent: the server asked andvari to slow down, and it isn't made yet. andvari sends it again the next time you unlock, for a day at most. You can withdraw it until then.";
export const RESEND_WAITING_REMOVE_NOT_STORED = "Removing {0} waits to be sent: the server asked andvari to slow down, and it isn't made yet, so {0} can still open this vault. andvari sends it again the next time you unlock, for a day at most. You can withdraw it until then.";
/**
 * PLACEHOLDER: an addition or removal whose answer was lost waits to be confirmed. It cannot be withdrawn: it may already
 * be made. {0} the person.
 */
export const RESEND_WAITING_ADD_UNKNOWN = "Adding {0} waits to be confirmed: andvari can't tell whether the server made it, so {0} may already hold this vault's key. andvari sends it again the next time you unlock, for a day at most. You can withdraw it: andvari then won't send it again, but it may already be made, and andvari reads the vault to tell you.";
export const RESEND_WAITING_REMOVE_UNKNOWN = "Removing {0} waits to be confirmed: andvari can't tell whether the server made it, so {0} may still be able to open this vault. Don't save anything into it for {0}'s eyes only. andvari sends it again the next time you unlock, for a day at most. You can withdraw it: andvari then won't send it again, but it may already be made, and andvari reads the vault to tell you.";
/**
 * PLACEHOLDER (the vault's member panel): a change of a member's ROLE, an ownership OFFER (a hand-over) or the vault's
 * DELETION waits to be sent. NOT_STORED: the server's own answer said it is not made yet (it asked andvari to slow
 * down). UNKNOWN: its answer was lost, so it may already be made. {0} the person (role, offer). Must say: sent again at
 * the next unlock, for a day at most; can be withdrawn (and, for UNKNOWN, that it may already be made).
 */
export const RESEND_WAITING_ROLE_NOT_STORED = "Changing {0}'s role waits to be sent: the server asked andvari to slow down, and it isn't made yet. andvari sends it again the next time you unlock, for a day at most. You can withdraw it until then.";
export const RESEND_WAITING_ROLE_UNKNOWN = "Changing {0}'s role waits to be confirmed: andvari can't tell whether the server made it. andvari sends it again the next time you unlock, for a day at most. You can withdraw it: andvari then won't send it again, but it may already be made, and andvari reads the vault to tell you.";
export const RESEND_WAITING_OFFER_NOT_STORED = "Offering ownership of this vault to {0} waits to be sent: the server asked andvari to slow down, and it isn't made yet. andvari sends it again the next time you unlock, for a day at most. You can withdraw it until then.";
export const RESEND_WAITING_OFFER_UNKNOWN = "Offering ownership of this vault to {0} waits to be confirmed: andvari can't tell whether the server made it, so {0} may already be able to accept it. andvari sends it again the next time you unlock, for a day at most. You can withdraw it: andvari then won't send it again, but it may already be made, and andvari reads the vault to tell you.";
/**
 * PLACEHOLDER: the vault's DELETION waits (NOT_STORED, UNKNOWN as above). Unlike the others it is never sent again on its
 * own: at the next unlock andvari asks whether to delete the vault now or keep it, for a day at most. Must say so, and
 * that what is saved in the vault meanwhile goes with it if it is deleted.
 */
export const RESEND_WAITING_DELETE_NOT_STORED = "Deleting this vault waits to be sent: the server asked andvari to slow down, and it isn't deleted yet. andvari doesn't send it again on its own: the next time you unlock, for a day at most, it asks whether to delete the vault now or keep it. Anything you save in it meanwhile goes with it if you delete it. You can withdraw it now.";
export const RESEND_WAITING_DELETE_UNKNOWN = "Deleting this vault waits to be confirmed: andvari can't tell whether the server deleted it. andvari doesn't send it again on its own: the next time you unlock, for a day at most, it asks whether to delete the vault now or keep it. Anything you save in it meanwhile goes with it if it is deleted. You can withdraw it: andvari then won't send it again, but it may already be deleted, and andvari reads the vault to tell you.";
/**
 * PLACEHOLDER (a notice at the unlock, with two buttons): the person's deletion of a vault waits, and is sent again only
 * at their word. {0} the vault. Must say: the deletion of that vault wasn't confirmed; nothing is sent until they
 * choose; deleting it now takes the vault, with what was saved in it since, from every member; keeping it withdraws the
 * deletion. NOW and KEEP are the two buttons.
 */
export const RESEND_DELETE_ASK = "Your deletion of “{0}” isn't confirmed, and andvari won't send it again until you choose. Delete it now, and the vault goes for every member, with anything saved in it since; or keep the vault, and the deletion is withdrawn.";
export const RESEND_DELETE_ASK_NOW = "Delete it now";
export const RESEND_DELETE_ASK_KEEP = "Keep the vault";
/**
 * PLACEHOLDER (the same notice, for a vault this browser cannot name: no offline copy, and the server's list, read since,
 * does not show it). Must say what RESEND_DELETE_ASK says, of "a shared vault you deleted", without a name, and never
 * as a move's new vault.
 */
export const RESEND_DELETE_ASK_UNNAMED = "Your deletion of one of your shared vaults isn't confirmed, and andvari can't show its name here. andvari won't send it again until you choose. Delete it now, and the vault goes for every member, with anything saved in it since; or keep the vault, and the deletion is withdrawn.";
/**
 * PLACEHOLDER (a notice at the unlock): the person's deletion of a vault, whose answer was lost, was found in the vault's
 * log before they were asked about it: it was made. {0} the vault, {1} the last day it can be restored. Must say: the
 * vault was deleted (for every member); it can be restored from the deleted vaults until that day. Must not ask anything.
 */
export const RESEND_DELETE_MADE = "Your deletion of “{0}” went through: the server has it, though its answer didn't reach this browser, and the vault is deleted for every member. You can restore it from your deleted vaults until {1}.";
/**
 * PLACEHOLDER (the line under the question, after "Delete it now"): the deletion's day ran out between the question and
 * the tap, so it was given up and not sent. Must say: it was given up (not sent); to delete the vault, delete it again
 * from its sharing panel. Must not say whether the vault was deleted (its own notice says what is known).
 */
export const RESEND_DELETE_ASK_GIVEN_UP = "A day went by since this deletion was signed, so andvari gave it up and didn't send it. If you still want the vault deleted, delete it again from its sharing panel.";
/** PLACEHOLDER: the same, for a vault this browser cannot name. {0} the last day it can be restored. */
export const RESEND_DELETE_MADE_UNNAMED = "Your deletion of one of your shared vaults went through: the server has it, though its answer didn't reach this browser, and the vault is deleted for every member. You can restore it from your deleted vaults until {0}.";
/**
 * PLACEHOLDER: RESEND_DELETE_MADE where the server did not serve the day until which the vault can be restored (an
 * older server). {0} the vault. Must say: the vault was deleted (for every member); it can be restored from the list of
 * deleted vaults, which shows until when. Must not name a day.
 */
export const RESEND_DELETE_MADE_NO_DAY = "Your deletion of “{0}” went through: the server has it, though its answer didn't reach this browser, and the vault is deleted for every member. You can restore it from your deleted vaults, which show until when.";
/** PLACEHOLDER: the same, for a vault this browser cannot name. No slot. Must not name a day. */
export const RESEND_DELETE_MADE_UNNAMED_NO_DAY = "Your deletion of one of your shared vaults went through: the server has it, though its answer didn't reach this browser, and the vault is deleted for every member. You can restore it from your deleted vaults, which show until when.";
/**
 * PLACEHOLDER (a notice): a change of ROLE, an ownership OFFER or a DELETION whose outcome could not be told waited a day
 * and was given up (not sent again); whether it was made still cannot be told. {0} the person (role, offer), {1} the
 * vault. Must never say that nothing changed. CHANGE: any other kind, {0} the vault.
 */
export const RESEND_GIVEN_UP_ROLE = "andvari stopped sending your change of {0}'s role in “{1}”: a day went by without the server confirming it. It can't tell whether it was made. Look at the vault's members once andvari has read it again.";
export const RESEND_GIVEN_UP_OFFER = "andvari stopped sending your offer of “{1}” to {0}: a day went by without the server confirming it. It can't tell whether it was made, so {0} may be able to accept it. Look at the vault once andvari has read it again.";
export const RESEND_GIVEN_UP_DELETE = "andvari stopped sending your deletion of “{1}”: a day went by without the server confirming it. It can't tell whether the vault was deleted. Look at your vaults once andvari has read them again.";
export const RESEND_GIVEN_UP_CHANGE = "andvari stopped sending a change to “{0}”: a day went by without the server confirming it. It can't tell whether it was made. Look at the vault once andvari has read it again.";
/** PLACEHOLDER: any held change of this vault the server said it stored, not read back yet. */
export const RESEND_WAITING_STORED = "A change to this vault is stored on the server and shows here once andvari reads the vault again.";
/** PLACEHOLDER: any other held change of this vault (a role, an offer, a deletion) that waits to be sent or confirmed. */
export const RESEND_WAITING_OTHER = "A change to this vault waits to be sent or confirmed. andvari sends it again the next time you unlock, and it is never made twice.";
/** PLACEHOLDER: the button that withdraws a waiting addition or removal, and the line after it. */
export const RESEND_WITHDRAW = "Withdraw";
export const RESEND_WITHDRAWN = "Withdrawn. It won't be sent.";
/**
 * PLACEHOLDER: the line after withdrawing a change whose answer was lost. Must say: this browser won't send it again;
 * it may already be made; andvari reads the vault and says what it finds.
 */
export const RESEND_WITHDRAWN_UNKNOWN = "Withdrawn: andvari won't send it again. It may already be made, so andvari reads the vault from the server and tells you what it finds.";
/**
 * PLACEHOLDER (a notice): a change this browser withdrew or gave up without knowing whether it was made is in the
 * vault's log after all. {0} the person (add, remove, role, offer), {1} the vault. Must say: it was made after all, and
 * the way to undo it.
 */
export const RESEND_FOUND_MADE_ADD = "Adding {0} to “{1}” was made after all: the server has it. {0} holds this vault's key and may have opened it. To undo it, remove {0} from the vault's members.";
export const RESEND_FOUND_MADE_REMOVE = "Removing {0} from “{1}” was made after all: the server has it, and {0} is no longer a member. To undo it, add {0} again.";
export const RESEND_FOUND_MADE_ROLE = "Changing {0}'s role in “{1}” was made after all: the server has it. To undo it, change their role back in the vault's members.";
export const RESEND_FOUND_MADE_OFFER = "Offering “{1}” to {0} was made after all: the server has it, and {0} can accept it. To undo it, cancel the offer in the vault's sharing panel.";
export const RESEND_FOUND_MADE_DELETE = "Deleting “{1}” was made after all: the server has it, and the vault is deleted. To undo it, restore it from your deleted vaults before its time runs out.";
/**
 * PLACEHOLDER (a notice): the deletion of the new vault an earlier, stopped move made, which this browser signed and
 * then dropped unsent (the vault held more than that move's copies) or gave up while its answer was lost, is in the
 * vault's log after all: the vault is deleted. {0} the vault's name, {1} when the deletion was signed, {2} the last day
 * it can be restored. Must say: it was deleted after all, by a deletion signed then; it can be restored until that
 * day. Must not say the person withdrew it.
 */
export const RESEND_FOUND_MADE_HALF_MADE_DELETE = "“{0}”, the new vault an earlier, stopped move made, was deleted after all, by a deletion this browser signed on {1}. You can restore it from your deleted vaults until {2}.";
/**
 * PLACEHOLDER: RESEND_FOUND_MADE_HALF_MADE_DELETE where the server did not serve the day until which the vault can be
 * restored. {0} the vault's name (or MOVE_UNNAMED_VAULT), {1} when the deletion was signed. Must point to the list of
 * deleted vaults; must not name a day.
 */
export const RESEND_FOUND_MADE_HALF_MADE_DELETE_NO_DAY = "“{0}”, the new vault an earlier, stopped move made, was deleted after all, by a deletion this browser signed on {1}. You can restore it from your deleted vaults, which show until when.";
/** PLACEHOLDER: the same for any other kind of change. {0} the vault. */
export const RESEND_FOUND_MADE_CHANGE = "A change to “{0}” that you withdrew was made after all: the server has it. Look at the vault to see it.";
/**
 * PLACEHOLDER (a notice): a change withdrawn while its outcome could not be told; the vault, read from the server since,
 * does not hold it. {0} the vault. Must say: not made (as read now), and that andvari says so if it turns up later.
 */
export const RESEND_FOUND_NOT_MADE = "The change to “{0}” that you withdrew wasn't made: the vault as read from the server doesn't hold it. If the server takes it later after all, andvari tells you.";
/**
 * PLACEHOLDER: a new change refused before signing because an EARLIER change of this vault is held and not confirmed
 * (it may or may not be stored). Replaces LOG_APPEND_PENDING's "hasn't reached the server", which can be untrue.
 */
export const LOG_APPEND_UNCONFIRMED = "An earlier change to this vault isn't confirmed yet. andvari sends it again the next time you unlock; try again after that.";
/** PLACEHOLDER: the same, when the server's own answer said the earlier change is stored and this browser can't read it back yet. */
export const LOG_APPEND_UNREAD = "An earlier change to this vault is stored, but this browser couldn't read the vault back yet. Try again in a moment.";

/** §4.5, the own-mirror prompt at unlock (the design's words). {0} name, {1} origin. */
export const ESCROW_KEEP_QUESTION = "Your account lets the operator of {0} ({1}) restore it. Keep that?";
export const ESCROW_NOT_NOW = "Not now";
export const ESCROW_KEEP = "Keep operator recovery";
export const ESCROW_TURN_OFF = "Turn it off";
/** §4.5, the unsigned-change warning (T2-R-f; the design's words). {0} name, {1} origin. */
export const ESCROW_UNSIGNED_TITLE = "The recovery key for {0} ({1}) changed without the old key's signature.";
export const ESCROW_UNSIGNED_BODY = "This can happen when the operator moves the server to a new form of its recovery key, or has lost the old key. It can also mean someone has taken over this server's identity. Keep operator recovery only if the operator has told you why it changed.";
export const ESCROW_UNSIGNED_OFF = "Turn off operator recovery";
export const ESCROW_UNSIGNED_KEEP = "Keep it with the new key";
export const ESCROW_LATER = "Later";
/** The answer to either prompt was saved. */
export const ESCROW_SAVED = "Saved.";

/** The Settings card that rotates the kit (spec 03 §12; §10 names the action, not the card). */
export const KIT_ROTATE_TITLE = "Recovery kit";
/** What rotating does. */
export const KIT_ROTATE_BODY = "Lost your kit? Make a new one: your current kit stops working in andvari as soon as you do. If someone saw your kit, a new one isn't enough, because with an old copy of the server's data it could still open your vault. To be safe, start a new account.";
/** Approved wording: the master password typed to make a new kit is wrong (nothing was rotated). */
export const KIT_ROTATE_WRONG_PASSWORD = "That master password isn't right, so no kit was made. Try again.";
/** On the new kit's password step after three wrong entries at a check: the master password was not right. */
export const KIT_NEW_WRONG_PASSWORD = "That master password isn't right, so no kit was made. Try again.";
/** Approved wording: the session ended before the new kit was made (nothing was rotated). */
export const KIT_ROTATE_SESSION_ENDED = "You were signed out before the new kit was made. Sign in again, then make a new kit. Your current kit still works.";
/** Approved wording: the rotation's outcome is not known (no answer, or a 5xx). */
export const KIT_ROTATE_UNKNOWN = "The server didn't answer, so your old kit may already have stopped working. Make a new kit to be sure you have one that works.";
/** Approved wording: the new kit's request failed before it left this browser, so nothing was rotated. */
export const KIT_ROTATE_NOT_SENT = "Nothing was sent, so no new kit was made and your current kit still works. Try again.";
/** The new kit was confirmed. */
export const KIT_ROTATE_DONE = "Your new recovery kit is saved. The old one no longer works.";
/** Approved wording: shown with a new kit whose request left and got no clear answer (the server may hold it, or still the old one). */
export const KIT_ROTATE_ANSWER_LOST = "andvari didn't get a clear answer from the server, so it can't tell whether this new kit is the one that works. Save it now, and keep your old kit too.";
/** Approved wording: shown with a new kit the server took whose piece id did not read here (the web twin of the shared code's KIT_NOT_KEPT_HERE). */
export const KIT_ROTATE_TAKEN_ID_UNREAD = "This is now this account's only recovery kit: any earlier kit no longer works. Save it now.";

/**
 * Turning two-factor sign-in off (server rule: the master password as well as a current code). The card
 * keeps its own name for the feature, "two-factor sign-in", in these lines too.
 */
/** The card's existing sentences (not placeholders), kept here so the flow's text and the card say the same. */
export const TOTP_WRONG_CODE = "That code is wrong or expired — try the current one.";
export const TOTP_WRONG_PASSWORD = "That master password isn't right — try again.";
/** Two-step sign-in turned off. Was "Two-factor sign-in is off. …". */
export const TOTP_OFF_DONE = "Two-step sign-in is off. Signing in now asks only for your master password.";
/** The same, on a server that requires it. Was "Two-factor sign-in is off. This server requires it, …". */
export const TOTP_OFF_DONE_REQUIRED = "Two-step sign-in is off. This server requires it, so your next sign-in asks you to set it up again.";
/** The master-password field beside the code, on the card while two-factor sign-in is on. */
export const TOTP_OFF_PASSWORD_LABEL = "Master password, to turn it off";
/** The server answered that the code was refused for the wait it names. {0} the wait (TOTP_WAIT_* below). */
export const TOTP_OFF_WAIT = "Too many tries. Wait {0} and try again.";
/** The wait's words. {0} the number. */
export const TOTP_WAIT_SECOND = "1 second";
export const TOTP_WAIT_SECONDS = "{0} seconds";
export const TOTP_WAIT_MINUTE = "1 minute";
export const TOTP_WAIT_MINUTES = "{0} minutes";
// The two-step card's own lines, in the design's term ("two-step sign-in"; they said "two-factor" before 2026-11-17).
/** The card's heading. Was "Two-factor sign-in (server)". */
export const TWO_STEP_TITLE = "Two-step sign-in";
/** The card could not read whether two-step sign-in is on. Was "Couldn't check two-factor sign-in — reload to try again." */
export const TWO_STEP_CHECK_FAILED = "andvari couldn't check two-step sign-in. Reload this page to try again.";
/** Two-step sign-in was just turned on. Was "Two-factor sign-in is on. Every sign-in now also asks for a code from your authenticator app." */
export const TWO_STEP_TURNED_ON = "Two-step sign-in is on. Every sign-in now also asks for a code from your authenticator app.";
/** The server's policy requires it. Was "This server requires two-factor sign-in for every account." */
export const TWO_STEP_REQUIRED_HERE = "This server requires two-step sign-in for every account.";
/** The setup QR code's accessible name. Was "Two-factor enrollment QR code". */
export const TWO_STEP_QR_LABEL = "QR code for setting up two-step sign-in";
/** Under the setup link and code; {0} the seconds. Was "Both of these are your second factor — copying one clears it from your clipboard again after {0} seconds." */
export const TWO_STEP_SECRET_CLEARS = "Both of these are your two-step sign-in's secret: keep them to yourself. A copied one is cleared from your clipboard after {0} seconds.";
/** The button that turns it on. Was "Turn on two-factor sign-in". */
export const TWO_STEP_TURN_ON = "Turn on two-step sign-in";
/** The import report's group of logins whose one-time-code secret differs. Was "Same login as your vault, but a different 2FA secret — imported separately (renamed) for review:". */
export const IMPORT_TOTP_DIFFERS = "The same login as one in your vault, but with a different one-time code. Imported separately, under a new name, for you to check:";
/** PLACEHOLDER: the same group on the import's PREVIEW, before anything is imported: what will be done. */
export const IMPORT_TOTP_DIFFERS_PREVIEW = "The same login as one in your vault, but with a different one-time code. Will be imported separately, under a new name, for you to check:";
/** A finished import the server took only part of: {0} the rows it took (2 or more), {1} where they went, with its own quotes. */
export const IMPORT_DONE_SOME_REFUSED = "Added {0} items to {1}.";
/** As IMPORT_DONE_SOME_REFUSED for exactly 1 row taken: {0} where it went. */
export const IMPORT_DONE_SOME_REFUSED_ONE = "Added 1 item to {0}.";
/** As IMPORT_DONE_SOME_REFUSED when the server took no row: {0} where they were to go. */
export const IMPORT_DONE_NONE_ADDED = "No items were added to {0}.";
/** Follows one of the three lines above: {0} the rows the server did not take (2 or more), {1} the file's name or "the CSV file". */
export const IMPORT_REFUSED_ROWS = "The server didn't accept {0} rows. Add them by hand from {1} if you need them, then delete {1} and empty your trash.";
/** As IMPORT_REFUSED_ROWS for exactly 1 row: {0} the file's name or "the CSV file". */
export const IMPORT_REFUSED_ROWS_ONE = "The server didn't accept 1 row. Add it by hand from {0} if you need it, then delete {0} and empty your trash.";
/** The intro over the names of the rows the server did not take, on the finished screen only. */
export const IMPORT_REFUSED_BUCKET = "Not imported:";
/** The session ended before two-factor sign-in was turned off (nothing changed). */
export const TOTP_OFF_SESSION_ENDED = "Your session ended, so two-step sign-in is still on. Sign in again, then turn it off.";
/** The two-factor card, when the session ended as two-step sign-in was being set up. */
export const TOTP_SETUP_SESSION_ENDED = "Your session ended before two-step sign-in was set up. Sign in again, then turn it on.";
/** The two-factor card, when setting it up got no answer or a server error: nothing is set up yet. */
export const TOTP_SETUP_UNKNOWN = "The server didn't answer, so two-step sign-in isn't set up. Try again.";
/**
 * PLACEHOLDER: the two-factor card, when the server's setup named another account or another product than this one in
 * the label an authenticator app files the key under: nothing of it was shown, and two-step sign-in is not set up.
 */
export const TOTP_SETUP_NOT_THIS_ACCOUNT = "The server's answer couldn't be used: it didn't name this account, so nothing of it is shown and two-step sign-in isn't set up.";
/** No answer, or a 5xx: it may or may not be off. */
export const TOTP_OFF_UNKNOWN = "The server didn't answer, so andvari can't tell whether two-step sign-in is off. Reload this page to see.";

/** §5.3's "no personal vault" anomaly (a withheld or unopenable personal wrap); there is no question. */
export const NO_PERSONAL_VAULT = "The server didn't send your personal vault this time, or sent one andvari can't open. Until it does, choose a vault each time you save or import. If this keeps happening, tell the person who runs this server.";

/** §3.9 "Member lists": a member whose log key is not a current contact's key here (the design's own words). */
export const ROSTER_UNVERIFIED = "unverified member (as the server names them)";
/** §3.9, FC-10: an item head mentioned history the server has not shown (the design's own words). */
export const ROSTER_MAY_BE_INCOMPLETE = "This list may be incomplete. An item mentions history the server hasn't shown.";
/** This browser holds no verified history for the vault yet, so it shows no members. */
export const ROSTER_NONE = "andvari hasn't checked this vault's history yet, so it can't show who is in it.";
/** The log does not verify now; the list is the last one this browser verified. */
export const ROSTER_STALE = "andvari can't verify this shared vault right now. These are the members it last verified.";
/**
 * The status line of the members panel of a shared vault that is frozen in this browser because the server's record of it
 * contradicts itself; it shows in place of ROSTER_STALE and tells the person that andvari has stopped for good.
 */
export const ROSTER_FROZEN = "The server's record of this vault contradicts itself, so andvari has stopped checking and changing it in this browser, for good. These are the members andvari last checked.";
/** The incoming-offer card; the offer is the owner's signed log entry (§3.5). {0} the owner's label. */
export const OFFER_SIGNED = "The offer is signed by {0} in this vault's history. As its owner you would manage its members, and only you could rename it, hand it over or delete it.";
/** The generator over an existing password asks first ("tap" said nothing to a mouse or a keyboard). */
export const GENERATE_REPLACE_ASK = "This replaces the current password. To go ahead, choose Replace. To keep it, change the field instead.";

/** The generate offer: said once the offer's save of the new password reached the server. */
export const GENERATE_SAVED_SITE_STEP = "The new password is saved. Now change it on the site. If the site doesn't take it, the old one is in this item's earlier versions.";
/** The generate offer: after the save's own waiting line, where the waiting save is kept in this browser's offline copy. */
export const GENERATE_WAITING_SITE_STEP = "Now change it on the site.";
/** The save's own waiting line: a change saved in this browser's offline copy, not sent yet (the list's "pending sync" tag says it too). */
export const SAVED_HERE_WAITING = "Saved on this device \u{2014} waiting to sync when you reconnect";
/** The generate offer, as a vault notice: its save was applied after the person left the login. {0} the login's stored name. */
export const GENERATE_SAVED_ELSEWHERE = "The new password for \u{201c}{0}\u{201d} is saved. Now change it on the site. If the site doesn't take it, the old one is in that item's earlier versions.";
/** The same, for a login whose stored name is blank. */
export const GENERATE_SAVED_ELSEWHERE_UNNAMED = "The new password for a login with no name is saved. Now change it on the site. If the site doesn't take it, the old one is in that item's earlier versions.";
/** At the next unlock, once: a lock closed the editor of an existing item that held unsaved work. {0} the item's name. */
export const LOCK_CLOSED_EDIT = "andvari locked while you were editing \u{201c}{0}\u{201d}, so the changes you hadn't saved weren't kept.";
/** One edit: the same, told from the record at rest (after a reload), which never keeps the item's name. */
export const LOCK_CLOSED_EDIT_AT_REST_ONE = "Before andvari was last closed, it locked while you were editing an item, so the changes you hadn't saved weren't kept. This device no longer knows which item it was.";
/** More than one edit, told from the record at rest: {0} the count. */
export const LOCK_CLOSED_EDIT_AT_REST = "Before andvari was last closed, it locked while you were editing {0} items, so the changes you hadn't saved weren't kept. This device no longer knows which items they were.";
/** A lock closed the editor of a new item that held something; a new item is never named. */
export const LOCK_CLOSED_NEW_ITEM = "andvari locked while you were adding an item, so it wasn't saved.";
/** More than one new item: {0} the count. */
export const LOCK_CLOSED_NEW_ITEMS = "andvari locked while you were adding {0} items, so they weren't saved.";

/** A save refused for the vault owner's quota (`quota_exceeded`): core AppCopy's OWNER_OUT_OF_SPACE, byte for byte. */
export const OWNER_OUT_OF_SPACE = "This vault's owner is out of space on this server.";
/** Under OWNER_OUT_OF_SPACE when this account owns the vault (the personal vault included). */
export const OWNER_OUT_OF_SPACE_YOURS = "This wasn't saved. You own this vault: to make room, delete items you no longer need and then delete them forever from the trash, or ask the operator for more space.";
/** Under OWNER_OUT_OF_SPACE when someone else owns the vault. */
export const OWNER_OUT_OF_SPACE_THEIRS = "This wasn't saved. Ask the vault's owner to free up space.";
/**
 * VaultKeyNotVerifiedError's message (vault/account.ts), shown where a save, a move or an import into a
 * shared vault this account may not write to is refused (the editor's and the import's error lines). The old text named
 * a "Shared vaults" review that no longer exists.
 */
export const VAULT_KEY_NOT_VERIFIED = "This wasn't saved. andvari can't confirm that you may change this shared vault, so it's read-only in this browser.";
/**
 * A lock or a sign-out overtook work still on its way (a save, the rest of an import, an
 * upload, a password change, a kit rotation): the unlock card or the first screen, under its other notices.
 */
export const LOCK_INTERRUPTED_WORK =
  "andvari locked while a change was still being sent, so it may not have reached the server. After you unlock, check your last change, and make it again if it's missing.";
/**
 * A sync answer said the personal vault was removed; nothing was changed. The vault's notice
 * area, in the vault list.
 */
export const PERSONAL_REMOVAL_REFUSED =
  "The server said you were removed from your personal vault. andvari ignored that: nobody else is in your personal vault, so nobody can remove you from it. Your items stay, and your changes are still saved. If this keeps happening, the server may be misbehaving.";

/** §3.13 (T-R6): the remove dialog, in the design's own words. */
export const REMOVE_MEMBER_DOES_NOT = "Removing someone stops the server from giving them this vault. It doesn't change the vault's key: if they kept a copy and the server helps them, they could still read and change what's in it. To be sure, move everything to a new vault.";
/** The incoming-offer card's title. {0} the vault's name. */
export const OFFER_IN_TITLE = "Become the owner of “{0}”?";
/** The incoming-offer card's first line. {0} the owner's label, {1} the vault's name. */
export const OFFER_IN_BODY = "{0} asked you to take over “{1}”.";
/** How long the offer stands, which the card never said. {0} the day the offer ends. */
export const OFFER_IN_UNTIL = "You can accept until {0}.";
/** The incoming-offer card's buttons, and the accept button while it runs. */
export const OFFER_IN_ACCEPT = "Become the owner";
export const OFFER_IN_ACCEPTING = "Taking over…";
export const OFFER_IN_DECLINE = "Decline";
/** The owner's name when this browser's verified list has no owner row to name them. */
export const OFFER_IN_OWNER_UNKNOWN = "The vault's owner";

/** The owner's vault settings, after the person an ownership offer was made to refused it (their signed `cancel`, §3.3). {0} their name, {1} the vault's name. */
export const OFFER_REFUSED = "{0} declined to take over “{1}”. You're still the owner.";
/** The confirming step of a role change (the drop-down alone signs nothing). {0} the member's name, {1} the new role. */
export const ROLE_CHANGE_ASK = "Make {0} a {1}?";
/** What a reader and a writer may do, under ROLE_CHANGE_ASK. */
export const ROLE_CHANGE_READER = "A reader can see the items in this vault but can't change them.";
export const ROLE_CHANGE_WRITER = "A writer can add, change and delete the items in this vault.";
/** The confirming button, and while it runs. */
export const ROLE_CHANGE_CONFIRM = "Change role";
export const ROLE_CHANGE_RUNNING = "Changing…";
/** The note after deleting a vault that had no other members. {0} the vault's name, {1} the day it can be restored until. */
export const DELETED_NOTE_ALONE = "“{0}” is deleted. You can restore it until {1} (the trash icon above).";
/**
 * PLACEHOLDER: the note after deleting a vault where the server did not serve the day until which it can be restored
 * (an older server). {0} the vault's name. Must say: it is deleted; members lost access at once; it can be restored
 * from the list of deleted vaults (the trash icon above), which shows until when. Must not name a day.
 */
export const DELETED_NOTE_NO_DAY = "“{0}” is deleted. Members lost access immediately. You can restore it from your deleted vaults (the trash icon above), which show until when.";
/** PLACEHOLDER: the same for a vault that had no other members. {0} the vault's name. Must not name a day. */
export const DELETED_NOTE_ALONE_NO_DAY = "“{0}” is deleted. You can restore it from your deleted vaults (the trash icon above), which show until when.";

// ---- What the save screen says when a save could not be made (the 2026-11-16 walk) ----

/**
 * The one-time question after the first unlock. The web ships no offline app shell: the page itself comes
 * from the server, so the copy serves only a tab that is already open, and a reload without the server cannot load.
 */
export const OFFLINE_COPY_OFFER = "Keep an encrypted offline copy of your vault on this device? It is made the next time you unlock or sign in here; from then on, a tab you already have open can unlock it even when the server can't be reached. A reload or a fresh tab still needs the server: without it, the page itself can't load.";
/**
 * The vault opened from this browser's offline copy while the server can't be reached (spec 02 §8), above
 * every view until a sync reaches the server.
 */
export const OFFLINE_OPENED = "You opened this browser's offline copy, because the server can't be reached. Items you save wait here and are sent when it can be. Sharing, Settings, the trash and earlier versions need the server, and say so if you try them now.";
/** The top bar's retry while the vault is the offline copy (in place of "Sync now"). */
export const OFFLINE_TRY_SERVER = "Try the server again";
/**
 * Approved wording: Settings → Offline copy, when this browser could not open or keep its offline copy up to date this
 * session: the copy is kept in the browser as it was, with any changes in it that have not reached the server, and is
 * not used until it can be opened again.
 */
export const OFFLINE_COPY_KEPT_NOT_USED = "This browser couldn't open or update its offline copy, so andvari isn't using it for now. The copy is kept here as it was, with any changes in it that haven't reached the server, and is used again once it can be opened.";
/** Settings → Offline copy, what the copy is. */
export const OFFLINE_COPY_ABOUT = "An encrypted copy of your vault kept in this browser, so you can open it in a tab you already have open, even when the server can't be reached. Only your master password can open it, and your password itself is never stored.";
/** Settings → Offline copy, what it cannot do (no offline app shell; stated by mechanism, as the web app can be installed to a home screen). */
export const OFFLINE_COPY_LIMIT = "A fresh tab still needs the server, and so does a reload: without the server the page itself can't load, so this copy keeps only a tab that is already open working, a home-screen shortcut for this site included. The andvari apps you install for your computer and phone do open offline from cold.";
/**
 * The unlock card's line when this browser holds an offline copy of the account that it cannot read (its
 * keys are not a usable set, or the browser's database does not open). In place of "Offline copy on this device — last
 * synced …", which would speak of a copy nothing here can open.
 */
export const OFFLINE_COPY_UNREADABLE = "This browser has an offline copy of your vault, but can't read it.";
/** The one line above Settings' cards that need the server, while the vault is the offline copy. */
export const OFFLINE_SETTINGS_WAIT = "The server can't be reached, so the settings below that need it can't be changed until it can.";
/** The one line at the top of Sharing, same condition. */
export const OFFLINE_SHARING_WAIT = "The server can't be reached, so vaults can't be made, shared, changed or restored until it can.";
/** The server can't be reached and this browser keeps no offline copy, so the change could not wait here. */
export const SAVE_OFFLINE_NO_COPY = "This wasn't saved. The server can't be reached, and this browser keeps no offline copy, so the change can't wait here. Try again once you're back online. To let a change wait in this browser next time, turn on Settings → Offline copy.";
/** The server can't be reached and the browser has not granted lasting storage, so a waiting change could be lost. */
export const SAVE_OFFLINE_NOT_PERSISTENT = "This wasn't saved. The server can't be reached, and this browser hasn't allowed andvari to keep data for good, so a change waiting here could be lost. Try again once you're back online.";
/** Files go up only while the server answers. */
export const SAVE_OFFLINE_ATTACHMENTS = "This wasn't saved: attachments need a connection to the server. Try again when you're online, or save without the attachment for now.";
/** After an anomaly the personal vault is named but its key isn't held here. */
export const SAVE_VAULT_NOT_OPEN = "This wasn't saved. This browser can't open your personal vault right now. Choose a shared vault for this item, or lock and unlock to try again.";

// ---- The holding area's copy-out (design §3.8, §3.12: "items can still be copied out") ----

/** The button on a vault in "Recently removed". */
export const HELD_COPY = "Copy its items to your personal vault";
/**
 * The holding area's line for a vault this account deleted itself (design §3.8 keeps its copy too, once the
 * deletion is verified; it is listed here once it can no longer be restored). {0} the day the copy leaves this device.
 */
export const HELD_DELETED_BY_ME = "you deleted it · kept sealed until {0}";
/** Under it, before copying: what happens to attachments. */
export const HELD_COPY_ATTACHMENTS = "Attachments are copied only if the server still sends them to this browser, which it usually doesn't once you've lost the vault.";
/** Done. {0} the count with its noun ("1 item", "3 items"), as for every count below. */
export const HELD_COPIED = "Copied {0} to your personal vault.";
/** After HELD_COPIED, attachments left out. {0} the count ("1 attachment"). */
export const HELD_COPIED_NO_FILES = "Not copied: {0}, which the server no longer sends to this browser.";
/** After HELD_COPIED, items that could not be opened. {0} the count ("1 item"). */
export const HELD_COPIED_UNREADABLE = "Not copied: {0} that this browser can't open.";
/**
 * The intro of "Recently removed", above its list. A vault added back
 * comes back only once the person accepts, and an item deleted or moved in the vault meanwhile can stay out.
 */
export const HELD_INTRO = "Vaults this account lost access to. A sealed copy is kept on this device for a while in case of a mistake. If the vault is restored, or you are added again and accept, its items come back with your unsynced edits; an item deleted or moved in the vault meanwhile can stay out.";
/** A held vault whose key this browser no longer holds (kept before the key was), so nothing can be copied out. */
export const HELD_NO_KEY = "This browser no longer has this vault's key, so its items can't be copied out here.";
/**
 * Core AppCopy.HELD_ADDED_AGAIN, byte
 * for byte, "this device" included: the line of a vault in "Recently removed" while this browser shows an invitation
 * to it that its person can answer, so the copy is closed. {0} the vault's name as the invitation names it, {1} the day
 * the copy leaves this device. Filled by {@link heldAddedAgainLine}.
 */
export const HELD_ADDED_AGAIN = "You were added to “{0}” again. Until you answer, this device can't open the copy it kept. Accept before {1} to get it back, or decline to open the copy again. On that day it goes from this device.";
/**
 * The plain words that stand in {@link HELD_ADDED_AGAIN} where the invitation names no vault, without the sentence's
 * quotes: the words the phone and the computer use there (core ContentCopy.heldLine).
 */
export const HELD_ADDED_AGAIN_NO_NAME = "a vault";
/**
 * {@link HELD_ADDED_AGAIN} filled with [vaultName] and [day] in one pass, as plain text. With no name ("" or none) the
 * sentence's quoted slot gives way to {@link HELD_ADDED_AGAIN_NO_NAME}, as on the phone and the computer.
 */
export function heldAddedAgainLine(vaultName: string | undefined, day: string): string {
  if (vaultName === undefined || vaultName === "") return fill(HELD_ADDED_AGAIN.replace("“{0}”", "{0}"), HELD_ADDED_AGAIN_NO_NAME, day);
  return fill(HELD_ADDED_AGAIN, vaultName, day);
}
/**
 * Approved wording: the line of a copy kept in this browser (a vault in "Recently removed", or items set aside) while it holds
 * changes not saved elsewhere, in place of the line with the day it leaves (core CopyKey.HELD_KEPT_UNSAVED). Such a copy
 * has no end date. Must say: the copy stays in this browser while it holds changes not saved elsewhere, and goes once
 * they are saved elsewhere or the person removes it.
 */
export const HELD_KEPT_UNSAVED = "This copy stays in this browser while it holds changes that aren't saved anywhere else. It goes once they're saved elsewhere, or when you remove it.";
/**
 * PLACEHOLDER: copying a held vault's items into the personal vault refused because the
 * person's account is out of space. Never OWNER_OUT_OF_SPACE's "this vault's owner": the held vault may be someone else's.
 */
export const HELD_COPY_OUT_OF_SPACE = "Not copied: your account is out of space on this server. To make room, delete items you no longer need and then delete them forever from the trash, or ask the operator for more space.";
/** The design's own words (§3.8, spec 02 §10.6; core AppCopy.REMOVE_FROM_THIS_DEVICE): the person drops a held copy. */
export const REMOVE_FROM_THIS_DEVICE = "Remove from this device";
/** The confirmation before REMOVE_FROM_THIS_DEVICE on a vault in "Recently removed". {0} the vault's name. */
export const HELD_REMOVE_CONFIRM = "Remove this browser's copy of “{0}”? Any changes to it that were never sent are lost with it. Nothing is sent to the server.";

// ---- "Move everything to a new vault" (design §3.13) ----

/** §3.13: the action's name, in the design's own words (core AppCopy MOVE_EVERYTHING). The button that opens it and the one that runs it. */
export const MOVE_EVERYTHING = "Move everything to a new vault";
/** §3.6, T2-R-k: the copy dialog on a frozen or failed vault, in the design's own words (core AppCopy CHECK_WHAT_YOU_COPY). */
export const CHECK_WHAT_YOU_COPY = "Items in this vault may have been changed by someone the server let in. Check what you copy.";
/** What the move does, on a vault in good standing. {0} the old vault's name. */
export const MOVE_INTRO = "andvari makes a new vault with a new key, copies every item into it, adds the people below to it with the same role, and then deletes “{0}”. Each of them is asked to accept the new vault. Until the move ends, everything stays in “{0}” as well.";
/** What the move does on a frozen or failed vault (§3.13, FS-R3). {0} the old vault's name. */
export const MOVE_INTRO_STAYS = "andvari makes a new vault and copies every item into it. “{0}” stays as it is. This browser can't be sure who's still a member, so only the people you tick are added.";
/** What does not move, on a vault in good standing. {0} the old vault's name. */
export const MOVE_NOT_MOVED = "Only the items move. Items in the trash and earlier versions of items stay with “{0}”, and go when it is erased for good.";
/** What does not move, on a frozen or failed vault, which stays. {0} the old vault's name. */
export const MOVE_NOT_MOVED_STAYS = "Only the items move. Items in the trash and earlier versions of items stay in “{0}”.";
/** The move opened from the remove dialog. {0} the old vault's name, {1} the member's name (the entry numbers its slots across all three lines). */
export const MOVE_REMOVING = "{1} is removed from “{0}” first, and isn't added to the new vault.";
/** The new vault's name field. */
export const MOVE_NAME = "Name of the new vault";
/** The old vault has no other member to add. */
export const MOVE_NOBODY = "Nobody else is in this vault.";
/** Beside a member this browser can't add (not a current contact here, or codes never compared). */
export const MOVE_CANNOT_ADD = "This browser can't add them.";
/** Why the old vault will be kept when someone can't be added. {0} the old vault's name. */
export const MOVE_KEEPS_OLD = "Because not everyone can be added from this browser, “{0}” won't be deleted. Add them to the new vault from another of your devices, then delete “{0}” yourself.";
/** The old vault kept because someone holds the new vault's key who isn't in the move. {0} the old vault's name. */
export const MOVE_KEPT_MEMBERS_DIFFER = "Someone who isn't part of this move can open the new vault, so “{0}” won't be deleted.";
/** Items changed in the old vault while the move ran. {0} the count ("1 item"), {1} the old vault's name. */
export const MOVE_CHANGED_MEANWHILE = "{0} in “{1}” changed after being copied, so “{1}” wasn't deleted. Check the new vault, then delete “{1}” when you no longer need it.";
/**
 * PLACEHOLDER: every check passed but the old vault's history moved on before its deletion was signed (a member left,
 * another change): nothing was signed, and no item count is said. {1} the old vault's name ({0} unused).
 */
export const MOVE_CHANGED_MOVED_ON = "“{1}” changed while the move ran, so it won't be deleted. Move everything again to finish, or check the new vault against it and delete “{1}” yourself.";
/**
 * PLACEHOLDER: every check passed, and the server refused the old vault's deletion because an item in it was saved,
 * changed, put in the trash or restored after the move's last read of it (another member, or another device). Nothing
 * was deleted. {1} the old vault's name ({0} unused). Must say: something in the old vault changed after it was
 * copied, so it won't be deleted; moving everything again brings over what changed, or the person checks the new vault
 * against it and deletes the old one themselves. Must not give a count of items (none is known), nor say who changed it.
 */
export const MOVE_CHANGED_AFTER_READ = "Something in “{1}” changed after it was copied, so it won't be deleted. Move everything again to bring that over, or check the new vault against it and delete “{1}” yourself.";
/** A stopped earlier move's new vault was replaced and deleted. {0} that vault's name. */
export const MOVE_DISCARDED = "The new vault an earlier, stopped move made, “{0}”, held only copies and someone who isn't part of this move could open it, so it was deleted and this move made a fresh one.";
/**
 * As MOVE_DISCARDED, when the fresh vault has the same name as the one deleted (finishing a move keeps
 * its name), so the note does not read as "everything is in “X”" and "“X” was deleted" at once. {0} the name both share.
 */
export const MOVE_DISCARDED_SAME_NAME = "The “{0}” an earlier, stopped move made held only copies and someone who isn't part of this move could open it, so that one was deleted and this move made a new “{0}”.";
/**
 * PLACEHOLDER (design §3.13): as MOVE_DISCARDED, said when the move stopped before it made its
 * own new vault (the half-made one is dealt with before anything is copied). {0} that vault's name. Must not say this
 * move made a fresh one.
 */
export const MOVE_DISCARDED_BEFORE_START = "The new vault an earlier, stopped move made, “{0}”, held only copies and someone who isn't part of this move could open it, so it was deleted.";
/** As above, when that delete didn't go through. {0} that vault's name. */
export const MOVE_DISCARD_FAILED = "The new vault an earlier, stopped move made, “{0}”, holds only copies and someone who isn't part of this move can open it. It couldn't be deleted just now. Delete it yourself.";
/** Items this browser can't read, so can't copy. {0} the count ("1 item"), {1} the old vault's name. */
export const MOVE_UNCOPYABLE = "This browser can't read {0} in “{1}”. Those aren't copied, so “{1}” won't be deleted.";
/** The progress line. {0} items copied, {1} all of them. */
export const MOVE_PROGRESS = "Copying {0} of {1}…";
/** A move this session started and that stopped. {0} the new vault's name, {1} the count copied so far ("1 item"). */
export const MOVE_RESUME = "A move into “{0}” stopped after copying {1}. Moving everything again carries on from there.";
/** The move stopped before anything was made. {0} the old vault's name. */
export const MOVE_STOPPED_START = "Nothing was moved, and “{0}” wasn't changed.";
/** Stopped while copying. {0} copied, {1} all with its noun ("7 items"), {2} the new vault's name, {3} the old vault's name. */
export const MOVE_STOPPED_COPY = "The move stopped after copying {0} of {1} into “{2}”. Everything is still in “{3}”, which wasn't changed. Move everything again to carry on from there.";
/** Stopped while adding members. {2} the new vault's name, {3} the old vault's name. */
export const MOVE_STOPPED_ADD = "Every item is in “{2}”, but not everyone has been added to it yet. “{3}” wasn't changed. Move everything again to carry on from there.";
/** Stopped at the last step. {2} the new vault's name, {3} the old vault's name. */
export const MOVE_STOPPED_DELETE = "Everything is in “{2}” and everyone has been added, but “{3}” couldn't be deleted. Move everything again to delete it.";
/**
 * Stopped at the last step because the server never answered the old vault's delete (signed, held, not known
 * to be stored; design §3.13: never "kept", never "deleted"). {2} the new vault's name, {3} the
 * old vault's name.
 */
export const MOVE_STOPPED_DELETE_HELD = "Everything is in “{2}” and everyone is added. The deletion of “{3}” is signed and waiting for the server, and it can't be taken back. Finish the move to complete it.";
/**
 * PLACEHOLDER: the same stop, when the server's own complete answer said it stored the old vault's deletion and this
 * browser couldn't read it back yet. {2} the new vault's name, {3} the old vault's name.
 */
export const MOVE_STOPPED_DELETE_STORED = "Everything is in “{2}” and everyone is added. The server stored the deletion of “{3}”, but this browser couldn't read it back yet. Finish the move to complete it.";
/**
 * PLACEHOLDER: a move stopped at its first step because the removal it signs first is held (not confirmed, or stored and
 * not read back). Must not say the old vault "wasn't changed" (the removal may be stored); the line for the held change
 * follows it. {0} the old vault's name.
 */
export const MOVE_STOPPED_REMOVE_HELD = "Nothing was moved out of “{0}” yet.";
/**
 * PLACEHOLDER: a move stopped at the step that adds the members because the last addition is held (not confirmed, or
 * stored and not read back). Must not say "not everyone has been added" (that addition may be stored); the line for the
 * held change follows it. {2} the new vault's name, {3} the old vault's name.
 */
export const MOVE_STOPPED_ADD_HELD = "Every item is in “{2}”, and “{3}” wasn't changed. Move everything again to carry on from there.";
/**
 * PLACEHOLDER (section on "wasn't changed", 2026-11-18): the move stopped before anything was copied, after the server
 * stored the removal it signs first. Must not say the old vault "wasn't changed" (the removal changed who is in it);
 * must say nothing was moved and every item is still there. {0} the old vault's name.
 */
export const MOVE_STOPPED_START_REMOVED = "Nothing was moved yet, and every item is still in “{0}”. The person you removed is out of it.";
/**
 * PLACEHOLDER: as MOVE_STOPPED_COPY, after the server stored the removal the move signed first. Must not say "wasn't
 * changed". {0} copied, {1} all with its noun, {2} the new vault's name, {3} the old vault's name.
 */
export const MOVE_STOPPED_COPY_REMOVED = "The move stopped after copying {0} of {1} into “{2}”. Every item is still in “{3}”, and the person you removed is out of it. Move everything again to carry on from there.";
/**
 * PLACEHOLDER: as MOVE_STOPPED_ADD, after the server stored the removal the move signed first. Must not say "wasn't
 * changed". {2} the new vault's name, {3} the old vault's name.
 */
export const MOVE_STOPPED_ADD_REMOVED = "Every item is in “{2}”, but not everyone has been added to it yet. Every item is still in “{3}” too, and the person you removed is out of it. Move everything again to carry on from there.";
/**
 * PLACEHOLDER: as MOVE_STOPPED_ADD_HELD, after the server stored the removal the move signed first. Must not say
 * "wasn't changed" nor "not everyone has been added"; the held change's own line follows. {2} the new vault's name,
 * {3} the old vault's name.
 */
export const MOVE_STOPPED_ADD_HELD_REMOVED = "Every item is in “{2}”, and every item is still in “{3}” too. Move everything again to carry on from there.";
/**
 * PLACEHOLDER (a notice; spec 03 §5): a change of this browser was saved over an item that had been deleted elsewhere
 * (another device, or another member), and the server brought the item back with this change (an edit beats a
 * deletion). {0} the item's name, {1} the vault's name. Must say: this change brought the item back; it had been
 * deleted elsewhere; it is back, with this change, and nothing else was copied. Must not call it a conflict copy, nor
 * say who deleted it.
 */
export const ITEM_BROUGHT_BACK = "Your change to “{0}” in “{1}” brought it back: it had been deleted elsewhere. It's back with your change, and no copy was made.";
/**
 * Approved wording: ITEM_BROUGHT_BACK for exactly one change whose item this browser cannot name (it is not in the vault as
 * held here). {0} the vault's name. Must say: one of your changes in that vault brought back an item that had been
 * deleted elsewhere; it is back with your change, and no copy was made. Must not count it as "1 of your changes".
 */
export const ITEM_BROUGHT_BACK_UNNAMED = "One of your changes in “{0}” brought back an item that had been deleted elsewhere. It's back with your change, and no copy was made.";
/** PLACEHOLDER: the same for several items of one vault. {0} how many, {1} the vault's name. */
export const ITEM_BROUGHT_BACK_MANY = "{0} of your changes in “{1}” brought back items that had been deleted elsewhere. They're back with your changes, and no copies were made.";
// A delete made in this browser that the server refused, as the item had been changed elsewhere first (notice kind
// `item-delete-refused`): approved wording, byte for byte as core's HouseholdCopy holds each form under the same name.
// {0}: the item's name, the vault's name, or the count; where a form names a vault after an item's name or a count, {1}
// is the vault's name. The forms without a vault are for a vault whose name is blank. noticeBody picks one as core's
// itemDeleteRefusedNotice does.
/** One item, named, in the vault {1}. */
export const ITEM_DELETE_REFUSED_ONE = "“{0}” in “{1}” wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone.";
/** One item whose name is not known, in the vault {0}. */
export const ITEM_DELETE_REFUSED_UNNAMED = "An item in “{0}” wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone.";
/** {0} items in the vault {1}. */
export const ITEM_DELETE_REFUSED_MANY = "{0} items in “{1}” weren't deleted: they had been changed elsewhere. They're back with those changes. Delete them again if you still want them gone.";
/** One item, named, in a vault with no name to show. */
export const ITEM_DELETE_REFUSED_ONE_NO_VAULT_NAME = "“{0}” wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone.";
/** One item whose name is not known, in a vault with no name to show. */
export const ITEM_DELETE_REFUSED_UNNAMED_NO_VAULT_NAME = "An item wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone.";
/** {0} items in a vault with no name to show. */
export const ITEM_DELETE_REFUSED_MANY_NO_VAULT_NAME = "{0} items weren't deleted: they had been changed elsewhere. They're back with those changes. Delete them again if you still want them gone.";
/**
 * Approved wording: after a restore from the trash that left out the one file the item named (the server no longer held
 * it: an item deleted on an older server lost its files at the delete). {0} the item's name.
 */
export const TRASH_RESTORE_FILE_LEFT_OUT = "Restored “{0}” without its attached file: it was removed when the item was deleted.";
/**
 * Approved wording: the same after every other restore from the trash that left one or more files out. {0} the item's
 * name, {1} how many files were left out.
 */
export const TRASH_RESTORE_FILES_LEFT_OUT = "Restored “{0}” without {1} of its attached files: they were removed when the item was deleted.";
/**
 * The line after a restore from the trash of the item named [name], which named [filesNamed] files, of which
 * [filesLeftOut] were left out; null when none was left out. The one-file form only where the item named one file and
 * it was left out.
 */
export function trashRestoreLeftOutText(name: string, filesNamed: number, filesLeftOut: number): string | null {
  if (filesLeftOut < 1) return null;
  if (filesNamed === 1 && filesLeftOut === 1) return fill(TRASH_RESTORE_FILE_LEFT_OUT, name);
  return fill(TRASH_RESTORE_FILES_LEFT_OUT, name, String(filesLeftOut));
}
/**
 * Approved wording: after a restore of an earlier version that left out the one file the version named (the server no
 * longer held it). {0} the item's name.
 */
export const VERSION_RESTORE_FILE_LEFT_OUT = "Restored that version of “{0}” without its attached file: the server no longer holds it for you.";
/**
 * Approved wording: the same after every other restore of an earlier version that left one or more files out. {0} the
 * item's name, {1} how many files were left out.
 */
export const VERSION_RESTORE_FILES_LEFT_OUT = "Restored that version of “{0}” without {1} of its attached files: the server no longer holds them for you.";
/**
 * The line after a restore of an earlier version of the item named [name], which named [filesNamed] files, of which
 * [filesLeftOut] were left out; null when none was left out. The one-file form only where the version named one file
 * and it was left out.
 */
export function versionRestoreLeftOutText(name: string, filesNamed: number, filesLeftOut: number): string | null {
  if (filesLeftOut < 1) return null;
  if (filesNamed === 1 && filesLeftOut === 1) return fill(VERSION_RESTORE_FILE_LEFT_OUT, name);
  return fill(VERSION_RESTORE_FILES_LEFT_OUT, name, String(filesLeftOut));
}
// A conflict copy of an item with files waits in this browser ("conflict-copy-waits"). An opening chosen by the copy's
// road (the other change from a push answer, or a flagged row), then a closing chosen by where it waits (with the
// offline copy: the device forms; memory only: the tab forms), joined by one space.
/** The waiting notice's opening for a copy of the other change (push road,ONE): {0} the item, {1} the vault. */
export const COPY_WAITS_ONE = "“{0}” in “{1}” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy.";
/** The waiting notice's opening for a copy of the other change (push road,UNNAMED): {0} the vault. */
export const COPY_WAITS_UNNAMED = "An item in “{0}” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy.";
/** The waiting notice's opening for a copy of the other change (push road,MANY): {0} how many, {1} the vault. */
export const COPY_WAITS_MANY = "{0} items in “{1}” were also changed elsewhere. Your changes are saved, and andvari is saving the other changes as copies.";
/** The waiting notice's opening for a copy of a flagged row (ONE): {0} the item, {1} the vault. */
export const COPY_WAITS_FLAGGED_ONE = "“{0}” in “{1}” was changed in two places, so andvari is saving a copy of it.";
/** The waiting notice's opening for a copy of a flagged row (UNNAMED): {0} the vault. */
export const COPY_WAITS_FLAGGED_UNNAMED = "An item in “{0}” was changed in two places, so andvari is saving a copy of it.";
/** The waiting notice's opening for a copy of a flagged row (MANY): {0} how many, {1} the vault. */
export const COPY_WAITS_FLAGGED_MANY = "{0} items in “{1}” were changed in two places, so andvari is saving copies of them.";
/** The waiting notice's closing with the offline copy: the tail for one copy. */
export const COPY_WAITS_DEVICE_ONE = "The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent.";
/** The waiting notice's closing with the offline copy: the tail for several copies. */
export const COPY_WAITS_DEVICE_MANY = "The server hasn't taken them yet: they're kept on this device, and andvari keeps trying to send them. Stay signed in on this device until they're sent.";
/** The waiting notice's closing in this tab's memory only: the tail for one copy. */
export const COPY_WAITS_TAB_ONE = "The server hasn't taken the copy yet: it's kept in this tab, and andvari keeps trying to send it. Keep this tab open, and keep andvari unlocked and signed in, until it's sent.";
/** The waiting notice's closing in this tab's memory only: the tail for several copies. */
export const COPY_WAITS_TAB_MANY = "The server hasn't taken them yet: they're kept in this tab, and andvari keeps trying to send them. Keep this tab open, and keep andvari unlocked and signed in, until they're sent.";
// A conflict copy landed without some of its files ("conflict-copy-files-left-out"), said once per copy. The push road's
// lines as written; an item whose name is not known, and the flagged road, swap the part that names the item. {0} the
// item, {1} the file's name (ONE) or the count, {2} and {3} names in curly quotes joined as “a”, “b” and “c”.
/** Left out because the server no longer holds them (ONE, file name known). */
export const COPY_GONE_ONE = "The copy of the change made elsewhere to “{0}” is saved, but its attached file “{1}” was left out: the server no longer holds it for you.";
/** Left out because the server no longer holds them (ONE, no file name). */
export const COPY_GONE_ONE_UNNAMED = "The copy of the change made elsewhere to “{0}” is saved, but 1 attached file was left out: the server no longer holds it for you.";
/** Left out because the server no longer holds them (MANY, every file name known). */
export const COPY_GONE_MANY = "The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out because the server no longer holds them for you: {2}.";
/** Left out because the server no longer holds them (MANY, not every name known). */
export const COPY_GONE_MANY_UNNAMED = "The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out: the server no longer holds them for you.";
/** Left out because they would not open (ONE, file name known). */
export const COPY_UNOPENED_ONE = "The copy of the change made elsewhere to “{0}” is saved, but its attached file “{1}” was left out: andvari couldn't open it.";
/** Left out because they would not open (ONE, no file name). */
export const COPY_UNOPENED_ONE_UNNAMED = "The copy of the change made elsewhere to “{0}” is saved, but 1 attached file was left out: andvari couldn't open it.";
/** Left out because they would not open (MANY, every name known). */
export const COPY_UNOPENED_MANY = "The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out because andvari couldn't open them: {2}.";
/** Left out because they would not open (MANY, not every name known). */
export const COPY_UNOPENED_MANY_UNNAMED = "The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out: andvari couldn't open them.";
/** Left out for both reasons (every file name known): {2} the names the server no longer holds, {3} those that would not open. */
export const COPY_JOINED = "The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out. The server no longer holds {2} for you, and andvari couldn't open {3}.";
/** Left out for both reasons (not every name known). */
export const COPY_JOINED_UNNAMED = "The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out: the server no longer holds some for you, and andvari couldn't open the rest.";
/** The left-out notice:the part of each push-road form that names the item. */
export const COPY_LEFT_OUT_PREFIX = "The copy of the change made elsewhere to “{0}” is saved, but";
/** The left-out notice, item name unknown: in place of COPY_LEFT_OUT_PREFIX. */
export const COPY_LEFT_OUT_PREFIX_UNKNOWN = "A copy of a change made elsewhere is saved, but";
/** The left-out notice (the flagged road): in place of COPY_LEFT_OUT_PREFIX. */
export const COPY_LEFT_OUT_PREFIX_FLAGGED = "The copy andvari made of “{0}” is saved, but";
/** The left-out notice (the flagged road, item name unknown). */
export const COPY_LEFT_OUT_PREFIX_FLAGGED_UNKNOWN = "A copy andvari made of an item is saved, but";
// A waiting copy was given up ("conflict-copy-given-up"), said once per copy, by road.
/** The given-up notice on the push road (READER-ONLY, or the held copy can't be read, ONE): {0} the item. */
export const COPY_GIVEN_UP_ONE = "andvari couldn't save the copy of the change made elsewhere to “{0}”. That change is still in the item's history in the web vault and the andvari apps.";
/** The given-up notice on the push road (READER-ONLY/UNREADABLE, MANY): {0} how many. */
export const COPY_GIVEN_UP_MANY = "andvari couldn't save the copies of {0} changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps.";
/** The given-up notice on the push road (VAULT GONE, ONE): {0} the item. */
export const COPY_GIVEN_UP_GONE_ONE = "andvari couldn't save the copy of the change made elsewhere to “{0}”: you no longer have access to the vault it was in.";
/** The given-up notice on the push road (VAULT GONE, MANY): {0} how many. */
export const COPY_GIVEN_UP_GONE_MANY = "andvari couldn't save the copies of {0} changes made elsewhere: you no longer have access to the vault they were in.";
/** The given-up notice on the push road:the part of the ONE forms that names the item. */
export const COPY_GIVEN_UP_NAMED = "the copy of the change made elsewhere to “{0}”";
/** The given-up notice on the push road (ITEM NAME UNKNOWN): in place of COPY_GIVEN_UP_NAMED. */
export const COPY_GIVEN_UP_NAMED_UNKNOWN = "a copy of a change made elsewhere";
/** The given-up notice on the push road:the reader form's pointer. */
export const COPY_GIVEN_UP_POINTER = "That change is still in the item's history in the web vault and the andvari apps.";
/** The given-up notice on the push road (ITEM NAME UNKNOWN): in place of COPY_GIVEN_UP_POINTER. */
export const COPY_GIVEN_UP_POINTER_UNKNOWN = "That change is still in its item's history in the web vault and the andvari apps.";
// A value andvari kept or moved from a conflict copy was saved over a change made elsewhere ("saved-over-change"): that
// save stands, the other value stays in the item's history, and it is never kept again. Said once per vault, by count;
// {0} the item's name as saved (its copy mark included), {1} the vault's shown name; a vault with no name to show drops it.
/** ONE, the item and the vault named. */
export const SAVED_OVER_CHANGE_ONE = "andvari saved “{0}” in “{1}” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps.";
/** ONE, the vault not named. */
export const SAVED_OVER_CHANGE_ONE_NO_VAULT = "andvari saved “{0}” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps.";
/** ONE, the item not named: {0} the vault. */
export const SAVED_OVER_CHANGE_ONE_UNNAMED = "andvari saved an item in “{0}” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps.";
/** ONE, neither named. */
export const SAVED_OVER_CHANGE_ONE_NOTHING_NAMED = "andvari saved an item over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps.";
/** MANY, the vault named: {0} how many. */
export const SAVED_OVER_CHANGE_MANY = "andvari saved {0} items in “{1}” over changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps.";
/** MANY, the vault not named: {0} how many. */
export const SAVED_OVER_CHANGE_MANY_NO_VAULT = "andvari saved {0} items over changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps.";
/** The given-up notice on the flagged road (READER-ONLY or unreadable, ONE): {0} the item. */
export const COPY_GIVEN_UP_FLAGGED_ONE = "andvari couldn't save a copy of “{0}”. Nothing is lost: the copy would only have repeated a version of “{0}” you can still see in the web vault and the andvari apps.";
/** The given-up notice on the flagged road (READER-ONLY or unreadable, MANY): {0} how many. */
export const COPY_GIVEN_UP_FLAGGED_MANY = "andvari couldn't save copies of {0} items. Nothing is lost: each copy would only have repeated a version of its item you can still see in the web vault and the andvari apps.";
/** The given-up notice on the flagged road (READER-ONLY or unreadable, ITEM NAME UNKNOWN). */
export const COPY_GIVEN_UP_FLAGGED_UNKNOWN = "andvari couldn't save a copy of an item. Nothing is lost: the copy would only have repeated a version of that item you can still see in the web vault and the andvari apps.";
/** The given-up notice on the flagged road (VAULT GONE, ONE): {0} the item. */
export const COPY_GIVEN_UP_FLAGGED_GONE_ONE = "andvari couldn't save a copy of “{0}”: you no longer have access to the vault it was in.";
/** The given-up notice on the flagged road (VAULT GONE, MANY): {0} how many. */
export const COPY_GIVEN_UP_FLAGGED_GONE_MANY = "andvari couldn't save copies of {0} items: you no longer have access to the vault they were in.";
/** The given-up notice on the flagged road (VAULT GONE), item name unknown. */
export const COPY_GIVEN_UP_FLAGGED_GONE_UNKNOWN = "andvari couldn't save a copy of an item: you no longer have access to the vault it was in.";
/** The given-up notice for a kept copy whose record no longer opens in this browser: no road, vault or item known. */
export const COPY_GIVEN_UP_UNOPENED = "andvari couldn't save a copy of an item: the copy kept on this device could no longer be opened.";
// A copy owed of a newer version held here, given up: that version stays held, marked given up, and is never sent
// again; no clear of the item's flag goes for it. Said once per copy, where it stays.
/**
 * Approved wording: in place of COPY_GIVEN_UP_FLAGGED_ONE for a copy owed of a newer version held here, given up
 * (READER-ONLY, refused for good, or unreadable), where the offline copy keeps that version: {0} the item.
 */
export const COPY_GIVEN_UP_OWED_ONE = "andvari couldn't save the newer version of “{0}” as a copy. That version stays in this browser.";
/** Approved wording: as above, MANY: {0} how many. */
export const COPY_GIVEN_UP_OWED_MANY = "andvari couldn't save the newer versions of {0} items as copies. Those versions stay in this browser.";
/** Approved wording: as above, item name unknown. */
export const COPY_GIVEN_UP_OWED_UNKNOWN = "andvari couldn't save a newer version of an item as a copy. That version stays in this browser.";
/** Approved wording: as COPY_GIVEN_UP_OWED_ONE, where the page keeps nothing at rest (no offline copy): {0} the item. */
export const COPY_GIVEN_UP_OWED_PAGE_ONE = "andvari couldn't save the newer version of “{0}” as a copy. That version is kept only in this page, so locking andvari, signing out, or closing or reloading the page removes it.";
/** Approved wording: as above, MANY: {0} how many. */
export const COPY_GIVEN_UP_OWED_PAGE_MANY = "andvari couldn't save the newer versions of {0} items as copies. Those versions are kept only in this page, so locking andvari, signing out, or closing or reloading the page removes them.";
/** Approved wording: as above, item name unknown. */
export const COPY_GIVEN_UP_OWED_PAGE_UNKNOWN = "andvari couldn't save a newer version of an item as a copy. That version is kept only in this page, so locking andvari, signing out, or closing or reloading the page removes it.";
/** The second line under the waiting notice while the copy's last refusal is quota_exceeded: the personal vault, or one this account owns. */
export const COPY_WAITS_FULL_YOURS = "The copy is waiting because you're out of space on this server. To make room, delete items you no longer need and then delete them forever from the trash, or ask the operator for more space.";
/** The second line under the waiting notice while the copy's last refusal is quota_exceeded: a vault someone else owns. */
export const COPY_WAITS_FULL_THEIRS = "The copy is waiting because the vault's owner is out of space on this server: ask them to free up space.";
/**
 * PLACEHOLDER: not everyone can be added from this browser while the old vault's deletion is already signed and waiting
 * (it cannot be taken back, and nothing else can be changed on that vault until the move is finished). {0} the old
 * vault's name. Must not say it "won't be deleted" nor "delete it yourself".
 */
export const MOVE_KEEPS_OLD_WAITING = "Not everyone can be added from this browser. The deletion of “{0}” is already signed and waiting: add them to the new vault from another of your devices, then finish the move.";
/**
 * PLACEHOLDER (design §3.13): the new vault an earlier, stopped move made was due for deletion,
 * and as read from the server it holds items that move did not make (an item someone saved there, a copy changed since,
 * an item this browser can't read, an item in its trash that isn't one of the move's copies) or a copy whose revision
 * at the server is not known, so it was NOT deleted: it stays a vault of its own. Shown after the move and, when the
 * deletion was due outside a run, as a notice. {0} its name. Must say: its name; andvari can't confirm it holds only
 * that move's copies (in the vault or its trash); it wasn't deleted and stays a vault of its own; someone who isn't
 * part of this move can open it. Must not say for certain that it holds items the move didn't make (a copy whose
 * revision isn't known is enough to keep it).
 */
export const MOVE_DISCARD_KEPT = "The new vault an earlier, stopped move made, “{0}”, may hold items that move didn't make, in it or in its trash, so it wasn't deleted. It stays a vault of its own, and someone who isn't part of this move can open it. Check what's in it, its trash too, and who's in it.";
/**
 * PLACEHOLDER (design §3.13): that vault could not be read from the server just now, so it was
 * not deleted, and what it holds is not known. andvari reads it again at its next sync and deletes it only if it holds
 * nothing but the move's copies. {0} its name. Must say: its name; not deleted; it couldn't be checked; checked again
 * later. Must not say what it holds.
 */
export const MOVE_DISCARD_UNREAD = "The new vault an earlier, stopped move made, “{0}”, couldn't be checked just now, so it wasn't deleted. andvari checks it again later and deletes it only if it holds nothing but that move's copies.";
/**
 * PLACEHOLDER: the new vault an earlier, stopped move made, read from the server, held only the move's copies, and its deletion
 * is signed and held (no answer, or the server refused it for now): it may already be stored. At the next unlock andvari
 * reads the vault again first and asks again only while it still holds nothing but those copies (otherwise it keeps it
 * and says so). {0} that vault's name. Must not say it asks again unconditionally.
 */
export const MOVE_DISCARD_WAITING = "andvari asked the server to delete “{0}”, a leftover from an earlier move that someone outside this move can open, and has no answer yet. At your next unlock it asks again, but only if the vault still holds nothing but copies.";
/**
 * PLACEHOLDER (design §3.13): said after MOVE_DISCARD_KEPT, MOVE_DISCARD_UNREAD,
 * MOVE_DISCARD_WAITING or MOVE_DISCARD_FAILED when a move that leaves people out dealt with the half-made vault of an
 * earlier, stopped run before copying anything, and that vault was not deleted: the people this move leaves out (the
 * person being removed among them) can still open it, and what is in it. {0} their names ("Carol", "Carol, Dan"),
 * {1} the vault's name, {2} the count of copies the earlier move made in it ("2 items"). Must say: they still hold it;
 * the copies in it. Must not say they can't open it.
 */
export const MOVE_DISCARD_HOLDERS = "{0} can still open “{1}” and the {2} that move copied into it.";
/** PLACEHOLDER: as MOVE_DISCARD_HOLDERS where this browser has a name for none of them. {1} and {2} as there ({0} unused). */
export const MOVE_DISCARD_HOLDERS_UNNAMED = "Someone this move leaves out can still open “{1}” and the {2} that move copied into it.";
/**
 * PLACEHOLDER: as MOVE_DISCARD_HOLDERS for a vault found as an earlier move's new vault by its own sealed description,
 * where no record of that move is kept: what is in it is not known to be that move's copies. {0} the names, {1} the
 * vault, {2} the count the read from the server just made ("3 items"): its items, the rows of its trash, and what this
 * browser cannot read. Must say: they can still open it and what is in it, that many; must not call them copies.
 */
export const MOVE_DISCARD_HOLDERS_FOUND = "{0} can still open “{1}” and the {2} in it, its trash included.";
/** PLACEHOLDER: as MOVE_DISCARD_HOLDERS_FOUND where this browser has a name for none of them ({0} unused). */
export const MOVE_DISCARD_HOLDERS_FOUND_UNNAMED = "Someone this move leaves out can still open “{1}” and the {2} in it, its trash included.";
/**
 * PLACEHOLDER: as MOVE_DISCARD_HOLDERS_FOUND where the read from the server failed: no number can be said. {0} the names,
 * {1} the vault ({2} unused). Must say they can still open it and whatever is in it.
 */
export const MOVE_DISCARD_HOLDERS_FOUND_UNREAD = "{0} can still open “{1}” and whatever is in it.";
/** PLACEHOLDER: the same where this browser has a name for none of them ({0}, {2} unused). */
export const MOVE_DISCARD_HOLDERS_FOUND_UNREAD_UNNAMED = "Someone this move leaves out can still open “{1}” and whatever is in it.";
/**
 * PLACEHOLDER: the new vault an earlier, stopped move made is, as read from the server just now, no longer among this
 * account's vaults (deleted from another device, or this account no longer holds it): nothing was deleted, and nothing
 * checks it again. {0} its name. Must not say it is checked again later, nor what it holds, nor that it was deleted.
 */
export const MOVE_DISCARD_NOT_HELD = "The new vault an earlier, stopped move made, “{0}”, is no longer among your vaults, so andvari didn't delete it.";
/**
 * A run finishing such a move stopped before it re-posted the deletion (a copy of what changed in the old vault
 * could not be made, or something is left that this browser can't settle). {2} the new vault's name, {3} the old vault's
 * name. The reason follows.
 */
export const MOVE_STOPPED_DELETE_WAITING = "The move into “{2}” isn't finished. The deletion of “{3}” is signed and waiting for the server, and it can't be taken back. Finish the move once this is sorted out:";
/**
 * A vault's name where another vault in the same list bears it too (the vault lists, the vault pickers and
 * a move's sentences). {0} the name, {1} when it was made ("November 16, 9:31 PM").
 */
export const SAME_NAME_MADE = "{0} (made {1})";
/**
 * A vault's name where another vault of the device bears it too and the made times cannot tell them apart (one is not
 * known, or two read the same minute). {0} the name, {1} its place among the vaults of that name ordered by vault id,
 * {2} how many. Approved wording.
 */
export const SAME_NAME_NTH = "{0} ({1} of {2} with this name)";
/** The Sharing list's second line for a vault whose name another vault bears too, after "shared vault · ". {0} when it was made. */
export const SAME_NAME_MADE_LINE = "made {0}";
/** {1} of SAME_NAME_MADE when the server gave no time the vault was made. */
export const SAME_NAME_UNDATED = "at a time this browser wasn't told";
/**
 * The words that mark a shared vault in a vault picker's option, drawn BEFORE the vault's label ("<these words> <label>"),
 * so that a long or turned name can never push them out of sight. Approved wording; the space
 * after it is the picker's.
 */
export const VAULT_OPTION_SHARED = "Shared:";
/**
 * Approved wording: who owns a shared vault that is not the person's own, drawn beside the vault (the Sharing list's and
 * the backup list's line under the name). {0} the person's own record of the owner (cleaned as every shown name is), or
 * VAULT_OWNER_NOT_A_CONTACT.
 */
export const VAULT_OWNED_BY = "Owned by {0}";
/**
 * Approved wording: as VAULT_OWNED_BY, on one line of a vault picker's option, where {0} is the person's own record of
 * the owner (cleaned as every shown name is). Never with VAULT_OWNER_NOT_A_CONTACT: that takes VAULT_OWNED_BY.
 */
export const VAULT_OWNED_BY_INLINE = "Owned by “{0}”";
/** Approved wording: {0} of VAULT_OWNED_BY for an owner who is not a current contact in this browser. Never a name. */
export const VAULT_OWNER_NOT_A_CONTACT = "someone you're not connected with";
/** Approved wording: drawn alone beside the person's own vault (the personal vault, or a shared vault they own). */
export const VAULT_OWNER_YOURS = "Yours";
/** Approved wording: a vault picker option, its label ({0}) then its owner words ({1}): "Shared: Family · Yours". */
export const VAULT_OPTION_OWNER_JOIN = "{0} · {1}";
/**
 * The one line at the top of the old vault's panel while its deletion waits (design §3.13), in place of the
 * owner's line; renaming, roles, removing, adding, an ownership offer and deleting are not offered then. {0} the old name.
 */
export const MOVE_WAITING_LOCKED = "While its deletion waits, “{0}” can't be renamed, shared differently, handed over or deleted.";
/**
 * A change refused because the vault's deletion, signed by a move, waits for the server (design §3.13): an item saved, deleted, restored, imported or moved into or out of it, a rename, or any
 * sharing action on it. Shown where the change was tried (the editor, a dialog, a panel).
 */
export const MOVE_WAITING_REFUSED = "This vault's deletion is signed and waiting for the server, so it can't be changed until its move is finished. Finish the move first.";
/**
 * The one line above an item of such a vault, and above the list filtered to it: nothing in it can be added
 * or changed. {0} the vault's name. The banner "Moving … isn't finished" with "Finish the move" sits above it.
 */
export const MOVE_WAITING_READ_ONLY = "“{0}” is read-only while its deletion waits for the server. Finish the move to go on.";

/**
 * Approved wording: the one line above the vault list after the item the person had open (its detail, no editor) was closed
 * because this browser no longer shows it: the person was removed from its vault, or it was deleted or moved elsewhere.
 * It names no field of the item (the screen keeps nothing of it). Must say: the item that was open is no longer in your
 * vaults on this browser, so it was closed.
 */
export const ITEM_CLOSED = "The item you had open is no longer in your vaults in this browser, so it was closed.";
/**
 * Approved wording: as ITEM_CLOSED, where the editor of the item was open and held nothing that was not saved. Must say: the
 * item being edited is no longer in your vaults on this browser, so the editor was closed.
 */
export const ITEM_CLOSED_EDITING = "The item you were editing is no longer in your vaults in this browser, so the editor was closed.";
/**
 * Approved wording: as ITEM_CLOSED_EDITING, where the editor held typing (or files to attach) that was not saved. Nothing of it
 * is kept and nothing is sent: nobody pressed Save. Must say: the editor was closed because the item is no longer in your
 * vaults on this browser; what was typed was not saved, and it is not kept.
 */
export const ITEM_CLOSED_EDITING_NOT_KEPT =
  "The item you were editing is no longer in your vaults in this browser, so the editor was closed. What you typed or added wasn't saved, and it isn't kept.";
/**
 * Approved wording: as ITEM_CLOSED_EDITING, where the person had pressed Save and the save had not been answered when the item
 * was closed: its change may have reached the vault or not, and this browser cannot tell which. Must say: the editor was
 * closed because the item is no longer in your vaults on this browser; your save got no answer before that, so it may or
 * may not have reached the vault.
 */
export const ITEM_CLOSED_EDITING_SENT =
  "The item you were editing is no longer in your vaults in this browser, so the editor was closed. Your save got no answer before that, so andvari can't tell whether it reached the vault.";
/**
 * Approved wording: on the backup panel, where a backup was not made because the vaults or items this browser shows changed
 * while it was being sealed (a removal from a shared vault carried out meanwhile), three times in a row, or until nothing
 * was left to back up. No file was saved. Must say: what you can read here changed while the backup was being made, so
 * no backup was made and no file was saved.
 */
export const BACKUP_NOT_MADE_CHANGED = "What you can read here changed while the backup was being made, so no backup was made and no file was saved.";
/**
 * The backup's done screen, after the line on what the file holds: items of the chosen vaults this browser can't open (a
 * newer item format, a vault whose key doesn't open here), which the file only lists by id. {0} how many (2 or more).
 */
export const BACKUP_UNOPENED = "Not in the backup: {0} items that this browser can't open.";
/** As BACKUP_UNOPENED for exactly 1 item. */
export const BACKUP_UNOPENED_ONE = "Not in the backup: 1 item that this browser can't open.";
/**
 * Approved wording: the backup's done card, after the "Could not fetch" block: the files named on an
 * item that the server doesn't hold for that item (the plan's "other_vault"), so they are not in the backup. {0} the
 * file names, each in “ ”, joined with ", ". A file named twice on one item gets no line: it goes in once.
 */
export const BACKUP_FILES_NOT_ATTACHED = "These files are named on an item, but the server doesn't hold them for that item, so they aren't in the backup with it: {0}. A file goes in the backup only with the item it's attached to.";
/**
 * Approved wording: in the editor of a NEW item, under the vault picker, when the vault the person chose for it is no longer
 * offered (they were removed from it, or it became read-only) while the editor was open. Nothing was saved, and nothing
 * is saved elsewhere in its place; Save waits until another vault is chosen. Must say: the vault chosen for this item is
 * no longer one you can save into; choose another; nothing was saved.
 */
export const EDITOR_VAULT_GONE = "You can no longer save into the vault you chose for this item. Choose another one. Nothing was saved.";
/** The mark on each member's role on that panel (its tooltip, and read after the role). */
export const ROLE_LOCKED_NOW = "Can't be changed while the deletion waits";
/** The old vault's own panel while its move's deletion waits. {0} the old vault's name, {1} the new vault's name. */
export const MOVE_WAITING_PANEL = "The deletion of “{0}” is signed and waiting for the server, and it can't be taken back. Its move into “{1}” needs to be finished.";
/**
 * The first screen after an unlock, for each move whose deletion waits (design §3.13: the unlock's re-posting
 * leaves it alone). {0} the old vault's name, {1} the new vault's name.
 */
export const MOVE_UNFINISHED = "Moving “{0}” into “{1}” isn't finished. The deletion of “{0}” is signed and waiting for the server, and it can't be taken back.";
/** The button that finishes such a move (the banner and the old vault's panel). */
export const MOVE_FINISH = "Finish the move";
/**
 * Approved wording: a move whose deletion of the old vault was dropped because the old vault froze on this browser (the
 * server's answer about that deletion and its record of the vault disagree): said where the move stops, and on the first
 * screen after an unlock in place of MOVE_UNFINISHED, until dismissed. {0} the old vault's name, {1} the new vault's name.
 * Never says "waiting" or "finish the move", nor that anything failed. Must say: the server's record of “{0}” contradicts
 * itself, andvari has stopped writing to it on this browser, the items are in “{1}”, and “{0}” stays as it is here.
 */
export const MOVE_OLD_FROZEN = "The move stopped: “{0}” has a history with two versions that can't both be true, so it's read-only on this device, and andvari won't send its deletion. The items are in “{1}”, and “{0}” stays as it is.";
/**
 * Approved wording: the end of the notice that a shared vault was deleted by its owner, where exactly one edit made on this
 * device had not synced (two or more keep the counted sentence). Must say: one of the person's edits had not synced, and
 * it will be recovered if the vault is restored this week. Never "1 of your edits".
 */
export const DELETED_PARKED_ONE = "1 edit made in this browser hadn't reached the server. andvari keeps it with this browser's copy and sends it if the vault is restored while this browser still has that copy.";
/**
 * The notice when the server stored a move's signed deletion of the old vault outside a run of the move
 * (design §3.13). {0} the old vault's name, {1} the new vault's name. Followed by
 * MOVE_STORED_LATE or MOVE_STORED_NOTHING_LATE, then MOVE_STORED_UNSEEN.
 */
export const MOVE_STORED_OUTSIDE = "The server deleted “{0}” before its move into “{1}” was finished.";
/**
 * PLACEHOLDER: shown in MOVE_STORED_OUTSIDE's place: the deletion may also have been made by the same person from another
 * of their devices, so the line names no one. {0} the old vault's name, {1} the new vault's name.
 */
export const MOVE_DELETED_OUTSIDE = "“{0}” was deleted before its move into “{1}” was finished.";
/**
 * After MOVE_STORED_OUTSIDE. {0} how many ("2 items"), {1} how many of them were added, {2} how many were
 * changed after their copy, {3} the new vault's name.
 */
export const MOVE_STORED_LATE = "This browser kept {0} that the move hadn't copied: {1} added and {2} changed after their copy. You can copy them into “{3}”.";
/** After MOVE_STORED_OUTSIDE when everything this browser held had been copied. {0} the new vault's name. */
export const MOVE_STORED_NOTHING_LATE = "Everything this browser had of it was already copied into “{0}”.";
/** The last sentence of that notice. */
export const MOVE_STORED_UNSEEN = "Anything another member added that this browser never received can't be saved here.";
/** The button under that notice. {0} the new vault's name. */
export const MOVE_STORED_COPY = "Copy them into “{0}”";
/** After that button did its work. {0} how many ("2 items"), {1} the new vault's name. */
export const MOVE_STORED_COPIED = "Copied {0} into “{1}”.";
/** A new vault's name this browser can't read (a move's banner after a reload). */
export const MOVE_UNNAMED_VAULT = "the new vault";
/** An old vault's name this browser can't read (a move's banner). */
export const MOVE_UNNAMED_OLD = "a shared vault";
/** Under OWNER_OUT_OF_SPACE when the move ran out of space (§3.13: it needs room for a second copy). */
export const MOVE_NEEDS_SPACE = "While both vaults exist, the move needs space for a second copy of this vault. To make room, delete items you no longer need and then delete them forever from the trash, or ask the operator for more space.";
/**
 * Under OWNER_OUT_OF_SPACE when the check before a move or an import found the account short (spec 03 §14.4):
 * nothing started. {0} each limit passed and by how much, joined with "and" (QUOTA_OVER_*).
 */
export const QUOTA_SHORT = "Nothing was started: this would go {0}. The server's operator can raise this account's limits.";
/** One limit passed. {0} by how much ("2.1 KiB"), {1} the limit ("100 MiB"). */
export const QUOTA_OVER_BYTES = "{0} of space over the limit of {1}";
/** As above for items. {0} by how many ("3 items"), {1} the limit ("5000 items"). */
export const QUOTA_OVER_ITEMS = "{0} over the limit of {1}";
/** As above for shared vaults. {0} "1 shared vault", {1} the limit ("50 shared vaults"). */
export const QUOTA_OVER_VAULTS = "{0} over the limit of {1}";
/**
 * Settings, the account's own use and limits on this server (spec 03 §14.4), shown only when the server
 * served them. {0}/{1} space used/limit, {2}/{3} items, {4}/{5} shared vaults, {6}/{7} open links.
 */
export const QUOTA_LINE = "On this server this account uses {0} of its {1} of space, {2} of {3} items, {4} of {5} shared vaults and {6} of {7} open links.";
/** Done, the old vault deleted. {0} the new name, {1} the old name, {2} the day it can be restored until. */
export const MOVE_DONE = "Everything is in “{0}” now. “{1}” is deleted, and you can restore it until {2} (the trash icon above). The people you added are asked to accept “{0}”.";
/**
 * MOVE_DONE when the move added nobody (everyone else had left), so no one is asked anything: MOVE_DONE less its last
 * sentence, whatever its words are. Same slots.
 */
export const MOVE_DONE_ALONE = withoutLastSentence(MOVE_DONE);
/**
 * PLACEHOLDER: MOVE_DONE in the banner above every view (a move finished from the first screen), where no trash icon is
 * above it: the restore place is named as Sharing's. Same slots.
 */
export const MOVE_DONE_BANNER = "Everything is in “{0}” now. “{1}” is deleted, and you can restore it until {2} from Sharing (the trash icon at its top). The people you added are asked to accept “{0}”.";
/** PLACEHOLDER: MOVE_DONE_BANNER when the move added nobody: less its last sentence, whatever its words are. Same slots. */
export const MOVE_DONE_ALONE_BANNER = withoutLastSentence(MOVE_DONE_BANNER);
/**
 * PLACEHOLDER: MOVE_DONE where the server did not serve the day until which the old vault can be restored. {0} the new
 * name, {1} the old name. Must point to the list of deleted vaults (the trash icon above); must not name a day. Its last
 * sentence is the one about the people added, as MOVE_DONE's.
 */
export const MOVE_DONE_NO_DAY = "Everything is in “{0}” now. “{1}” is deleted, and you can restore it from the trash icon above for a while. The people you added are asked to accept “{0}”.";
/** PLACEHOLDER: MOVE_DONE_NO_DAY when the move added nobody: less its last sentence. Same slots. */
export const MOVE_DONE_ALONE_NO_DAY = withoutLastSentence(MOVE_DONE_NO_DAY);
/** PLACEHOLDER: MOVE_DONE_NO_DAY in the banner above every view: the restore place is named as Sharing's. Same slots. */
export const MOVE_DONE_BANNER_NO_DAY = "Everything is in “{0}” now. “{1}” is deleted, and you can restore it from Sharing (the trash icon) for a while. The people you added are asked to accept “{0}”.";
/** PLACEHOLDER: MOVE_DONE_BANNER_NO_DAY when the move added nobody: less its last sentence. Same slots. */
export const MOVE_DONE_ALONE_BANNER_NO_DAY = withoutLastSentence(MOVE_DONE_BANNER_NO_DAY);
/** Done, the old vault kept. {0} the new name, {1} the old name. Followed by why. */
export const MOVE_DONE_KEPT = "Everything this browser could copy is in “{0}” now. “{1}” is still there.";
/** Why it was kept, for a frozen or failed vault. */
export const MOVE_KEPT_STAYS = "andvari can't verify what's in it, so it leaves it as it is.";

/**
 * Approved wording: the server refused a recovery copy as a form it no longer stores (`escrow_wrong_form`), at sign-up, at the
 * recovery settings and at the silent re-seal after a signed rotation. Never shown as the raw code.
 */
export const ESCROW_WRONG_FORM_TEXT = "This version of andvari made a recovery copy in a form this server no longer takes, so nothing was changed. Reload this page to get the newest version, then try again. If it happens again, tell the operator.";
/** PLACEHOLDER: a served key failed an identity check (the old IDENTITY_MISMATCH sentence names the old trust model). */
export const IDENTITY_FAULT = "This account's keys failed a security check, so andvari won't open the vault. Don't enter your password again here; contact the person who runs this server.";

// ---- Forget the earlier account on this device: the shared code's REMADE_ACCOUNT_* lines ----
// Each line is the shared code's key of the same name, in the same words; every one but the button is a PLACEHOLDER that
// says what the line must say.
/** Approved wording: (the shared code's REMADE_ACCOUNT_TITLE) heading of the refusal for an address this browser knows as another account. */
export const REMADE_ACCOUNT_TITLE = "This address belongs to another account on this device";
/** Approved wording: (REMADE_ACCOUNT_REFUSAL) {0} the address, {1} the server. Must say: known as another account, stopped, nothing changed. */
export const REMADE_ACCOUNT_REFUSAL = "This device knows {0} on {1} as another account, so andvari stopped and nothing was changed.";
/** Approved wording: (REMADE_ACCOUNT_IF_REMADE) the first possibility, a sentence of its own. */
export const REMADE_ACCOUNT_IF_REMADE = "Either the account under this address was deleted and made again, and this device still remembers the earlier one.";
/** Approved wording: (REMADE_ACCOUNT_IF_SERVER) the second possibility, a sentence of its own, never preferred to the first. */
export const REMADE_ACCOUNT_IF_SERVER = "Or the server isn't giving this device the account it knows: then something is wrong with the server, and nothing should be forgotten.";
/** Approved wording: (REMADE_ACCOUNT_HOW_TO_TELL) how to tell which. */
export const REMADE_ACCOUNT_HOW_TO_TELL = "You know which: you, or the operator with your knowledge, deleted the account and made it again.";
/** The offer's button (REMADE_ACCOUNT_FORGET). */
export const REMADE_ACCOUNT_FORGET = "Forget the earlier account on this device";
/** Approved wording: (REMADE_ACCOUNT_CONFIRM_TITLE) heading of the second confirmation. */
export const REMADE_ACCOUNT_CONFIRM_TITLE = "Forget the earlier account?";
/** Approved wording: (REMADE_ACCOUNT_CONFIRM) {0} the address. Must say what goes, and that the server and what is known of it stay. */
export const REMADE_ACCOUNT_CONFIRM = "This device forgets the earlier account under {0}. The server and what this device knows of it stay as they are.";
/** Approved wording: (REMADE_ACCOUNT_CONFIRM_COPY_UNSENT) {0} the address, {1} how many changes were not sent. */
export const REMADE_ACCOUNT_CONFIRM_COPY_UNSENT = "This device's copy of the earlier account is deleted. {1} changes made on this device under that account haven't been sent, and they are lost.";
/** Approved wording: (REMADE_ACCOUNT_CONFIRM_COPY_ONE_UNSENT) the same, for one change. */
export const REMADE_ACCOUNT_CONFIRM_COPY_ONE_UNSENT = "This device's copy of the earlier account is deleted. 1 change made on this device under that account hasn't been sent, and it is lost.";
/** Approved wording: (REMADE_ACCOUNT_CONFIRM_COPY_CANNOT_TELL) the same, where the copy cannot be read to count. */
export const REMADE_ACCOUNT_CONFIRM_COPY_CANNOT_TELL = "This device's copy of the earlier account is deleted. andvari can't tell whether changes made on this device under that account weren't sent: any that weren't are lost.";
/** Approved wording: (REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT) the same, where nothing waits in it. */
export const REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT = "This device's copy of the earlier account is deleted. Every change made on this device under that account was sent.";
/** Approved wording: (REMADE_ACCOUNT_CONFIRM_ALWAYS) the second confirmation's last line, always shown. */
export const REMADE_ACCOUNT_CONFIRM_ALWAYS = "This can't be undone. If the account wasn't deleted and made again, forgetting means this device trusts whatever account the server gives it under this address from now on.";
/** Approved wording: (REMADE_ACCOUNT_CONFIRM_FORGET) the second confirmation's button. */
export const REMADE_ACCOUNT_CONFIRM_FORGET = "Forget it";
/** Approved wording: (REMADE_ACCOUNT_FORGOTTEN) {0} the address. Shown after the forgetting, above the refused form. */
export const REMADE_ACCOUNT_FORGOTTEN = "This device has forgotten the earlier account under {0}. Nothing was sent to the server, and andvari still checks the server as before. Try again to go on.";
/** Approved wording: (REMADE_ACCOUNT_NOTHING_TO_FORGET) {0} the address. */
export const REMADE_ACCOUNT_NOTHING_TO_FORGET = "This device doesn't remember an earlier account under {0}, so there was nothing to forget. Nothing changed.";
/** Approved wording: (REMADE_ACCOUNT_FORGET_ACCOUNT_OPEN) the earlier account is the session this browser keeps; its sign-out comes first. */
export const REMADE_ACCOUNT_FORGET_ACCOUNT_OPEN = "Nothing was forgotten: the earlier account is open or kept on this device. Sign out of it first (signing out says how many of its changes weren't sent), then try again.";
/**
 * Approved wording: (the web's own, no key in the shared code yet) the forgetting was refused because this browser cannot tell
 * whether another of its tabs has the earlier account open (it has no Web Locks). Must say: nothing was forgotten; this
 * browser cannot tell whether the earlier account is open in another tab; after updating this browser it can forget it, or
 * the person clears this site's data in the browser (which forgets every account here). Must not say "sign out first".
 */
export const REMADE_ACCOUNT_FORGET_CANNOT_TELL_OPEN = "Nothing was forgotten: this browser can't tell whether the earlier account is open in another of its tabs. Update the browser, or clear this site's data in the browser's settings, which forgets every account kept here, with any of their changes not sent.";
/** Approved wording: (REMADE_ACCOUNT_FORGET_NOT_CONFIRMED) what the second confirmation said has changed since; it is shown again. */
export const REMADE_ACCOUNT_FORGET_NOT_CONFIRMED = "Nothing was forgotten: what you were asked to confirm has changed since. Read the confirmation again before you choose Forget it.";
/**
 * Approved wording: (the web's own, no key in the shared code yet) the forgetting failed on this browser part-way. Must say:
 * part of it may be done; nothing was sent; confirm again to finish it.
 */
export const REMADE_ACCOUNT_FORGET_FAILED = "Forgetting the earlier account didn't finish: part of it may be done. Nothing was sent to the server. Choose Forget it again to finish it.";
/** Approved wording: (REMADE_ACCOUNT_REMEMBERED) {0} the address. Once, when the next account under the address is taken, until dismissed. */
export const REMADE_ACCOUNT_REMEMBERED = "This device now remembers the new account under {0}.";
/**
 * Approved wording: (the web's own, no key in the shared code yet) {0} the address. The second confirmation was refused because
 * what the offer was made for no longer holds (the account this browser now remembers under the address is the one the
 * server gave, or the earlier account is that one). Must say: nothing was forgotten; try again to go on.
 */
export const REMADE_ACCOUNT_FORGET_NO_LONGER_HOLDS = "Nothing was forgotten: the account this device remembers under {0} is now the one the server gives, so there's no earlier account to forget. Try again to go on.";
/**
 * Approved wording: (the web's own, no key in the shared code yet) {0} the address, {1} how many. A line of the second
 * confirmation where this browser keeps no copy of the earlier account but holds changes to shared vaults it signed here,
 * which the server said it did not store. Must say: they go with the forgetting, were not sent, and are lost.
 */
export const REMADE_ACCOUNT_CONFIRM_HELD_UNSENT = "{1} changes to shared vaults, made on this device under the earlier account, haven't been sent. Forgetting deletes them, and they are lost.";
/** Approved wording: (the web's own) the same, for one change. */
export const REMADE_ACCOUNT_CONFIRM_HELD_ONE_UNSENT = "1 change to a shared vault, made on this device under the earlier account, hasn't been sent. Forgetting deletes it, and it is lost.";
/**
 * Approved wording: (the web's own) the same, where it cannot be told whether such changes reached the server (an answer was
 * lost or never came). Must say: they go with the forgetting; andvari cannot tell whether they were sent; any that were
 * not are lost.
 */
export const REMADE_ACCOUNT_CONFIRM_HELD_CANNOT_TELL = "Forgetting deletes the changes to shared vaults made on this device under the earlier account. andvari can't tell whether they reached the server: any that didn't are lost.";
/**
 * The unlock card, when the account's keys the server serves are not the ones this browser knows and nothing
 * here opened to compare them with (spec 01 §7): the password opens the server's keys and not this browser's copy, or the
 * copy cannot be read. Nothing is opened or changed; a "Sign in" button follows. Never said as a wrong password.
 */
export const SERVER_KEYS_NOT_KNOWN_SIGN_IN = "The server's keys for this account aren't the ones this browser knows, so nothing was opened or changed here. That isn't a wrong password. Sign in again to go on.";
/**
 * The line above every view of a vault opened from this browser's copy while the server serves keys this
 * browser does not know (spec 01 §7, "leaves both"). It stays for the session.
 */
export const SERVER_KEYS_NOT_KNOWN_OPENED = "The server's keys for this account aren't the ones this browser knows, so this vault was opened from this browser's copy, and nothing that asks for your master password works here. If your master password was changed on another device, lock and unlock with the new one. If it wasn't, the server may be misbehaving: don't change anything until you've checked with the operator.";
/**
 * A proof the server refused while that line is shown: said as the keys not being known, never as a wrong
 * password.
 */
export const SERVER_KEYS_NOT_KNOWN_REFUSED = "The server didn't accept your master password here, because its keys for this account aren't the ones this browser knows. That isn't a wrong password. Nothing changed.";
/**
 * The one line above Settings' cards while that line is shown: every one of them asks for the master
 * password (a new password, a new kit, recovery settings, devices, two-step sign-in, deleting the account), so they are
 * shown unavailable for the session instead of offered and then refused.
 */
export const SERVER_KEYS_NOT_KNOWN_SETTINGS = "The settings below ask for your master password, and the server's keys for this account aren't the ones this browser knows, so they're turned off until you sign in again.";
/**
 * The unlock, when the typed master password opens none of this browser's own keys and the server also sent
 * a password-hashing cost this app does not take (nothing was derived at it): both are so, and both are said.
 */
export const WRONG_PASSWORD_KDF_NOT_USABLE = "That master password doesn't open this browser's copy of your vault. This server also sent settings for your master password that andvari can't use, so nothing was opened or sent. Tell the operator.";
/**
 * The unlock, when the typed master password is the new one of a change made in this browser that got no
 * answer and never reached the server: the earlier password is still the account's. {0} the day the change was made.
 */
export const CHANGE_NOT_STORED = "The master password change made in this browser on {0} didn't reach the server, so your earlier master password is still the one. Unlock with it.";
/** As above, for a change this browser kept before it recorded the day. */
export const CHANGE_NOT_STORED_UNDATED = "A master password change made in this browser didn't reach the server, so your earlier master password is still the one. Unlock with it.";
/**
 * The server refused a proof of the master password that was made in this browser (the password opened the
 * account here first; a wrong password is found here and sends nothing), while this browser does not know the server's
 * keys to be other than its own. Never said as a wrong password, on every action that asks for the password again.
 */
export const SERVER_REFUSED_PROOF = "The server didn't accept your master password, even though it opens your account in this browser. Your password is right. If this keeps happening, sign in again.";
/**
 * PLACEHOLDER: an action that asks for the master password again, while a change of the master password made in this
 * browser has no answer and the server's keys could not be read to find out which password it holds: nothing was sent.
 * Must say: a master password change wasn't confirmed; the server holds either the password from before that change or
 * the new one; nothing was sent; try again once the server can be reached. Must not say the password is wrong, nor that
 * the server refused it.
 */
export const PASSWORD_CHANGE_NOT_CONFIRMED = "A change of your master password wasn't confirmed, so the server holds either the master password from before that change or the new one. andvari couldn't check which just now, and nothing was sent. Try again once the server can be reached.";
/**
 * PLACEHOLDER: a sign-in on a browser that holds a copy of this account, where the account key the server's keys open does
 * not open that copy (spec 01 §7): nothing was opened or written, the copy stays as it was, and the session is ended. It
 * says the way out: ask whoever runs the server; and, if the person is sure, sign out of this
 * browser's copy (its Sign out, on the same card, says first how many changes were not sent) and sign in again.
 */
export const SIGN_IN_KEYS_NOT_THIS_ACCOUNT = "This server's security details for your account don't match what this browser knows, so nothing was opened or changed. Ask the server's admin what changed. If you're sure the server is right, sign out here and sign in again. Sign-out shows first how many unsent changes would be lost.";
/**
 * The one line above every view after a sign-in over a copy of the same account (the same account key) that
 * the typed master password does not open: the copy now follows the server's keys. It goes at the next lock.
 */
export const COPY_FOLLOWS_SERVER = "This browser's copy of your vault was locked with a different master password than the one you just typed. It now uses the one on the server, the one you typed.";
/**
 * The server sent a password-hashing cost this app does not take (outside the floor or the ceiling, not a
 * whole number, or a memory cost that is not a whole number of KiB). Nothing was derived at it. The server's fault,
 * never a wrong password.
 */
export const KDF_NOT_USABLE = "This server sent settings for your master password that andvari can't use, so nothing was opened or sent. That isn't a wrong password. Tell the operator.";

/**
 * PLACEHOLDER: a sign-in the server took (it made a session for this browser) whose ANSWER this browser refused, for a
 * password-hashing cost in it that andvari does not take; this browser then ended that session again, and the server
 * confirmed it. Must say: the server took the sign-in, this browser ended it again, why; nothing was opened. Never
 * "nothing was sent".
 */
export const SIGN_IN_ANSWER_COST_ENDED =
  "The server took your sign-in, but its answer carried settings for your master password that andvari can't use. So this browser opened nothing and ended that session again. That isn't a wrong password. Tell the operator.";
/**
 * PLACEHOLDER: the same, and the end of that session was not confirmed (no answer, or a refusal): the session the
 * server made ends by itself (its access within an hour, all of it within thirty days).
 */
export const SIGN_IN_ANSWER_COST_NOT_ENDED =
  "The server took your sign-in, but its answer carried settings for your master password that andvari can't use. So this browser opened nothing. It tried to end that session again, and the server didn't confirm it: the session ends by itself within thirty days. That isn't a wrong password. Tell the operator.";
/**
 * PLACEHOLDER: a sign-in the server took whose answer named other settings for the master password (salt or cost) than
 * the server's first answer named a moment before; this browser ended that session again, and the server confirmed it.
 */
export const SIGN_IN_ANSWER_CHANGED_ENDED =
  "The server took your sign-in, but its answer named other settings for your master password than it had named a moment before. So this browser opened nothing and ended that session again. That isn't a wrong password. Tell the operator.";
/** PLACEHOLDER: the same, and the end of that session was not confirmed: it ends by itself within thirty days. */
export const SIGN_IN_ANSWER_CHANGED_NOT_ENDED =
  "The server took your sign-in, but its answer named other settings for your master password than it had named a moment before. So this browser opened nothing. It tried to end that session again, and the server didn't confirm it: the session ends by itself within thirty days. That isn't a wrong password. Tell the operator.";

/**
 * PLACEHOLDER: the move-or-copy control of a login of the personal vault that holds a passkey, after Move, when the
 * other vault is any vault but the personal one. Nothing was sent. Passkeys stay in the personal vault.
 */
export const PASSKEY_STAYS_MOVE =
  "This login has a passkey, and passkeys stay in your personal vault, so it can't be moved to another vault. Keep it where it is, or add a new login for the same site in the other vault.";
/** PLACEHOLDER: the same, after Copy. */
export const PASSKEY_STAYS_COPY =
  "This login has a passkey, and passkeys stay in your personal vault, so it can't be copied to another vault. You can add a new login for the same site in the other vault.";
/**
 * PLACEHOLDER: Health, duplicates: an exact group in one vault whose logins hold different passkeys, in place of the
 * Merge press (and as the refusal of "Keep this one" where the kept login holds none and two others hold different ones).
 */
export const MERGE_PASSKEYS_DIFFER = "These logins have different passkeys, so they can't be merged without losing one. Keep both, or mark them as not duplicates.";
/**
 * Approved wording: Health, an entry at phone width (560 px and narrower), in the apps' words: its reuse part, said only
 * where the login's password is reused. The wide table keeps its own words ("1 other") in its Reused column.
 */
export const HEALTH_REUSED_ONE = "Also used by 1 other login";
export const HEALTH_REUSED_MANY = "Also used by {0} other logins";
/**
 * Approved wording: Health, an entry at phone width, in the apps' words: its breach part, said only where a scan found
 * the password in a breach. The wide table keeps its count in its Breaches column.
 */
export const HEALTH_BREACHED_ONE = "Seen in 1 breach";
export const HEALTH_BREACHED_MANY = "Seen in {0} breaches";

/** Health's reuse part at phone width, for a login whose password [n] other logins share (n of 1 or more). */
export function healthReusedLine(n: number): string {
  return n === 1 ? HEALTH_REUSED_ONE : fill(HEALTH_REUSED_MANY, String(n));
}

/** Health's breach part at phone width, for a password a scan found in [n] breaches (n of 1 or more), counted as the wide table counts. */
export function healthBreachedLine(n: number): string {
  return n === 1 ? HEALTH_BREACHED_ONE : fill(HEALTH_BREACHED_MANY, n.toLocaleString());
}

/**
 * Approved wording: the vault's item pane at 1024 px and wider, under its diamond, while the list beside it shows items
 * and none is chosen. With nothing listed the pane stays empty.
 */
export const PANE_CHOOSE_ITEM = "Choose an item to see it here.";

/** Approved wording: the ask before a secret is shown: its title. */
export const ASK_TITLE_SHOW = "Confirm it's you to show this";
/** Approved wording: the ask before a secret is copied: its title. */
export const ASK_TITLE_COPY = "Confirm it's you to copy this";
/** Approved wording: the ask before an attached file is downloaded: its title (the 30-second line goes under it). */
export const ASK_TITLE_DOWNLOAD = "Confirm it's you to download this";
/** Approved wording: the ask before an export (encrypted backup or CSV): its title (no line under it: no grace). */
export const ASK_TITLE_EXPORT = "Confirm it's you to export this";
/** Approved wording: the lock screen's line after five wrong answers to the ask before an export, in place of the plain lock line. */
export const EXPORT_ASK_LOCKED = "andvari locked because the master password was wrong 5 times. Unlock with your master password to carry on.";
/** Approved wording: the ask before an export, when this tab cannot check the master password; nothing is built. */
export const EXPORT_ASK_UNCHECKED = "andvari can't check your master password in this tab, so nothing was exported. Lock andvari, unlock it with your master password while you're online, then export again.";
/** Approved wording: the ask before showing or copying, when this tab cannot check the master password; nothing is shown or copied. */
export const ASK_UNCHECKED = "andvari can't check your master password in this tab, so nothing was shown or copied. Lock andvari, unlock it with your master password while you're online, then try again.";
/** Approved wording: the ask before the setting is turned off, when this tab cannot check the master password; the setting stays on. */
export const ASK_UNCHECKED_SETTING_OFF = "andvari can't check your master password in this tab, so the setting wasn't changed. Lock andvari, unlock it with your master password while you're online, then try again.";
/** Approved wording: the ask before the setting is turned off: its title (no line under it). */
export const ASK_TITLE_SETTING_OFF = "Confirm it's you to turn this off";
/** Approved wording: the ask before showing or copying: the quiet line under the title. */
export const ASK_LINE = "You won't be asked again for 30 seconds.";
/** Approved wording: the ask: the master password field's label. */
export const ASK_PASSWORD_FIELD = "Master password";
/** Approved wording: the ask: the press that checks the password. */
export const ASK_CONFIRM = "Confirm";
/** Approved wording: the ask: the press that turns it away. */
export const ASK_CANCEL = "Cancel";
/** Approved wording: the ask: a wrong master password. */
export const ASK_WRONG_PASSWORD = "That master password isn't right. Try again.";
/** Approved wording: the ask: the wait after wrong answers, {0} the seconds left. */
export const ASK_WAIT = "Too many wrong tries. Try again in {0} seconds.";
/** Approved wording: the ask: the wait, at one second. */
export const ASK_WAIT_ONE = "Too many wrong tries. Try again in 1 second.";
/** Approved wording: Settings: the switch row of the ask. */
export const ASK_SETTING_ROW = "Ask before showing or copying";
/** Approved wording: Settings: the explanation under the switch row of the ask. */
export const ASK_SETTING_LINE_PASSWORD = "andvari asks for your master password before it shows or copies a password or other secret. After you enter it, it won't ask again for 30 seconds.";
/** Approved wording: the spoken name of a Show press beside a hidden value, {0} the field's label as drawn beside it. */
export const SHOW_FIELD_NAMED = "Show {0}";
/** Approved wording: the spoken name of a Hide press beside a shown value, {0} the field's label as drawn beside it. */
export const HIDE_FIELD_NAMED = "Hide {0}";
/** Approved wording: what a screen reader reads for a hidden value in place of its mask, {0} the field's label. */
export const HIDDEN_SPOKEN = "{0}, hidden";
/** Approved wording: the editor's line for a stored hidden field it keeps as it is, {0} the field's label. */
export const EDITOR_SECRET_KEPT_HINT = "{0}, unchanged. Type a new one to replace it.";
/** Approved wording: what a screen reader reads for a hidden card number in place of its mask, {0} its last four digits. */
export const CARD_NUMBER_HIDDEN_SPOKEN = "Card number ending in {0}";

/** The line for a sign-in whose answer this browser refused ([reason]), by whether the end of the session it was given was confirmed. */
export function signInAnswerRefusedText(reason: "cost" | "other_kdf", ended: boolean): string {
  if (reason === "cost") return ended ? SIGN_IN_ANSWER_COST_ENDED : SIGN_IN_ANSWER_COST_NOT_ENDED;
  return ended ? SIGN_IN_ANSWER_CHANGED_ENDED : SIGN_IN_ANSWER_CHANGED_NOT_ENDED;
}

/** The sentence for a served cost the fence refused: below the floor or above the ceiling is the approved weakened-settings sentence; a cost that is not whole is {@link KDF_NOT_USABLE}. */
export function kdfRefusalText(e: Pick<KdfPolicyError, "code">): string {
  return e.code === "kdf_not_whole" ? KDF_NOT_USABLE : WEAK_KDF_MESSAGE;
}

// The per-item counter's notice (kind `item-replay`): rows of a vault kept off because they were below this browser's
// mark. Byte for byte core's HouseholdCopy, in the forms its item engine shows with the vault's notices. {0}: the item's
// name, or how many items. Reasons older and set-aside are warnings; deleted and older-won are plain notices.
export const ITEM_REPLAY_OLDER_NAMED = "The server sent an older version of \u201C{0}\u201D as if it were new. andvari didn't show it and kept the newer version on this device. The server may be misbehaving: if it happens again, ask the server's admin.";
export const ITEM_REPLAY_OLDER_UNNAMED = "The server sent an older version of an item as if it were new. andvari didn't show it and kept the newer version on this device. The server may be misbehaving: if it happens again, ask the server's admin.";
export const ITEM_REPLAY_OLDER_MANY = "The server sent older versions of {0} items as if they were new. andvari didn't show them and kept the newer versions on this device. The server may be misbehaving: if it happens again, ask the server's admin.";
export const ITEM_REPLAY_DELETED_NAMED = "The server sent a change to \u201C{0}\u201D after it was deleted. The change may have been made on another device before the delete, or in an older version of andvari. \u201C{0}\u201D stays deleted on this device. If you need it back, look for it in the trash on this device.";
export const ITEM_REPLAY_DELETED_UNNAMED = "The server sent a change to an item after it was deleted. The change may have been made on another device before the delete, or in an older version of andvari. The item stays deleted on this device. If you need it back, look for it in the trash on this device.";
export const ITEM_REPLAY_DELETED_MANY = "The server sent changes to {0} items after they were deleted. The changes may have been made on another device before the delete, or in an older version of andvari. The items stay deleted on this device. If you need them back, look for them in the trash on this device.";
export const ITEM_REPLAY_OLDER_WON_NAMED = "\u201C{0}\u201D now shows a change made on another device to an older version. Nothing is lost: this device's newer version is saved as a copy beside it.";
export const ITEM_REPLAY_OLDER_WON_UNNAMED = "An item now shows a change made on another device to an older version. Nothing is lost: this device's newer version is saved as a copy beside it.";
export const ITEM_REPLAY_OLDER_WON_MANY = "{0} items now show changes made on other devices to older versions. Nothing is lost: this device's newer versions are saved as copies beside them.";
export const ITEM_REPLAY_SET_ASIDE_ONE = "The server sent an older version of an item as if it were new. andvari didn't show it. The server may be misbehaving: if it happens again, ask the server's admin.";
export const ITEM_REPLAY_SET_ASIDE_MANY = "The server sent older versions of {0} items as if they were new. andvari didn't show them. The server may be misbehaving: if it happens again, ask the server's admin.";
export const ITEM_REPLAY_SEE_EARLIER_VERSIONS = "See earlier versions";

/**
 * The line of an `item-replay` notice, and whether it is a warning: reason `older` ([setAside]: rows set aside, nothing
 * newer held here), `deleted` or `older-won`; [parkedCount] items; [itemName] when it counts one. Core's
 * HouseholdCopy.itemReplayNotice.
 */
export function itemReplayNotice(n: { reason?: string; setAside?: boolean; parkedCount?: number; itemName?: string }): { body: string; warn: boolean } {
  const count = n.parkedCount ?? 1;
  const many = count > 1;
  const name = !many && n.itemName !== undefined && n.itemName.trim() !== "" ? n.itemName : null;
  const c = String(count);
  if (n.reason === "deleted") {
    return { warn: false, body: many ? fill(ITEM_REPLAY_DELETED_MANY, c) : name !== null ? fill(ITEM_REPLAY_DELETED_NAMED, name) : ITEM_REPLAY_DELETED_UNNAMED };
  }
  if (n.reason === "older-won") {
    return { warn: false, body: many ? fill(ITEM_REPLAY_OLDER_WON_MANY, c) : name !== null ? fill(ITEM_REPLAY_OLDER_WON_NAMED, name) : ITEM_REPLAY_OLDER_WON_UNNAMED };
  }
  if (n.setAside === true) return { warn: true, body: many ? fill(ITEM_REPLAY_SET_ASIDE_MANY, c) : ITEM_REPLAY_SET_ASIDE_ONE };
  return { warn: true, body: many ? fill(ITEM_REPLAY_OLDER_MANY, c) : name !== null ? fill(ITEM_REPLAY_OLDER_NAMED, name) : ITEM_REPLAY_OLDER_UNNAMED };
}
