/**
 * Content script — thin wiring between the pure detection engine (detect.ts), the shadow-DOM
 * UI layer (content-ui.ts), and the service worker (messages.ts contract). Runs in every
 * http(s) frame (all_frames); srcdoc/about:blank frames have an empty hostname and are skipped
 * entirely. The SW holds the decrypted vault and enforces the reveal rules — a secret reaches
 * this frame only host-bound or popup-granted (ZK). Cross-site picks happen in the popup.
 */
import {
  cardChipIsOpen,
  closeCardChip,
  repositionCardChip,
  closeDropdown,
  dropdownWillConsumeEnter,
  isOwnUiHost,
  openDropdown,
  showCardChip,
  showCardSaveBanner,
  showSaveBanner,
  showToast,
  type DropdownState,
} from "./content-ui";
import { ReuseCustody, shouldAskReuse } from "./reusealert.ts";
import { deriveCardWrite, parseExpiryParts, radioIndexFor, splitPan, verifyLanded, verifySplitPanLanded, type CardTargetMeta, type CardWrite } from "./cardfill";
import { digitsOnly, luhnValid, padMonth, yearTo4 } from "./card";
import { bumpLabelGeneration, chooseEnteredCapture, fieldWrapperOf, findCardForms, findLoginForms, isMaskedCode, isSubmitLike, labelSourcesOf, MIN_OPACITY, probeVisibility, proxiedAtFill, visibilityOf, type CardFieldKind, type CardForm, type CardFormFieldRef, type FillableControl, type LoginForm } from "./detect";
import { isCardEntryDocument, isCardProviderOrigin, providerAccountOf } from "./cardproviders";
import { frameCounts } from "./cardrelease";
import { ChoiceReport, choiceTaken, endLateLooks, fieldHolds, fieldViewOf, noteTake, noteTakeWith, type FieldView } from "./choicereport";
import { copyToastParts, savedToast, savedToastParts, saveOfferCopy, sharedLoginNotice } from "./saveoffer";
import * as T from "./copy";
/**
 * In-page card fill is in this build (cardfillflag.ts), read straight from build.mjs's define as the worker reads it: every
 * card chip, choice, report and fill path below is gated on it, so esbuild folds each gate and a build without card fill
 * bundles none of them (cardfillflag.test.ts and build.mjs check). Card capture (a card typed into a checkout, offered
 * for saving) and the login fill's card-field guards are not in-page card fill, and stay in every build.
 */
declare const __ANDVARI_CARDFILL__: boolean;
import { fillErrorCopy, saveErrorCopy, SAVE_SENT_TO_APP, SAVE_UNLOCK_PROMPTED, SAVE_UNLOCK_TOOLBAR, SAVED_IN_OTHER_ACCOUNT } from "./errors";
import {
  send,
  type CaptureCardFields,
  type CardFillFields,
  type CardFillOutcome,
  type FillOutcome,
  type PendingCardSave,
  type PendingSave,
  type Req,
  type RevealedSecret,
  type Res,
  type TabMsg,
} from "./messages";

const isTop = window.self === window.top;

/** sendMessage rejects while the SW restarts or after an extension reload orphans this script —
 *  every caller degrades to "do nothing" instead of throwing into the page's console. */
function safeSend<T extends Req["type"]>(req: Extract<Req, { type: T }>): Promise<Res<T> | undefined> {
  return send(req).catch(() => undefined);
}

// ---- §3 shadow DOM (Tier 2, F14) ----
// Open AND closed roots join the scan scopes: chrome.dom.openOrClosedShadowRoot (Chrome) /
// el.openOrClosedShadowRoot (Firefox content scripts) / el.shadowRoot. OPEN-shadow logins get
// dropdown + fill + input capture; CLOSED-shadow gets popup-driven fill only (composedPath
// truncates at closed boundaries — our own dropdown host relies on exactly that).

const SHADOW_MAX_DEPTH = 8;
const SHADOW_MAX_ROOTS = 64;
const SHADOW_MAX_VISITED = 20_000;

/** The cached root list. [U16]: re-swept ONLY on childList-bearing mutation ticks (attribute
 *  toggles cannot create shadow roots; the walk is ~130k API calls/s worst case if run per
 *  attribute tick). `attachShadow` on an existing element stays invisible until the next
 *  childList tick — accepted residual. Pin: shadow-free pages stay byte-identical (roots=[]). */
let shadowRoots: ShadowRoot[] = [];

/** [U16] one observer PER root (a shared observer has no per-root unobserve), reconciled each
 *  sweep, hard-capped at SHADOW_MAX_ROOTS live. */
const shadowObservers = new Map<ShadowRoot, MutationObserver>();

function shadowRootOf(el: Element): ShadowRoot | null {
  try {
    const sr = chrome.dom?.openOrClosedShadowRoot?.(el as HTMLElement);
    if (sr) return sr;
  } catch {
    /* chrome.dom unavailable / detached element — fall through to the standard probes */
  }
  const ff = (el as Element & { openOrClosedShadowRoot?: ShadowRoot | null }).openOrClosedShadowRoot;
  return ff ?? el.shadowRoot;
}

/** Recursive root discovery via TreeWalker. Caps are per sweep and stop DISCOVERY while keeping
 *  everything already found ([U16] — partial beats nothing). Roots land in document order, so
 *  the first-64 are the page's first-64. */
function sweepShadowRoots(): void {
  const roots: ShadowRoot[] = [];
  let visited = 0;
  let stopped = false;
  const walk = (scope: Document | ShadowRoot, depth: number): void => {
    const w = document.createTreeWalker(scope, NodeFilter.SHOW_ELEMENT);
    for (let n = w.nextNode(); n !== null && !stopped; n = w.nextNode()) {
      if (++visited > SHADOW_MAX_VISITED) {
        stopped = true;
        return;
      }
      // Our own closed-shadow UI host is opaque to the scan: chrome.dom pierces closed roots, so
      // without this the sweep would observe our dropdown/toast root and every render would loop
      // back through onMutations. Skip the host AND its subtree (never descend into our own UI).
      if (isOwnUiHost(n as Element)) continue;
      const sr = shadowRootOf(n as Element);
      if (sr === null) continue;
      if (roots.length >= SHADOW_MAX_ROOTS) {
        stopped = true;
        return;
      }
      roots.push(sr);
      if (depth < SHADOW_MAX_DEPTH) walk(sr, depth + 1);
    }
  };
  walk(document, 1);
  shadowRoots = roots;
  reconcileShadowObservers();
}

/** The §7 observer options, shared by the document observer and every per-root observer — the
 *  attributeFilter literal is PINNED verbatim (extension-pins): a CSS-toggle reveal (class/style/
 *  hidden flip on a pre-rendered checkout) must re-scan; attribute ticks reuse the cached root
 *  list and label cache under the same 150 ms debounce; the sig guard stops redundant sends. */
const OBSERVE_OPTS: MutationObserverInit = { childList: true, subtree: true, attributes: true, attributeFilter: ["class", "style", "hidden"] };

function reconcileShadowObservers(): void {
  const live = new Set(shadowRoots);
  for (const [root, ob] of shadowObservers) {
    if (!live.has(root) || !root.host.isConnected) {
      ob.disconnect(); // per-observer disconnect — the reconcile IS the unobserve
      shadowObservers.delete(root);
    }
  }
  for (const root of shadowRoots) {
    if (shadowObservers.size >= SHADOW_MAX_ROOTS) break; // hard cap on LIVE observers
    if (shadowObservers.has(root)) continue;
    const ob = new MutationObserver(onMutations);
    ob.observe(root, OBSERVE_OPTS);
    shadowObservers.set(root, ob);
  }
}

/** Every scan scope, document first then roots in discovery (document) order — findLoginForms/
 *  findCardForms run per scope and concatenate, keeping document-order semantics. */
function scanScopes(): (Document | ShadowRoot)[] {
  return [document, ...shadowRoots];
}

// ---- form scan, cached per animation frame (focusin/input storms reuse one scan) ----

let formsCache: LoginForm[] | null = null;
function scanForms(): LoginForm[] {
  if (!formsCache) {
    formsCache = scanScopes().flatMap((s) => findLoginForms(s));
    requestAnimationFrame(() => {
      formsCache = null;
    });
  }
  return formsCache;
}

/** [K2] the card mirror of formsCache. allCardForms was UNCACHED — a full document + up-to-64-
 *  shadow-root re-classify — so routing the chip's per-focusin trigger through it would re-scan on
 *  every tab stop. Cleared in onMutations BESIDE formsCache (the rAF clear never fires in a
 *  throttled background tab, so onMutations is the real self-heal) and by the rescan handler; the
 *  shipped G2 resolvers read through it too. */
let cardFormsCache: CardForm[] | null = null;

function formFor(input: HTMLInputElement): LoginForm | null {
  return (
    // H04: the capture field joins the membership test — on the hintless change-password shape it
    // is passwords[1], which is neither the fill target nor in newPasswords, and a field formFor
    // does not know is a field whose keystrokes never snapshot and whose Enter never captures.
    // And every password field of the form: the capture reads the one the person entered (captureField), whichever it is.
    scanForms().find((f) => f.username === input || f.password === input || f.capturePassword === input || f.newPasswords.includes(input) || f.passwords.includes(input)) ?? null
  );
}

// ---- fill ----

const nativeValueSetter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")!.set!;
const nativeSelectedIndexSetter = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, "selectedIndex")!.set!;

/** React/Vue value tracking swallows direct `.value=` writes (the state stays empty while the
 *  text looks filled) — write through the native prototype setter, dispatched inside the [U18]
 *  event envelope (shared with the login fill DELIBERATELY — the fidelity gap bites logins too;
 *  Bitwarden ships the same pattern): focus → keydown → write → input (insertReplacementText) →
 *  keyup → change. Key events carry NO key identity; they are synthetic (!isTrusted), and every
 *  capture listener of ours is isTrusted-gated so our own events never self-trigger. [U18]: NO
 *  blind re-assert — ONE re-assert only when the read-back is EMPTY (a masker's reformat is
 *  success under the [T7] canonical verify; a masker that re-clears after the single re-assert
 *  ends as a truthful miss, accepted). */
function setValue(input: HTMLInputElement, value: string): void {
  // H02 / security review 2026-10: a fill replaces whatever the user typed, so the field's typed
  // custody is dropped here; the keydown and input we dispatch below are synthetic (!isTrusted), so
  // they never feed it. Applies to every fill path through here.
  reuseCustody.reset(input);
  input.focus();
  input.dispatchEvent(new KeyboardEvent("keydown", { bubbles: true, composed: true }));
  nativeValueSetter.call(input, value);
  input.dispatchEvent(new InputEvent("input", { bubbles: true, composed: true, data: value, inputType: "insertReplacementText" }));
  input.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, composed: true }));
  input.dispatchEvent(new Event("change", { bubbles: true, composed: true }));
  if (input.value === "") {
    nativeValueSetter.call(input, value);
    input.dispatchEvent(new InputEvent("input", { bubbles: true, composed: true, data: value, inputType: "insertReplacementText" }));
  }
}

/** [T8] Selects are written BY INDEX through the native prototype setter — a `.value=` write
 *  binds to the FIRST option with a duplicate value (tripping the read-back verify), and React's
 *  change-event path for selects reads `target.value` at event time, so unlike inputs there is no
 *  value-tracker to bypass. Same composed input/change pair as setValue. */
function setSelectedIndex(sel: HTMLSelectElement, index: number): void {
  sel.focus();
  nativeSelectedIndexSetter.call(sel, index);
  sel.dispatchEvent(new Event("input", { bubbles: true, composed: true }));
  sel.dispatchEvent(new Event("change", { bubbles: true, composed: true }));
}

/** [W9] V3 radio card-type write — the ONLY card write that never goes through setValue: a radio's
 *  `.value` is its brand token, so setValue + a text verifyLanded would bless an UNSELECTED group.
 *  Select the winner via `.checked` (the read-back verify reads `.checked === true`, [W9]), then
 *  dispatch the events a real pick fires — `click` (its default action + PAGE listeners, which need
 *  no isTrusted), `input`, `change`. Called INSIDE the filling bracket ([A6]-safe: our own selection
 *  never reopens the dropdown). [W11]: the caller runs this LAST — a click may submit/navigate. */
function setRadioChecked(group: HTMLInputElement[], index: number): HTMLInputElement {
  const winner = group[index]!;
  winner.checked = true;
  winner.dispatchEvent(new MouseEvent("click", { bubbles: true, composed: true }));
  winner.dispatchEvent(new Event("input", { bubbles: true, composed: true }));
  winner.dispatchEvent(new Event("change", { bubbles: true, composed: true }));
  return winner;
}

/** Suppresses focusin→dropdown while OUR setValue calls input.focus() (those events are trusted). */
let filling = false;

// C1 chip module state — declared HERE, immediately after `filling`, because the [A6]/[W9] write-
// helper spans END at `let filling = false`: anything landing between it and `nativeValueSetter`
// joins pins it has no business in. [K4] every slot below is CHIP-PRIVATE — the chip never reads
// or writes the dropdown's `lastOpen`/`suppressOpenUntil` (sharing them would let an Esc'd chip
// gag the LOGIN dropdown for 400 ms).
/** [K12] generation counter: the offer round-trip is async, so a newer focus (or any dismissal)
 *  must invalidate an answer still in flight rather than let it paint a stale chip. */
