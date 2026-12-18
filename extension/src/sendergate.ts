/**
 * Security review 2026-10, branch A14 (F3, F4, F11): the service worker's ONE sender gate.
 *
 * `runtime.onMessage` hears every context of this extension: our own pages (popup, options,
 * biometric connector) AND every content script, i.e. every web page's frame. Content scripts send
 * a known, small set of messages. Everything else in the protocol is meant for our pages only, but
 * that rule lived in per-handler checks, and some handlers had none: `cardItems` listed every card
 * to any frame, `enrollQuickUnlock` let a page-side context replace the user's PIN (and later redeem
 * it with `unlockWithPin`), and `unlock` / `unlockTotp` could sign the extension into an account the
 * page chose, after which the user's saves went to that account.
 *
 * The rule here: a type in [CONTENT_SENT] passes from any sender (its handler keeps its own
 * checks, e.g. `reveal`'s host gate). Every other type needs an EXTENSION-PAGE sender, judged by
 * `sender.url` starting with `chrome.runtime.getURL("")` — `chrome-extension://<id>/` on Chrome,
 * `moz-extension://<uuid>/` on Firefox - and, where the browser sets `sender.origin`, by that origin
 * being this extension's own. The browser sets `sender.url` from the frame's committed
 * URL; a content script's is the web page's. NOT `sender.tab === undefined`: the options page
 * (options_ui open_in_tab) and the connector window (windows.create type "popup") both have a tab.
 *
 * The per-handler checks (`allItems`, `reveal`, `totp`, `purgeServerData`, …) stay as they are;
 * this is an extra layer in front of them and only ever narrows who may send what.
 *
 * Chrome-free on purpose: background.ts is not node-importable, so the decision is tested here and
 * the call sites are pinned from sendergate.test.ts.
 */
import type { Req, Res } from "./messages";

type ReqType = Req["type"];
export type SenderClass = "content" | "extension";

/**
 * Every message type, classified. "content" = content.ts or passkey-relay.ts (the only content-side modules that
 * send; sendergate.test.ts re-derives the set from their import closures) sends it. "extension" = only our
 * own pages may. `satisfies Record<ReqType, …>` makes `tsc` refuse a new Req type that is not
 * listed here, and the test refuses one at `npm test` time too.
 */
export const SENDER_CLASS = {
  // ---- sent by content scripts ----
  matches: "content",
  reveal: "content",
  generate: "content",
  passwordReuse: "content",
  capturedCredential: "content",
  pendingSave: "content",
  resolvePendingSave: "content",
  openPopupForSave: "content",
  openPopupForSearch: "content",
  pageInfo: "content",
  scheduleClipboardClear: "content",
  cardFormInfo: "content",
  cardChipOffer: "content",
  openPopupForCards: "content",
  captureCard: "content",
  resolvePendingCardSave: "content",
  revealCardForFill: "content",
  passkeyRequest: "content", // passkey-relay.ts, not content.ts (a build with passkeys switched on registers it)
  // ---- our extension pages only ----
  status: "extension",
  // Design 2026-11-15 §4.4, §12.2: the server choice and its card pin, from our own pages only.
  chooseServer: "extension",
  confirmServer: "extension",
  forgetServer: "extension",
  forgetEarlierAccount: "extension",
  followServerChange: "extension",
  deferServerChange: "extension",
  unlock: "extension",
  unlockTotp: "extension",
  cancelTotp: "extension",
  lock: "extension",
  signOut: "extension",
  unlockWithPin: "extension",
  enrollQuickUnlock: "extension",
  unlockWithBio: "extension",
  enrollQuickUnlockBio: "extension",
  disableQuickUnlock: "extension",
  dismissQuickUnlockOffer: "extension",
  dismissCopyNotices: "extension",
  // A line of the item-replay notice is dismissed from the popup only; a page never hides one.
  dismissItemReplay: "extension",
  purgeServerData: "extension",
  ping: "extension",
  allItems: "extension",
  reuseNotice: "extension",
  cardItems: "extension",
  // Where a new login is saved: listed and chosen from our own pages only; a page never moves the switch.
  saveVaults: "extension",
  setSaveVault: "extension",
  fillFromPopup: "extension",
  revealCardField: "extension",
  // A page-side caller could once link only its own host; content.ts no longer sends this at all.
  linkUri: "extension",
  totp: "extension",
  setTotp: "extension",
  updateStatus: "extension",
  cardFillOffers: "extension",
  clearCardChoices: "extension",
  fillCardFromPopup: "extension",
  // A15: the server choice is a message now, not a storage write a content script could also make.
  serverInfo: "extension",
  // Safari: the app's server is adopted only on our own popup's word (and the worker's own start).
  appServer: "extension",
  appServerAnswer: "extension",
  serverDiag: "extension",
  appUnlock: "extension",
  // The ask before a secret is shown or copied (askagain.ts): only our own pages may read it, answer it, cancel it,
  // change the setting or ask for a value. A content script carries our own id, so the id never counts.
  askState: "extension",
  requestSecret: "extension",
  answerAsk: "extension",
  cancelAsk: "extension",
  setAskAgain: "extension",
} as const satisfies Record<ReqType, SenderClass>;

