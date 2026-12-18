import {
  ApiError,
  CardNotVerifiedError,
  RefreshUnansweredError,
  SessionEndedElsewhereError,
  SessionNotConfirmedError,
  StoppedCopyRefusalError,
  TrafficStoppedError,
} from "../api/client";
import type { ItemVersion, Mutation, PushResponse } from "../api/types";
import { decodeName } from "../crypto/trust/grammar";
import { type SealsAbove, sealedAboveVersions } from "./archivedfloor";
import { carryHeld, type CopyDeletion, deleteCopy, type HeldCarried, heldCopiesAtRest, heldRowKey, markCopyStopped, readWaiting, readWaitingFlagged, sharedVaultAtRest, type WaitingRead } from "./idbcache";
import { COPY_BEING_REMOVED_PREFIX, copySealed, REMOVAL_SEALED, WIPE_OWED_PREFIX } from "./copyseal";
import { counterJumped, markRestoreStop, restoreStopped } from "./restorestop";
import { givenUpIdsAtRestRead, HOLDING_MS, owedCopyIdsAtRest } from "./store";

/**
 * A server's policy that forbids the offline copy: before this browser wipes the copy it keeps of
 * an account, it tries ONCE to send the changes that wait in it, then wipes as specified, whatever the attempt brought,
 * and says afterwards how many changes could not be sent. A change is sent only where this browser may write to its
 * vault at that moment ({@link MayWrite}); where no account is open in this tab, that is the personal vault alone, and every other change counts as one that could not be sent.
 *
 * Once means one run through what waits, in the server's batches, no second try, no waiting for a connection, no
 * question to the person. Every request is sent only while this tab still holds the copy's own account's session,
 * checked at that request; each request has its own limit, and the whole attempt has one limit from its start, a refresh
 * of the session included: past it the wipe follows, whatever is in flight. One run per copy at a time across the
 * browser's tabs; from the moment the policy is read nothing new is queued into the copy (the store refuses the change,
 * {@link policyForbidsCopy}). The number is read from the copy at the moment it is wiped, by the run that wipes it, and
 * a change counts as sent only when the server's own answer says it took it; one whose request went out without an
 * answer in time may or may not have arrived, and is said as that. The notice is kept apart from the copy (the server's
 * name and the numbers, nothing of the content) and said once, and only when the copy is really gone.
 *
 * One exception to "whatever the attempt brought": a push the transport held back in front of the network for the
 * server's card (the card did not verify in this page load, or its read had not settled by the attempt's limit), or
 * that its traffic gate refused before it left (the pin forked at the moment of the try), left nothing, so the copy is
 * not wiped then: it stays closed for new changes, and the wipe waits until the card verifies. The same holds for a try
 * that ends unanswered while the card does not verify, whatever ended it. The copy's own stop after a jump of the
 * server's counter is not such a refusal.
 */

/** The server's batch limit for `POST /sync/push` (spec 03 §5), as the store's own drain sends. */
export const POLICY_WIPE_BATCH = 200;
/** Each request's own limit in the one attempt: past it the request is one whose answer did not come in time. */
export const POLICY_WIPE_REQUEST_LIMIT_MS = 30_000;
/** The whole attempt's one limit, from its start, whatever is in flight then: the wipe follows by this time. */
export const POLICY_WIPE_ATTEMPT_LIMIT_MS = 60_000;
/** How long the wipe itself is waited for before it is said as not made yet (a connection that does not close). */
export const POLICY_WIPE_DELETE_WAIT_MS = 10_000;

/**
 * One push of the attempt, with the limit's signal. [left], where the sender can tell it, says whether the push sent with
 * that signal was handed to the network (the transport's own record); without it a push is taken as handed on.
 * Its `cardHeld`, where the sender can tell it, says whether the server's card does not verify at this moment (withheld in
 * this page load, or its pin forked or damaged); without it the card is taken as verified.
 */
export type SendOnce = ((mutations: Mutation[], signal: AbortSignal) => Promise<PushResponse>) & {
  readonly left?: (signal: AbortSignal) => boolean;
  readonly cardHeld?: () => boolean;
  /**
   * Where the sender can ask it: the vaults the server names as no longer served to the account since the copy's cursor
   * [since] (its sync answer's removed grants), asked once before the copy is removed, so that the copy of a vault the
   * server withholds is held, never wiped before this browser learns of it. Rejects where the server did not answer, and
   * where it answered with a full list (never asked for at a cursor above 0: the store refuses it as a possible rollback).
   */
  readonly removedSince?: (since: number) => Promise<readonly string[]>;
  /** Where the sender can ask it: [itemId]'s archived versions, read with the same checks as a push. */
  readonly versionsOf?: (itemId: string) => Promise<readonly ItemVersion[]>;
  /**
   * Where the account is open in the tab: [m], a put over a flagged row, sealed again above the item's archived
   * [versions] that open, as the store's own sends seal it; null where it cannot be sealed here.
   */
  readonly sealAbove?: (m: Mutation, versions: readonly ItemVersion[]) => Mutation | null;
};

/** A sender's refusal: this tab no longer holds the copy's account's session, so nothing more is sent. */
export class NotThisAccountError extends Error {
  constructor() {
    super("this tab no longer holds the session of the copy's account");
    this.name = "NotThisAccountError";
  }
}

/**
 * A sender's refusal: the copy carries its own stop after a jump of the server's counter (vault/restorestop.ts), read
 * from the copy as the batch is handed over, so nothing more of it is sent (the browser may have refused the mark
 * outside the copy that the transport's gate reads).
 */
export class CopyStoppedError extends Error {
  constructor() {
    super("the copy stopped after a jump of the server's counter");
    this.name = "CopyStoppedError";
  }
}

/** The clock the attempt's limits run on (a test drives its own). */
export interface PolicyWipeClock {
  now(): number;
  /** Calls [fn] after [ms]; the result cancels it. */
  after(ms: number, fn: () => void): () => void;
}

const realClock: PolicyWipeClock = {
  now: () => Date.now(),
  after: (ms, fn) => {
    const t = setTimeout(fn, ms);
    return () => clearTimeout(t);
  },
};

export interface PolicyWipeLimits {
  readonly requestMs?: number;
  readonly attemptMs?: number;
  readonly deleteWaitMs?: number;
  /** How long a held removal's read of the copy is waited for ({@link POLICY_HELD_READ_MS}). */
  readonly heldReadMs?: number;
  readonly clock?: PolicyWipeClock;
  /**
   * The open page of the account, where one is (vault/store.ts owedCopiesGoneWith): of the owed conflict copies the copy
   * kept at the removal (by item), those that went with it once the move of the page's own into its memory has ended,
   * and of those, the ones whose put left in the page's one send before the removal and got no answer. Absent: every
   * one the copy kept went with it, and no put of one left. Asked again with the items of the newer versions whose
   * conflict copies were given up that the copy kept: those that went with it are its two counts together.
   */
  readonly owedGoneWith?: (atRest: readonly string[]) => Promise<{ readonly gone: number; readonly unsure: number }>;
}

/**
 * How long the run of a removal held from an earlier run waits for its read of the copy: the bound of a start's read of
 * the copy's own stop (ui/opensession.ts START_STOP_READ_MS). That read waits behind a deletion of the copy that another
 * live tab asked for and a connection holds up; one that does not come back in time leaves the copy as it is for this
 * run, the removal still owed.
 */
export const POLICY_HELD_READ_MS = 2_000;

/**
 * How the run of sends ended. `never_left`: a push was held back in front of the network, by the card's check before a
 * credential (the server's card did not verify in this page load, or its read had not settled by the attempt's limit),
 * or by the traffic gate's refusal before it left ({@link heldByGate}): nothing of it left, so nothing of it may have arrived, and the wipe waits for the card ({@link runOnceMarked}).
 * Also a try that ended unanswered while the card did not verify ({@link SendOnce.cardHeld}): nothing of it is counted.
 */
export type AttemptEnd = "done" | "no_session" | "not_this_account" | "copy_stopped" | "failed" | "limit" | "never_left";

export interface SentOnce {
  /** The changes the server's own answer says it took (applied, or a duplicate of one it had). */
  readonly taken: ReadonlySet<string>;
  /** The changes whose request went out and whose answer did not come in time, or could not be read: they may or may
   *  not have arrived. */
  readonly unsure: ReadonlySet<string>;
  /** Push requests made. */
  readonly requests: number;
  readonly end: AttemptEnd;
}

/** The statuses that mean the server took the change. */
const TAKEN = new Set(["applied", "duplicate"]);

