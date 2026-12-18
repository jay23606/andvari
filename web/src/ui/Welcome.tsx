import { createContext, useCallback, useContext, useEffect, useRef, useState } from "react";
import { ApiError } from "../api/client";
import type { AccountKeysV2, ClientPolicyV2 } from "../api/wire";
import { KdfPolicyError, WEAK_KDF_MESSAGE } from "../crypto/keys";
import { decodeName, emailNorm, NONE } from "../crypto/trust/grammar";
import { ESCROW_WRONG_FORM, type OperatorOffer, operatorOffer, operatorRecoveryOffered, PROOF_REFUSED, refusalOf, SERVER_KEYS_NOT_KNOWN } from "../vault/settingsflow";
import type { SessionWrap } from "../vault/sessionwrap";
import { ONLY_ME, RecoveryChoice, type RecoveryChoiceValue, recoveryChoiceReady } from "./RecoveryChoice";
import { Account, deviceName } from "../vault/account";
import { accountId, SELF_IDENTITY_MISMATCH, wipeOpened, type OpenedAccount } from "../vault/accountopen";
import { boundAccountAt } from "../vault/selfidentity";
import { EarlierAccountOffer, type EarlierOffer, earlierOfferFor, identityRefusal } from "./ForgetEarlier";
import { kitOwedAtEntry } from "../vault/kithold";
import { abandonKit, commitKitRecovery, confirmKit, captureProver, type FreshKit, type KitCommitResult, type KitInput, KitTicketEndedError, type KitVerified, parseKitInput, PasswordRuleRefused, rotateKit, verifyKit } from "../vault/kitflow";
import type { StateWrite } from "../vault/accountdocstore";
import { CaptureEndedError, captureWhileMounted, KitCaptureHold } from "../vault/kitcapture";
import { wipeAtLock } from "../vault/lockwipe";
import type { UnknownWhy } from "../vault/afterstore";
import { canCreateAccount, completeSignup, openFromCopy, type PinOutcome, settlePin, signIn, startSignup, type TwoStepHold, type UnlockResult, unlockSession } from "../vault/onboardflow";
import { storedCardNamesOperator } from "../vault/operatorcheck";
import { type CardStatus, type FirstPin, type WebPin } from "../vault/pinstore";
import { runPow } from "../vault/pow";
import type { SessionKeys } from "../vault/sessionwrap";
import { copiesGivenUpAtRest, copiesOwedAtRest, givenUpTakenWithHolds, type VaultStore } from "../vault/store";
import { Busy } from "./Busy";
import {
  AGE_13_OR_OLDER,
  AS_THE_SERVER_NAMES_ITSELF,
  CARD_CHANGED_UPDATE,
  CARD_FORK,
  CARD_MOVED_UPDATE,
  CARD_MOVED_WEB,
  CARD_NOT_VERIFIED,
  CARD_OTHER_ADDRESS,
  CARD_OTHER_ADDRESS_TITLE,
  CARD_RECORD_DAMAGED,
  CARD_RECORD_DAMAGED_FORGET_NO_SESSION,
  CARD_RECORD_DAMAGED_TITLE,
  CARD_REFUSED,
  CHANGE_NOT_STORED,
  CHANGE_NOT_STORED_UNDATED,
  WRONG_PASSWORD_KDF_NOT_USABLE,
  CARD_WITHHELD,
  CODE_SENT_DAILY,
  CREATE_ACCOUNT_HERE,
  EMAIL_CHECK_SPAM,
  ENDED_COPY_OPEN,
  ENDED_COPY_READ,
  ESCROW_WRONG_FORM_TEXT,
  fill,
  FORGET_ANYWAY_LABEL,
  FORGET_ARMED_LABEL,
  FORGET_DELETES_COPY,
  FORGET_DELETES_COPY_OPERATOR,
  FORGET_HELD_ARMED_LABEL,
  FORGET_HELD_ASK,
  FORGET_KEEP,
  FORGET_KEEPS_COPIES,
  FORGET_STOPPED_ARMED_LABEL,
  FORGET_FORK_EXPORT_FIRST,
  FORGET_STOPPED_EXPORT_FIRST,
  FORGET_STOPPED_NO_BACKUP,
  FORGET_THIS_SERVER,
  UNSENT_SEND_FIRST_SIGN_IN,
  UNSENT_SEND_FIRST_UNLOCK,
  operatorUnsentLine,
  unsentLine,
  FORKED_COPY_OPEN,
  FORKED_COPY_READ,
  FORKED_COPY_READ_OPERATOR,
  FORKED_NO_COPY,
  GATE_BASELINE,
  GATE_CALLS_ITSELF,
  GATE_CANCEL,
  GATE_CONTINUE,
  GATE_ENTERING_PASSWORD,
  GATE_KIND_CHANGE,
  GATE_KIND_CONTINUE,
  GATE_KIND_NOT_NOW,
  GATE_OPERATOR_KEY,
  GATE_TITLE_CONNECT,
  GATE_TITLE_KIND_CHANGE,
  IDENTITY_FAULT,
  KIT_PASTE_LABEL,
  KIT_RECOVER,
  KIT_RECOVER_SETS_PASSWORD,
  KIT_RECOVERY_STORED_UNCHECKED,
  passwordRuleText,
  REMADE_ACCOUNT_REFUSAL,
  KIT_RECOVERY_CONFIRM_SERVER_REFUSED,
  SIGNUP_CONFIRM_SERVER_REFUSED,
  CARD_KIND_CHANGED_RELOAD,
  KIT_RECOVERY_STORED_KIT_GONE,
  KIT_RECOVERY_UNKNOWN_KIT_GONE,
  SIGNUP_STORED_KIT_GONE,
  SIGNUP_UNKNOWN_KIT_GONE,
  KIT_RECOVERY_UNKNOWN,
  KIT_RECOVERY_UNKNOWN_SERVER_ERROR,
  KIT_RECOVERY_UNKNOWN_UNREADABLE,
  KIT_RECOVERY_NOT_SENT,
  KIT_REPLACED,
  KIT_WRONG_SERVER,
  LINK_REQUIRED_WEB,
  LINK_REQUIRED_WEB_TITLE,
  MAIL_UNAVAILABLE,
  MASTER_PASSWORD_FOR,
  OPERATOR_KIT_RESET_NOT_ON_WEB,
  RECOVERY_CHOICE_REFUSED,
  NAME_TOO_LONG,
  OPERATOR_NOT_ON_WEB,
  POW_PROGRESS,
  RECOVERY_KIT_ONLY,
  RECOVERY_ONLY_ME_DETAIL,
  KDF_NOT_USABLE,
  signInAnswerRefusedText,
  kdfRefusalText,
  OFFLINE_COPY_UNREADABLE,
  SERVER_KEYS_NOT_KNOWN_REFUSED,
  SERVER_KEYS_NOT_KNOWN_SIGN_IN,
  SERVER_REFUSED_PROOF,
  SESSION_ENDED_HELD,
  SESSION_NOT_CONFIRMED,
  SIGN_IN,
  SIGN_IN_FORGOT,
  SIGN_IN_KEYS_NOT_THIS_ACCOUNT,
  SIGN_IN_SERVER_MOVED_UNCONFIRMED,
  SIGN_IN_WAIT,
  SIGNIN_BACKOFF,
  SIGNUP_FULL,
  SIGNUP_STORED_UNCHECKED,
  SIGNUP_UNKNOWN,
  SIGNUP_UNKNOWN_SERVER_ERROR,
  SIGNUP_UNKNOWN_UNREADABLE,
  SIGNUP_NOT_SENT,
  USE_THE_APP,
  COPY_NOT_REMOVED_HELD_MOVE,
  RESTORED_STOPPED,
  STOPPED_COPY_KEEP,
  STOPPED_COPY_NOT_REMOVED_CANNOT_TELL,
  STOPPED_COPY_NOT_REMOVED_OPEN,
  STOPPED_COPY_REMOVE,
  STOPPED_COPY_REMOVE_CONFIRM,
  STOPPED_COPY_REMOVED,
  stoppedCopyRemoveAsk,
  stoppedCopyRemoveAskWithOwed,
  owedCopiesLine,
  givenUpLine,
  withoutLastSentence,
} from "./copy";
import { answerLimitText, NetworkError, POLICY_UNAVAILABLE, UNREACHABLE } from "./errors";
import { nameText } from "./nametext";
import { Field } from "./Field";
import { fmtDate, fmtDayYear } from "./format";
import { IdleLimit, instanceLabel, KitGate, StoredKitCard } from "./KitCard";
import { Announcer, Msg } from "./Msg";
import { cachedAccountKeys, copyAsItIs, copyAtUnlock, type CopyStop, copyStopOf, copyStopWithin, enterVault, knownIdentity, type LoginMeta, OperatorAccountError, type WebContext, writeSignupRecovery } from "./opensession";
import { RestoredStopLines } from "./RestoredStop";
import { MasterPasswordHint } from "./passwordadvice";
import { cachedPendingWraps, clearSession, heldCopiesHere, loadSession, lostKeepingHeld, offlineCopyStamp, removeStoppedCopy, revokeSessionBestEffort, saveSession, type Session, tokensKeptAcrossLock, unsentChangeCount, wipeVaultCache } from "./session";
import { endedByServer, endedUnconfirmed, operatorEndLine } from "./sessionend";
import { BrandSigil, Wordmark } from "./Sigil";
import type { SessionHow } from "../vault/contactbook";
import { copyStoppedHere, OperatorCard, SignOutLink, type UnsentAsk, useUnsentArm } from "./SignOutLink";
import { meetsMasterPasswordFloor } from "./strength";
import { abandonSignIn as endFlowSession, beginSignIn, beginUnlock, lockTabTokens, nameTypedAddress, signInForm, type SignInFlow } from "./tabsession";
import { clearRestoreStop, restoreStopped } from "../vault/restorestop";

export type { LoginMeta } from "./opensession";

type Mode = { unlock: Session } | { fresh: true };
type Ready = (account: Account, store: VaultStore, meta: LoginMeta) => void;

/** Static (never interpolated). Shown after a kit screen sat idle: the kit is shown afresh at the next sign-in. */
const KIT_TIMEOUT_NOTICE = "Timed out for your security. Sign in again — a fresh recovery kit will be shown.";
const UNSEALING_NOTICE = "Unsealing your vault — this takes a few seconds.";
export const WRONG_PASSWORD = "Wrong master password.";
/** The unlock card's session end when no App handler is wired (App passes onSessionEnded). */
const SESSION_EXPIRED_NOTICE = "Session expired — sign in again.";
const DEVICE_PROBLEM = "Something went wrong on this device while unsealing your vault — your password is probably fine. Reload this page and try again.";
/**
 * A refused sign-up step (spec 03 section 14.1 codes): the apps' line where the apps answer the same code. signup_full
 * is a sentence of its own; SIGNUP_FULL stays the button's label.
 */
const SIGNUP_REFUSALS: Record<string, string> = {
  signup_closed: "This server isn't taking new accounts right now.",
  signup_full: "Sign-up is full right now.",
  invalid_email: "That doesn't look like an email address.",
  email_domain_blocked: "This server doesn't take sign-ups from addresses at that email domain.",
  age_confirm_required: "To create an account, confirm that you are 13 or older.",
  pow_required: "andvari couldn't get ready to send the code. Try again.",
  bad_pow: "andvari couldn't get ready to send the code. Try again.",
  mail_unavailable: MAIL_UNAVAILABLE,
  bad_code: "That code didn't work. Check it, or send a new one. Codes last 15 minutes.",
  bad_ticket: "Your email check expired before the account was made (it lasts 30 minutes). Start again.",
  email_taken: "An account with this email address already exists. Sign in instead.",
  signup_daily_max: "This server has taken all the new accounts it can for today. Try again tomorrow.",
  rate_limited: SIGNIN_BACKOFF,
  kdf_too_weak: WEAK_KDF_MESSAGE,
  [ESCROW_WRONG_FORM]: ESCROW_WRONG_FORM_TEXT,
};

/** The text for a refusal the flows hand back. Never the server's own message: that text is the server's to choose. */
export function refusalText(e: unknown): string {
  const limit = answerLimitText(e);
  if (limit !== null) return limit;
  if (e instanceof KdfPolicyError) return kdfRefusalText(e);
  if (e instanceof NetworkError || e instanceof TypeError) return UNREACHABLE;
  if (e instanceof ApiError) {
    const known = SIGNUP_REFUSALS[e.code];
    if (known) return known;
    if (e.status === 0) return "The server's answer didn't make sense, so nothing was changed.";
    if (e.status >= 500) return "The server had a problem answering. Try again in a moment.";
    return "The server refused this, so nothing was changed.";
  }
  // The address grammar (spec 01 §5.5) refused locally, before anything was sent: the same sentence as the server's.
  if (e instanceof Error && e.message === "invalid_email") return SIGNUP_REFUSALS.invalid_email!;
  return DEVICE_PROBLEM;
}

/**
 * The sign-up's record step's line, by what the write of the recovery choice answered ([w]; null when not told). Each
 * case has its own line: the account is made in all of them.
 */
export function recordStepLine(w: StateWrite | null): string {
  // The server took the choice, and this browser's storage refused to keep it (StateNotKeptError).
  if (w !== null && w.kind === "unknown" && w.sent && w.notKept === true) {
    return "Your account was made and your recovery choice was saved to it, but this browser couldn't store it. Try again.";
  }
  // The write went out and its outcome is not known (no answer, an answer cut off, a 5xx): it may have landed.
  if (w !== null && w.kind === "unknown" && w.sent && w.notKept !== true) {
    return "Your account was made, but andvari can't tell whether your recovery choice was saved to it. Try again.";
  }
  // The write was refused (nothing stored), or never sent (the read before it failed): the choice is not saved.
  return "Your account was made, but andvari couldn't save your recovery choice to it yet. Try again.";
}

/**
 * A refused sign-in's text. The sign-in's back-off has a line of its own (SIGN_IN_WAIT, "at least a minute"): the server
 * names a fixed wait there, since its caller has proven nothing, so its number is never shown, unlike the real wait a
 * signed-in session is told (reauthtext.ts). Everything else is {@link refusalText}.
 */
export function signInRefusalText(e: unknown): string {
  if (e instanceof ApiError && (e.code === "rate_limited" || e.status === 429)) return SIGN_IN_WAIT;
  return refusalText(e);
}

/**
 * What the person reads when the kit at sign-in (a fresh kit for an account whose kit was never confirmed) did not go
 * through. It reads the session's mark itself, as every other proof's text does: a proof the server refused while the
 * session is marked as holding keys the server does not ({@link SessionWrap.serverKeysNotKnown}) is said as that, never
 * as a wrong password, whatever path led here. [wrap] is the session's; a sign-in and an unlock of the served keys carry
 * none.
 */
/**
 * The line for a sign-in, a sign-up or a kit's check that stopped before anything was sent: the card's refusal only
 * where the pinned card failed (`pin`); where the password rule refused, the rule's own line by its decision, with the
 * confirmation's own line where "sign in again" is not open ([where]: a sign-up has no account yet, a kit recovery no
 * password).
 */
export function stoppedBeforeSendingText(r: { readonly kind: "pin" } | { readonly kind: "password_rule"; readonly decision: "trust_gate" | "refuse_entry" }, where: "sign_in" | "sign_up" | "kit_recovery"): string {
  if (r.kind === "pin") return CARD_REFUSED;
  if (r.decision === "trust_gate" && where === "sign_up") return SIGNUP_CONFIRM_SERVER_REFUSED;
  if (r.decision === "trust_gate" && where === "kit_recovery") return KIT_RECOVERY_CONFIRM_SERVER_REFUSED;
  return passwordRuleText(r.decision);
}

/**
 * The first screen's stop where the pinned server's newest card did not simply extend the pin: moved, changed its kind
 * (an update needed, or a change to show the person: never "couldn't verify", the card verified), or not verified.
 */
export function pinChangedText(s: CardStatus): string {
  if (s.kind === "moved") return fill(CARD_MOVED_WEB, s.newest.origin);
  if (s.kind === "kind_changed") return s.mustUpdate ? CARD_CHANGED_UPDATE : CARD_KIND_CHANGED_RELOAD;
  return CARD_REFUSED;
}

export function kitAtSignInText(e: unknown, wrap?: Pick<SessionWrap, "serverKeysNotKnown">): string {
  if (e instanceof PasswordRuleRefused) return passwordRuleText(e.decision);
  const r = refusalOf(e, wrap);
  if (r.kind === "refused" && r.code === SERVER_KEYS_NOT_KNOWN) return SERVER_KEYS_NOT_KNOWN_REFUSED;
  // The proof was made here (the sign key opened the session's wrap first): the server's refusal is never a wrong password.
  if (r.kind === "refused" && r.code === PROOF_REFUSED) return SERVER_REFUSED_PROOF;
  return refusalText(e);
}

/**
 * The unlock card's sentence for the two results that say two things at once (spec 01 §7): a password that opens none of
 * this browser's own keys while the server's cost cannot be used; and the new password of a change made here that never
 * reached the server (with the day it was made, where the copy recorded it).
 */
export function unlockRefusalText(r: Extract<UnlockResult, { kind: "wrong_password_kdf_refused" | "change_not_stored" }>): string {
  if (r.kind === "wrong_password_kdf_refused") return WRONG_PASSWORD_KDF_NOT_USABLE;
  return r.at === null ? CHANGE_NOT_STORED_UNDATED : fill(CHANGE_NOT_STORED, fmtDayYear(r.at));
}

