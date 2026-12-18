import { ApiError, OperatorRefusedError, TrafficStoppedError } from "../api/client";
import type { NewDevice, RecoveryCommitRequestV2, RecoverySelfSetupRequestV2, RecoveryVerifyResponseV2, SessionResponseV2 } from "../api/wire";
import { adIdkey, adUvk } from "../crypto/ad";
import { ctEquals, fromB64, toB64 } from "../crypto/bytes";
import { openKey, seal } from "../crypto/envelope";
import { allZero } from "../crypto/keyfloor";
import { assertServerKdfParams, authSignKeypair, type KdfParams, masterKey, wrapKey as deriveWrapKey } from "../crypto/keys";
import { checkedSignPubB64, generate as generateMemberRecovery, openUvk, recoverySignKeypair } from "../crypto/member-recovery";
import { selfCheck } from "../crypto/authproof";
import { boxKeypairFromSeed, randomBytes } from "../crypto/provider";
import { emailNorm, fromB64Exact, isB64_32 } from "../crypto/trust/grammar";
import { type Kit, parseKitQr, parseTypedSecret } from "../crypto/trust/recoverykit";
import { accountIdOfSeed, type OpenedAccount, SELF_IDENTITY_MISMATCH } from "./accountopen";
import { outcomeOfThrow, type UnknownWhy, unknownWhy } from "./afterstore";
import { openAccountUnlessOperator, operatorCheckAt } from "./operatorcheck";
import { decide, gatePinsOf, type GateDecision } from "./passwordgate";
import { type PinStore, type WebPin } from "./pinstore";
import { loadSelfIdentityPub } from "./selfidentity";
import { sameWrap, type SessionKeys, SessionWrap } from "./sessionwrap";
import { BAD_RESPONSE, type Prover, type SessionInstalled, UnreadableAnswerError } from "../api/wireclient";

/**
 * The recovery kit on the web (design §10, spec 03 §12): the in-session password proof every re-authenticated
 * route takes, rotating the kit (reveal and confirm), and recovering this browser's own account with a kit typed
 * or pasted on "Forgot your master password?" (§13). Every value derived from the password or the kit is sent only
 * after the password rule is asked AT THAT MOMENT (§4.4). No result or error carries a secret.
 */

export interface SessionRef {
  readonly origin: string;
  /** `emailNorm` of the account this browser holds a session for. */
  readonly account: string;
}

/** Asks the rule for a re-authenticated call at [origin] for the session's own account. */
export function reauthDecision(pins: PinStore, session: SessionRef): GateDecision {
  return decide({ purpose: "reauth", origin: session.origin, account: session.account, pins: gatePinsOf(session.origin, pins.state(session.origin)), session });
}

/** Thrown when the rule did not say proceed; carries no secret. */
export class PasswordRuleRefused extends Error {
  constructor(readonly decision: Exclude<GateDecision, "proceed">) {
    super(decision === "trust_gate" ? "this server must be confirmed first" : "this server is blocked on this browser");
    this.name = "PasswordRuleRefused";
  }
}

/** Thrown when the password does not open the session's wrap: found out here, and nothing was sent. */
export class WrapNotOpenedError extends Error {
  constructor() {
    super("the password does not open this session's wrap");
    this.name = "WrapNotOpenedError";
  }
}

/**
 * The proof key for [password]: proven on this device against [wrap], the wrap THIS session opened or sealed (spec 01
 * §7), under its own salt and cost, before anything is sent; the 64-byte sign secret, the session's userId and
 * [session]'s origin. The rule is asked first; the master key is wiped before this returns, and the caller zeroes the
 * secret. Used at the kit capture right after an unlock, sign-up or kit recovery, with the password that opened the
 * session.
 */
