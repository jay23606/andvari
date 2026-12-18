/**
 * The extension's sentences that are not refusal lines (those are errors.ts's): the popup, the options page, the quick
 * unlock window, the in-page menus, banners and toasts. Each is an exported, named constant with its own doc comment,
 * marked as the web marks its copy: `PLACEHOLDER` (draft text; final wording to come) or `Approved wording` (the final
 * words, or the design's own). The final words are placed by the constant's name; copy-walk.test.ts
 * fails on a sentence a person reads that is not one of these. `{0}`, `{1}`, … are filled by errors.ts fillApproved.
 *
 * DOM-free and dependency-free: the content script, the popup and the pages all import it.
 */

// ---- the popup: device unlock and the server line

/** Approved wording (the released extension's own words): the device-unlock button's name for the device, where the platform has no name of its own. */
export const YOUR_DEVICE = "your device";
/** Approved wording (the released extension's own words): the device-unlock button, where the platform has no name of its own. */
export const UNLOCK_WITH_YOUR_DEVICE = "Unlock with your device";
/** Approved wording (the released extension's own words): the device-unlock button; {0} the platform's name (Touch ID, Windows Hello). */
export const UNLOCK_WITH = "Unlock with {0}";
/** Approved wording (the released extension's own words): the server dot's tooltip, the server answered. */
export const SERVER_DOT_REACHABLE = "server reachable";
/** Approved wording (the released extension's own words): the server dot's tooltip, no server is confirmed yet. */
export const SERVER_DOT_NONE = "no server confirmed";
/** Approved wording (the released extension's own words): the server dot's tooltip, the server did not answer. */
export const SERVER_DOT_UNREACHABLE = "server unreachable";
/** Approved wording (the released extension's own words): the server line for screen readers, the server answered. */
export const SERVER_REACHABLE = "Server reachable";
/** Approved wording (the released extension's own words): the server line for screen readers, no server is confirmed yet. */
export const SERVER_NONE_CONFIRMED = "No server confirmed";
/** Approved wording (the released extension's own words): the server line for screen readers, the server did not answer. */
export const SERVER_UNREACHABLE = "Server unreachable";
/** Approved wording (the released extension's own words): the popup's background worker did not answer. */
export const BACKEND_NOT_RESPONDING = "Extension backend not responding — try reloading the extension.";
/** Approved wording (the released extension's own words): the password field's label while no server is known. */
export const MASTER_PASSWORD_LABEL = "Master password";
/** Approved wording (the released extension's own words): the update banner; {0} the newer version. Its button follows. */
export const UPDATE_AVAILABLE = "Update available — andvari {0}. ";
/** Approved wording (the released extension's own words): the update banner's button. */
export const UPDATE_DOWNLOAD_RELOAD = "Download & reload";
/** Approved wording (the released extension's own words): the update line when the server's update listing is signed too long ago. */
export const UPDATE_LISTING_STALE = "Updates: the server’s update listing hasn’t been re-signed in a while — if you’re expecting an update, mention it to your admin.";
/** Approved wording (the released extension's own words): the update line when the server's update listing does not verify. */
export const UPDATE_LISTING_UNVERIFIED = "Updates: the server’s update listing couldn’t be verified, so no update will be offered from it. Your vault and sync are unaffected.";

// ---- the popup: the server choice and its stops

/** Approved wording (the released extension's own words): the server choice's heading while no server is chosen (Safari: the app's). */
export const NO_SERVER_YET = "No server yet";
/** Approved wording (the released extension's own words): the stop's heading while andvari's settings could not be loaded. */
export const SETTINGS_NOT_LOADED_TITLE = "andvari couldn’t load its settings";
/** Approved wording (the released extension's own words): the stop's body while andvari's settings could not be loaded. */
export const SETTINGS_NOT_LOADED = "It can’t tell which server you use right now, so it won’t sign in anywhere. Close this window and open it again in a minute.";
/** Approved wording: the stop's heading where the browser gives andvari no storage of its own. */
export const NO_STORE_TITLE = "andvari can't keep a server in this browser";
/** Approved wording: the stop's body where the browser gives andvari no storage of its own. */
export const NO_STORE = "This browser gives andvari no storage of its own (Firefox does this when it's set never to remember history), so andvari can't keep which server is yours and signs in nowhere. Turn that setting off, then restart the browser.";
/** Approved wording: the stop's heading under a fork. */
export const FORK_TITLE = "Don't continue";
/** Approved wording (the design's own words, §4.4): the button that forgets this server (the web's FORGET_THIS_SERVER). */
export const FORGET_THIS_SERVER = "Forget this server";
/** Approved wording: the server choice's heading. */
export const CHOOSE_YOUR_SERVER = "Choose your server";
/** Approved wording: the public server's line in the server choice. */
export const PUBLIC_SERVER_LEAD = "Free \u00b7 best effort \u00b7 offered in the US \u00b7 13+";
/** Approved wording: the line under the public server, about choosing one's own. */
export const OWN_SERVER_BODY = "Or use your own andvari server. andvari checks that it's genuine before you connect.";
/** Approved wording: the button that opens the options page to choose one's own server. */
export const YOUR_OWN_SERVER = "Your own server";
/** Approved wording: a signed move of the server; {0} its name, {1} the old address, {2} the new one. */
export const SERVER_MOVED_NOTICE = "{0} ({1}) has moved to {2}. andvari verified that its admin made the move.";
/** Approved wording: the button that follows a signed move; {0} the new address. */
export const MOVE_TO = "Move to {0}";
/** Approved wording (the design's own words, §12.3): the kind-change gate's body; {0} the server's name, {1} its address,
 *  {2} the kind it now says it is. */
export const KIND_CHANGE_NOTICE = "{0} ({1}) now says it is a {2} server. This changes who can be offered operator recovery. Continue only if you expected this.";
/** Approved wording (the released extension's own words): the kind-change gate's button that goes on. */
export const CONTINUE = "Continue";
/** Approved wording (the released extension's own words): the button that puts a question off. */
export const NOT_NOW = "Not now";
/** Approved wording: forgetting the server failed. */
export const FORGET_FAILED = "andvari couldn't forget the server. Close this window and try again.";
/** Approved wording: the line while the server's identity card is checked. */
export const CHECKING_CARD = "Checking the server's identity card…";
/** Approved wording (the released extension's own words): the line when the session locked while the popup was open. */
export const SESSION_LOCKED = "Session locked — unlock to continue.";

// ---- the popup: the list and an item