interface Props {
  ctx: WebContext;
  policy: ClientPolicyV2 | null;
  policyError: boolean;
  policyErrorMessage?: string;
  onRetryPolicy: () => Promise<void>;
  mode: Mode;
  notice?: string;
  /** The account of a session the server ended on this profile: the first screen offers "Sign in" to it first. */
  knownEmail?: string;
  onReady: Ready;
  /**
   * Leave this card. With no notice it is the person's own sign-out (SignOutLink asked first). With a notice it is a
   * sign-in this browser ended by itself (the kit timed out; the operator account) after ending that sign-in's own
   * session: App says the number of unsent changes first and deletes the copy only when there are none.
   */
  onForget: (notice?: string) => void;
  /** Design §4.4: the unlock found the session gone server-side (a definitive 401); App ends it and keeps the copy. */
  onSessionEnded?: () => void;
  /**
   * This browser itself ended the sign-in or session and kept the copy because it holds changes not sent (App
   * endByClient): the notice says why and how many, so the card does not also say that the server ended it.
   */
  endedByBrowser?: boolean;
  /**
   * Leave this card after "Forget this server" removed the copy of the session it holds, with [line] said on the first
   * screen (the owed conflict copies that went with the copy): the person's own sign-out, as {@link onForget} with no
   * notice. Absent: {@link onForget}.
   */
  onForgetWithLine?: (line: string) => void;
}

export function Welcome(p: Props) {
  return (
    <div className="auth-shell">
      <div className="card">
        <div className="card-hero">
          <div className="sigil"><BrandSigil /></div>
          <h1><Wordmark /></h1>
        </div>
        {p.notice && <Msg kind="info">{p.notice}</Msg>}
        <OperatorLineAbove.Provider value={operatorEndLine(p.notice)}>
          <PinSettled ctx={p.ctx} forPassword={"unlock" in p.mode} onForgotten={() => void p.onRetryPolicy()} held={"unlock" in p.mode ? { session: p.mode.unlock, onReady: p.onReady, onForget: p.onForget, onForgetWithLine: p.onForgetWithLine } : undefined}>
            {(pin, cardNotice) =>
              "unlock" in p.mode ? (
                <Unlock ctx={p.ctx} policy={p.policy} pin={pin} cardNotice={cardNotice} session={p.mode.unlock} onReady={p.onReady} onForget={p.onForget} onSessionEnded={p.onSessionEnded ?? (() => p.onForget(SESSION_EXPIRED_NOTICE))} endedByBrowser={p.endedByBrowser === true} />
              ) : (
                <FreshStart {...p} pin={pin} cardNotice={cardNotice} />
              )
            }
          </PinSettled>
        </OperatorLineAbove.Provider>
      </div>
    </div>
  );
}

/** What the unlock card says of this browser's offline copy: none, one it cannot read, or one with its last sync. */
export type CopyStamp = { readonly lastSyncAt: number | null; readonly unreadable?: true };

/**
 * The unlock card's stamp for [userId]'s offline copy: null when this browser holds none. A copy that is there but cannot
 * be read here (its keys row not a usable key set, or the database fails to open: {@link copyAsItIs}'s `unreadable`)
 * is said as that, never with a "last synced" time over keys nothing here can open. The copy is read only when the
 * probe found a database, and read as it is, so the card never makes one and never deletes one.
 */

/** The pending wraps a copy holds, as an unlock from the copy takes them (the day each was kept is not needed there). */
const pendingKeysOf = (pending: readonly { kdfSalt: string; kdfParams: SessionKeys["kdfParams"]; wrappedUvk: string }[]): SessionKeys[] =>
  pending.map((w) => ({ kdfSalt: w.kdfSalt, kdfParams: { ...w.kdfParams }, wrappedUvk: w.wrappedUvk }));
export async function unlockCopyStamp(
  userId: string,
  stampOf: (userId: string) => Promise<{ lastSyncAt: number | null } | null> = offlineCopyStamp,
  copyOf: (userId: string) => Promise<{ kind: string }> = copyAsItIs,
): Promise<CopyStamp | null> {
  const s = await stampOf(userId);
  if (s === null) return null;
  const c = await copyOf(userId).catch(() => ({ kind: "unreadable" }));
  return c.kind === "unreadable" ? { lastSyncAt: s.lastSyncAt, unreadable: true } : s;
}

/** design 2026-07-13 §E.3.4: the unlock card's line saying this browser holds an encrypted offline copy. */
export function OfflineCopyUnlockLine({ stamp }: { stamp: CopyStamp | null }) {
  if (!stamp) return null;
  if (stamp.unreadable === true) return <p className="muted" style={{ textAlign: "center", marginTop: 0 }}>{OFFLINE_COPY_UNREADABLE}</p>;
  return (
    <p className="muted" style={{ textAlign: "center", marginTop: 0 }}>
      Offline copy on this device — last synced {stamp.lastSyncAt !== null ? fmtDate(stamp.lastSyncAt) : "not yet"}
    </p>
  );
}

// ---- The pin -----------------------------------------------------------------------------------------------

/** The card's name as shown: decoded, plain text, marked for a pin nobody but the server vouches for (§4.5). */
export function shownName(pin: WebPin): string {
  const { name } = instanceLabel(pin);
  return pin.root === "trust_gate" ? `${name} ${AS_THE_SERVER_NAMES_ITSELF}` : name;
}

/** The line a card notice shows above the forms; null for none. */
export function cardNoticeText(n: CardStatus | null): string | null {
  if (n === null) return null;
  switch (n.kind) {
    case "withheld":
      return CARD_WITHHELD;
    case "not_verified":
      // In the place CARD_WITHHELD shows (CARD_NOT_VERIFIED): the pin stays and nothing stops.
      return CARD_NOT_VERIFIED;
    case "moved":
      return fill(CARD_MOVED_WEB, n.newest.origin);
    case "kind_changed":
      return n.mustUpdate ? CARD_CHANGED_UPDATE : null;
    case "unreachable":
      return UNREACHABLE;
    default:
      return null;
  }
}

type PinView =
  | { kind: "checking" }
  | { kind: "ready"; pin: WebPin; notice: CardStatus | null }
  | { kind: "stop"; first: PinOutcome & { kind: "stop" } }
  | { kind: "kind_gate"; status: Extract<CardStatus, { kind: "kind_changed" }> }
  /** Design §4.4: a session this browser holds, at an origin with no pin record. */
  | { kind: "held_no_pin" };

/**
 * Settles this browser's pin of the origin that served it (§13) before any form shows: the baked root for the
 * public instance, the Trust Gate once per browser for any other origin, the stop screen on a fork or a damaged
 * record. The forms then work under the pin.
 */
/** A session this browser holds, for what a stop screen may still offer it (§4.4: its copy, read-only). */
type Held = { session: Session; onReady: Ready; onForget: (notice?: string) => void; onForgetWithLine?: (line: string) => void };

/**
 * Leave a card whose "Forget this server" removed the copy of [held]'s session: where [owed] conflict copies the copy kept
 * went with it, the first screen says them (the person's own sign-out, with that line); otherwise as before. The
 * [givenUp] versions the copy and its held copies kept, which went with them, are said right after, or alone.
 */
function leaveAfterForget(held: Held, owed: number, givenUp = 0): void {
  const line = owedCopiesLine(owed, "removed");
  const gone = givenUpLine(givenUp, "removed");
  if (gone !== undefined && held.onForgetWithLine !== undefined) held.onForgetWithLine(line === undefined ? gone : `${line} ${gone}`);
  else if (line !== undefined && held.onForgetWithLine !== undefined) held.onForgetWithLine(line);
  else held.onForget();
}

function PinSettled({ ctx, forPassword, held, onForgotten, children }: { ctx: WebContext; forPassword: boolean; held?: Held; onForgotten?: () => void; children: (pin: WebPin, notice: CardStatus | null) => JSX.Element }) {
  const [view, setView] = useState<PinView>({ kind: "checking" });
  const [busy, setBusy] = useState(false);
  const holding = held !== undefined;
  const check = useCallback(async () => {
    // Design §4.4 "No credential goes to an origin without a pin in force": a kept session whose origin holds no pin
    // record (a move that stopped half-way, a record that was lost) does not unlock and dials nothing, not even the
    // card chain of a first pin; it can only be forgotten.
    if (holding && ctx.pins.state(ctx.origin).kind === "none") {
      setView({ kind: "held_no_pin" });
      return;
    }
    setView({ kind: "checking" });
    const s = await settlePin(ctx.pins, ctx.origin);
    if (s.kind === "pinned") {
      if (s.notice?.kind === "kind_changed" && !s.notice.mustUpdate) setView({ kind: "kind_gate", status: s.notice });
      else setView({ kind: "ready", pin: s.pin, notice: s.notice });
    } else setView({ kind: "stop", first: s });
  }, [ctx, holding]);
  useEffect(() => {
    void check();
  }, [check]);

  if (view.kind === "checking") return <p className="muted"><Busy>Checking this server…</Busy></p>;
  if (view.kind === "held_no_pin") return held ? <HeldWithoutPin ctx={ctx} held={held} /> : <RecordDamaged origin={ctx.origin} onForget={() => { ctx.pins.forget(ctx.origin); clearSession(); void check(); }} />;
  if (view.kind === "ready") return children(view.pin, view.notice);
  if (view.kind === "kind_gate") {
    const { newest } = view.status;
    const accept = async () => {
      setBusy(true);
      try {
        await ctx.pins.acceptKindChange(ctx.origin, { newestHash: newest.hash });
      } finally {
        setBusy(false);
        void check();
      }
    };
    // No form shows while the gate stands, so nothing derived from a password can be asked for under it. Not now keeps
    // the old kind in force and closes the gate until the next unlock (this card mounts again then, and asks again).
    return <KindChangeGate newest={newest} busy={busy} onContinue={() => void accept()} onNotNow={() => setView({ kind: "ready", pin: view.status.pinned, notice: null })} />;
  }
  const first = view.first.first;
  if (first.kind === "needs_trust_gate") {
    const confirm = () => {
      const r = ctx.pins.confirmTrustGate(first.ticket);
      if (r.kind === "pinned") setView({ kind: "ready", pin: r.pin, notice: null });
      else setView({ kind: "stop", first: { kind: "stop", first: r } });
    };
    return <TrustGate origin={first.origin} name={decodeName(first.name) ?? ""} operatorShortFp={first.operatorShortFp} forPassword={forPassword} onContinue={confirm} />;
  }
  return <PinStop ctx={ctx} first={first} held={held} onRetry={() => void check()} onForgotten={onForgotten} />;
}

/**
 * §4.4 and §12.3, a verified card that changes the server's `kind`: the title and buttons of GATE_TITLE_KIND_CHANGE over
 * GATE_KIND_CHANGE. Continue accepts the change (the chain is judged again first); Not now keeps the old kind.
 */
export function KindChangeGate({ newest, busy, onContinue, onNotNow }: { newest: WebPin; busy: boolean; onContinue: () => void; onNotNow: () => void }) {
  const { name, origin } = instanceLabel(newest);
  return (
    <div>
      <h2>{GATE_TITLE_KIND_CHANGE}</h2>
      <p>{fill(GATE_KIND_CHANGE, name, origin, newest.kind)}</p>
      <div className="stack">
        <button className="primary" disabled={busy} onClick={onContinue}>{busy ? <Busy>{GATE_KIND_CONTINUE}</Busy> : GATE_KIND_CONTINUE}</button>
        <button className="secondary" disabled={busy} onClick={onNotNow}>{GATE_KIND_NOT_NOW}</button>
      </div>
    </div>
  );
}

/** CARD_RECORD_DAMAGED: this browser can't read its record of the origin, which is blocked until it is forgotten.
 *  [userId]: the account whose copy forgetting deletes (none: this browser holds no session here, and forgetting removes
 *  only its record of the origin, so the entry's second paragraph, which says the device's data goes, gives way to one
 *  that says what does). No copy opens here, so a stopped copy's question says that no backup file can be made from this
 *  screen. [onForget] may resolve to the line of a forgetting that removed nothing ({@link ForgetServerButton}). */
export function RecordDamaged({ origin, onForget, userId }: { origin: string; onForget: () => void | Promise<string | void>; userId?: string | null }) {
  const [first, second] = fill(CARD_RECORD_DAMAGED, origin).split("\n");
  return (
    <div role="alert">
      <h2>{CARD_RECORD_DAMAGED_TITLE}</h2>
      <p><strong className="mono">{origin}</strong></p>
      <p>{first}</p>
      <p>{userId ? second : CARD_RECORD_DAMAGED_FORGET_NO_SESSION}</p>
      <ForgetServerButton userId={userId ?? null} where="no_backup" onForget={onForget} />
    </div>
  );
}

/** What "Forget this server" asked, and whether it asked over a stopped copy (vault/restorestop.ts), or, with nothing
 *  unsent, because held copies kept here go with the forgetting ([held]). [apart]: the ask's first line and the operator
 *  account's count line under it, each said as a paragraph of its own. */
export type ForgetAsk = UnsentAsk & { readonly stopped?: true; readonly held?: true; readonly apart?: readonly [string, string]; readonly owed?: number; readonly givenUp?: number };

/**
 * Where a stopped copy's backup file can be made from the card that offers "Forget this server": `export`, the fork card,
 * whose copy opens here read-only and can be exported; `no_backup`, a damaged record or none, where no copy opens.
 */
export type ForgetWhere = "export" | "no_backup";

/**
 * Design §4.4: what "Forget this server" must say first, or null when it may forget on one click.
 * It deletes this browser's copy of [userId]'s account; with changes made here that were not sent (or when this browser
 * cannot tell), the first click says how many and the second forgets. Nothing can be sent first from here: the origin's
 * pin is not in force, so nothing goes to it. Over a copy stopped after a jump of the server's counter, read with the
 * sign-out's own probe, it always asks first, also with nothing unsent: the copy may hold
 * saves the server no longer has. Its question says, by [where], how a backup file is made first or that none can be
 * made from this screen, then the count. A stop that cannot be read is not said, as in the sign-out. On the fork card
 * (`export`), a copy that is not stopped with changes not sent (or a count it can't tell) is offered the backup file
 * first too, with its own line, then the count. [over.operator]: the account this browser's stored card names as the
 * operator, whose copy opens in no browser: no backup file is offered (`no_backup`), and the count is said in that
 * account's own words, as its Sign out says it, never as changes that can still be sent; under a line above it, the count
 * is a paragraph of its own ([apart]). The owed conflict copies the copy keeps go with it: counted apart from the
 * changes ([over.owed], vault/store.ts copiesOwedAtRest), said after them, and asked about also where nothing else is;
 * a count that cannot be read is not said. So do the newer versions whose conflict copies were given up that the copy
 * and its held copies keep (the forgetting takes the held copies): counted apart again ([over.givenUp], vault/store.ts
 * givenUpTakenWithHolds), said right after the owed copies.
 */
export async function forgetServerAsk(
  userId: string | null,
  unsent: (userId: string) => Promise<number | null> = unsentChangeCount,
  over: {
    readonly where: ForgetWhere;
    readonly operator?: boolean;
    readonly stopped?: (userId: string) => Promise<boolean>;
    readonly held?: (userId: string) => Promise<boolean>;
    readonly owed?: (userId: string) => Promise<number>;
    readonly givenUp?: (userId: string) => Promise<number>;
  } = { where: "no_backup" },
): Promise<ForgetAsk | null> {
  if (!userId) return null;
  let stopped = false;
  try {
    stopped = await (over.stopped ?? copyStoppedHere)(userId);
  } catch {
    stopped = false;
  }
  let n: number | null;
  try {
    n = await unsent(userId);
  } catch {
    n = null;
  }
  let owed = 0;
  try {
    owed = await (over.owed ?? copiesOwedAtRest)(userId);
  } catch {
    owed = 0;
  }
  let givenUp = 0;
  try {
    givenUp = await (over.givenUp ?? givenUpTakenWithHolds)(userId);
  } catch {
    givenUp = 0;
  }
  const owedLines = [owedCopiesLine(owed, "remove"), givenUpLine(givenUp, "remove")].filter((l): l is string => l !== undefined);
  const owedLine = owedLines.length === 0 ? undefined : owedLines.join(" ");
  const counted = { ...(owed > 0 ? { owed } : {}), ...(givenUp > 0 ? { givenUp } : {}) };
  const operator = over.operator === true;
  const where: ForgetWhere = operator ? "no_backup" : over.where;
  const line = operator ? operatorUnsentLine(n) : unsentLine(n);
  if (stopped) {
    const first = where === "export" ? FORGET_STOPPED_EXPORT_FIRST : FORGET_STOPPED_NO_BACKUP;
    // Under the operator account's first line its count is a paragraph of its own, and the owed copies follow it there.
    const apart = operator && line !== undefined ? { apart: [first, [line, owedLine].filter(Boolean).join(" ")] as const } : {};
    return { text: [first, line, owedLine].filter(Boolean).join(" "), unsent: n, stopped: true, ...counted, ...apart };
  }
  if (line === undefined) {
    // Nothing unsent, but held copies kept here (Recently removed, Items set aside) go with the forgetting: it asks first.
    let held: boolean;
    try {
      held = await (over.held ?? heldCopiesHere)(userId);
    } catch {
      held = true; // a held store that can't be read is asked about, never removed unasked
    }
    if (held) return { text: [FORGET_HELD_ASK, owedLine].filter(Boolean).join(" "), unsent: n, held: true, ...counted };
    return owedLine === undefined ? null : { text: owedLine, unsent: n, ...counted };
  }
  // On the fork card the copy opens here read-only and can be exported: the changes the forgetting would delete can be
  // kept in a backup file first, so that way is said before the count. The offer is a choice; the second click forgets.
  const asked = where === "export" ? `${FORGET_FORK_EXPORT_FIRST} ${line}` : line;
  return { text: owedLine === undefined ? asked : `${asked} ${owedLine}`, unsent: n, ...counted };
}

/**
 * The armed "Forget this server" button's label over [ask]. The approved armed label names unsent changes: over a stopped
 * copy it is said only where some were counted; where no change is counted and only owed conflict copies or given-up
 * versions are, the press is "Forget anyway".
 */