/**
 * Whether the server's answer [status] to [m] means it took the change. A change answered with a conflict is judged by
 * what the server did with it: a put over a newer version IS stored (the server keeps the version it displaced in the
 * item's history), so it counts as sent; only a deletion over a newer edit is not made (the item stays as that edit
 * left it). No copy of a displaced version is made during the attempt: it would be a new change into a copy that is
 * being removed, and the displaced version is in the item's history at the server.
 */
export function tookChange(m: Mutation, status: string): boolean {
  return TAKEN.has(status) || (status === "conflict" && m.op === "put");
}

/**
 * Whether a request that failed with [e] may have reached the server and been taken. Nothing went out for a sender's
 * own refusal or the gate's refusal before sending; the server answered and took nothing for its own refusal (a 4xx,
 * or a 500 of the one transaction). Anything else (no answer, an answer past the limit, cut off, unreadable, not the
 * server's own, a front's 502 or 504) leaves it unknown. A renewal of the session that failed is raised only after the
 * server answered the request itself with its 401, which took nothing ({@link afterRefusedSession}): that request did
 * not arrive, whatever became of the renewal.
 */
function mayHaveArrived(e: unknown): boolean {
  if (e instanceof NotThisAccountError || e instanceof CardNotVerifiedError) return false;
  if (afterRefusedSession(e)) return false;
  if (e instanceof TrafficStoppedError) return e.sent;
  if (e instanceof ApiError && e.status >= 400) return e.status === 502 || e.status === 504;
  return true;
}

/** Whether a request that failed with [e] left and may have reached the server ({@link mayHaveArrived}'s rule). */
export function requestMayHaveArrived(e: unknown): boolean {
  return mayHaveArrived(e);
}

/**
 * Whether [e] is a refusal of the origin's traffic before the request left: the card's check held it back (the card did
 * not verify at the moment of the try) or the traffic gate stopped it (a forked or damaged pin, no pin in force). Told by
 * the error's type and its `sent`; the copy's own stop ({@link StoppedCopyRefusalError}, {@link CopyStoppedError}) is not one.
 * The same holds for a request answered 401 whose renewal of the session the card's check held back: the transport says
 * that renewal as one that got no answer ({@link RefreshUnansweredError}) with the card's refusal as its `cause`, and the
 * 401 took nothing, so the try counts as held back too. (A stop of the gate met by the renewal reaches here unwrapped:
 * that try is told by the card's state when it ended, {@link SendOnce.cardHeld}.)
 */
function heldByGate(e: unknown): boolean {
  if (e instanceof CardNotVerifiedError) return true;
  if (e instanceof RefreshUnansweredError && e.cause instanceof CardNotVerifiedError) return true;
  return e instanceof TrafficStoppedError && !e.sent && !(e instanceof StoppedCopyRefusalError);
}

/**
 * Whether [e] is a renewal of the session that failed after the server answered the request with its 401: no answer to
 * the renewal, the session not confirmed, or ended in another tab. The transport raises these only there, never for a
 * request that has not been answered 401, so the request itself took nothing.
 */
function afterRefusedSession(e: unknown): boolean {
  return e instanceof RefreshUnansweredError || e instanceof SessionNotConfirmedError || e instanceof SessionEndedElsewhereError;
}

/**
 * The question the one attempt asks of every change, at the moment its request is handed to the transport: may this
 * browser write to [vaultId] now. The open store's `mayWrite` where this tab has the account open; otherwise only the
 * personal vault this browser's own session record names (ui/session.ts policyWipeQuestion). A change it holds back is
 * not sent and counts as one that could not be sent.
 */
export type MayWrite = (vaultId: string) => boolean;

/** The question when nothing may be sent (a wipe tried again, which sends nothing). */
export const NOTHING_MAY_BE_WRITTEN: MayWrite = () => false;

/** Whether [mayWrite] lets a change through: it names a vault and the question says yes for it; a question that throws says no. */
function allowedBy(mayWrite: MayWrite): (m: Mutation) => boolean {
  return (m) => {
    try {
      return typeof m.vaultId === "string" && mayWrite(m.vaultId) === true;
    } catch {
      return false;
    }
  };
}

/** [p] within [ms] on [clock]: its answer, what it threw, or the limit. */
function within<T>(p: Promise<T>, ms: number, clock: PolicyWipeClock): Promise<{ kind: "answer"; value: T } | { kind: "error"; e: unknown } | { kind: "limit" }> {
  return new Promise((resolve) => {
    const stop = clock.after(ms, () => resolve({ kind: "limit" }));
    p.then(
      (value) => resolve({ kind: "answer", value }),
      (e: unknown) => resolve({ kind: "error", e }),
    ).finally(stop);
  });
}

/**
 * [pending] made ready for the one attempt as the store's own sends make it: each put over a row the server holds with
 * the conflict flag, as the copy keeps it ([flagged], read with [pending]; null: every put, as the copy's flags could not
 * be read), is sealed again above the item's archived versions that open ({@link SendOnce.sealAbove}), read once per item
 * through [send] itself ({@link SendOnce.versionsOf}: the session and card checks of a push), each read under the
 * request's limit. An item whose versions cannot be read, cannot be opened here (no account open in the tab), or whose
 * vault [may] not be written to now sends nothing: every change of it stays out, and counts as not sent. A read refused
 * as a push would be refused ends the attempt as that push would end it. Where [flagged] was not given at all (a caller
 * the type could not hold to it), every item with a put is held back the same way, and nothing is read.
 */
async function aboveArchivedOnce(
  pending: readonly Mutation[],
  send: SendOnce,
  may: (m: Mutation) => boolean,
  flagged: ReadonlySet<string> | null | undefined,
  limits: { requestMs: number; deadline: number; clock: PolicyWipeClock },
): Promise<{ readonly ready: Mutation[] } | { readonly end: AttemptEnd }> {
  if (!pending.some((m) => m.op === "put")) return { ready: [...pending] };
  if (flagged === undefined) {
    const withPut = new Set(pending.filter((m) => m.op === "put").map((m) => m.itemId));
    return { ready: pending.filter((m) => !withPut.has(m.itemId)) };
  }
  const over = (m: Mutation): boolean => m.op === "put" && (flagged === null || flagged.has(m.itemId));
  const { versionsOf, sealAbove } = send;
  const held = new Set<string>();
  const versions = new Map<string, readonly ItemVersion[]>();
  for (const m of pending) {
    if (!over(m) || held.has(m.itemId) || versions.has(m.itemId)) continue;
    if (versionsOf === undefined || sealAbove === undefined || !may(m)) {
      held.add(m.itemId);
      continue;
    }
    const left = limits.deadline - limits.clock.now();
    if (left <= 0) return { end: "limit" };
    let asked: Promise<readonly ItemVersion[]>;
    try {
      asked = versionsOf(m.itemId);
    } catch (e) {
      asked = Promise.reject(e);
    }
    const got = await within(asked, Math.min(limits.requestMs, left), limits.clock);
    if (got.kind === "answer") {
      versions.set(m.itemId, got.value);
      continue;
    }
    if (got.kind === "error") {
      if (got.e instanceof NotThisAccountError) return { end: "not_this_account" };
      if (got.e instanceof CopyStoppedError) return { end: "copy_stopped" };
      if (send.cardHeld?.() === true || heldByGate(got.e)) return { end: "never_left" };
    } else if (limits.deadline - limits.clock.now() <= 0) {
      return { end: "limit" };
    }
    held.add(m.itemId);
  }
  const ready: Mutation[] = [];
  for (const m of pending) {
    if (held.has(m.itemId)) continue;
    if (!over(m)) {
      ready.push(m);
      continue;
    }
    const v = versions.get(m.itemId);
    let sealed: Mutation | null = null;
    try {
      sealed = v === undefined || sealAbove === undefined ? null : sealAbove(m, v);
    } catch {
      sealed = null;
    }
    if (sealed === null) held.add(m.itemId);
    else ready.push(sealed);
  }
  // An item held back late (its put could not be sealed) keeps its earlier changes back too.
  return { ready: ready.filter((m) => !held.has(m.itemId)) };
}

/**
 * Sends [pending] once through [send] (null: nothing is sent), in the server's batches, until the first request that
 * fails, or the attempt's limit at [deadline] on [clock]: then whatever is in flight is cut off and the run ends. Each
 * request also has its own limit ([requestMs]). A change is handed to [send] only where [mayWrite] says yes for its vault
 * in the same step (a question that throws says no); one it holds back is neither taken nor unsure, so it is counted as
 * not sent, and a batch it holds back whole makes no request. A put over a flagged row ([flaggedAtRest]: the items whose
 * row the copy keeps flagged, read with [pending], {@link readWaitingFlagged}; null where they could not be read, which
 * counts every put; a caller that means none passes an empty set) leaves only sealed above the item's archived versions,
 * read first ({@link aboveArchivedOnce}); one that cannot be sealed so is held back the same way. [flaggedAtRest] has no
 * default: left out, every put is held back. Never throws.
 */