/** Approved wording (the released extension's own words): the heading of the logins for the open site; {0} the site's host. */
export const THIS_SITE_FOR = "This site — {0}";
/** Approved wording (the released extension's own words): no login saved for the open site; {0} the site's host. */
export const NO_LOGIN_FOR = "No login saved for {0}.";
/** Approved wording: the count of logins, one. */
export const LOGINS_IN_HOARD_ONE = "{0} login in your vault";
/** Approved wording: the count of logins, {0} of them. */
export const LOGINS_IN_HOARD = "{0} logins in your vault";
/** Approved wording (the released extension's own words): the list when the vault holds no login. */
export const HOARD_EMPTY = "No logins yet.";
/** Approved wording (the released extension's own words): a search that matched nothing; {0} what was typed. */
export const NOTHING_MATCHES = "No logins match “{0}”.";
/** Approved wording (the released extension's own words): a row's tooltip that opens the item. */
export const VIEW_DETAILS = "View details";
/** Approved wording (the released extension's own words): a row's second line when the login has no username. */
export const NO_USERNAME = "no username";
/** Approved wording (the released extension's own words): a row's terse button text, copy the username (its tooltip says it in full). */
export const BTN_USER = "Username";
/** Approved wording (the released extension's own words): a row's terse button text, copy the password. */
export const BTN_PASS = "Password";
/** Approved wording (the released extension's own words): the detail's terse button text, copy. */
export const BTN_COPY = "copy";
/** Approved wording (the released extension's own words): the detail's terse button text, show the password. */
export const BTN_SHOW = "show";
/** Approved wording (the released extension's own words): the detail's terse button text, hide the password. */
export const BTN_HIDE = "hide";
/** Approved wording (the released extension's own words): the detail's terse button text, add a one-time code. */
export const BTN_ADD = "add";
/** Approved wording (the released extension's own words): a card row's terse button text, fill the card into the page. */
export const BTN_FILL = "Fill";
/** Approved wording (the released extension's own words): a card detail's short name in a partial fill's line: the number. */
export const CARD_KIND_NUMBER = "number";
/** Approved wording (the released extension's own words): a card detail's short name in a partial fill's line: the expiry. */
export const CARD_KIND_EXPIRY = "expiry";
/** Approved wording: a card row's button text, copy the number. */
export const BTN_NUM = "Copy number";
/** Approved wording: a card row's button text, copy the expiry. */
export const BTN_EXP = "Copy expiry";
/** Approved wording: a card row's button text, copy the name on the card. */
export const BTN_NAME = "Copy name";
/** Approved wording: a card row's button text, copy the security code. */
export const BTN_CVV = "Copy code";
/** Approved wording (the released extension's own words): the one-time-code chip's text for a moment after a copy. */
export const COPIED_FLASH = "copied";
/** Approved wording (the released extension's own words): the button that copies the username. */
export const COPY_USERNAME = "Copy username";
/** Approved wording (the released extension's own words): the button that copies the password. */
export const COPY_PASSWORD = "Copy password";
/** Approved wording (the released extension's own words): the button that shows the password. */
export const REVEAL_PASSWORD = "Reveal password";
/** Approved wording (the released extension's own words): the item has no password to copy or show. */
export const NO_PASSWORD_ON_ITEM = "No password on this item.";
/** Approved wording (the released extension's own words): an item's title when it has no name. */
export const LOGIN_UNNAMED = "Login";
/** Approved wording (the released extension's own words): the item's username field. */
export const USERNAME_LABEL = "Username";
/** Approved wording (the released extension's own words): the item's password field. */
export const PASSWORD_LABEL = "Password";
/** Approved wording: a hidden value as a screen reader says it; {0} the field's own name as shown. Never its dots or a count. */
export const HIDDEN_SPOKEN = "{0}, hidden";
/** Approved wording: a hidden card number as a screen reader says it; {0} its last four digits. */
export const CARD_NUMBER_HIDDEN_SPOKEN = "Card number ending in {0}";
/** Approved wording: a card's identity line as a screen reader says it; {0} its network as shown, {1} its last four. Never the dots. */
export const CARD_IDENTITY_SPOKEN = "{0} ending in {1}";
/** Approved wording: the same where the card's network is not known; {0} its last four. */
export const CARD_IDENTITY_UNKNOWN_SPOKEN = "Card ending in {0}";
/** Approved wording (the released extension's own words): the item's one-time-code field. */
export const ONE_TIME_CODE_LABEL = "One-time code";
/** Approved wording (the released extension's own words): the item's sites, more than one. */
export const SITES_LABEL = "Sites";
/** Approved wording (the released extension's own words): the item's site, one. */
export const SITE_LABEL = "Site";
/** Approved wording (the released extension's own words): the item has no site saved. */
export const NO_SITE_SAVED = "no site saved";
/** Approved wording (the released extension's own words): the button that fills the open page with this login. */
export const FILL_THIS_PAGE = "Fill this page";
/** Approved wording (the released extension's own words): that button's tooltip. */
export const FILL_THIS_PAGE_TITLE = "Type this login into the current tab";
/** Approved wording: the button that adds a one-time code to the login. */
export const ADD_TOTP_LABEL = "Add a one-time code to this login";
/** Approved wording (the released extension's own words): the one-time-code secret field's hint. */
export const TOTP_SECRET_HINT = "otpauth:// link or setup key";
/** Approved wording (the released extension's own words): the one-time-code secret field's name for screen readers. */
export const TOTP_SECRET_LABEL = "One-time code secret — paste the otpauth:// link or the setup key";
/** Approved wording (the released extension's own words): the one-time-code field's value while the login has none. */
export const TOTP_NONE = "none";
/** Approved wording (the released extension's own words): the button that saves a pasted one-time-code secret. */
export const TOTP_SAVE_BUTTON = "save";
/** Approved wording (the released extension's own words): the tooltip of the button that adds it. */
export const TOTP_ADD_TITLE = "Add this one-time code";
/** Approved wording (the released extension's own words): said to screen readers after a copy. */
export const COPIED_CLEARS_SOON = "Copied — it clears from your clipboard soon";
/** Approved wording (the released extension's own words): the question before filling a login saved for another site; {0} the site it is saved for, {1} this page. */
export const FILL_OTHER_SITE = "This login is saved for {0}. You are on {1}. Fill it here only if you trust this page.";
/** Approved wording (the released extension's own words): the site a login is saved for, in that question, when none of its addresses has a host. */
export const ANOTHER_SITE = "another site";
/**
 * Approved wording: in that question and on its button, a page served over plain http, named with its scheme; {0} the page
 * (`http://` and its host). Must say that the page is not secure, after the address, in a word or two.
 */
export const FILL_PAGE_NOT_SECURE = "{0} (not secure)";
/**
 * Approved wording: a second line of that question, where the page's host is longer than its site's registrable domain;
 * {0} that domain. Must say which site the page belongs to, so that a long address whose end is out of view cannot hide it.
 */
export const FILL_OTHER_SITE_DOMAIN = "This page belongs to {0}.";
/** Approved wording (the released extension's own words): the button that fills it there anyway; {0} this page. */
export const FILL_ON = "Fill on {0}";
/** Approved wording (the released extension's own words): the button that cancels a question. */
export const CANCEL = "Cancel";
/** Approved wording (the released extension's own words): the one-time-code chip's tooltip and name. */
export const COPY_TOTP = "Copy one-time code";
/** Approved wording (the released extension's own words): the Safari chip's text in place of the code. */
export const COPY_CODE_CHIP = "copy code";
/** Approved wording (the released extension's own words): said to screen readers after the code was copied. */
export const TOTP_COPIED = "One-time code copied";
/** Approved wording (the released extension's own words): how long the code shown holds; {0} the seconds. */
export const SECONDS_LEFT = "{0} seconds left";
/** Approved wording (the released extension's own words): the button that starts a card fill over. */
export const START_OVER = "Start over";

// ---- the popup: cards

/** Approved wording (the released extension's own words): the heading of the cards. */
export const CARDS_LABEL = "Cards";
/** Approved wording (the released extension's own words): the remedy after a card refusal where the popup copies card details. */
export const CARD_USE_COPY_BUTTONS = "Use the copy buttons instead.";
/** Approved wording (the released extension's own words): the remedy after a card refusal in Safari, where the app copies them. */
export const CARD_COPY_IN_APP = "Copy what you need from the andvari app.";
/** Approved wording (the released extension's own words): a card row's tooltip. */
export const COPY_CARD_DETAILS = "Copy card details";
/** Approved wording (the released extension's own words): the card fill button's tooltip; {0} the details the form asks for, {1} the page or provider. */
export const FILL_CARD_DETAILS_INTO = "Fill this card's {0} into {1}";
/** Approved wording (the released extension's own words): the card fill button's tooltip; {0} the page or provider. */
export const FILL_CARD_INTO = "Fill this card into {0}";
/** Approved wording (the released extension's own words): where a card fill goes, under the card; {0} the provider's documents, {1} the details it writes. */
export const FILL_DESTINATION_DETAILS = "Fill → {0}: {1}";
/** Approved wording (the released extension's own words): where a card fill goes, under the card; {0} the page's address. */
export const FILL_DESTINATION = "Fill → {0}";
/** Approved wording (the released extension's own words): the place a card goes when no provider is known. */
export const THE_PAGE = "the page";
/** Approved wording (the released extension's own words): the button that copies the card number. */
export const COPY_CARD_NUMBER = "Copy number";
/** Approved wording (the released extension's own words): the button that copies the expiry. */
export const COPY_CARD_EXPIRY = "Copy expiry (MM/YY)";
/** Approved wording (the released extension's own words): the button that copies the name on the card. */
export const COPY_CARD_NAME = "Copy name on card";
/** Approved wording (the released extension's own words): the button that copies the security code. */
export const COPY_CARD_CVV = "Copy security code";
/** Approved wording (the released extension's own words): a card detail's name inside a line: the number. */
export const CARD_DETAIL_NUMBER = "card number";
/** Approved wording (the released extension's own words): a card detail's name inside a line: the expiry. */
export const CARD_DETAIL_EXPIRY = "expiry date";
/** Approved wording (the released extension's own words): a card detail's name inside a line: the security code. */
export const CARD_DETAIL_CVV = "security code";
/** Approved wording (the released extension's own words): a card detail's name inside a line: the name on the card. */
export const CARD_DETAIL_NAME = "name on card";
/** Approved wording (the released extension's own words): a card detail's name inside a line: the card type. */
export const CARD_DETAIL_TYPE = "card type";
/** Approved wording (the released extension's own words): a card detail's name inside a line: the postal code. */
export const CARD_DETAIL_POSTAL = "postal code";
/** Approved wording (the released extension's own words): the remedy lead after a partial card fill where the popup copies card details. */
export const CARD_COPY_INSTEAD = "Copy instead:";
/** Approved wording (the released extension's own words): the remedy after a partial card fill in Safari. */
export const CARD_COPY_MISSING_IN_APP = "Copy what's missing from the andvari app.";
/** PLACEHOLDER: a partial card fill, the fields that could not be seen; {0} their names. The remedy follows it. */
export const CARD_FIELDS_UNSEEN = "The {0} field can't be seen on the page: scroll so it shows and fill again, or";
/** Approved wording: a partial card fill; {0} what was filled, {1} what was not. */
export const CARD_FILLED_SOME = "Filled {0}. Couldn't fill {1}.";
/** Approved wording: a card fill that filled none of the details asked for; {0} what was not filled. */
export const CARD_FILLED_NONE = "Couldn't fill {0}.";
/** Approved wording (the released extension's own words): the generated password's lead for screen readers. */
export const GENERATED_PASSWORD = "Generated password: ";
/** Approved wording (the released extension's own words): said to screen readers after Regenerate. */
export const NEW_PASSWORD_GENERATED = "New password generated";
/** Approved wording (the released extension's own words): said to screen readers after the password was copied. */
export const PASSWORD_COPIED = "Password copied";