let chipGen = 0;
/** 400 ms focusin+click pair guard, the chip's own copy of maybeOpen's dedupe. */
let lastChip: { input: FillableControl; t: number } | null = null;
/** [K3] the field an Escape dismissed. Escape moves no focus (the chip is never focusable), so no
 *  focusout fires — the sentinel must suppress that field's next FOCUSIN but never a fresh click
 *  on it; it dies with the focus that set it (the focusout listener clears it). */
let chipEscaped: FillableControl | null = null;
/** Our mirror of the live chip's anchor: the [K8] mutation/route/Escape dismissals read it, and
 *  content-ui owns the surface slot itself. */
let chipAnchor: FillableControl | null = null;
/** [K13] the CONTENT half of the chip's SW-wake mitigation, specified in the design and left out
 *  of the shipped cut: the throttle was SW-side ONLY, and the SW's cache is consulted AFTER
 *  handle()'s `await ensureLoaded()` — i.e. after the wake it exists to avoid. A page that
 *  focus-loops across distinct card fields (a real checkout has 5-8; a hostile one can render 50)
 *  therefore bought one runtime message and one wake PER FIELD, and the existing `lastChip` dedupe
 *  cannot help: it is keyed on the individual input. This is the design's per-document cache, with
 *  the SW's own window and its own [S-rate] reasoning for why a replay is safe — presence carries
 *  no vault state ([S3]), `locked` is only the copy selector, and the popup is the truth. Cleared
 *  in reportCardForm, so a structural change is never answered from the old registry. */
let chipOffer: { t: number; answer: { fillable: boolean; locked: boolean } } | null = null;
const CHIP_OFFER_CACHE_MS = 250; // the SW's CHIP_OFFER_MIN_GAP_MS — one window, not two

/** Between dropdown-open and the user's pick, an SPA can swap the form subtree, detaching the
 *  captured field refs — filling would write into orphan nodes that never reach the page. If the
 *  refs are gone, re-scan and re-resolve to the live form of the same kind; null → skip the fill. */
function liveForm(f: LoginForm): LoginForm | null {
  const ref = f.password ?? f.username;
  if (ref && ref.isConnected) return f;
  formsCache = null; // force a fresh scan past the per-frame cache
  const all = scanForms();
  return all.find((x) => x.kind === f.kind) ?? all.find((x) => x.kind === "login") ?? all[0] ?? null;
}

/** Cut M (v2 #14): fill is truthful — answers exactly which parts landed in the page's fields
 *  (the old void return swallowed every miss: dead form refs, mismatched fields, empty items).
 *  The TOTP side-copy runs only when a credential actually landed — a failed fill must not
 *  half-succeed into the clipboard while the caller reports failure.
 *
 *  PER-SLOT destination gate (2026-07-27 residual): the entry-point gate (cardMisreadAsLogin) is
 *  keyed on the form's PASSWORD destination, which is the right question for "may this form fill
 *  at all" but leaves the USERNAME slot unexamined. On a legitimate create-account-at-checkout
 *  form — suppressSave for [A7] reasons while its genuine password field is a real fill target —
 *  detect.ts resolves the username by the "nearest text field above the password" fallback, and
 *  on a combined checkout that neighbour is routinely a PAN or expiry box that classified as
 *  `none`. So an account email could still be written into a card field. Every slot therefore
 *  re-asks isCardField for ITSELF, here, at the write: skipping a slot is a partial fill, and the
 *  FillOutcome union already says so honestly ("password" when the username slot was skipped;
 *  "nothing"/no_fields when both were). Also the ONLY gate that survives liveForm's re-resolve —
 *  an SPA that swapped the form between the entry-point check and the write gets re-examined. */
function fillForm(f: LoginForm, s: RevealedSecret): FillOutcome {
  const live = liveForm(f);
  if (!live) return { filled: "nothing", code: "no_form" };
  if (!s.username && !s.password) return { filled: "nothing", code: "no_secret" };
  // Same cheap pre-check cardMisreadAsLogin uses: a form carrying no card field at all has no card
  // destination, so the ([K2]-cached) card scan stays off ordinary login pages entirely.
  const guard = live.suppressSave;
  let wroteUser = false;
  let wrotePass = false;
  filling = true;
  try {
    if (live.username && s.username && !(guard && isCardField(live.username))) {
      setValue(live.username, s.username);
      wroteUser = true;
    }
    if (live.password && s.password && !(guard && isCardField(live.password))) {
      setValue(live.password, s.password);
      entered.add(live.password); // the person's own choice of login: the capture reads this field, not a trap beside it
      wrotePass = true;
    }
  } finally {
    filling = false;
  }
  if (!wroteUser && !wrotePass) return { filled: "nothing", code: "no_fields" };
  updateSnapshot(live); // our dispatched events are !isTrusted — feed the capture engine directly
  if (s.totpCode) void copyTotp(s.totpCode);
  return { filled: wroteUser && wrotePass ? "both" : wroteUser ? "username" : "password" };
}

/** The toast after a login's one-time code was copied, and its lead when the code is shown instead (copy.ts). */
const TOTP_COPIED_TOAST = T.TOTP_COPIED_TOAST;
const TOTP_SHOWN_TOAST = T.TOTP_SHOWN_TOAST;

async function copyTotp(code: string): Promise<void> {
  try {
    await navigator.clipboard.writeText(code);
    showToast(TOTP_COPIED_TOAST);
    await scheduleClipboardClear(); // E1-4: clear this post-fill 2FA copy on the policy window
  } catch {
    // a11y 6d (AM-7): assertive — the code is shown ONLY in this 5 s toast (safety-critical path).
    showToast(`${TOTP_SHOWN_TOAST} ${code}`, true); // clipboard needs document focus — surface the code instead
  }
}

/** The ONE pending clipboard-clear timer for this frame (AM2, content half): copyTotp is the
 *  only in-page copy site, so a single slot suffices — a newer copy clearTimeout's the previous,
 *  mirroring the popup slot and the SW alarm's "last copy through us wins". */
let clipClearTimer = 0;

/** E1-4 clipboard auto-clear, content half — mirrors popup's scheduleClipboardClear: arm the SW
 *  alarm backstop (it outlives this frame) whose reply carries the effective policy seconds, plus
 *  a local precise timer (web useCopy parity — blind clear, `Math.max(1, s)` clamp, policy 0 still
 *  clears). SW unreachable → 30 s default. Never a user-facing error: every path is a silent no-op. */
async function scheduleClipboardClear(): Promise<void> {
  const r = await safeSend({ type: "scheduleClipboardClear" });
  const s = r?.clearSeconds ?? 30;
  window.clearTimeout(clipClearTimer); // AM2: single slot — the newest copy owns the clear
  clipClearTimer = window.setTimeout(() => void navigator.clipboard.writeText("").catch(() => {}), Math.max(1, s) * 1000);
}

// ---- S3 in-page card fill (design 2026-07-10-extension-card-fill) ----
// A card goes only into a payment provider's card document: a frame (or a top-level page) whose origin, as the browser
// reports it to the worker, is a provider's card-entry origin (cardproviders.ts). The worker decides that from the
// browser's report, never from this script; here [cardBox] only says whether this document can be such a box, so
// nothing elsewhere chooses a field, shows the chip, or counts a form without a card number as a card form.
// Detection is passive per frame: findCardForms reports metadata-only kinds to the SW. Fill is a targeted round-trip:
// the SW sends {fillCard} to THIS frame only, we redeem via revealCardForFill (the value round-trip), and the revealed
// card fields stay strictly function-local — never snapshotted, never save-bannerable ([A6]).

/** Whether this document is a payment provider's card document by its own origin and, where the provider serves several
 *  kinds of element from it, its own path (Stripe's Address Element is no card frame): where a field
 *  can be chosen, the chip can show, and a form holding only some of a card's fields (a security code alone, one field
 *  of a split form) is a card form. The worker checks the origin the browser reports before anything is filled. */
const cardBox = __ANDVARI_CARDFILL__ && isCardEntryDocument(location.origin, location.pathname);

/** A provider's document that is not a card document (an address or a sign-in element): it reports no card form. */
const providerNonCardDocument = __ANDVARI_CARDFILL__ && !cardBox && isCardProviderOrigin(location.origin);

/**
 * A provider's hosted page (its card document as the top-level page, as Stripe's Checkout is): only fields the page
 * marks with a card autocomplete hint are card fields there, one per kind, never one named by its label (a field the page labels "Card number" may be anything).
 */
const hostedCardPage = cardBox && isTop;

/**
 * The merchant account this provider document works for, where its own URL names one (cardproviders.ts
 * providerAccountOf), read once as the document loaded: two documents of one provider on two accounts are two payment
 * forms. Null elsewhere.
 */
const providerAccount: string | null = __ANDVARI_CARDFILL__ && cardBox ? providerAccountOf(location.href) : null;

/** The origins of the documents this frame is nested in, nearest first, as the browser lists them for it
 *  (`location.ancestorOrigins`; the page around this frame cannot change the list). Null where the browser has no such
 *  list (Firefox). The choices of one fill share them. */
const ancestorChain: string[] | null = !__ANDVARI_CARDFILL__ ? null : (() => {
  const list = (location as Location & { ancestorOrigins?: DOMStringList }).ancestorOrigins;
  if (list === undefined || list === null) return null;
  return Array.from({ length: list.length }, (_, i) => list.item(i) ?? "null");
})();

/**
 * Firefox, which has no `location.ancestorOrigins`: the frameId of this frame's parent, as the browser gives it to this
 * script (`runtime.getFrameId(window.parent)`), so the worker tells two frames of one form from frames of two forms.
 * Null where the browser lists ancestor origins, in the top frame, or where it cannot say: then the
 * worker refuses a fill whose choices span frames.
 */
const parentFrameId: number | null = !__ANDVARI_CARDFILL__ ? null : (() => {
  if (ancestorChain !== null || isTop || !cardBox) return null;
  try {
    const rt = (globalThis as { browser?: { runtime?: { getFrameId?: (target: unknown) => unknown } } }).browser?.runtime;
    const id = rt?.getFrameId?.(window.parent);
    return typeof id === "number" && Number.isInteger(id) && id >= 0 ? id : null;
  } catch {
    return null;
  }
})();

/**
 * A provider's card document only: whether this frame counts (cardrelease.ts frameCounts).
 * A frame that has never shown in the top-level viewport with a size (a second payment method, a stored card's code
 * beside the new-card form, kept out of sight) neither counts nor can be chosen; once it has shown, it keeps counting
 * wherever the page is scrolled, until it has no size (or is removed). Null until the browser first answers.
 */
let frameShown: boolean | null = null;
/** This frame has shown in the top-level viewport with a size, as an IntersectionObserver from inside it saw. */
let everShown = false;

function noteFrameShown(): void {
  const shown = frameCounts(everShown, window.innerWidth, window.innerHeight);
  if (shown === frameShown) return;
  frameShown = shown;
  reportCardForm();
}

if (__ANDVARI_CARDFILL__ && cardBox && typeof IntersectionObserver === "function") {
  new IntersectionObserver((entries) => {
    const e = entries[entries.length - 1];
    if (e === undefined) return;
    if (e.isIntersecting && e.intersectionRect.width > 0 && e.intersectionRect.height > 0) everShown = true;
    noteFrameShown();
  }).observe(document.documentElement);
  // A frame the page shrinks to nothing reports at once; one it grows back counts again.
  window.addEventListener("resize", noteFrameShown);
}

/** Top frame only: the payment providers' origins of the frames this page shows, by their src. The page's own word, so
 *  only a hint for the popup's line (which site to allow andvari on); the worker never decides a fill from it. */
function providerOriginsShown(): string[] {
  if (!isTop) return [];
  const out = new Set<string>();
  for (const scope of scanScopes()) {
    for (const el of scope.querySelectorAll("iframe[src], frame[src]")) {
      try {
        const o = new URL(el.getAttribute("src") ?? "", document.baseURI).origin;
        if (isCardProviderOrigin(o)) out.add(o);
      } catch {
        /* not a URL */
      }
    }
  }
  return [...out].sort().slice(0, 8);
}

/** Last reported registry signature — skip redundant cardFormInfo sends on quiet mutations. NULL
 *  (not "") until the first report (§7): the first reportCardForm after injection ALWAYS sends,
 *  even empty, clearing the SW's stale record for the new document in this frame slot. [U13]:
 *  the idempotence sig is JSON.stringify(forms) — a join(",") over nested arrays would alias
 *  [[a,b]] ≡ [[a],[b]] and swallow structural changes. */
let lastCardSig: string | null = null;

/** Re-scan and report ALL of this frame's card forms to the SW (metadata only, document order
 *  across [document, …shadowRoots] — §2 [U13]). Empty ⇒ every form went away and the SW clears
 *  our record. Idempotent: a stable structure never re-sends, except [again]: the report that
 *  tells a choice the worker has not yet answered ok to ([choiceReport]). */