export async function sendWaitingOnce(
  pending: readonly Mutation[],
  send: SendOnce | null,
  mayWrite: MayWrite,
  flaggedAtRest: ReadonlySet<string> | null,
  opts: { requestMs?: number; deadline?: number; clock?: PolicyWipeClock } = {},
): Promise<SentOnce> {
  const clock = opts.clock ?? realClock;
  const requestMs = opts.requestMs ?? POLICY_WIPE_REQUEST_LIMIT_MS;
  const deadline = opts.deadline ?? clock.now() + POLICY_WIPE_ATTEMPT_LIMIT_MS;
  const taken = new Set<string>();
  const unsure = new Set<string>();
  let requests = 0;
  if (send === null) return { taken, unsure, requests, end: "no_session" };
  const may = allowedBy(mayWrite);
  // Anything else than a set or null in its place (left out, or the options where it should stand) is not given.
  const given = flaggedAtRest === null || typeof (flaggedAtRest as { has?: unknown } | undefined)?.has === "function" ? flaggedAtRest : undefined;
  const made = await aboveArchivedOnce(pending, send, may, given, { requestMs, deadline, clock });
  if ("end" in made) return { taken, unsure, requests, end: made.end };
  const ready = made.ready;
  for (let at = 0; at < ready.length; at += POLICY_WIPE_BATCH) {
    const left = deadline - clock.now();
    if (left <= 0) return { taken, unsure, requests, end: "limit" };
    // Asked here, in the same step as the hand-over below (nothing is awaited between them).
    const batch = ready.slice(at, at + POLICY_WIPE_BATCH).filter(may);
    if (batch.length === 0) continue;
    const limit = new AbortController();
    type Outcome = { kind: "answer"; resp: PushResponse } | { kind: "error"; e: unknown } | { kind: "limit" };
    const outcome = await new Promise<Outcome>((resolve) => {
      const stopRequest = clock.after(requestMs, () => limit.abort());
      const stopAttempt = clock.after(left, () => {
        stopRequest();
        limit.abort(); // whatever is in flight is cut off: a re-send after a refresh then never leaves
        resolve({ kind: "limit" });
      });
      let p: Promise<PushResponse>;
      try {
        p = send(batch, limit.signal);
      } catch (e) {
        p = Promise.reject(e);
      }
      requests++;
      p.then(
        (resp) => resolve({ kind: "answer", resp }),
        (e: unknown) => resolve({ kind: "error", e }),
      ).finally(() => {
        stopRequest();
        stopAttempt();
      });
    });
    // A push the transport never handed to the network (it still waited for the card's check when the limit came, or the
    // check held it back) left nothing: it is not one that may have arrived.
    const neverLeft = send.left?.(limit.signal) === false;
    // A try that ends, unanswered, while the server's card does not verify (withheld, or its pin forked or damaged) is
    // held by the card whatever ended it: a push answered 401 whose renewal's answer the gate then dropped at a fork
    // took nothing, and nothing else of such a try is counted either. The wipe waits for the card.
    const cardHeld = send.cardHeld?.() === true;
    if (outcome.kind === "limit") {
      if (neverLeft || cardHeld) return { taken, unsure, requests: requests - 1, end: "never_left" };
      for (const m of batch) unsure.add(m.mutationId);
      return { taken, unsure, requests, end: "limit" };
    }
    if (outcome.kind === "error") {
      if (outcome.e instanceof NotThisAccountError) return { taken, unsure, requests: requests - 1, end: "not_this_account" };
      if (outcome.e instanceof CopyStoppedError) return { taken, unsure, requests: requests - 1, end: "copy_stopped" };
      if (cardHeld || heldByGate(outcome.e) || (neverLeft && !(outcome.e instanceof TrafficStoppedError))) return { taken, unsure, requests: requests - 1, end: "never_left" };
      if (mayHaveArrived(outcome.e)) for (const m of batch) unsure.add(m.mutationId);
      return { taken, unsure, requests, end: "failed" }; // the first request that fails ends the run: no second try
    }
    const byId = new Map(outcome.resp.results.map((r) => [r.mutationId, r.status]));
    for (const m of batch) {
      const status = byId.get(m.mutationId);
      if (status === undefined) unsure.add(m.mutationId); // the answer does not say: it cannot be told
      else if (tookChange(m, status)) taken.add(m.mutationId);
    }
  }
  return { taken, unsure, requests, end: "done" };
}

/**
 * The one attempt's sender for [userId]'s copy, or null when this tab holds no live session of that account (none at
 * all, a session the server ended, or a pair that belongs to a sign-in under way): then nothing is sent. The same is
 * checked again at every request, in the same step that hands it to the transport (which sets the request's token
 * before it yields): once the tab holds no session of that account (signed out, signed in to another account, ended by
 * the server), the request is refused with {@link NotThisAccountError} and nothing more is sent.
 *
 * The sender asks [mayWrite] itself (the question {@link sendWaitingOnce} asks, ui/session.ts policyWipeQuestion): of each
 * batch it is handed, whoever hands it, only the changes the question allows in that same step are sent, and a batch it
 * holds back whole makes no request (it answers with no result for any change).
 *
 * Before each batch the copy's own stop after a jump of the server's counter is read again, from the copy (the browser
 * may have refused the mark outside it, which the transport's gate reads): once the copy carries it, the batch is
 * refused with {@link CopyStoppedError} and nothing more is sent. The checks above follow that read, in the step that
 * hands the batch to the transport.
 *
 * A put over a row the copy keeps flagged leaves only sealed above the item's archived versions, read through [wire]
 * under the same checks as a push and opened with [account], the account open in the tab; where none is open, such a
 * put is not sent ({@link sendWaitingOnce}).
 */
export function senderForCopy(
  client: { getTokens(): unknown; boundUserId: string | null; handedOn?(signal: AbortSignal): boolean; cardFirst?: { held(): boolean } },
  wire: {
    pushMutations(mutations: Mutation[], opts: { signal?: AbortSignal }): Promise<PushResponse>;
    sync?(since: number): Promise<{ readonly removedGrants: readonly string[]; readonly full?: boolean }>;
    itemVersions?(itemId: string): Promise<{ readonly versions: readonly ItemVersion[] }>;
  },
  userId: string,
  mayWrite: MayWrite,
  account?: SealsAbove,
): SendOnce | null {
  const holds = (): boolean => client.getTokens() !== null && client.boundUserId === userId;
  if (!holds()) return null;
  const may = allowedBy(mayWrite);
  const send = async (mutations: Mutation[], signal: AbortSignal): Promise<PushResponse> => {
    const copy = await readWaiting(userId);
    if (copy.kind === "read" && copy.stopped) throw new CopyStoppedError();
    if (!holds()) throw new NotThisAccountError();
    const allowed = mutations.filter(may);
    return allowed.length === 0 ? { rev: 0, results: [] } : wire.pushMutations(allowed, { signal });
  };
  // The transport says whether the push was handed to the network (a client that cannot tell: taken as handed on).
  const handedOn = client.handedOn;
  const told: {
    left?: (signal: AbortSignal) => boolean;
    cardHeld: () => boolean;
    removedSince?: (since: number) => Promise<readonly string[]>;
    versionsOf?: (itemId: string) => Promise<readonly ItemVersion[]>;
    sealAbove?: (m: Mutation, versions: readonly ItemVersion[]) => Mutation | null;
  } = {
    // The card's state as the transport's card check reads it, asked when a try has ended (no card check: verified).
    cardHeld: () => client.cardFirst?.held() === true,
  };
  // An item's archived versions, asked with the same checks as a send.
  const itemVersions = wire.itemVersions;
  if (itemVersions !== undefined) {
    told.versionsOf = async (itemId: string): Promise<readonly ItemVersion[]> => {
      const copy = await readWaiting(userId);
      if (copy.kind === "read" && copy.stopped) throw new CopyStoppedError();
      if (!holds()) throw new NotThisAccountError();
      return (await itemVersions.call(wire, itemId)).versions;
    };
  }
  if (account !== undefined) told.sealAbove = (m: Mutation, versions: readonly ItemVersion[]) => sealedAboveVersions(account, m, versions);
  if (handedOn !== undefined) told.left = (signal: AbortSignal) => handedOn.call(client, signal);
  // The server's word on the vaults it no longer serves to the account, asked with the same checks as a send.
  const sync = wire.sync;
  if (sync !== undefined) {
    told.removedSince = async (since: number): Promise<readonly string[]> => {
      const copy = await readWaiting(userId);
      if (copy.kind === "read" && copy.stopped) throw new CopyStoppedError();
      if (!holds()) throw new NotThisAccountError();
      const answer = await sync.call(wire, since);
      // A full list at a cursor above 0 says nothing of what was removed since it (vault/store.ts refuses it the same way).
      if (answer.full === true && since > 0) throw new Error("an unsolicited full list at a cursor above 0: nothing is learned from it");
      return answer.removedGrants;
    };
  }
  return Object.assign(send, told);
}