// ---- the popup: sign-in, quick unlock, sign out

/** Approved wording (the released extension's own words): the unlock button while the password is worked on. */
export const UNSEALING = "Unsealing…";
/** Approved wording (the released extension's own words): the unlock button. */
export const UNLOCK = "Unlock";
/** Approved wording (the released extension's own words): the code button while the code is checked. */
export const VERIFYING = "Verifying…";
/** Approved wording (the released extension's own words): the code button. */
export const VERIFY = "Verify";
/** Approved wording (the released extension's own words): the code had fewer than 6 digits. */
export const ENTER_ALL_DIGITS = "Enter all 6 digits of the code.";
/** Approved wording (the released extension's own words): too many wrong one-time codes in this sign-in. */
export const TOO_MANY_WRONG_CODES = "Too many wrong codes — sign in again.";
/** Approved wording (the released extension's own words): the quick-unlock setting, on. */
export const QUICK_UNLOCK_IS_ON = "Quick unlock is on";
/** Approved wording (the released extension's own words): the quick-unlock setting, off. */
export const QUICK_UNLOCK_IS_OFF = "Quick unlock is off";
/** Approved wording (the released extension's own words): the button that turns quick unlock off. */
export const TURN_OFF = "Turn off";
/** Approved wording (the released extension's own words): the button that sets quick unlock up. */
export const SET_UP = "Set up";
/** Approved wording (the released extension's own words): the line while the device's unlock prompt opens. */
export const OPENING_UNLOCK_PROMPT = "Opening your device’s unlock prompt…";
/** Approved wording (the released extension's own words): the line while the device's setup prompt opens. */
export const OPENING_SETUP_PROMPT = "Opening your device’s setup prompt…";
/** Approved wording (the released extension's own words): device quick unlock was set up. */
export const DEVICE_QUICK_UNLOCK_ON = "Device quick unlock is on for this browser.";
/** Approved wording (the released extension's own words): PIN quick unlock was set up. */
export const QUICK_UNLOCK_ON_HERE = "Quick unlock is on for this browser.";
/** Approved wording (the released extension's own words): quick unlock was turned off. */
export const QUICK_UNLOCK_TURNED_OFF = "Quick unlock turned off.";
/** Approved wording (the released extension's own words): the sign-out button. */
export const SIGN_OUT = "Sign out";
/** Approved wording (the released extension's own words): the sign-out button after its first click. */
export const SIGN_OUT_CONFIRM = "Sign out? Click again to confirm";
/** Approved wording (the released extension's own words): what signing out removes, shown at its first click. */
export const SIGN_OUT_EXPLAINED = "Signing out removes this browser's quick unlock (PIN or biometric) and its saved session. Your vault on the server is untouched.";
/** Approved wording: at the sign-out's first click, when one login or card this browser captured on a page was not saved to the vault. */
export const SIGN_OUT_UNSAVED_ONE = "1 login or card this browser captured on a page hasn't been saved to your vault yet. Signing out deletes it.";
/** Approved wording: as above, more than one. {0} the count. */
export const SIGN_OUT_UNSAVED_MANY = "{0} logins or cards this browser captured on pages haven't been saved to your vault yet. Signing out deletes them.";
// Beside SIGN_OUT_UNSAVED_ONE/MANY at the sign-out's first click, for the conflict copies held unsent in this browser
// (sealed or in memory only): a sign-out deletes them.
/** Approved wording: at the sign-out's first click, when one conflict copy is still held unsent. */
export const SIGN_OUT_COPIES_ONE = "andvari is still sending 1 copy of a change made elsewhere. Signing out deletes the copy; that change is still in the item's history in the web vault and the andvari apps.";
/** Approved wording: as above, more than one. {0} the count. */
export const SIGN_OUT_COPIES_MANY = "andvari is still sending {0} copies of changes made elsewhere. Signing out deletes the copies; those changes are still in the items' history in the web vault and the andvari apps.";
/** Approved wording: at the lock's first click, when one capture was not saved (a page's password is not kept past a lock). */
export const LOCK_UNSAVED_ONE = "1 login or card this browser captured on a page hasn't been saved to your vault yet. Locking deletes it.";
/** Approved wording: as above, more than one. {0} the count. */
export const LOCK_UNSAVED_MANY = "{0} logins or cards this browser captured on pages haven't been saved to your vault yet. Locking deletes them.";
// Beside LOCK_UNSAVED_ONE/MANY at the lock's first click, for the conflict copies held unsent in this worker's memory
// only (a sealed copy outlives a lock and is never counted here).
/** Approved wording: at the lock's first click, when one conflict copy is held unsent in memory only. */
export const LOCK_COPIES_ONE = "andvari is still sending 1 copy of a change made elsewhere, and can't store it in this browser. Locking deletes the copy; that change is still in the item's history in the web vault and the andvari apps.";
/** Approved wording: as above, more than one. {0} the count. */
export const LOCK_COPIES_MANY = "andvari is still sending {0} copies of changes made elsewhere, and can't store them in this browser. Locking deletes the copies; those changes are still in the items' history in the web vault and the andvari apps.";
/**
 * Approved wording: above the unlock form, the next time the popup opens (once), when a lock or sign-out nobody was asked
 * about (the idle lock; the full sign-out after the server ended the session for good) deleted one capture unsaved.
 */
export const CAPTURES_LOST_ONE = "1 login or card this browser captured on a page wasn't saved to your vault before andvari locked or was signed out, so it was deleted.";
/** Approved wording: as above, more than one. {0} the count. */
export const CAPTURES_LOST_MANY = "{0} logins or cards this browser captured on pages weren't saved to your vault before andvari locked or was signed out, so they were deleted.";
/** Approved wording: at the first click of "Forget this server" on the options page, when one capture was not saved. */
export const FORGET_UNSAVED_ONE = "1 login or card captured on a page hasn't been saved to your vault yet. If you continue, it's lost.";
/** Approved wording: as above, more than one. {0} the count. */
export const FORGET_UNSAVED_MANY = "{0} logins or cards captured on pages haven't been saved to your vault yet. If you continue, they're lost.";
/** Approved wording: as above, when andvari could not tell (the worker did not answer the count). Never said as none. */
export const FORGET_UNSAVED_UNKNOWN = "andvari can't tell whether logins or cards captured on pages are still waiting to be saved. If you continue, any that are waiting are lost.";
/** Approved wording: the "Forget this server" button after its first click, over captures or when andvari cannot tell. */
export const FORGET_CONFIRM = "Forget anyway";
/** Approved wording: the options page's button that switches the server (Continue, or the Trust Gate's Connect) after its first click, over captures or when andvari cannot tell; the lines are FORGET_UNSAVED_*. */
export const SWITCH_CONFIRM = "Switch anyway";
/** Approved wording: the popup's "Forget this server" was chosen again too soon after its first click (two clicks in one
 *  turn, a double click, a held key), so it was not taken; shown above the line the first click said, which stays. Must
 *  say: read the line below first, then choose the button again to forget this server. */
export const FORGET_SERVER_READ_FIRST = "Read the line below first, then choose Forget anyway.";
/** Approved wording: under those lines while the vault is open and its session live: how to save them first. */
export const UNSAVED_SAVE_FIRST = "To keep them, choose Save on the page where each one was captured.";
/** Approved wording (the released extension's own words): the lock button (popup.html carries the same word until the page's words are filled at load). */
export const LOCK = "Lock";
/** Approved wording: the lock button after its first click, when captures would be lost. */
export const LOCK_CONFIRM = "Lock and lose them";
/** Approved wording (the released extension's own words): the options page could not be opened because no server is known right now. */
export const CANT_TELL_SERVER = "andvari can’t tell which server to open right now — close this window and try again.";
/** Approved wording (the released extension's own words): the connection test answered. */
export const SERVER_REACHABLE_DONE = "Server reachable.";
/** Approved wording: the server line while the server is stopped (fork or damaged record). */
export const SERVER_STOPPED = "Server stopped";
/** Approved wording (the released extension's own words): the server line while the worker did not say which server. */
export const SERVER_UNKNOWN = "Server unknown";
/** Approved wording (the released extension's own words): the server line's name for screen readers; {0} the server's address. */
export const CONNECTED_SERVER = "Connected server: {0}";
/** Approved wording (the released extension's own words): the Safari server line's details toggle. */
export const DETAILS = "Details";
/** Approved wording (the released extension's own words): the Face ID button while the app asks. */
export const WAITING_FOR_FACE_ID = "Waiting for Face ID…";
/** Approved wording (the released extension's own words): the Face ID button. */
export const UNLOCK_WITH_FACE_ID = "Unlock with Face ID";
/** Approved wording (the released extension's own words): Safari, the andvari app is locked. */
export const OPEN_APP_AND_UNLOCK = "Open andvari and unlock it, then try again.";
/** Approved wording (the released extension's own words): Safari, the andvari app could not be reached. */
export const APP_NOT_REACHED = "Couldn’t reach the andvari app. Open it once, then try again.";
/** Approved wording (the released extension's own words): an error the popup did not expect; {0} what it was. */
export const UNEXPECTED_PROBLEM = "andvari hit a problem: {0}";
/** Approved wording (the released extension's own words): Safari, the andvari app has no server chosen. */
export const APP_SERVER_NONE = "Choose your server in the andvari app. This extension uses the same one.";
/** Approved wording (the released extension's own words): Safari, the andvari app could not be asked which server. */
export const APP_SERVER_UNKNOWN = "andvari couldn’t ask the andvari app which server you use. Open the app once, then open this again.";