export async function captureProver(pins: PinStore, session: SessionRef, password: string, opened: Pick<OpenedAccount, "userId" | "uvk">, wrap: SessionKeys): Promise<Prover> {
  const d = reauthDecision(pins, session);
  if (d !== "proceed") throw new PasswordRuleRefused(d);
  const p = await new SessionWrap(wrap).prove(password, opened.userId, opened.uvk);
  switch (p.kind) {
    case "proven":
      return { signSecret: p.signSecret, userId: opened.userId, origin: session.origin };
    case "weakened":
      throw p.error;
    case "wrong_password":
    case "no_wrap":
      throw new WrapNotOpenedError();
  }
}

export interface KitWire {
  /** [sending] is called only as the request itself goes out, never when its challenge or signing stopped it. */
  recoverySelfSetup(req: RecoverySelfSetupRequestV2, p: Prover, sending?: () => void): Promise<string>;
  recoverySelfConfirm(pieceId: string | null): Promise<void>;
}

/** A kit to show and confirm; the caller wipes [secret] once it is confirmed or abandoned. */
export interface FreshKit {
  readonly secret: Uint8Array;
  readonly pieceId: string | null;
  /**
   * Set on the Settings road only ({@link rotateKit} with `"settings"`), for a kit the server may hold whose check cannot
   * be told to it: `id_unread`, the server answered with success and its piece id did not read here (this is now the
   * account's only kit); `lost`, the request left and no clear answer came (the server may hold this kit or still the old
   * one). Such a kit is shown, checked on this device only, and never held across a lock.
   */
  readonly checkHere?: "id_unread" | "lost";
}

/**
 * Rotate the kit (spec 03 §12, `PUT /recovery/self-setup`): a fresh secret over this session's UVK. The old kit
 * stops working when the server stores the new piece. The password rule is asked inside [captureProver]. The new
 * kit's sign key is self-checked first (spec 01 §2): a failure sends nothing ([KitSelfCheckError]). [p]'s secret is
 * zeroed on every path.
 *
 * On the Settings road ([road] `"settings"`) a kit the server may hold is never wiped: a success whose piece id does not
 * read, and any answer after the request left that is not a clear refusal (none came, a 5xx, an answer that does not
 * read), hand the kit on with {@link FreshKit.checkHere}. A clear refusal wipes it and is thrown as before; a request of
 * which nothing left this browser wipes it and throws {@link KitNotSentError}. Without [road] (the sign-up and sign-in
 * journey) every throw wipes the kit, and the id is handed on as it came.
 */
export async function rotateKit(wire: KitWire, opened: Pick<OpenedAccount, "userId" | "uvk">, p: Prover, road?: "settings"): Promise<FreshKit> {
  try {
    const piece = await generateMemberRecovery(opened.userId, opened.uvk);
    // Set as the request itself goes out: from then on the server may hold the new kit.
    const out = { sent: false };
    try {
      const recoverySignPub = await checkedSignPubB64(piece.recoverySecret);
      if (recoverySignPub === null) throw new KitSelfCheckError();
      const pieceId = await wire.recoverySelfSetup({ memberRecovery: { recoveryWrappedUvk: piece.recoveryWrappedUvk, recoverySignPub } }, p, () => {
        out.sent = true;
      });
      // The server took the kit; an id that does not read is never used.
      if (road === "settings" && !isB64_32(pieceId)) return { secret: piece.recoverySecret, pieceId: null, checkHere: "id_unread" };
      return { secret: piece.recoverySecret, pieceId };
    } catch (e) {
      if (road !== "settings") {
        piece.recoverySecret.fill(0);
        throw e;
      }
      const outcome = out.sent ? outcomeOfThrow(e, opened.userId) : "not_sent";
      if (outcome === "unknown" || outcome === "stored") return { secret: piece.recoverySecret, pieceId: null, checkHere: "lost" };
      piece.recoverySecret.fill(0);
      if (outcome === "not_sent") throw new KitNotSentError(e);
      throw e;
    }
  } finally {
    p.signSecret.fill(0);
  }
}

/** Nothing of the request for a new kit left this browser ([error] stopped it): the old kit still works; carries no secret. */
export class KitNotSentError extends Error {
  constructor(readonly error: unknown) {
    super("nothing of the request for a new kit was sent");
    this.name = "KitNotSentError";
  }
}