export function forgetArmedLabel(ask: ForgetAsk | null): string {
  if (ask?.stopped && !(ask.unsent !== null && ask.unsent > 0)) return FORGET_STOPPED_ARMED_LABEL;
  if (ask?.held) return FORGET_HELD_ARMED_LABEL;
  return ask?.unsent === 0 && ((ask.owed ?? 0) > 0 || (ask.givenUp ?? 0) > 0) ? FORGET_ANYWAY_LABEL : FORGET_ARMED_LABEL;
}

/** The operator account's count line under a line above it: a paragraph of its own, 8 px under it, in the body's ink. */
const COUNT_APART: React.CSSProperties = { margin: "8px 0 0", color: "var(--ink)" };

/**
 * "Forget this server", armed by unsent changes or a stopped copy ({@link forgetServerAsk}). [onForget] resolves to the
 * line of a forgetting that removed nothing (another tab has the account open, or this browser can't tell), or to nothing;
 * that line is said until the next click of this button (which "Keep this server" can only follow), and not again after it.
 * A forgetting that runs takes no click: the button stays disabled until [onForget] has settled, and a second act while it
 * runs (two clicks dispatched before the page is drawn again) is dropped, so it never meets the first one's lock and is
 * never refused for it. [operator]: the account this browser's stored card names as the operator ({@link forgetServerAsk}).
 */
function ForgetServerButton({ userId, where, operator = false, onForget }: { userId: string | null; where: ForgetWhere; operator?: boolean; onForget: () => void | Promise<string | void> }) {
  const running = useRef(false);
  const [forgetting, setForgetting] = useState(false);
  const [notForgotten, setNotForgotten] = useState("");
  const forget = () => {
    if (running.current) return;
    running.current = true;
    setForgetting(true);
    void (async () => {
      try {
        const said = await onForget();
        if (typeof said === "string") setNotForgotten(said);
      } finally {
        running.current = false;
        setForgetting(false);
      }
    })();
  };
  const { armed, busy, click, cancel } = useUnsentArm(() => forgetServerAsk(userId, undefined, { where, operator }), forget, userId ? { userId, keepHeld: false } : undefined);
  const ask = armed as ForgetAsk | null;
  const armedLabel = forgetArmedLabel(ask);
  return (
    <>
      {/* Nothing was forgotten: said in the error strip, which a screen reader says by itself, so the polite region below
          does not say it again. */}
      {!armed && notForgotten && <Msg kind="err">{notForgotten}</Msg>}
      {armed && (
        <Msg kind="info">
          {ask?.apart ? (
            <>
              <p style={{ marginBottom: 0 }}>{ask.apart[0]}</p>
              <p style={COUNT_APART}>{ask.apart[1]}</p>
            </>
          ) : (
            armed.text
          )}
        </Msg>
      )}
      <Announcer text={armed?.text ?? ""} />
      {/* The armed press gives something up, so it is drawn in red words, as the offline copy card's are. */}
      <button
        className={armed ? "ghost" : "secondary"}
        style={armed ? { color: "var(--danger)" } : undefined}
        disabled={busy || forgetting}
        onClick={() => {
          setNotForgotten("");
          void click();
        }}
      >
        {armed ? armedLabel : FORGET_THIS_SERVER}
      </button>
      {armed && (
        <button type="button" className="link" onClick={cancel}>
          {FORGET_KEEP}
        </button>
      )}
    </>
  );
}

/**
 * CARD_OTHER_ADDRESS: the newest card names another address than the one that served this page, so no pin was made and
 * nothing was sent. On the baked public instance core's CARD_MOVED_UPDATE shows instead. No buttons.
 */
export function OtherAddress({ dialed, cardOrigin, baked }: { dialed: string; cardOrigin: string; baked: boolean }) {
  if (baked) return <Msg kind="err">{CARD_MOVED_UPDATE}</Msg>;
  return (
    <Msg kind="err">
      <strong>{CARD_OTHER_ADDRESS_TITLE}</strong>
      <br />
      {fill(CARD_OTHER_ADDRESS, dialed, cardOrigin)}
    </Msg>
  );
}

/** §12.3 in its typed-address wording (§13: the person typed the address into the browser). */
export function TrustGate({ origin, name, operatorShortFp, forPassword, onContinue }: { origin: string; name: string; operatorShortFp: string; forPassword: boolean; onContinue: () => void }) {
  return (
    <div>
      <h2>{GATE_TITLE_CONNECT}</h2>
      <p><strong>{origin}</strong></p>
      <p>{GATE_BASELINE}</p>
      <p>{fill(GATE_CALLS_ITSELF, name)}</p>
      <p className="muted">
        {GATE_OPERATOR_KEY}: <span className="mono">{operatorShortFp.match(/.{1,4}/g)?.join(" ") ?? operatorShortFp}</span>
      </p>
      {forPassword && <p>{GATE_ENTERING_PASSWORD}</p>}
      <button className="primary" onClick={onContinue}>{GATE_CONTINUE}</button>
    </div>
  );
}

/**
 * Ends a held session on this device without telling the server (design §4.4: its origin's pin is not in force): the
 * pair is dropped before anything else, so nothing can carry it, then the copy and the record go, and App lands on
 * the first screen (its sign-out finds no pair to revoke and POSTs nothing).
 *
 * A copy stopped after a jump of the server's counter (read with the sign-out's probe) goes through the browser's one
 * removal of a stopped copy (session.ts removeStoppedCopy), under the account's lock, with this card's pair dropped there,
 * and the session record taken for this card's own only where it holds this card's refresh token (or none, as the card):
 * where another tab has the account open or signed it in meanwhile, or this browser can't tell, nothing is removed or
 * dropped, the stop stays, and
 * the refusal is returned for its line; the caller then forgets nothing.
 */
export async function forgetHeldSession(ctx: Pick<WebContext, "client">, held: Pick<Held, "session">): Promise<"forgotten" | "account_open" | "open_cannot_tell"> {
  const userId = held.session.userId;
  let stopped = false;
  try {
    stopped = await copyStoppedHere(userId);
  } catch {
    stopped = false;
  }
  if (stopped) {
    const r = await removeStoppedCopy(userId, { refreshToken: ctx.client.getTokens()?.refreshToken ?? null, dropPair: () => ctx.client.setTokens(null) });
    if (r !== "removed") return r;
    clearSession();
    return "forgotten";
  }
  ctx.client.setTokens(null);
  await wipeVaultCache(held.session.userId).catch(() => {});
  // Forgetting the server ends a stop after a jump of its counter (vault/restorestop.ts), with the copy, once its wipe
  // was made (or is owed: the wipe writes that before its first await).
  clearRestoreStop(held.session.userId);
  clearSession();
  return "forgotten";
}

/** The line of a "Forget this server" that removed nothing: the first screen's approved lines for the same refusals. */
function notForgottenLine(r: "account_open" | "open_cannot_tell"): string {
  return r === "account_open" ? STOPPED_COPY_NOT_REMOVED_OPEN : STOPPED_COPY_NOT_REMOVED_CANNOT_TELL;
}

/**
 * [line] after a removal of a stopped copy, then the [owed] conflict copies that went with it, then the [givenUp] versions
 * that went with it (none: [line] alone).
 */
function withOwedRemoved(line: string, owed: number, givenUp = 0): string {
  return [line, owedCopiesLine(owed, "removed"), givenUpLine(givenUp, "removed")].filter((l): l is string => l !== undefined).join(" ");
}

/** The address typed into a form of the first screen that was refused because it is bound to a stopped account, and that account. */
type StoppedAddress = { readonly userId: string; readonly email: string };

/**
 * The first screen's way out of a copy stopped after a jump of its server's counter, under
 * the refusal of the kit's recovery or of the sign-up for its address: "Remove this browser's copy", which asks first,
 * with the address and today's count of the changes in the copy that go with it (session.ts lostKeepingHeld: never one
 * kept with a held copy), and, where something is held for the account, that it stays. "Keep it" closes the question and
 * removes nothing. "Remove the copy" removes the copy, then its stop (session.ts removeStoppedCopy); the held copies a
 * server's rule kept apart stay, and the copy's own are carried to them first; nothing is sent. Where a tab has the
 * account open, or the browser cannot tell, nothing is removed, the question closes, the refusal stays, and the first
 * screen's own line for that case is said ({@link STOPPED_COPY_NOT_REMOVED_OPEN}, {@link STOPPED_COPY_NOT_REMOVED_CANNOT_TELL}).
 * For the account this browser's stored card names as the operator (read at each drawing, as that account's other cards
 * read it), the question is that account's: no sentence that the copy opens with the master password, the count in that
 * account's words as a paragraph of its own, and no hint to keep the copy. No password is asked on this road, and
 * nothing is sent, for any account.
 */
function StoppedCopyWayOut({ ctx, stopped, onRemoved }: { ctx: WebContext; stopped: StoppedAddress; onRemoved: (owed: number, givenUp: number) => void }) {
  const operator = storedCardNamesOperator(ctx.pins, ctx.origin, stopped.userId);
  const [ask, setAsk] = useState<{ readonly unsent: number | null; readonly held: boolean } | null>(null);
  // The owed conflict copies the copy keeps, which go with it: read from the rows at rest without opening the copy,
  // counted apart from the changes and said after them (none where they cannot be read). The given-up versions the copy
  // keeps go with it too, counted apart again; those its held copies keep stay with them.
  const [owed, setOwed] = useState(0);
  const [givenUp, setGivenUp] = useState(0);
  const [busy, setBusy] = useState(false);
  const [line, setLine] = useState("");
  const open = async () => {
    setLine("");
    setOwed(await copiesOwedAtRest(stopped.userId));
    setGivenUp(await copiesGivenUpAtRest(stopped.userId));
    setAsk(await lostKeepingHeld(stopped.userId).catch(() => ({ unsent: null, held: false })));
  };
  const remove = async () => {
    setBusy(true);
    try {
      const left = await copiesOwedAtRest(stopped.userId); // counted before the copy goes; nothing is sent
      const leftGivenUp = await copiesGivenUpAtRest(stopped.userId);
      const r = await removeStoppedCopy(stopped.userId);
      setAsk(null);
      if (r === "removed") onRemoved(left, leftGivenUp);
      // Not removed (the stop stays): the held copies could not be moved out first, or a tab has the account open, or
      // this browser can't tell.
      else setLine(r === "held_not_moved" ? COPY_NOT_REMOVED_HELD_MOVE : r === "account_open" ? STOPPED_COPY_NOT_REMOVED_OPEN : STOPPED_COPY_NOT_REMOVED_CANNOT_TELL);
    } finally {
      setBusy(false);
    }
  };
  if (ask === null) {
    return (
      <>
        {line && <Msg kind="err">{line}</Msg>}
        <button type="button" className="link" onClick={() => void open()}>{STOPPED_COPY_REMOVE}</button>
      </>
    );
  }
  return (
    <div className="msg info" role="group" aria-label={STOPPED_COPY_REMOVE} style={{ display: "block" }} data-testid="stopped-copy-remove">
      {stoppedCopyRemoveAskWithOwed(stoppedCopyRemoveAsk(stopped.email, ask.unsent, ask.held, operator), owed, givenUp).map((p, i) => (
        <p key={p} style={operator && i > 0 ? COUNT_APART : undefined}>{p}</p>
      ))}
      <button type="button" className="ghost" disabled={busy} onClick={() => setAsk(null)}>{STOPPED_COPY_KEEP}</button>
      <button type="button" className="ghost" style={{ color: "var(--danger)" }} disabled={busy} onClick={() => void remove()}>{STOPPED_COPY_REMOVE_CONFIRM}</button>
    </div>
  );
}

/** Design §4.4: a kept session at an origin with no pin record is a blocked server that can be forgotten. Core's engine
 * shows that orphan as its `Damaged` state, so the web shows CARD_RECORD_DAMAGED for it too. */
function HeldWithoutPin({ ctx, held }: { ctx: WebContext; held: Held }) {
  const forget = async (): Promise<string | void> => {
    const owed = await copiesOwedAtRest(held.session.userId); // the owed copies that go with the copy, said after
    const givenUp = await givenUpTakenWithHolds(held.session.userId); // and the given-up versions, apart
    const r = await forgetHeldSession(ctx, held);
    if (r !== "forgotten") return notForgottenLine(r);
    leaveAfterForget(held, owed, givenUp);
  };
  return <RecordDamaged origin={ctx.origin} onForget={forget} userId={held.session.userId} />;
}

export function PinStop({ ctx, first, held, onRetry, onForgotten }: { ctx: WebContext; first: FirstPin | { kind: "refused"; verdict: string; cardOrigin?: string }; held?: Held; onRetry: () => void; onForgotten?: () => void }) {
  const forget = async (): Promise<string | void> => {
    // §4.4: "Forget this server" deletes this browser's copy too (it says so beside the button), and the held session
    // with it: its pair is dropped first, unsent, so the next pin of this origin never carries the forgotten one. A
    // stopped copy another tab has open (or where this browser can't tell) is not removed: nothing is forgotten then.
    // The owed conflict copies the copy keeps go with it: counted first, and said on the first screen after. So do the
    // given-up versions the copy and its held copies keep, counted apart.
    let owed = 0;
    let givenUp = 0;
    if (held) {
      owed = await copiesOwedAtRest(held.session.userId);
      givenUp = await givenUpTakenWithHolds(held.session.userId);
      const r = await forgetHeldSession(ctx, held);
      if (r !== "forgotten") return notForgottenLine(r);
    }
    ctx.pins.forget(ctx.origin);
    clearSession();
    if (held) leaveAfterForget(held, owed, givenUp);
    else {
      onRetry();
      // The stop held back the server's settings too (the policy probe goes through the same gate): fetch them again,
      // or the first screen would show "couldn't load the server's settings" under the new Trust Gate's pin.
      onForgotten?.();
    }
  };
  if (first.kind === "blocked") {
    const forked = first.state.kind === "forked";
    // CARD_RECORD_DAMAGED: a record that does not decode checks nothing, so it stays blocked and offers no copy to open.
    if (!forked) return <RecordDamaged origin={ctx.origin} onForget={forget} userId={held?.session.userId ?? null} />;
    // The account the stored record kept under the fork names as the operator: its copy opens in no browser, so nothing
    // of it is said to stay readable, and Forget this server offers no backup file and counts in that account's words.
    const operator = held !== undefined && storedCardNamesOperator(ctx.pins, ctx.origin, held.session.userId);
    return (
      <div>
        <Msg kind="err">{CARD_FORK}</Msg>
        {forked && held && <HeldCopyUnlock ctx={ctx} held={held} mode="forked_copy" operator={operator} />}
        {/* With no session kept, forgetting removes only this browser's record of the origin: no copy goes. */}
        <p className="muted">{held ? (operator ? FORGET_DELETES_COPY_OPERATOR : FORGET_DELETES_COPY) : FORGET_KEEPS_COPIES}</p>
        <ForgetServerButton userId={held?.session.userId ?? null} where="export" operator={operator} onForget={forget} />
      </div>
    );
  }
  if (first.kind === "unreachable") {
    return (
      <div>
        <Msg kind="err">{UNREACHABLE}</Msg>
        <button className="secondary" onClick={onRetry}>Try again</button>
      </div>
    );
  }
  if (first.kind === "pin_changed") return <Msg kind="err">{pinChangedText(first.status)}</Msg>;
  const verdict = first.kind === "refused" ? first.verdict : first.kind;
  if (first.kind === "refused" && verdict === "origin_mismatch" && first.cardOrigin !== undefined) {
    return <OtherAddress dialed={ctx.origin} cardOrigin={first.cardOrigin} baked={ctx.pins.isBaked(ctx.origin)} />;
  }
  return (
    <div>
      {/* No raw verdict code under the sentence: §12.3 and §4.4 give these stops sentences, never a code. */}
      <Msg kind="err">{verdict === "update_required" ? CARD_CHANGED_UPDATE : CARD_REFUSED}</Msg>
      <button className="secondary" onClick={onRetry}>Try again</button>
    </div>
  );
}

/**
 * True under a card notice that already says the operator line (App's end of this browser's hold with it): the card
 * below does not say that line again.
 */
const OperatorLineAbove = createContext(false);

/**
 * Design §4.4 "A fork stops traffic, not reading" and "A session the server ends does not delete the device's copy":
 * the copy this browser holds opens with the master password, as an offline unlock does, and is read-only: nothing is
 * sent to the origin, nothing from it is accepted, nothing written. [mode] says which it is; the copy of an account
 * stopped after a jump of the server's counter (`restored_copy`, vault/restorestop.ts) says what a forked copy says.
 * [operator]: the stored card names the account as the operator, which no browser opens, so the form opens nothing.
 * [onOperator]: a stopped copy's opening that refused the operator account tells the card, which is then that account's.
 */
