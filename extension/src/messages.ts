/**
 * The typed message protocol between popup ⇄ service worker ⇄ content script.
 * THIS FILE IS THE CONTRACT — background.ts implements the SW side, content and
 * popup consume it. Keep additive; every request carries `type`, every response
 * is a plain JSON-able object (structured-clone crosses the runtime boundary).
 *
 * ZK invariants encoded here:
 *  - A secret (password/TOTP) leaves the SW only via `reveal`, and only when the
 *    requesting page's host matches the item's saved uris — OR under a one-shot
 *    fill grant minted by an explicit user click in the popup (`fillFromPopup`).
 *  - List/match responses never carry passwords — name/username/uris only. Card lists
 *    carry a MASKED identity line ("Visa ••4242"), never the number/expiry/CVV.
 *  - `allItems` answers the POPUP only (security review 2026-10). It used to answer any injected
 *    frame, because the in-page dropdown's "Search all logins…" rendered the whole inventory in a
 *    closed shadow root; that in-page search could be clickjacked into a cross-site fill, so it now
 *    hands off to the popup and no page frame needs the inventory any more. A tab sender gets an
 *    empty list. `matches` stays answerable from pages — it is host-scoped and the dropdown needs it.
 *  - A card secret leaves the SW two ways, both explicit-user-action gated: (1) `revealCardField`
 *    — popup-only (the SW refuses tab senders), one field per request, straight to a clipboard
 *    write; (2) `revealCardForFill` — the S3 in-page fill path, redeemable ONLY by the exact frame
 *    that detected the card form, bound to browser-set `sender.origin` + `sender.frameId` + a live
 *    top-origin recheck, one-shot (design 2026-07-10-extension-card-fill). Neither ever routes a
 *    card value into a `snapshots`/save-banner path.
 *  - A card PAN ENTERS the SW only via `captureCard` (G2 save-card, the reverse of `reveal`): the
 *    content script reads a detected card form's OWN inputs on a trusted submit gesture, NEVER the
 *    CVV. The SW gates it same-origin (`sender.origin === topOrigin(tabId)`), holds the PAN in a
 *    module-scope Map (never a persisted `TabState`, so a lock never writes it at rest), and answers
 *    the MASKED PendingCardSave (no number). Resolving it seals a card doc at CARD_FORMAT_VERSION.
 *  - The C1 in-page card chip messages (`cardChipOffer`/`openPopupForCards`, design
 *    2026-07-26) carry NO VALUES IN EITHER DIRECTION. The requests have no members at all
 *    ([A2]/[S7]: a page-controlled member is the shape already struck once — every input the SW's
 *    gate reads is browser-set `sender.origin`/`sender.frameId`/`sender.tab.id`), and the answers
 *    are booleans only — no item name, no count, no masked identity, no origin echo, no kinds.
 *    The chip is a SIGNPOST: it mints nothing, and every card value still leaves the SW only
 *    through the popup-minted one-shot `revealCardForFill` ([A5] unchanged).
 *  - Locked state is FIRST-CLASS: list calls answer `{locked:true}` rather than
 *    pretending "no matches", so the UI can render an honest locked state.
 *  - WHO MAY SEND WHAT (security review 2026-10, A14): sendergate.ts classifies every `Req` type as
 *    content-sent or extension-page-only, and the SW's dispatch refuses an extension-page-only type
 *    from any sender whose `sender.url` is not one of this extension's pages, before the handler
 *    runs (the per-handler checks below stay). Adding a type here without classifying it there
 *    fails `tsc` and the extension suite.
 */
import type { CardFieldKind } from "./detect";
import type { OtherSiteQuestion } from "./othersite";

/** What a vault row of the save switch says (savevault.ts): a role the write gate lets write, or why it is greyed. */
export type RowReason = "owner" | "writer" | "deleted" | "frozen" | "failed" | "checking" | "withheld" | "reader";

/** One row of the vault lists (savevault.ts), as the worker hands it to the popup and the options page. */
export interface SaveVaultRow {
  readonly vaultId: string;
  readonly personal: boolean;
  /** The name shown (savevault.ts shownVaultName); null where it cannot be read here. */
  readonly name: string | null;
  readonly reason: RowReason;
  /** When the server says the vault was made (ms); absent where it is not known here. Drawn only to tell apart two rows
   *  whose names read the same (savevault.ts rowLines). */
  readonly createdAt?: number;
  /** Who owns a shared vault, from its verified log held here and the account's own contact records
   *  (savevault.ts rowOwner); drawn on the line under the name. Absent: no owner line is drawn. */
  readonly owner?: RowOwner;
}

/**
 * Who owns a shared vault, as the save switch draws it: the person's own (this account is the owner the vault's verified
 * log names); another owner the account keeps as a contact with the very owner key the log names, by the contact's label
 * as recorded; or anyone else, by fixed words. Never the server's member list, a display name, a role or the vault's name.
 */
export type RowOwner = { readonly kind: "yours" } | { readonly kind: "contact"; readonly label: string } | { readonly kind: "stranger" };

/** A vault as the save switch's rows are compared against it (savevault.ts rowLines): a drawn row, or a shared vault the
 *  session lists that gets no row (the gate gives it none), by its shown name. */
export type ListedVault = Pick<SaveVaultRow, "vaultId" | "personal" | "name" | "createdAt">;

/** A listable login — safe subset, never the password. */
export interface MatchItem {
  itemId: string;
  name: string;
  username: string | null;
  /** Saved site uris (non-secret — the popup detail view renders them as sanitized links).
   *  NOT a secret egress: uris are addresses, not credentials (contract note above). */
  uris: string[];
  /** true when the item's uris matched the requesting host (vs a search-all row). */
  siteMatch: boolean;
  hasTotp: boolean;
  /** G21 (2026-08-30 audit): the item lives in a READER-role vault — the server denies every push
   *  against it (Service.kt role=="reader" ⇒ Forbidden). The page-side surfaces (popup, content)
   *  can't see vault roles, so this flag is the ONE signal they read to suppress WRITE offers a
   *  reader can never complete — the popup TOTP paste-add and the search-all URI-link offer —
   *  instead of surfacing an action that dead-ends in a refusal. SW-side writableItem() stays the
   *  honest backstop. SW-computed (toMatchItem), never page-supplied. */
  readOnly: boolean;
}

/** A listable card — masked identity ONLY (SW-computed); `has*` flags let the popup render
 *  copy buttons without ever holding the fields themselves. */
export interface CardItem {
  itemId: string;
  name: string;
  /** "Visa ••4242" / "Card ••4242" / "card" — derived from the decrypted number SW-side. */
  subtitle: string;
  hasNumber: boolean;
  /** true only when the stored halves compose to MM/YY (card.ts composeShortExpiry). */
  hasExpiry: boolean;
  hasCvv: boolean;
  /** Tier 2 §6 copy parity: gates the cardholder-name copy button (appended — additive rule). */
  hasName: boolean;
}

/** The one field of a login the popup's reveal asks for (the one-time code as "code"). */
export type RevealField = "username" | "password" | "code";

export interface RevealedSecret {
  username: string | null;
  password: string | null;
  /** Current TOTP code when the item carries login.totp (so fill can auto-copy it). */
  totpCode: string | null;
}

/** S3 in-page card fill: the values a `revealCardForFill` redemption returns — composed SW-side,
 *  and ONLY for the kinds the detected form declared ([A2]/egress step 4: "CVV only if a CVV
 *  field was detected"). Held strictly function-local in the content script; never snapshotted,
 *  never rendered ([A6]). v2 (Tier 1 §6): the expiry HALVES ride INDEPENDENTLY — a parseable
 *  month with a junk year still fills month-only targets; combined targets need both. cardfill.ts
 *  `CardFillValues` is this shape's structural twin (the pure leaf must not import this
 *  chrome-typed file) — keep them in lockstep. */
export interface CardFillFields {
  number?: string;
  /** Composed MM/YY (CardNormalize parity) — BACK-COMPAT only: the fill adapters use the halves
   *  below; this survives for the popup copy path and pre-v2 receivers. */
  expiry?: string;
  name?: string;
  cvv?: string;
  /** Canonical "MM" (card.ts padMonth), independent of the year half. */
  expMonth?: string;
  /** yearTo2/yearTo4 of the stored year, independent of the month half. */
  expYear2?: string;
  expYear4?: string;
  /** SW-derived brand id ("visa"…), NEVER a stored field. [T9] double-gate: composed ONLY when the
   *  form declared cardtype AND cardnumber — the zero-new-information argument (the same response
   *  already carries the PAN) must never depend on a future registry shape. */
  brand?: string;
  /** G3 [X3-A4d]: stored billing postal code — present ONLY when the chosen form declared
   *  cardpostal. Filled verbatim (alphanumeric; no digit-strip). */
  postalCode?: string;
}

/** Why an in-page card fill wrote NOTHING (parity with FillFailCode; the copy lives in the
 *  surface). `no_form` = the granted frame had no live card form; `not_allowed` = a redemption
 *  origin/frame check refused. */