// ---- the options page

/** Approved wording (the released extension's own words): the options page's server line while andvari does not answer. */
export const OPTIONS_SERVER_NOT_ANSWERING = "unknown — andvari isn't answering. Close this page and open it again.";
/** Approved wording (the released extension's own words): the options page's server line while andvari's settings could not be loaded. */
export const OPTIONS_SERVER_UNSETTLED = "unknown — andvari couldn't load its settings, so it signs in nowhere. Close this page and open it again in a minute.";
/** PLACEHOLDER: the options page's server line while no server is chosen. */
export const OPTIONS_NO_SERVER_YET = "no server yet — choose “andvari” in the toolbar popup, or enter your own server below.";
/** Approved wording: the options page's heading over a stopped server. */
export const SERVER_CANT_BE_USED = "This server can't be used";
/** Approved wording: the options page's autofill line, on. */
export const AUTOFILL_INJECTION_ON = "Autofill on other sites: on";
/** Approved wording: the options page's autofill line, off. */
export const AUTOFILL_INJECTION_OFF = "Autofill on other sites: off";
/** Approved wording: the browser declined access to the server's address. */
export const ACCESS_DECLINED = "The browser didn't allow andvari to reach that server. Nothing changed.";
/** Approved wording (the released extension's own words): a server was chosen; {0} its address. */
export const CONNECTED_TO = "Connected to {0}. Sign in from the toolbar popup.";
/** Approved wording: a server was chosen, but autofill on other sites waits for the permission; {0} its address. */
export const CONNECTED_TO_AUTOFILL_OFF = "Connected to {0}. Autofill on other sites stays off until you allow andvari to read and change web pages: choose Continue again to allow it. Sign in from the toolbar popup.";
/** Approved wording (the released extension's own words): removing the data failed because andvari does not answer. */
export const PURGE_NOT_ANSWERING = "andvari isn't answering, so nothing was removed. Close this page and open it again.";
/** Approved wording: the remove button after its first click; {0} the server's address. */
export const PURGE_CONFIRM = "Remove this browser's data for {0} now";
/** Approved wording: what removing the data does. */
export const PURGE_NOTE = "This removes this browser's PIN and quick unlock, and what it keeps for that server. andvari's record of the server's identity stays: Forget this server removes that too. Your vault on the server is not affected.";
/** Approved wording (the released extension's own words): the remove button. */
export const PURGE_BUTTON = "Remove data for this server…";
/** Approved wording (the released extension's own words): the data was removed; {0} the server's address. */
export const PURGE_DONE = "Removed this browser's stored data for {0}.";
/** Approved wording (the released extension's own words): removing the data failed. */
export const PURGE_FAILED = "Couldn't remove the stored data.";

// ---- the quick-unlock window (connector)

/** Approved wording (the released extension's own words): the window was opened with nothing to do. */
export const CONNECTOR_NOTHING_TO_DO = "Nothing to do here — you can close this window.";
/** Approved wording (the released extension's own words): the window's heading, setting up. */
export const CONNECTOR_SET_UP_TITLE = "Set up quick unlock";
/** Approved wording (the released extension's own words): the window's heading, unlocking. */
export const CONNECTOR_UNLOCK_TITLE = "Unlock andvari";
/** Approved wording (the released extension's own words): the window's line, setting up. */
export const CONNECTOR_SET_UP = "Set up unlocking with your device’s biometrics or PIN.";
/** Approved wording (the released extension's own words): the window's line, unlocking. */
export const CONNECTOR_UNLOCK = "Confirm it’s you to unlock andvari.";
/** Approved wording (the released extension's own words): the line while the device's prompt is up. */
export const CONNECTOR_FOLLOW_PROMPT = "Follow your device’s prompt…";
/** Approved wording (the released extension's own words): the prompt was cancelled. */
export const CONNECTOR_CANCELLED = "Canceled — you can close this window and try again.";
/** Approved wording (the released extension's own words): the device has no biometric quick unlock. */
export const CONNECTOR_NO_BIO = "This device can’t do biometric quick unlock. Use a PIN instead.";
/** Approved wording (the released extension's own words): the line while setup finishes. */
export const CONNECTOR_FINISHING = "Finishing setup…";
/** Approved wording (the released extension's own words): the line while it unlocks. */
export const CONNECTOR_UNLOCKING = "Unlocking…";
/** Approved wording (the released extension's own words): setup is done. */
export const CONNECTOR_SET_UP_DONE = "Quick unlock is on ✓";
/** Approved wording (the released extension's own words): the unlock is done. */
export const CONNECTOR_UNLOCK_DONE = "Unlocked ✓ — reopen andvari.";
/** Approved wording (the released extension's own words): the window's last line. */
export const CONNECTOR_DONE = "Done — you can close this window and reopen andvari.";

// ---- in the page: toasts, the menu, the banners

/** Approved wording: the toast after a login was filled whose site asks for a one-time code. */
export const TOTP_COPIED_TOAST = "One-time code copied. Paste it when the site asks for it.";
/** Approved wording: the same toast's lead when the code could not be copied; the code follows. */
export const TOTP_SHOWN_TOAST = "One-time code:";
/** Approved wording (the released extension's own words): a card saved from the page. */
export const CARD_SAVED = "Card saved to your vault.";