function HeldCopyUnlock({ ctx, held, mode, operator = false, onOperator }: { ctx: WebContext; held: Held; mode: "forked_copy" | "ended_copy" | "restored_copy"; operator?: boolean; onOperator?: () => void }) {
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const lineAbove = useContext(OperatorLineAbove);
  // A stopped copy's opening says an operator's account in its own error place (its "Sign out" stays the way out).
  const refuseOperator =
    mode === "restored_copy"
      ? (line: string) => {
          setErr(line);
          onOperator?.();
        }
      : undefined;
  const enter = useEnter(ctx, held.onReady, held.onForget, null, refuseOperator);
  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setErr("");
    const flow = beginUnlock(); // as at the unlock card: the held session is this act's own
    try {
      let known: Uint8Array | null;
      try {
        known = knownIdentity(held.session.email)(held.session.userId);
      } catch {
        setErr(IDENTITY_FAULT);
        return;
      }
      const uid = held.session.userId;
      let keys: AccountKeysV2 | null;
      let pending: SessionKeys[];
      if (mode === "restored_copy" || restoreStopped(uid)) {
        // A stopped copy (the card read its stop, or the localStorage mark says so) is read as it is: an open-time failure
        // of the browser's store deletes nothing here, and is said as that.
        const c = await copyAsItIs(uid);
        if (c.kind === "unreadable") {
          setErr(OFFLINE_COPY_UNREADABLE);
          return;
        }
        keys = c.kind === "read" ? c.keys : null;
        pending = c.kind === "read" ? pendingKeysOf(c.pending) : [];
      } else {
        keys = await cachedAccountKeys(uid);
        pending = await cachedPendingWraps(uid);
      }
      const copy = await openFromCopy({ keys, pending, pins: ctx.pins, origin: ctx.origin, userId: uid, password, knownIdentityPub: known });
      if (copy.kind === "operator") {
        // The stored card names this account as the operator: refused before anything opened, and ended as the vault's
        // entry ends that refusal on this card (a stopped copy says it in its own error place).
        endOperator(ctx, held.onForget, refuseOperator, { flow });
        return;
      }
      if (copy.kind === "opened") {
        await enter({ opened: copy.opened, keys: copy.keys, wrap: copy.wrap, pending: copy.pending, email: held.session.email, pin: copy.pin, cardNotice: null, mode, flow });
        return;
      }
      setErr(copy.kind === "wrong_password" ? WRONG_PASSWORD : copy.kind === "identity_fault" ? IDENTITY_FAULT : copy.kind === "no_copy" ? FORKED_NO_COPY : copy.kind === "kdf_refused" ? KDF_NOT_USABLE : refusalText(copy.error));
    } finally {
      setBusy(false);
      setPassword(""); // after a refusal the typed password is not left in its field
    }
  };
  const ended = mode === "ended_copy";
  // The operator account (the stored card names it, or this form refused it): the read line in that account's words, and
  // neither the password field nor the open press. The operator line stands in their place in the form's own ink, once:
  // not where this form's refusal says it in its error place, nor under a card notice that says it.
  const refused = err === OPERATOR_NOT_ON_WEB;
  if (operator || refused) {
    return (
      <form onSubmit={submit}>
        <p>{FORKED_COPY_READ_OPERATOR}</p>
        {refused ? <Msg kind="err">{err}</Msg> : !lineAbove && <p>{OPERATOR_NOT_ON_WEB}</p>}
      </form>
    );
  }
  return (
    <form onSubmit={submit}>
      <p>{ended ? ENDED_COPY_READ : FORKED_COPY_READ}</p>
      {err && <Msg kind="err">{err}</Msg>}
      <Field label="Master password">
        <input type="password" autoComplete="off" value={password} onChange={(e) => setPassword(e.target.value)} />
      </Field>
      <button className={ended ? "secondary" : "primary"} disabled={busy || !password}>{busy ? <Busy>Unsealing…</Busy> : ended ? ENDED_COPY_OPEN : FORKED_COPY_OPEN}</button>
    </form>
  );
}

// ---- The first screen (§12.2) ------------------------------------------------------------------------------

type Screen = "home" | "signin" | "signup" | "forgot";

export function FreshStart({ ctx, policy, policyError, policyErrorMessage, onRetryPolicy, onReady, onForget, pin, cardNotice, knownEmail }: Props & { pin: WebPin; cardNotice: CardStatus | null }) {
  const [screen, setScreen] = useState<Screen>("home");
  // Once the account exists (sign-up registered, or a recovery committed) the kit must be confirmed before the
  // vault opens (§10): there is no Back to the first screen from there, which would leave the kit unconfirmed.
  const [committed, setCommitted] = useState(false);
  const create = canCreateAccount(policy);
  const line = cardNoticeText(cardNotice);
  const back = <button type="button" className="link" onClick={() => setScreen("home")}>Back</button>;
  const { origin } = instanceLabel(pin);
  return (
    <>
      <p className="muted" style={{ textAlign: "center" }}>{shownName(pin)} · {origin}</p>
      {line && <Msg kind="info">{line}</Msg>}
      {screen === "home" && (
        <div className="stack">
          {/* A profile the server signed out still knows its account: signing in to it comes first, and is the primary. */}
          {knownEmail !== undefined && <button className="primary" onClick={() => setScreen("signin")}>{SIGN_IN}</button>}
          {create !== "hidden" && (
            <button className={knownEmail !== undefined ? "secondary" : "primary"} disabled={create === "full"} onClick={() => setScreen("signup")}>
              {create === "full" ? SIGNUP_FULL : CREATE_ACCOUNT_HERE}
            </button>
          )}
          {knownEmail === undefined && <button className={create === "hidden" ? "primary" : "secondary"} onClick={() => setScreen("signin")}>{SIGN_IN}</button>}
          <p className="muted">{USE_THE_APP}</p>
          {policyError && (
            <Msg kind="err">
              {policyErrorMessage ?? POLICY_UNAVAILABLE} <button className="link" onClick={() => void onRetryPolicy()}>Try again</button>
            </Msg>
          )}
        </div>
      )}
      {screen === "signin" && (
        <>
          <SignIn ctx={ctx} pin={pin} cardNotice={cardNotice} onReady={onReady} onForget={onForget} initialEmail={knownEmail} />
          <button type="button" className="link" onClick={() => setScreen("forgot")}>{SIGN_IN_FORGOT}</button>
          {back}
        </>
      )}
      {screen === "signup" && (
        <>
          {policy ? <SignUp ctx={ctx} policy={policy} pin={pin} cardNotice={cardNotice} onReady={onReady} onForget={onForget} onCommitted={setCommitted} /> : <Msg kind="err">{policyErrorMessage ?? POLICY_UNAVAILABLE}</Msg>}
          {!committed && back}
        </>
      )}
      {screen === "forgot" && (
        <>
          {policy ? <KitRecover ctx={ctx} policy={policy} pin={pin} cardNotice={cardNotice} onReady={onReady} onForget={onForget} onCommitted={setCommitted} /> : <Msg kind="err">{policyErrorMessage ?? POLICY_UNAVAILABLE}</Msg>}
          {!committed && back}
        </>
      )}
    </>
  );
}

// ---- The kit gate (ui/KitCard.tsx KitGate) --------------------------------------------------------------------

/** The flows whose server session a way out has asked to end: the one guard each flow carries, whichever road ends it. */
const flowsEnded = new WeakSet<SignInFlow>();

/** Ends [flow]'s own server session (tabsession.ts abandonSignIn) once per flow: a second way out of it asks nothing. */
function abandonSignIn(client: WebContext["client"], flow: SignInFlow | null): ReturnType<typeof endFlowSession> {
  if (flow !== null) {
    if (flowsEnded.has(flow)) return null;
    flowsEnded.add(flow);
  }
  return endFlowSession(client, flow);
}

/** The kit gate before a session is kept: a timeout also revokes the session, which App's sign-out cannot reach yet. */
function EntryKitGate({ ctx, flow, onTimeout, ...rest }: Omit<Parameters<typeof KitGate>[0], "wire" | "describe"> & { ctx: WebContext; flow: SignInFlow | null }) {
  return (
    <KitGate
      {...rest}
      wire={ctx.wire}
      describe={(e) => kitAtSignInText(e)}
      onTimeout={() => {
        void abandonSignIn(ctx.client, flow);
        onTimeout();
      }}
    />
  );
}

/** Kit capture for an account whose kit was never confirmed: a fresh kit over this session (the rule is asked inside). */
async function rotateFor(ctx: WebContext, opened: OpenedAccount, email: string, password: string, wrap: SessionKeys): Promise<FreshKit> {
  const account = emailNorm(email);
  if (account === null) throw new Error("invalid_email");
  const p = await captureProver(ctx.pins, { origin: ctx.origin, account }, password, opened, wrap);
  return rotateKit(ctx.wire, opened, p);
}

/**
 * The first kit of a capture at sign-in or unlock: the password proved once, the hold takes a copy of its sign secret
 * (for a second rotation without the password) and the password until the entry; the rotation zeroes its own key.
 */
async function captureFor(ctx: WebContext, opened: OpenedAccount, email: string, password: string, wrap: SessionKeys): Promise<{ kit: FreshKit; hold: KitCaptureHold }> {
  const account = emailNorm(email);
  if (account === null) throw new Error("invalid_email");
  // The hold stands before the derivation starts, so an end that lands during it is caught: the copy of the secret is
  // taken into it once derived, and refused (zeroed, no kit made) when the hold has ended meanwhile.
  const hold = new KitCaptureHold(password, new Uint8Array(64), opened.userId, ctx.origin);
  let p: Awaited<ReturnType<typeof captureProver>>;
  try {
    p = await captureProver(ctx.pins, { origin: ctx.origin, account }, password, opened, wrap);
  } catch (e) {
    hold.end("abandon");
    throw e;
  }
  if (!hold.take(p.signSecret)) {
    p.signSecret.fill(0);
    hold.end("abandon");
    throw new CaptureEndedError();
  }
  try {
    return { kit: await rotateKit(ctx.wire, opened, p), hold };
  } catch (e) {
    hold.end("abandon");
    throw e;
  }
}

/**
 * The hold of a sign-up or a kit recovery from its first secret, made before the registration or the commit is sent (no
 * sign copy, no account named yet: the step rotates from the typed password). [onEnd] is told any end but the entry.
 * [keep] once the answer's keys went on under the hold; otherwise [close], at the end of the send, removes [onEnd] and
 * ends the hold at "abandon" (a refusal keeps the typed password in the form for the next try).
 */
function requestHold(password: string, origin: string, onEnd: () => void): { hold: KitCaptureHold; keep: () => void; close: () => void } {
  const hold = new KitCaptureHold(password, new Uint8Array(0), "", origin);
  const off = hold.onEnd((event) => {
    if (event !== "used") onEnd();
  });
  let kept = false;
  return {
    hold,
    keep: () => {
      kept = true;
    },
    close: () => {
      if (kept) return;
      off();
      hold.end("abandon");
    },
  };
}
type RequestHold = ReturnType<typeof requestHold>;

/** True while the component is mounted (set again by StrictMode's second mount), for work that lands after an await. */
function useMountedRef(): { readonly current: boolean } {
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  return mounted;
}

/**
 * The end of a kit gate's hold before a session is kept (a capture's gate, the sign-up's and the kit recovery's kit step),
 * when it comes and whether or not the gate is still on the page (a lock from another tab or a sign-out leaves the screen
 * where it is; an entry that threw; the gate's own abandon): at any end but the entry ("used", the keys are then the
 * session's) every kit the gate made in turn is filled with zeros and [onWipe] runs, once. Leaving the gate any other way
 * (back, or the screen going) ends the hold at "abandon". The gate counts as gone at once in the cleanup, so a confirm
 * that comes back after it does not enter; StrictMode's rehearsal unmount mounts again in the same pass, so the hold's end
 * waits one microtask and is skipped when the gate is mounted again. Hands back [made], which keeps a kit made in turn
 * (one made after the end is zeroed at once, never shown), and [mayEnter], true while the hold stands and the gate is on
 * the page.
 */
function useHoldEnd(hold: KitCaptureHold, onWipe: () => void): { made: (kit: FreshKit) => FreshKit; mayEnter: () => boolean } {
  // Read when the end comes: the gate's own wipe as last drawn, and every kit it made in turn.
  const wipe = useRef(onWipe);
  wipe.current = onWipe;
  const kits = useRef<FreshKit[]>([]);
  const wiped = useRef(false);
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    const off = hold.onEnd((event) => {
      if (event === "used" || wiped.current) return;
      wiped.current = true;
      for (const k of kits.current) k.secret.fill(0);
      wipe.current();
    });
    return () => {
      mounted.current = false;
      // Gone for good: the end tells the listener (an entry still running keeps it, to wipe should it throw).
      queueMicrotask(() => {
        if (mounted.current) off();
        else hold.end("abandon");
      });
    };
  }, [hold]);
  return {
    made: (kit) => {
      kits.current.push(kit);
      if (wiped.current) kit.secret.fill(0);
      return kit;
    },
    mayEnter: () => hold.ended === null && mounted.current,
  };
}

/** The kit gate of a capture: a second rotation is proved from the hold; the hold ends when the gate goes, however it goes. */
export function CaptureGate({ ctx, capture, enter, onForget, onGone }: { ctx: WebContext; capture: Capture; enter: ReturnType<typeof useEnter>; onForget: (notice?: string) => void; onGone: () => void }) {
  const { hold } = capture;
  // At the hold's end (useHoldEnd) the opened keys and the kit secret are filled with zeros and the screen drops the
  // capture, which takes the gate away and brings back the form it came from.
  const { made, mayEnter } = useHoldEnd(hold, () => {
    wipeOpened(capture.opened);
    capture.kit.secret.fill(0);
    // On the sign-in road the form comes back with no session kept: the session the sign-in made at the server is
    // ended, as at every other way out of the sign-in (once per flow). The unlock road keeps its held session.
    if (capture.flow.kind === "sign_in") void abandonSignIn(ctx.client, capture.flow);
    onGone();
  });
  return (
    <EntryKitGate
      ctx={ctx}
      flow={capture.flow}
      kit={capture.kit}
      email={capture.email}
      pin={capture.pin}
      opened={capture.opened}
      rotate={() => {
        const account = emailNorm(capture.email);
        if (account === null) return Promise.reject(new Error("invalid_email"));
        return rotateKit(ctx.wire, capture.opened, hold.prover(ctx.pins, { origin: ctx.origin, account })).then(made);
      }}
      onDone={() => {
        // A lock, a sign-out or the gate leaving the page while the confirm was in flight: nothing enters the vault
        // after an end (its keys are zeros by then) or once the gate is gone (its end may still wait a microtask).
        if (!mayEnter()) return;
        // An entry that threw ends the hold at "abandon": the end above wipes the keys and takes the gate away. The entry
        // is handed back, so the retry view's idle limit stays off while it runs.
        return hold
          .enter((password, handOver, signal) =>
            enter({ opened: capture.opened, keys: capture.keys, wrap: capture.wrap, email: capture.email, pin: capture.pin, cardNotice: capture.cardNotice, ...(capture.copySealedElsewhere === true ? { copySealedElsewhere: true } : {}), flow: capture.flow, handOver, signal, ...(password !== null ? { password } : {}) }),
          )
          .catch(() => {});
      }}
      // The confirm's retry view holds the keys too: it leaves at the kit card's own idle limit.
      retryIdle
      onTimeout={() => {
        // The notice goes out first, so the form never comes back without it; the end then wipes and drops the capture.
        onForget(KIT_TIMEOUT_NOTICE);
        hold.end("abandon");
        wipeOpened(capture.opened);
      }}
    />
  );
}

/** The kit step of a sign-up or a kit recovery, with the hold made when the step showed. */
interface KitStep {
  opened: OpenedAccount;
  keys: { kdfSalt: string };
  wrap: SessionKeys;
  kit: FreshKit;
  pin: WebPin;
  /**
   * No sign copy (the step rotates from the typed password); made before the registration or the commit was sent (so it
   * names no account: its prover is never asked), it ends at a lock, a sign-out, the entry or the step going.
   */
  hold: KitCaptureHold;
}

/**
 * The kit step of a sign-up or a kit recovery, on the same hold-and-end path as a capture's gate (useHoldEnd): at any end
 * but the entry the opened keys, the kit secret and every kit made are filled with zeros, the typed password is dropped,
 * the flow's own session is ended (once per flow) and the screen goes back to its first step. The entry gives the keys
 * only through the hold's hand-over: a lock or a sign-out before it opens no vault and leaves no session record.
 */
function StepKitGate({ ctx, step, email, shownEmail, flow, cardNotice, rotate, enter, onForget, dropPassword, onGone }: {
  ctx: WebContext;
  step: KitStep;
  email: string;
  shownEmail: string;
  flow: SignInFlow | null;
  cardNotice: CardStatus | null;
  rotate: () => Promise<FreshKit>;
  enter: ReturnType<typeof useEnter>;
  onForget: (notice?: string) => void;
  dropPassword: () => void;
  onGone: () => void;
}) {
  const { hold } = step;
  const { made, mayEnter } = useHoldEnd(hold, () => {
    wipeOpened(step.opened);
    step.kit.secret.fill(0);
    dropPassword();
    void abandonSignIn(ctx.client, flow);
    onGone();
  });
  return (
    <EntryKitGate
      ctx={ctx}
      flow={flow}
      kit={step.kit}
      email={shownEmail}
      pin={step.pin}
      opened={step.opened}
      rotate={() => rotate().then(made)}
      onDone={() => {
        if (!mayEnter()) return;
        dropPassword();
        // The typed password is not handed to the entry here (no quiet re-key at a sign-up or a kit recovery).
        return hold.enter((_typed, handOver, signal) => enter({ opened: step.opened, keys: step.keys, wrap: step.wrap, email, pin: step.pin, cardNotice, flow, handOver, signal })).catch(() => {});
      }}
      // The confirm's retry view holds the keys, the kit and the typed password too: it leaves at the same idle limit.
      retryIdle
      onTimeout={() => {
        onForget(KIT_TIMEOUT_NOTICE);
        hold.end("abandon");
        wipeOpened(step.opened);
      }}
    />
  );
}

export interface Capture {
  opened: OpenedAccount;
  keys: { kdfSalt: string; kdfParams: ClientPolicyV2["kdfParams"] };
  wrap: SessionKeys;
  email: string;
  pin: WebPin;
  cardNotice: CardStatus | null;
  kit: FreshKit;
  /** The copy of the sign secret for a second rotation, and the typed password until the entry has finished. */
  hold: KitCaptureHold;
  /** A sign-in over a copy of the same account that the typed password does not open (onboardflow `copySealedElsewhere`). */
  copySealedElsewhere?: boolean;
  /** The sign-in or unlock this capture belongs to: its way out ends that flow's own session alone. */
  flow: SignInFlow;
}