export type CardFillFailCode =
  | "locked"
  | "not_allowed"
  | "no_form"
  | "no_fields"
  | "unreachable"
  | "no_focus" //    no card field was chosen in a payment provider's card box: the fill does not guess which is meant (C1)
  | "not_visible" // the chosen field cannot be seen in its box (hidden, transparent, tiny, off screen, covered)
  | "closed_form" // the box keeps its card form in a closed shadow root, where no field can be chosen (M2)
  | "page_form" //   the page takes the card in its own fields: andvari fills a card only into a payment provider's box
  | "provider_not_allowed" // a payment provider's box is there, but andvari may not run in it (Safari asks per site)
  | "duplicate_fields" // two provider card frames in the tab ask for the same card detail: nothing is filled
  | "changed" //       the frames to fill are not the ones the popup showed: the page changed since
  | "fill_off" //      this build has no in-page card fill (cardfillflag.ts)
  | "mixed_forms" //   the person tapped card fields in two different payment forms: they start over and tap one
  | "no_frame_origin"; // this browser does not say which site a frame comes from (Firefox before 126): no card in a frame

/** The content script's honest card-fill outcome (F9, Tier 1 §5) — `card` = EVERY declared kind
 *  landed (read-back verified); `partial` = some landed, some didn't; `nothing` as before. A kind
 *  with no derivable value (absent stored field, unparseable half, no option match, fit-guard
 *  skip, read-back mismatch) files in `missedKinds` — the popup names them so the copy buttons
 *  can cover the gap. Set iff filled === "nothing": `code`. */
export interface CardFillOutcome {
  filled: "card" | "partial" | "nothing";
  filledKinds: CardFieldKind[];
  missedKinds: CardFieldKind[];
  /** Of [missedKinds], those left empty because their field cannot be seen (review H1: a fill writes only
   *  into fields that pass the visibility rules, never into a hidden one). */
  unseenKinds?: CardFieldKind[];
  code?: CardFillFailCode;
}

/** Cut M (v2 #14): why a fill wrote NOTHING — crosses the seam as a code (the user-facing
 *  sentences live in errors.ts fillErrorCopy, per the error canon). `locked`/`not_allowed`
 *  come from the SW's reveal gate; the rest are the content script's own ground truth. */
export type FillFailCode =
  | "locked" //        vault locked before the secret could be revealed
  | "not_allowed" //   reveal refused (host mismatch, expired grant, unknown item)
  | "no_form" //       no fillable login form in the page (or it left the DOM)
  | "no_fields" //     a form exists but none of its fields matched the secret's parts
  | "no_secret" //     the item carries neither username nor password
  | "unreachable"; //  SW/content messaging failed mid-flight

/** Cut M (v2 #14): the content script's HONEST fill outcome — exactly which parts landed in
 *  the page's fields. The old contract reported message DELIVERY as success; this is what the
 *  dropdown toast and the popup's "Fill this page" verdict are built from. */
export interface FillOutcome {
  filled: "both" | "username" | "password" | "nothing";
  /** Set iff filled === "nothing". */
  code?: FillFailCode;
}

/** G2 save-card capture (design 2026-07-23 §G2 [X2-A3]) — the card fields the content script reads
 *  from a detected card form's OWN inputs on a trusted submit gesture, Luhn-gated content-side, and
 *  sends to the SW via `captureCard`. This is the ONE page→SW PAN egress (the reverse of `reveal`):
 *  the full number crosses so the SW can offer to save/update a card doc. NEVER the CVV — the CVV is
 *  write-only from the vault ([X2-A3] capture set = number/expMonth/expYear/cardholderName/postalCode?).
 *  Halves are canonical: expMonth "MM" (padMonth), expYear 4-digit (yearTo4). */
export interface CaptureCardFields {
  number: string;
  expMonth: string;
  expYear: string;
  cardholderName: string;
  postalCode?: string;
}

/** [X2-A7] the MASKED public shape of a pending card save — what the SW hands the in-page banner.
 *  OMITS `number` (and expiry/CVV): the raw PAN never leaves the SW (pinned like the [A9] card-fill
 *  egress anchors). `cardSubtitle` is the SW-computed identity line ("Visa ••4242"); `updatesItemId`
 *  is set when the captured PAN matches an existing card (an UPDATE of expiry/name, not a new card). */
export interface PendingCardSave {
  host: string;
  cardSubtitle: string;
  updatesItemId?: string;
  updatesItemName?: string;
}

export interface PendingSave {
  host: string;
  username: string;
  /** set → this is an UPDATE of an existing item's password, not a new login */
  updatesItemId: string | null;
  updatesItemName: string | null;
  /** the existing item's username, shown in the Update banner so a user can tell a password
   *  change from a wrong-account merge (auto-saved items are named after the host). */
  updatesItemUsername: string | null;
  /** An update only: the host of the SAVED login's own address (as stored, normalized as a match target), which the
   *  Update banner names; never the host of the page the password was caught on. Optional: a pending kept by an older
   *  worker lacks it. */
  updatesItemHost?: string | null;
  /** Security review 2026-10, branch A11 (q14): the DESTINATION vault's name (decrypted under a held key; null when
   *  it does not decrypt), and whether that vault is not the in-force personal vault. Optional: a pending persisted
   *  by an older worker lacks them (the banner then names no vault and treats an update as shared). */
  vaultName?: string | null;
  vaultShared?: boolean;
  /** A NEW login whose vault (the popup's switch) the write gate refuses now: the banner says so and offers only the
   *  personal vault, for this one login (savevault.ts). */
  vaultRefused?: boolean;
  /** An update only: true where the login lives in the in-force personal vault, by its vault id, never its name. Absent
   *  or false, the banner speaks of a shared vault (an older worker's pending carries none). */
  updatesPersonal?: boolean;
  /** A number that changes at each offer of this login: a press sends back the one its banner was drawn with. */
  offerSeq?: number;
}

/** Unlock outcome code — set by background.ts's unlock mapper, rendered as canonical copy by the
 *  popup (extension/src/errors.ts). Codes cross the seam; user-facing sentences live only in the
 *  surface (design decision 4). `network` is a fetch rejection; `unknown` is the catch-all. */
export type UnlockCode =
  | "bad_credentials"
  | "totp_required" // 0.16.3: no longer a dead-end — flips the popup to the code field
  | "totp_bad_code" // wrong/replayed code on the retry (the sign-in proof already passed at challenge time)
  | "totp_rate_limited" // 429 on the retry — too many attempts
  | "rate_limited" // 429 on the password's sign-in: the sign-in's back-off (said as "at least a minute")
  | "totp_expired" // the 5-min challenge fused / the SW was evicted → sign in again
  | "totp_enroll_required" // restricted session (instance requires TOTP, user not enrolled) → web vault
  | "aborted" // a server switch / lock landed mid-sign-in — the popup silently re-renders, no error
  | "upgrade_required"
  | "identity_mismatch"
  | "memory_unreadable" // what this extension remembers of the server's accounts could not be read: nothing taken, try again
  | "keys_damaged" // H67: the account's stored wrappedUvk isn't a readable envelope — terminal, not credentials
  | "kdf_policy"
  | "bad_wire_id" // A11 (c18): a login answer with malformed session ids (A10 grammar) — tampering class, terminal
  | "confirm_server" // no server is chosen, or its pin forked or is damaged (serverstate.ts) — nothing was sent anywhere
  | "link_required" // §8.7: a correct password, but the account only allows linked devices, which the extension cannot be
  | "server_fork" // §4.4: the card chain forked at sign-in — the extension stopped before anything password-derived left
  | "card_invalid" // the served card chain does not verify — nothing password-derived was sent
  | "operator_account" // §12.2 rule 7: the session is the operator account's — revoked at once, refused
  | "remade_account" // the address is known here as another account (accountmemory.ts): both possibilities are said
  | "server_moved" // a verified card names a move waiting for the person: the card notice and its press say it, no other line
  | "server_moved_unconfirmed" // the login met the server's moved answer and no verified card names a move: never a wrong password
  | "server_error"
  | "network"
  | "unknown";

/** serverstate.ts ServerBlock, structurally: while one stands, the worker dials no server (design 2026-11-15 §4.4).
 *  `no_server` — none chosen yet (the first popup offers "andvari" or "Your own server"); `no_store` — this browser
 *  mode cannot keep a server or its pin; `unsettled` — the trusted store did not answer; `pin_damaged` — the origin's
 *  pin record does not decode; `fork` — the origin's identity changed in a way andvari can't verify. */
export type ServerBlockWire =
  | { kind: "no_server" }
  | { kind: "no_store" }
  | { kind: "unsettled" }
  | { kind: "pin_damaged"; origin: string }
  | { kind: "fork"; origin: string };

/** What the pinned card says beside a working server (§4.4): an older chain served (`withheld`); the baked public
 *  instance says it changed (`changed`, never followed); a move or a `kind` change awaiting the person. Names are the
 *  card's `name` text, always shown with the origin. */
export type CardNoticeWire =
  | { kind: "withheld" }
  /** The last refresh found a newer card that does not verify; the pin stays at the card checked before. */
  | { kind: "invalid" }
  | { kind: "changed" }
  | { kind: "move"; name: string; from: string; to: string; hash: string }
  | { kind: "kind"; name: string; origin: string; to: "public" | "private"; hash: string }
  /** §4.4: the server is stopped by a fork while this browser's copy stays readable (an unlocked session). */
  | { kind: "fork"; origin: string };

/** The Trust Gate's card line for a typed address (§4.4, §12.3): the dialed origin, the name the server calls itself,
 *  the operator key's 32-hex short form, and the card hash the confirm must name. */
export interface TrustGateCardWire {
  origin: string;
  name: string;
  operatorShortFp: string;
  hash: string;
  /** "Switch to a different server?" when a server is already chosen, else "Connect to this server?". */
  switching: boolean;
}

