import type { ApiClient, SessionEndKind } from "../api/client";
import { restoreStopped } from "../vault/restorestop";
import { fill, givenUpLine, KEPT_CHANGES_MANY, KEPT_CHANGES_ONE, OPERATOR_NOT_ON_WEB, operatorUnsentLine, owedCopiesLine, SESSION_NOT_CONFIRMED, SIGN_IN_ENDED_KEPT, SIGN_IN_ENDED_KEPT_COPY, SIGN_IN_ENDED_KEPT_OPERATOR, UNSENT_LOST_NOT_CONFIRMED, UNSENT_LOST_NOT_CONFIRMED_ONE, UNSENT_LOST_SESSION_ENDED_MANY, UNSENT_LOST_SESSION_ENDED_ONE, unsentLine } from "./copy";
import { clearLockRevoke, clearTabTokens, endedUnconfirmedInThisDocument, loadSession, noteEndedUnconfirmed, saveSession, type Session, tokensKeptAcrossLock, unconfirmedRefresh } from "./session";

/**
 * Design §4.4 "A session the server ends does not delete the device's copy". A refused refresh, a revoked session, or
 * any other answer by which the server ends a session, ends the session: its tokens go (this tab's client, the
 * persisted pair, the tab's slot). What the browser holds stays when the offline copy is on for the account: the copy
 * in IndexedDB (items, the account keys it unlocks with) and its queue of changes not yet sent, the pin, the
 * self-identity records and the session record itself, without a pair, which is how the account now stands here:
 * signed out by the server. The unlock card then offers the sign-in that restores the session (the same account at
 * the same origin, under its pin; the queue is sent then) and the copy, opened read-only with the master password.
 * The web keeps no quick-unlock material (spec 01 §8), so there is none to drop.
 *
 * Only the person's own acts delete the copy: "Sign out", "Forget this server", deleting the account, turning the
 * offline copy off or removing it in Settings, or a policy that forbids an offline copy (`offlineCacheAllowed`).
 *
 * Without the offline copy there is nothing to keep, and today's rule stands: the caller signs out
 * ({@link ServerEnd} `sign_out`).
 */
export type ServerEnd =
  /** The session ended and its tokens went; the copy, its queue and the session record stay. */
  | { readonly kind: "kept"; readonly session: Session }
  /** No offline copy for the account (or no session record): the ordinary sign-out. */
  | { readonly kind: "sign_out" };

/**
 * [stopNotReadFor]: the account whose copy's stop App's endByServer could not read within its bound (opensession.ts
 * serverEndStopWithin). An end of that account's session is then made as over a stopped copy, whatever the gate says: the
 * pair goes and the session record stays; nothing of the copy is deleted, so that what a browser storage does can never
 * have a copy deleted at an end the server orders. Another account's id, or none, changes nothing.
 */
export function endSessionByServer(client: Pick<ApiClient, "setTokens"> | null, kind?: SessionEndKind, stopNotReadFor: string | null = null): ServerEnd {
  const s = loadSession();
  if (kind === "unconfirmed" && s !== null) noteEndedUnconfirmed(s.userId);
  // A copy stopped after a jump of the server's counter is kept whatever the gate says: only its person's sign-out ends
  // the stop and takes the copy. So is a copy whose stop could not be read in time.
  if (s === null || (!tokensKeptAcrossLock(s.userId) && !restoreStopped(s.userId) && stopNotReadFor !== s.userId)) return { kind: "sign_out" };
  return { kind: "kept", session: dropPair(client, s, kind === "unconfirmed") };
}

/**
 * [s] without its pair, in this tab's client, the persisted record and the tab's slot; the record itself stays. A session
 * that ended here unconfirmed ([unconfirmed]) says so in the same write ({@link Session.endedUnconfirmed}).
 */