/** The new kit's sign key failed its local self-check (spec 01 §2): nothing was sent; carries no secret. */
export class KitSelfCheckError extends Error {
  constructor() {
    super("the new kit's sign key failed its self-check");
    this.name = "KitSelfCheckError";
  }
}

export type ConfirmOutcome = { readonly kind: "confirmed" } | { readonly kind: "stale" } | { readonly kind: "failed"; readonly error: unknown };

/** The kit was typed back: tell the server, so it stops asking. `409 recovery_piece_stale`: another kit replaced it. */
export async function confirmKit(wire: KitWire, pieceId: string | null): Promise<ConfirmOutcome> {
  try {
    await wire.recoverySelfConfirm(pieceId);
    return { kind: "confirmed" };
  } catch (e) {
    if (e instanceof ApiError && e.code === "recovery_piece_stale") return { kind: "stale" };
    return { kind: "failed", error: e };
  }
}

// ---- Recovery with the kit (design §10, §13) ------------------------------------------------------------

/**
 * What the person typed or pasted on "Forgot your master password?": the kit QR text (it names the origin, card 0
 * and the email) or the typed secret (with the email typed beside it). Nothing else is accepted.
 */
export type KitInput = { readonly kind: "qr"; readonly kit: Kit } | { readonly kind: "typed"; readonly email: string; readonly secret: Uint8Array };

export function parseKitInput(text: string, typedEmail: string): KitInput | { readonly kind: "bad_kit" } | { readonly kind: "invalid_email" } {
  const t = text.trim();
  // Spec 01 rule 4: a kit whose secret is zeros is a bad kit, refused where it is read; nothing is derived from it.
  if (t.startsWith("andvari-kit:")) {
    const k = parseKitQr(t);
    if (k.ok && allZero(k.value.secret)) return { kind: "bad_kit" };
    return k.ok ? { kind: "qr", kit: k.value } : { kind: "bad_kit" };
  }
  const s = parseTypedSecret(text);
  if (!s.ok || allZero(s.value)) return { kind: "bad_kit" };
  const email = emailNorm(typedEmail);
  if (email === null) {
    s.value.fill(0);
    return { kind: "invalid_email" };
  }
  return { kind: "typed", email, secret: s.value };
}

export interface KitRecoveryWire {
  newDevice(name: string): NewDevice;
  /** Row 32 on the kit's proof; [kitSignSecret] is zeroed on every path. */
  recoverySelfVerify(email: string, kitSignSecret: Uint8Array, origin: string): Promise<RecoveryVerifyResponseV2>;
  /**
   * Row 33 on the old kit's proof over the ticket; [kitSignSecret] is zeroed on every path. [account]: the account the
   * kit's check answered for, which the commit speaks as (the transport refuses it unsent for the operator account).
   */
  recoverySelfCommit(email: string, req: RecoveryCommitRequestV2, kitSignSecret: Uint8Array, origin: string, installed?: SessionInstalled, account?: string): Promise<SessionResponseV2>;
}

/** How long the server keeps a kit's ticket (spec 03 §12): the held kit key is zeroed when it ends. */
export const KIT_TICKET_MS = 5 * 60_000;

/** The verified first phase: the kit opened the account's UVK, and the served identity agrees with its seed. */
export interface KitVerified {
  readonly email: string;
  readonly userId: string;
  readonly ticket: string;
  /** Owned by the holder; wiped by [abandonKit] or consumed by [commitKitRecovery]. */
  readonly uvk: Uint8Array;
  /**
   * The checked kit's 64-byte sign secret (never the kit's own secret), held only to prove the commit: zeroed by the
   * commit on every outcome, by [abandonKit], and when the ticket ends.
   */
  readonly kitSignSecret: Uint8Array;
  /** Stops the ticket's timer; called by the commit and by [abandonKit]. */
  readonly endTicket: () => void;
  /**
   * When the ticket ends by the wall clock (Date.now() at the check plus [KIT_TICKET_MS]): the commit refuses from then on,
   * even when the timer was held back (a sleeping machine, a throttled tab) and has not zeroed the held key yet.
   */
  readonly ticketUntil: number;
  readonly identityPub: Uint8Array;
  readonly pin: WebPin;
  /** The account ID of the seed the kit opened (F3's short form), handed on with a new kit that cannot be checked. */
  readonly accountId: string;
}