/** Why choosing a server failed (§4.4, §2.4 pinning verdicts, R4). */
export type ChooseServerCode =
  | "invalid" // not in the §2.2 origin grammar (ORIGIN_REFUSED)
  | "no_permission" // the browser did not grant access to that origin
  | "unavailable" // the chain could not be fetched
  | "redirected" // the address answered with a redirect, which is never followed (`redirectTo`: where it points, when known)
  | "card_invalid" // the served chain does not verify
  | "chain_too_long" // a first pin: the chain is longer than the extension verifies (instancecard.ts MAX_FIRST_PIN_CARDS)
  | "withheld" // no card is served
  | "origin_mismatch"
  | "card0_mismatch"
  | "instance_mismatch"
  | "fork"
  | "changed" // the baked instance's chain names another kind than the baked one
  | "no_public_instance" // this build does not know the public instance's card 0 yet
  | "pin_conflict"
  | "pin_damaged"
  | "stale" // the confirm names another card than the gate showed
  | "storage"
  | "not_allowed";

/** Save-failure code for a resolved pending save — mapped to copy by the surface (never the raw
 *  SW error string, which used to leak "locked"/"save failed (conflict)" into the banner). `cannot_tell`: a new item's
 *  answer was lost, so it may be stored; a second try sends the same item, taken once. */
export type SaveErrorCode = "locked" | "no_personal_vault" | "conflict" | "rejected" | "failed" | "app_no_account" | "app_unavailable" | "shared_vault" | "server_fork" | "server_ended" | "cannot_tell" | "app_refused";

/** TOTP-add failure code (setTotp, design 2026-08-12) — mapped to copy by the
 *  surface. `exists` = the add-only contract refused a replace; `not_allowed` = a tab sender (the
 *  write is popup-only — security review 2026-10 retired the page lane); `invalid` = the shared
 *  normalize + parse gate rejected the secret; `read_only` (G21) = a reader-role vault the server
 *  would refuse the push against — the honest SW backstop for the suppressed page-side offer. */
export type TotpAddCode = "locked" | "no_personal_vault" | "invalid" | "exists" | "not_allowed" | "conflict" | "failed" | "read_only";

/** Extension quick-unlock Tier B (spec 01 §8.4). Redeem-failure code — mapped to copy by the popup.
 *  `wrong_pin` carries the remaining attempts; `expired` = past the 24 h window (blob kept, use the
 *  master password); `exhausted`/`corrupt`/`stale_uvk` = the blob was wiped (re-enroll after a full
 *  unlock); `revoked`/`kdf_policy` = a full wipe + full sign-in; `not_armed`/`aborted` = a benign race. */
export type PinUnlockCode =
  | "wrong_pin"
  | "expired"
  | "exhausted"
  | "not_armed"
  | "corrupt"
  | "stale_uvk"
  | "keys_damaged" // A13 (q38): the served account-key blob is not a readable envelope — terminal, blob kept
  | "revoked"
  | "not_confirmed" // the record held no refresh token (a refresh got no answer before the lock): nothing sent, not revoked
  | "network"
  | "server_error"
  | "identity_mismatch"
  | "memory_unreadable" // what this extension remembers of the server's accounts could not be read: nothing taken, try again
  | "kdf_policy"
  | "confirm_server" // no usable server (serverstate.ts) — nothing was sent anywhere
  | "server_fork" // §4.4: the card chain forked — nothing was spent
  | "card_invalid" // the served card chain does not verify — nothing was spent
  | "operator_account" // §12.2 rule 7: the pinned card names this account as the operator — signed out
  | "aborted";

/** Said beside a quick unlock that opened the vault. `quick_unlock_not_updated`: the vault is open, but the
 *  quick-unlock record could not be written afterwards (its locked-token stash was not cleared); it is kept, and the
 *  next lock re-arms it. */
export type QuickUnlockNotice = "quick_unlock_not_updated";

/** Said beside a password (or one-time-code) sign-in that opened the vault. `quick_unlock_not_updated`:
 *  the quick-unlock record could not be re-stamped (it keeps its earlier window). `session_not_saved`: the session could
 *  not be written to this browser's session storage, so a worker that stops before the next lock comes back locked. */
export type UnlockNotice = QuickUnlockNotice | "session_not_saved" | "account_remembered";

/** Why the PIN entropy floor rejected an enrollment PIN (breaker A2⊕B8) — the popup renders a nudge. */
export type PinWeakReason = "too_short" | "digits_need_length" | "trivial";

/** Quick-unlock enrollment-failure code. `weak_pin` additionally carries a `reason`. `unavailable` (A16): nothing here
 *  can keep the record — no session sealing key (no IndexedDB in this browser mode), or on Chrome the storage.session
 *  access level could not be confirmed — so nothing would ever arm. */
export type EnrollCode = "locked" | "must_change_password" | "need_full_unlock" | "weak_pin" | "unavailable" | "switched_off";

/** Biometric quick-unlock redeem failure (0.17.0). No `wrong_pin`/`exhausted` — a hardware-held
 *  full-entropy PRF secret has no offline oracle, so there is no attempt budget. `bio_cancelled` =
 *  the OS ceremony was cancelled / timed out / the passkey was deleted (record KEPT, retry allowed);
 *  the remaining codes are the byte-identical server-dance outcomes shared with the PIN lane. */
export type BioUnlockCode =
  | "bio_cancelled"
  | "not_armed"
  | "expired"
  | "corrupt"
  | "stale_uvk"
  | "keys_damaged" // A13 (q38): the served account-key blob is not a readable envelope — terminal, blob kept
  | "revoked"
  | "not_confirmed" // the record held no refresh token (a refresh got no answer before the lock): nothing sent, not revoked
  | "network"
  | "server_error"
  | "identity_mismatch"
  | "memory_unreadable" // what this extension remembers of the server's accounts could not be read: nothing taken, try again
  | "kdf_policy"
  | "confirm_server" // no usable server (serverstate.ts) — nothing was sent anywhere
  | "server_fork" // §4.4: the card chain forked — nothing was spent
  | "card_invalid" // the served card chain does not verify — nothing was spent
  | "operator_account" // §12.2 rule 7: the pinned card names this account as the operator — signed out
  | "aborted";

/** Biometric enrollment refusal (0.17.0). `bio_unsupported` = no platform authenticator / no PRF;
 *  `bio_cancelled` = the enroll ceremony threw (nothing written — amendment 3). */
export type EnrollBioCode = "locked" | "must_change_password" | "need_full_unlock" | "bio_unsupported" | "bio_cancelled" | "unavailable" | "switched_off";

/**
 * A conflict copy that landed without some of its files (spec 03 §5, §9): the server no longer holds them for this
 * account (403 no_grant), so the copy was saved with its text and every other file. [kind]: the save it followed (a
 * save, or a one-time code add). [itemName]: the saved item's name as the worker holds it; [fileNames]: each left-out
 * file's name as the kept version names it, null where it names none.
 */
export interface CopyLeftOut {
  kind: "save" | "totp";
  itemName: string;
  fileNames: (string | null)[];
}
/**
 * A {@link CopyLeftOut} still to be shown on the popup's result line, by the copy's id. With [unopened]: the copy landed
 * without those files too, each of which downloaded but would not open on 3 separate syncs, named as
 * [fileNames] are. With [dropped]: no copy was made after all, and its held record is removed: the
 * vault is now reader-only for this account, it is no longer open to this account (gone), or the held record no longer
 * opens under the account's key (unreadable; then [itemName] is blank), or the held row does not open while the key of
 * its vault is held (unreadable, named); [fileNames] is then empty. With both [fileNames] and [unopened]: the joined
 * form. The lines for files that did not open, for no copy and the joined form are the popup's only, never the page's toast.
 */
export interface CopyLeftOutNotice extends CopyLeftOut {
  copyId: string;
  unopened?: (string | null)[];
  dropped?: "reader" | "gone" | "unreadable" | "refused";
  /** A line of its own kind (then [fileNames] is empty): see {@link CopySavedOver}. [itemName] is the item's name as
   *  saved, its copy mark included, for one item whose name reads here; blank otherwise. */
  savedOver?: CopySavedOver;
}
/**
 * The saved-over line, one per vault with a count, said once: a kept value's, a moved copy's or a put back's own put was
 * answered conflict (spec 03 §5: the server applied it over a value under the same id, which stays in the item's
 * history), and what it displaced differs from what was saved and opens here. Such a put is never kept or moved again.
 * [itemIds]: the items saved so in [vaultId], each counted once, until the popup has said the line. [vaultName]: in the
 * status answer only, the vault's shown name (shownVaultName), absent where it has none to show.
 */
export interface CopySavedOver {
  vaultId: string;
  itemIds: string[];
  vaultName?: string;
}
/**
 * A conflict copy held unsent (spec 03 §5): the save it followed ([kind]), the saved item's name ([itemName]), and
 * whether it is held in the worker's memory only ([inMemoryOnly]: no personal vault key to seal it under, or the store
 * write failed), so that a lock or a stopped worker loses it. Popup only: it carries the item's name.
 */
export interface CopyWaits {
  kind: "save" | "totp";
  itemName: string;
  inMemoryOnly: boolean;
  /** The copy's last refusal was quota_exceeded: the storage it goes into is full. "yours": the personal vault or a vault
   *  this account owns; "theirs": a vault someone else owns. In the status answer only, for the popup's second line. */
  storageFull?: "yours" | "theirs";
}
/**
 * What the in-page toast is told of the save's conflict copy (landed without some files, or waiting). Never a name: a page can reach
 * what the extension draws in it. leftOut: the copy landed without [count] files the server no longer holds for this
 * account; waits: the copy is held unsent, in this browser's store, or ([inMemoryOnly]) in the worker's memory only;
 * savedOver: the save's copy run saved [count] items over changes made elsewhere ({@link CopySavedOver}).
 */