/** The server's name as the person knows it here: the pinned card's name, or its address when the card names none. */
export function serverNameOf(pins: { pinFor(origin: string): { name: string } | null }, origin: string): string {
  const pin = pins.pinFor(origin);
  const name = pin ? decodeName(pin.name) ?? "" : "";
  return name !== "" ? name : origin;
}

// ---- The freeze: nothing new is queued into a copy the policy forbids ----

/**
 * §E.4 policy row: the LAST-KNOWN `offlineCacheAllowed === false` pin, device-wide (every tab of the origin reads it at
 * once), written on every policy read that forbids the copy (ui/session.ts applyOrgOfflineCachePolicy) and removed on one
 * that allows it. Presence = forbidden.
 */
export const ORG_CACHE_OFF_KEY = "andvari.orgCacheOff";

/**
 * Whether the server's policy forbids the offline copy, as last read on this browser. A store whose copy is still open
 * then queues nothing new into it and does not send from it: the policy's one attempt does that, then wipes it.
 */
export function policyForbidsCopy(): boolean {
  try {
    return localStorage.getItem(ORG_CACHE_OFF_KEY) !== null;
  } catch {
    return false;
  }
}

/** The copies a server's policy is removing now (vault/copyseal.ts, where the seal reads it too). */
export { COPY_BEING_REMOVED_PREFIX };

/** The mark's value while the copy's deletion is held up by a connection of another tab that keeps it open. */
const REMOVAL_BLOCKED = "blocked";

/** The mark's value while the removal's one try waits for the server's card to verify (nothing left, nothing wiped). */
const REMOVAL_HELD = "held";

/** The mark's value while the removal is held because the server's word on the vaults it no longer serves could not be
 *  learned (nothing sent, nothing wiped): the rule's next read tries again. */
const REMOVAL_WAITS = "waits";

/** Marks [userId]'s copy as being removed: its store queues nothing new into it from this moment. A mark that says the
 *  removal is held up stays as it is: a new run does not make it "in a moment" again; so does a sealed copy's. */
export function markCopyBeingRemoved(userId: string): void {
  try {
    const now = localStorage.getItem(COPY_BEING_REMOVED_PREFIX + userId);
    if (now === REMOVAL_BLOCKED || now === REMOVAL_SEALED) return;
    localStorage.setItem(COPY_BEING_REMOVED_PREFIX + userId, String(Date.now()));
  } catch {
    /* storage unreachable: the store cannot read the mark either */
  }
}

/** [userId]'s mark says whether its removal is held up now (another tab keeps the copy open) or is under way. */
function markRemoval(userId: string, blocked: boolean): void {
  try {
    localStorage.setItem(COPY_BEING_REMOVED_PREFIX + userId, blocked ? REMOVAL_BLOCKED : String(Date.now()));
  } catch {
    /* storage unreachable */
  }
}

/** Whether [userId]'s copy is being removed and its deletion is held up by another tab that keeps it open (any tab). */
export function copyRemovalBlocked(userId: string): boolean {
  try {
    return localStorage.getItem(COPY_BEING_REMOVED_PREFIX + userId) === REMOVAL_BLOCKED;
  } catch {
    return false;
  }
}

/**
 * [userId]'s removal waits for the server's card: its one try was held back and nothing was wiped, so a change refused
 * meanwhile says so, not "in a moment". Only a mark of a removal under way turns so; the next run marks it under way
 * again ({@link markCopyBeingRemoved}).
 */
function markCopyRemovalHeld(userId: string): void {
  try {
    const now = localStorage.getItem(COPY_BEING_REMOVED_PREFIX + userId);
    if (now === null || now === REMOVAL_BLOCKED) return;
    localStorage.setItem(COPY_BEING_REMOVED_PREFIX + userId, REMOVAL_HELD);
  } catch {
    /* storage unreachable */
  }
}

/** Whether [userId]'s removal waits for the server's card to verify (any tab). */
export function copyRemovalHeld(userId: string): boolean {
  try {
    return localStorage.getItem(COPY_BEING_REMOVED_PREFIX + userId) === REMOVAL_HELD;
  } catch {
    return false;
  }
}

/**
 * [userId]'s removal is held because nothing could be learned of the vaults the server no longer serves: nothing was
 * sent or wiped, so a change refused meanwhile says it waits to hear from the server, not "in a moment". Only a mark of a
 * removal under way turns so; the next run marks it under way again ({@link markCopyBeingRemoved}).
 */
function markCopyRemovalWaits(userId: string): void {
  try {
    const now = localStorage.getItem(COPY_BEING_REMOVED_PREFIX + userId);
    if (now === null || now === REMOVAL_BLOCKED) return;
    localStorage.setItem(COPY_BEING_REMOVED_PREFIX + userId, REMOVAL_WAITS);
  } catch {
    /* storage unreachable */
  }
}

/**
 * [userId]'s removal could not move the held copies out of the copy first: nothing was removed, and the copy is sealed
 * (vault/copyseal.ts) until a later run removes it, or a rule that allows the copy ends the removal.
 */
function markCopyRemovalSealed(userId: string): void {
  try {
    localStorage.setItem(COPY_BEING_REMOVED_PREFIX + userId, REMOVAL_SEALED);
  } catch {
    /* storage unreachable */
  }
}

/** Whether [userId]'s removal by a server's rule left the copy sealed (any tab). */
function copyRemovalSealed(userId: string): boolean {
  try {
    return localStorage.getItem(COPY_BEING_REMOVED_PREFIX + userId) === REMOVAL_SEALED;
  } catch {
    return false;
  }
}

/** Whether [userId]'s removal is held because the server's word on the vaults it no longer serves could not be learned (any tab). */
export function copyRemovalWaits(userId: string): boolean {
  try {
    return localStorage.getItem(COPY_BEING_REMOVED_PREFIX + userId) === REMOVAL_WAITS;
  } catch {
    return false;
  }
}

/** The refusal of a change made now while [userId]'s copy is being removed, with why the removal waits. */
export function copyRemovalRefusal(userId: string): CopyBeingRemovedError {
  return new CopyBeingRemovedError(copyRemovalBlocked(userId), copyRemovalHeld(userId), copyRemovalWaits(userId));
}

/** Ends the mark of [userId]'s copy: it is gone, or used again. */
export function clearCopyBeingRemoved(userId: string): void {
  try {
    localStorage.removeItem(COPY_BEING_REMOVED_PREFIX + userId);
  } catch {
    /* storage unreachable */
  }
}

/**
 * The copies whose own turn-off runs now (Settings' off for the account's own copy, ui/session.ts turnOwnOfflineCopyOff),
 * one device-wide key per copy, set under the copy's lock for the whole run: from before its first count to the end of
 * the deletion. Every tab reads it at once. A store of that account queues nothing into the copy meanwhile: a change
 * waits for the run to end ({@link afterOwnTurnOff}), and then goes on the live session where the copy is gone.
 */
export const OWN_TURN_OFF_PREFIX = "andvari.copyTurningOff.";

/** Marks [userId]'s copy as turned off by its own account now (the caller holds the copy's lock). */
export function markOwnTurnOff(userId: string): void {
  try {
    localStorage.setItem(OWN_TURN_OFF_PREFIX + userId, String(Date.now()));
  } catch {
    /* storage unreachable: the store cannot read the mark either */
  }
}

/** Ends that mark (the caller holds the copy's lock). */
export function clearOwnTurnOff(userId: string): void {
  try {
    localStorage.removeItem(OWN_TURN_OFF_PREFIX + userId);
  } catch {
    /* storage unreachable */
  }
}

/** Whether a turn-off of [userId]'s copy by its own account runs now (in any tab). */
export function ownTurnOffRuns(userId: string): boolean {
  try {
    return localStorage.getItem(OWN_TURN_OFF_PREFIX + userId) !== null;
  } catch {
    return false;
  }
}