// The save's result line, in place of the plain success words, when the other version's conflict copy landed with
// attached files left out because the server no longer holds them. {0} the saved item's name, {1} the file's name (one
// file) or the count (several), {2} the names, each in curly quotes, joined as “a”, “b” and “c”. saveoffer.ts
// copyLeftOutParts picks the form; the forms for an item with no name to show and for a one-time code add are these with
// the two swaps below.
/** Approved wording: one file left out, its name known. */
export const COPY_LEFT_OUT_ONE = "Saved. “{0}” also changed elsewhere, so andvari kept the other version as a copy, but left out its attached file “{1}”: the server no longer holds it for you.";
/** Approved wording: one file left out, its name not known. */
export const COPY_LEFT_OUT_ONE_UNNAMED = "Saved. “{0}” also changed elsewhere, so andvari kept the other version as a copy, but left out 1 attached file: the server no longer holds it for you.";
/** Approved wording: several files left out, every name known. */
export const COPY_LEFT_OUT_MANY = "Saved. “{0}” also changed elsewhere, so andvari kept the other version as a copy, but left out {1} attached files because the server no longer holds them for you: {2}.";
/** Approved wording: several files left out, not every name known. */
export const COPY_LEFT_OUT_MANY_UNNAMED = "Saved. “{0}” also changed elsewhere, so andvari kept the other version as a copy, but left out {1} attached files: the server no longer holds them for you.";
/** Approved wording: the plain success words each form starts with. */
export const COPY_LEFT_OUT_SAVED = "Saved.";
/** Approved wording: in place of COPY_LEFT_OUT_SAVED after a one-time code add. */
export const COPY_LEFT_OUT_CODE_ADDED = "One-time code added.";
/** Approved wording: the part of each left-out form that names the item. */
export const COPY_LEFT_OUT_NAMED = " “{0}” also changed elsewhere";
/** Approved wording: in place of COPY_LEFT_OUT_NAMED when the item has no name to show. */
export const COPY_LEFT_OUT_BLANK = " It also changed elsewhere";
/** Approved wording: the word before the last name of a list of file names. */
export const COPY_LEFT_OUT_LIST_AND = " and ";
// The save's result line while the other version's copy is held unsent in this browser's store: andvari keeps trying
// to send it, and the line asks the person to stay signed in until it is sent (the facts of the built code). The forms
// for an item with no name to show and for a one-time code add come by the two swaps above.
/** Approved wording: the line while the copy is held in this browser's store. */
export const COPY_WAITS = "Saved. “{0}” also changed elsewhere, so andvari is saving the other version as a copy. The server hasn't taken the copy yet: andvari is holding it in this browser and keeps trying to send it. Stay signed in to andvari in this browser until it's sent.";
// In place of COPY_WAITS, exactly when the held copy is in memory only.
/** Approved wording: the memory-only line, before its pointer. */
export const COPY_WAITS_MEMORY_ONLY = "Saved. “{0}” also changed elsewhere, so andvari is trying to save the other version as a copy. The server hasn't taken it yet, and andvari can't store it in this browser, so it may be lost before it's sent.";
/** Approved wording: the memory-only line's pointer, popup only: it needs the name, so never for an item with no name to show. */
export const COPY_WAITS_MEMORY_ONLY_POINTER = "The other version is still in “{0}”'s history in the web vault and the andvari apps.";
// The second line under a waiting copy's line, in the popup only (never the page's toast), while the copy's last refusal
// was quota_exceeded: YOURS for the personal vault or a vault this account owns (the extension has no trash, so it says
// where the trash is), THEIRS for a vault someone else owns.
/** Approved wording: the storage-full line under a waiting copy, in the popup, for the personal vault or a vault this account owns. */
export const COPY_WAITS_STORAGE_FULL_YOURS = "The copy is waiting because you're out of space on this server. To make room, delete items you no longer need and then delete them forever from the trash in the web vault or the andvari apps, or ask the operator for more space.";
/** Approved wording: the storage-full line under a waiting copy, in the popup, for a vault someone else owns. */
export const COPY_WAITS_STORAGE_FULL_THEIRS = "The copy is waiting because the vault's owner is out of space on this server: ask them to free up space.";
// A popup notice, said once, when a held copy landed without source files that downloaded but would not open on 3
// separate syncs. {0} the saved item's name, {1} the file's name (one file) or the count (several), {2} the names, each
// in curly quotes, joined as the left-out line joins them. The form for an item with no name to show by the swap below.
/** Approved wording: one file would not open, its name known. */
export const COPY_UNOPENED_ONE = "The copy of the change made elsewhere to “{0}” is saved, but its attached file “{1}” was left out: andvari couldn't open it.";
/** Approved wording: one file would not open, its name not known. */
export const COPY_UNOPENED_ONE_UNNAMED = "The copy of the change made elsewhere to “{0}” is saved, but 1 attached file was left out: andvari couldn't open it.";
/** Approved wording: several files would not open, every name known. */
export const COPY_UNOPENED_MANY = "The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out because andvari couldn't open them: {2}.";
/** Approved wording: several files would not open, not every name known. */
export const COPY_UNOPENED_MANY_UNNAMED = "The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out: andvari couldn't open them.";
/** Approved wording: the part of each not-opened form that names the item. */
export const COPY_UNOPENED_NAMED = "The copy of the change made elsewhere to “{0}” is saved, but";
/** Approved wording: in place of COPY_UNOPENED_NAMED when the item has no name to show. */
export const COPY_UNOPENED_BLANK = "A copy of a change made elsewhere is saved, but";
// A popup notice, said once, when a held copy is given up: the vault is now reader-only for this account or the held
// copy can't be read (with the pointer to the item's history), or the vault is no longer open to this account (no
// pointer). The forms for an item with no name to show by the swaps below.
/** Approved wording: the vault turned reader-only for this account, or the held copy can't be read. */
export const COPY_DROPPED_READER = "andvari couldn't save the copy of the change made elsewhere to “{0}”. That change is still in the item's history in the web vault and the andvari apps.";
/** Approved wording: the vault is no longer open to this account. */
export const COPY_DROPPED_GONE = "andvari couldn't save the copy of the change made elsewhere to “{0}”: you no longer have access to the vault it was in.";
/** Approved wording: the part of each given-up form that names the item. */
export const COPY_DROPPED_NAMED = "the copy of the change made elsewhere to “{0}”";
/** Approved wording: in place of COPY_DROPPED_NAMED when the item has no name to show. */
export const COPY_DROPPED_BLANK = "a copy of a change made elsewhere";
/** Approved wording: the reader form's pointer to the item's history. */
export const COPY_DROPPED_POINTER = "That change is still in the item's history in the web vault and the andvari apps.";
/** Approved wording: in place of COPY_DROPPED_POINTER when the item has no name to show. */
export const COPY_DROPPED_POINTER_BLANK = "That change is still in its item's history in the web vault and the andvari apps.";
// In place of the left-out and the not-opened lines, a popup notice said once, when one copy landed without files for
// both reasons (the server no longer holds some; others would not open). {0} the saved item's name, {1} the total left
// out (2 or more), {2} the names the server no longer holds, {3} the names that would not open, each list in curly
// quotes joined as the left-out line joins them. Never on the page's toast.
/** Approved wording: in the popup, every file name known. */
export const COPY_JOINED = "The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out. The server no longer holds {2} for you, and andvari couldn't open {3}.";
/** Approved wording: in the popup, not every name known. */
export const COPY_JOINED_UNNAMED = "The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out: the server no longer holds some for you, and andvari couldn't open the rest.";
/** Approved wording: for an item with no name to show: no item name and no file names. */
export const COPY_JOINED_BLANK = "A copy of a change made elsewhere is saved, but {1} attached files were left out: the server no longer holds some for you, and andvari couldn't open the rest.";
// A popup notice, said once per vault, when a kept value's, a moved copy's or a put back's own save met a change made
// elsewhere under the same item, and that change differs from what andvari saved and opens here: andvari's save stands
// and the change stays in the item's history. {0} the item's name as saved, its copy mark included, {1} the vault's
// shown name (the personal vault's is VAULT_ROW_PERSONAL); a vault with no name to show takes the forms without it.
// The page's toast takes only the two forms that name nothing.
/** Approved wording: one item, the item and the vault named. */
export const SAVED_OVER_ONE = "andvari saved “{0}” in “{1}” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps.";
/** Approved wording: one item named, in a vault with no name to show. */
export const SAVED_OVER_ONE_NO_VAULT = "andvari saved “{0}” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps.";
/** Approved wording: one item with no name to show; {0} the vault's shown name. */
export const SAVED_OVER_ONE_UNNAMED = "andvari saved an item in “{0}” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps.";
/** Approved wording: one item, nothing named: the popup's and the page's toast form. */
export const SAVED_OVER_ONE_BLANK = "andvari saved an item over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps.";
/** Approved wording: several items; {0} the count, {1} the vault's shown name. */
export const SAVED_OVER_MANY = "andvari saved {0} items in “{1}” over changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps.";
/** Approved wording: several items in a vault with no name to show: the popup's and the page's toast form; {0} the count. */
export const SAVED_OVER_MANY_NO_VAULT = "andvari saved {0} items over changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps.";
/** Approved wording (the released extension's own words): a card fill from the page needs the toolbar. */
export const OPEN_FROM_TOOLBAR_TO_FILL_CARD = "Open andvari from the toolbar to fill this card";
/** Approved wording (the released extension's own words): a fill wrote both the username and the password. */
export const LOGIN_FILLED = "Login filled";
/** Approved wording (the released extension's own words): a fill wrote the username only. */
export const USERNAME_FILLED = "Username filled";
/** Approved wording (the released extension's own words): a fill wrote the password only. */
export const PASSWORD_FILLED = "Password filled";
/** Approved wording (the released extension's own words): searching all logins needs the toolbar. */
export const SEARCH_FROM_TOOLBAR = "Click the andvari toolbar icon to search all your logins";
/** Approved wording (the released extension's own words): a generated password was filled. */
export const STRONG_PASSWORD_FILLED = "Strong password filled";
/** Approved wording: the banner's Not now, nothing was saved. */
export const NOTHING_CHANGED = "Nothing was changed.";
/** Approved wording (the released extension's own words): a login saved from the page. */
export const SAVED_TO_HOARD = "Saved to your vault.";
/** Approved wording (the released extension's own words): the in-page menu cannot be shown where it can't be confirmed unobstructed. */
export const MENU_UNCONFIRMED = "This browser can't confirm andvari's menu is unobstructed — use the andvari toolbar icon instead";
/** Approved wording (the released extension's own words): the in-page menu is covered by something on the page. */
export const MENU_COVERED = "Something on this page is covering andvari — use the andvari toolbar icon instead";
/** Approved wording (the released extension's own words): the card chip's name while locked. */
export const CARD_CHIP_LOCKED = "andvari is locked — click the andvari toolbar icon";
/** Approved wording (the released extension's own words): the card chip's name. */
export const CARD_CHIP = "Fill card with andvari";
/** Approved wording (the released extension's own words): the card chip's name for screen readers while locked. */
export const CARD_CHIP_LOCKED_LABEL = "andvari is locked — click the andvari toolbar icon. Press Alt plus Down Arrow to open andvari.";
/** Approved wording (the released extension's own words): the card chip's name for screen readers. */
export const CARD_CHIP_LABEL = "Fill card with andvari. Press Alt plus Down Arrow to open andvari.";
/** Approved wording (the released extension's own words): the in-page menu while locked. */
export const MENU_LOCKED = "Locked — click the andvari toolbar icon to unlock";
/** Approved wording (the released extension's own words): the in-page menu's name for screen readers; {0} the site's host. */
export const MENU_LABEL = "andvari — saved logins for {0}";
/** Approved wording (the released extension's own words): the in-page menu when no login is saved for the site; {0} its host. */
export const MENU_NO_LOGIN = "No saved login for {0}";
/** Approved wording (the released extension's own words): the in-page menu's row that fills a generated password. */
export const MENU_STRONG_PASSWORD = "Use a strong password";
/** Approved wording (the released extension's own words): the in-page menu's row that opens the search. */
export const MENU_SEARCH_ALL = "Search all logins…";
/** Approved wording (the released extension's own words): said to screen readers while the menu is locked. */
export const MENU_LOCKED_ANNOUNCE = "andvari is locked — click the andvari toolbar icon to unlock";
/** Approved wording (the released extension's own words): said to screen readers when no login is saved; {0} the site's host. */
export const MENU_NO_LOGIN_ANNOUNCE = "No saved login for {0}, arrows to browse";
/** Approved wording: said to screen readers, one login. */
export const MENU_LOGINS_ANNOUNCE_ONE = "{0} login. Use the arrow keys to choose.";
/** Approved wording: said to screen readers, {0} logins. */
export const MENU_LOGINS_ANNOUNCE = "{0} logins. Use the arrow keys to choose.";
/** Approved wording: the card banner, an update; {0} the card's name, {1} its masked line. */
export const UPDATE_CARD_OFFER = "Update the card {0} ({1})?";
/** Approved wording: the card banner, a new card; {0} the card's line. */
export const SAVE_CARD_OFFER = "Save the card {0} to andvari?";
/** Approved wording (the released extension's own words): the banner's button that updates. */
export const UPDATE = "Update";
/** Approved wording (the released extension's own words): the banner's button that saves. */
export const SAVE = "Save";
/** Approved wording: the shared-login notice's one button. */
export const OK = "OK";
/** Approved wording: the login banner for a login in a shared vault the write gate refuses, whose name reads; {0} the vault's name. */
export const SHARED_LOGIN_NOTICE = "This login is in the shared vault “{0}”, and andvari can't change it from this browser.";
/** Approved wording: as SHARED_LOGIN_NOTICE, where the vault's name cannot be read here. */
export const SHARED_LOGIN_NOTICE_UNNAMED = "This login is in a shared vault, and andvari can't change it from this browser.";
/** Approved wording: the login banner's name for a shared vault with no name known. No banner fills a slot with it now
 *  (the notice has its own unnamed line); kept for the wording page. */