/**
 * A sign-in whose entry a lock or a sign-out stopped (its keys never given) leaves no record of its session: the record
 * that entry saved (opensession.ts enterVault) goes, and the one held before it, if any, comes back without a pair (that
 * pair was replaced by the sign-in). A record of another account, or none at all (a sign-out removed it), is left as it is,
 * and so is a record that is still the one held before.
 */
function putRecordBack(before: Session | null, userId: string): void {
  const now = loadSession();
  if (now === null || now.userId !== userId || JSON.stringify(now) === JSON.stringify(before)) return;
  if (before === null || before.userId !== userId) clearSession();
  else saveSession({ ...before, tokens: null });
}

/**
 * The operator account's end on the web, wherever the newest verified card is found to name it: at the vault's entry
 * (the account was opened, and its keys are wiped here), or before a copy this browser holds is opened (openFromCopy's
 * `operator`: nothing was opened). The held sign-in, where there is one, is ended at the server by its own token, and App
 * ends this browser's hold with the operator line, as the unlock card ends that refusal. [refuseOperator]: a caller that
 * opens a copy stopped after a jump of the server's counter, or the sign-in form's way into such a copy, says the refusal
 * in its own form instead: nothing is sent and nothing is handed to App, so the copy, its marks and the person's own way
 * out stay.
 */
function endOperator(ctx: WebContext, onForget: (notice?: string) => void, refuseOperator: ((line: string) => void) | undefined, c: { opened?: OpenedAccount; flow: SignInFlow | null }): void {
  if (refuseOperator !== undefined) {
    if (c.opened !== undefined) wipeOpened(c.opened);
    refuseOperator(OPERATOR_NOT_ON_WEB);
    return;
  }
  if (c.opened !== undefined) wipeOpened(c.opened);
  void abandonSignIn(ctx.client, c.flow);
  onForget(OPERATOR_NOT_ON_WEB);
}

/** [how]: how the session is made (§8.5, the one-tap contact list); null for the unlock of a held session. */
/**
 * Design §12.2 rule 7: when the verified card names this account as the operator (a handover made this member the
 * operator), the keys are wiped, the session revoked and the browser signed out with the operator sentence; the
 * session-role check at sign-in cannot see this, and an unlock of a held session carries no role. [refuseOperator]: a
 * caller that opens a copy stopped after a jump of the server's counter says that refusal in its own form instead: the
 * keys are wiped, nothing is sent and nothing is handed to App, so the copy, its marks and the person's own way out stay.
 */
export function useEnter(ctx: WebContext, onReady: Ready, onForget: (notice?: string) => void, how: SessionHow | null = null, refuseOperator?: (line: string) => void) {
  return useCallback(
    async (c: { opened: OpenedAccount; keys: { kdfSalt: string }; wrap: SessionKeys; pending?: readonly SessionKeys[]; email: string; pin: WebPin; cardNotice: CardStatus | null; mode?: "online" | "offline" | "forked_copy" | "ended_copy" | "restored_copy"; password?: string; serverKeysNotKnown?: boolean; copySealedElsewhere?: boolean; flow: SignInFlow | null; handOver?: () => boolean; signal?: AbortSignal }) => {
      let r: Awaited<ReturnType<typeof enterVault>>;
      // A capture's entry on the sign-in road: the session record as it stood before the entry wrote its own.
      const recordBefore = c.handOver !== undefined && c.flow?.kind === "sign_in" ? { held: loadSession() } : null;
      try {
        // [password]: only a full-password unlock that reached the server hands it in, for the quiet re-key (spec 01 §7).
        r = await enterVault(ctx, { opened: c.opened, keys: c.keys, wrap: c.wrap, pendingWraps: c.pending, email: c.email, pin: c.pin, cardNotice: c.cardNotice, how, mode: c.mode, ...(c.serverKeysNotKnown === true ? { serverKeysNotKnown: true } : {}), ...(c.copySealedElsewhere === true ? { copySealedElsewhere: true } : {}), ...(c.signal !== undefined ? { signal: c.signal } : {}), ...(c.mode === undefined || c.mode === "online" ? { password: c.password } : {}) });
      } catch (e) {
        if (!(e instanceof OperatorAccountError)) throw e;
        endOperator(ctx, onForget, refuseOperator, c);
        return;
      }
      // A kit capture's entry asks its hold last: any end that landed while the vault was being entered (a sign-out, a
      // lock, Back or the screen going; it also stopped the entry at its next safe point, [signal]) means the keys are
      // never given to the app; the store is closed and its keys and the opened ones are zeroed.
      if (c.handOver !== undefined && !c.handOver()) {
        void wipeAtLock(r.store, r.account, c.opened);
        if (recordBefore !== null) putRecordBack(recordBefore.held, c.opened.userId);
        return;
      }
      onReady(r.account, r.store, r.meta);
    },
    [ctx, onReady, onForget, how, refuseOperator],
  );
}

// ---- Sign in -----------------------------------------------------------------------------------------------

/**
 * Email and master password (§8.5, spec 03 §2). The two-step code is asked on the same screen after the server
 * says `totp_required`, without asking for the password again; the password rule is asked again before the retry
 * (inside signIn). `link_required` says the account allows only linked devices, which the web cannot be.
 */
function SignIn({ ctx, pin, cardNotice, onReady, onForget, lockedEmail, initialEmail }: { ctx: WebContext; pin: WebPin; cardNotice: CardStatus | null; onReady: Ready; onForget: (notice?: string) => void; lockedEmail?: string; initialEmail?: string }) {
  const [email, setEmail] = useState(lockedEmail ?? initialEmail ?? "");
  const [password, setPassword] = useState("");
  const [totp, setTotp] = useState("");
  const [needTotp, setNeedTotp] = useState(false);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [errTitle, setErrTitle] = useState("");
  const [capture, setCapture] = useState<Capture | null>(null);
  // The offer to forget the earlier account under this address, under a refusal that is this browser's own record of it.
  const [earlier, setEarlier] = useState<EarlierOffer | null>(null);
  const [forgotLine, setForgotLine] = useState("");
  const enter = useEnter(ctx, onReady, onForget, "password");
  // The way into a stopped copy below makes no session at the server: it enters as the held copy's unlock does, and
  // says an operator's account in this form's error place.
  const enterCopy = useEnter(ctx, onReady, onForget, null, setErr);
  const { name, origin } = instanceLabel(pin);
  // One record per form (tabsession.ts signInForm): what its first submit found to replace stays named at the next ones.
  const form = useRef(signInForm(ctx.client, tokensKeptAcrossLock));
  // The keys a request for the two-step code held, for the retry with the code: zeroed when the form starts again or the
  // screen goes (a retry spends them itself).
  const twoStep = useRef<TwoStepHold | null>(null);
  useEffect(
    () => () => {
      twoStep.current?.drop();
      twoStep.current = null;
    },
    [],
  );
  const mounted = useMountedRef();

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setErr("");
    setErrTitle("");
    // Every new try takes the offer away; a refusal of the same kind raises it again.
    setEarlier(null);
    setForgotLine("");
    // Only the server's ask for the two-step code keeps the typed password (the code is asked without it, §8.5). After
    // any refusal it is not left in its field: the form starts again from the password (a two-step code included).
    let keepPassword = false;
    try {
      // A copy stopped after a jump of the server's counter (vault/restorestop.ts) asks this server nothing. Where this
      // browser's own record binds the typed address to an account whose copy here is stopped and holds its keys, the
      // typed password opens that copy as the held copy's unlock does, before anything is sent: no prelogin, no login.
      // The vault then opens read-only as the stopped copy, and its records name the account, so that its person's
      // sign-out ends the stop. Where no record binds the address, or the copy holds no keys, the sign-in goes on below.
      // The copy is read as it is: an open-time failure of the browser's store deletes nothing here. A copy that cannot be
      // read is a stopped one only where this browser's localStorage mark says the account is stopped; then nothing is
      // sent. Otherwise the sign-in goes on below, as for a copy without a stop.
      const uid = boundAccountAt(email);
      // Where that record binds the address to the account the card this browser stores names as the operator, the form
      // refuses at once, in its own operator form: nothing is derived from the password, nothing is read or sent.
      if (uid !== null && storedCardNamesOperator(ctx.pins, ctx.origin, uid)) {
        // The keys a request for the two-step code held go too.
        twoStep.current?.drop();
        twoStep.current = null;
        setErr(OPERATOR_NOT_ON_WEB);
        return;
      }
      const held = uid === null ? null : await copyAsItIs(uid);
      if (uid !== null && held?.kind === "unreadable" && restoreStopped(uid)) {
        setErr(OFFLINE_COPY_UNREADABLE);
        return;
      }
      if (uid !== null && (restoreStopped(uid) || (held?.kind === "read" && held.stop !== null))) {
        const keys = held?.kind === "read" ? held.keys : null;
        if (keys !== null && held?.kind === "read") {
          let known: Uint8Array | null;
          try {
            known = knownIdentity(email)(uid);
          } catch {
            setErr(IDENTITY_FAULT);
            return;
          }
          const copy = await openFromCopy({ keys, pending: pendingKeysOf(held.pending), pins: ctx.pins, origin: ctx.origin, userId: uid, password, knownIdentityPub: known });
          if (copy.kind === "operator") {
            // The stored card names this account as the operator: refused before anything opened, and said in this
            // form's error place as this way in says it at the vault's entry (enterCopy). No session was made here.
            endOperator(ctx, onForget, setErr, { flow: null });
            return;
          }
          if (copy.kind === "opened") {
            await enterCopy({ opened: copy.opened, keys: copy.keys, wrap: copy.wrap, pending: copy.pending, email, pin: copy.pin, cardNotice: null, mode: "offline", flow: null });
            return;
          }
          if (copy.kind !== "no_copy") {
            setErr(copy.kind === "wrong_password" ? WRONG_PASSWORD : copy.kind === "identity_fault" ? IDENTITY_FAULT : copy.kind === "kdf_refused" ? KDF_NOT_USABLE : refusalText(copy.error));
            return;
          }
        }
      }
      // The session this sign-in replaces (this tab's own pair only), named at every submit of this form, the one after a
      // request for the two-step code or a wrong password included; and the flow's own record: a way out ends only the
      // pair this submit's own login installed (tabsession.ts). The flow names the account the typed address is bound to
      // here: where that account's copy is stopped, the prelogin and the login go, and nothing else but the keys' read
      // and the session's own end (opensession.ts).
      nameTypedAddress(ctx.client, { road: "sign_in", typed: uid });
      const { flow, replaces } = form.current.submit();
      // A hold past its time limit was zeroed by its timer: the code's sign-in then derives again from the typed password.
      const hold = needTotp && twoStep.current?.held === true ? twoStep.current : null;
      if (hold === null) twoStep.current?.drop();
      twoStep.current = null;
      const r = await signIn({
        replaces,
        wire: ctx.wire,
        pins: ctx.pins,
        origin: ctx.origin,
        email,
        password,
        deviceName: deviceName(),
        totp: needTotp ? totp.trim() : undefined,
        ...(hold !== null ? { twoStep: hold } : {}),
        session: null,
        knownIdentityPub: knownIdentity(email),
        // Spec 01 §7: a copy this browser holds of the answered account is compared with before anything is written over it.
        heldCopy: (userId) => copyAtUnlock(userId),
        installed: flow.installed,
        // The account the address is bound to here: refused there too, after each await before the derivation.
        typed: uid,
      });
      switch (r.kind) {
        case "opened": {
          const keys = r.session.accountKeys;
          const copySealedElsewhere = r.copySealedElsewhere === true;
          if (kitOwedAtEntry(keys.recoveryConfirmed, { userId: r.opened.userId, origin: ctx.origin }, Date.now())) {
            try {
              const c = await captureWhileMounted(captureFor(ctx, r.opened, email, password, r.wrap), () => mounted.current);
              if (c === null) {
                wipeOpened(r.opened);
                void abandonSignIn(ctx.client, flow);
                return;
              }
              const { kit, hold } = c;
              setCapture({ opened: r.opened, keys, wrap: r.wrap, email, pin: r.pin, cardNotice: r.notice, kit, hold, copySealedElsewhere, flow });
            } catch (e) {
              wipeOpened(r.opened);
              void abandonSignIn(ctx.client, flow);
              setErr(kitAtSignInText(e)); // a sign-in, or an unlock of the served keys: never marked
            }
            return;
          }
          await enter({ opened: r.opened, keys, wrap: r.wrap, email, pin: r.pin, cardNotice: r.notice, password, copySealedElsewhere, flow });
          return;
        }
        case "keys_not_this_account":
          // Nothing was written over the copy or its waiting wraps; no session is kept.
          void abandonSignIn(ctx.client, flow);
          setErr(SIGN_IN_KEYS_NOT_THIS_ACCOUNT);
          return;
        case "totp_required":
          keepPassword = true;
          twoStep.current = r.twoStep;
          setNeedTotp(true);
          return;
        case "kdf_refused":
          void abandonSignIn(ctx.client, flow);
          setErr(KDF_NOT_USABLE);
          return;
        case "answer_refused": {
          // The server took this sign-in: the session its answer carried is ended BEFORE the refusal is said, and the line
          // says whether that end was confirmed.
          const ended = (await abandonSignIn(ctx.client, flow)) === true;
          setErr(signInAnswerRefusedText(r.reason, ended));
          return;
        }
        case "invalid_credentials":
          setErr(needTotp ? "Wrong email, master password, or one-time code." : "Wrong email or master password.");
          return;
        case "link_required":
          setErrTitle(LINK_REQUIRED_WEB_TITLE);
          setErr(fill(LINK_REQUIRED_WEB, email.trim() || "This account"));
          return;
        case "server_moved":
          // The server's moved answer: never a wrong password, and no session was issued. Where a verified card names
          // the new address, the card's moved line says it (the web cannot follow); otherwise the line that names none.
          setErr(r.to !== null ? fill(CARD_MOVED_WEB, r.to) : SIGN_IN_SERVER_MOVED_UNCONFIRMED);
          return;
        case "operator":
          void abandonSignIn(ctx.client, flow);
          setErr(OPERATOR_NOT_ON_WEB);
          return;
        case "identity_fault": {
          void abandonSignIn(ctx.client, flow);
          // With the offer, its own refusal line stands alone; the identity fault's plate only where nothing is offered.
          const f = identityRefusal(email, r.reason, r.servedUserId);
          setErr(f.err);
          setEarlier(f.offer);
          return;
        }
        case "pin":
        case "password_rule":
          setErr(stoppedBeforeSendingText(r, "sign_in"));
          return;
        case "refused":
        case "failed":
          void abandonSignIn(ctx.client, flow);
          setErr(signInRefusalText(r.error));
          return;
      }
    } finally {
      setBusy(false);
      if (!keepPassword) {
        setPassword("");
        setTotp("");
        setNeedTotp(false);
        twoStep.current?.drop();
        twoStep.current = null;
      }
    }
  };

  if (capture) return <CaptureGate ctx={ctx} capture={capture} enter={enter} onForget={onForget} onGone={() => setCapture(null)} />;

  const shownEmail = email.trim() || "your account";
  return (
    <>
    <form onSubmit={submit}>
      {/* The 2026-11-16 walk: with the server gone the notice and the failed sign-in said the same sentence twice. */}
      {cardNoticeText(cardNotice) && lockedEmail && cardNoticeText(cardNotice) !== err && <Msg kind="info">{cardNoticeText(cardNotice)}</Msg>}
      {err && <Msg kind="err">{errTitle && <><strong>{errTitle}</strong><br /></>}{err}</Msg>}
      {forgotLine && <Msg kind="info">{forgotLine}</Msg>}
      <Announcer text={busy ? UNSEALING_NOTICE : ""} />
      <Field label="Email">
        <input type="email" autoComplete="username" value={email} disabled={!!lockedEmail || needTotp} autoFocus={!lockedEmail} onChange={(e) => { setEmail(e.target.value); setEarlier(null); }} />
      </Field>
      <Field label={fill(MASTER_PASSWORD_FOR, shownEmail, shownName(pin), origin)} prompt>
        <input type="password" autoComplete="current-password" value={password} disabled={needTotp} autoFocus={!!lockedEmail} onChange={(e) => setPassword(e.target.value)} />
      </Field>
      {needTotp && (
        <Field label="One-time code">
          <input inputMode="numeric" autoComplete="one-time-code" value={totp} autoFocus onChange={(e) => setTotp(e.target.value)} />
        </Field>
      )}
      <button className="primary" disabled={busy || !email || !password || (needTotp && !totp.trim())}>{busy ? <Busy>Unsealing…</Busy> : SIGN_IN}</button>
    </form>
    {earlier && <EarlierAccountOffer offer={earlier} server={shownName(pin)} onKeep={() => setEarlier(null)} onDone={(l) => { setEarlier(null); setErr(""); setForgotLine(l); }} />}
    </>
  );
}

// ---- Unlock a session this browser holds ----------------------------------------------------------------

/**
 * The held session of the account this browser's stored card names as the operator, ended once when its unlock card is
 * first drawn with the pair: the web has no use for that session (the account opens in no browser), and a live token
 * left here is one a later served page could use. Its own refresh token ends it at the server (`end-session`, the call
 * the operator refusal ends it with), best effort, and nothing else is sent. The pair goes from this tab and from the
 * session record, so the card drawn again (a reload) holds no pair and ends nothing.
 */
function endOperatorHold(client: WebContext["client"]): void {
  void lockTabTokens(client, { flush: null, flushWaitMs: 0, revoke: true });
}

/**
 * The card of a session this browser holds, with its pair or without, for the account this browser's stored card names
 * as the operator: that account opens in no browser, so neither an unlock nor a sign-in is offered. The operator line
 * stands in their place, in the card's own ink, once (not under a notice that says it), and Sign out asks in that
 * account's own words. No count is said on the card: each way that removes the changes says it first.
 */