/**
 * Resolves once no turn-off of [userId]'s copy by its own account runs: at once where none is marked, otherwise when the
 * copy's lock is free again. A mark found under that lock is one a run left behind (its tab closed in the middle): it is
 * cleared, unless the copy is sealed (vault/copyseal.ts): a turn-off or removal that could not move the held copies out
 * first keeps its mark until the removal owed for the copy is made. Never rejects.
 */
export async function afterOwnTurnOff(userId: string): Promise<void> {
  if (!ownTurnOffRuns(userId)) return;
  await exclusiveForCopy(userId, async () => {
    if (!copySealed(userId)) clearOwnTurnOff(userId);
  }).catch(() => {});
}

/** One device-wide key per copy whose wipe was asked for in this browser and not yet made (ui/session.ts writes it); its
 *  value is a time, after the marks of what that wipe is: {@link OWED_COPY_ONLY} where the wipe owed is one that leaves
 *  the held store, and the seal's (vault/copyseal.ts) or the end of a stop's, where they apply. */
export { WIPE_OWED_PREFIX };

/** The mark of an owed wipe that takes the copy only (a wipe that keeps the held store). */
export const OWED_COPY_ONLY = "copy-only:";

/**
 * Whether an account's end is owed for [userId]'s copy and not made yet (a wipe that takes the held store too): then
 * whichever wipe of the copy runs takes the held store with it (ui/session.ts wipeUnderLock), so a count made before it
 * counts every change not sent, those parked with a held copy included.
 */
export function owedWipeTakesHeld(userId: string): boolean {
  try {
    const owed = localStorage.getItem(WIPE_OWED_PREFIX + userId);
    return owed !== null && !owed.startsWith(OWED_COPY_ONLY);
  } catch {
    return false;
  }
}

/** The copies marked as being removed. */
function copiesBeingRemoved(): string[] {
  const out: string[] = [];
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i);
      if (k !== null && k.startsWith(COPY_BEING_REMOVED_PREFIX)) out.push(k.slice(COPY_BEING_REMOVED_PREFIX.length));
    }
  } catch {
    /* storage unreachable */
  }
  return out;
}

/** Whether [userId]'s copy is being removed by a server's policy now (in any tab). */
export function copyIsBeingRemoved(userId: string): boolean {
  try {
    return localStorage.getItem(COPY_BEING_REMOVED_PREFIX + userId) !== null;
  } catch {
    return false;
  }
}

/**
 * A policy read that allows the copy: a mark left by a run that ended without clearing it (a tab closed in the middle) is
 * cleared under the copy's lock, once no run of it is under way and no wipe of it is held.
 */
export function releaseCopiesAfterLift(): void {
  for (const copy of copiesBeingRemoved()) {
    void exclusiveForCopy(copy, async () => {
      if (!policyForbidsCopy() && heldNotice(copy) === null && !deleting.has(copy)) clearCopyBeingRemoved(copy);
    }).catch(() => {});
  }
}

/** A change made while a server's policy is removing this browser's copy: refused, so nothing is queued into it. */
export class CopyBeingRemovedError extends Error {
  /**
   * [blocked]: the removal is held up because another tab of this browser keeps the copy open (said as such). [held]:
   * the removal waits for the server's card to verify, with nothing sent or wiped (said as such). [waits]: the removal
   * is held because the server's word on the vaults it no longer serves could not be learned, with nothing sent or
   * wiped, until the rule's next read (said as such).
   */
  constructor(
    readonly blocked: boolean = false,
    readonly held: boolean = false,
    readonly waits: boolean = false,
  ) {
    super(
      blocked
        ? "the server's policy is removing this browser's offline copy, and another tab keeps it open: the change was not made"
        : held
          ? "the server's policy would remove this browser's offline copy once the server's card verifies: the change was not made"
          : waits
            ? "the server's policy would remove this browser's offline copy once the server says which vaults it no longer serves: the change was not made"
            : "the server's policy is removing this browser's offline copy: the change was not made",
    );
    this.name = "CopyBeingRemovedError";
  }
}

/**
 * A change made while the account's copy is sealed (vault/copyseal.ts): its removal could not move the held copies out
 * first, and is made at a later start. Refused, so nothing is written into a copy whose removal is owed; said as such.
 */
export class CopySealedError extends CopyBeingRemovedError {
  constructor() {
    super();
    this.message = "this browser is still removing its offline copy: the change was not made";
    this.name = "CopySealedError";
  }
}

// ---- The notice ----

/** What is said once the copy is gone: the server's name and the numbers, nothing else. */
export interface PolicyWipeNotice {
  readonly server: string;
  /** Changes that could not be sent, and are lost. Null: this browser could not read the copy, so it cannot tell. */
  readonly unsent: number | null;
  /** Changes whose request went out without an answer in time: they may or may not have arrived. */
  readonly unsure: number;
  /**
   * The held copies this browser kept through the removal (each held copy of a vault, and each vault's items set aside,
   * counted once): sealed, with their days, opened only by an unlock while the server can be reached.
   */
  readonly held: number;
  /** The changes parked with those held copies: not sent, kept with them, never counted in [unsent]. */
  readonly parked: number;
  /**
   * The owed conflict copies that went with the copy, counted apart from the changes (absent: none): those whose put
   * never left. Copies the open page kept in its memory are not counted: its later syncs send them.
   */
  readonly owed?: number;
  /** Of the owed conflict copies that went with the copy, those whose put left before the removal and got no answer (absent: none). */
  readonly owedUnsure?: number;
  /**
   * The newer versions whose conflict copies were given up that went with the copy, counted apart again (absent: none).
   * Those the open page kept in its memory are not counted, nor those the held copies keep (they stay with them).
   */
  readonly givenUp?: number;
}

/** The owed copies' counts of a notice, each only where above 0 (so that a notice with none reads as before). */
function owedOf(n: { readonly owed?: unknown; readonly owedUnsure?: unknown; readonly givenUp?: unknown }): { owed?: number; owedUnsure?: number; givenUp?: number } {
  const above = (x: unknown): number => (typeof x === "number" && Number.isSafeInteger(x) && x > 0 ? x : 0);
  const owed = above(n.owed);
  const owedUnsure = above(n.owedUnsure);
  const givenUp = above(n.givenUp);
  return { ...(owed > 0 ? { owed } : {}), ...(owedUnsure > 0 ? { owedUnsure } : {}), ...(givenUp > 0 ? { givenUp } : {}) };
}

/** A notice as it is handed to be kept or said: the counts of held copies and their parked changes, where absent, are 0. */
export type PolicyWipeNoticeIn = Omit<PolicyWipeNotice, "held" | "parked"> & { readonly held?: number; readonly parked?: number };

interface KeptNotice extends PolicyWipeNotice {
  /** Whether the copy is gone: the notice is said only then. */
  readonly gone: boolean;
}

/** Device-wide (not scoped to an account, so no account's own clean-up removes it before it is said): one entry per copy. */
export const POLICY_WIPE_NOTICE_KEY = "andvari.policyWipeNotice";

type Store = Pick<Storage, "getItem" | "setItem" | "removeItem">;

function readAll(storage: Pick<Storage, "getItem">): Record<string, KeptNotice> {
  let o: unknown;
  try {
    const raw = storage.getItem(POLICY_WIPE_NOTICE_KEY);
    if (raw === null) return {};
    o = JSON.parse(raw);
  } catch {
    return {};
  }
  const out: Record<string, KeptNotice> = {};
  if (!o || typeof o !== "object" || Array.isArray(o)) return out;
  for (const [copy, v] of Object.entries(o as Record<string, unknown>)) {
    const n = v as { server?: unknown; unsent?: unknown; unsure?: unknown; held?: unknown; parked?: unknown; owed?: unknown; owedUnsure?: unknown; givenUp?: unknown; gone?: unknown } | null;
    if (!n || typeof n !== "object" || typeof n.server !== "string" || typeof n.gone !== "boolean") continue;
    const count = (x: unknown): number | null => (typeof x === "number" && Number.isSafeInteger(x) && x >= 0 ? x : null);
    out[copy] = { server: n.server, unsent: count(n.unsent), unsure: count(n.unsure) ?? 0, held: count(n.held) ?? 0, parked: count(n.parked) ?? 0, ...owedOf(n), gone: n.gone };
  }
  return out;
}

function writeAll(all: Record<string, KeptNotice>, storage: Store): void {
  if (Object.keys(all).length === 0) storage.removeItem(POLICY_WIPE_NOTICE_KEY);
  else storage.setItem(POLICY_WIPE_NOTICE_KEY, JSON.stringify(all));
}