export type CopyToast = { state: "leftOut"; count: number } | { state: "waits"; inMemoryOnly: boolean } | { state: "savedOver"; count: number };

export type Req =
  /** [takeLost]: the popup's own render, which says the captures a lock deleted unsaved (Res<"status">.capturesLost);
   *  that read takes them, so they are said once. Every other status read leaves them. */
  | { type: "status"; takeLost?: boolean }
  /** Popup + options (design 2026-11-15 §12.2): choose the server. `public` pins the baked public instance (no
   *  gate) and switches to it; `own` fetches and verifies the typed origin's chain and answers the Trust Gate's card
   *  line — nothing is kept until `confirmServer`. A server that already has a pin is refreshed against it, never
   *  re-pinned (§4.4). Extension pages only. [look]: only say whether choosing it would switch at once (`atOnce`: a
   *  server this browser trusts, or the baked public instance) or show the Trust Gate first; nothing is fetched, kept
   *  or switched. The options page asks before a switch that would lock an open vault over unsaved captures. */
  | { type: "chooseServer"; choice: "public" | "own"; origin?: string; look?: boolean }
  /** Popup + options: the Trust Gate's Connect for the card `chooseServer` showed (named by its hash). */
  | { type: "confirmServer"; origin: string; hash: string }
  /** Popup + options: "Forget this server" (§12.3) — the way out of a fork or a damaged pin: removes the current
   *  server's pin and data and leaves no server chosen. */
  | { type: "forgetServer" }
  /** Popup: "Forget the earlier account on this device", after its second confirmation, for the
   *  address of the refusal "another account under a known address". Keeps that account's key record and the pin. */
  | { type: "forgetEarlierAccount"; email: string }
  /** Popup: the person confirmed the pending move or `kind` change the card notice named (never the baked
   *  instance's). `hash` is the pending card's. */
  | { type: "followServerChange"; hash: string }
  /** Popup: "Not now" at the `kind` change notice. The notice for that card (named by its
   *  hash) stays closed until the next unlock, and the old `kind` stays in force; nothing is written. */
  | { type: "deferServerChange"; hash: string }
  | { type: "unlock"; email: string; password: string }
  /** Popup: finish a TOTP-gated sign-in with the authenticator code (0.16.3). Follows an `unlock`
   *  that answered `totp_required`; the SW holds the already-derived keys so no second KDF runs.
   *  Renders ONLY in the popup (chrome-extension://), never a page — same law as the PIN. */
  | { type: "unlockTotp"; code: string }
  /** Popup: abandon a pending TOTP challenge ("start over" / bad-code cap) — drops the in-memory keys. */
  | { type: "cancelTotp" }
  | { type: "lock" }
  /** Explicit full sign-out (a new popup action) — clears everything INCLUDING the quick-unlock blob
   *  + co-key + retained tokens (spec 01 §8.4; distinct from `lock`, which may arm quick unlock). */
  | { type: "signOut" }
  /** Popup: redeem an armed quick-unlock with the PIN (spec 01 §8.4). Renders ONLY in the popup
   *  (chrome-extension://), never a page — breaker B7. */
  | { type: "unlockWithPin"; pin: string }
  /** Popup: enroll a quick-unlock PIN over the in-memory UVK (only while unlocked; refused while
   *  mustChangePassword). Never carries key material — the SW holds the UVK (breaker B1). */
  | { type: "enrollQuickUnlock"; pin: string }
  /** Popup: redeem an armed BIOMETRIC quick-unlock (0.17.0) — the SW opens the WebAuthn connector
   *  window, runs the ceremony, and does the same server dance as `unlockWithPin`. No payload; the
   *  UVK never leaves the SW. Renders ONLY in the popup (breaker B7). */
  | { type: "unlockWithBio" }
  /** Popup: enroll biometric quick-unlock over the in-memory UVK (only while unlocked; same gates as
   *  `enrollQuickUnlock`). Opens the connector for the create()+PRF ceremony. Never carries key material.
   *  (Platform capability is probed IN the popup via isUserVerifyingPlatformAuthenticatorAvailable —
   *  a page context WebAuthn query the SW can't make — so there is no separate capability message.) */
  | { type: "enrollQuickUnlockBio" }
  /** Popup: turn quick unlock off — a full wipe, no auth gate (§8.1 parity). */
  | { type: "disableQuickUnlock" }
  /** Popup: the one-time post-unlock offer card was dismissed (durable, the worker's trusted store — breaker B7). */
  | { type: "dismissQuickUnlockOffer" }
  /** Popup: the copy notices (Res<"status">.copyNotices) it has shown on its result line, by copy id: each is said once. */
  | { type: "dismissCopyNotices"; copyIds: string[] }
  /** Popup: the person dismissed one line of the item-replay notice, the line of [vaultId] and its case ([reason], and
   *  [setAside]), which showed [count] items. The worker hides that line until the lock while it counts no more items;
   *  nothing is sent to the server and no item changes. */
  | { type: "dismissItemReplay"; vaultId: string; reason: string; setAside: boolean; count: number }
  /** Options page ONLY: the explicit "Remove data for this server" action (design §4.2/B2-7 — the
   *  ONLY destructive per-origin path; a server switch PRESERVES the old origin's namespace). Purges
   *  exactly `origin`'s namespaced keys (quick-unlock/PIN co-key + cached channel state) everywhere,
   *  touching no other origin. `origin` is a raw/canonical origin string; the SW re-canonicalizes it. */
  | { type: "purgeServerData"; origin: string }
  /** Options page + popup (security review 2026-10, A15): the origin the worker's api is built for, whether this
   *  browser can keep a server choice at all (false when IndexedDB is unavailable, e.g. Firefox's permanent private
   *  browsing), and (A15 review F1) a block: while one stands the worker dials NO server — a previous server awaits
   *  the user's confirm (display only until the Trust Gate commits it), or the trusted store did not answer. Pages
   *  never read the trusted store themselves; they ask here. Extension pages only. */
  | { type: "serverInfo" }
  /** Popup ONLY, Safari build: ask the andvari app for its server (native message) and adopt it when it differs — the
   *  app ran the Trust Gate, so the worker commits it as the options page's Connect does. `app` says what the app
   *  answered: its server (now in effect), none yet, or nothing (another browser, or no answer). */
  | { type: "appServer" }
  /** Popup ONLY, Safari build: what the app answered the popup's own native ask (its server, or null for none), relayed
   *  when the worker's ask got no answer. Adopted exactly as the worker's own answer is. */
  | { type: "appServerAnswer"; url: string | null; nativeSave?: boolean; askedAt: number }
  /** Popup ONLY, Safari build: why no server is in effect, for the popup's Details. Answered at once, before the
   *  worker's start settles, and carries no secret: stages, kinds and an origin. */
  | { type: "serverDiag" }
  /** Popup ONLY, Safari build: unlock the andvari app's vault for this popup. The native handler runs Face ID and
   *  answers with the logins' names, usernames and addresses (appvault.ts); `message` says what to do in the app when
   *  nothing can be opened here. */
  | { type: "appUnlock" }
  /** Popup ONLY: the ask before a secret is shown or copied (askagain.ts AskReq has each one's rule). Written out here,
   *  not imported: the content bundle's closure reaches this file, and askagain.ts holds the popup's own send. */
  | { type: "askState" }
  | { type: "requestSecret"; itemId: string; field: "password" | "notes" | "totp" | "cardNumber" | "cardCode"; use: "show" | "copy" }
  | { type: "answerAsk"; password: string }
  | { type: "cancelAsk" }
  | { type: "setAskAgain"; on: boolean }
  | { type: "ping" }
  /** Content: logins whose uris match `host` (state-aware). PASSIVE ([K13]): the dropdown's
   *  open-query rides the same trusted focusin a page can drive with HTMLElement.focus(), so it
   *  must never re-arm the idle autolock — the pick (`reveal`) is the user-activity signal. A tab sender's `host` is
   *  ignored (its browser-set origin decides); the popup names the active tab's ORIGIN here, scheme included, since a
   *  plain-http page matches only an address saved as http (F4, spec 05 autofill (e)). */
  | { type: "matches"; host: string }
  /** Popup ONLY: all logins, optionally filtered by a query (name/username/uri contains). A tab
   *  sender gets an empty list (contract header). */
  | { type: "allItems"; query?: string }
  /** Content, SIGNUP FORMS ONLY: is this just-typed password already used by another login?
   *  UNLOCKED-ONLY by design: answering it while locked would require a membership oracle over the
   *  vault's PASSWORDS, which is strictly more disclosure than the locked compartment already
   *  carries (see content.ts checkPasswordReuse for the full argument). Security review 2026-10:
   *  NOTHING comes back to the page side — `ok` only says the ask was received. A hit is kept
   *  SW-side for the tab and shown on the toolbar badge and in the popup (`reuseNotice`). */
  | { type: "passwordReuse"; password: string }
  /** Popup ONLY: the active tab's pending reuse warning, if any (consumed by the read). A tab
   *  sender gets null — the count must never reach a page frame. */
  | { type: "reuseNotice" }
  /** Popup: all cards for the copy-only Cards group (query filters name/subtitle). */
  | { type: "cardItems"; query?: string }
  /** Popup/options: the vaults a new login can be saved in (savevault.ts), the switch's vault and the default. */
  | { type: "saveVaults" }
  /** Popup: move the switch to [vaultId]; options (`asDefault`): make it the default, which also moves the switch. */
  | { type: "setSaveVault"; vaultId: string; asDefault?: boolean }
  /** Secret for a fill. The SW hands out the secret only when (a) the caller's host matches the
   *  item's uris, (b) a one-shot popup grant covers it, or (c) the POPUP sets `explicit` — its own
   *  reveal/copy buttons, extension-owned UI with no tab. The matched host is the browser-set
   *  `sender.origin`'s host for TAB senders ([A2], fail-closed on a missing/opaque origin); `host`
   *  is read only from the popup, which has no tab and names the active tab's origin (`activeTabPage()`; its scheme
   *  decides the match, F4).
   *  Security review 2026-10 (root cause B): `explicit` from a TAB sender is IGNORED. It used to be
   *  checked ahead of the host gate for the in-page search-all pick, on the theory that a trusted
   *  click inside our closed shadow root could not be steered; it could — the shadow HOST is page
   *  DOM, so a page could make the dropdown transparent or paint a decoy over it. A cross-site fill
   *  into a page now needs (b): the user confirms the item in the popup, which mints the grant.
   *  The decision lives in revealgate.ts. Trust model otherwise unchanged: pages cannot send runtime
   *  messages here (no externally_connectable), and the content script requires `isTrusted` events
   *  that pass the in-page visibility guard (visibilityguard.ts) on fill/save clicks. */
  | {
      type: "reveal";
      itemId: string;
      host: string;
      explicit?: boolean;
      forCopy?: boolean;
      /** The popup names the one field it shows or copies; from the popup the answer carries that field alone and
       *  the other two are null. With no field the popup gets the password alone, and an item with no password gives
       *  nothing. A page's reveal is a fill and gets the whole login, whatever this says. */
      field?: RevealField;
    }
  /** Popup ONLY (the SW refuses senders with a tab, i.e. content scripts — the grant is minted for
   *  whatever tab is ACTIVE, which need not be the sender's): user explicitly picked an item to
   *  fill into the active tab → SW mints a one-shot grant for (tabId,itemId) and forwards
   *  {type:"fillItem"} to that tab's top frame. */
  | { type: "fillFromPopup"; itemId: string; /** The person confirmed filling a login saved for another site: the `confirm` token of the question they answered yes to, which holds for that login on that top-level origin only. */ confirmedOtherSite?: string; /** The origin of the page the popup showed (its "This site" list): the worker fills only while the active tab's top origin is still this one, and refuses without it. */ page?: string }
  /** Popup ONLY (the SW refuses senders with a tab, i.e. content scripts): one card field
   *  for a copy — the value goes straight to the popup's clipboard write, never into a page
   *  or the popup DOM. Cards are deliberately not uri-bound, so there is no host gate; the
   *  gate is the explicit click on a copy button in OUR popup plus the unlocked session.
   *  Tier 2 §6: `"name"` joins the union (copy parity — every surface copies number/expiry/
   *  name/CVV); additive, same popup-only guard + doc.type==="card" gate. */
  | { type: "revealCardField"; itemId: string; field: "number" | "expiry" | "name" | "cvv"; forCopy?: boolean }
  /** Content: page captured a submitted credential. SW decides save-vs-update and
   *  stores it as the pending save for the tab (survives navigation). PASSIVE (F01): a submit is
   *  page-DRIVEABLE — `form.requestSubmit()` fires one with isTrusted true and no user gesture —
   *  so it must never re-arm the idle autolock; the user's own signal is `resolvePendingSave`.
   *  The capture itself needs a fresh gesture content-side (consumeLoginGesture): a trusted
   *  click/Enter, or the SW's own `fillItem` delivery — a popup fill is a user click this document
   *  cannot see, and the sites that auto-submit on fill are exactly the ones that would lose the
   *  banner without it. */
  | { type: "capturedCredential"; username: string; password: string }
  /** Content (G2 [X2-A3]): a card form was submitted under a trusted gesture — the frame's OWN card
   *  inputs, Luhn-gated content-side, NEVER the CVV. The SW re-Luhns, discards any capture whose
   *  `sender.origin !== topOrigin(tabId)` ([X2-A2] same-origin gate — a cross-origin/PSP frame never
   *  drives a save), and offers a save/update against the tab's `pendingCardSave` slot. Carries the
   *  PAN (the reverse of `reveal`); the answer is the MASKED PendingCardSave, never the number. */
  | { type: "captureCard"; fields: CaptureCardFields }
  /** Content: resolve the tab's pending card save (G2). Frame-gated like the login twin: only
   *  the frame captureCard recorded (or the popup) may save/dismiss — any other frame is
   *  answered "nothing pending" ([X2-A2] resolve half). */
  | { type: "resolvePendingCardSave"; action: "save" | "dismiss" }
  /** Content (on load, TOP FRAME) / popup: is there a pending save to (re-)offer for this tab?
   *  The SW answers sub-frames `{pending:null}` — the metadata (host/username/vault-item names)
   *  belongs to the top frame that captured it. [K13]-adjacent: PASSIVE (fires on every load, so
   *  an auto-refreshing tab must not defer the idle autolock). */
  | { type: "pendingSave" }
  /** Content/popup: resolve the tab's pending save. Resolvable ONLY by the frame that captured
   *  it (or the popup) — the card entry's frame rule, mirrored. */
  | { type: "resolvePendingSave"; action: "save" | "savePersonal" | "dismiss"; offerSeq?: number }
  /** Content (unlock-prompt, design 2026-08-12): the banner's Save click answered `locked`, so
   *  the banner asks the SW to SUMMON the unlock screen via `chrome.action.openPopup()` instead
   *  of only naming it. EXACTLY this literal — no members ([A2]-adjacent: the SW reads only
   *  browser-set sender fields). The side effect is bound to a GENUINE locked offer: the SW opens
   *  nothing unless this tab holds a live pending save, resolvable by this frame, while the vault
   *  is locked. `opened` is the honest resolution of that ONE call ([K14]: on Firefox it is
   *  EXPECTED to reject and the banner's toolbar sentence is the primary path there). NON-passive:
   *  it rides the banner's isTrusted Save click, i.e. genuine user activity. */
  | { type: "openPopupForSave" }
  /** Append https://<host> to an item's login.uris (additive; preserves the tail). A vault WRITE:
   *  a TAB sender may only link ITS OWN host (`host` must equal the browser-set `sender.origin`'s
   *  host — [A2], fail-closed on a missing/opaque origin), so a page-side caller can never make an
   *  item match a site the user never visited. Popup senders (no tab) are unrestricted. */
  | { type: "linkUri"; itemId: string; host: string }
  | { type: "generate" }
  /** Popup: live TOTP code for an item's detail row.
   *
   *  `forCopy` marks the ONE send that is a user action rather than a render: the chip's click
   *  handler (copyTotp), which puts the code on the clipboard. Everything else on this message is
   *  the popup's 1 s ticker refreshing every visible chip, which is why "totp" is in PASSIVE_MSGS.
   *  H69 (2026-09-13 audit) needs the two told apart before the SW can count a copied code as a
   *  use (spec 02 §8.2, the G37 rule the other three clients already follow): recording on every
   *  answer would stamp lastUsedAt on every TOTP item, once a second, for as long as the popup is
   *  open — which would not fix the staleness signal, it would delete it. A page cannot forge the
   *  flag: the handler refuses any sender with a tab before it is read. */
  | { type: "totp"; itemId: string; forCopy?: true }
  /** Popup ONLY (the SW refuses tab senders): add a one-time-code secret to a login item that
   *  has NONE (TOTP-add lane, design 2026-08-12). ADD-ONLY BY CONTRACT — the extension never
   *  replaces or removes an existing login.totp (that stays a web-vault edit); the SW enforces
   *  this regardless of what any surface renders. `totp` is the user's paste, raw: the SW runs
   *  the shared normalizeTotp + parse-accept gate itself (a surface's validation is a
   *  convenience, never the gate). */
  | { type: "setTotp"; itemId: string; totp: string }
  /** Content (each frame load): report host so the SW can badge the tab. */
  | { type: "pageInfo"; host: string }
  /** Surface → SW: a secret was just copied — arm the SW backstop clipboard-clear alarm (E1-4).
   *  The surface's own local timer covers the popup-open / in-page cases; this backstop survives
   *  the popup closing on focus loss (the dominant flow). Answers the effective policy seconds. */
  | { type: "scheduleClipboardClear" }
  /** Popup: is a newer extension version published to /downloads? Non-secret and vault-free —
   *  the SW answers whether locked or not (the check reads only the public downloads manifest). */
  | { type: "updateStatus" }
  /** Content (per frame, passive, S3): ALL of this frame's same-origin card forms, document
   *  order across [document, …shadow roots] (Tier 2 §2/§3). METADATA ONLY — kinds, never values,
   *  and [A2] NO page-controlled host (the SW binds frame identity to browser-set
   *  `sender.origin`; a `msg.host` would be a spoofable offer-manufacture input). `forms:[]` ⇒
   *  the frame's card forms went away and its record is cleared. [U14]: this REPLACED Tier 1's
   *  `fields: CardFieldKind[]` — a design-authorized breach of the additive rule; the SW
   *  discards any persisted pre-update `{fields}` record on read (fail-closed, rescan restores). */
  /** Content (passkey-relay.ts, only in a build with passkeys switched on): a page called navigator.credentials
   *  create or get with a publicKey request. The site is the browser-set `sender.origin`; `options` are the page's own
   *  words (passkeywire.ts), checked against that origin; `token` names the runtime port the relay opened for this
   *  request (passkeywire.ts REQUEST_PORT_PREFIX), on which the end comes. The answer is the worker's first word, from
   *  its memory alone: "taken" (andvari's prompt has it), a refusal, or "not mine" (the browser's own function). A build
   *  with the switch off answers "not mine" to every one. */
  | { type: "passkeyRequest"; kind: "create" | "get"; options?: unknown; token?: string }
  | {
      type: "cardFormInfo";
      forms: CardFieldKind[][];
      /** review M2: the index in [forms] of the form holding the field the person chose (a press on it, or a
       *  Tab onto it), or null. Only a payment provider's card document chooses: a fill's
       *  grant is built from that form's kinds and sent to the frame that chose. */
      anchor?: number | null;
      /** The person chose a field again since the last report (the worker stamps the time). */
      choseNow?: boolean;
      /** Top frame only: the payment providers' origins of the frames this page shows, by their src. The page's own
       *  word: it can refuse a fill (a provider frame that has not reported) and name the site to allow
       *  andvari on, never release a card. */
      providerOrigins?: string[];
      /** The origins of the documents this frame is nested in, nearest first, as the browser lists them for it
       *  (`location.ancestorOrigins`); null where the browser has no such list (Firefox). The choices of one fill share
       *  them (cardrelease.ts chosenCardFrames). */
      ancestors?: string[] | null;
      /** Firefox, which lists no ancestor origins: the frameId of this frame's parent, as the browser gives it to the
       *  content script (`runtime.getFrameId(window.parent)`); absent where it could not say. */
      parentFrameId?: number;
      /** A provider's card document only: the merchant account its own URL names, read as it loaded
       *  (cardproviders.ts providerAccountOf); absent where it names none. Two accounts are two payment forms. */
      account?: string;
      /** A provider's card document only: whether the frame counts (cardrelease.ts frameCounts): it has shown in the
       *  top-level viewport with a size, and has a size now; a collapsed one neither counts nor can be chosen. */
      shown?: boolean;
    }
  /** Content (C1 chip, design 2026-07-26 §C2): may THIS frame render the offer chip? EXACTLY this
   *  literal — **no `host`, no `kinds`, no `frameId` member** ([A2]/[S7]). A page-controlled member
   *  would be an offer-manufacture input; the gate reads only browser-reported sender fields (the
   *  frame's origin is a payment provider's card-entry origin, and that frame reported a card form).
   *  Answers two booleans, nothing else. [S3]: `fillable`
   *  carries NO vault condition — chip presence is a function only of facts the page already has,
   *  or a hit-test on the closed-shadow host would become a live vault-state monitor. [K13]: joins
   *  PASSIVE_MSGS — page script can fire *trusted* focus at frame rate, so this stream is not user
   *  activity and must never defer the idle autolock. */
  | { type: "cardChipOffer" }
  /** Content (C1 chip, §C4): the chip was clicked under a trusted gesture → the SW ATTEMPTS
   *  `chrome.action.openPopup()`. Mints nothing, selects nothing, enumerates nothing ([A5] — the
   *  card grant stays a popup-only mint); FORBIDDEN: `tabs.create`/`windows.create` of popup.html.
   *  `opened` is the honest resolution of that ONE call and claims nothing more ([K14]: on Firefox
   *  it is EXPECTED to reject, and the content script's toolbar toast is the primary path there).
   *  NON-passive: it rides a real isTrusted click, i.e. genuine user activity. */
  | { type: "openPopupForCards" }
  /** Content: the in-page dropdown's "Search all logins…" row was activated under a trusted,
   *  visibility-guarded gesture → the SW ATTEMPTS `chrome.action.openPopup()`, where the user
   *  searches and fills (cross-site fills are confirmed in extension-owned UI only — security
   *  review 2026-10). The chip's contract verbatim: no members, mints nothing, selects nothing,
   *  enumerates nothing, `opened` is the honest result of the one call (EXPECTED to reject on
   *  Firefox, where the content script's toolbar toast is the primary path). NON-passive. */
  | { type: "openPopupForSearch" }
  /** Popup ONLY (the SW refuses tab senders): may the Cards group show a Fill button for the
   *  active tab, and to which origin? `fillable` iff a payment provider's card document (by the
   *  origin the browser reports for the frame) with a card form is in the tab. */
  | { type: "cardFillOffers" }
  /** Popup ONLY: "Start over": every frame of the active tab lets its chosen card field go, so the
   *  person can tap the one payment form they mean. */
  | { type: "clearCardChoices" }
  /** Popup ONLY: user clicked Fill on a card row → the SW mints one one-shot CARD grant per frame the
   *  fill reaches (a store SEPARATE from login `grants`, [A5]): every provider frame where the person
   *  chose a card field, each bound to (tabId,itemId,frameId,origin) with the form holding its chosen
   *  field; and sends {type:"fillCard"} to each. [frames]: the frames and origins the popup showed
   *  (cardFillOffers): the fill goes to exactly those, or to none. */
  | { type: "fillCardFromPopup"; itemId: string; frames: { frameId: number; origin: string; kinds: CardFieldKind[]; ancestors?: readonly string[] | null }[] }
  /** Content (S3 redemption): a granted frame redeems ITS card grant. The SW verifies, all
   *  fail-closed-on-undefined ([A3]): a live card grant for (tabId, sender.frameId, itemId); the
   *  origin the browser reports for the frame now equals the grant's, a payment provider's
   *  card-entry origin (cardrelease.ts mayRedeem). Success consumes the grant and returns the
   *  declared fields ONCE; any failure consumes nothing. */
  | { type: "revealCardForFill"; itemId: string };