function OperatorHeldCard({ session, onForget }: { session: Session; onForget: (notice?: string) => void }) {
  const lineAbove = useContext(OperatorLineAbove);
  return (
    <>
      {!lineAbove && <p>{OPERATOR_NOT_ON_WEB}</p>}
      <OperatorCard.Provider value={true}>
        <SignOutLink userId={session.userId} onSignOut={() => onForget()} />
      </OperatorCard.Provider>
    </>
  );
}

function Unlock({ ctx, policy, pin, cardNotice, session, onReady, onForget, onSessionEnded, endedByBrowser = false }: { ctx: WebContext; policy: ClientPolicyV2 | null; pin: WebPin; cardNotice: CardStatus | null; session: Session; onReady: Ready; onForget: (notice?: string) => void; onSessionEnded: () => void; endedByBrowser?: boolean }) {
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [capture, setCapture] = useState<Capture | null>(null);
  /** Spec 01 §7: the server's keys could not be compared with anything this browser holds; a sign-in is offered. */
  const [notKnown, setNotKnown] = useState(false);
  const [signInInstead, setSignInInstead] = useState(false);
  // The address is bound here to another account than this kept session's: the offer to forget that earlier account.
  const [earlier, setEarlier] = useState<EarlierOffer | null>(null);
  const [forgotLine, setForgotLine] = useState("");
  // The stopped copy's opening refused the operator account (it read the stored card): the card is then that account's.
  const [copyRefusedOperator, setCopyRefusedOperator] = useState(false);
  const lineAbove = useContext(OperatorLineAbove);
  const enter = useEnter(ctx, onReady, onForget);
  const mounted = useMountedRef();
  const { name, origin } = instanceLabel(pin);
  void policy;
  // Spec 05 T3, design 2026-07-13 §E.3.4: the unlock card says when this browser holds an offline copy of the account, so
  // a person on a borrowed computer can see it and remove it. The 2026-11-16 walk found the line rendered nowhere since the
  // sign-in screens were rewritten. Loaded from IndexedDB; null (no copy, a failed probe, still loading) shows nothing.
  const [copyStamp, setCopyStamp] = useState<CopyStamp | null>(null);
  useEffect(() => {
    let alive = true;
    void unlockCopyStamp(session.userId).then(
      (s) => alive && setCopyStamp(s),
      () => {},
    );
    return () => {
      alive = false;
    };
  }, [session.userId]);
  // A copy stopped after a jump of the server's counter (vault/restorestop.ts): known at render from the localStorage
  // mark, and from the copy's own mark, read once here (a copy found carrying it raises the localStorage mark again).
  // Until that read has answered, the unlock form's submit waits for it. The copy is read as it is, so the card's read
  // deletes nothing; a copy it cannot read (an open-time failure of the browser's store) is a stopped one only where the
  // localStorage mark says so, and otherwise the unlock goes on as for a copy without a stop.
  const [copyStopped, setCopyStopped] = useState(false);
  const stopRead = useRef<Promise<CopyStop>>(Promise.resolve("not_stopped"));
  useEffect(() => {
    let alive = true;
    const read = copyStopOf(session.userId);
    stopRead.current = read;
    void read.then((s) => {
      if (s === "stopped" && alive) setCopyStopped(true);
    });
    return () => {
      alive = false;
    };
  }, [session.userId]);
  const stopped = copyStopped || restoreStopped(session.userId);
  // The account this browser's own stored, verified card names as the operator (the settled pin, the card stored now, or
  // the stopped copy's refusal, which read that card): no browser opens that account, its copy here included. Read from
  // that card and never from a server's answer or App's notice, so no server can turn an account's card into this one,
  // and the card after the operator account's end holds after a reload, when App's notice of that end is gone.
  const operatorCard = copyRefusedOperator || storedCardNamesOperator(ctx.pins, ctx.origin, session.userId);
  // That account's unlock card with its pair (drawn below as OperatorHeldCard): its held session is ended once, when the
  // card is first drawn so, and only once the copy's own stop read has answered, since a stopped copy keeps its pair
  // until its own sign-out. Not under a capture, and not while an unlock of this card is under way (it ends its own).
  const holdEnded = useRef(false);
  const endsHold = operatorCard && !stopped && !endedByServer(session) && !!session.tokens && capture === null && !busy;
  useEffect(() => {
    if (!endsHold || holdEnded.current) return;
    holdEnded.current = true;
    void stopRead.current.then((s) => {
      if (s !== "stopped" && !restoreStopped(session.userId)) endOperatorHold(ctx.client);
    });
  }, [endsHold, ctx.client, session.userId]);

  if (stopped) {
    // The stopped copy asks this server nothing: no unlock and no sign-in are offered, and no card notice is said (the
    // gate refused the card's pin refresh, which would read as a server out of reach). Its copy opens read-only. For the
    // operator account (operatorCard) its copy opens nothing: the welcome and the stamp go, the stop's second line and
    // the form say so, and its Sign out asks in that account's own words.
    return (
      <>
        {!operatorCard && <p style={{ textAlign: "center" }}>Welcome back</p>}
        {!operatorCard && <OfflineCopyUnlockLine stamp={copyStamp} />}
        <RestoredStopLines operator={operatorCard} />
        <HeldCopyUnlock ctx={ctx} held={{ session, onReady, onForget }} mode="restored_copy" operator={operatorCard} onOperator={() => setCopyRefusedOperator(true)} />
        <OperatorCard.Provider value={operatorCard}>
          <SignOutLink userId={session.userId} onSignOut={() => onForget()} />
        </OperatorCard.Provider>
      </>
    );
  }

  if (endedByServer(session)) {
    // Design §4.4: the server ended this session and the offline copy stayed. Signing in again to the same account
    // here, under the pin, restores the session (its unsent changes are sent then); the copy opens read-only meanwhile.
    // "Sign out" is the person's own act, and deletes the copy (it asks first when changes are unsent).
    return (
      <>
        {/* For the operator account (operatorCard): no browser opens that account, its copy here included, so neither the */}
        {/* sign-in (its welcome, address, password and press) nor the copy (its stamp, read line and open) is offered, */}
        {/* and nothing says that a sign-in or the copy follows; the line, the count, what stays and Sign out remain, and */}
        {/* that Sign out asks in that account's own words. */}
        {!operatorCard && <p style={{ textAlign: "center" }}>Welcome back</p>}
        {!operatorCard && <OfflineCopyUnlockLine stamp={copyStamp} />}
        {/* Ended by this browser itself (App endByClient): the notice above says why, the count, and what stays. */}
        {/* A session this browser could not confirm in time ended here, not at the server: said as that end. */}
        {!operatorCard && <>{!endedByBrowser && <Msg kind="info">{session.endedUnconfirmed === true || endedUnconfirmed(session.userId) ? SESSION_NOT_CONFIRMED : SESSION_ENDED_HELD}</Msg>}</>}
        {/* The operator account's card says that account's line, once: not under a notice that says it (App's end). */}
        {operatorCard && !lineAbove && <Msg kind="info">{OPERATOR_NOT_ON_WEB}</Msg>}
        {!operatorCard && <SignIn ctx={ctx} pin={pin} cardNotice={cardNotice} onReady={onReady} onForget={onForget} lockedEmail={session.email} />}
        {!operatorCard && <HeldCopyUnlock ctx={ctx} held={{ session, onReady, onForget }} mode="ended_copy" />}
        <OperatorCard.Provider value={operatorCard}>
          <SignOutLink userId={session.userId} onSignOut={() => onForget()} sendFirst={UNSENT_SEND_FIRST_SIGN_IN} />
        </OperatorCard.Provider>
      </>
    );
  }

  if (!session.tokens || signInInstead) {
    // A browser without the offline copy keeps no token once locked: this is a full sign-in, the email fixed. And after
    // the server's keys could not be compared with anything here (spec 01 §7): the sign-in the unlock card offered.
    // Not for the operator account (operatorCard): no sign-in is offered, so nothing is derived or sent.
    if (operatorCard) return <OperatorHeldCard session={session} onForget={onForget} />;
    return (
      <>
        <p style={{ textAlign: "center" }}>Welcome back</p>
        <SignIn ctx={ctx} pin={pin} cardNotice={cardNotice} onReady={onReady} onForget={onForget} lockedEmail={session.email} />
        <SignOutLink userId={session.userId} onSignOut={() => onForget()} sendFirst={UNSENT_SEND_FIRST_SIGN_IN} />
      </>
    );
  }

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setErr("");
    setNotKnown(false);
    setEarlier(null);
    setForgotLine("");
    // The held session is the one this unlock opens: a way out the web must take ends it (abandonSignIn).
    const flow = beginUnlock();
    try {
      // A copy found carrying its stop sends nothing: the card turns into the stopped one instead.
      if ((await stopRead.current) === "stopped") {
        setCopyStopped(true);
        return;
      }
      // Read again now, not only at the card's draw: another tab may have stopped the copy meanwhile, in a browser whose
      // storage refused the mark that would have told this tab. Bounded as the start's read is: a read that does not come
      // back in time lets the unlock go on, as at the start.
      if ((await copyStopWithin(session.userId)) === "stopped") {
        setCopyStopped(true);
        return;
      }
      let known: Uint8Array | null;
      try {
        known = knownIdentity(session.email)(session.userId);
      } catch {
        // Offered only where the address names another account than this session's: this session's copy is never the
        // one a forgetting deletes. With the offer, its own refusal line stands alone; the plate only where none is made.
        const f = identityRefusal(session.email, SELF_IDENTITY_MISMATCH, session.userId);
        setErr(f.err);
        setEarlier(f.offer);
        return;
      }
      // Spec 01 §7: what this browser holds to compare the server's keys with (the offline copy's own keys and the wraps
      // pending beside it, no copy, or a copy it cannot read), so that a served wrap is never taken with no key compared.
      const r = await unlockSession({ wire: ctx.wire, pins: ctx.pins, origin: ctx.origin, userId: session.userId, password, knownIdentityPub: known, copy: await copyAtUnlock(session.userId) });
      switch (r.kind) {
        case "keys_differ":
          // Nothing here to compare the server's keys with: nothing is taken, the copy is left as it is, and a sign-in follows.
          setNotKnown(true);
          return;
        case "opened_from_copy":
          // "Leaves both": the vault opens from the copy, the session marked; no password is handed on (no re-key's proof).
          await enter({ opened: r.opened, keys: r.keys, wrap: r.wrap, pending: r.pending, email: session.email, pin: r.pin, cardNotice: r.notice, serverKeysNotKnown: true, flow });
          return;
        case "kdf_refused":
          setErr(KDF_NOT_USABLE);
          return;
        case "wrong_password_kdf_refused":
        case "change_not_stored":
          setErr(unlockRefusalText(r));
          return;
        case "opened":
          if (kitOwedAtEntry(r.keys.recoveryConfirmed, { userId: r.opened.userId, origin: ctx.origin }, Date.now())) {
            try {
              const c = await captureWhileMounted(captureFor(ctx, r.opened, session.email, password, r.wrap), () => mounted.current);
              if (c === null) {
                wipeOpened(r.opened);
                return;
              }
              const { kit, hold } = c;
              setCapture({ opened: r.opened, keys: r.keys, wrap: r.wrap, email: session.email, pin: r.pin, cardNotice: r.notice, kit, hold, flow });
            } catch (e) {
              wipeOpened(r.opened);
              setErr(kitAtSignInText(e)); // a sign-in, or an unlock of the served keys: never marked
            }
            return;
          }
          await enter({ opened: r.opened, keys: r.keys, wrap: r.wrap, email: session.email, pin: r.pin, cardNotice: r.notice, password, flow });
          return;
        case "wrong_password":
          setErr(WRONG_PASSWORD);
          return;
        case "expired":
          onSessionEnded();
          return;
        case "not_confirmed":
          // Ended here, not confirmed: the transport raised that one end already (App lands on its card); none of the card's.
          return;
        case "ended_elsewhere":
          // The session every tab shares was gone from the record: the transport raised that end already (App lands the
          // tab as another tab's sign-out, or another account's sign-in, lands it); no refusal's line before the landing.
          return;
        case "operator":
          // The newest verified card names this account as the operator, refused before anything opened. The held
          // session is ended at the server by its own token, then App ends this browser's hold on it with the operator
          // line, as when the vault's entry finds the same card.
          void abandonSignIn(ctx.client, flow);
          onForget(OPERATOR_NOT_ON_WEB);
          return;
        case "identity_fault":
          setErr(IDENTITY_FAULT);
          return;
        case "pin":
          setErr(CARD_REFUSED);
          return;
        case "failed": {
          // No answer (spec 02 §8): this browser's copy of the account keys opens offline, checked as online.
          const copy = await openFromCopy({ keys: await cachedAccountKeys(session.userId), pending: await cachedPendingWraps(session.userId), pins: ctx.pins, origin: ctx.origin, userId: session.userId, password, knownIdentityPub: known });
          if (copy.kind === "operator") {
            // The stored card names this account as the operator, moved there after the unlock's own check (a refresh
            // beside it): refused before anything opened, and ended as this card ends that refusal.
            endOperator(ctx, onForget, undefined, { flow });
            return;
          }
          if (copy.kind === "opened") {
            await enter({ opened: copy.opened, keys: copy.keys, wrap: copy.wrap, pending: copy.pending, email: session.email, pin: copy.pin, cardNotice: null, mode: "offline", flow });
            return;
          }
          setErr(copy.kind === "wrong_password" ? WRONG_PASSWORD : copy.kind === "identity_fault" ? IDENTITY_FAULT : copy.kind === "kdf_refused" ? KDF_NOT_USABLE : refusalText(r.error));
          return;
        }
        case "refused":
          setErr(refusalText(r.error));
          return;
      }
    } finally {
      setBusy(false);
      // After a refusal the typed password is not left in its field; an unlock that opened keeps its own copy (capture).
      setPassword("");
    }
  };

  if (capture) return <CaptureGate ctx={ctx} capture={capture} enter={enter} onForget={onForget} onGone={() => setCapture(null)} />;
  // The operator account's unlock card: no welcome, no stamp of the copy, no field and no press (a field that can only
  // refuse would still take that account's master password into the page).
  if (operatorCard) return <OperatorHeldCard session={session} onForget={onForget} />;

  return (
    <>
    <form onSubmit={submit}>
      <p style={{ textAlign: "center" }}>Welcome back</p>
      <OfflineCopyUnlockLine stamp={copyStamp} />
      {cardNoticeText(cardNotice) && cardNoticeText(cardNotice) !== err && <Msg kind="info">{cardNoticeText(cardNotice)}</Msg>}
      {err && <Msg kind="err">{err}</Msg>}
      {forgotLine && <Msg kind="info">{forgotLine}</Msg>}
      {/* The 2026-11-17 walk: a link inside the error plate read as plain text in the light theme; a button of its own. */}
      {notKnown && !err && (
        <>
          <Msg kind="err">{SERVER_KEYS_NOT_KNOWN_SIGN_IN}</Msg>
          <button type="button" className="ghost" style={{ width: "100%", marginBottom: 16 }} onClick={() => setSignInInstead(true)}>{SIGN_IN}</button>
        </>
      )}
      <Announcer text={busy ? UNSEALING_NOTICE : ""} />
      <Field label={fill(MASTER_PASSWORD_FOR, session.email, shownName(pin), origin)} prompt>
        <input type="password" autoComplete="off" autoFocus value={password} onChange={(e) => setPassword(e.target.value)} />
      </Field>
      <button className="primary" disabled={busy || !password}>{busy ? <Busy>Unsealing…</Busy> : "Unlock"}</button>
      <SignOutLink userId={session.userId} onSignOut={() => onForget()} sendFirst={UNSENT_SEND_FIRST_UNLOCK} />
    </form>
    {earlier && <EarlierAccountOffer offer={earlier} server={shownName(pin)} onKeep={() => setEarlier(null)} onDone={(l) => { setEarlier(null); setErr(""); setForgotLine(l); }} />}
    </>
  );
}

// ---- Sign up (§7.2, §7.3) ----------------------------------------------------------------------------------

type SignUpStep =
  | { kind: "email" }
  | { kind: "code"; pin: WebPin }
  | { kind: "account"; pin: WebPin; ticket: string }
  /** The recovery choice not saved: "Try again", under the registration's hold (its idle limit, a lock, a sign-out end it). */
  | { kind: "record"; opened: OpenedAccount; keys: { kdfSalt: string; kdfParams: ClientPolicyV2["kdfParams"] }; wrap: SessionKeys; kit: FreshKit; pin: WebPin; hold: KitCaptureHold; error: string }
  | { kind: "kit"; opened: OpenedAccount; keys: { kdfSalt: string; kdfParams: ClientPolicyV2["kdfParams"] }; wrap: SessionKeys; kit: FreshKit; pin: WebPin; hold: KitCaptureHold }
  /**
   * The server registered the account and this browser refused its answer, or whether it registered it cannot be told:
   * the account's kit is shown with [line] before anything is wiped.
   */
  | { kind: "stored"; kit: FreshKit; accountId: string; pin: WebPin; line: string; gone: string }
  /** The end of a stored or untold registration: its line alone, no form. */
  | { kind: "after"; line: string };