/**
 * The commit's refusal made here when the kit's ticket ended before the commit (a `401 invalid_ticket`, as the server
 * would answer): nothing was sent. Told apart by its type from the server's own `invalid_ticket`, a plain ApiError.
 */
export class KitTicketEndedError extends ApiError {
  constructor() {
    super(401, "invalid_ticket", "the kit's ticket ended");
    this.name = "KitTicketEndedError";
  }
}

export function abandonKit(v: KitVerified): void {
  v.endTicket();
  v.kitSignSecret.fill(0);
  v.uvk.fill(0);
}

export type KitVerifyResult =
  | { readonly kind: "verified"; readonly verified: KitVerified }
  /** The kit names another server or another card 0 than the one this browser pinned: nothing was sent. */
  | { readonly kind: "wrong_server"; readonly kitOrigin: string | null }
  | { readonly kind: "pin"; readonly reason: string }
  | { readonly kind: "password_rule"; readonly decision: Exclude<GateDecision, "proceed"> }
  /** The uniform refusal: no such account, or the kit is not this account's current kit. */
  | { readonly kind: "invalid_credentials" }
  /**
   * The kit is the operator account's (the pinned card names that account, or the check's answer carries a role that
   * is not "member"): the web never holds an operator
   * session and never takes the operator's master password (§9.1, §13). Nothing was committed: the kit still works.
   */
  | { readonly kind: "operator" }
  /** [servedUserId]: with `self_identity_mismatch`, the account the server answered for (onboardflow SignInResult's). */
  | { readonly kind: "identity_fault"; readonly reason: string; readonly servedUserId?: string }
  | { readonly kind: "refused"; readonly error: ApiError }
  | { readonly kind: "failed"; readonly error: unknown };

/**
 * Phase one (spec 03 §12): the kit's server must be the one this browser pinned (the kit root never replaces a
 * pin, §4.4); the rule is asked; then `/recovery/self/verify` is sent on the kit's proof. The served wrapped UVK
 * must open under the kit's secret, and the served identity key must be the one the seed inside derives, and
 * this browser's own earlier record of it. An answer for the account the pinned card names as the operator, or one
 * that carries a role other than "member", stops here, before the kit opens anything and before a new password is
 * asked for. [secret] is wiped before this returns.
 */