/**
 * Safari: the andvari app's ask refused a popup's show or copy (reveal, totp, revealCardField): it takes the master
 * password only, or the person did not confirm. Sent only for the popup; a page's fill never gets either.
 */
export type AppAskRefusalCode = "master_password_only" | "not_confirmed";

export type Res<T extends Req["type"]> = T extends "status"
  ? {
      unlocked: boolean;
      count: number;
      email: string | null;
      /** What the pinned card says beside a working server (§4.4); null when nothing. */
      cardNotice: CardNoticeWire | null;
      /** Why the last lock happened, for the F26 reason line above the unlock form (E1-7);
       *  null unless the most recent lock was an idle autolock, or the pinned card named the signed-in account as the
       *  instance's operator and it was signed out (§12.2 rule 7), or a quick unlock found that the session's end could not
       *  be confirmed (`not_confirmed`: standing until the next unlock, kept at rest). */
      lockNotice: { kind: "idle"; seconds: number } | { kind: "operator" } | { kind: "not_confirmed" } | null;
      /** An alarm this browser refused (twice) while the vault is open. `autolock`: its auto-lock timer (the
       *  vault still locks at its time, at the next way into the worker); `resync`: its periodic check for changes made
       *  elsewhere. Null when every alarm is set, or while locked. */
      timerNotice: "autolock" | "resync" | null;
      /** Quick-unlock Tier B sub-state (spec 01 §8.4). `armed` = locked-armed + redeemable (the popup
       *  shows the PIN field on the locked screen); `enrolled` + `offerDismissed` drive the unlocked
       *  Settings toggle + the one-time offer card; `attemptsRemaining` for the "N tries left" copy. */
      quickUnlock: { enrolled: boolean; armed: boolean; attemptsRemaining: number; offerDismissed: boolean; kind: "pin" | "biometric" | null };
      /** Safari: a page-side message asked for this popup to be opened moments ago. The popup then waits for a tap
       *  before it raises Face ID. Absent elsewhere. */
      pageSummoned?: boolean;
      /** 0.16.3: a TOTP-gated sign-in awaiting the code (SW-memory only, so a reopened popup — the
       *  common case, since copying a code from an authenticator app closes it — re-renders the code
       *  field). Outranks the armed-PIN view. Null when there's no live challenge (or the SW evicted). */
      totpPending: { email: string; expiresAt: number } | null;
      /** §12.2 rule 1: shared vaults whose key the extension will not open yet — no UVK wrap on the grant row, or no
       *  `accept` decision in the account state — so they wait for a full client; and a vault closed in this session
       *  and served again, which opens at the next unlock (errors.ts GRANTS_WAITING). */
      waitingGrants: number;
      /** Design §4.4: the server ended this unlocked session — readable, nothing sent or saved; the popup says so. */
      serverEnded: boolean;
      /** With serverEnded: no server ended it; a refresh whose answer never came had no try left (the popup says that end). */
      serverEndedUnconfirmed?: boolean;
      /** Root cause A §5.1 INV-HOME (A1b): rows the last snapshot sent under the wrong vault (not applied). */
      wrongVault: number;
      /** The per-item counter: each notice of what this session kept off (a version below the mark, or a deleted item
       *  served live again), one per vault and case, with how many items (each counted once); [setAside] where nothing
       *  was held for them (neither listed nor filled), counted apart; [vaultName] the name the popup shows the vault by
       *  (null where a shared vault has none it may show); [dismissed] while the person dismissed its line (until the
       *  lock, and while it counts no more items than then). No words: the popup says each in its own (itemreplay.ts). */
      itemReplay?: { vaultId: string; reason: string; count: number; setAside?: true; vaultName?: string | null; dismissed?: true }[];
      /** The record of item marks could not be read: nothing is compared this session, and the record is never written over. */
      itemMarksUnknown?: boolean;
      /** The vaults whose older meta record (a lower metaV) this session did not take. */
      metaKeptNewer?: string[];
      /** A15: while LOCKED, the email this browser last signed in with (non-secret; prefills the form). Kept by the
       *  worker in its trusted store — the popup no longer writes storage.local. Null while unlocked. */
      rememberedEmail: string | null;
      /** Design §4.4: the logins and cards this browser captured on pages and has not saved to
       *  the vault (each tab's pending save, and each tab's pending card save). The extension keeps no queue of changes:
       *  everything else it changes is sent at once, or refused. A sign-out deletes these, and so does a lock of an open
       *  vault (a page's password is not kept past a lock), so the popup says how many first. */
      unsavedCaptures: number;
      /** Design §4.4: how many such captures a lock or sign-out that nobody was asked about (the
       *  idle lock; the full sign-out after the server ended the session for good, or after the card named the account
       *  as the operator) deleted unsaved, since the popup last said so. Taken by a `takeLost` read while locked; 0
       *  otherwise. Only the number is kept: never a page's password. */
      capturesLost: number;
      /** Conflict copies this browser holds unsent (spec 03 §5): a save here clashed with a change made elsewhere over
       *  an item with files, and the other version's copy has not reached the server yet. Kept sealed in this browser
       *  and sent again on its own; never a save failure, and nothing was dropped. 0 or absent while locked. */
      conflictCopiesWaiting?: number;
      /** Conflict copies that landed without files the server no longer holds for this account, or
       *  without files that would not open, and held copies given up, not yet shown on the popup's result
       *  line. Shown once, then dismissed (dismissCopyNotices). A copy that left out files for both reasons is said with
       *  the joined form. */
      copyNotices?: CopyLeftOutNotice[];
      /** The conflict copies held unsent now, for the popup's result line (the waiting line, or its form for one held in memory
       *  only). Absent or empty while locked. */
      copiesWaiting?: CopyWaits[];
      /** A conflict copy is held in this worker's memory only (no personal vault key to seal it under, or the store
       *  write failed): a lock or a stopped worker loses it. */
      heldInMemoryOnly?: boolean;
    }
  : T extends "chooseServer"
    ? {
        ok: boolean;
        code?: ChooseServerCode;
        gate?: TrustGateCardWire;
        url?: string;
        /** With `look` only: choosing this server would switch to it at once, with no Trust Gate. */
        atOnce?: boolean;
        /** With `origin_mismatch` only: the origin the worker dialed, and the one the newest card of the chain it
         *  verified names. */
        mismatch?: { dialed: string; named: string };
        /** With `redirected` only, when the browser let the worker read it: the address the redirect points to. */
        redirectTo?: string;
      }
  : T extends "confirmServer"
    ? { ok: boolean; code?: ChooseServerCode; url?: string }
  : T extends "forgetServer"
    ? { ok: boolean }
  : T extends "forgetEarlierAccount"
    ? { ok: boolean; code?: "not_offered" | "open" | "failed" }
  : T extends "followServerChange"
    ? { ok: boolean; code?: ChooseServerCode | "none"; url?: string }
  : T extends "deferServerChange"
    ? { ok: boolean }
  : T extends "unlock"
    ? { ok: boolean; code?: UnlockCode; error?: string; notice?: UnlockNotice }
    : T extends "unlockTotp"
      ? { ok: boolean; code?: UnlockCode; error?: string; notice?: UnlockNotice }
      : T extends "cancelTotp"
        ? { ok: boolean } // ok:false only when the A14 sender gate refused (nothing was done)
        : T extends "lock"
          ? { ok: boolean }
      : T extends "signOut"
        ? { ok: boolean; notice?: "session_not_confirmed" } // the end of a session of that account could not be confirmed

        : T extends "unlockWithPin"
          ? { ok: boolean; code?: PinUnlockCode; attemptsRemaining?: number; notice?: QuickUnlockNotice }
          : T extends "enrollQuickUnlock"
            ? { ok: boolean; code?: EnrollCode; reason?: PinWeakReason }
            : T extends "unlockWithBio"
              ? { ok: boolean; code?: BioUnlockCode; notice?: QuickUnlockNotice }
              : T extends "enrollQuickUnlockBio"
                ? { ok: boolean; code?: EnrollBioCode }
            : T extends "disableQuickUnlock"
              ? { ok: boolean }
              : T extends "dismissQuickUnlockOffer"
                ? { ok: boolean }
              : T extends "dismissCopyNotices"
                ? { ok: boolean }
                : T extends "dismissItemReplay"
                  ? { ok: boolean }
                  : T extends "ping"
        ? { ok: boolean; serverTime?: number; error?: string; code?: "confirm_server" }
        : T extends "matches"
          ? { locked: boolean; matches: MatchItem[] }
          : T extends "passwordReuse"
            ? { ok: boolean }
          : T extends "reuseNotice"
            ? { count: number } | null
          : T extends "allItems"
            ? { locked: boolean; items: MatchItem[] }
            : T extends "reveal"
              ? /** Cut M (v2 #14): failures carry a seam code (additive) so fill surfaces can
                 *  render canon copy — `error` stays debug-only detail, never rendered.
                 *  Safari: a popup's show the andvari app's ask refused carries "master_password_only" or
                 *  "not_confirmed"; a page's fill never gets either. */
                { ok: boolean; secret?: RevealedSecret; code?: "locked" | "not_allowed" | AppAskRefusalCode; error?: string }
              : T extends "fillFromPopup"
                ? /** Cut M (v2 #14): `ok` is the FILL outcome, not delivery — true only when the
                   *  content script reports it actually wrote into a field. `outcome` is the full
                   *  verdict; `code` is set on every failure (additive fields, same shape).
                   *  Safari: a confirmed fill into a page outside the login's sites that the andvari app refused
                   *  because its ask takes the master password only carries "master_password_only". */
                  { /** The login is saved for another site than this page's; nothing was filled. Ask, then send its `confirm` as confirmedOtherSite. */ needsConfirm?: OtherSiteQuestion; ok: boolean; outcome?: FillOutcome; code?: FillFailCode | "master_password_only"; error?: string }
                : T extends "capturedCredential"
                  ? { ok: boolean; pending?: PendingSave }
                  : T extends "captureCard"
                    ? /** G2: `pending` is the MASKED offer (no PAN); absent when the capture was
                       *  discarded (cross-origin frame, non-Luhn, dedupe, locked). */
                      { ok: boolean; pending?: PendingCardSave }
                  : T extends "resolvePendingCardSave"
                    ? { ok: boolean; code?: SaveErrorCode; error?: string; /** `rejected`: the server's own reason for the refusal (its wire code), carried to the sentence. */ reason?: string; /** A refusal for space: whose space it is, by the vault ("yours": the personal vault or one this account owns). */ storageFull?: "yours" | "theirs"; /** Saved, and the other version's conflict copy landed without some files or waits unsent: the toast says so in place of its success words, with no name. */ copyToast?: CopyToast }
                  : T extends "pendingSave"
                    ? { pending: PendingSave | null }
                    : T extends "resolvePendingSave"
                      ? {
                          ok: boolean;
                          code?: SaveErrorCode;
                          error?: string;
                          /** `rejected`: the server's own reason for the refusal (its wire code), carried to the sentence. */
                          reason?: string;
                          /** A refusal for space: whose space it is, by the vault ("yours": the personal vault or one this account owns). */
                          storageFull?: "yours" | "theirs";
                          /** Safari: handed to the andvari app, which saves it at its next unlock. */
                          viaApp?: boolean;
                          /** Saved, in the account open when Save was chosen; another account is open now. */
                          otherAccount?: true;
                          /** A new login saved: the shown name of the vault it landed in (savevault.ts), where it reads. */
                          savedIn?: string;
                          /** A new login saved: whether the vault it landed in is a shared one, from its id, never its name. */
                          savedShared?: boolean;
                          /** A new login saved where an earlier try whose answer was lost went to another vault: that vault's
                           *  kind and, for a shared one, its shown name where it reads. */
                          alsoMaybeIn?: { shared: boolean; name?: string };
                          /** Not saved: the login's vault is refused by the write gate now; the banner it becomes. */
                          pending?: PendingSave;
                          /** Saved, and the other version's conflict copy landed without files the server no longer holds
                           *  for this account, or waits unsent: the toast says so in place of its success words,
                           *  with no name. */
                          copyToast?: CopyToast;
                        }
                      : T extends "linkUri"
                        ? { ok: boolean; error?: string }
                        : T extends "generate"
                          ? { password: string }
                          : T extends "totp"
                            ? /** On success `code` is the one-time code. On a failure it is absent; or "ask_needed"
                               *  when the chips' ticker (no forCopy) found no grace open, so a press must ask; or, in
                               *  Safari, why the andvari app's ask refused the popup's copy. */
                              { ok: true; code: string; secondsLeft: number } | { ok: false; code?: AppAskRefusalCode | "ask_needed" }
                            : T extends "setTotp"
                              ? { ok: boolean; code?: TotpAddCode; error?: string; /** The copy landed without some files, by the copy's id: the popup dismisses its notice once it said this. */ copyLeftOut?: CopyLeftOutNotice; /** The copy waits unsent. */ copyWaits?: CopyWaits }
                            : T extends "pageInfo"
                              ? { matchCount: number; locked: boolean }
                              : T extends "cardItems"
                                ? { locked: boolean; items: CardItem[] }
                                : T extends "saveVaults"
                                  ? {
                                      locked: boolean;
                                      /** False where this build saves through the andvari app (Safari): no switch, no default. */
                                      offered: boolean;
                                      rows: SaveVaultRow[];
                                      /** The vault a new login is saved in now (the switch), and the default. */
                                      chosen: string | null;
                                      defaultId: string | null;
                                      /** The switch's vault, else the default, where the write gate refuses it, by its shown name. */
                                      refused: { vaultId: string; name: string | null } | null;
                                      /** Every other shared vault this session lists, the ones with no row here: never drawn, only
                                       *  compared against, so a row whose name reads like one of theirs is told apart (savevault.ts rowLines). */
                                      listed?: ListedVault[];
                                    }
                                  : T extends "setSaveVault"
                                    ? { ok: boolean }
                                : T extends "revealCardField"
                                  ? { ok: boolean; value?: string; code?: AppAskRefusalCode; error?: string }
                                  : T extends "updateStatus"
                                    ? {
                                        current: string;
                                        /** non-null ONLY when a strictly-newer build is published (SW-validated) */
                                        latest: string | null;
                                        chromeUrl: string | null;
                                        firefoxUrl: string | null;
                                        /** M-D4b / UQUIET-read: the fail-closed-QUIET update-channel reason
                                         *  (unverified/stale/…), or null. Rendered as ONE muted popup line, never a
                                         *  banner/nag. Mutually exclusive with `latest` (an offer supersedes it). */
                                        quietReason?: string | null;
                                      }
                                    : T extends "scheduleClipboardClear"
                                      ? { ok: boolean; clearSeconds: number }
                                      : T extends "passkeyRequest"
                                        ? { outcome: "notMine" } | { outcome: "taken" } | { outcome: "refused"; name: "NotAllowedError" }
                                      : T extends "cardFormInfo"
                                        ? { ok: boolean }
                                        : T extends "clearCardChoices"
                                          ? { ok: boolean }
                                        : T extends "cardFillOffers"
                                          ? {
                                              /** A payment provider's card box is in the active tab: the rows offer Fill. */
                                              fillable: boolean;
                                              /** The provider origin a Fill goes to (where the person chose, else the first). */
                                              origin: string | null;
                                              /** The provider frames a Fill reaches, each with the card details it would fill
                                               *  there (the popup names them), sent back with the Fill so it reaches exactly
                                               *  those. */
                                              frames: { frameId: number; origin: string; kinds: CardFieldKind[]; ancestors?: readonly string[] | null }[];
                                              /** This browser does not say which site a frame comes from: no card in a frame. */
                                              noFrameOrigin?: boolean;
                                              /** This build has no in-page card fill (cardfillflag.ts): the popup says to fill
                                               *  cards from the andvari app. */
                                              fillOff?: boolean;
                                              /** The person tapped card fields in two different payment forms: no Fill; the
                                               *  popup says so and offers Start over. */
                                              mixed?: boolean;
                                              /** Two provider card frames ask for the same card detail: no Fill, and the popup
                                               *  says why. */
                                              doubled?: boolean;
                                              /** The page takes the card in its own fields only: no Fill; the popup says
                                               *  andvari fills a card only into a payment provider's box, and copies. */
                                              pageFormOnly: boolean;
                                              /** A payment provider's frame the page shows (by its src: a hint) from a site
                                               *  andvari has not run on: its origin, which the popup names to allow. */
                                              allowOrigin?: string;
                                              /** Safari: andvari is not running on this page at all, and no site is known
                                               *  to name: the popup says to allow andvari on Every Website. */
                                              allowEverywhere?: boolean;
                                            }
                                          : T extends "fillCardFromPopup"
                                            ? { ok: boolean; outcome?: CardFillOutcome; code?: CardFillFailCode; allowOrigin?: string; error?: string }
                                            : T extends "revealCardForFill"
                                              ? { ok: boolean; fields?: CardFillFields; error?: string }
                                              : T extends "purgeServerData"
                                                ? { ok: boolean }
                                              : T extends "serverInfo"
                                                ? { url: string; trustedStore: boolean; block: ServerBlockWire | null; /** the pinned card's name (§4.4: the password label names it beside the origin); null when none */ name?: string | null }
                                              : T extends "appServer" | "appServerAnswer"
                                                ? { app: "set" | "none" | "unavailable" }
                                              : T extends "serverDiag"
                                                ? ServerDiag | null
                                              : T extends "askState"
                                                ? {
                                                    ask: { use: "show" | "copy" | "fill" | "setting-off"; itemId: string | null; wrongTries: number; waitUntil: number | null } | null;
                                                    askAgainOn: boolean;
                                                    notice?: "ask-locked-after-wrong-answers" | null;
                                                    version?: number;
                                                    masterPasswordOnly?: boolean;
                                                  }
                                              : T extends "requestSecret"
                                                ? { value: string | null }
                                              : T extends "answerAsk"
                                                ? { answer: "ok" | "wrong" | "wait" }
                                              : T extends "cancelAsk" | "setAskAgain"
                                                ? { ok: boolean }
                                              : T extends "appUnlock"
                                                ? { ok: boolean; state: "open" | "openApp" | "cancelled" | "unavailable"; message?: string }
                                                : /** C1 §C2 [S7]: the branch matches ONLY these two booleans — no `string` type is
                                                   *  admitted here, so an "origin"/"name"/"subtitle" field can never be added to the
                                                   *  chip's answer without editing this contract line first. */
                                                  T extends "cardChipOffer"
                                                  ? { fillable: boolean; locked: boolean }
                                                  : /** C1 §C4: the honest resolution of the ONE openPopup attempt — nothing else. */
                                                    T extends "openPopupForCards"
                                                    ? { opened: boolean }
                                                    : /** Unlock-prompt (2026-08-12): the same one-call honesty as the card twin. */
                                                      T extends "openPopupForSave"
                                                      ? { opened: boolean }
                                                      : /** Security review 2026-10: the search-all hand-off, same one-call honesty. */
                                                        T extends "openPopupForSearch"
                                                        ? { opened: boolean }
                                                        : never;