function reportCardForm(again = false): void {
  // A build without in-page card fill (cardfillflag.ts) reports no card form: the worker records no card choice.
  if (!__ANDVARI_CARDFILL__) return;
  const all = providerNonCardDocument ? [] : allCardForms();
  const forms: CardFieldKind[][] = all.map((f) => f.fields.map((x) => x.kind));
  // review M2: which of them holds the field the person chose, so the worker builds a fill's grant from that
  // form's kinds (not the frame's richest form) and sends it to this frame.
  const field = chosenField();
  const at = field === null ? -1 : all.findIndex((f) => f.fields.some((x) => x.input === field));
  const anchor = at >= 0 ? at : null;
  const providerOrigins = providerOriginsShown();
  const sig = JSON.stringify(forms) + "|" + JSON.stringify([anchor, chosenSeq, providerOrigins, frameShown]);
  if (sig === lastCardSig && !again) return;
  lastCardSig = sig;
  // A new choice (even of the same field) is told, so the worker stamps when this frame chose last. It counts as
  // told only once the worker answered ok; until then a report tells it again (choicereport.ts, bounded).
  const choseNow = anchor !== null && choiceReport !== null && choiceReport.carry(chosenSeq, chosenAt);
  chipOffer = null; // [K13] the registry the gate answers about just changed — never replay across it
  const sent = safeSend({
    type: "cardFormInfo", forms, anchor, choseNow, ancestors: ancestorChain,
    ...(parentFrameId !== null ? { parentFrameId } : {}), ...(providerAccount !== null ? { account: providerAccount } : {}),
    ...(isTop ? { providerOrigins } : {}), ...(cardBox && frameShown !== null ? { shown: frameShown } : {}),
  });
  if (choseNow) {
    const seq = chosenSeq;
    void sent.then((r) => choiceReport?.answered(seq, r));
  }
}

/** Bumped by every choice of a card field, so a report tells the worker a new choice was made ([reportCardForm]). */
let chosenSeq = 0;
/** Whether a report tells the choice as new, and when one is sent again (choicereport.ts). */
const choiceReport = __ANDVARI_CARDFILL__ ? new ChoiceReport({ now: () => performance.now(), later: (fn, ms) => setTimeout(fn, ms), resend: () => reportCardForm(true) }) : null;

/** The UI-test build's stand-in provider (build.mjs UITEST=1); empty in every other build. */
declare const __ANDVARI_UITEST_PROVIDER__: string;
// The UI-test build alone writes, on this frame's root element, the word for the step a choice reached
// (choicereport.ts TAKE_WORDS), so a UI test can tell why a tap did or did not choose a field; the last word stands.
// The word only, never anything of the page or the field. Every other build folds this line away, writer and all.
if (__ANDVARI_UITEST_PROVIDER__ !== "") noteTakeWith((word) => document.documentElement.setAttribute("data-andvari-take", word));

/** The live control → the metadata surface cardfill.ts derives against (§4). The caller-side DOM
 *  mappings the pure leaf must never see: `maxLength === -1` is the DOM's "undeclared" → null;
 *  select options read `opt.value` (its native attr-absent→text fallback is wanted — [T8]: it
 *  makes the value pass ≡ the text pass on label-only options). */
function cardTargetOf(el: FillableControl): CardTargetMeta {
  if (el instanceof HTMLSelectElement) {
    return { tag: "select", type: el.type, maxLength: null, placeholder: null, options: [...el.options].map((o) => ({ value: o.value, text: o.text })) };
  }
  return { tag: "input", type: el.type, maxLength: el.maxLength === -1 ? null : el.maxLength, placeholder: el.placeholder === "" ? null : el.placeholder, options: null };
}

/**
 * The card field the person chose in this document (review C1, review H1). A fill goes only
 * into the form that holds it, and only in a payment provider's card document ([cardBox]). Only the person chooses
 * it, while the page holds the person's activation (navigator.userActivation): a trusted press on that very field; or
 * a trusted press on its label, or inside its own wrapper, that focuses it in the same task (regression 6); or a Tab
 * that moved focus to it, not prevented once the keydown was done, from the field focused when the key went down,
 * with nothing else moving focus in between (M2-tab, review L). A script's el.focus() fires a trusted focusin
 * too, so a focus alone never chooses anything. At the choice the field must pass the fill's visibility rules.
 * It stands until another element of this document takes focus, the document goes, or [CHOICE_TTL_MS] (2 minutes,
 * review) passes: focus moving to the page's body (iOS's keyboard Done) or out of the window (the popup
 * opening) keeps it.
 */
let cardFocus: FillableControl | null = null;
/** When the field was chosen (performance.now()). */
let chosenAt = 0;
/** How long a choice stands (cardrelease.ts CHOICE_TTL_MS, which the worker applies too). */
const CHOICE_TTL_MS = 2 * 60 * 1000;

/** The chosen field while its choice stands: still in the document and within [CHOICE_TTL_MS]; null otherwise. */
function chosenField(): FillableControl | null {
  if (cardFocus === null) return null;
  if (!cardFocus.isConnected || performance.now() - chosenAt > CHOICE_TTL_MS) {
    cardFocus = null;
    return null;
  }
  return cardFocus;
}

/** The last trusted press in this document: the innermost element it landed on, when (performance.now()), and
 *  whether the task it came in is still running (cleared by the next task). */
let lastPress: { target: EventTarget | null; at: number; sameTask: boolean } | null = null;
/** The last trusted Tab keydown: the event (whether the page prevented it), the element focused when it went down,
 *  and how many focus moves this script had seen then. */
let lastTab: { event: KeyboardEvent; from: Element | null; moves: number; at: number } | null = null;
/** Every trusted focusin this script sees. */
let focusMoves = 0;
/** How long after a press on the field, or a Tab, the focus it brings may choose the field. */
const CHOOSE_PRESS_MS = 3000;
const CHOOSE_TAB_MS = 500;

/** Whether the page holds the person's transient activation now. Without the API nothing is ever chosen. */
function userActivated(): boolean {
  const ua = (navigator as Navigator & { userActivation?: { isActive?: boolean } }).userActivation;
  return ua?.isActive === true;
}

function setCardFocus(next: FillableControl | null): void {
  if (next !== null) {
    chosenSeq++;
    chosenAt = performance.now();
    endLateLooks(); // a field is chosen: no take still in progress is taken late after it
  }
  if (next === cardFocus && next === null) return;
  cardFocus = next;
  reportCardForm();
}

/**
 * Whether [el] shows in the top-level viewport, asked from inside this frame of IntersectionObserver
 * with the implicit root, which every engine measures against the top-level page's viewport through every frame around
 * this one: at least half of it there, not clipped away. Where the engine has IntersectionObserver v2 (Chrome), it must
 * also be visible: not covered by anything, and not faded, filtered or transformed by this frame or any around it. No
 * answer in time is a no.
 */
function shownInTopViewport(el: Element): Promise<boolean> {
  return viewInTopViewport(el).then((v) => v === "shown");
}

/** The top-level viewport's answer about [el], as [shownInTopViewport] asks it, telling covered (IntersectionObserver
 *  v2 only) from out of view (choicereport.ts fieldViewOf). No answer in time is "unknown". */
function viewInTopViewport(el: Element): Promise<FieldView> {
  return new Promise((resolve) => {
    const v2 = typeof IntersectionObserverEntry !== "undefined" && "isVisible" in IntersectionObserverEntry.prototype;
    const options = (v2 ? { threshold: [0, 0.5, 1], trackVisibility: true, delay: 100 } : { threshold: [0, 0.5, 1] }) as IntersectionObserverInit;
    let settled = false;
    const finish = (view: FieldView): void => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      io.disconnect();
      resolve(view);
    };
    const io = new IntersectionObserver((entries) => {
      const e = entries[entries.length - 1];
      if (e === undefined) return;
      finish(fieldViewOf(e, v2));
    }, options);
    const timer = setTimeout(() => finish("unknown"), SHOWN_TIMEOUT_MS);
    io.observe(el);
  });
}

/** How long the top-level viewport may take to answer ([shownInTopViewport]). */
const SHOWN_TIMEOUT_MS = 1500;

/** Watches [el] in the top-level viewport as [viewInTopViewport] asks it, the same observer kept open: [heard] gets
 *  each answer, the first included, until the returned function disconnects it. From inside a frame of another site
 *  this observer is the one thing that hears the on-screen keyboard and the top page's scroll move the field. */
function watchInTopViewport(el: Element, heard: (view: FieldView) => void): () => void {
  const v2 = typeof IntersectionObserverEntry !== "undefined" && "isVisible" in IntersectionObserverEntry.prototype;
  const options = (v2 ? { threshold: [0, 0.5, 1], trackVisibility: true, delay: 100 } : { threshold: [0, 0.5, 1] }) as IntersectionObserverInit;
  const io = new IntersectionObserver((entries) => {
    const e = entries[entries.length - 1];
    if (e !== undefined) heard(fieldViewOf(e, v2));
  }, options);
  io.observe(el);
  return () => io.disconnect();
}

/** The timers a choice's look runs on (choicereport.ts choiceTaken). */
const choiceTimers = { later: (fn: () => void, ms: number) => setTimeout(fn, ms), cancel: (h: unknown) => clearTimeout(h as ReturnType<typeof setTimeout>) };

/** Whether [t] passes the full fill rules on its own now: what a choice and a fill both require of the chosen field. */
function chosenFieldSeen(t: FillableControl): boolean {
  return visibilityOf(probeVisibility(t, { onScreen: true, hitTest: true, fill: true, ignore: isOwnUiHost }), false, MIN_OPACITY) === "ok";
}

/** A trusted focusin ([focus]) or click on [t]: it chooses [t] when the person put it there ([cardFocus]). Every
 *  focusin is counted, after it is looked at, so a Tab's choice can tell whether focus moved since the key went down. */
function noteCardFocus(t: EventTarget | null, focus?: FocusEvent): void {
  if (!__ANDVARI_CARDFILL__) return; // no card field is ever chosen in a build without card fill
  try {
    chooseIfPersonPut(t, focus);
  } finally {
    if (focus !== undefined) focusMoves++;
  }
}

function chooseIfPersonPut(t: EventTarget | null, focus: FocusEvent | undefined): void {
  if (filling || !cardBox) return;
  if (!(t instanceof HTMLInputElement || t instanceof HTMLSelectElement) || (t instanceof HTMLInputElement && t.type === "radio")) return;
  const from = focus?.relatedTarget instanceof Element ? focus.relatedTarget : null;
  const now = performance.now();
  const press = lastPress;
  const target = press?.target instanceof Element ? press.target : null;
  const onField = press !== null && press.target === t && now - press.at < CHOOSE_PRESS_MS;
  const labels = [...(t.labels ?? [])];
  const wrapper = fieldWrapperOf(t);
  const nearField = press !== null && press.sameTask && target !== null && (labels.some((l) => l === target || l.contains(target)) || (wrapper !== null && wrapper.contains(target)));
  if (onField || nearField) {
    chooseIfFits(t);
    return;
  }
  const tab = lastTab;
  const tabbed = focus !== undefined && tab !== null && now - tab.at < CHOOSE_TAB_MS && tab.moves === focusMoves && from !== null && from === tab.from;
  if (!tabbed) return;
  // review L: whether the page prevented the Tab is final only once the keydown is done (a listener after this
  // focus may still prevent it), so the Tab's choice is decided after it, if focus is still on [t] and moved nowhere else.
  const moves = focusMoves + 1; // this focusin, counted once it has been looked at
  setTimeout(() => {
    if (tab.event.defaultPrevented || focusMoves !== moves || deepActiveElement() !== t) return;
    chooseIfFits(t);
  }, 0);
}

/**
 * The person put [t] there: it is chosen when the page holds their activation, it passes the fill rules, and it shows in
 * the top-level viewport (asked of the browser, which answers a moment later; by then the field must
 * still be the one focused).
 */
function chooseIfFits(t: FillableControl): void {
  if (__ANDVARI_UITEST_PROVIDER__ !== "" && !filling && cardBox && !userActivated()) noteTake("noactivation");
  if (filling || !cardBox || !userActivated()) return;
  if (cardFormForInput(t) === null) return;
  // The choice is held to the same rules as the fill (review H1): a field that cannot be seen is not chosen.
  if (__ANDVARI_UITEST_PROVIDER__ !== "" && !chosenFieldSeen(t)) noteTake("unseen");
  if (!chosenFieldSeen(t)) return;
  // A field the on-screen keyboard or the page's scroll kept out of the viewport at the first look stays watched until
  // the viewport shows it, for a bounded time, and every rule is asked again then; a field covered at the first look
  // is not (choicereport.ts choiceTaken). A field the viewport gave no first answer about in time (a page still
  // loading can hold it back) is watched on the same way, up to a cap, while the person's choice stands: the listeners
  // in init() and the fill request end that late look when the person moves on. This frame must still have focus: a
  // tap in another frame ends the choice here.
  const still = (): boolean => fieldHolds({ filling, connected: t.isConnected, frameFocused: document.hasFocus(), focused: deepActiveElement() === t });
  void choiceTaken(userActivated(), { seen: () => chosenFieldSeen(t), observe: (heard) => watchInTopViewport(t, heard), still }, choiceTimers).then((taken) => {
    if (!taken || !still()) return;
    setCardFocus(t);
    if (__ANDVARI_UITEST_PROVIDER__ !== "") noteTake("chosen");
  });
}

/** The innermost element focus is on, through open and (where the browser lets this script see them) closed roots. */
function deepActiveElement(): Element | null {
  let a: Element | null = document.activeElement;
  for (let depth = 0; a !== null && depth < SHADOW_MAX_DEPTH; depth++) {
    const inner = shadowRootOf(a)?.activeElement ?? null;
    if (inner === null) break;
    a = inner;
  }
  return a;
}

/**
 * Focus left an element: the chosen field is let go only when ANOTHER element of this
 * document has focus once the move has settled. Focus going to the body (iOS's keyboard Done blurs the field into it)
 * or out of the window (the popup opening) keeps the choice.
 */
function noteFocusLeft(): void {
  if (!__ANDVARI_CARDFILL__ || cardFocus === null || filling) return;
  setTimeout(() => {
    if (filling || cardFocus === null || !document.hasFocus()) return;
    const now = deepActiveElement();
    if (now === null || now === cardFocus || now === document.body || now === document.documentElement) return;
    setCardFocus(null);
  }, 0);
}