type ExtensionOnly = { [K in ReqType]: (typeof SENDER_CLASS)[K] extends "extension" ? K : never }[ReqType];

/**
 * What an extension-page-only message answers any other sender: that message's existing refusal
 * or empty shape, checked against its own `Res<…>` by the mapped type. Nothing here carries data —
 * no lock state, no email, no counts — and the handler never runs, so no state changes (a refused
 * `unlockTotp` leaves the pending challenge alone; a refused `lock` locks nothing).
 */
const REFUSALS: { [K in ExtensionOnly]: Res<K> } = {
  status: {
    unlocked: false,
    count: 0,
    email: null,
    cardNotice: null,
    lockNotice: null,
    timerNotice: null,
    quickUnlock: { enrolled: false, armed: false, attemptsRemaining: 0, offerDismissed: false, kind: null },
    totpPending: null,
    waitingGrants: 0,
    serverEnded: false,
    wrongVault: 0,
    rememberedEmail: null,
    unsavedCaptures: 0,
    capturesLost: 0,
  },
  chooseServer: { ok: false, code: "not_allowed" },
  confirmServer: { ok: false, code: "not_allowed" },
  forgetServer: { ok: false },
  forgetEarlierAccount: { ok: false, code: "not_offered" },
  followServerChange: { ok: false, code: "not_allowed" },
  deferServerChange: { ok: false },
  // "aborted" is the protocol's benign no-op code (the popup just re-renders); a page gets no hint.
  unlock: { ok: false, code: "aborted" },
  unlockTotp: { ok: false, code: "aborted" },
  cancelTotp: { ok: false },
  lock: { ok: false },
  signOut: { ok: false },
  unlockWithPin: { ok: false, code: "aborted" },
  enrollQuickUnlock: { ok: false, code: "need_full_unlock" },
  unlockWithBio: { ok: false, code: "aborted" },
  enrollQuickUnlockBio: { ok: false, code: "need_full_unlock" },
  disableQuickUnlock: { ok: false },
  dismissQuickUnlockOffer: { ok: false },
  dismissCopyNotices: { ok: false },
  dismissItemReplay: { ok: false },
  purgeServerData: { ok: false },
  ping: { ok: false },
  allItems: { locked: true, items: [] },
  reuseNotice: null,
  cardItems: { locked: true, items: [] },
  saveVaults: { locked: true, offered: false, rows: [], chosen: null, defaultId: null, refused: null },
  setSaveVault: { ok: false },
  fillFromPopup: { ok: false, code: "not_allowed", error: "not allowed from a page" },
  revealCardField: { ok: false, error: "not allowed from a page" },
  linkUri: { ok: false, error: "not allowed from a page" },
  totp: { ok: false },
  setTotp: { ok: false, code: "not_allowed", error: "popup only" },
  updateStatus: { current: "", latest: null, chromeUrl: null, firefoxUrl: null, quietReason: null },
  cardFillOffers: { fillable: false, origin: null, frames: [], pageFormOnly: false },
  clearCardChoices: { ok: false },
  fillCardFromPopup: { ok: false, code: "not_allowed", error: "not allowed from a page" },
  serverInfo: { url: "", trustedStore: false, block: null },
  appServer: { app: "unavailable" },
  appServerAnswer: { app: "unavailable" },
  serverDiag: null,
  appUnlock: { ok: false, state: "unavailable" },
  // A page reads no ask, gets no value, opens nothing and changes nothing.
  askState: { ask: null, askAgainOn: true },
  requestSecret: { value: null },
  answerAsk: { answer: "wrong" },
  cancelAsk: { ok: false },
  setAskAgain: { ok: false },
};