export async function verifyKit(params: {
  wire: KitRecoveryWire;
  pins: PinStore;
  origin: string;
  input: KitInput;
  knownIdentityPub: (userId: string, email: string) => Uint8Array | null;
}): Promise<KitVerifyResult> {
  const { input, pins, origin } = params;
  const secret = input.kind === "qr" ? input.kit.secret : input.secret;
  // The one check of the operator account (vault/operatorcheck.ts), read after the check's answer, inside each open, and
  // after the account ID's derivation, before the account is weighed and handed on.
  const operator = operatorCheckAt(pins, origin);
  // The kit's sign secret, kept for the commit only once the check is verified; zeroed here on every other way out.
  let held: Uint8Array | null = null;
  try {
    const email = input.kind === "qr" ? input.kit.emailNorm : input.email;
    const pin = pins.pinFor(origin);
    if (pin === null) return { kind: "pin", reason: pins.state(origin).kind };
    if (input.kind === "qr" && (input.kit.origin !== origin || input.kit.card0Hash !== pin.card0Hash)) {
      return { kind: "wrong_server", kitOrigin: input.kit.origin };
    }
    const d = decide({ purpose: "kit_recovery", origin, account: email, pins: gatePinsOf(origin, pins.state(origin)), session: null });
    if (d !== "proceed") return { kind: "password_rule", decision: d };
    let served: RecoveryVerifyResponseV2;
    try {
      const pair = await recoverySignKeypair(secret);
      held = pair.privateKey;
      // The wire zeroes what it signs with: it is handed a copy, and the held secret stays for the commit.
      served = await params.wire.recoverySelfVerify(email, held.slice(), origin);
    } catch (e) {
      // The transport refused the check unsent: this browser binds the typed address to the operator account.
      if (e instanceof OperatorRefusedError) return { kind: "operator" };
      if (e instanceof ApiError && e.code === "invalid_credentials") return { kind: "invalid_credentials" };
      return e instanceof ApiError ? { kind: "refused", error: e } : { kind: "failed", error: e };
    }
    // The operator account never recovers on the web: its new master password would be typed into code the server
    // serves. The card this browser stores names that account (read now: one stored while the check was on its way, in
    // this tab or another, counts), so this is decided before anything of it is opened and before the commit.
    if (operator(served.userId)) return { kind: "operator" };
    // A role the answer carries that is not "member" is refused here too, before the kit opens anything; an absent role
    // is not taken as member: the checks below and the commit's own role still run.
    if (served.role !== undefined && served.role !== "member") return { kind: "operator" };
    const answered = served.userId;
    const refuseOperator = () => {
      if (operator(answered)) throw new OperatorRefusedError();
    };
    let uvk: Uint8Array;
    try {
      // Read again inside the open, after the kit's key is derived and immediately before the UVK's open.
      uvk = await openUvk(secret, served.recoveryWrappedUvk, served.userId, refuseOperator);
    } catch (e) {
      if (e instanceof OperatorRefusedError) return { kind: "operator" };
      return { kind: "identity_fault", reason: "uvk_unopenable" };
    }
    // And immediately before the identity seed's open.
    if (operator(served.userId)) {
      uvk.fill(0);
      return { kind: "operator" };
    }
    let seed: Uint8Array;
    try {
      seed = openKey(uvk, fromB64(served.encryptedIdentitySeed), adIdkey(served.userId), "the identity seed");
    } catch {
      uvk.fill(0);
      return { kind: "identity_fault", reason: "seed_unopenable" };
    }
    const pair = boxKeypairFromSeed(seed);
    let seedAccountId: string;
    try {
      seedAccountId = await accountIdOfSeed(seed);
    } catch (e) {
      seed.fill(0);
      uvk.fill(0);
      pair.privateKey.fill(0);
      throw e;
    }
    seed.fill(0);
    pair.privateKey.fill(0);
    // A card stored while the account ID was derived (in this tab or another): nothing more of that account is weighed or
    // handed on, and no new master password is asked for it.
    if (operator(served.userId)) {
      uvk.fill(0);
      return { kind: "operator" };
    }
    const servedPub = fromB64Exact(served.identityPub, 32);
    if (servedPub === null || !ctEquals(servedPub, pair.publicKey)) {
      uvk.fill(0);
      return { kind: "identity_fault", reason: "identity_pub_mismatch" };
    }
    // This browser's own record of the account under the address (a lookup that throws: the address is bound to another
    // account, or its records disagree): a reason of its own, so that the screen can tell it from the server's key.
    let known: Uint8Array | null;
    try {
      known = params.knownIdentityPub(served.userId, email);
    } catch {
      uvk.fill(0);
      // Where this browser keeps the served account's own key record and the seed's key is not it, it is the same account
      // under another key, whatever the address names: the fault without the account met, so nothing is offered.
      const own = loadSelfIdentityPub(served.userId);
      if (own !== null && !ctEquals(own, pair.publicKey)) return { kind: "identity_fault", reason: SELF_IDENTITY_MISMATCH };
      return { kind: "identity_fault", reason: SELF_IDENTITY_MISMATCH, servedUserId: served.userId };
    }
    if (known !== null && !ctEquals(known, pair.publicKey)) {
      uvk.fill(0);
      return { kind: "identity_fault", reason: SELF_IDENTITY_MISMATCH, servedUserId: served.userId };
    }
    const kitSignSecret = held!;
    held = null;
    const ticketUntil = Date.now() + KIT_TICKET_MS;
    const timer = setTimeout(() => kitSignSecret.fill(0), KIT_TICKET_MS);
    const endTicket = () => clearTimeout(timer);
    return { kind: "verified", verified: { email, userId: served.userId, ticket: served.recoveryTicket, uvk, kitSignSecret, endTicket, ticketUntil, identityPub: pair.publicKey, pin, accountId: seedAccountId } };
  } finally {
    secret.fill(0);
    held?.fill(0);
  }
}