/** [U12] a FRESH scan (the SPA may have swapped subtrees since the popup click): the card form holding [anchor] now. */
function cardFormHolding(anchor: FillableControl): CardForm | null {
  const forms = freshCardForms();
  return forms.find((f) => f.fields.some((x) => x.input === anchor)) ?? null;
}

/** Every card form of this frame, scanned now (no cache). */
function freshCardForms(): CardForm[] {
  return scanScopes().flatMap((s) => findCardForms(s, { numberless: cardBox, hintsOnly: hostedCardPage }));
}

function cardSigOf(form: CardForm): string {
  return form.fields.map((x) => x.kind).join(",");
}

/**
 * The fields of [form] a card may be written into now (review H1): inside a provider's card
 * document, only fields that can be seen, so none of the box's own hidden fields is ever written. Every field must pass
 * the fill rules ([chosenFieldSeen]: on screen, near-full opacity over every ancestor, filter and mask, normal blending,
 * text at least half opaque, and the topmost painter at each of its sample points), except that a hidden native select
 * for the expiry or the brand is excused the ones a custom dropdown breaks ([proxiedAtFill]). With [anchor] (the frame
 * where the person chose), that field must pass: null otherwise, and nothing is filled. Only the fields in the set are
 * filled; the rest are reported missed, never written.
 */
function cardFieldsSeen(form: CardForm, anchor: FillableControl | null): Set<FillableControl> | null {
  const live = form.fields.filter((f) => f.input.isConnected);
  if (anchor !== null && (!live.some((f) => f.input === anchor) || !chosenFieldSeen(anchor))) return null;
  const passing = live.filter((f) => f.input === anchor || visibilityOf(probeVisibility(f.input, { onScreen: true, hitTest: true, fill: true, ignore: isOwnUiHost }), proxiedAtFill(f.input, f.kind), MIN_OPACITY) === "ok");
  return new Set(passing.map((f) => f.input));
}

/** Whether every card form this frame found is inside a closed shadow root, where no field can be chosen (review M2). */
function cardFormsAllClosed(): boolean {
  const all = allCardForms();
  return all.length > 0 && all.every((f) => {
    const root = f.fields[0]?.input.getRootNode();
    return root instanceof ShadowRoot && root.mode === "closed";
  });
}

/** Drive cardfill.ts per field ref (§4/§5), CVV LAST (some checkouts validate CVV against the
 *  entered PAN): derive the ONE faithful write (null = fit-guard/no-value skip → file missed),
 *  write it (inputs via setValue, selects BY INDEX via the native setter — [T8]), then
 *  verifyLanded on an immediate read-back (F16/[T7]) — a mismatch leaves the page's residue in
 *  place (never auto-clear, it may be user-typed) and files the kind missed. [A6]: the card path
 *  NEVER feeds the capture engine / save-banner store — the values are used synchronously inside
 *  this call frame and implicitly cleared with it (pin-anchored, §11). */
function applyCardFill(form: CardForm, values: CardFillFields, seen: ReadonlySet<FillableControl>): CardFillOutcome {
  const filledKinds: CardFieldKind[] = [];
  const missedKinds: CardFieldKind[] = [];
  /** Kinds left empty because their field cannot be seen (review H1): never written, reported as missed. */
  const unseenKinds: CardFieldKind[] = [];
  const file = (list: CardFieldKind[], kind: CardFieldKind): void => {
    if (!list.includes(kind)) list.push(kind);
  };
  const unseen = (kind: CardFieldKind): void => {
    file(missedKinds, kind);
    file(unseenKinds, kind);
  };
  let lastWritten: FillableControl | null = null;
  filling = true;
  try {
    // §4 [U19] split-PAN pre-pass: >1 cardnumber INPUT → cardfill.splitPan chunks when every box
    // declares maxLength 1..8 and the boxes jointly fit the PAN; otherwise the whole PAN goes to
    // the FIRST box ONLY, under the ordinary fit-guard (a declared-but-insufficient box nulls the
    // write there → truthful miss; the fallback only ever lands for undeclared-maxLength shapes).
    const panBoxes = form.fields.flatMap((f) => (f.kind === "cardnumber" && f.input instanceof HTMLInputElement && f.input.isConnected ? [f.input] : []));
    const splitRan = panBoxes.length > 1;
    // A number split across boxes goes in whole or not at all: one box that cannot be seen keeps all of it out.
    if (splitRan && panBoxes.some((b) => !seen.has(b))) {
      unseen("cardnumber");
    } else if (splitRan) {
      const chunks = splitPan(values.number, panBoxes.map((b) => (b.maxLength === -1 ? null : b.maxLength)));
      if (chunks !== null) {
        for (let i = 0; i < panBoxes.length; i++) {
          // A PAN shorter than the boxes' joint capacity leaves trailing chunks empty — don't
          // write "" into them (a no-op that would still aim the closing blur/[U18] re-assert at
          // an untouched box); lastWritten stays on the last box that actually received digits.
          if (chunks[i] === "") continue;
          setValue(panBoxes[i]!, chunks[i]!);
          lastWritten = panBoxes[i]!;
        }
        // [U19] landed-ness = the CONCATENATION of every box's digitsOnly vs the full PAN —
        // auto-advance maskers redistribute digits across boxes, so per-box equality would
        // fail a successful fill. Mismatch leaves the residue in place (never auto-clear).
        file(verifySplitPanLanded(values.number ?? "", panBoxes.map((b) => b.value)) ? filledKinds : missedKinds, "cardnumber");
      } else {
        const first = panBoxes[0]!;
        const write = deriveCardWrite("cardnumber", cardTargetOf(first), values);
        if (write !== null && write.kind === "text") {
          setValue(first, write.value);
          lastWritten = first;
          file(verifyLanded("cardnumber", write, { kind: "text", value: first.value }) ? filledKinds : missedKinds, "cardnumber");
        } else {
          file(missedKinds, "cardnumber");
        }
      }
    }
    // [W9] cardtype RADIO refs are held back from this text/select loop entirely — deriveCardWrite
    // would hand a cardtype/input target a text write, setValue would stamp the radio's `.value`,
    // and a text verifyLanded would falsely report "filled" on an unselected group. They fill LAST,
    // via the `.checked` branch below ([W11]).
    const isRadioRef = (f: CardFormFieldRef): boolean => f.input instanceof HTMLInputElement && f.input.type === "radio";
    const nonRadio = form.fields.filter((f) => !isRadioRef(f));
    for (const { kind, input } of [...nonRadio.filter((f) => f.kind !== "cardcvv"), ...nonRadio.filter((f) => f.kind === "cardcvv")]) {
      if (splitRan && kind === "cardnumber") continue; // the pre-pass owned the PAN verdict
      if (!input.isConnected) {
        file(missedKinds, kind);
        continue;
      }
      if (!seen.has(input)) {
        unseen(kind);
        continue;
      }
      const write = deriveCardWrite(kind, cardTargetOf(input), values);
      if (write === null) {
        file(missedKinds, kind);
        continue;
      }
      let observed: CardWrite;
      if (write.kind === "index" && input instanceof HTMLSelectElement) {
        setSelectedIndex(input, write.index);
        observed = { kind: "index", index: input.selectedIndex };
        lastWritten = input;
      } else if (write.kind === "text" && input instanceof HTMLInputElement) {
        setValue(input, write.value);
        observed = { kind: "text", value: input.value };
        lastWritten = input;
      } else {
        file(missedKinds, kind); // write/control shape mismatch — unreachable by construction, but never guess
        continue;
      }
      file(verifyLanded(kind, write, observed) ? filledKinds : missedKinds, kind);
    }
    // [W9][W10][W11][W12] cardtype RADIO groups LAST — a synthetic click fires PAGE listeners (no
    // isTrusted needed) and runs the radio's default action, which may advance/submit/navigate and
    // DETACH unfilled PAN/expiry inputs, so this runs only after every text/select field is written.
    // Synthetic options come from THIS form's own collected group members ([W10] never a
    // document-wide `name` re-query — a colliding name in another block must stay unreachable);
    // buildCardForm already collapsed same-name members to ONE ref ([W12]), so each group fills once.
    // NO setValue: radioIndexFor picks the winner, `.checked` writes it, `.checked === true` verifies.
    // lastWritten is left on the last DATA field so the closing blur validates that, not the radio.
    for (const ref of form.fields.filter(isRadioRef)) {
      const live = (ref.group ?? [ref.input as HTMLInputElement]).filter((r) => r.isConnected);
      if (live.length === 0) {
        file(missedKinds, ref.kind);
        continue;
      }
      if (!seen.has(ref.input)) {
        unseen(ref.kind);
        continue;
      }
      const idx = radioIndexFor(
        live.map((r) => ({ value: r.value, text: labelSourcesOf(r).join(" ") })),
        values.brand,
      );
      if (idx === null) {
        file(missedKinds, ref.kind);
        continue;
      }
      const winner = setRadioChecked(live, idx);
      file(winner.checked ? filledKinds : missedKinds, ref.kind);
    }
    // §4 card path only: end with blur + focusout on the last-written field, INSIDE the
    // filling bracket — validate-on-blur checkouts must run their checks NOW, while our own
    // focusin suppression still holds (blur does not bubble; focusout does).
    if (lastWritten !== null) {
      lastWritten.dispatchEvent(new FocusEvent("blur", { composed: true }));
      lastWritten.dispatchEvent(new FocusEvent("focusout", { bubbles: true, composed: true }));
    }
  } finally {
    filling = false;
  }
  // Truthful verdict (F9): card = EVERY declared kind landed; partial = both lists non-empty.
  // Duplicate same-kind refs (twin expiry boxes, multi-block forms): a KIND counts filled when
  // ANY of its instances landed — "partial" must mean a whole kind is missing from the page,
  // not that one of two twins missed while its sibling filled.
  const missed = missedKinds.filter((k) => !filledKinds.includes(k));
  const unseenMissed = unseenKinds.filter((k) => missed.includes(k));
  if (filledKinds.length === 0) return { filled: "nothing", filledKinds, missedKinds: missed, code: unseenMissed.length > 0 ? "not_visible" : "no_fields" };
  return { filled: missed.length === 0 ? "card" : "partial", filledKinds, missedKinds: missed, ...(unseenMissed.length > 0 ? { unseenKinds: unseenMissed } : {}) };
}

/** Popup-granted card fill: redeem this frame's one-shot grant (the SW verifies the frame and the provider origin the
 *  browser reports for it), then write the returned fields. The card values never persist past this call. Only a frame
 *  where the person chose a card field is ever sent this, and the form holding that field is filled:
 *  only its fields that can be seen, and only while it shows in the top-level viewport, asked before the card is asked
 *  for and again before it is written. [U12]/[A3]: `sig` is the grant's kind-signature — a non-string (a mid-update
 *  mixed-version SW) refuses rather than guesses, same fail-closed law as the SW side. */
async function fillCardIntoForm(itemId: string, sig: unknown): Promise<CardFillOutcome> {
  const nothing = (code: CardFillOutcome["code"]): CardFillOutcome => ({ filled: "nothing", filledKinds: [], missedKinds: [], code });
  if (typeof sig !== "string" || !cardBox) return nothing("no_form");
  // C1 / H1: only the form holding the field the person chose, and only the fields of it that can be seen.
  const anchor = chosenField();
  // A card form inside a closed shadow root never gets a chosen field (review M2): said so, not "tap it".
  if (anchor === null) return nothing(cardFormsAllClosed() ? "closed_form" : "no_focus");
  const form = cardFormHolding(anchor);
  if (!form || cardSigOf(form) !== sig) return nothing("no_form");
  const before = cardFieldsSeen(form, anchor);
  if (before === null) return nothing("not_visible");
  // Every field that would be written must show in the top-level viewport, not only the chosen one (a
  // parent can clip a card frame to show one harmless field); the chosen one failing fills nothing.
  if (!(await fieldsShown(before)).has(anchor)) return nothing("not_visible");
  const r = await safeSend({ type: "revealCardForFill", itemId });
  if (!r) return nothing("unreachable");
  if (!r.ok || !r.fields) return nothing("not_allowed");
  // The page had a round trip to change things: look again before anything is written.
  const now = cardFormHolding(anchor);
  if (!now || cardSigOf(now) !== sig) return nothing("no_form");
  const seen = cardFieldsSeen(now, anchor);
  if (seen === null) return nothing("not_visible");
  const shown = await fieldsShown(seen);
  if (!shown.has(anchor)) return nothing("not_visible");
  // A field that does not show is not written; the popup names the detail it skipped.
  return applyCardFill(now, r.fields, shown);
}

/** The fields of [fields] that show in the top-level viewport ([shownInTopViewport], each asked of the browser). */
async function fieldsShown(fields: ReadonlySet<FillableControl>): Promise<Set<FillableControl>> {
  const list = [...fields];
  const shown = await Promise.all(list.map((f) => shownInTopViewport(f)));
  return new Set(list.filter((_, i) => shown[i]));
}

// ---- G2 save-card capture (design 2026-07-23 §G2 [X2-A3]) ----
// SEPARATE from the login captureNow. A trusted gesture (an isTrusted submit-like click OR an
// isTrusted Enter) is the ONLY thing that can drive a card capture: capture fires directly on the
// gesture, one-shot via `consumed`; a kept `submit`-event path (for requestSubmit()-driven forms
// with no submit-like click) captures ONLY when an UNCONSUMED trusted gesture is <1 s old and
// consumes it immediately — never a free 1 s window. Our own fill events are !isTrusted, so they
// can never be the gesture. The full card values (NEVER the CVV) go to the SW, which same-origin-
// gates + Luhn-rechecks them; the raw PAN is used only inside readCardFormFields' call frame.