function dropPair(client: Pick<ApiClient, "setTokens"> | null, s: Session, unconfirmed = false): Session {
  const { endedUnconfirmed: _was, ...rest } = s;
  const ended: Session = { ...rest, tokens: null, ...(unconfirmed || _was === true ? { endedUnconfirmed: true as const } : {}) };
  try {
    client?.setTokens(null); // the persistence hook writes `tokens: null` for the session this client is bound to
  } catch {
    /* the in-memory pair is already gone (ApiClient.setTokens clears it before its hook runs) */
  }
  saveSession(ended); // and so does this, whatever the client was bound to
  clearTabTokens();
  clearLockRevoke();
  return ended;
}

/**
 * The conflict copies this browser owes at an end of the session and has not seen taken (each one a newer version held
 * here that a served older one displaced): [atRest], those this browser's copy keeps, which go or stay with it, and
 * [inPage], those only in this page's memory, which go with the page. They are no change made in this browser (they may
 * be another member's edits), so every line counts them apart from the changes (copy.ts owedCopiesLine).
 * The newer versions whose conflict copies were given up (kept, never sent) are counted apart again, each only where
 * there is some: [givenUpAtRest], those the copy keeps; [givenUpInPage], those only in this page's memory; [givenUpHeld],
 * those the held copies keep at rest, which stay with them where the end leaves the held copies (copy.ts givenUpLine).
 */
export type OwedCopies = {
  readonly atRest: number;
  readonly inPage: number;
  readonly givenUpAtRest?: number;
  readonly givenUpInPage?: number;
  readonly givenUpHeld?: number;
};

/** No owed copy, at rest or in this page. */
export const NO_OWED_COPIES: OwedCopies = { atRest: 0, inPage: 0 };

/**
 * Design §4.4: a sign-in, or an open session, that this browser ends by itself (the recovery kit
 * was not confirmed in time; the account turned out to be the operator's, which the web does not take) deletes nothing
 * the person has not been told about, with the same two steps as every other way out: the number first, and the copy
 * deleted only by the person's own "Sign out" after it. No session stays either way: the caller has already ended the
 * one the sign-in opened (or ends the open one), and the pair goes here.
 *
 * [unsent] is the count of changes this browser's copy holds that were not sent (session.ts unsentChangeCount: null
 * when it cannot tell), and [owed] the owed copies counted apart. With no change and no owed copy at rest, and with no
 * session record, the answer is the ordinary sign-out, which deletes the copy as before and says the copies only in this
 * page, which nothing keeps. Otherwise the copy, its queue, the owed copies it keeps and the session record stay, without
 * a pair, and the answer carries the card's line: the browser's own reason, the number (or "cannot tell"), the owed
 * copies, and what stays.
 */
export type ClientEnd =
  /** Nothing unsent: the caller signs out, deleting the copy as before. */
  | { readonly kind: "sign_out" }
  /** Changes not sent, or the browser cannot tell: the copy and the record stay, the pair is gone, and [line] is said. */
  | { readonly kind: "kept"; readonly session: Session; readonly line: string };

export function endByClientDecision(client: Pick<ApiClient, "setTokens"> | null, notice: string, unsent: number | null, owed: OwedCopies = NO_OWED_COPIES): ClientEnd {
  const s = loadSession();
  if (s === null || (unsent === 0 && owed.atRest === 0)) return { kind: "sign_out" };
  const session = dropPair(client, s);
  return { kind: "kept", session, line: clientEndLine(notice, unsent, owed) };
}

/**
 * The line on the card the person lands on after {@link endByClientDecision} kept the copy: the reason, the changes not
 * sent, the owed copies the copy keeps (they stay), those only in this page (removed with the session), and what stays.
 * Where copies only in this page are said, what stays is said without "anything not sent yet", which they are too.
 * After the operator account's end the count and what stays are said in that account's own words
 * ({@link operatorUnsentLine}, SIGN_IN_ENDED_KEPT_OPERATOR): no browser opens it to send them. Of the owed copies only
 * those in this page are said there, which go with the session; its sign-out's question says those the copy keeps.
 */