export type KitCommitResult =
  | {
      readonly kind: "recovered";
      readonly session: SessionResponseV2;
      readonly opened: OpenedAccount;
      /** The replacement kit, to show and confirm before the vault opens (§10: the commit replaces the kit). */
      readonly kit: FreshKit;
      /** The wrap this browser sealed under the new password and sent (spec 01 §7: the session proves against it). */
      readonly wrap: SessionKeys;
    }
  | { readonly kind: "password_rule"; readonly decision: Exclude<GateDecision, "proceed"> }
  /**
   * The answered session is the operator's although the pinned card named another account (the card this browser
   * holds is behind a handover). The web keeps no operator session (§9.1): the caller ends it at once. The commit
   * already replaced the kit, which was never shown, so the person makes a new one on a native device. The same when the
   * card this browser stored, read again after the answer, names the account (it was stored while the commit was sent).
   */
  | { readonly kind: "operator" }
  /**
   * The card this browser stored for the origin, read again on the commit's road, names the account as the operator (a
   * card stored after the kit's check, in this tab or another). The web never takes that account's new master password:
   * nothing was derived from it once that card was stored, and nothing was sent, so the old master password and the old
   * kit still work. The new kit, which nothing holds, is wiped.
   */
  | { readonly kind: "operator_not_sent" }
  /**
   * The server STORED the recovery (it answered the commit with success), and then this browser's own check of that
   * answer refused it: the answer, which named this account, carried keys other than the ones sent (`bad_answer`), did
   * not open as this account (an identity fault), was not in the route's shape, or served a cost outside the fence. The server now holds the new master password
   * and [kit]'s piece, and the kit the person typed no longer works. Nothing is opened or written here, and the caller
   * ends the answered session; but [kit] is the person's only kit now: the caller SHOWS it with the refusal and wipes
   * its secret only once the person has seen it. Never "nothing was changed".
   */
  | { readonly kind: "stored_unchecked"; readonly reason: string; readonly kit: FreshKit; readonly accountId: string }
  /**
   * The commit was refused by the server (a 4xx answer), or here as a {@link KitTicketEndedError} before anything was
   * sent: nothing was stored, and the kit the person typed still works.
   */
  | { readonly kind: "refused"; readonly error: ApiError }
  /**
   * This browser's traffic gate stopped the commit before it left the browser ([reason]: the server's record here was
   * forgotten or found forked meanwhile, in this tab or another). Nothing was sent: the old master password and the old
   * kit are as before. The new kit, which nothing holds, is wiped.
   */
  | { readonly kind: "not_sent"; readonly reason: string }
  /**
   * Whether the server stored the recovery cannot be told ([why]: no answer, an error answer, or an answer this browser
   * could not take as the server's). If it did, [kit] is the only kit that works; if it did not, the old one still does.
   * So the person must be able to hold both: the caller SHOWS [kit] as in the stored case, and wipes its secret only once
   * the person has seen it. The new master password says which, at the next sign-in.
   */
  | { readonly kind: "unknown"; readonly error: unknown; readonly why: UnknownWhy; readonly kit: FreshKit; readonly accountId: string }
  /** Something failed on this device before the commit was sent: nothing was sent. */
  | { readonly kind: "failed"; readonly error: unknown };

/**
 * Phase two (`/recovery/self/commit`): a new master password and a replacement kit, both over the UVK the kit
 * opened; the rule is asked again at this moment; the answered session is opened through the unlock checks
 * against the pinned instance and the identity key phase one verified. [verified]'s UVK is consumed.
 */