let trustedGesture: { t: number; consumed: boolean } | null = null;
function recordTrustedGesture(): void {
  trustedGesture = { t: Date.now(), consumed: false };
}
/** Consume a fresh (<1 s) unconsumed trusted gesture; true iff one was consumed. */
function consumeTrustedGesture(): boolean {
  if (trustedGesture && !trustedGesture.consumed && Date.now() - trustedGesture.t < 1000) {
    trustedGesture.consumed = true;
    return true;
  }
  return false;
}

/** All card forms in every scan scope, document order — [K2] one scan per animation frame, the
 *  card twin of scanForms. Every card-form consumer (reportCardForm, the G2 resolvers below, the
 *  C1 chip) reads through here; nothing calls findCardForms directly except the sig-targeted
 *  redemption path, which deliberately forces a FRESH scan. */
function allCardForms(): CardForm[] {
  if (!cardFormsCache) {
    cardFormsCache = scanScopes().flatMap((s) => findCardForms(s, { numberless: cardBox, hintsOnly: hostedCardPage }));
    requestAnimationFrame(() => {
      cardFormsCache = null;
    });
  }
  return cardFormsCache;
}

/** The card form owning a control — an Enter target (G2) or a focused field (C1). [K16] the param
 *  is FillableControl, not HTMLInputElement: expiry month/year and card type are routinely
 *  `<select>`, and a user who tabs into the expiry select first must still be resolvable. ONE
 *  resolver for both callers — a twin would drift from the registry the SW was told about. */
function cardFormForInput(input: FillableControl): CardForm | null {
  return allCardForms().find((f) => f.fields.some((x) => x.input === input)) ?? null;
}

/** DESTINATION-local checkout gate (owner-reported 2026-07-26; widened 2026-07-27): true when a
 *  suppressSave form's credential DESTINATION is itself a card field — i.e. this "login" is a
 *  checkout the login engine misread ({password:<cvv>, username:<expiry/PAN/name>}), so NO anchor
 *  on it may fill. Deliberately not the blunt `f.suppressSave`: suppressSave is a union
 *  (`isCardForm` ∨ lone-CVV, detect.ts buildLoginForm) and its [A7] `isCardForm` leg fires for ANY
 *  form carrying a card-number field — a create-account-at-checkout form is suppressSave for SAVE
 *  reasons while its genuine password field is still a legitimate FILL target. The password anchor
 *  IS that distinction: a real password is not a card field; a CVV box is.
 *  Two ways to be a card field, matching core FieldClassifier's field-local CSC demotion:
 *  membership in a detected card form (the demoted CVV ref included), or, on a lone-CVV form no
 *  card form claims (no PAN anchor, so no card form exists), a masked box named like a code. A
 *  password-less form (username-step) on a card form has no credential destination worth the risk,
 *  so it stays fully blocked, as the shipped blunt gate had it. */
function cardMisreadAsLogin(f: LoginForm): boolean {
  if (!f.suppressSave) return false; // cheap pre-check: keeps the ([K2]-cached) card scan off card-free pages
  const p = f.password;
  if (p === null) return true;
  return isCardField(p);
}

/** The FIELD-local half of the destination gate, shared by both consumers ([U12]: one resolver).
 *  True when this control is a card box rather than a credential slot — either a member of a
 *  detected card form (the demoted CVV ref included), or, on a lone-CVV form no card form claims
 *  (no PAN anchor, so no card form exists), a masked box named like a code (isMaskedCode: the rule
 *  the CSC demotion starts from, so a document's code box, which the demotion refuses, is still
 *  never a credential slot).
 *  cardMisreadAsLogin asks it about the form's password DESTINATION (should this form fill at
 *  all); fillForm asks it about every slot it is about to write (which of them may fill). */
function isCardField(el: HTMLInputElement): boolean {
  return cardFormForInput(el) !== null || isMaskedCode(el.type, el.name, el.id);
}

/** The card form a submit-like control belongs to: its own (form ?? container), else — when the
 *  page has exactly one card form — that one (a formless checkout's Pay button can sit outside the
 *  fields' container, mirroring the login click path). */
function cardFormNear(control: Element): CardForm | null {
  const forms = allCardForms();
  return forms.find((f) => (f.form ?? f.container).contains(control)) ?? (forms.length === 1 ? forms[0]! : null);
}

/** Read a detected card form's OWN inputs into the capture set — number/expMonth/expYear/
 *  cardholderName/postalCode, NEVER the CVV ([X2-A3]). Content-side Luhn gate ([X2-N2]): a form
 *  whose PAN boxes don't Luhn-validate yields null (no capture). Values are read verbatim off the
 *  live controls; expiry is taken from separate month/year fields, falling back to parsing a
 *  combined "MM/YY" field. Used strictly inside captureCardNow's call frame. */
function readCardFormFields(cf: CardForm): CaptureCardFields | null {
  let numberRaw = "";
  for (const f of cf.fields) if (f.kind === "cardnumber") numberRaw += f.input.value; // split-PAN boxes concatenate
  if (!luhnValid(numberRaw)) return null;
  let expMonth = "";
  let expYear = "";
  const monthF = cf.fields.find((f) => f.kind === "cardexpmonth");
  const yearF = cf.fields.find((f) => f.kind === "cardexpyear");
  const expiryF = cf.fields.find((f) => f.kind === "cardexpiry");
  if (monthF) expMonth = padMonth(monthF.input.value) ?? "";
  if (yearF) expYear = yearTo4(yearF.input.value) ?? "";
  if ((expMonth === "" || expYear === "") && expiryF) {
    const p = parseExpiryParts(expiryF.input.value);
    if (p) {
      if (expMonth === "") expMonth = p.expMonth;
      if (expYear === "") expYear = p.expYear;
    }
  }
  const nameF = cf.fields.find((f) => f.kind === "cardname");
  const postalF = cf.fields.find((f) => f.kind === "cardpostal");
  const fields: CaptureCardFields = {
    number: digitsOnly(numberRaw),
    expMonth,
    expYear,
    cardholderName: nameF ? nameF.input.value.trim() : "",
  };
  const postal = postalF ? postalF.input.value.trim() : "";
  if (postal !== "") fields.postalCode = postal;
  return fields;
}

function captureCardNow(cf: CardForm): void {
  const fields = readCardFormFields(cf);
  if (!fields) return; // no PAN / not Luhn-valid
  void (async () => {
    const res = await safeSend({ type: "captureCard", fields });
    if (res?.pending) offerCardBanner(res.pending);
  })();
}

function offerCardBanner(pending: PendingCardSave): void {
  showCardSaveBanner(
    pending,
    async () => {
      const r = await safeSend({ type: "resolvePendingCardSave", action: "save" });
      // The other version's copy landed without some files, or waits unsent: said in place of the success words, with no
      // name, as a login save says it.
      if (r?.ok && r.copyToast !== undefined) {
        const parts = copyToastParts(r.copyToast);
        return { ok: true, text: parts.map((p) => p.text).join(""), parts };
      }
      if (r?.ok) return { ok: true, text: T.CARD_SAVED };
      return { ok: false, text: saveErrorCopy(r?.code, r?.reason, r?.storageFull) };
    },
    () => void safeSend({ type: "resolvePendingCardSave", action: "dismiss" }),
  );
}

// ---- C1 in-page card chip (design 2026-07-26) ----
// A NEW trigger path parallel to maybeOpen, deliberately NOT routed through formFor (login-only):
// `formFor` matches username/password/newPassword, so a card field never opened anything and the
// user had no way to learn at the field that andvari can fill it (audit F4). The chip is a
// SIGNPOST: it carries no data, mints no grant, and its click only asks the SW to open the popup —
// every card value still leaves the SW solely through the popup-minted, origin+frameId-bound
// revealCardForFill redemption ([A2]/[A5]/[A9] untouched). It resolves its form through the
// SHIPPED cardFormForInput above; no twin resolver exists, and none may be added here ([U12]).

/** [K8] the one dismissal path: drops OUR mirror, invalidates any offer still in flight ([K12] —
 *  a late answer must never resurrect what the user just dismissed), and clears the surface. */
function dismissCardChip(): void {
  if (!__ANDVARI_CARDFILL__) return; // no chip ever shows in a build without card fill
  chipAnchor = null;
  chipGen++;
  closeCardChip();
}

/** [K9] the chip's own activation already removed the surface (content-ui closes before calling
 *  back); this drops our mirror, then asks the SW to open the popup.
 *  [S-BREAK3]/[K14] the chip is an INDICATOR whose click ATTEMPTS a shortcut, never a feature that
 *  depends on `chrome.action.openPopup()`: runtime.onMessage carries no user activation (and
 *  handle() awaits ensureLoaded before dispatch), so on Firefox — which historically requires an
 *  input handler — the call is EXPECTED to reject and the toast is the primary path, not a
 *  fallback. Resolution is the only signal either engine gives, so claim nothing more: never toast
 *  on opened:true (the popup now covers the page — a toast under it is noise) and never
 *  optimistically before the answer. An unreachable SW folds into the same honest sentence. */
async function activateCardChip(): Promise<void> {
  dismissCardChip();
  const r = await safeSend({ type: "openPopupForCards" });
  if (r?.opened !== true) showToast(T.OPEN_FROM_TOOLBAR_TO_FILL_CARD);
}

/** The chip trigger. `viaClick` distinguishes the two call sites [K15] folds into one retarget
 *  each: a fresh CLICK on an Esc-dismissed field re-offers, its focusin does not. */
async function maybeCardChip(target: EventTarget | null, viaClick = false): Promise<void> {
  // A build without in-page card fill (cardfillflag.ts) shows no chip. The body is a block under the build's define, not
  // an early return: esbuild drops an async function's code after a folded return only once it has bundled what it
  // reaches, so only the block keeps the chip's helpers out of such a build.
  if (__ANDVARI_CARDFILL__) {
    if (filling) return;
    // The chip shows only in a payment provider's card document, the only place a card is
    // filled; the SW checks the origin the browser reports. Everywhere else this returns before any SW wake, so a page
    // that focus-loops a fake card form at rAF rate pays for nothing.
    if (!cardBox) return;
    if (!(target instanceof HTMLInputElement || target instanceof HTMLSelectElement)) return;
    // [K16] a brand RADIO is excluded: one member of a group is a poor anchor, and it is never a
    // text entry point the user tabs into expecting help.
    if (target instanceof HTMLInputElement && target.type === "radio") return;
    if (chipEscaped === target && !viaClick) return; // [K3] Escape's refocus must not reopen
    // [K1] LOGIN PRECEDENCE (binding): a field the login engine claims keeps the DROPDOWN — EXCEPT
    // a suppressSave claim, which is a checkout CVV misread as a login ({password:<cvv>,
    // username:<expiry/PAN/name>}). maybeOpen cedes those fields (the owner-reported 2026-07-26
    // checkout fix), so the chip takes them over: mutual exclusion per anchor is preserved, and one
    // card form no longer shows the chip on PAN/cardholder but the login dropdown on CVV/expiry.
    // The condition is deliberately the BLUNT suppressSave, not maybeOpen's destination-local
    // cardMisreadAsLogin: the two agree exactly on the anchors that reach the card-form check below
    // (maybeOpen's second leg is card-form membership of this same anchor), and a claimed anchor that
    // is NOT a card field never renders a chip anyway. formFor reads the per-frame scanForms cache.
    if (target instanceof HTMLInputElement) {
      const lf = formFor(target);
      if (lf !== null && !lf.suppressSave) return;
    }
    // Review #6: the CHEAP dedupe runs before the O(page) card scan. The focusin+click pair arrives
    // 50-300 ms apart — a different animation frame, so the [K2] cache is cold and the second call
    // would re-walk every scope for a result the guard is about to discard.
    const now = Date.now();
    if (lastChip && lastChip.input === target && now - lastChip.t < 400) return; // focusin+click pair
    if (cardFormForInput(target) === null) return;
    lastChip = { input: target, t: now };
    // [K12] the gate is a round-trip, so every fact is re-checked at RENDER time, not trigger time.
    const gen = ++chipGen;
    // [K13] one wake per window per DOCUMENT, not per field. The awaited branch is unchanged; the
    // replay branch simply skips the message, so every re-check below still runs.
    const cached = chipOffer !== null && now - chipOffer.t < CHIP_OFFER_CACHE_MS ? chipOffer.answer : null;
    const r = cached ?? (await safeSend({ type: "cardChipOffer" }));
    if (r && cached === null) chipOffer = { t: Date.now(), answer: { fillable: r.fillable, locked: r.locked } };
    if (gen !== chipGen) return; // superseded by a newer focus, or dismissed while in flight
    // [K5] applyCardFill focuses each field (a trusted focusin per field), so a request issued
    // before a fill and answered after `filling` flipped back would pop a chip on top of a
    // just-completed fill — re-read it here, not only at trigger time.
    if (filling) return;
    if (!r?.fillable || !target.isConnected) return;
    // NOT document.activeElement: that is the shadow HOST for a field inside a shadow root, so the
    // document-level form would silently disable the chip on exactly the shadow-DOM checkouts
    // Tier 2 was built for.
    if ((target.getRootNode() as Document | ShadowRoot).activeElement !== target) return;
    chipAnchor = target;
    // [K8] onDismiss is the surface's way back into the ONE dismissal path: content-ui closes the
    // chip from four places this module cannot observe (outside-mousedown, Escape, and the two
    // positionChip auto-closes), and each of those left `chipAnchor` set and `chipGen` un-bumped.
    showCardChip(target, { locked: r.locked }, { onActivate: () => void activateCardChip(), onDismiss: dismissCardChip });
  }
}