export function clientEndLine(notice: string, unsent: number | null, owed: OwedCopies = NO_OWED_COPIES): string {
  const inPage = owedCopiesLine(owed.inPage, "inPage");
  // The given-up versions, each line right after the waiting copies' line of its kind: those kept at rest stay.
  const givenUpInPage = givenUpLine(owed.givenUpInPage ?? 0, "inPage");
  if (operatorEndLine(notice)) return [notice, operatorUnsentLine(unsent), inPage, givenUpInPage, SIGN_IN_ENDED_KEPT_OPERATOR].filter((l): l is string => !!l).join(" ");
  const stays = inPage === undefined && givenUpInPage === undefined ? SIGN_IN_ENDED_KEPT : SIGN_IN_ENDED_KEPT_COPY;
  const givenUpStay = givenUpLine((owed.givenUpAtRest ?? 0) + (owed.givenUpHeld ?? 0), "stays");
  return [notice, unsentLine(unsent), owedCopiesLine(owed.atRest, "stays"), givenUpStay, inPage, givenUpInPage, stays].filter((l): l is string => !!l).join(" ");
}

/**
 * The address the first screen offers "Sign in" to first after an end said with [notice] (App signOut's knownEmail):
 * [email], the ended session's, except after the operator account's end. No browser opens that account, so the first
 * screen then shows as for a browser that knows no account, the operator line its one notice.
 */
export function firstScreenAccount(notice: string | undefined, email: string | undefined): string | undefined {
  return operatorEndLine(notice) ? undefined : email;
}

/**
 * Whether [notice] is the operator account's end, as the browser says it: the operator line, alone or first in the
 * card's line ({@link clientEndLine}). No browser opens that account, its copy here included, so the card after that end
 * offers neither the sign-in nor the copy.
 */
export function operatorEndLine(notice: string | undefined): boolean {
  return notice !== undefined && notice.startsWith(OPERATOR_NOT_ON_WEB);
}

/**
 * A held session the server ended: the offline copy is on for its account and the record carries no pair. A lock
 * there keeps the pair (session.ts), so a held record without one exists only after the server ended the session:
 * through {@link endSessionByServer}, or a refused refresh that dropped the pair before a reload.
 */
export function endedByServer(s: Session | null): boolean {
  return s !== null && s.tokens === null && tokensKeptAcrossLock(s.userId);
}

/**
 * A held session that ended in this browser because it could not be confirmed with its server in time (api/client.ts
 * noTryLeft: its token is kept for the next sign-in, session.ts unconfirmedRefresh). No server ended it: the card and the
 * copy's notice say that end ({@link SESSION_NOT_CONFIRMED}), never "the server signed this browser out".
 */
export function endedUnconfirmed(userId: string | null): boolean {
  if (userId === null) return false;
  if (endedUnconfirmedInThisDocument(userId)) return true;
  let s: Session | null = null;
  try {
    s = loadSession();
  } catch {
    s = null; // storage unreachable: the record says nothing
  }
  if (s !== null && s.userId === userId && s.endedUnconfirmed === true) return true;
  return unconfirmedRefresh(userId) !== null;
}

/** The line said where a session ends: the browser's own end for a session it could not confirm, else the server's. */
export function sessionEndLine(kind: SessionEndKind): string {
  return kind === "unconfirmed" ? SESSION_NOT_CONFIRMED : kind === "revoked" ? "This device's access was revoked." : "Your session ended — sign in again.";
}

/**
 * The line of a sign-out that deletes this browser's copy (App signOut) about the changes it held unsent: for a session
 * that ended, the count of the changes lost with it ({@link UNSENT_LOST_SESSION_ENDED_MANY}); for a session this browser
 * could not confirm, the count in a line of its own ({@link UNSENT_LOST_NOT_CONFIRMED}); for a session the server
 * revoked, the count of changes lost with this browser's copy ({@link unsentLine}: a browser whose copy is no longer
 * chosen still holds its queue until this sign-out deletes it). The person's own sign-out asked before, with its count,
 * so it says none. Then the owed copies [owed], counted apart from the changes: those the copy kept go with it, and
 * those only in this page go with the session. [notice] first where there is one.
 */