/** Keeps [n] for [copy] (its account's id), replacing what was kept for that copy: one copy is counted once. */
export function keepPolicyWipeNotice(copy: string, n: PolicyWipeNoticeIn, gone: boolean, storage: Store = localStorage): void {
  try {
    const all = readAll(storage);
    all[copy] = { server: n.server, unsent: n.unsent, unsure: n.unsure, held: n.held ?? 0, parked: n.parked ?? 0, ...owedOf(n), gone };
    writeAll(all, storage);
  } catch {
    /* storage unreachable: the notice cannot be kept; the wipe itself is not held back for it */
  }
}

/**
 * "Forget the earlier account on this device" removed [copy]'s account and its copy: a notice kept
 * for it, a word owed to the person about changes that were lost, stays, but no longer names the account: it moves under a
 * key of its own (an opaque token), as gone, since the copy is. It is said once at the next start, whatever the policy says
 * by then, and no held wipe is run again for an account this browser forgot. A store that fails throws.
 */
export function detachPolicyWipeNotice(copy: string, storage: Store = localStorage): void {
  const all = readAll(storage);
  const n = all[copy];
  if (!n) return;
  delete all[copy];
  const token = [...crypto.getRandomValues(new Uint8Array(8))].map((b) => b.toString(16).padStart(2, "0")).join("");
  all[`forgotten-${token}`] = { ...n, gone: true };
  writeAll(all, storage);
}

/** The notice kept for [copy] whose wipe was not made yet, or null. */
function heldNotice(copy: string, storage: Store = localStorage): PolicyWipeNotice | null {
  try {
    const n = readAll(storage)[copy];
    return n && !n.gone ? { server: n.server, unsent: n.unsent, unsure: n.unsure, held: n.held, parked: n.parked, ...owedOf(n) } : null;
  } catch {
    return null;
  }
}

function markGone(copy: string, storage: Store = localStorage): void {
  try {
    const all = readAll(storage);
    const n = all[copy];
    if (!n) return;
    all[copy] = { ...n, gone: true };
    writeAll(all, storage);
  } catch {
    /* storage unreachable */
  }
}

/**
 * The notices waiting to be said, for copies that are gone, taken as one: they are removed as they are read, so each is
 * said once. A copy whose wipe was not made yet keeps its notice, unsaid. Null when there is none. [took] is told each
 * copy whose notice is taken (its account's id, or the opaque key of a forgotten account's notice), so that the notice
 * can be said in the words of the account it counts.
 */
export function takePolicyWipeNotice(storage: Store = localStorage, took?: (copy: string) => void): PolicyWipeNotice | null {
  try {
    const all = readAll(storage);
    let said: PolicyWipeNotice | null = null;
    for (const [copy, n] of Object.entries(all)) {
      if (!n.gone) continue;
      took?.(copy);
      said =
        said === null
          ? { server: n.server, unsent: n.unsent, unsure: n.unsure, held: n.held, parked: n.parked, ...owedOf(n) }
          : {
              server: n.server,
              unsent: said.unsent === null || n.unsent === null ? null : said.unsent + n.unsent,
              unsure: said.unsure + n.unsure,
              held: said.held + n.held,
              parked: said.parked + n.parked,
              ...owedOf({ owed: (said.owed ?? 0) + (n.owed ?? 0), owedUnsure: (said.owedUnsure ?? 0) + (n.owedUnsure ?? 0), givenUp: (said.givenUp ?? 0) + (n.givenUp ?? 0) }),
            };
      delete all[copy];
    }
    if (said !== null) writeAll(all, storage);
    return said;
  } catch {
    return null;
  }
}

/** Told when a wipe that was held up is made later (the app then takes the notice and says it). */
const madeLater = new Set<() => void>();

/** Calls [fn] whenever a wipe that could not be made at once is made later in this tab. The result stops it. */
export function onPolicyWipeMadeLater(fn: () => void): () => void {
  madeLater.add(fn);
  return () => {
    madeLater.delete(fn);
  };
}

// ---- The run ----

/**
 * The changes that wait in a copy, counted against what the attempt brought, and the held copies kept through the
 * removal ([held]: what {@link carryHeld} kept). A change parked with a held copy, or queued for a vault whose copy is
 * held from now on, stays with that copy: it is counted beside the held copies, never as not sent.
 */
function counted(at: WaitingRead, sent: SentOnce | null, held: HeldCarried): { unsent: number | null; unsure: number; held: number; parked: number } {
  const kept = { held: held.held, parked: held.parked };
  if (at.kind === "none") return { unsent: 0, unsure: 0, ...kept };
  if (at.kind === "unreadable") return { unsent: null, unsure: 0, ...kept };
  let unsent = at.staged.filter((m) => !held.moved.has(m.mutationId)).length;
  let unsure = 0;
  for (const m of at.pending) {
    if (held.moved.has(m.mutationId)) continue;
    if (sent?.taken.has(m.mutationId)) continue;
    if (sent?.unsure.has(m.mutationId)) unsure++;
    else unsent++;
  }
  return { unsent, unsure, ...kept };
}

/**
 * The vaults the server no longer serves to the account, learned once before the copy is removed, where the sender can
 * ask ({@link SendOnce.removedSince}) and the copy holds a shared vault: none where it cannot ask or the copy never
 * synced. Null where it asked and learned nothing (the read failed, the server said the cursor is gone, no answer came
 * within [ms], or the answer was a full list): the copy then holds a shared vault the server may no longer serve, so the
 * removal is held, never made unheld (learn before delete).
 */