// ---- dropdown ----

let lastOpen: { input: HTMLInputElement; t: number } | null = null;

// The Safari build has no in-page login menu: iOS's own AutoFill fills from the andvari app. The literal comparison is
// what esbuild folds (build.mjs defines the target), so the menu's code is cut from that bundle, not just skipped;
// loaded unbundled (tests), the target is undefined and the menu is on. buildtarget.loginFillOverlayAllowed is the rule.
declare const __ANDVARI_TARGET__: string | undefined;

function maybeOpen(target: EventTarget | null): void {
  if (__ANDVARI_TARGET__ === "safari") return;
  if (filling || !(target instanceof HTMLInputElement)) return;
  const f = formFor(target);
  if (!f) return;
  // CVV-negative rule (owner-reported 2026-07-26 real-checkout failure): a checkout misread as a
  // login ({password:<cvv>, username:<expiry/PAN/name>}) fills vault credentials into card boxes.
  // Core demotes the CVV field-locally BEFORE the password rule (FieldClassifier CSC demotion; the
  // spec vector for a hintless type=password name=cvv is cc-csc) — this gate is that demotion's
  // surface twin, deliberately HERE and not in classify(): the login classify vectors are
  // byte-frozen with web. TWO legs, because fillForm writes the FORM's slots, not the anchor:
  //  - cardMisreadAsLogin is DESTINATION-local, so no anchor of a misread checkout can fill (the
  //    shipped password-equality leg was ANCHOR-local: a dropdown opened on a cardholder-name field
  //    misread as the username still wrote the vault password into the CVV box);
  //  - card-form membership of THIS anchor cedes the field to the C1 chip ([K1] mirror in
  //    maybeCardChip), preserving one-surface-per-anchor on a form the destination leg clears.
  // A genuine password beside card fields is a card field by neither test, so its dropdown
  // survives even though the form is suppressSave — matching Android's StructureParser split.
  if (cardMisreadAsLogin(f) || (f.suppressSave && cardFormForInput(target) !== null)) return;
  const now = Date.now();
  if (lastOpen && lastOpen.input === target && now - lastOpen.t < 400) return; // focusin+click pair
  lastOpen = { input: target, t: now };
  if (__ANDVARI_TARGET__ !== "safari") void openFor(target, f); // the one call: folded away, the menu's code leaves the Safari bundle
}

async function openFor(anchor: HTMLInputElement, f: LoginForm): Promise<void> {
  // Raw hostname on the wire — the SW runs urimatch.normalizeHost, one normalizer fleet-wide.
  const res = await safeSend({ type: "matches", host: location.hostname });
  if (!res) return;
  const state: DropdownState = {
    kind: res.locked ? "locked" : res.matches.length > 0 ? "matches" : "empty",
    host: location.hostname,
    matches: res.locked ? [] : res.matches,
    isSignup: f.isSignup,
  };
  openDropdown(anchor, state, {
    onPick: (m) => void fillFromDropdown(m.itemId, f),
    onStrongPassword: () => void useStrongPassword(f),
    onSearchAll: () => void searchAllInPopup(),
  });
}

/** Every in-page fill is host-bound: the SW hands a page frame only items whose saved URIs match
 *  the frame's browser-set origin, or the one the popup granted (security review 2026-10, root
 *  cause B — this script never asks for the `explicit` path; revealgate.ts would ignore it). */
async function fillItem(itemId: string, f: LoginForm): Promise<FillOutcome> {
  const r = await safeSend({ type: "reveal", itemId, host: location.hostname });
  closeDropdown();
  if (!r) return { filled: "nothing", code: "unreachable" };
  // A fill never gets the popup's ask codes; any code but "locked" is a refusal here.
  if (!r.ok || !r.secret) return { filled: "nothing", code: r.code === "locked" ? "locked" : "not_allowed" };
  return fillForm(f, r.secret);
}

/** Cut M (v2 #14): dropdown picks surface their verdict in-page — the old path closed the
 *  dropdown and did nothing visible either way, leaving the user to guess from the fields.
 *  Success names exactly what landed (a username-step fill is NOT "Login filled"); failures
 *  render the canon line. A TOTP side-copy toast may follow and supersede the success one —
 *  the 2FA instruction is the more urgent of the two. */
async function fillFromDropdown(itemId: string, f: LoginForm): Promise<FillOutcome> {
  const o = await fillItem(itemId, f);
  if (o.filled === "nothing") showToast(fillErrorCopy(o.code));
  else showToast(o.filled === "both" ? T.LOGIN_FILLED : o.filled === "username" ? T.USERNAME_FILLED : T.PASSWORD_FILLED);
  return o;
}

/** "Search all logins…": a login saved for ANOTHER site is picked and confirmed in the popup, never
 *  in this page. The in-page search it replaces was the clickjacking chain of the 2026-10 security
 *  review: a page made the dropdown transparent, steered two real clicks onto "Search all" and a
 *  result row, and received an arbitrary vault login. The popup is extension-owned UI the page can
 *  neither draw over nor script, and its Fill mints the one-shot grant the SW honours. Opening it
 *  is best effort (Firefox refuses a gesture-less openPopup); the toast is the fallback. */
async function searchAllInPopup(): Promise<void> {
  closeDropdown();
  const r = isTop ? await safeSend({ type: "openPopupForSearch" }) : undefined;
  if (!r?.opened) showToast(T.SEARCH_FROM_TOOLBAR);
}

async function useStrongPassword(f: LoginForm): Promise<void> {
  const r = await safeSend({ type: "generate" });
  closeDropdown();
  // Cut M (v2 #14): every dead end here used to be silent — the dropdown just vanished.
  if (!r) {
    showToast(fillErrorCopy("unreachable"));
    return;
  }
  const live = liveForm(f);
  if (!live) {
    showToast(fillErrorCopy("no_form"));
    return;
  }
  const targets = live.newPasswords.length > 0 ? live.newPasswords : live.password ? [live.password] : [];
  if (targets.length === 0) {
    showToast(fillErrorCopy("no_fields"));
    return;
  }
  filling = true;
  try {
    for (const t of targets) {
      setValue(t, r.password);
      entered.add(t); // the password the person asked for: the capture reads it, not a trap beside it
    }
  } finally {
    filling = false;
  }
  updateSnapshot(live); // the generated secret must reach the save banner, not just the page
  showToast(T.STRONG_PASSWORD_FILLED); // Cut M (v2 #14): success is visible too, not just failure
}

// ---- signup reuse alert (owner ask 2026-08-22) ----

/** The last value we asked about, per field. A tab-through, or a blur that changed nothing, must
 *  not re-ask. WeakMap so an SPA's replaced field GCs away with its entry. */
const reuseAsked = new WeakMap<HTMLInputElement, string>();
/** H02 (2026-09-13 audit), per VALUE since the 2026-10 security review: the value each password
 *  field's user actually typed, as a chain of TRUSTED keystrokes ([ReuseCustody]). The one signal on
 *  this path a page cannot forge — it can author the form, set `.value` and drive trusted focus/blur
 *  with `HTMLElement.focus()`, but no page API mints a trusted keydown or the browser's own edit.
 *  Fed by the capture-phase keydown + input listeners in wiring, reset by setValue; consulted by
 *  shouldAskReuse as `typedByUser`, so a page-swapped guess never reaches the SW. */
const reuseCustody = new ReuseCustody<HTMLInputElement>();

/** Only password-shaped inputs are tracked (the reuse ask's own scope) — custody is a copy of what
 *  was typed, and other fields' text has no business in it. A field that changes type mid-way is
 *  simply untracked, which can only cost a warning. */
function reuseTracked(t: HTMLInputElement): boolean {
  return t.type === "password" || /\bnew-password\b/i.test(t.autocomplete);
}

/**
 * Warn when the password typed at REGISTRATION is one the vault already uses somewhere else.
 * The other half of the signup story — "Use a strong password" (content-ui) offers a fresh one;
 * this one says when the user's own choice is a repeat.
 *
 * **UNLOCKED ONLY, and that is the security decision, not a limitation to fix later.** Answering
 * while locked would need a membership set over the vault's PASSWORDS held in storage.session.
 * knownlogins.ts built exactly that shape for (site, username) pairs, and justified it on the
 * record as "strictly less than the plaintext pendings the same compartment already holds". The
 * password version inverts that bound: anyone able to read the locked compartment could confirm a
 * GUESSED password against the whole vault — an oracle strictly MORE disclosing than the pendings,
 * and one that leaks the single thing this product exists to protect. So it is not built. While
 * locked the user still gets "Use a strong password", which needs no vault at all.
 *
 * The typed value crosses to the SW on BLUR — never per keystroke — and only from a signup form's
 * new-password field. That is the same content-script→SW channel the save capture already uses,
 * so it is no new exposure. NOTHING comes back (security review 2026-10): the warning used to be
 * a toast drawn in the page, and the page read its presence by hit-testing — a 1-bit answer per
 * guess. The SW now keeps the count and shows it on the toolbar badge and in the popup, UI the page
 * can neither see nor measure.
 */
async function checkPasswordReuse(input: HTMLInputElement): Promise<void> {
  const value = typeof input.value === "string" ? input.value : "";
  const f = formFor(input);
  if (
    !shouldAskReuse({
      value,
      lastAsked: reuseAsked.get(input),
      filling,
      isSignup: f?.isSignup ?? false,
      isNewPasswordField: f?.newPasswords.includes(input) ?? false,
      typedByUser: reuseCustody.askable(input, value),
    })
  ) {
    return;
  }
  reuseAsked.set(input, value);
  // Fire and forget: the answer is the SW's to show, in extension-owned UI.
  await safeSend({ type: "passwordReuse", password: value });
}

// ---- capture engine ----

interface Snapshot {
  username: string;
  password: string;
}

/** Keyed by form ?? container: SPA re-renders replace nodes (old keys GC away), and reading
 *  only at trigger time loses values on sites that clear fields before navigating — so keep
 *  the last non-empty value seen per field. */
const snapshots = new WeakMap<object, Snapshot>();

function snapKey(f: LoginForm): object {
  return f.form ?? f.container;
}

/** The fields the person ENTERED a value into: a trusted input event (typed, pasted, the browser's own autofill; the input
 *  listener records it), or an andvari fill or generated password they asked for (fillForm, useStrongPassword). Nobody
 *  enters anything into a honeypot trap, which is why the capture prefers these ([chooseEnteredCapture]). A page's own
 *  scripted value never lands here: its events are not trusted. */
const entered = new WeakSet<HTMLInputElement>();

/** The password field the capture reads now: among the form's password fields, which passed the detection visibility rules
 *  when it was scanned (every frame), the one the person entered ([chooseEnteredCapture]); detection's pick when they entered
 *  none. Read at each snapshot, so a keystroke this frame counts even where the form scan is a frame old. */
function captureField(f: LoginForm): HTMLInputElement | null {
  if (f.password === null) return f.capturePassword;
  return chooseEnteredCapture(f.passwords, f.newPasswords, f.password, (el) => entered.has(el));
}

function updateSnapshot(f: LoginForm): void {
  const key = snapKey(f);
  const s = snapshots.get(key) ?? { username: "", password: "" };
  const u = f.username?.value ?? "";
  // H04 (2026-09-13 audit): the CAPTURE field, not the FILL field. On a change-password form
  // `f.password` is the current-password input (the right fill target), so reading it here saved
  // the OLD password — and the generator's value, written only into newPasswords, never reached
  // the banner at all. Every capture path (Enter, submit, click, the post-fill/post-generate
  // snapshots) funnels through here, so this is the one read that has to be right.
  // 0.30.0 release check: and the field the person ENTERED, among the form's passwords. A trap drawn under another field
  // passes the detection rules, and two of them beside the real password made the capture read the second field: a trap.
  const p = captureField(f)?.value ?? "";
  if (u !== "") s.username = u;
  if (p !== "") s.password = p;
  snapshots.set(key, s);
}

let lastSent: { u: string; p: string; t: number } | null = null;
/** A recent step-1 capture arms the password-page auto-open (multi-step logins). */
let usernameStepAt = 0;