function SignUp({ ctx, policy, pin, cardNotice, onReady, onForget, onCommitted }: { ctx: WebContext; policy: ClientPolicyV2; pin: WebPin; cardNotice: CardStatus | null; onReady: Ready; onForget: (notice?: string) => void; onCommitted?: (committed: boolean) => void }) {
  const [step, setStep] = useState<SignUpStep>({ kind: "email" });
  const committed = step.kind === "record" || step.kind === "kit" || step.kind === "stored";
  useEffect(() => onCommitted?.(committed), [committed, onCommitted]);
  const stepRef = useRef(step);
  stepRef.current = step;
  // The registration's hold (kitcapture.ts), made before the registration is sent and kept through the record step to the
  // kit step's entry, and what its answer opened: any end before the hand-over wipes that answer (wipeAnswer).
  const holdRef = useRef<KitCaptureHold | null>(null);
  const answerRef = useRef<{ opened: OpenedAccount; kit: FreshKit } | null>(null);
  useEffect(
    () => () => {
      const s = stepRef.current;
      if (s.kind === "stored") s.kit.secret.fill(0);
      // The screen going ends the hold (after the hand-over this changes nothing: the keys are the session's).
      holdRef.current?.end("abandon");
    },
    [],
  );
  const [email, setEmail] = useState("");
  const [age, setAge] = useState(false);
  const [code, setCode] = useState("");
  const [displayName, setDisplayName] = useState("");
  const [password, setPassword] = useState("");
  const [confirmPw, setConfirmPw] = useState("");
  // The kit step rotates from the typed password held in this state, which is
  // cleared when the step ends (done, the idle limit, a failed entry, a lock, a sign-out) and at any end of the
  // registration's hold before (in flight, on the record step); an unmount drops it with the screen. It is never written
  // to a store or a log.
  const dropPassword = () => {
    setPassword("");
    setConfirmPw("");
  };
  const mounted = useMountedRef();
  // The registration's hold ended before the hand-over, once its answer is in: the answer's opened keys and kit secret are
  // zeroed, the typed password dropped, the flow's own session ended (once per flow) and the screen back at its first step.
  const wipeAnswer = (flow: SignInFlow) => {
    const a = answerRef.current;
    if (a !== null) {
      wipeOpened(a.opened);
      a.kit.secret.fill(0);
    }
    dropPassword();
    void abandonSignIn(ctx.client, flow);
    if (mounted.current) setStep({ kind: "email" });
  };
  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState<number | null>(null);
  const [err, setErr] = useState("");
  // The registration was refused before anything was sent because the address is bound here: the offer to forget.
  const [earlier, setEarlier] = useState<EarlierOffer | null>(null);
  const [forgotLine, setForgotLine] = useState("");
  // The request for the code was refused because the address is a stopped account's: the way out of its copy, and the
  // line after its removal.
  const [stoppedFor, setStoppedFor] = useState<StoppedAddress | null>(null);
  const [removedLine, setRemovedLine] = useState("");
  const abortRef = useRef<AbortController | null>(null);
  const enter = useEnter(ctx, onReady, onForget, "registered");
  // The registration's own record (tabsession.ts), kept for its later steps (the kit gate, the vault's entry).
  const flowRef = useRef<SignInFlow | null>(null);
  useEffect(() => () => abortRef.current?.abort(), []);
  // §7.7: on a private instance whose card names a recovery key, the choice is offered at sign-up too. The offer
  // walks the card chain again at this moment (the pin store keeps none); without one only "Only me" is shown.
  const [offer, setOffer] = useState<OperatorOffer | null>(null);
  const [recovery, setRecovery] = useState<RecoveryChoiceValue>(ONLY_ME);
  const chosen = useRef<{ posture: "private" | "operator"; fp: string }>({ posture: "private", fp: NONE });
  const accountPin = step.kind === "account" ? step.pin : null;
  useEffect(() => {
    if (accountPin === null || !operatorRecoveryOffered(accountPin)) return;
    let live = true;
    void operatorOffer({ wire: ctx.wire, pins: ctx.pins, origin: ctx.origin })
      .then((o) => {
        if (live) setOffer(o.kind === "offer" ? o.offer : null);
      })
      .catch(() => {});
    return () => {
      live = false;
    };
  }, [accountPin, ctx]);
  const ageRequired = policy.signup.ageConfirmRequired;
  const recoveryLine = pin.kind === "public" ? RECOVERY_KIT_ONLY : RECOVERY_ONLY_ME_DETAIL;

  const sendCode = async (e: React.FormEvent) => {
    e.preventDefault();
    setRemovedLine(""); // a new attempt: the line after a removal no longer stands
    // A copy stopped after a jump of the server's counter asks that server nothing more: no account is asked for under
    // the address this browser binds to such an account, and the form says why with the stop's own line.
    const typed = boundAccountAt(email);
    if (restoreStopped(typed)) {
      setErr(RESTORED_STOPPED);
      setStoppedFor({ userId: typed!, email: email.trim() });
      return;
    }
    setStoppedFor(null);
    setBusy(true);
    setErr("");
    const ac = new AbortController();
    abortRef.current = ac;
    const unname = nameTypedAddress(ctx.client, { road: "sign_up", typed });
    try {
      const r = await startSignup({
        wire: ctx.wire,
        pins: ctx.pins,
        origin: ctx.origin,
        email,
        ageConfirmed: age,
        powBits: policy.signup.powBits,
        pow: (em, bits) => {
          setProgress(0);
          return runPow(em, bits, Date.now(), (n) => setProgress(n), ac.signal);
        },
      });
      if (r.kind === "sent") setStep({ kind: "code", pin: r.pin });
      else if (r.kind === "refused" || r.kind === "failed") setErr(refusalText(r.error));
      else setErr(stoppedBeforeSendingText(r, "sign_up"));
    } finally {
      unname();
      setBusy(false);
      setProgress(null);
    }
  };

  const verifyCode = async (e: React.FormEvent) => {
    e.preventDefault();
    if (step.kind !== "code") return;
    setRemovedLine("");
    setBusy(true);
    setErr("");
    const unname = nameTypedAddress(ctx.client, { road: "sign_up", typed: boundAccountAt(email) });
    try {
      const v = await ctx.wire.signupVerify(email, code.trim());
      setStep({ kind: "account", pin: step.pin, ticket: v.signupTicket });
    } catch (e2) {
      setErr(refusalText(e2));
    } finally {
      unname();
      setBusy(false);
    }
  };

  // The recovery record's write after the accepted registration: a span no end interrupts. It holds the opened keys the
  // record is sealed with (already derived) and no password; an end that lands inside waits for the write to end before
  // the answer is wiped. Bounded by the state store's own attempts, each a request with its own time limit.
  const recordSpan = useRef(false);
  const writeSpan = async (opened: OpenedAccount): Promise<{ kind: string; told: StateWrite | null }> => {
    recordSpan.current = true;
    const seen: { w: StateWrite | null } = { w: null };
    try {
      const kind = await writeSignupRecovery(ctx, opened, Date.now(), chosen.current, (w) => (seen.w = w));
      return { kind, told: seen.w };
    } finally {
      recordSpan.current = false;
    }
  };
  const writeRecord = async (s: { opened: OpenedAccount; keys: { kdfSalt: string; kdfParams: ClientPolicyV2["kdfParams"] }; wrap: SessionKeys; kit: FreshKit; pin: WebPin; hold: KitCaptureHold }, flow: SignInFlow) => {
    // After the hold's end nothing more is written and no step follows: "Try again" never makes a fresh hold.
    if (s.hold.ended !== null) return;
    let kind: string;
    let told: StateWrite | null;
    try {
      ({ kind, told } = await writeSpan(s.opened));
    } catch (e) {
      if (s.hold.ended !== null || !mounted.current) wipeAnswer(flow);
      throw e;
    }
    // An end that landed meanwhile (the screen going among them) waited for the write: the answer is wiped now, and no kit
    // step is made.
    if (s.hold.ended !== null || !mounted.current) return wipeAnswer(flow);
    // The kit step is built from the registration's own parts alone: from "Try again" [s] is the record step, and nothing
    // of it (its kind, its line) is carried into the kit step. It keeps the registration's own hold.
    if (kind === "written" || kind === "unchanged") setStep({ kind: "kit", opened: s.opened, keys: s.keys, wrap: s.wrap, kit: s.kit, pin: s.pin, hold: s.hold });
    // The recovery record is not known to be in the account state and kept here: the line says which way.
    else setStep({ kind: "record", ...s, error: recordStepLine(told) });
  };

  const register = async (e: React.FormEvent) => {
    e.preventDefault();
    if (step.kind !== "account") return;
    setRemovedLine("");
    const nameRefused = nameText(displayName.trim() || email.trim()); // spec 03 §0.1 `text`, before anything is sent
    if (nameRefused !== null) return setErr(nameRefused);
    setBusy(true);
    setErr("");
    setEarlier(null);
    setForgotLine("");
    let sent: RequestHold | null = null;
    try {
      // The flow's own record: a way out ends only the pair this registration's own answer installed.
      nameTypedAddress(ctx.client, { road: "sign_up", typed: boundAccountAt(email) });
      const flow = beginSignIn(ctx.client);
      flowRef.current = flow;
      // The hold from the first secret, made before the registration is sent (a JS string cannot be zeroed: the typed
      // password is dropped). An end while the registration is in flight drops the password at once and its answer is
      // wiped on arrival; once the answer is in, an end before the hand-over wipes it (on the record step, the kit step),
      // after the recovery record's write where one is running.
      answerRef.current = null;
      sent = requestHold(password, ctx.origin, () => {
        dropPassword();
        if (answerRef.current !== null && !recordSpan.current) wipeAnswer(flow);
      });
      const held = (holdRef.current = sent.hold);
      // The request itself is never cancelled: an account the server registered stays registered.
      const r = await completeSignup({
        boundHere: boundAccountAt,
        installed: flow.installed,
        wire: ctx.wire,
        pins: ctx.pins,
        origin: ctx.origin,
        pin: step.pin,
        policy,
        email,
        displayName: displayName.trim() || email.trim(),
        password,
        signupTicket: step.ticket,
        ageConfirmed: age,
        deviceName: deviceName(),
        nowMs: Date.now(),
        operator: recovery.posture === "operator" && offer !== null ? { offer, understood: recovery.understood, keepDespiteUnsignedChange: recovery.keepNewKey } : null,
      });
      switch (r.kind) {
        case "registered": {
          const kit = { secret: r.recoverySecret, pieceId: r.recoveryPieceId };
          answerRef.current = { opened: r.opened, kit };
          chosen.current = recovery.posture === "operator" && offer !== null ? { posture: "operator", fp: offer.fp } : { posture: "private", fp: NONE };
          // An end landed while the registration was in flight (the screen going among them): the account is registered,
          // so its recovery record is written first, in the span no end interrupts, and the answer is wiped after it. A
          // write that fails stays owed and is written again at the next unlock on this browser.
          if (held.ended !== null || !mounted.current) {
            try {
              await writeSpan(r.opened);
            } catch {
              // Owed: see above.
            }
            wipeAnswer(flow);
            return;
          }
          sent.keep();
          await writeRecord({ opened: r.opened, keys: r.session.accountKeys, wrap: r.wrap, kit, pin: step.pin, hold: held }, flow);
          return;
        }
        case "stored_unchecked":
          // The account exists: its session ends (by its own token), nothing is written, and its kit is shown first.
          void abandonSignIn(ctx.client, flow);
          setPassword("");
          setConfirmPw("");
          // Shown by a screen still on the page; zeroed at once for one that went.
          if (mounted.current) setStep({ kind: "stored", kit: r.kit, accountId: r.accountId, pin: step.pin, line: SIGNUP_STORED_UNCHECKED, gone: SIGNUP_STORED_KIT_GONE });
          else r.kit.secret.fill(0);
          return;
        case "unknown":
          // The account may exist: its kit is shown the same way, with the line that says how to tell.
          void abandonSignIn(ctx.client, flow);
          setPassword("");
          setConfirmPw("");
          if (mounted.current) setStep({ kind: "stored", kit: r.kit, accountId: r.accountId, pin: step.pin, line: unknownLine("signup", r.why), gone: SIGNUP_UNKNOWN_KIT_GONE });
          else r.kit.secret.fill(0);
          return;
        case "password_rule":
          setErr(stoppedBeforeSendingText(r, "sign_up"));
          return;
        case "not_sent":
          // The gate stopped the registration before it left: nothing was sent, no account was made.
          setErr(SIGNUP_NOT_SENT);
          return;
        case "recovery_choice":
          setErr(RECOVERY_CHOICE_REFUSED);
          return;
        case "identity_fault": {
          // Nothing was sent: the address is bound here to an earlier account. The ticket stays for the next try. The
          // offer's own lines say the refusal; where its records disagree (no offer) its refusal line alone.
          const o = earlierOfferFor(email, r.reason, "new");
          setEarlier(o);
          setErr(o === null ? fill(REMADE_ACCOUNT_REFUSAL, emailNorm(email) ?? email.trim(), shownName(pin)) : "");
          return;
        }
        case "name":
          // Checked above already for the display name; the device name is the browser's own (plain text by making).
          setErr(nameText(r.field === "displayName" ? displayName.trim() || email.trim() : deviceName()) ?? NAME_TOO_LONG);
          return;
        case "refused":
          if (r.error.code === "bad_ticket") setStep({ kind: "email" });
          setErr(refusalText(r.error));
          return;
        case "failed":
          setErr(refusalText(r.error));
          return;
      }
    } finally {
      sent?.close();
      setBusy(false);
    }
  };

  if (step.kind === "stored") {
    const line = step.line;
    return <StoredKitCard line={line} gone={step.gone} kit={step.kit} email={emailNorm(email) ?? email} pin={step.pin} accountId={step.accountId} onSeen={(stays) => setStep({ kind: "after", line: stays })} />;
  }
  if (step.kind === "after") return <Msg kind="err">{step.line}</Msg>;
  if (step.kind === "record") {
    const { hold } = step;
    return (
      <div>
        {/* The step holds the registration's keys, its kit and the typed password: it leaves at the kit's idle limit too. */}
        <IdleLimit
          onTimeout={() => {
            // The notice goes out first; the hold's end then wipes the answer and brings back the first step.
            onForget(KIT_TIMEOUT_NOTICE);
            hold.end("abandon");
          }}
        />
        <Msg kind="err">{step.error}</Msg>
        <button className="primary" disabled={busy} onClick={() => { const flow = flowRef.current; if (flow === null) return; setBusy(true); void writeRecord(step, flow).finally(() => setBusy(false)); }}>Try again</button>
      </div>
    );
  }
  if (step.kind === "kit") {
    return (
      <StepKitGate
        ctx={ctx}
        step={step}
        email={email}
        shownEmail={emailNorm(email) ?? email}
        flow={flowRef.current}
        cardNotice={cardNotice}
        rotate={() => rotateFor(ctx, step.opened, email, password, step.wrap)}
        enter={enter}
        onForget={onForget}
        dropPassword={dropPassword}
        onGone={() => setStep({ kind: "email" })}
      />
    );
  }
  if (step.kind === "code") {
    return (
      <form onSubmit={verifyCode}>
        <p>{fill(CODE_SENT_DAILY, email.trim())}</p>
        <p className="muted">{EMAIL_CHECK_SPAM}</p>
        {err && <Msg kind="err">{err}</Msg>}
        <Field label="Code">
          <input inputMode="numeric" autoComplete="one-time-code" autoFocus value={code} onChange={(e) => setCode(e.target.value)} />
        </Field>
        <button className="primary" disabled={busy || !code.trim()}>{busy ? <Busy>Checking…</Busy> : "Continue"}</button>
        <button type="button" className="link" onClick={() => { setCode(""); setStep({ kind: "email" }); }}>Send a new code</button>
      </form>
    );
  }
  if (step.kind === "account") {
    const strong = meetsMasterPasswordFloor(password);
    return (
      <>
      <form onSubmit={register}>
        {err && <Msg kind="err">{err}</Msg>}
        {forgotLine && <Msg kind="info">{forgotLine}</Msg>}
        <Announcer text={busy ? UNSEALING_NOTICE : ""} />
        <Field label="Your name">
          <input autoComplete="name" autoFocus value={displayName} onChange={(e) => setDisplayName(e.target.value)} />
        </Field>
        <Field label="Master password">
          <input type="password" autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} />
        </Field>
        <MasterPasswordHint password={password} />
        <Field label="Master password again">
          <input type="password" autoComplete="new-password" value={confirmPw} onChange={(e) => setConfirmPw(e.target.value)} />
        </Field>
        {offer !== null ? <RecoveryChoice offer={offer} value={recovery} onChange={setRecovery} /> : <p className="muted">{recoveryLine}</p>}
        <button className="primary" disabled={busy || !strong || password !== confirmPw || !recoveryChoiceReady(recovery, offer)}>{busy ? <Busy>Creating your account…</Busy> : "Create account"}</button>
      </form>
      {earlier && <EarlierAccountOffer offer={earlier} server={shownName(pin)} onKeep={() => setEarlier(null)} onDone={(l) => { setEarlier(null); setErr(""); setForgotLine(l); }} />}
      </>
    );
  }
  return (
    <form onSubmit={sendCode}>
      {err && <Msg kind="err">{err}</Msg>}
      {removedLine && <Msg kind="info">{removedLine}</Msg>}
      {err === RESTORED_STOPPED && stoppedFor !== null && (
        <StoppedCopyWayOut
          ctx={ctx}
          stopped={stoppedFor}
          onRemoved={(owed, givenUp) => {
            setStoppedFor(null);
            setErr("");
            setRemovedLine(withOwedRemoved(withoutLastSentence(STOPPED_COPY_REMOVED), owed, givenUp));
          }}
        />
      )}
      <Field label="Email">
        <input type="email" autoComplete="email" autoFocus value={email} onChange={(e) => setEmail(e.target.value)} />
      </Field>
      {ageRequired && (
        <label className="check">
          <input type="checkbox" checked={age} onChange={(e) => setAge(e.target.checked)} /> {AGE_13_OR_OLDER}
        </label>
      )}
      {progress !== null && (
        <p className="muted" role="status">
          <Busy>{POW_PROGRESS}</Busy> {progress > 0 ? `(${progress.toLocaleString()})` : ""}
        </p>
      )}
      <button className="primary" disabled={busy || emailNorm(email) === null || (ageRequired && !age)}>{busy ? <Busy>Sending…</Busy> : "Send me a code"}</button>
    </form>
  );
}