export const A_SHARED_VAULT = "a shared vault";
/** Approved wording: the login banner, an update; {0} the login's name. No update reaches it now: every update's
 *  banner names its vault by kind (saveoffer.ts); kept for the wording page. */
export const UPDATE_PASSWORD_OFFER = "Update the password for {0}?";
/** Approved wording: the login banner, an update; {0} the login's name, {1} its username. No update reaches it now, as
 *  UPDATE_PASSWORD_OFFER. */
export const UPDATE_PASSWORD_OFFER_USER = "Update the password for {0} ({1})?";
/** Approved wording: the login banner, an update of a login in the personal vault; {0} the login's name, {1} the saved login's host, {2} always VAULT_ROW_PERSONAL. */
export const UPDATE_PASSWORD_OFFER_AT_IN = "Update the password for {0} at {1} in “{2}”?";
/** Approved wording: the login banner, an update of a login in the personal vault; {0} the login's name, {1} its username, {2} the saved login's host, {3} always VAULT_ROW_PERSONAL. */
export const UPDATE_PASSWORD_OFFER_USER_AT_IN = "Update the password for {0} ({1}) at {2} in “{3}”?";
/** Approved wording: the login banner, an update of a login in a shared vault whose name reads; {0} the login's name, {1} the saved login's host, {2} the vault's name. */
export const UPDATE_PASSWORD_OFFER_AT_IN_SHARED = "Update the password for {0} at {1} in the shared vault “{2}”?";
/** Approved wording: the login banner, an update of a login in a shared vault whose name reads; {0} the login's name, {1} its username, {2} the saved login's host, {3} the vault's name. */
export const UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED = "Update the password for {0} ({1}) at {2} in the shared vault “{3}”?";
/** Approved wording: the login banner, an update of a login in a shared vault whose name cannot be read here; {0} the login's name, {1} the saved login's host. */
export const UPDATE_PASSWORD_OFFER_AT_IN_SHARED_UNNAMED = "Update the password for {0} at {1} in a shared vault?";
/** Approved wording: the login banner, an update of a login in a shared vault whose name cannot be read here; {0} the login's name, {1} its username, {2} the saved login's host. */
export const UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED_UNNAMED = "Update the password for {0} ({1}) at {2} in a shared vault?";
/** Approved wording (the released extension's own words): the login banner's name for a login with none. */
export const THIS_LOGIN = "this login";
/** Approved wording: the login banner, a new login; {0} the site's host. */
export const SAVE_LOGIN_OFFER = "Save this login for {0} to andvari?";
/** Approved wording: the login banner, a new login for the personal vault; {0} the site's host, {1} always VAULT_ROW_PERSONAL. */
export const SAVE_LOGIN_OFFER_IN = "Save this login for {0} in “{1}”?";
/** Approved wording: the login banner, a new login for a shared vault whose name reads; {0} the site's host, {1} the vault's name. */
export const SAVE_LOGIN_OFFER_IN_SHARED = "Save this login for {0} in the shared vault “{1}”?";
/** Approved wording: the login banner, a new login for a shared vault whose name cannot be read here; {0} the site's host. */
export const SAVE_LOGIN_OFFER_IN_SHARED_UNNAMED = "Save this login for {0} in the shared vault you chose?";
/** Approved wording: the toolbar popup's switch of the vault a new login is saved in. */
export const SAVE_IN = "Save in";
/** Approved wording: the options page's heading of the default vault for new logins. */
export const DEFAULT_VAULT_LABEL = "Save new logins in";
/** Approved wording: the one line under the options page's default vault heading. */
export const DEFAULT_VAULT_HELP = "New logins you save in this browser go to this vault. A vault you choose in the toolbar popup is used instead until andvari locks or the browser closes, then it's this one again.";
/** Approved wording: the toast after a new login was saved in the personal vault; {0} always VAULT_ROW_PERSONAL. */
export const SAVED_IN = "Saved in “{0}”.";
/** Approved wording: the toast after a new login was saved in a shared vault whose name reads; {0} the vault's name. */
export const SAVED_IN_SHARED = "Saved in the shared vault “{0}”.";
/** Approved wording: the toast after a new login was saved in a shared vault whose name cannot be read here. */
export const SAVED_IN_SHARED_UNNAMED = "Saved in the shared vault you chose.";
/** Approved wording: added to the toast where an earlier try whose answer was lost went to another, shared vault; {0} its name. */
export const SAVED_ALSO_MAYBE_IN_SHARED = "An earlier try may also have saved it in the shared vault “{0}”. Everyone who has that vault can see it there.";
/** Approved wording: as SAVED_ALSO_MAYBE_IN_SHARED, where that vault's name cannot be read here. */
export const SAVED_ALSO_MAYBE_IN_SHARED_UNNAMED = "An earlier try may also have saved it in a shared vault. Everyone who has that vault can see it there.";
/** Approved wording: added to the toast where an earlier try whose answer was lost went to the personal vault. */
export const SAVED_ALSO_MAYBE_IN_PERSONAL = "An earlier try may also have saved it in your personal vault.";
/** Approved wording: the toolbar popup, the default or the switch names a vault the write gate refuses; {0} its name. */
export const DEFAULT_VAULT_NOT_WRITABLE = "andvari can't save new logins in the shared vault “{0}” from this browser right now. Choose another vault before you save.";
/** Approved wording: the save banner's press that saves this one login in the personal vault. */
export const SAVE_IN_PERSONAL = "Save in your personal vault instead";
/** Approved wording: as DEFAULT_VAULT_NOT_WRITABLE, where the vault's name cannot be read here. */
export const DEFAULT_VAULT_NOT_WRITABLE_UNNAMED = "andvari can't save new logins in the shared vault you chose from this browser right now. Choose another vault before you save.";
/** Approved wording: the save banner, a new login whose vault the write gate refuses; {0} the site's host, {1} the vault's name. */
export const SAVE_LOGIN_VAULT_NOT_WRITABLE = "andvari can't save this login for {0} in the shared vault “{1}” from this browser right now. Choose another vault in the toolbar popup, or save it in your personal vault.";
/** Approved wording: as SAVE_LOGIN_VAULT_NOT_WRITABLE, where the vault's name cannot be read here; {0} the site's host. */
export const SAVE_LOGIN_VAULT_NOT_WRITABLE_UNNAMED = "andvari can't save this login for {0} in the shared vault you chose from this browser right now. Choose another vault in the toolbar popup, or save it in your personal vault.";
/** Approved wording: the personal vault's row in the vault lists, written by andvari, never read from the vault. */
export const VAULT_ROW_PERSONAL = "Personal";
/** Approved wording: a shared vault's row name where its name cannot be read here. */
export const VAULT_ROW_NAME_UNKNOWN = "A shared vault";
/** Approved wording: a shared row's second line, role owner. */
export const VAULT_ROW_OWNER = "Shared vault · you own it";
/** Approved wording: a shared row's second line, role writer. */
export const VAULT_ROW_WRITER = "Shared vault · you can change its items";
/** Approved wording: a greyed shared row's second line, role reader. */
export const VAULT_ROW_READER = "Shared vault · you can only view its items";
/** Approved wording: a greyed shared row's second line, the vault not checked yet. */
export const VAULT_ROW_CHECKING = "Shared vault · checking…";
/** Approved wording: a greyed shared row's second line, the vault's history withheld. */
export const VAULT_ROW_WITHHELD = "Shared vault · read-only right now: the server is showing an older version of it";
/** Approved wording: a greyed shared row's second line, the vault's history not checked in this browser. */
export const VAULT_ROW_FAILED = "Shared vault · read-only right now: andvari can't check it in this browser";
/** Approved wording: a greyed shared row's second line, the vault frozen for good. */
export const VAULT_ROW_FROZEN = "Shared vault · read-only for good";
/** Approved wording: a greyed shared row's second line, the vault's delete waiting. */
export const VAULT_ROW_DELETED = "Shared vault · deleted (its owner can restore it)";
/**
 * Approved wording: a shared row's second line where another row's name reads the same and each
 * row's made time tells them apart; {0} the row's own second line (VAULT_ROW_OWNER and the rest), {1} when the vault was
 * made ("November 16, 9:31 PM").
 */