// ---- login submit-gesture gate (F01, 2026-08-13 audit) — the login twin of the card lane's
// trustedGesture (§G2, above). `isTrusted` is NOT a gesture: `form.requestSubmit()` is a UA "fire an
// event", so a page-scripted submit arrives with isTrusted TRUE and no user activation at all —
// which the bug-ext-gating--1 comment on the submit listener already knew, and stopped one step
// short of. Any frame could therefore drive capturedCredential in a loop (silently: a
// username-only form sends password:"" and the SW draws no banner) and, because that message
// re-armed the SW's idle alarm, hold the vault unlocked for as long as the tab was open. The SW
// half is closed too (capturedCredential is now PASSIVE_MSGS), so the gate here is about the
// capture itself: a submit only captures when a real click/Enter — or the SW's own popup-fill
// delivery, which is a user click in a document whose events this one cannot see — preceded it.
//
// A PRIVATE slot, not the card lane's: the card gate means "a click/Enter ON A CARD FORM" and is
// deliberately never a free window, while a login gesture is ANY trusted click/Enter (a JS "Sign
// in" element that calls requestSubmit() is an ordinary login shape). Recording into the shared
// slot would hand the card capture exactly the free window [X2-A3] forbids.
//
// The window is wider than the card lane's 1 s because a login submit routinely TRAILS its gesture
// by an async round-trip (validate-then-requestSubmit, a captcha token fetch, a slow "does this
// account exist" call), and a late submit does not fail loudly — it captures nothing, so the save
// banner never appears and nothing on screen says why. The number is therefore sized to that
// round-trip and NOT to the platform's ~5 s transient-activation lifetime, which is the wrong
// anchor here: we never call an activation-consuming API, and the platform's own clock would be
// spent by whatever else the page did with it. 10 s costs close to nothing — the window's only
// power is that ONE page-driven submit may ride ONE real user gesture (the slot is one-shot), and a
// page that wants that can fire at t+0 whatever the window is. The property that matters does not
// move: with NO gesture, no submit ever captures.
const LOGIN_GESTURE_MS = 10_000;
let loginGesture: { t: number; consumed: boolean } | null = null;
function recordLoginGesture(): void {
  loginGesture = { t: Date.now(), consumed: false };
}
/** Consume a fresh (< LOGIN_GESTURE_MS) unconsumed login gesture; true iff one was consumed. */
function consumeLoginGesture(): boolean {
  if (loginGesture && !loginGesture.consumed && Date.now() - loginGesture.t < LOGIN_GESTURE_MS) {
    loginGesture.consumed = true;
    return true;
  }
  return false;
}

function captureNow(f: LoginForm): void {
  // CVV-negative rule (cards design 2026-07-09): the form's lone password-typed field is a
  // checkout security code — never raise save/update for it (an "update" would overwrite the
  // stored merchant password with a CVV). Fill/dropdown behavior stays untouched.
  if (f.suppressSave) return;
  updateSnapshot(f);
  const s = snapshots.get(snapKey(f)) ?? { username: "", password: "" };
  const username = s.username;
  const password = f.kind === "username-step" ? "" : s.password; // step 1 sends password:"" per contract
  if (f.kind === "username-step" ? username === "" : password === "") return;
  const now = Date.now();
  // Enter + form submit + button click routinely ALL fire for one login attempt.
  if (lastSent && lastSent.u === username && lastSent.p === password && now - lastSent.t < 1500) return;
  lastSent = { u: username, p: password, t: now };
  if (f.kind === "username-step") usernameStepAt = now;
  // The send happens NOW, before the page can unload — the SW keeps it as the tab's pending
  // save; the banner only appears if this document survives long enough to hear back.
  void (async () => {
    const res = await safeSend({ type: "capturedCredential", username, password });
    if (res?.pending) offerBanner(res.pending);
  })();
}

function offerBanner(pending: PendingSave): void {
  // §12.2 rule 4: a login in a shared vault is not updated here; the notice's one button only closes it.
  if (sharedLoginNotice(pending)) {
    showSaveBanner(
      pending,
      async () => {
        void safeSend({ type: "resolvePendingSave", action: "dismiss" });
        return { ok: true, text: T.NOTHING_CHANGED };
      },
      () => void safeSend({ type: "resolvePendingSave", action: "dismiss" }),
    );
    return;
  }
  // A new login whose vault the write gate refuses: the one press saves it in the personal vault (saveoffer.ts).
  const action = saveOfferCopy(pending).action;
  showSaveBanner(
    pending,
    async () => {
      const r = await safeSend({ type: "resolvePendingSave", action, offerSeq: pending.offerSeq });
      // Where it landed, by the vault's kind (saveoffer.ts savedToast); an update or a card says "Saved to the hoard."
      if (r?.ok) {
        if (r.viaApp === true) return { ok: true, text: SAVE_SENT_TO_APP };
        if (r.otherAccount === true) return { ok: true, text: SAVED_IN_OTHER_ACCOUNT };
        // The other version's copy landed without files the server no longer holds, or waits
        // unsent; said in place of the success words, with no name (a page can reach what is drawn in it).
        if (r.copyToast !== undefined) {
          const parts = copyToastParts(r.copyToast);
          return { ok: true, text: parts.map((p) => p.text).join(""), parts };
        }
        return { ok: true, text: savedToast(r), parts: savedToastParts(r) };
      }
      // The vault turned refused while the banner was open, or the press was not on the banner that named the shared
      // vault, or not on the Update offer standing now: the banner becomes the one the worker offers again, never a quiet
      // fall-back; its words are what is spoken.
      if (r?.pending !== undefined && (r.pending.vaultRefused === true || r.code === "shared_vault" || r.pending.updatesItemId !== null)) {
        offerBanner(r.pending);
        const again = saveOfferCopy(r.pending).parts;
        return { ok: false, text: again.map((p) => p.text).join(""), parts: again };
      }
      if (r?.code === "locked") {
        // Unlock-prompt (2026-08-12): don't just NAME the unlock — summon it. The SW kept this
        // Save click as approval (pending.approved), so unlocking lands the save with no second
        // click; the pendingSaveCommitted toast confirms. openPopupForSave answers the one honest
        // signal the engines give ([K14]: Firefox rejects the gesture-less call by design), so the
        // line either points at the now-open unlock screen or names the toolbar as the way there.
        const o = await safeSend({ type: "openPopupForSave" });
        return { ok: false, text: o?.opened === true ? SAVE_UNLOCK_PROMPTED : SAVE_UNLOCK_TOOLBAR };
      }
      // E1-5: map the SW's code to human copy — NEVER render r.error (the old `?? fallback` only
      // fired on undefined, so the SW's internal "locked"/"save failed (conflict)" strings leaked
      // straight into the red result line). saveErrorCopy: conflict → open-in-web-vault,
      // failed/undefined → generic retry.
      return { ok: false, text: saveErrorCopy(r?.code, r?.reason, r?.storageFull) };
    },
    () => void safeSend({ type: "resolvePendingSave", action: "dismiss" }),
  );
}

// ---- TOTP add: popup only ----
// Security review 2026-10 (root cause E): the content script used to scrape the first otpauth://
// link out of the page DOM (hidden links included) and offer to store it as this site's second
// factor. A page cannot prove a link is the site's own enrolment rather than content planted in a
// comment or profile, so a TOTP secret now enters the vault only through the popup's paste-add —
// extension-owned UI, an explicit user action, the secret in front of the user.

// ---- wiring ----

/** The ONE mutation sink — the document observer and every per-root shadow observer feed it.
 *  §7: attributes join the childList triggers (OBSERVE_OPTS) — a CSS-toggle reveal re-scans
 *  under the same 150 ms debounce; the sig guard stops redundant sends. Bounded: the attribute
 *  path re-walks findCardForms at most ~6×/s. [U16]: ONLY childList-bearing ticks re-sweep the
 *  shadow roots and bump detect.ts's label-cache generation (attribute toggles can create
 *  neither shadow roots nor label restructures the cache key survives; without the bump the
 *  label WeakMap would serve stale text forever on dynamic pages). */
let mutateTimer = 0;
let sweepPending = false;
function onMutations(records: MutationRecord[]): void {
  if (records.some((r) => r.type === "childList")) sweepPending = true;
  window.clearTimeout(mutateTimer);
  mutateTimer = window.setTimeout(() => {
    if (sweepPending) {
      sweepPending = false;
      bumpLabelGeneration();
      sweepShadowRoots();
    }
    formsCache = null;
    cardFormsCache = null; // [K2] the rAF clear never fires in a throttled background tab
    // [K8] an SPA step-swap with no scroll and no resize would otherwise leave a live chip
    // floating over nothing (a latent dropdown bug the chip must not inherit).
    // Review #13: a live chip also RE-ANCHORS on this tick. Inline validation ("Card number is
    // invalid") inserted above a field shifts it without any scroll or resize, and a fixed-position
    // chip would stay put — ending up overlapping the field it was placed above.
    if (__ANDVARI_CARDFILL__) {
      if (chipAnchor && !chipAnchor.isConnected) dismissCardChip();
      else if (chipAnchor) repositionCardChip();
    }
    reportCardForm(); // S3: a checkout card form may have just rendered (or gone away)
    // Multi-step: step 1 was captured and the password page/fragment just rendered with
    // focus already on the password field — offer without another user gesture.
    if (Date.now() - usernameStepAt < 120_000) {
      const a = document.activeElement;
      if (a instanceof HTMLInputElement && a.type === "password") {
        lastOpen = null;
        maybeOpen(a);
      }
    }
  }, 150);
}

// [U17] retargeting: `e.composedPath()[0]` replaces `e.target` in FOUR paths — focusin,
// click-reopen, the input listener (capture), and the keydown Enter-capture. Events crossing an
// OPEN shadow boundary retarget to the host, leaving instanceof gates silently dead for shadow
// fields; composedPath()[0] is the real innermost target (and truncates back to the host at
// CLOSED boundaries — popup-driven fill only there, which is also what keeps our own
// closed-shadow dropdown host opaque). DOCUMENTED RESIDUALS: the `submit` listener (submit does
// not compose — shadow form submits stay uncaptured) and the mutation auto-open's
// `document.activeElement` (= host).