/** The two halves of [SENDER_CLASS], for the tests and for readers. */
export const CONTENT_SENT: readonly ReqType[] = (Object.keys(SENDER_CLASS) as ReqType[]).filter((t) => SENDER_CLASS[t] === "content");
export const EXTENSION_ONLY: readonly ReqType[] = (Object.keys(SENDER_CLASS) as ReqType[]).filter((t) => SENDER_CLASS[t] === "extension");

/** `chrome.runtime.getURL("")` has exactly this shape on both engines. Anything else (an empty
 *  string would make every URL "start with" it) fails closed. */
const EXTENSION_BASE_RE = /^[a-z][a-z0-9+.-]*-extension:\/\/[^/?#]+\/$/;

/** What the gate reads of a sender: the fields the browser sets. */
export type GateSender = { url?: string; origin?: string };

/**
 * Maps the letters A-Z to a-z and leaves every other character as it is. An engine may serialize the
 * host of `sender.origin` in another letter case than the extension base (an upper-case UUID in one,
 * lower case in the other), so the origin check compares both through this fold. Only A-Z: a full
 * Unicode lower-casing also maps characters outside ASCII onto ASCII letters (the KELVIN SIGN becomes
 * "k"), which would let a different origin string compare equal to ours.
 */
function foldAsciiCase(s: string): string {
  let out = "";
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i);
    out += c >= 65 && c <= 90 ? String.fromCharCode(c + 32) : s.charAt(i);
  }
  return out;
}

/**
 * True when [origin] is this extension's own: a string equal to the base without its trailing slash, or to the
 * base with it, ignoring only the case of A-Z. Anything else, a non-string included, is not ours.
 */
function isOwnOrigin(origin: unknown, extensionBase: string): boolean {
  if (typeof origin !== "string") return false;
  const folded = foldAsciiCase(origin);
  return folded === foldAsciiCase(extensionBase.slice(0, -1)) || folded === foldAsciiCase(extensionBase);
}

/**
 * True when [sender] is one of THIS extension's pages (popup, options, connector, offscreen): `sender.url` is a page
 * of this extension AND, where the browser sets `sender.origin` (Chrome, Safari), that origin is this extension's own.
 * Another extension's page, or a frame with a web or opaque origin, can name our page's URL; Firefox sets no origin,
 * and its URL decides. No sender at all is never ours.
 */
export function isExtensionPageSender(sender: GateSender | undefined, extensionBase: string): boolean {
  if (!EXTENSION_BASE_RE.test(extensionBase)) return false;
  if (sender === undefined || sender === null) return false;
  if (sender.origin !== undefined && !isOwnOrigin(sender.origin, extensionBase)) return false;
  return typeof sender.url === "string" && sender.url.startsWith(extensionBase);
}

/** Whether [type] may come from [sender] at all (the gate's verdict, without the refusal). */
export function senderMaySend(type: string, sender: GateSender | undefined, extensionBase: string): boolean {
  if (isExtensionPageSender(sender, extensionBase)) return true;
  return Object.hasOwn(SENDER_CLASS, type) && SENDER_CLASS[type as ReqType] === "content";
}

/** The gate's verdict: let the message through, or answer it with [answer] instead (a refusal can
 *  itself be `null` — `reuseNotice`'s empty answer — hence the explicit flag). */
export type GateVerdict = { refused: false } | { refused: true; answer: unknown };

/**
 * The gate. Refused ⇒ the answer to send instead of running the handler: the type's own refusal
 * shape (a fresh copy), or `{ok:false}` for a type that is not in the protocol at all.
 */
export function senderGate(type: string, sender: GateSender | undefined, extensionBase: string): GateVerdict {
  if (senderMaySend(type, sender, extensionBase)) return { refused: false };
  if (Object.hasOwn(REFUSALS, type)) return { refused: true, answer: structuredClone(REFUSALS[type as ExtensionOnly]) };
  return { refused: true, answer: { ok: false } };
}