async function learnRemoved(userId: string, at: WaitingRead, send: SendOnce | null, ms: number): Promise<ReadonlySet<string> | null> {
  const ask = send?.removedSince;
  if (ask === undefined || at.kind !== "read" || at.cursor === null || at.cursor === 0 || !(await sharedVaultAtRest(userId))) return new Set();
  let timer: ReturnType<typeof setTimeout> | undefined;
  const late = new Promise<null>((resolve) => {
    timer = setTimeout(() => resolve(null), ms);
  });
  try {
    const ids = await Promise.race([ask(at.cursor), late]);
    return ids === null ? null : new Set(ids);
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

/** One run per copy in this tab (a second call while one runs waits for it, then finds the copy gone). */
const running = new Map<string, Promise<unknown>>();

/** One run per copy across the browser's tabs: the Web Lock the code base already uses to keep tabs apart. */
async function acrossTabs<T>(copy: string, fn: () => Promise<T>): Promise<T> {
  const locks = typeof navigator !== "undefined" ? navigator.locks : undefined;
  if (!locks?.request) return fn(); // no Web Locks: one run per tab still holds
  return (await locks.request(`andvari-policy-wipe-${copy}`, fn)) as T;
}

/**
 * Runs [fn] while nothing else removes [userId]'s copy, in this tab and across the browser's tabs: the policy's run and
 * every other way a copy is wiped (a sign-out, the offline copy turned off in Settings, an account deletion) take this
 * one lock, so no wipe lands while the policy's run counts what waits in the copy. [fn] must not take it again.
 */
export function exclusiveForCopy<T>(userId: string, fn: () => Promise<T>): Promise<T> {
  const before = running.get(userId);
  const run = (async (): Promise<T> => {
    if (before) await before.catch(() => {});
    return acrossTabs(userId, fn);
  })();
  running.set(userId, run);
  void run
    .finally(() => {
      if (running.get(userId) === run) running.delete(userId);
    })
    .catch(() => {});
  return run;
}

/** How a run over a copy ended (for the caller and its tests). */
export interface PolicyWipeRun {
  /** What is said once the copy is gone; null when there was no copy here (or another run already wiped it). */
  readonly notice: PolicyWipeNotice | null;
  /** Whether the copy is gone now. */
  readonly gone: boolean;
  /** The attempt, when one was made by this run. */
  readonly sent: SentOnce | null;
  /** The removal is held because the server's word on the vaults it no longer serves could not be learned (nothing sent or removed). */
  readonly unlearned?: true;
  /** The held copies could not be moved out of the copy first: nothing was removed, and the copy is sealed until a later run removes it. */
  readonly notCarried?: true;
}

/**
 * Sends what waits in [userId]'s copy once, with [send] (see {@link sendWaitingOnce}), counts what could not be sent at
 * the moment of the wipe, keeps that with [server]'s name, and wipes the copy. A copy whose earlier wipe was not made
 * is not sent from again: only its wipe is tried again. The notice is marked to be said only when the copy is gone; a
 * wipe that is held up and made later tells {@link onPolicyWipeMadeLater}. [jump] is the number of the server's last jump
 * that came with the rules' answer forbidding the copy (null: none came), held against the copy's cursor before anything
 * of it is sent or deleted ({@link metJumpInRules}). Never throws.
 */
export function removeCopyForPolicy(userId: string, server: string, send: SendOnce | null, mayWrite: MayWrite, limits: PolicyWipeLimits = {}, jump: number | null = null): Promise<PolicyWipeRun> {
  return exclusiveForCopy(userId, () => runOnce(userId, server, send, mayWrite, limits, jump));
}

/** [runOnceMarked] with [userId]'s copy closed for new changes while it runs, and after it while its wipe is held. */
async function runOnce(userId: string, server: string, send: SendOnce | null, mayWrite: MayWrite, limits: PolicyWipeLimits, jump: number | null): Promise<PolicyWipeRun> {
  // A copy an earlier run left sealed stays sealed until a run removes it (or a rule that allows the copy ends that).
  const wasSealed = copyRemovalSealed(userId);
  if (policyForbidsCopy()) markCopyBeingRemoved(userId);
  const r = await runOnceMarked(userId, server, send, mayWrite, limits, jump);
  // A wipe that waits for the server's card keeps the copy closed (a rule that allows the copy opens it again), and a
  // change refused meanwhile says that it waits for the card.
  const waitsForCard = r.sent?.end === "never_left";
  // The held copies could not be moved out first: nothing was removed, and the copy stays closed and sealed (no store
  // writes into it) until a later run removes it (vault/copyseal.ts).
  if (!r.gone && (r.notCarried === true || (wasSealed && policyForbidsCopy()))) markCopyRemovalSealed(userId);
  // A removal held because nothing could be learned keeps the copy closed too, until the rule's next read tries again.
  else if (r.gone || (heldNotice(userId) === null && !deleting.has(userId) && !waitsForCard && r.unlearned !== true)) clearCopyBeingRemoved(userId);
  else if (waitsForCard) markCopyRemovalHeld(userId);
  // ... and a change refused meanwhile says that it waits to hear from the server.
  else if (r.unlearned === true) markCopyRemovalWaits(userId);
  return r;
}

/**
 * A copy stopped after a jump of the server's counter (vault/restorestop.ts) is left as it is (the stop comes first, no copy goes without its person, and the operator's rule waits for the sign-out): nothing
 * of it is sent, it is not deleted, and no notice is kept or said. A removal of it held from an earlier run ends with
 * its notice (nothing of the copy was lost), and so does the mark of a removal under way; a deletion this tab already
 * asked of the browser cannot be taken back. The next policy read that forbids the copy meets the stop again.
 */
function leaveStoppedCopy(userId: string): PolicyWipeRun {
  dropHeldPolicyWipes(localStorage, userId);
  return { notice: null, gone: false, sent: null };
}

/** How a copy meets the number of the server's last jump that the rules' answer carried ({@link metJumpInRules}). */
type JumpInRules = "as_today" | "stopped" | "cannot_tell";

/**
 * The number of the server's last jump of its change counter that came with the rules' answer ([jump]; null where the
 * answer carried none), held against [userId]'s copy's own cursor as [w] read it, without the vault's key (a device looks for the jump before it reads the server's rules). Above the cursor, the copy takes its
 * stop by the road of a jump met at a sync: the mark outside the copy (held for the tab where the storage refuses it),
 * then the copy's own mark; it answers `stopped`. Where the copy cannot be read, or its cursor is not a number, and the
 * number says the restore command ran, it cannot be told: the safe side is that the copy stays, not stopped
 * (`cannot_tell`). No number, a number of 0, no copy, a cursor of 0 (a copy that never synced has nothing to compare, as
 * at a sync), and a number not above the cursor: the rule acts as before (`as_today`).
 */
async function metJumpInRules(userId: string, w: WaitingRead, jump: number | null): Promise<JumpInRules> {
  if (jump === null || jump === 0 || w.kind === "none") return "as_today";
  if (w.kind === "unreadable" || w.cursor === null) return "cannot_tell";
  if (!counterJumped(w.cursor, jump)) return "as_today";
  const mark = { at: Date.now(), cursor: w.cursor, served: jump };
  markRestoreStop(userId, mark);
  if (!(await markCopyStopped(userId, mark))) console.warn("the stop's mark was not written into the offline copy (the mark outside it and the unmoved cursor still hold)");
  return "stopped";
}

/** A copy left as it is by this run without a stop (its cursor could not be read): a removal already owed stays owed. */
const LEFT_AS_IT_IS: PolicyWipeRun = { notice: null, gone: false, sent: null };

async function runOnceMarked(userId: string, server: string, send: SendOnce | null, mayWrite: MayWrite, limits: PolicyWipeLimits, jump: number | null): Promise<PolicyWipeRun> {
  const clock = limits.clock ?? realClock;
  const deadline = clock.now() + (limits.attemptMs ?? POLICY_WIPE_ATTEMPT_LIMIT_MS);
  // This browser's own stop of the account, outside the copy (it also makes a copy that cannot be read a stopped one).
  if (restoreStopped(userId)) return leaveStoppedCopy(userId);
  const held = heldNotice(userId);
  if (held !== null) {
    // A policy read since then allows the copy (read again under the lock): the pending wipe and its notice end, and
    // nothing is wiped or said on the strength of the old policy.
    if (!policyForbidsCopy()) {
      dropHeldPolicyWipes(localStorage, userId);
      return { notice: null, gone: false, sent: null };
    }
    // The copy's own stop, read where this tab holds no deletion of it (an open would wait behind that deletion): a copy
    // that took its stop since the earlier run is left as it is. A mark that says the removal is held up counts only
    // with this tab's own deletion: one left by a tab that closed holds nothing up, and its deletion is not pending.
    // Another live tab's deletion is not known here, and the read waits behind it: within a bound, past which the copy
    // is left as it is for this run (nothing is sent, nothing is deleted, and the removal stays owed with its notice).
    if (!deleting.has(userId)) {
      const now = await readWithin(userId, limits.heldReadMs ?? POLICY_HELD_READ_MS);
      if (now === null) return { notice: null, gone: false, sent: null };
      if (now.kind === "read" && now.stopped) return leaveStoppedCopy(userId);
      const met = await metJumpInRules(userId, now, jump);
      if (met === "stopped") return leaveStoppedCopy(userId);
      if (met === "cannot_tell") return LEFT_AS_IT_IS;
    }
    // An earlier run counted this copy and could not wipe it: nothing is sent again, the wipe is tried again. Its carry
    // failing seals the copy, as the first run's does.
    const d = await wipe(userId, limits);
    return { notice: d === "gone" ? held : null, gone: d === "gone", sent: null, ...(d === "not_carried" ? { notCarried: true as const } : {}) };
  }
  // Read with the rows the copy keeps flagged: a put over one leaves only sealed above the item's archived versions.
  const first = await readWaitingFlagged(userId);
  if (first.kind === "none") return { notice: null, gone: true, sent: null }; // no copy, or another run wiped it: nothing is said
  // The copy carries its own stop (the browser may have refused the mark outside it): it is left as it is.
  if (first.kind === "read" && first.stopped) return leaveStoppedCopy(userId);
  // The jump's number in the rules' answer, before anything of the copy is sent or deleted.
  const met = await metJumpInRules(userId, first, jump);
  if (met === "stopped") return leaveStoppedCopy(userId);
  if (met === "cannot_tell") return LEFT_AS_IT_IS;
  // The server's word on the vaults it no longer serves, learned before anything of the copy is sent or removed: the copy
  // of such a vault is held, sealed, with its changes parked in it (never sent), and is never wiped unheld.
  const removed = await learnRemoved(userId, first, send, limits.requestMs ?? POLICY_WIPE_REQUEST_LIMIT_MS);
  // Nothing could be learned of a shared vault the copy holds: the removal is held, as while the server's card waits.
  // Nothing is sent and nothing removed; the copy stays closed for new changes, and the rule's next read tries again.
  if (removed === null) return { notice: null, gone: false, sent: null, unlearned: true };
  const toSend = first.kind === "read" ? first.pending.filter((m) => !removed.has(m.vaultId)) : [];
  const sent = first.kind === "read" ? await sendWaitingOnce(toSend, send, mayWrite, first.flagged ?? null, { requestMs: limits.requestMs, deadline, clock }) : null;
  // The try was held back in front of the network for the server's card, or refused there by the traffic gate (a fork
  // at the moment of the try): nothing of it left, and nothing is wiped. The
  // copy stays closed for new changes; the rule's next run (the card's verify reads the rule again, as does the next
  // start or unlock) sends again and then wipes. No timer runs it again.
  if (sent?.end === "never_left") return { notice: null, gone: false, sent };
  const atWipe = first.kind === "read" ? await readWaiting(userId) : first;
  // The copy took its stop while the attempt ran (a sync of another tab met the jump): it is not deleted all the same.
  if (atWipe.kind === "read" && atWipe.stopped) return { ...leaveStoppedCopy(userId), sent };
  // The held copies are kept apart from the copy before it is removed (a policy's removal never takes them), and counted.
  const carried = await carryHeld(userId, { gone: (vaultId) => removed.has(vaultId), expungeAt: Date.now() + HOLDING_MS });
  // They could not be kept: nothing is removed and nothing is said; the copy is sealed, and the rule's next read tries again.
  if (carried === null) return { notice: null, gone: false, sent, notCarried: true };
  // The notice says every held copy kept here and every change parked with them, each once: those this run carried and
  // those the held store kept already (an earlier removal's, or an own turn-off's), never only this run's.
  const keptNow = await heldCopiesAtRest(userId);
  const kept: HeldCarried = {
    held: Math.max(carried.held, new Set(keptNow.map((h) => heldRowKey(h.vault.vaultId, h.setAside === true))).size),
    parked: Math.max(carried.parked, new Set(keptNow.flatMap((h) => h.parked.map((m) => m.mutationId))).size),
    moved: carried.moved,
  };
  // The copy vanished under the run all the same (a wipe that did not take the lock, such as a store's own clean-up of a
  // copy it cannot write): what waited in it is counted from this run's own first read and what the server took since,
  // never as "nothing was lost".
  // The owed conflict copies the copy keeps go with it, counted apart from the changes (read from the rows at rest, no
  // key needed): all of them, until the open page, where there is one, says which it kept in its memory.
  const owedAtRest = await owedCopyIdsAtRest(userId);
  // The newer versions whose conflict copies were given up that the copy keeps go with it too, counted apart again: all
  // of them, until the open page says which it kept in its memory. Those the held copies keep stay with them (carried).
  const givenUpRead = await givenUpIdsAtRestRead(userId);
  const givenUpAtRest = Array.isArray(givenUpRead) ? givenUpRead : [];
  const before: PolicyWipeNotice = {
    server,
    ...counted(first.kind === "read" && atWipe.kind === "none" ? first : atWipe, sent, kept),
    ...owedOf({ owed: owedAtRest.length, givenUp: givenUpAtRest.length }),
  };
  keepPolicyWipeNotice(userId, before, false);
  const d = await wipe(userId, limits);
  // Once the deletion was made or asked of the browser, the open page has let go of the copy, and its move has ended:
  // the copies it kept are not said, and those whose put left in its one send and got no answer are said as such.
  let notice = before;
  if ((d === "gone" || d === "blocked") && limits.owedGoneWith !== undefined && (owedAtRest.length > 0 || givenUpAtRest.length > 0)) {
    const g = owedAtRest.length === 0 ? { gone: 0, unsure: 0 } : await limits.owedGoneWith(owedAtRest).catch(() => null);
    // Never sent, so none of them is unsure: those that went with the copy are the page's two counts together.
    const gaveUp = givenUpAtRest.length === 0 ? { gone: 0, unsure: 0 } : await limits.owedGoneWith(givenUpAtRest).catch(() => null);
    if (g !== null && gaveUp !== null) {
      notice = { ...withoutOwed(before), ...owedOf({ owed: g.gone, owedUnsure: g.unsure, givenUp: gaveUp.gone + gaveUp.unsure }) };
      keepOwedCounts(userId, notice);
    }
  }
  return { notice: d === "gone" ? notice : null, gone: d === "gone", sent, ...(d === "not_carried" ? { notCarried: true as const } : {}) };
}

/** The notice kept for [copy], if one still is (not said yet), with the owed copies' counts of [n]; its other counts and whether the copy is gone stay. */
function keepOwedCounts(copy: string, n: PolicyWipeNotice, storage: Store = localStorage): void {
  try {
    const all = readAll(storage);
    const kept = all[copy];
    if (!kept) return;
    all[copy] = { ...withoutOwed(kept), ...owedOf(n), gone: kept.gone };
    writeAll(all, storage);
  } catch {
    /* storage unreachable: the notice keeps the count read before the removal */
  }
}

/** [n] without its owed copies' counts. */
function withoutOwed(n: PolicyWipeNotice): PolicyWipeNotice {
  return { server: n.server, unsent: n.unsent, unsure: n.unsure, held: n.held, parked: n.parked };
}

/** [userId]'s copy read as {@link readWaiting} reads it, or null when the read does not come back within [ms]. */
async function readWithin(userId: string, ms: number): Promise<WaitingRead | null> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const late = new Promise<null>((resolve) => {
    timer = setTimeout(() => resolve(null), ms);
  });
  try {
    return await Promise.race([readWaiting(userId), late]);
  } finally {
    clearTimeout(timer);
  }
}

/**
 * Wipes the copy; marks its notice to be said when it is gone, now or when what held it up ends. Says how the deletion
 * ended: `not_carried` where the held copies could not be moved out of the copy first (nothing was deleted).
 */
async function wipe(userId: string, limits: PolicyWipeLimits): Promise<CopyDeletion> {
  const d = await deleteCopy(userId, limits.deleteWaitMs ?? POLICY_WIPE_DELETE_WAIT_MS, (goneLater) => {
    deleting.delete(userId);
    if (!goneLater) {
      markRemoval(userId, false); // no longer held up by a tab: refused after all, tried again at a later start
      return;
    }
    clearCopyBeingRemoved(userId); // the copy is gone: the account is open for changes again
    markGone(userId);
    endWaitingTurnOff(userId);
    for (const fn of [...madeLater]) fn();
  }, !deleting.has(userId)); // a deletion this tab asked for earlier still waits: the held copies were kept then
  if (d === "blocked") {
    deleting.add(userId); // still asked of the browser: it completes when what holds it up ends
    markRemoval(userId, true); // a change refused meanwhile says that another tab holds the copy open
  }
  if (d === "gone") {
    markGone(userId);
    endWaitingTurnOff(userId);
  }
  return d;
}

/**
 * A turn-off of the account's own copy that waits for the copy's changes to be sent (ui/session.ts turnOffWaits), one
 * device-wide key per copy. Asked while the server could not be reached, it runs at the next opening here.
 */
export const TURN_OFF_WAITS_PREFIX = "andvari.cacheOffWaits.";

/**
 * The copy is gone by the server's rule: a turn-off that waited on it ends with it. What the rule kept apart (the held
 * copies and the changes parked with them) is not the copy, and the account's own turn-off never takes it.
 */
function endWaitingTurnOff(userId: string): void {
  try {
    localStorage.removeItem(TURN_OFF_WAITS_PREFIX + userId);
  } catch {
    /* storage unreachable */
  }
}

/** The copies whose deletion this tab asked for and the browser has not yet made (held up by an open connection). */
const deleting = new Set<string>();

/**
 * A policy read that allows the copy: every wipe the policy asked for that was not made ends, with its notice (all copies,
 * or only [only]'s), and the copy is used again. A deletion this tab already asked of the browser cannot be taken back:
 * its notice is kept, so that it is said when the deletion completes. Notices of copies that are gone stay to be said.
 */
export function dropHeldPolicyWipes(storage: Store = localStorage, only?: string): void {
  try {
    const all = readAll(storage);
    let changed = false;
    for (const [copy, n] of Object.entries(all)) {
      if (n.gone || deleting.has(copy) || (only !== undefined && copy !== only)) continue;
      delete all[copy];
      clearCopyBeingRemoved(copy); // the copy is used again
      changed = true;
    }
    if (changed) writeAll(all, storage);
  } catch {
    /* storage unreachable */
  }
}

/**
 * After a policy read at a start (boot or unlock) that forbids the copy: the wipes it asked for earlier that could not be
 * made are tried again (nothing is sent), and their notices become sayable once their copies are gone. Only while the
 * policy still forbids the copy: when it no longer does, the held wipes end ({@link dropHeldPolicyWipes}). Never throws.
 */
export async function retryHeldPolicyWipes(limits: PolicyWipeLimits = {}, storage: Store = localStorage, jump: number | null = null): Promise<void> {
  if (!policyForbidsCopy()) {
    dropHeldPolicyWipes(storage);
    return;
  }
  let copies: string[];
  try {
    copies = Object.entries(readAll(storage))
      .filter(([, n]) => !n.gone)
      .map(([c]) => c);
  } catch {
    return;
  }
  for (const copy of copies) await removeCopyForPolicy(copy, "", null, NOTHING_MAY_BE_WRITTEN, limits, jump);
}