export const VAULT_ROW_SAME_NAME_MADE = "{0} · made {1}";
/**
 * Approved wording: as VAULT_ROW_SAME_NAME_MADE, where the made times cannot tell the rows apart
 * (not known here, or equal): the row's place among the rows of that name, ordered by vault id so it stays the same from
 * one opening to the next; {0} the row's own second line, {1} its place (1, 2, ...), {2} how many rows bear the name.
 */
export const VAULT_ROW_SAME_NAME_NTH = "{0} · {1} of {2} with this name";
/**
 * Approved wording: a shared row's owner line, straight under the name, for a vault that is not the person's own. {0}
 * the account's own contact record of the owner (cleaned as every shown name is), or VAULT_ROW_OWNER_NOT_A_CONTACT.
 */
export const VAULT_ROW_OWNED_BY = "Owned by {0}";
/** Approved wording: {0} of VAULT_ROW_OWNED_BY for an owner who is not one of the account's contacts with the log's
 *  owner key. Never a name. */
export const VAULT_ROW_OWNER_NOT_A_CONTACT = "someone you're not connected with";
/** Approved wording: the owner line of the person's own vault (the personal row, or a shared vault they own), alone. */
export const VAULT_ROW_YOURS = "Yours";
/** Approved wording (the released extension's own words): a typed password used for one other login. */
export const REUSED_ONE = "The password you just typed on this page is already used for another login — a unique one is safer.";
/** Approved wording (the released extension's own words): a typed password used for {0} other logins. */
export const REUSED_MANY = "The password you just typed on this page is already used for {0} other logins — a unique one is safer.";
/** Approved wording (the released extension's own words): a card's name when its brand is not known; its last four digits follow. */
export const CARD_FALLBACK_NAME = "Card";
/** Approved wording (the released extension's own words): a card's line when it holds no number. */
export const CARD_SUBTITLE_NO_NUMBER = "card";

// ---- the popup: the ask before a secret is shown, copied or filled into another site (askpanel.ts)

/** Approved wording: the ask's title before a secret is shown. */
export const ASK_TITLE_SHOW = "Confirm it's you to show this";
/** Approved wording: the ask's title before a secret is copied. */
export const ASK_TITLE_COPY = "Confirm it's you to copy this";
/** Approved wording: the ask's title before a login is filled into a site outside its own, which the person confirmed. */
export const ASK_TITLE_FILL = "Confirm it's you to fill this login here";
/** Approved wording: the ask's title before the ask is turned off (no 30-second line under it). */
export const ASK_TITLE_SETTING_OFF = "Confirm it's you to turn this off";
/** Approved wording: the line under the ask's title, before a show or a copy. */
export const ASK_LINE = "You won't be asked again for 30 seconds.";
/** Approved wording: the label of the ask's master-password field. */
export const ASK_PASSWORD_FIELD = "Master password";
/** Approved wording: the ask's press that answers with the typed master password. */
export const ASK_CONFIRM = "Confirm";
/** Approved wording: the ask's no, and the way back. */
export const ASK_CANCEL = "Cancel";
/** Approved wording: under the field, after a wrong master password. */
export const ASK_WRONG_PASSWORD = "That master password isn't right. Try again.";
/** Approved wording: under the field while the wait after wrong answers lasts; {0} the seconds left, counting down. */
export const ASK_WAIT = "Too many wrong tries. Try again in {0} seconds.";
/** Approved wording: as ASK_WAIT, one second left. */
export const ASK_WAIT_ONE = "Too many wrong tries. Try again in 1 second.";
/** Approved wording: on the lock screen after five wrong master passwords at the ask; the unlock takes the master password only. */
export const ASK_LOCKED_WRONG = "andvari locked because the master password was wrong 5 times. Unlock with your master password to carry on.";
/**
 * Approved wording: Safari, a show or a copy that the andvari app's handler refused because the ask takes the master
 * password only, which Safari can't ask for (nothing is released). Said for that refusal alone: never for a fill, a
 * failed or cancelled Face ID, an ask turned off, or a vault that can't open.
 */
export const ASK_SAFARI_MASTER_PASSWORD_ONLY = "andvari asks for your master password before it shows or copies this, and can't ask for it in Safari. Open the andvari app to show or copy it there.";
/**
 * Approved wording: Safari, a fill the person confirmed into a site outside the login's own, which the andvari app's
 * handler refused because the ask takes the master password only (nothing is filled). Said for that refusal alone:
 * never for a show or a copy, and never for a fill into one of the login's own sites, which is not asked.
 */
export const ASK_SAFARI_FILL_MASTER_PASSWORD_ONLY = "andvari asks for your master password before it fills this login here, and can't ask for it in Safari. Open the andvari app to copy the password there.";

/* ---- The passkey prompt: the extension's own window for one site's passkey request (passkeyprompt.ts) ---- */