// ---- Recover with the kit (§10, §13) ----------------------------------------------------------------------

type RecoverStep =
  | { kind: "input" }
  | { kind: "confirm"; input: KitInput; email: string }
  | { kind: "password"; verified: KitVerified }
  | { kind: "kit"; opened: OpenedAccount; keys: { kdfSalt: string }; wrap: SessionKeys; kit: FreshKit; email: string; pin: WebPin; hold: KitCaptureHold }
  /**
   * The server stored the recovery and this browser refused its answer, or whether it stored it cannot be told: the new
   * kit is shown with [line] before anything is wiped.
   */
  | { kind: "stored"; kit: FreshKit; accountId: string; email: string; pin: WebPin; line: string; gone: string }
  /** The end of a stored or untold recovery: its line alone, no form (the master password is not typed here again). */
  | { kind: "after"; line: string };

function KitRecover({ ctx, policy, pin, cardNotice, onReady, onForget, onCommitted }: { ctx: WebContext; policy: ClientPolicyV2; pin: WebPin; cardNotice: CardStatus | null; onReady: Ready; onForget: (notice?: string) => void; onCommitted?: (committed: boolean) => void }) {
  const [step, setStep] = useState<RecoverStep>({ kind: "input" });
  const committed = step.kind === "kit" || step.kind === "stored";
  useEffect(() => onCommitted?.(committed), [committed, onCommitted]);
  const [text, setText] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [confirmPw, setConfirmPw] = useState("");
  // As at the sign-up, the kit step rotates from this state, cleared when the step
  // ends (done, the idle limit, a failed entry, a lock, a sign-out), at any end of the recovery's hold while the commit is
  // in flight, and when a refused commit takes the form away; an unmount drops it.
  const dropPassword = () => {
    setPassword("");
    setConfirmPw("");
  };
  const mounted = useMountedRef();
  // The recovery's hold ended before the hand-over, once the commit's answer is in: as at the sign-up, the answer's opened
  // keys and kit secret are zeroed, the typed password dropped, the flow's own session ended once, the first step back.
  const wipeAnswer = (flow: SignInFlow) => {
    const a = answerRef.current;
    if (a !== null) {
      wipeOpened(a.opened);
      a.kit.secret.fill(0);
    }
    dropPassword();
    void abandonSignIn(ctx.client, flow);
    if (mounted.current) setStep({ kind: "input" });
  };
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  // The kit check was refused on this browser's own record of the address: the offer to forget the earlier account.
  const [earlier, setEarlier] = useState<EarlierOffer | null>(null);
  const [forgotLine, setForgotLine] = useState("");
  // The kit check was refused because the address is a stopped account's: the way out of its copy, and the line after
  // its removal.
  const [stoppedFor, setStoppedFor] = useState<StoppedAddress | null>(null);
  const [removedLine, setRemovedLine] = useState("");
  const enter = useEnter(ctx, onReady, onForget, "recovered");
  // The recovery's own record (tabsession.ts), kept for its later steps (the kit gate, the vault's entry).
  const flowRef = useRef<SignInFlow | null>(null);
  const { name, origin } = instanceLabel(pin);
  const stepRef = useRef(step);
  stepRef.current = step;
  // The recovery's hold (kitcapture.ts), made before the commit is sent and kept to the kit step's entry, and what the
  // commit's answer opened: any end before the hand-over wipes that answer (wipeAnswer). While the commit is in flight the
  // checked kit is the commit's (it ends its ticket and zeroes its key on every outcome), never the screen's to abandon.
  const holdRef = useRef<KitCaptureHold | null>(null);
  const answerRef = useRef<{ opened: OpenedAccount; kit: FreshKit } | null>(null);
  const committing = useRef(false);
  useEffect(
    () => () => {
      const s = stepRef.current;
      if (s.kind === "confirm") (s.input.kind === "qr" ? s.input.kit.secret : s.input.secret).fill(0);
      if (s.kind === "password" && !committing.current) abandonKit(s.verified);
      if (s.kind === "stored") s.kit.secret.fill(0);
      // The screen going ends the hold (after the hand-over this changes nothing: the keys are the session's).
      holdRef.current?.end("abandon");
    },
    [],
  );

  const parse = (e: React.FormEvent) => {
    e.preventDefault();
    setRemovedLine(""); // a new attempt: the line after a removal no longer stands
    setErr("");
    setEarlier(null);
    setForgotLine("");
    const r = parseKitInput(text, email);
    if (r.kind === "bad_kit") return setErr("That isn't a recovery kit.");
    if (r.kind === "invalid_email") return setErr("Type the email address of the account this kit is for.");
    if (r.kind === "qr" && (r.kit.origin !== ctx.origin || r.kit.card0Hash !== pin.card0Hash)) {
      r.kit.secret.fill(0);
      return setErr(KIT_WRONG_SERVER);
    }
    setText("");
    setStep({ kind: "confirm", input: r, email: r.kind === "qr" ? r.kit.emailNorm : r.email });
  };

  const verify = async () => {
    if (step.kind !== "confirm") return;
    setRemovedLine("");
    // A copy stopped after a jump of the server's counter asks that server nothing more: a kit recovery for the address
    // this browser binds to such an account sends nothing, and the form says why with the stop's own line.
    const typed = boundAccountAt(step.email);
    if (restoreStopped(typed)) {
      setErr(RESTORED_STOPPED);
      setStoppedFor({ userId: typed!, email: step.email });
      return;
    }
    setStoppedFor(null);
    // The address bound here to the account the card this browser stores names as the operator: refused in the kit's
    // own operator form, before anything is derived from the kit and before anything is sent; the kit is wiped.
    if (typed !== null && storedCardNamesOperator(ctx.pins, ctx.origin, typed)) {
      (step.input.kind === "qr" ? step.input.kit.secret : step.input.secret).fill(0);
      setStep({ kind: "input" });
      setErr(OPERATOR_NOT_ON_WEB);
      return;
    }
    setBusy(true);
    setErr("");
    const unname = nameTypedAddress(ctx.client, { road: "kit_recovery", typed });
    try {
      const r = await verifyKit({ wire: ctx.wire, pins: ctx.pins, origin: ctx.origin, input: step.input, knownIdentityPub: (u, em) => knownIdentity(em)(u) });
      switch (r.kind) {
        case "verified":
          setStep({ kind: "password", verified: r.verified });
          return;
        case "invalid_credentials":
          setStep({ kind: "input" });
          setErr("This kit doesn't open an account on this server. It may be for another account, or a newer kit may have replaced it.");
          return;
        case "wrong_server":
          setStep({ kind: "input" });
          setErr(KIT_WRONG_SERVER);
          return;
        case "operator":
          setStep({ kind: "input" });
          setErr(OPERATOR_NOT_ON_WEB);
          return;
        case "identity_fault": {
          setStep({ kind: "input" });
          // With the offer, its own refusal line stands alone; the identity fault's plate only where nothing is offered.
          const f = identityRefusal(step.email, r.reason, r.servedUserId);
          setErr(f.err);
          setEarlier(f.offer);
          return;
        }
        case "pin":
        case "password_rule":
          setStep({ kind: "input" });
          setErr(stoppedBeforeSendingText(r, "kit_recovery"));
          return;
        case "refused":
        case "failed":
          setStep({ kind: "input" });
          setErr(refusalText(r.error));
          return;
      }
    } catch {
      setStep({ kind: "input" });
      setErr(IDENTITY_FAULT);
    } finally {
      unname();
      setBusy(false);
    }
  };

  const commit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (step.kind !== "password") return;
    setRemovedLine("");
    setBusy(true);
    setErr("");
    let sent: RequestHold | null = null;
    try {
      // The flow's own record: a way out ends only the pair this recovery's own commit installed.
      nameTypedAddress(ctx.client, { road: "kit_recovery", typed: boundAccountAt(step.verified.email) });
      const flow = beginSignIn(ctx.client);
      flowRef.current = flow;
      const v = step.verified;
      // The hold from the first secret, made before the commit is sent (the typed password is dropped, never zeroed: a JS
      // string cannot be). An end while the commit is in flight drops the password at once; its answer is wiped on arrival.
      answerRef.current = null;
      sent = requestHold(password, ctx.origin, () => {
        dropPassword();
        if (answerRef.current !== null) wipeAnswer(flow);
      });
      const held = (holdRef.current = sent.hold);
      // The commit itself is never cancelled: a recovery the server stored stays stored.
      committing.current = true;
      let r: KitCommitResult;
      try {
        r = await commitKitRecovery({ wire: ctx.wire, pins: ctx.pins, origin: ctx.origin, verified: v, newPassword: password, kdfParams: policy.kdfParams, deviceName: deviceName(), installed: flow.installed });
      } catch (e) {
        // A commit that threw after the screen went: the checked kit is no step's any more, so it is abandoned here.
        if (!mounted.current) abandonKit(v);
        throw e;
      } finally {
        committing.current = false;
      }
      if (r.kind === "recovered") {
        answerRef.current = { opened: r.opened, kit: r.kit };
        // An end landed while the commit was in flight (the screen going among them): the answer is wiped now.
        if (held.ended !== null || !mounted.current) {
          wipeAnswer(flow);
          return;
        }
        sent.keep();
        setStep({ kind: "kit", opened: r.opened, keys: r.session.accountKeys, wrap: r.wrap, kit: r.kit, email: v.email, pin: v.pin, hold: held });
        return;
      }
      const s = kitCommitScreen(r);
      if (s.endSession) void abandonSignIn(ctx.client, flow);
      if (s.show === "stored") {
        setPassword("");
        setConfirmPw("");
        // Shown by a screen still on the page; zeroed at once for one that went.
        if (mounted.current) setStep({ kind: "stored", kit: s.kit, accountId: s.accountId, email: v.email, pin: v.pin, line: s.line, gone: s.gone });
        else s.kit.secret.fill(0);
        return;
      }
      // The form is gone with the refusal: the typed password does not stay behind it.
      dropPassword();
      setStep({ kind: "input" });
      setErr(s.err);
    } finally {
      sent?.close();
      setBusy(false);
    }
  };

  if (step.kind === "stored") {
    const line = step.line;
    return <StoredKitCard line={line} gone={step.gone} kit={step.kit} email={step.email} pin={step.pin} accountId={step.accountId} onSeen={(stays) => setStep({ kind: "after", line: stays })} />;
  }
  if (step.kind === "after") return <Msg kind="err">{step.line}</Msg>;
  if (step.kind === "kit") {
    return (
      <StepKitGate
        ctx={ctx}
        step={step}
        email={step.email}
        shownEmail={step.email}
        flow={flowRef.current}
        cardNotice={cardNotice}
        rotate={() => rotateFor(ctx, step.opened, step.email, password, step.wrap)}
        enter={enter}
        onForget={onForget}
        dropPassword={dropPassword}
        onGone={() => setStep({ kind: "input" })}
      />
    );
  }
  if (step.kind === "password") {
    const strong = meetsMasterPasswordFloor(password);
    return (
      <form onSubmit={commit}>
        <p>{fill(KIT_RECOVER, step.verified.email, name, origin)}</p>
        {err && <Msg kind="err">{err}</Msg>}
        <Field label="New master password">
          <input type="password" autoComplete="new-password" autoFocus value={password} onChange={(e) => setPassword(e.target.value)} />
        </Field>
        <MasterPasswordHint password={password} />
        <Field label="New master password again">
          <input type="password" autoComplete="new-password" value={confirmPw} onChange={(e) => setConfirmPw(e.target.value)} />
        </Field>
        <button className="primary" disabled={busy || !strong || password !== confirmPw}>{busy ? <Busy>Recovering…</Busy> : "Set the new master password"}</button>
      </form>
    );
  }
  if (step.kind === "confirm") {
    return (
      <div>
        <p><strong>{fill(KIT_RECOVER, step.email, name, origin)}</strong></p>
        <p>{KIT_RECOVER_SETS_PASSWORD}</p>
        {err && <Msg kind="err">{err}</Msg>}
        {removedLine && <Msg kind="info">{removedLine}</Msg>}
        {err === RESTORED_STOPPED && stoppedFor !== null && (
          <StoppedCopyWayOut
            ctx={ctx}
            stopped={stoppedFor}
            onRemoved={(owed, givenUp) => {
              setStoppedFor(null);
              setErr("");
              // The kit's recovery of the account the stored card names as the operator is refused in a browser: the
              // line ends where the sign-up's does, without going on with the kit.
              setRemovedLine(withOwedRemoved(storedCardNamesOperator(ctx.pins, ctx.origin, stoppedFor.userId) ? withoutLastSentence(STOPPED_COPY_REMOVED) : STOPPED_COPY_REMOVED, owed, givenUp));
            }}
          />
        )}
        <button className="primary" disabled={busy} onClick={() => void verify()}>{busy ? <Busy>Checking the kit…</Busy> : "Continue"}</button>
        <button
          className="link"
          onClick={() => {
            (step.input.kind === "qr" ? step.input.kit.secret : step.input.secret).fill(0);
            setStep({ kind: "input" });
          }}
        >
          {GATE_CANCEL}
        </button>
      </div>
    );
  }
  return (
    <>
    <form onSubmit={parse} autoComplete="off">
      {err && <Msg kind="err">{err}</Msg>}
      {forgotLine && <Msg kind="info">{forgotLine}</Msg>}
      <Field label={KIT_PASTE_LABEL} prompt>
        <textarea rows={3} spellCheck={false} autoCorrect="off" autoCapitalize="off" value={text} onChange={(e) => setText(e.target.value)} />
      </Field>
      {!text.trim().startsWith("andvari-kit:") && (
        <Field label="Email">
          <input type="email" autoComplete="username" value={email} onChange={(e) => setEmail(e.target.value)} />
        </Field>
      )}
      <button className="primary" disabled={!text.trim()}>Continue</button>
    </form>
    {earlier && <EarlierAccountOffer offer={earlier} server={shownName(pin)} onKeep={() => setEarlier(null)} onDone={(l) => { setEarlier(null); setErr(""); setForgotLine(l); }} />}
    </>
  );
}

/**
 * What the kit recovery's screen does with a commit that did not open the vault: show a kit the person must keep with
 * its line, say a line alone (the form is gone: the new password must not be typed here again), or go back to the kit's
 * form with a line. [endSession]: a session may have been answered, and the sign-in's abandon ends it.
 */
export type KitCommitScreen =
  /** [gone]: the line that stays when the idle limit took the kit off the screen before it was typed back. */
  | { readonly show: "stored"; readonly kit: FreshKit; readonly accountId: string; readonly line: string; readonly gone: string; readonly endSession: true }
  | { readonly show: "form"; readonly err: string; readonly endSession: boolean };

/** The line of a write whose outcome cannot be told, by why: "the server didn't answer" only when it did not. */
export function unknownLine(flow: "kit_recovery" | "signup", why: UnknownWhy): string {
  if (flow === "kit_recovery") return why === "no_answer" ? KIT_RECOVERY_UNKNOWN : why === "server_error" ? KIT_RECOVERY_UNKNOWN_SERVER_ERROR : KIT_RECOVERY_UNKNOWN_UNREADABLE;
  return why === "no_answer" ? SIGNUP_UNKNOWN : why === "server_error" ? SIGNUP_UNKNOWN_SERVER_ERROR : SIGNUP_UNKNOWN_UNREADABLE;
}

export function kitCommitScreen(r: Exclude<KitCommitResult, { kind: "recovered" }>): KitCommitScreen {
  switch (r.kind) {
    case "stored_unchecked":
      // The server holds the new password and this kit; the old kit is dead. Nothing is written, and the kit is shown
      // with the refusal before anything is wiped.
      return { show: "stored", kit: r.kit, accountId: r.accountId, line: KIT_RECOVERY_STORED_UNCHECKED, gone: KIT_RECOVERY_STORED_KIT_GONE, endSession: true };
    case "unknown":
      // It may be stored: the new kit is shown the same way, and kept beside the old one (the line says so).
      return { show: "stored", kit: r.kit, accountId: r.accountId, line: unknownLine("kit_recovery", r.why), gone: KIT_RECOVERY_UNKNOWN_KIT_GONE, endSession: true };
    case "operator":
      // After the commit: the password was already reset and the kit replaced without being shown.
      return { show: "form", err: OPERATOR_KIT_RESET_NOT_ON_WEB, endSession: true };
    case "operator_not_sent":
      // Before the commit was sent: nothing changed at the server, so the line is the kit check's own for that account.
      return { show: "form", err: OPERATOR_NOT_ON_WEB, endSession: false };
    case "password_rule":
      // Nothing was sent and no card failed: the rule's own line (CARD_REFUSED is the card's refusal, not true here). A
      // person recovering with the kit has no password to sign in with: the confirmation has a line of its own here.
      return { show: "form", err: r.decision === "trust_gate" ? KIT_RECOVERY_CONFIRM_SERVER_REFUSED : passwordRuleText(r.decision), endSession: false };
    case "not_sent":
      // The gate stopped the commit before it left: nothing was sent, no kit is shown, the old kit and password stand.
      return { show: "form", err: KIT_RECOVERY_NOT_SENT, endSession: false };
    case "refused":
      // The ticket ended before the commit (marked here, never the server's own invalid_ticket): nothing was sent.
      if (r.error instanceof KitTicketEndedError) return { show: "form", err: "This recovery took too long, so nothing was sent. Start again with your kit.", endSession: false };
      return { show: "form", err: refusalText(r.error), endSession: false };
    case "failed":
      return { show: "form", err: refusalText(r.error), endSession: false };
  }
}

/** Ends a session the web must not keep (the operator account): revoke, then drop the pair. */
export async function dropSession(ctx: WebContext): Promise<void> {
  await revokeSessionBestEffort(ctx.client);
  ctx.client.setTokens(null);
}