export async function commitKitRecovery(params: {
  wire: KitRecoveryWire;
  pins: PinStore;
  origin: string;
  verified: KitVerified;
  newPassword: string;
  kdfParams: KdfParams;
  deviceName: string;
  /** Told the pair this commit's answer installed (ui/tabsession.ts SignInFlow), so that a way out ends that session alone. */
  installed?: SessionInstalled;
}): Promise<KitCommitResult> {
  // The held kit key proves this commit alone: its timer stops here, and it is zeroed on every outcome.
  params.verified.endTicket();
  try {
    return await commitOnce(params);
  } finally {
    params.verified.kitSignSecret.fill(0);
  }
}

async function commitOnce(params: Parameters<typeof commitKitRecovery>[0]): Promise<KitCommitResult> {
  const { verified: v, pins, origin } = params;
  // The one check of the operator account (vault/operatorcheck.ts): a card stored after the kit's check, by a refresh in
  // this tab or another, is read at each step below, and by the transport immediately before the commit leaves.
  const operator = operatorCheckAt(pins, origin);
  // The card this browser stored is read again here, on the commit's road, before anything is derived from the new
  // password: an account it names as the operator now stops before that, and nothing is sent.
  if (operator(v.userId)) {
    v.uvk.fill(0);
    return { kind: "operator_not_sent" };
  }
  const d = decide({ purpose: "kit_recovery", origin, account: v.email, pins: gatePinsOf(origin, pins.state(origin)), session: null });
  if (d !== "proceed") {
    v.uvk.fill(0);
    return { kind: "password_rule", decision: d };
  }
  // The ticket ended (its timer zeroed the held key, or the wall clock is past its end while the timer was held back):
  // the server would refuse it, so nothing is derived or sent, and the held key is zeroed here too.
  if (allZero(v.kitSignSecret) || Date.now() >= v.ticketUntil) {
    v.kitSignSecret.fill(0);
    v.uvk.fill(0);
    return { kind: "refused", error: new KitTicketEndedError() };
  }
  assertServerKdfParams(params.kdfParams);
  const salt = randomBytes(16);
  const mk = masterKey(params.newPassword, salt, params.kdfParams);
  let wk: Uint8Array | null = null;
  let kitSecret: Uint8Array | null = null;
  // Set once the server answered the commit with success: from then on every way out keeps the new kit for the person.
  let stored = false;
  // The kit the server holds after a stored commit, handed to the caller with the refusal; the UVK is wiped.
  const storedUnchecked = (reason: string): KitCommitResult => {
    const kit: FreshKit = { secret: kitSecret!, pieceId: null };
    kitSecret = null;
    v.uvk.fill(0);
    return { kind: "stored_unchecked", reason, kit, accountId: v.accountId };
  };
  // It may be stored: the new kit is handed on to be shown and kept beside the old one, never wiped unseen.
  const untold = (error: unknown, why: UnknownWhy): KitCommitResult => {
    const kit: FreshKit = { secret: kitSecret!, pieceId: null };
    kitSecret = null;
    v.uvk.fill(0);
    return { kind: "unknown", error, why, kit, accountId: v.accountId };
  };
  try {
    // Spec 01 §2: the new sign-in key and the new kit's key each sign and verify a local message before their public
    // keys may be sent; a failure sends nothing.
    const sign = await authSignKeypair(mk);
    let newAuthPub: string;
    try {
      if (!selfCheck(sign)) throw new KitSelfCheckError();
      newAuthPub = toB64(sign.publicKey);
    } finally {
      sign.privateKey.fill(0);
    }
    wk = await deriveWrapKey(mk);
    mk.fill(0);
    const piece = await generateMemberRecovery(v.userId, v.uvk);
    kitSecret = piece.recoverySecret;
    const recoverySignPub = await checkedSignPubB64(piece.recoverySecret);
    if (recoverySignPub === null) throw new KitSelfCheckError();
    let session: SessionResponseV2;
    const wrap: SessionKeys = { kdfSalt: toB64(salt), kdfParams: params.kdfParams, wrappedUvk: toB64(seal(wk, v.uvk, adUvk(v.userId))) };
    // And again after the derivations' last await, right before the commit is sent: a card stored meanwhile stops it here.
    if (operator(v.userId)) {
      kitSecret.fill(0);
      kitSecret = null;
      v.uvk.fill(0);
      return { kind: "operator_not_sent" };
    }
    try {
      // The commit speaks as the account the kit's check answered for: the transport refuses it unsent where the card
      // this browser stores names that account, after its own read of the chain in front of the commit.
      session = await params.wire.recoverySelfCommit(v.email, {
        recoveryTicket: v.ticket,
        newAuthPub,
        newKdfSalt: wrap.kdfSalt,
        newKdfParams: params.kdfParams,
        newWrappedUvk: wrap.wrappedUvk,
        newMemberRecovery: { recoveryWrappedUvk: piece.recoveryWrappedUvk, recoverySignPub },
        device: params.wire.newDevice(params.deviceName),
      }, v.kitSignSecret, origin, params.installed, v.userId);
    } catch (e) {
      // Refused unsent as the operator account's: as the reads above, nothing was sent, and the old kit still works.
      if (e instanceof OperatorRefusedError) {
        kitSecret.fill(0);
        kitSecret = null;
        v.uvk.fill(0);
        return { kind: "operator_not_sent" };
      }
      // A success answer that only this server could have given (it names this account) and that this browser could not
      // read is a stored recovery: its kit is the person's only one now.
      const outcome = outcomeOfThrow(e, v.userId);
      if (outcome === "stored") return storedUnchecked(e instanceof ApiError ? e.code : "kdf_refused");
      if (outcome === "unknown") return untold(e, unknownWhy(e));
      kitSecret.fill(0);
      kitSecret = null;
      v.uvk.fill(0);
      if (outcome === "not_sent") return { kind: "not_sent", reason: e instanceof TrafficStoppedError ? e.reason : "traffic_stopped" };
      return { kind: "refused", error: e as ApiError };
    }
    // A session answer that names another account is not an answer only this server could have given for this
    // recovery (a front's own JSON can look like one): whether the recovery was stored cannot be told from it.
    if (session.userId !== v.userId) return untold(new UnreadableAnswerError("the answer names another account", true), "unreadable");
    stored = true;
    // The keys the answer carries are written into this browser's copy at the vault's opening: they must be the salt,
    // cost and wrapped key this browser sent (the shared code's KnownKdf at a recovery). Another salt would make the
    // right new password read as wrong at every later unlock here. Nothing is written, nothing more is derived.
    if (!sameWrap(wrap, session.accountKeys)) return storedUnchecked(BAD_RESPONSE);
    // An operator session, or a card stored while the commit was on its way that names this account as the operator
    // (read again after the answer, before anything is opened): the account is not opened here.
    if (session.role !== "member" || operator(v.userId)) {
      kitSecret.fill(0);
      kitSecret = null;
      v.uvk.fill(0);
      return { kind: "operator" };
    }
    const opened = await openAccountUnlessOperator(operator, v.userId, v.uvk, session.accountKeys, v.pin.instanceId, v.identityPub);
    if (opened.kind === "operator") {
      kitSecret.fill(0);
      kitSecret = null;
      return { kind: "operator" };
    }
    if (opened.kind === "identity_fault") return storedUnchecked(opened.reason);
    const kit: FreshKit = { secret: kitSecret, pieceId: session.recoveryPieceId };
    kitSecret = null;
    return { kind: "recovered", session, opened: opened.account, kit, wrap };
  } catch (e) {
    if (stored && kitSecret !== null) return storedUnchecked("unexpected");
    kitSecret?.fill(0);
    v.uvk.fill(0);
    return { kind: "failed", error: e };
  } finally {
    mk.fill(0);
    wk?.fill(0);
  }
}