export function lostChangesLine(kind: "user" | SessionEndKind, notice: string | undefined, unsynced: number, owed: OwedCopies = NO_OWED_COPIES): string | undefined {
  // The given-up versions, each line right after the waiting copies' line of its kind; those the held copies keep stay
  // with them (an end that counts them here leaves the held copies).
  const lines = [
    kind === "user" ? undefined : lostCountLine(kind, unsynced),
    owedCopiesLine(owed.atRest, "removed"),
    givenUpLine(owed.givenUpAtRest ?? 0, "removed"),
    owedCopiesLine(owed.inPage, "inPage"),
    givenUpLine(owed.givenUpInPage ?? 0, "inPage"),
    givenUpLine(owed.givenUpHeld ?? 0, "stays"),
  ].filter((l): l is string => l !== undefined);
  if (lines.length === 0) return notice;
  return [notice, ...lines].filter(Boolean).join(" ");
}

/** {@link lostChangesLine}'s count of the [unsynced] changes a sign-out after an end of [kind] deletes (none for 0). */
function lostCountLine(kind: SessionEndKind, unsynced: number): string | undefined {
  if (unsynced <= 0) return undefined;
  if (kind === "revoked") return unsentLine(unsynced);
  if (kind === "expired") return unsynced === 1 ? UNSENT_LOST_SESSION_ENDED_ONE : fill(UNSENT_LOST_SESSION_ENDED_MANY, String(unsynced));
  return unsynced === 1 ? UNSENT_LOST_NOT_CONFIRMED_ONE : fill(UNSENT_LOST_NOT_CONFIRMED, String(unsynced));
}

/**
 * The notice of a landing on the first screen for a session that ended elsewhere while this tab held it open (signed out
 * in another tab, or another account signed in on this browser): [notice], then the owed copies only in this page's
 * memory, which go with the page ([owed].inPage). The copy at rest is not this landing's: what it keeps is said by the
 * end that removes it, or stays with it.
 */
export function landedElsewhereNotice(notice: string, owed: OwedCopies = NO_OWED_COPIES): string {
  return [notice, owedCopiesLine(owed.inPage, "inPage"), givenUpLine(owed.givenUpInPage ?? 0, "inPage")].filter((l): l is string => l !== undefined).join(" ");
}

/**
 * The notice above the unlock card a session the server ended (or this browser could not confirm) lands on, with the
 * offline copy kept: the end's [line] and the count of changes kept ([kept]). The card says a session not confirmed
 * itself (Welcome), so the notice does not say it again unless the end came with a notice of its own ([notice]).
 */
export function heldEndNotice(kind: SessionEndKind, notice: string | undefined, line: string, kept: string | undefined): string {
  return [kind === "unconfirmed" && notice === undefined ? undefined : line, kept].filter(Boolean).join(" ");
}

/**
 * The line App adds to its notice when the server ended the session and the copy stays: the changes its kept queue holds,
 * then the owed copies [owed], counted apart from them: those the copy keeps stay with it, and the next sign-in sends
 * them; those only in this page go with the session. None where there is none of either.
 */
export function keptChangesLine(unsent: number, owed: OwedCopies = NO_OWED_COPIES): string | undefined {
  const changes = unsent <= 0 ? undefined : unsent === 1 ? KEPT_CHANGES_ONE : fill(KEPT_CHANGES_MANY, String(unsent));
  // The given-up versions, each line right after the waiting copies' line of its kind: those the copy and the held
  // copies keep stay, those only in this page go with it.
  const lines = [
    changes,
    owedCopiesLine(owed.atRest, "stays"),
    givenUpLine((owed.givenUpAtRest ?? 0) + (owed.givenUpHeld ?? 0), "stays"),
    owedCopiesLine(owed.inPage, "inPage"),
    givenUpLine(owed.givenUpInPage ?? 0, "inPage"),
  ].filter((l): l is string => l !== undefined);
  return lines.length === 0 ? undefined : lines.join(" ");
}