/** SW → content (chrome.tabs.sendMessage): fill this item now (popup-granted). The
 *  content script performs its normal `reveal` round-trip with its own host — the SW
 *  honors it via the one-shot grant, keeping a single secret-egress path. Cut M (v2 #14):
 *  the receiver answers a FillOutcome via sendResponse, which the SW relays to the popup. */
export type TabMsg =
  | { type: "fillItem"; itemId: string }
  /** SW → content: (re-)offer the tab's pending save banner (e.g. after navigation). */
  | { type: "offerPendingSave"; pending: PendingSave }
  /** SW → content frame 0 (unlock-prompt, 2026-08-12): the approved pending save the user
   *  clicked Save on while locked just LANDED on unlock — show the confirmation toast. Sent
   *  ONLY when a write actually happened (a 2a-suppress commits silently: toasting "saved"
   *  over nothing-written would be a lie). Carries where it landed, as the banner's answer does (saveoffer.ts
   *  SavedWhere): the sentence lives content-side (errors-canon rule: the SW never ships user-facing text). */
  | { type: "pendingSaveCommitted"; /** It landed in the account open at the unlock; another is open now. */ otherAccount?: true; savedIn?: string; savedShared?: boolean; alsoMaybeIn?: { shared: boolean; name?: string }; copyToast?: CopyToast }
  /** SW → content (S3): fill this card into the granted frame's card form. Sent to ONE frameId
   *  only; the frame redeems via `revealCardForFill` (the value round-trip), never receiving the
   *  card values on this message. Tier 2 [U12]: `sig` is the grant's kind-signature
   *  (`kinds.join(",")` of the form holding the field the person chose in this frame), which must
   *  still be that form's CURRENT signature; no match → `no_form`, NEVER an index fallback. */
  | { type: "fillCard"; itemId: string; sig: string }
  /** SW → content: a newer choice in another frame covers a kind of this frame's chosen form, so this
   *  frame lets its choice go. */
  | { type: "dropCardChoice" }
  /** SW → content (S3 §7, broadcast to ALL frames — [T5] popup fast-path — or sent to the ONE
   *  frame whose record the chip gate found missing, [S4b]): drop the sig sentinel
   *  and caches, then re-report the frame's card form NOW. [T4]: the receiver resets lastCardSig
   *  FIRST — bfcache restores JS state on a back-navigation, so without the reset the rescan's
   *  own report is swallowed by its own sig guard and the offer is lost for the document's life.
   *  Answers `{ok:true}` (delivery signal only — the report rides its own cardFormInfo). */
  | { type: "rescanCardForms" };