/** Approved wording: the question when a site asks to create a passkey; {0} the site. */
export const PASSKEY_PROMPT_CREATE_TITLE = "Create a passkey for {0}?";
/** Approved wording: the label before the account name the site gave, at a create and at a sign-in; {1} that name, drawn apart as one safe line. */
export const PASSKEY_PROMPT_SITE_ACCOUNT = "Account on the site: {1}";
/** Approved wording: where a new passkey goes; {2} the andvari account, as PASSKEY_PROMPT_ACCOUNT_ON names it. */
export const PASSKEY_PROMPT_CREATE_VAULT = "Will be saved in your personal vault: {2}";
/** Approved wording: the consent press of a create. */
export const PASSKEY_PROMPT_CREATE_PRESS = "Create passkey";
/** Approved wording: the press beside every question, the locked one included, that hands the request on to the browser's own passkey dialog. */
export const PASSKEY_PROMPT_OTHER_OPTIONS = "Other options";
/** Approved wording: the question when a site asks to sign in with a passkey; {0} the site. */
export const PASSKEY_PROMPT_SIGNIN_TITLE = "Sign in to {0} with a passkey?";
/** Approved wording: where the passkey of a sign-in comes from; {2} the andvari account, as PASSKEY_PROMPT_ACCOUNT_ON names it. */
export const PASSKEY_PROMPT_SIGNIN_VAULT = "From your personal vault: {2}";
/** Approved wording: the andvari account in the prompt's vault lines; {0} the account's email, {1} its server as the master-password label names it. */
export const PASSKEY_PROMPT_ACCOUNT_ON = "{0} on {1}";
/** Approved wording: the consent press of a sign-in. */
export const PASSKEY_PROMPT_SIGNIN_PRESS = "Sign in";
/** Approved wording: above the rows when several passkeys fit a sign-in. */
export const PASSKEY_PROMPT_CHOOSE = "Choose an account on the site";
/** Approved wording: a create while andvari is locked; {0} the site. */
export const PASSKEY_PROMPT_UNLOCK_CREATE = "Unlock andvari to create a passkey for {0}.";
/** Approved wording: a sign-in while andvari is locked; {0} the site. */
export const PASSKEY_PROMPT_UNLOCK_SIGNIN = "Unlock andvari to sign in to {0} with a passkey.";
/** Approved wording: a create whose exclude list names a passkey andvari already has; {0} the site. */
export const PASSKEY_PROMPT_ALREADY_HAS = "andvari already has a passkey for your account on {0}, so no new one was created.";
/** Approved wording: the window's last state once the server holds the new passkey; {0} the site. */
export const PASSKEY_PROMPT_SAVED = "Passkey for {0} saved in your personal vault.";
/** Approved wording: as PASSKEY_PROMPT_SAVED, where the new passkey replaced an earlier one; {0} the site. */
export const PASSKEY_PROMPT_SAVED_REPLACED = "Passkey for {0} saved in your personal vault, replacing the earlier one.";
/** Approved wording: the window's last state when the site stopped waiting while the window was open; {0} the site. */
export const PASSKEY_PROMPT_SITE_GONE = "{0} stopped waiting, so andvari didn't answer it. Try again from the page.";
/** Approved wording: the window's last state when the new passkey was saved in a new login but the site stopped waiting before it got it; {0} the site. */
export const PASSKEY_PROMPT_SAVED_SITE_GONE = "andvari saved a passkey for {0} in a new login in your personal vault, but the site stopped waiting before it got it. The passkey most likely isn't set up on the site, so you can delete that login.";
/** Approved wording: the window's last state when the new passkey replaced an earlier one but the site stopped waiting before it got it; {0} the site. */
export const PASSKEY_PROMPT_REPLACED_SITE_GONE = "andvari replaced your passkey for {0}, but the site stopped waiting before it got the new one, so signing in there with a passkey may not work. The earlier passkey is in the login's history, which keeps its last 10 versions until the vault's key is changed. You can restore it from there.";
/** Approved wording: the window's last state when the answer to saving the new passkey was lost, so andvari can't tell whether it was saved, and the site was refused; {0} the site. */
export const PASSKEY_PROMPT_CANNOT_TELL = "andvari couldn't tell whether it saved your passkey for {0}, so the site wasn't given one. Check your personal vault: a new login may hold it, or it may have replaced your earlier passkey. If it did, the earlier one is in the login's history, which keeps its last 10 versions until the vault's key is changed.";
/** Approved wording: the window's last state when its link to andvari dropped before it gave an answer, or after "Other options"; {0} the site. */
export const PASSKEY_PROMPT_LINK_LOST = "This window lost its link to andvari, so nothing was saved or used, and {0} got nothing. Try again from the page.";
/** Approved wording: the window's last state when its link to andvari dropped after "Sign in" was pressed; {0} the site. */
export const PASSKEY_PROMPT_LINK_LOST_SIGNIN = "This window lost its link to andvari after you chose to sign in, so andvari can't tell whether {0} got your passkey. You may be signed in there: check the page, and if you aren't, try again.";
/** Approved wording: above the master-password field when the site asks andvari to verify the person at a create; {0} the site. */
export const PASSKEY_PROMPT_VERIFY_CREATE = "Confirm it's you to create a passkey for {0}";
/** Approved wording: as PASSKEY_PROMPT_VERIFY_CREATE, at a sign-in; {0} the site. */
export const PASSKEY_PROMPT_VERIFY_SIGNIN = "Confirm it's you to sign in to {0}";
/** Approved wording: the window's last state after "Create passkey" when nothing was kept; {0} the site. */
export const PASSKEY_PROMPT_NOT_SAVED = "andvari couldn't make sure the passkey for {0} was saved, so the site wasn't given one. Try again from the page.";
/** Approved wording: drawn under the field, in red, when the same request asks again after a wrong master password. */
export const PASSKEY_PROMPT_WRONG_PASSWORD = "That master password isn't right. Try again.";
/** Approved wording: the window's last state when andvari locked or was signed out while a question stood, and the site was refused; {0} the site. */
export const PASSKEY_PROMPT_LOCKED_END = "andvari locked or was signed out, so nothing was saved or used, and {0} got nothing. Unlock or sign in to andvari, then try again from the page.";
/** Approved wording: the window's last state after the fifth wrong master password locked andvari. */
export const PASSKEY_PROMPT_LOCKED_WRONG = "andvari locked because the master password was wrong 5 times. Unlock with your master password to carry on.";

// ---- the popup: the notice of items the per-item counter kept off (itemreplay.ts)

/** Approved wording: the popup's notice of an older version of an item the server sent as if it were new, kept off while the newer version held here stays the item: one item, in a vault with no name to show; a warning. */
export const ITEM_REPLAY_OLDER_ONE = "The server sent an older version of an item as if it were new. andvari didn't show it and kept the newer version it already had. You can see the item's earlier versions in the web vault or the andvari apps. The server may be misbehaving: if it happens again, ask the server's admin.";
/** Approved wording: the popup's notice of an older version of an item the server sent as if it were new, kept off while the newer version held here stays the item: {0} items (a number above one), in a vault with no name to show; a warning. */
export const ITEM_REPLAY_OLDER_MANY = "The server sent older versions of {0} items as if they were new. andvari didn't show them and kept the newer versions it already had. You can see the items' earlier versions in the web vault or the andvari apps. The server may be misbehaving: if it happens again, ask the server's admin.";
/** Approved wording: the popup's notice of an older version of an item the server sent as if it were new, kept off while the newer version held here stays the item: one item, in the vault shown as {0}; a warning. */
export const ITEM_REPLAY_OLDER_VAULT_ONE = "The server sent an older version of an item in \u201c{0}\u201d as if it were new. andvari didn't show it and kept the newer version it already had. You can see the item's earlier versions in the web vault or the andvari apps. The server may be misbehaving: if it happens again, ask the server's admin.";
/** Approved wording: the popup's notice of an older version of an item the server sent as if it were new, kept off while the newer version held here stays the item: {0} items (a number above one), in the vault shown as {1}; a warning. */
export const ITEM_REPLAY_OLDER_VAULT_MANY = "The server sent older versions of {0} items in \u201c{1}\u201d as if they were new. andvari didn't show them and kept the newer versions it already had. You can see the items' earlier versions in the web vault or the andvari apps. The server may be misbehaving: if it happens again, ask the server's admin.";
/** Approved wording: the popup's notice of an older version of an item the server sent as if it were new, with no newer version held here, so the item is neither listed nor filled: one item, in a vault with no name to show; a warning. */
export const ITEM_REPLAY_SET_ASIDE_ONE = "The server sent an older version of an item as if it were new, so andvari isn't showing or filling it in this browser. You can see the item's earlier versions in the web vault or the andvari apps. The server may be misbehaving: if it happens again, ask the server's admin.";
/** Approved wording: the popup's notice of an older version of an item the server sent as if it were new, with no newer version held here, so the item is neither listed nor filled: {0} items (a number above one), in a vault with no name to show; a warning. */
export const ITEM_REPLAY_SET_ASIDE_MANY = "The server sent older versions of {0} items as if they were new, so andvari isn't showing or filling them in this browser. You can see the items' earlier versions in the web vault or the andvari apps. The server may be misbehaving: if it happens again, ask the server's admin.";
/** Approved wording: the popup's notice of an older version of an item the server sent as if it were new, with no newer version held here, so the item is neither listed nor filled: one item, in the vault shown as {0}; a warning. */
export const ITEM_REPLAY_SET_ASIDE_VAULT_ONE = "The server sent an older version of an item in \u201c{0}\u201d as if it were new, so andvari isn't showing or filling it in this browser. You can see the item's earlier versions in the web vault or the andvari apps. The server may be misbehaving: if it happens again, ask the server's admin.";
/** Approved wording: the popup's notice of an older version of an item the server sent as if it were new, with no newer version held here, so the item is neither listed nor filled: {0} items (a number above one), in the vault shown as {1}; a warning. */
export const ITEM_REPLAY_SET_ASIDE_VAULT_MANY = "The server sent older versions of {0} items in \u201c{1}\u201d as if they were new, so andvari isn't showing or filling them in this browser. You can see the items' earlier versions in the web vault or the andvari apps. The server may be misbehaving: if it happens again, ask the server's admin.";
/** Approved wording: the popup's notice of a change the server sent to an item after it was deleted, so the item stays deleted: one item, in a vault with no name to show; a plain notice. */
export const ITEM_REPLAY_DELETED_ONE = "The server sent a change to an item after it was deleted. The change may have been made on another device before the delete, or in an older version of andvari. The item stays deleted in this browser. If you need it back, look for it in the web vault or the andvari apps.";
/** Approved wording: the popup's notice of a change the server sent to an item after it was deleted, so the item stays deleted: {0} items (a number above one), in a vault with no name to show; a plain notice. */
export const ITEM_REPLAY_DELETED_MANY = "The server sent changes to {0} items after they were deleted. The changes may have been made on another device before the delete, or in an older version of andvari. The items stay deleted in this browser. If you need them back, look for them in the web vault or the andvari apps.";
/** Approved wording: the popup's notice of a change the server sent to an item after it was deleted, so the item stays deleted: one item, in the vault shown as {0}; a plain notice. */
export const ITEM_REPLAY_DELETED_VAULT_ONE = "The server sent a change to an item in \u201c{0}\u201d after it was deleted. The change may have been made on another device before the delete, or in an older version of andvari. The item stays deleted in this browser. If you need it back, look for it in the web vault or the andvari apps.";
/** Approved wording: the popup's notice of a change the server sent to an item after it was deleted, so the item stays deleted: {0} items (a number above one), in the vault shown as {1}; a plain notice. */
export const ITEM_REPLAY_DELETED_VAULT_MANY = "The server sent changes to {0} items in \u201c{1}\u201d after they were deleted. The changes may have been made on another device before the delete, or in an older version of andvari. The items stay deleted in this browser. If you need them back, look for them in the web vault or the andvari apps.";
/** Approved wording: the press at the end of each line of the popup's item-replay notice, which hides that line until the lock (the web's word for the same notices). */
export const ITEM_REPLAY_DISMISS = "Dismiss";