function init(): void {
  // [K15] ONE retarget bound to `t`, reused by both surfaces: [U17] counts composedPath()[0] CODE
  // SHAPES, so a second literal-argument call here would make that count 6. The login dropdown is
  // driven FIRST, and [K1] keeps the two mutually exclusive on any one anchor.
  document.addEventListener(
    "focusin",
    (e) => {
      if (!e.isTrusted) return;
      const t = e.composedPath()[0] ?? null;
      noteCardFocus(t, e);
      maybeOpen(t);
      void maybeCardChip(t);
    },
    true,
  );

  // review H1: what chooses the card field a fill goes into. A trusted press records the innermost element
  // it landed on, and that its task is still running until the next one (a label's click focuses its field in the
  // same task); a trusted Tab records its event, the element focused when it went down and the focus moves seen so
  // far. noteCardFocus (focusin, click) reads them, with the page's user activation. Passive: nothing here changes
  // what the page does with the event.
  if (__ANDVARI_CARDFILL__) {
    const notePress = (e: Event): void => {
      if (!e.isTrusted) return;
      const t = e.composedPath()[0] ?? null;
      const press = { target: t, at: performance.now(), sameTask: true };
      lastPress = press;
      setTimeout(() => {
        press.sameTask = false;
      }, 0);
    };
    for (const type of ["pointerdown", "touchstart", "mousedown", "click"]) document.addEventListener(type, notePress, { capture: true, passive: true });
    document.addEventListener(
      "keydown",
      (e) => {
        if (e.isTrusted && e.key === "Tab" && !e.altKey && !e.ctrlKey && !e.metaKey) {
          lastTab = { event: e, from: document.activeElement, moves: focusMoves, at: performance.now() };
        }
      },
      true,
    );
  }

  // Signup reuse alert (2026-08-22): BLUR, not input — one question per settled password, so a
  // typed value never streams to the SW keystroke by keystroke. checkPasswordReuse re-checks
  // isSignup/new-password itself, so this stays a cheap unconditional hand-off.
  // H02 (2026-09-13 audit): the blur alone was page-driveable (focus(); blur() fires a TRUSTED
  // focusout), which made the unlocked vault a password oracle for any granted page. The ask now
  // also needs the value to be the one the user typed on THAT field — `reuseCustody`, armed by the
  // login keydown listener below (the Enter-capture one: it already retargets shadow-blind keydowns
  // the [U17] way, so custody rides the same node the capture engine sees) and settled here.
  document.addEventListener(
    "focusout",
    (e) => {
      if (!e.isTrusted) return;
      const t = e.composedPath()[0] as HTMLInputElement | null;
      if (t) void checkPasswordReuse(t);
    },
    true,
  );
  // Security review 2026-10: the other half of the per-value custody — the browser's own edit after
  // a trusted keystroke. Our synthetic fill events are !isTrusted and never reach it.
  document.addEventListener(
    "input",
    (e) => {
      if (!e.isTrusted) return;
      const t = e.composedPath()[0] ?? e.target;
      if (!(t instanceof HTMLInputElement) || !reuseTracked(t)) return;
      const ie = e as InputEvent;
      reuseCustody.input(t, t.value, typeof ie.inputType === "string" ? ie.inputType : "", typeof ie.data === "string" ? ie.data : null);
    },
    true,
  );

  // [K3] the Escape sentinel, chip-private ([K4]). The CLOSE itself belongs to content-ui's own
  // capture handler; this listener is registered at load — i.e. BEFORE content-ui's lazily-created
  // one — so cardChipIsOpen() is still true when it reads it. Escape moves no focus (the chip is
  // never focusable), so no focusout follows to clear the sentinel: it survives exactly until the
  // user leaves the field, suppressing the refocus focusin but never a fresh click.
  if (__ANDVARI_CARDFILL__) {
    document.addEventListener(
      "keydown",
      (e) => {
        if (!e.isTrusted || e.key !== "Escape") return;
        // Review #1: bump UNCONDITIONALLY — the dangerous window is the one where NO chip is
        // rendered yet but an offer is in flight (a cold SW start is hundreds of ms). Gating this on
        // cardChipIsOpen() let both Escape handlers early-return, so nothing invalidated the
        // generation and every [K12] guard still passed (Escape moves no focus) — the chip popped up
        // on the field the user had just dismissed. Chip-private, so [K4] is untouched.
        chipGen++;
        if (!cardChipIsOpen()) return;
        chipEscaped = chipAnchor;
        chipAnchor = null;
      },
      true,
    );
  }

  document.addEventListener(
    "focusout",
    (e) => {
      // [K10] exempt our own host: the chip activates on mousedown+preventDefault so focus never
      // enters it, but a relatedTarget inside our closed root retargets to hostEl — never dismiss
      // on that. Deliberately target-FREE otherwise: e.target retargets to the shadow host for a
      // field inside a shadow root, and a composedPath()[0] here would break the [U17] count.
      if (!e.isTrusted) return; // applyCardFill dispatches its own closing focusout — not a dismissal
      if (e.relatedTarget instanceof Element && isOwnUiHost(e.relatedTarget)) return;
      noteFocusLeft(); // H1: the chosen card field is let go once focus is somewhere else in this page
      chipEscaped = null; // [K3] the sentinel is per-field: it dies with the focus that set it
      dismissCardChip(); // [K8] leaving the field ends the offer
      // The dropdown inherits [K8] too: a script-driven focus move (section-expand autofocus, SPA
      // hydration — no mousedown, no Tab keydown) otherwise leaves it open on the OLD field with
      // its capture-phase arrow/Enter keys still armed — and co-rendered with the chip when the
      // new field is a card field. The isOwnUiHost exemption above already protects the search-box
      // focus handoff into our closed root; a row pick never focus-moves (mousedown+preventDefault).
      closeDropdown();
    },
    true,
  );

  document.addEventListener(
    "input",
    (e) => {
      const t = e.composedPath()[0] ?? e.target;
      if (!e.isTrusted || !(t instanceof HTMLInputElement)) return;
      entered.add(t); // the person entered this field (captureField prefers it); recorded before the snapshot reads it
      const f = formFor(t);
      if (f) updateSnapshot(f);
    },
    true,
  );

  document.addEventListener(
    "keydown",
    (e) => {
      const t = e.composedPath()[0] ?? e.target;
      if (!e.isTrusted || !(t instanceof HTMLInputElement)) return;
      // H02 (2026-09-13 audit), per value since 2026-10: a trusted keystroke ARMS the field's typed
      // custody with the value and caret it starts from; the input listener below checks that the
      // browser's edit turned exactly that into the new value (execCommand("insertText") fires a
      // trusted input too, but with no matching keystroke behind it). Recorded BEFORE the Enter
      // check so a plain keystroke counts; decides nothing and sends nothing.
      if (reuseTracked(t)) reuseCustody.keydown(t, { value: t.value, selStart: t.selectionStart, selEnd: t.selectionEnd, key: e.key });
      if (e.key !== "Enter") return;
      // F01: Enter in a field IS the user's submit gesture even when the page's own JS does the
      // submitting — recorded before the dropdown check, because a row pick is user activity too
      // (the page routinely auto-submits behind it) and the capture below is separately gated.
      recordLoginGesture();
      // Cut N review: when the dropdown is about to consume this Enter as a row pick, it is NOT a
      // login submit — snapshotting the (possibly junk partial) field here would offer to overwrite
      // the stored password. This listener runs BEFORE the dropdown's Enter handler, so the flag is
      // still accurate. (Enter with no active row still submits the page form → capture stays valid.)
      if (dropdownWillConsumeEnter()) return;
      const f = formFor(t);
      if (!f) return;
      if (t.type === "password" || (f.kind === "username-step" && f.username === t)) captureNow(f);
    },
    true,
  );

  // bug-ext-gating--1: this listener WAS ungated, on the premise that "requestSubmit()-driven
  // submits are real logins too". The premise is right and the conclusion was wrong: requestSubmit()
  // is a UA "fire an event", so its `submit` arrives with isTrusted TRUE — the gate costs nothing —
  // while `dispatchEvent(new SubmitEvent("submit"))` arrives FALSE and reached this handler. Any
  // frame (content.js runs with allFrames) could therefore forge a capture with chosen field values
  // and squat the tab's single pending slot, after which the user's real login on the top frame was
  // refused as a cross-frame overwrite and the Save banner simply never appeared. Same discipline
  // the card lane already states below, where consumeTrustedGesture() is the equivalent gate.
  // F01 (2026-08-13 audit): isTrusted was ALSO not enough — it admits the requestSubmit() case the
  // comment above names, so a scripted loop drove a capture per tick with no user gesture anywhere.
  // The gesture consume is now the real gate; isTrusted stays as the cheap first refusal.
  document.addEventListener(
    "submit",
    (e) => {
      if (!e.isTrusted) return;
      const t = e.target;
      if (!(t instanceof HTMLFormElement)) return;
      const f = scanForms().find((x) => x.form === t);
      // Form first, THEN consume (the card lane's shape): a submit that is not one of our login
      // forms must not burn the gesture the real login form is about to need.
      if (f && consumeLoginGesture()) captureNow(f);
    },
    true,
  );

  document.addEventListener(
    "click",
    (e) => {
      if (!e.isTrusted) return;
      recordLoginGesture(); // F01: any trusted click may be the submit gesture (a JS "Sign in" element calls requestSubmit())
      const t = e.composedPath()[0];
      if (t instanceof HTMLInputElement) maybeOpen(t); // reopen after dismissal
      noteCardFocus(t ?? null); // a press on a card field that already had focus chooses it too (H1)
      void maybeCardChip(t ?? null, true); // [K15] REUSES `t` — a second retarget shape here would red [U17]
      const control = e.composedPath().find((n): n is Element => n instanceof Element && isSubmitLike(n));
      if (!control) return;
      const all = scanForms();
      // "Near the form": a formless group's button can sit outside the fields' container —
      // when the page has exactly one login form, any submit-shaped click belongs to it.
      const f = all.find((x) => (x.form ?? x.container).contains(control)) ?? (all.length === 1 ? all[0]! : null);
      if (f) captureNow(f);
    },
    true,
  );

  // ---- G2 card-submit capture wiring ([X2-A3]) — SEPARATE from the login capture listeners above.
  // A submit-like click / an Enter in a card field is the trusted gesture; capture fires directly on
  // it. The submit-event path captures ONLY when an unconsumed gesture is <1 s old (requestSubmit()
  // forms with no submit-like click) — never a free window. Our own fill events are !isTrusted.
  document.addEventListener(
    "click",
    (e) => {
      if (!e.isTrusted) return;
      const control = e.composedPath().find((n): n is Element => n instanceof Element && isSubmitLike(n));
      if (!control) return;
      recordTrustedGesture(); // a submit-like click IS a trusted gesture (a native submit may consume it below)
      const cf = cardFormNear(control);
      if (cf && consumeTrustedGesture()) captureCardNow(cf);
    },
    true,
  );
  document.addEventListener(
    "keydown",
    (e) => {
      const t = e.composedPath()[0] ?? e.target;
      if (!e.isTrusted || e.key !== "Enter" || !(t instanceof HTMLInputElement)) return;
      const cf = cardFormForInput(t);
      if (!cf) return; // Enter outside a card field is not a card-submit gesture
      recordTrustedGesture();
      if (consumeTrustedGesture()) captureCardNow(cf);
    },
    true,
  );
  document.addEventListener(
    "submit",
    (e) => {
      const t = e.target;
      if (!(t instanceof HTMLFormElement)) return;
      const cf = allCardForms().find((x) => x.form === t);
      // NOT isTrusted-gated (requestSubmit() dispatches a trusted submit with no user gesture), so
      // the trusted-gesture consume IS the gate: a synthetic submit with no prior click/Enter can't fire.
      if (cf && consumeTrustedGesture()) captureCardNow(cf);
    },
    true,
  );

  // SPA route changes: an open dropdown (or chip) is anchored to nodes that may be on their way out.
  window.addEventListener("popstate", closeDropdown);
  window.addEventListener("hashchange", closeDropdown);
  if (__ANDVARI_CARDFILL__) {
    window.addEventListener("popstate", dismissCardChip); // [K8]
    window.addEventListener("hashchange", dismissCardChip);
  }
  // A card field's take that still waits for the viewport's late first answer (choicereport.ts choiceTaken) stops
  // waiting once the person moves on: focus leaves the field or this frame, the person types, or the page goes or
  // changes its route. The field is then not chosen by that answer. Any key or edit counts as typing, not only the
  // input event: a page that cancels each key or edit and writes the field's value itself fires no input.
  if (__ANDVARI_CARDFILL__) {
    for (const type of ["focusout", "input", "keydown", "beforeinput"]) document.addEventListener(type, endLateLooks, true);
    for (const type of ["blur", "pagehide", "popstate", "hashchange"]) window.addEventListener(type, endLateLooks);
  }

  new MutationObserver(onMutations).observe(document.documentElement, OBSERVE_OPTS);

  chrome.runtime.onMessage.addListener(
    (msg: TabMsg, _sender, sendResponse: (o: FillOutcome | CardFillOutcome | { ok: true }) => void) => {
      if (msg.type === "fillItem") {
        // Popup-granted fill: the SW minted a one-shot grant, so the normal host-bound reveal
        // path clears it — single secret-egress path. Cut M (v2 #14): the REAL outcome goes back
        // via sendResponse (the SW relays it to the popup, whose ok used to mean mere delivery) —
        // a form-less page answers no_form instead of staying silent.
        const all = scanForms();
        // Same DESTINATION-local checkout gate as maybeOpen, so both fill entry points agree: a
        // form whose "password" IS the CVV box (owner-reported 2026-07-26) is never a popup-fill
        // target, while a create-account-at-checkout form — suppressSave only because it carries a
        // PAN ([A7]) — keeps its genuine password destination. Prefer a real login, else the
        // username-step fallback; a card-only checkout answers no_form.
        const f = all.find((x) => x.kind === "login" && !cardMisreadAsLogin(x)) ?? all.find((x) => !cardMisreadAsLogin(x));
        if (!f) {
          sendResponse({ filled: "nothing", code: "no_form" });
          return undefined;
        }
        // F01 follow-up: a popup fill IS a user gesture — it is the click on Fill in OUR popup —
        // but it happened in a document whose events this one never sees, so before the gesture
        // gate the auto-submitting site (fill → the page's own change handler calls
        // requestSubmit()) captured nothing and the Save banner silently never appeared. Arming
        // here is not a widening of the gate: this message can only be sent by our own SW (a page
        // has no route to a content script's chrome.runtime), and the SW only sends it after
        // fillFromPopup's popup-only guard. Recorded BEFORE the fill, because the page's submit
        // can fire synchronously inside the input/change events fillForm dispatches — arming after
        // the round-trip would arm it too late to be consumed.
        recordLoginGesture();
        void fillItem(msg.itemId, f).then(sendResponse);
        return true; // keep the channel open for the async outcome
      }
      if (__ANDVARI_CARDFILL__ && msg.type === "fillCard") {
        // S3: the SW sent this to THIS frame only (frameId-targeted), one where the person chose a card
        // field. We redeem this frame's one-shot card grant and write the returned fields; the SW
        // re-verifies the frameId and the provider origin the browser reports for this frame. [U12]:
        // the form holding the chosen field, only while its sig is msg.sig; otherwise no_form. A take still waiting
        // for a late answer ends first: no field is chosen late once a fill reached this frame.
        endLateLooks();
        void fillCardIntoForm(msg.itemId, msg.sig).then(sendResponse);
        return true; // keep the channel open for the async outcome
      }
      if (msg.type === "rescanCardForms") {
        // §7 [T4]: reset the sig sentinel FIRST — bfcache restores this script's JS state on a
        // back-navigation, so without the reset the rescan's own report would be swallowed by its
        // own sig guard and the offer lost for the document's life. formsCache drops too (the SPA
        // that warranted a rescan invalidated the login scan as well).
        if (__ANDVARI_CARDFILL__) {
          lastCardSig = null;
          formsCache = null;
          cardFormsCache = null;
          reportCardForm();
        }
        sendResponse({ ok: true });
        return undefined;
      }
      if (msg.type === "dropCardChoice") {
        // A newer choice in another frame of the same payment form covers a kind of this frame's chosen
        // form. Or the person pressed Start over in the popup. A take still waiting for a late answer ends too.
        if (__ANDVARI_CARDFILL__) {
          endLateLooks();
          setCardFocus(null);
        }
        sendResponse({ ok: true });
        return undefined;
      }
      if (msg.type === "offerPendingSave" && isTop) offerBanner(msg.pending);
      // Unlock-prompt (2026-08-12): the approved save the user clicked while locked just landed
      // on unlock — confirm it. Sent to frame 0 only, and ONLY on a real write (a 2a suppress
      // stays silent SW-side). Same sentence as the banner's own success line.
      if (msg.type === "pendingSaveCommitted" && isTop) showToast(msg.otherAccount === true ? SAVED_IN_OTHER_ACCOUNT : msg.copyToast !== undefined ? copyToastParts(msg.copyToast) : savedToastParts(msg));
      return undefined;
    },
  );

  void safeSend({ type: "pageInfo", host: location.hostname });
  sweepShadowRoots(); // §3: roots present at load join the very first scan/report
  reportCardForm(); // S3: report any card forms present at load (metadata only)

  // Post-navigation re-offer — top frame only, or every iframe would grow a banner.
  if (isTop) {
    void (async () => {
      const r = await safeSend({ type: "pendingSave" });
      if (r?.pending) offerBanner(r.pending);
    })();
  }

  // Autofocus bootstrap: the page put the cursor in a login (or card) field before we loaded.
  // Documented residual, shared with the mutation auto-open: document.activeElement is the shadow
  // HOST for a field inside a shadow root, so a shadow-scoped autofocus resolves to no form here
  // and simply waits for the user's first real focusin.
  maybeOpen(document.activeElement);
  void maybeCardChip(document.activeElement);
}

if (location.hostname !== "") init();