/** Typed sendMessage helper both UIs use. */
export function send<T extends Req["type"]>(req: Extract<Req, { type: T }>): Promise<Res<T>> {
  return chrome.runtime.sendMessage(req) as Promise<Res<T>>;
}

/** The Safari popup's Details (no secret): where worker start is, the block, the store, and the last app-server ask. */
export type ServerDiag = {
  /** The step worker start is at: "storage-access", "migration", "server-state", "legacy-namespace" or "ready". */
  stage: string;
  /** The migration's outcome kind, once known. */
  migration: string | null;
  block: ServerBlockWire["kind"] | null;
  store: boolean;
  url: string;
  /** The last ask of the app: how the native call ended, its error text, what it said, and what adopting it came to. */
  native: "not_asked" | "waiting_for_start" | "asking" | "resolved" | "rejected" | "timeout";
  nativeError: string | null;
  app: "set" | "none" | "unavailable" | null;
  adopt: string | null;
  /** Safari: the native handler's account of its own process at the last unlock and the last secret (pid, age, whether
   *  it still held the vault and knew the ticket); null before either. */
  vaultOpen: string | null;
  vaultSecret: string | null;
  /** Safari: where pages' origins came from — the browser's `origin`, the frame's own URL, or none (L8). */
  pageOrigin: string | null;
  /** Whether the browser set `sender.origin` for the last payment provider frame that reported:
   *  the device tells whether Safari names a frame's site. */
  providerFrame: string | null;
};
