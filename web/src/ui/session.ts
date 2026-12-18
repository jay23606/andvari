import { ApiClient, LOGOUT_TIMEOUT_MS, SECOND_TRY_AFTER_MS, type Tokens } from "../api/client";
import { DeviceIdentity, type KeyValue } from "../api/devicesecret";
import { isUuid } from "../api/wireids";
import { carryHeld, deleteHeldStore, heldCopiesAtRest, heldStoreCount, heldStoreExists, idbSupported, openVaultCache, readWaiting, readWaitingFlagged, type VaultCache, vaultDbName, type WaitingRead } from "../vault/idbcache";
import { afterOwnTurnOff, clearCopyBeingRemoved, clearOwnTurnOff, detachPolicyWipeNotice, dropHeldPolicyWipes, exclusiveForCopy, markCopyBeingRemoved, markOwnTurnOff, type MayWrite, ORG_CACHE_OFF_KEY, OWED_COPY_ONLY, OWN_TURN_OFF_PREFIX, owedWipeTakesHeld, releaseCopiesAfterLift, type PolicyWipeLimits, type PolicyWipeNotice, removeCopyForPolicy, senderForCopy, type SendOnce, type SentOnce, sendWaitingOnce, TURN_OFF_WAITS_PREFIX, WIPE_OWED_PREFIX } from "../vault/policywipe";
import { boundAccountAt, forgetEarlierRecords, forgetSelfIdentity, forgettingMarks, markForgetting, rememberNextAt, selfIdentityPinKey, unmarkForgetting } from "../vault/selfidentity";
import { emailNorm } from "../crypto/trust/grammar";
import { copySealed, OWED_SEALED } from "../vault/copyseal";
import { clearRestoreStop, restoreStopped } from "../vault/restorestop";
import type { CopyKeeper, CopyWrite, SessionKeys } from "../vault/settingsflow";
import { copiesOwedAtRest, copiesOwedAtRestRead, givenUpIdsAtRestRead, givenUpKeptWithHolds, givenUpTakenWithHolds, takeGivenUpCountReadAtRest, takeOwedCountReadAtRest } from "../vault/store";
import { type OwedAtRemoval, owedAtRemovalCounted, sameOwedCount } from "./copy";
import { clearEditorCuts } from "./editorcut";

/**
 * The session: non-secret metadata persisted across reloads, plus the token pair. The vault KEY is
 * NEVER persisted — a reload always re-prompts for the master password (spec 01 §8: web has no
 * quick-unlock).
 *
 * WHERE THE TOKENS LIVE (security review 2026-10, A14 F5 — the rule: "a browser not opted
 * into the offline copy keeps no token once locked"):
 *  - offline copy ON for this user on this browser ({@link webCacheEnabled}): today's behaviour —
 *    the pair rides the localStorage session, shared by every tab (the F25 Web Lock + re-read
 *    keeps their rotations from colliding);
 *  - otherwise: localStorage keeps the metadata only (`tokens: null` — its REMOVAL is the F27
 *    cross-tab sign-out signal), and each TAB holds its own pair in sessionStorage
 *    ({@link TAB_TOKENS_KEY}). A tab with no pair signs in (a new device session of its own, so tabs
 *    never share one rotating refresh token); a lock revokes the tab's pair and drops it (App).
 * {@link saveSession} places the pair by that rule every time it writes, so a toggle of the offline
 * copy moves it at once ({@link setOfflineCopyEnabled}, {@link applyOrgOfflineCachePolicy}), and
 * {@link migrateLegacySessionTokens} moves a pre-A14 pair off disk at load.
 */
export interface Session {
  baseUrl: string;
  userId: string;
  personalVaultId: string;
  email: string;
  tokens: Tokens | null;
  /**
   * A held session (no pair) that ended in this browser because a refresh whose answer never came had no try left: no
   * server ended it. Written in the same write that drops the pair (sessionend.ts endSessionByServer), so the card and the
   * copy's notice say that end even where the kept token could not be written. Gone with the next session taken.
   */
  endedUnconfirmed?: true;
  /**
   * The sign-in that wrote the record: a value this browser makes for each entry of a session (a sign-in, a sign-up, a
   * kit recovery or an unlock), never a value the server sent (ui/opensession.ts saveSignedInSession). Every other write of the
   * record starts from the record it read and carries it unchanged (a renewal through the client's rotation hook, the
   * offline copy turned on or off, the server's end of the session), so the other tabs can tell a renewal from a sign-in
   * (ui/tabsession.ts anotherSignedInElsewhere). A record an older build wrote has none.
   */
  signInMark?: string;
}

/** Exported for App's cross-tab `storage` listener (F27): a removal of THIS key by
 *  another tab means that tab signed out / was revoked. */
export const SESSION_STORAGE_KEY = "andvari.session";
const KEY = SESSION_STORAGE_KEY;

/** This tab's token slot in sessionStorage (A14 F5): `{ tabId, userId, tokens }`. Per tab, and gone when
 *  the tab is closed — but NOT guaranteed off disk (A14 review Wb): Chrome and Firefox write
 *  sessionStorage into the profile's session-restore data so a crash restore, "continue where you left
 *  off" or reopen-closed-tab can bring the tab back with it. So an UNLOCKED tab's pair (only an unlocked
 *  tab holds one; a lock drops it) can sit in those files while it is valid, and a tab brought back that
 *  way resumes at the unlock card with its pair; anyone who can read the profile can read it then.
 *  Browsers COPY sessionStorage into a duplicated tab, hence {@link claimTabTokens}. */
export const TAB_TOKENS_KEY = "andvari.tabTokens";

interface TabSlot {
  tabId: string;
  userId: string;
  tokens: Tokens;
}

function ssGet(key: string): string | null {
  try {
    return typeof sessionStorage === "undefined" ? null : sessionStorage.getItem(key);
  } catch {
    return null;
  }
}
function ssSet(key: string, value: string): void {
  try {
    sessionStorage.setItem(key, value);
  } catch {
    /* storage unreachable: the pair then lives only in this tab's memory (the ApiClient) */
  }
}
function ssRemove(key: string): void {
  try {
    sessionStorage.removeItem(key);
  } catch {
    /* storage unreachable */
  }
}

function readSlot(): TabSlot | null {
  const raw = ssGet(TAB_TOKENS_KEY);
  if (!raw) return null;
  try {
    const s = JSON.parse(raw) as Partial<TabSlot>;
    const t = s.tokens as Partial<Tokens> | undefined;
    if (typeof s.tabId !== "string" || typeof s.userId !== "string" || typeof t?.accessToken !== "string" || typeof t.refreshToken !== "string") return null;
    // The mark that a refresh of the pair is out rides with it (api/client.ts Tokens.refreshOutAt).
    const mark = typeof t.refreshOutAt === "number" ? { refreshOutAt: t.refreshOutAt, ...(t.refreshTriedAgain === true ? { refreshTriedAgain: true } : {}) } : {};
    return { tabId: s.tabId, userId: s.userId, tokens: { accessToken: t.accessToken, refreshToken: t.refreshToken, ...mark } };
  } catch {
    return null;
  }
}

/** Drop this tab's pair (a per-tab lock, a sign-out). */
export function clearTabTokens(): void {
  ssRemove(TAB_TOKENS_KEY);
}

/** True when a lock keeps this user's tokens (the offline copy is on): today's behaviour. */
export function tokensKeptAcrossLock(userId: string): boolean {
  return webCacheEnabled(userId);
}

// ---- duplicated-tab guard ----
// The id of the tab slot this document has claimed (holds the Web Lock for). Document-lifetime state.
let claimedTabId: string | null = null;

type LockManagerLike = {
  request(name: string, options: { signal?: AbortSignal; ifAvailable?: boolean; mode?: "shared" | "exclusive" }, callback: (lock: unknown) => unknown): Promise<unknown>;
};
function lockManager(): LockManagerLike | null {
  const l = typeof navigator !== "undefined" ? (navigator as { locks?: LockManagerLike }).locks : undefined;
  return l && typeof l.request === "function" ? l : null;
}
const tabLockName = (tabId: string): string => `andvari-tab-${tabId}`;

/** Hold `andvari-tab-<tabId>` for the rest of this document's life (the callback never settles).
 *  With [signal] the request waits until it is granted or the signal aborts; without one it only
 *  takes a lock that is free right now (`ifAvailable`), so it can never wait forever. */
function holdTabLock(locks: LockManagerLike, tabId: string, signal?: AbortSignal): Promise<boolean> {
  return new Promise<boolean>((resolve) => {
    locks
      .request(tabLockName(tabId), signal ? { signal } : { ifAvailable: true }, (lock) => {
        if (lock === null) {
          resolve(false); // ifAvailable and held elsewhere
          return undefined;
        }
        resolve(true);
        return new Promise(() => {});
      })
      .catch(() => resolve(false));
  });
}

/**
 * Boot (A14 F5): is this tab's slot its own, or a COPY? Chrome's and Firefox's "Duplicate tab" (and a
 * window.open that keeps the opener) copy sessionStorage, pair included, and two tabs spending one
 * single-use refresh token trip the server's reuse heuristic, which revokes the whole device. Each
 * tab with a slot holds a Web Lock named after its tab id for its lifetime; at boot this tab waits a
 * moment (a reloading tab's previous document releases its lock on unload) for its slot's lock. A
 * tab that cannot get it is a copy: it drops the copied pair and signs in on its own. Without Web
 * Locks a copy cannot be told from a reload, and the slot is kept (residual, spec 05 A14).
 */
export async function claimTabTokens(opts: { waitMs?: number } = {}): Promise<void> {
  const slot = readSlot();
  if (!slot || claimedTabId === slot.tabId) return;
  const locks = lockManager();
  if (!locks) return;
  const waitMs = opts.waitMs ?? 1500;
  // No AbortSignal.timeout (some browsers have Web Locks without it): no bounded wait is possible, so
  // only a lock that is free right now counts — a reload that races its previous document's unload
  // then signs in again, which is the safe side.
  const signal = typeof AbortSignal !== "undefined" && typeof AbortSignal.timeout === "function" ? AbortSignal.timeout(waitMs) : undefined;
  if (await holdTabLock(locks, slot.tabId, signal)) {
    claimedTabId = slot.tabId;
  } else {
    clearTabTokens();
  }
}

/** The Web Lock a tab holds, shared, for as long as it has [userId]'s account open; a forgetting takes it exclusively. */
export const accountOpenLockName = (userId: string): string => `andvari-account-open-${userId}`;

/**
 * This tab has [userId]'s account open from now until the returned function is called (the vault's store closes) or the
 * document ends (closed, reloaded or crashed: the browser lets its locks go). Held in shared mode, so every tab with the
 * account open holds it at once; no record is written, so a full storage cannot hide an open account from a forgetting.
 * Without Web Locks nothing is held, and a forgetting refuses ({@link forgetEarlierAccount}).
 */
export function holdAccountOpen(userId: string): () => void {
  const locks = lockManager();
  if (!locks) return () => {};
  let release: () => void = () => {};
  const held = new Promise<void>((r) => (release = r));
  void locks.request(accountOpenLockName(userId), { mode: "shared" }, () => held).catch(() => {});
  return release;
}

/**
 * [fn] while no tab of this browser holds [userId]'s account lock: under that lock, taken exclusively and only if it is
 * free. `open` where a tab holds it; `cannot_tell` where the browser has no Web Locks. A failure of [fn] is thrown. A tab
 * that opens the account while [fn] runs is not held back: its own request for the lock waits, but the account is open
 * there meanwhile (a window of the forgetting's few milliseconds; no key is lost in it).
 */
async function whileNotOpen<T>(userId: string, fn: () => Promise<T>): Promise<{ ran: true; value: T } | { ran: false; why: "open" | "cannot_tell" }> {
  const locks = lockManager();
  if (!locks) return { ran: false, why: "cannot_tell" };
  let out: { ran: true; value: T } | null = null;
  await locks.request(accountOpenLockName(userId), { mode: "exclusive", ifAvailable: true }, async (lock) => {
    if (lock === null) return;
    out = { ran: true, value: await fn() };
  });
  return out ?? { ran: false, why: "open" };
}

/** Test seam: forget this document's claim (a fresh document, as far as the module is concerned). */
export function resetTabClaim(): void {
  claimedTabId = null;
}

/** The tab id this document's slot is written under, claiming a fresh one (and its lock) if needed. */
function ownTabId(): string {
  if (claimedTabId) return claimedTabId;
  const id = crypto.randomUUID();
  const locks = lockManager();
  if (locks) void holdTabLock(locks, id);
  claimedTabId = id;
  return id;
}

function readPersisted(): Session | null {
  const raw = localStorage.getItem(KEY);
  if (!raw) return null;
  try {
    const s = JSON.parse(raw) as Session & { isAdmin?: unknown };
    if (typeof s.userId !== "string" || typeof s.email !== "string") return null;
    // A record written by a pre-cut-over build (it carries `isAdmin`) names an account on the old server: not ours.
    if ("isAdmin" in s) return null;
    return {
      baseUrl: s.baseUrl ?? "",
      userId: s.userId,
      personalVaultId: s.personalVaultId ?? "",
      email: s.email,
      tokens: s.tokens ?? null,
      ...(s.endedUnconfirmed === true && !s.tokens ? { endedUnconfirmed: true as const } : {}),
      ...(typeof s.signInMark === "string" ? { signInMark: s.signInMark } : {}),
    };
  } catch {
    return null;
  }
}

export function loadSession(): Session | null {
  const meta = readPersisted();
  if (!meta) return null;
  if (tokensKeptAcrossLock(meta.userId)) return meta; // offline copy ON: today's behaviour
  // Per-tab: only THIS tab's own pair, and only for the account the metadata names — another
  // tab may have signed a different member in since this tab wrote its slot.
  const slot = readSlot();
  return { ...meta, tokens: slot && slot.userId === meta.userId ? slot.tokens : null };
}

/** A14 review W7: every storage write here is guarded. saveSession runs inside ApiClient.setTokens (the
 *  rotation hook), so a throwing write (a full quota, storage disabled) used to escape from a lock's
 *  `setTokens(null)` and skip the rest of the lock, leaving the vault open. A failed write leaves the
 *  pair unpersisted (a reload then asks to sign in), never the lock half-done. */
export function saveSession(s: Session): void {
  // A new session of this account taken here: the token kept from one of its sessions that ended unconfirmed has had its
  // use (the sign-in named it); another account's kept token stays for that account's next sign-in. The record's own
  // mark of that end goes with it.
  if (s.tokens) {
    dropUnconfirmedRefresh(s.userId);
    endedUnconfirmedHere.delete(s.userId);
    if (s.endedUnconfirmed !== undefined) {
      const { endedUnconfirmed: _gone, ...rest } = s;
      s = rest;
    }
  }
  if (tokensKeptAcrossLock(s.userId)) {
    const v = sessionRecordText(s);
    lsSet(KEY, v);
    // A record that could not be written (a full storage) is remembered in this document, so that the tab's renewal says
    // that the session could not be saved rather than that another tab signed out.
    if (lsGet(KEY) === v) unsavedShared = null;
    else if (s.tokens) unsavedShared = { userId: s.userId, refreshToken: s.tokens.refreshToken };
    clearTabTokens();
    return;
  }
  lsSet(KEY, sessionRecordText({ ...s, tokens: null }));
  if (s.tokens) ssSet(TAB_TOKENS_KEY, JSON.stringify({ tabId: ownTabId(), userId: s.userId, tokens: s.tokens } satisfies TabSlot));
  else clearTabTokens();
}

/**
 * The text of the session record [s] as {@link saveSession} writes it: with a value of its own for each write (`w`, read
 * by nothing), so that no write leaves the text as it was. A browser tells the other tabs of a record's change only where
 * its text changed; a sign-in again that writes what the record already said (an account's record with no pair, written
 * again without the offline copy) is still heard by every other tab.
 */
export function sessionRecordText(s: Session): string {
  return JSON.stringify({ ...s, w: crypto.randomUUID() });
}

/** This document's own session, with the offline copy on, whose record could not be written: its account and token. */
let unsavedShared: { userId: string; refreshToken: string } | null = null;

/** Whether this browser holds a session record at all (of any account). */
function hasSessionRecord(): boolean {
  return lsGet(KEY) !== null;
}

export function clearSession(): void {
  lsRemove(KEY);
  clearTabTokens();
  clearLockRevoke();
}

/**
 * The refresh token of a session that ended here because a refresh whose answer never came had no try left
 * (api/client.ts noTryLeft), with its account: `{ userId, refreshToken }`. Kept for ONE use: the next sign-in names it as
 * the session it replaces (ui/tabsession.ts replacedSession), so that the server ends that chain as replaced, which on a
 * browser's row nothing else does. It is never sent as a refresh or to end a session. Kept where the pair was: the tab's
 * sessionStorage, or localStorage where the pair every tab shares lived (the offline copy on). It goes with a new session
 * taken here ({@link saveSession}), the person's own sign-out, and a forgetting of the account.
 */
export const UNCONFIRMED_REFRESH_KEY = "andvari.unconfirmedRefresh";

/** A kept token is held per account, for this many accounts at most in each place; the oldest goes first. */
export const UNCONFIRMED_REFRESH_MAX = 4;

export interface KeptRefresh {
  readonly userId: string;
  readonly refreshToken: string;
}

/** The accounts whose session ended unconfirmed in this document (also where nothing of it could be written). */
const endedUnconfirmedHere = new Set<string>();

function keptIn(raw: string | null): KeptRefresh[] {
  try {
    const r = JSON.parse(raw ?? "null") as unknown;
    if (!Array.isArray(r)) return [];
    return r.filter((k): k is KeptRefresh => typeof k?.userId === "string" && typeof k.refreshToken === "string").map((k) => ({ userId: k.userId, refreshToken: k.refreshToken }));
  } catch {
    return []; // a record that does not read keeps nothing
  }
}

/**
 * Keeps [refreshToken] as [userId]'s ({@link UNCONFIRMED_REFRESH_KEY}): where the pair was (the tab's sessionStorage, or
 * localStorage with the offline copy on), one per account, the newest last, at most {@link UNCONFIRMED_REFRESH_MAX}.
 * True when it was written (read back).
 */
export function keepUnconfirmedRefresh(userId: string, refreshToken: string): boolean {
  const shared = tokensKeptAcrossLock(userId);
  const list = [...keptIn(shared ? lsGet(UNCONFIRMED_REFRESH_KEY) : ssGet(UNCONFIRMED_REFRESH_KEY)).filter((k) => k.userId !== userId), { userId, refreshToken }].slice(-UNCONFIRMED_REFRESH_MAX);
  const v = JSON.stringify(list);
  if (shared) lsSet(UNCONFIRMED_REFRESH_KEY, v);
  else ssSet(UNCONFIRMED_REFRESH_KEY, v);
  return (shared ? lsGet(UNCONFIRMED_REFRESH_KEY) : ssGet(UNCONFIRMED_REFRESH_KEY)) === v;
}

/** Every kept token ({@link keepUnconfirmedRefresh}): this tab's, then those every tab shares. */
export function unconfirmedRefreshes(): KeptRefresh[] {
  return [...keptIn(ssGet(UNCONFIRMED_REFRESH_KEY)), ...keptIn(lsGet(UNCONFIRMED_REFRESH_KEY))];
}

/** The kept token of [userId] (this tab's first), or null. */
export function unconfirmedRefresh(userId: string): KeptRefresh | null {
  return unconfirmedRefreshes().find((k) => k.userId === userId) ?? null;
}

/** Whether [refreshToken] is a kept token, of any account. */
export function isUnconfirmedRefresh(refreshToken: string): boolean {
  return unconfirmedRefreshes().some((k) => k.refreshToken === refreshToken);
}

/**
 * A person's own sign-out of [userId]: nothing that may still be a live credential of that account stays in this browser
 * after it, so its kept token goes (another account's stays). True when one was kept: the sign-out then says that the end
 * of that session could not be confirmed with the server, and how to end it. Called after the sign-out's own revocation,
 * which keeps a token it meets marked.
 */
export function dropKeptAtSignOut(userId: string | null): boolean {
  if (userId === null || unconfirmedRefresh(userId) === null) return false;
  dropUnconfirmedRefresh(userId);
  // A removal that could not be written is tried once more; where the token still stays, the sign-out says so
  // ({@link unconfirmedRefresh} is then still that account's, and App's line names the one way that then works).
  if (unconfirmedRefresh(userId) !== null) dropUnconfirmedRefresh(userId);
  return true;
}

/** The channel by which a person's own sign-out tells this browser's other tabs (each tab's own kept token included). */
const SIGN_OUT_CHANNEL = "andvari-signout";

/**
 * A person's own sign-out of [userId] in this tab: every other tab of this browser drops that account's kept token
 * ({@link followSignOuts}). On a browser where each tab holds its own session, the token a tab kept lives in that tab's
 * sessionStorage, which no other tab can reach. Best effort: a browser without the channel tells nothing.
 */
export function tellSignedOut(userId: string): void {
  try {
    const ch = new BroadcastChannel(SIGN_OUT_CHANNEL);
    ch.postMessage({ signedOut: userId });
    ch.close();
  } catch {
    /* no channel in this browser */
  }
}

/** This tab follows other tabs' sign-outs ({@link tellSignedOut}) until the returned function is called. */
export function followSignOuts(): () => void {
  let ch: BroadcastChannel;
  try {
    ch = new BroadcastChannel(SIGN_OUT_CHANNEL);
  } catch {
    return () => {};
  }
  ch.onmessage = (e: MessageEvent) => {
    const who = (e.data as { signedOut?: unknown } | null)?.signedOut;
    if (typeof who === "string" && isUuid(who)) dropKeptAtSignOut(who);
  };
  (ch as { unref?: () => void }).unref?.();
  return () => ch.close();
}

/** Drops the kept tokens: every one, or only [userId]'s (a new session of that account, a forgetting of it). */
export function dropUnconfirmedRefresh(userId?: string): void {
  if (userId === undefined) endedUnconfirmedHere.clear();
  else endedUnconfirmedHere.delete(userId);
  for (const [get, set, remove] of [
    [ssGet, ssSet, ssRemove],
    [lsGet, lsSet, lsRemove],
  ] as const) {
    const raw = get(UNCONFIRMED_REFRESH_KEY);
    if (raw === null) continue;
    const rest = userId === undefined ? [] : keptIn(raw).filter((k) => k.userId !== userId);
    if (rest.length === 0) remove(UNCONFIRMED_REFRESH_KEY);
    else set(UNCONFIRMED_REFRESH_KEY, JSON.stringify(rest));
  }
}

/** A session of [userId] ended unconfirmed in this document: remembered here, whatever storage could keep of it. */
export function noteEndedUnconfirmed(userId: string): void {
  endedUnconfirmedHere.add(userId);
}

/** Whether a session of [userId] ended unconfirmed in this document (see sessionend.ts endedUnconfirmed). */
export function endedUnconfirmedInThisDocument(userId: string): boolean {
  return endedUnconfirmedHere.has(userId);
}

/**
 * A14 review 3 (W-b): this tab's record of its last per-tab lock's revocation of the pair it dropped, kept in the
 * tab's sessionStorage so that a reload or a new App instance still knows it. App's in-memory record (W1) died with
 * the document, and a sign-out after a reload then reported "confirmed" for a lock whose revocation the server had
 * refused. `pending` until the server answers — a document that reloads first never learns the answer, so pending
 * counts as unconfirmed; `unconfirmed` when the server did not confirm it; removed once it did. Same lifetime and
 * same tab scope as the token slot; it names the account, so another account's sign-out never reads it.
 */
export const TAB_LOCK_REVOKE_KEY = "andvari.tabLockRevoke";

export function recordLockRevoke(userId: string, state: "pending" | "unconfirmed" | "confirmed"): void {
  if (state === "confirmed") ssRemove(TAB_LOCK_REVOKE_KEY);
  else ssSet(TAB_LOCK_REVOKE_KEY, JSON.stringify({ userId, state }));
}

/** True when this tab's last lock of [userId]'s session may have left its pair live (pending or unconfirmed). An
 *  unreadable record counts as unconfirmed: the warning is the safe side. */
export function lockRevokeUnconfirmed(userId: string | null): boolean {
  if (userId === null) return false;
  const raw = ssGet(TAB_LOCK_REVOKE_KEY);
  if (!raw) return false;
  try {
    const r = JSON.parse(raw) as { userId?: unknown; state?: unknown };
    if (typeof r.userId !== "string") return true;
    return r.userId === userId && r.state !== "confirmed";
  } catch {
    return true;
  }
}

export function clearLockRevoke(): void {
  ssRemove(TAB_LOCK_REVOKE_KEY);
}

/**
 * A14 F5 migration, at load: a pre-A14 session carrying its pair in localStorage on a browser that
 * does not keep the offline copy has the pair moved off disk at once — into this tab's slot, unless
 * this tab already holds its own pair for that account (then the disk copy is simply dropped).
 */
export function migrateLegacySessionTokens(): void {
  const meta = readPersisted();
  if (!meta?.tokens || tokensKeptAcrossLock(meta.userId)) return;
  const own = readSlot();
  saveSession({ ...meta, tokens: own && own.userId === meta.userId ? own.tokens : meta.tokens });
}

/** Re-place the persisted pair after the offline-copy gate changed (A14 F5). [before] is the session
 *  as read under the OLD placement. */
function rehomeSessionTokens(before: Session | null, userId: string | null): void {
  if (before && userId !== null && before.userId === userId) saveSession(before);
}

/**
 * §E.4 wipe-by-userId — the durable offline cache is one DB per account
 * (`andvari-vault-<userId>`), so a sign-out / server revocation / definitive-401 deletes
 * exactly that account's DB (envelopes + queue + holding AND the cached accountKeys — the one
 * artifact that removes offline-unlock material). Routed through App.signOut, the ONE wipe
 * choke point (design §E.4). Opens then wipes (deleteDatabase); safe + a no-op on a NullCache /
 * unsupported IndexedDB, and never rejects (idbcache's wipe() contract). A LOCK deliberately
 * does NOT call this — locking is a key-drop, and the cache is retained (spec 05 T3).
 *
 * A sibling connection (this tab's own live store, or another tab) self-closes on the
 * deleteDatabase versionchange (idbcache §D.5.3), so the wipe completes promptly.
 */
export async function wipeVaultCache(userId: string, opts: { readonly keepHeld?: boolean; readonly ownTurnOff?: boolean } = {}): Promise<CopyWipeEnd> {
  const keepHeld = opts.keepHeld === true;
  // What the end that calls this says itself of the owed copies the wipe removes, told in the step just before this call
  // ({@link endSaysOwed}; a start says none itself, {@link wipeAtStart}). So too of the given-up versions.
  const said = takeOwedSaidByEnd(userId);
  const givenUpSaid = takeGivenUpSaidByEnd(userId);
  // A third review: a wipe that waits for the lock (a policy's run holds it) was lost when the tab closed meanwhile, and
  // the copy of an account that signed out stayed on disk. The wipe is owed from this moment until it is made: a mark
  // that holds nothing but which copy, finished by the next start of the app in this browser (finishOwedWipes). A wipe
  // that leaves the held store seals the copy with this mark (vault/copyseal.ts), before it waits for the lock: where the
  // tab stops while it waits, no store of the account, in any tab, writes into the copy until the next start makes it.
  markWipeOwed(userId, keepHeld, false, keepHeld);
  // This origin's Cache Storage goes with the copy, even when the copy's wipe below fails. The copy's wipe never waits for
  // it, and this end waits for it at most CACHE_STORAGE_WAIT_MS: a Cache Storage that does not answer by then is left to
  // finish on its own, and nothing records it as emptied. The owed mark is the copy's alone.
  const emptied = emptyBrowserCaches();
  // How the wipe ended is returned ({@link CopyWipeEnd}): a removal the person asked for says a copy that was not removed.
  // A second review: a wipe that lands while a server's policy counts what waits in the copy made that count "nothing was
  // lost". Every wipe of a copy takes the lock the policy's run takes, so it waits for that run, and the run for it.
  try {
    return await exclusiveForCopy(userId, async () => {
      // The account's own removal of its copy ([ownTurnOff]: Settings' "Remove the offline copy now") holds the own
      // turn-off's mark from the carry to the deletion, as the turn-off does: no store of the account, in this tab or
      // another, queues a change into the copy meanwhile (vault/store.ts waits for the run to end). Cleared below.
      if (opts.ownTurnOff === true) markOwnTurnOff(userId);
      try {
        return await wipeUnderLock(userId, keepHeld, said, undefined, givenUpSaid);
      } finally {
        // A mark of the account's own turn-off found under the copy's lock is one a run left behind (its tab closed in the
        // middle): it goes with the copy, as the account's other marks of it do (a sign-out, an account's deletion). A copy
        // left sealed (the held copies could not be moved out first) keeps it until its owed removal is made.
        if (!copySealed(userId)) clearOwnTurnOff(userId);
      }
    });
  } finally {
    await settledWithin(emptied, CACHE_STORAGE_WAIT_MS);
  }
}

/**
 * The click that confirms an end of [userId]'s copy that was asked over a count (the sign-out, "Forget this server",
 * Settings' "Remove the offline copy now"): [check] reads what is at stake again, under the copy's lock, so no change
 * lands between that count and the wipe. "seal": it is what was shown, so the end's wipe is owed from here and the copy
 * sealed (vault/copyseal.ts): no store of the account, in any tab, writes into it until the wipe is made, which then
 * takes exactly what was counted ([keepHeld]: a wipe that leaves the held store). "go": it is what was shown and nothing
 * can be written into the copy (a stopped one), so nothing is marked. "ask_again": the count moved; nothing is marked,
 * and the caller asks again at the new count. Answers whether the end goes on.
 */
export async function confirmAtCopyLock(userId: string, keepHeld: boolean, check: () => Promise<"seal" | "go" | "ask_again">): Promise<boolean> {
  return await exclusiveForCopy(userId, async () => {
    const r = await check();
    if (r === "seal") markWipeOwed(userId, keepHeld, false, true);
    return r !== "ask_again";
  });
}

/** How long the end of a session waits for this origin's Cache Storage to be emptied before it goes on without it. */
export const CACHE_STORAGE_WAIT_MS = 2_000;

/** Resolves once [p] settles or [ms] have passed, whichever comes first; never rejects. */
function settledWithin(p: Promise<unknown>, ms: number): Promise<void> {
  return new Promise((resolve) => {
    const timer = setTimeout(resolve, ms);
    const done = () => {
      clearTimeout(timer);
      resolve();
    };
    p.then(done, done);
  });
}

/**
 * {@link wipeVaultCache}'s work, for a caller that already holds the copy's lock. The account's
 * own ends (a sign-out, a deletion, forgetting the server, forgetting the earlier account) take the held store too; a
 * wipe with [keepHeld] never does (the account's own turn-off of its copy, an end of the session the person did not ask
 * for, a removal by a server's rule): the held copies a server's rule kept apart, and the changes parked with them, stay
 * for their days. Says how it ended ({@link CopyWipeEnd}). [said]: what the end that runs it says itself of the owed
 * conflict copies the wipe removes ({@link OwedSaidByEnd}); where the wipe is made, those it removes that the end does not
 * say are said on the next screen drawn in this browser ({@link owedRemovedAtStartToSay}), whoever made it. [heldNote]:
 * the least that note counts, and where it is held from this tab's screens for the end that draws its line itself, the
 * note's id handed back. [givenUpSaid]: what that end says itself of the newer versions whose conflict copies were given
 * up that the wipe removes (those the copy keeps, and where it takes the held store, those the held copies keep); those
 * it does not say are noted after the copies still waiting, in a note of their own. Not passed, it is what the end told
 * in the step just before the call ({@link endSaysGivenUp}).
 */
async function wipeUnderLock(
  userId: string,
  keepHeld = false,
  said: OwedSaidByEnd = "read",
  heldNote?: HeldOwedNote,
  givenUpSaid: OwedSaidByEnd = takeGivenUpSaidByEnd(userId),
): Promise<CopyWipeEnd> {
  // An account's end owed for this copy and not made yet takes the held store, whichever wipe of the copy runs now.
  const takeHeld = !keepHeld || owedWipeTakesHeld(userId);
  // A wipe that leaves the held store seals the copy from here (vault/copyseal.ts), before its carry: where the tab stops
  // after the carry and before the deletion, the wipe stays owed and no store of the account, in any tab, writes into the
  // copy until the next start makes it, so that wipe never takes a change nobody was asked about. Made, it ends the seal.
  markWipeOwed(userId, !takeHeld, false, !takeHeld);
  // The owed conflict copies the copy keeps at rest just before its wipe, read from its rows without opening it. Kept with
  // the owed wipe's mark, so that whoever makes the wipe later says the count kept here where it cannot read them.
  // Only a read of rows that are there sets the kept count, and may lower it (another page's sync took some meanwhile).
  // Where the copy is already gone (an earlier try deleted it, and the held store's deletion was refused) or its rows
  // cannot be read, the count kept stands, and it is the one said when the wipe is made: never 0 from a copy not seen.
  const owedNow = await copiesOwedAtRestRead(userId);
  if (typeof owedNow === "number") keepOwedWithWipe(userId, owedNow);
  const owedAtWipe = typeof owedNow === "number" ? owedNow : keptOwedWithWipe(userId);
  // The given-up versions it removes, read and kept the same way: those the copy keeps, and where the held store goes
  // with it, those its held copies keep. A wipe that leaves the held store carries those into it, and removes none.
  const givenUpRest = await givenUpIdsAtRestRead(userId);
  const givenUpNow = Array.isArray(givenUpRest) ? givenUpRest.length + (takeHeld ? await givenUpKeptWithHolds(userId) : 0) : null;
  if (givenUpNow !== null) keepGivenUpWithWipe(userId, givenUpNow);
  const givenUpAtWipe = givenUpNow ?? keptGivenUpWithWipe(userId);
  // A wipe that leaves the held store first carries the copy's own holding area into it (its held copies and the changes
  // parked in them), by the carry a server's rule's removal makes (idbcache carryHeld): nothing parked in the copy goes
  // with it. Where that carry fails (the copy cannot be read, the held store cannot be written), the copy is not deleted:
  // the wipe stays owed, so the copy stays closed, and it is made again at the next start (finishOwedWipes). Until then
  // the copy is sealed (vault/copyseal.ts): no store of the account, in any tab, writes into it, so the wipe made later
  // never takes a change made after this one counted what it takes.
  if (!takeHeld && (await carryHeld(userId, null)) === null) {
    markWipeOwed(userId, true, false, true);
    return "held_not_moved";
  }
  const cache = await openVaultCache(userId, { forDeletion: true });
  await cache.wipe();
  // The account's own end takes the held copies a server's rule kept apart from the copy too (idbcache held store).
  if (takeHeld) await deleteHeldStore(userId);
  // The deletion never fails loudly (idbcache's deleteDb): a deletion the browser refused, or a copy that could not be
  // opened to be wiped (a stopped one is never deleted for that), leaves the copy where it was. The wipe then stays owed,
  // and is made again at the next start (finishOwedWipes) and before the copy is opened again (opensession.ts copyHere).
  const gone = (await readWaiting(userId)).kind === "none" && (!takeHeld || !(await heldStoreExists(userId)));
  // THE ONE POINT WHERE AN OWED WIPE IS MADE, for every road that wipes a copy (every wipe of a copy runs here, and a copy
  // found gone counts as made). Every road added later that makes a wipe comes through here and keeps this rule: the count
  // the wipe removes, read here or kept from an earlier try, leaves the account's keys for the counts to be said (numbers
  // only, in one write with the account's id leaving them), less what the end that made it says itself
  // ({@link owedUnsaidByEnd}); it is said on the next screen drawn in this browser. Never dropped unsaid, but where an
  // account's deletion says in its own words that everything goes. A wipe still owed says nothing yet, and keeps its
  // count.
  if (gone) {
    // A note made for an end that counted them itself never counts fewer than that end's count ([heldNote].atLeast),
    // held for its line or not: where this read fails or reads too few, the page's count is said, never hidden.
    const unsaid = owedUnsaidByEnd(said, owedNow, owedAtWipe);
    const id = noteOwedRemovedAtStart(userId, heldNote === undefined ? unsaid : Math.max(unsaid, heldNote.atLeast), heldNote?.held === true);
    if (heldNote?.held === true) heldNote.id = id;
    // Then the given-up versions it removed that the end did not say, in a note of their own, said after that one.
    noteGivenUpRemovedAtStart(owedUnsaidByEnd(givenUpSaid, givenUpNow, givenUpAtWipe));
  }
  if (gone) clearWipeOwed(userId);
  // The account's own end takes the marks of its copy with it (a turn-off that waits, a server's removal under way), so
  // that none is left to act on a copy made later.
  if (gone && takeHeld) {
    clearTurnOffWaits(userId);
    clearCopyBeingRemoved(userId);
  }
  return gone ? "gone" : "stays";
}

/**
 * How a wipe of a copy ended: "gone" (the copy is deleted), "stays" (the browser did not delete it; the wipe stays owed),
 * or "held_not_moved" (a wipe that leaves the held store could not first move the copy's own held copies into it, so
 * the copy was not deleted; the wipe stays owed and the copy closed, and it is made again at the next start).
 */
export type CopyWipeEnd = "gone" | "stays" | "held_not_moved";

/** The owed wipe's key and its copy-only mark (vault/policywipe.ts, where the store reads them too). */
export { WIPE_OWED_PREFIX };

function markWipeOwed(userId: string, keepHeld = false, endsStop = false, seal = false): void {
  try {
    const was = localStorage.getItem(WIPE_OWED_PREFIX + userId);
    // A removal of a stopped copy owed for it keeps saying so until the copy is gone (finishOwedWipe ends the stop then).
    const stop = endsStop || was?.includes(OWED_ENDS_STOP) === true ? OWED_ENDS_STOP : "";
    // A copy sealed after a removal that could not move its held copies out first stays sealed until a wipe is made.
    const sealed = seal || was?.includes(OWED_SEALED) === true ? OWED_SEALED : "";
    // An owed wipe that takes the held store too (an account's end) is never made a copy-only one.
    if (keepHeld && was !== null && !was.startsWith(OWED_COPY_ONLY)) {
      const add = (stop !== "" && !was.includes(OWED_ENDS_STOP) ? OWED_ENDS_STOP : "") + (sealed !== "" && !was.includes(OWED_SEALED) ? OWED_SEALED : "");
      if (add !== "") localStorage.setItem(WIPE_OWED_PREFIX + userId, add + was);
      return;
    }
    localStorage.setItem(WIPE_OWED_PREFIX + userId, (keepHeld ? OWED_COPY_ONLY : "") + sealed + stop + String(Date.now()));
  } catch {
    /* storage unreachable: the wipe still goes on in this tab */
  }
}

/** Whether the wipe owed for [userId]'s copy is a copy-only one (a wipe with [keepHeld]): it leaves the held store. */
function owedWipeKeepsHeld(userId: string): boolean {
  try {
    return localStorage.getItem(WIPE_OWED_PREFIX + userId)?.startsWith(OWED_COPY_ONLY) === true;
  } catch {
    return false;
  }
}

/**
 * The wipe owed for [userId]'s copy, made as it was asked: a copy-only one leaves the held store. Where it removes the copy
 * with owed conflict copies kept in it, the first screen says them ({@link owedRemovedAtStartToSay}). Never rejects.
 */
export async function finishOwedWipe(userId: string): Promise<void> {
  const endsStop = owedWipeEndsStop(userId);
  wipeAtStart(userId);
  await wipeVaultCache(userId, { keepHeld: owedWipeKeepsHeld(userId) }).catch(() => {});
  // A removal of a stopped copy (removeStoppedCopy) whose tab closed before it ended: the copy is gone now, so its stop goes.
  if (endsStop && !wipeIsOwed(userId)) clearRestoreStop(userId);
}

/** The owed wipe's mark of a removal of a stopped copy (removeStoppedCopy): the stop goes once the copy is gone. */
const OWED_ENDS_STOP = "stop:";

/** Whether the wipe owed for [userId]'s copy is a removal of a stopped copy, whose stop goes with it. */
function owedWipeEndsStop(userId: string): boolean {
  try {
    return localStorage.getItem(WIPE_OWED_PREFIX + userId)?.includes(OWED_ENDS_STOP) === true;
  } catch {
    return false;
  }
}

function clearWipeOwed(userId: string): void {
  try {
    localStorage.removeItem(WIPE_OWED_PREFIX + userId);
    localStorage.removeItem(WIPE_OWED_COPIES_PREFIX + userId);
    localStorage.removeItem(givenUpWithWipeKey(userId));
  } catch {
    /* storage unreachable */
  }
  // The count a forgetting carried for this copy goes with the owed wipe ({@link carryOwedToStart}); a made wipe has moved
  // it to the counts to be said first ({@link noteOwedRemovedAtStart}).
  const r = owedAtStartRecord();
  if (r.waiting.delete(userId)) writeOwedAtStartRecord(r);
}

/**
 * What an end that wipes a copy says itself, in its own lines, of the owed conflict copies at rest the wipe removes:
 * - a number: the count its own line says (140-5 after, or 140-9 in its ask), read from the rows before the wipe;
 * - "read": what the rows show at the wipe: an end that says the owed copies it reads at rest, as every removal of a copy
 *   at rest does, where no count of them was read in this tab since the last wipe (one read is taken as the number);
 * - "all": its own words say that everything of the account goes (an account's deletion), so no count is said apart.
 * A start that makes a wipe owed from an earlier visit says none itself: 0.
 */
export type OwedSaidByEnd = number | "read" | "all";

/**
 * Of the [owedAtWipe] owed copies a made wipe removed ([owedNow]: the rows as the wipe read them, a number only where they
 * were there and read), those the end that made it did not say itself ([said]). Where the rows could not be read, or the
 * copy was already gone, no end read them, so the count kept from the earlier try is said here in full, unless the end's
 * own words cover everything.
 */
function owedUnsaidByEnd(said: OwedSaidByEnd, owedNow: number | "none" | null, owedAtWipe: number): number {
  if (said === "all") return 0;
  if (said === "read") return typeof owedNow === "number" ? 0 : owedAtWipe;
  return Math.max(0, owedAtWipe - said);
}

/**
 * By copy, what the end whose wipe of it is called next says itself ({@link OwedSaidByEnd}): told by {@link endSaysOwed}
 * in the step just before the call, and taken by {@link wipeVaultCache} as it is called, before anything else can run.
 * A wipe called with nothing told is one whose end says the owed copies its own count read at rest
 * ({@link takeOwedSaidByEnd}).
 */
const owedSaidByEnds = new Map<string, OwedSaidByEnd>();

/** Tells the wipe of [userId]'s copy called next, in this same step, what its end says itself ({@link OwedSaidByEnd}). */
export function endSaysOwed(userId: string, said: OwedSaidByEnd): void {
  owedSaidByEnds.set(userId, said);
}

/**
 * What the end of the wipe of [userId]'s copy called now says itself ({@link endSaysOwed}). Where it told nothing, it says
 * the owed copies its own count read at rest just before: that count, as this tab last read it (vault/store.ts
 * takeOwedCountReadAtRest; 0 where that read saw no copy or could not read its rows, so none was said), or, where no
 * count was read since, "read". Either way the count read is taken, so a later wipe never goes by it.
 */
function takeOwedSaidByEnd(userId: string): OwedSaidByEnd {
  const told = owedSaidByEnds.get(userId);
  owedSaidByEnds.delete(userId);
  const counted = takeOwedCountReadAtRest(userId);
  if (told !== undefined) return told;
  return counted === undefined ? "read" : (counted ?? 0);
}

/**
 * By copy, what the end whose wipe of it is called next says itself of the newer versions whose conflict copies were
 * given up that the wipe removes ({@link OwedSaidByEnd}, as for the copies still waiting): told by {@link endSaysGivenUp}
 * in the step just before the call, and taken by {@link wipeVaultCache} as it is called.
 */
const givenUpSaidByEnds = new Map<string, OwedSaidByEnd>();

/** Tells the wipe of [userId]'s copy called next, in this same step, what its end says itself of the given-up versions. */
export function endSaysGivenUp(userId: string, said: OwedSaidByEnd): void {
  givenUpSaidByEnds.set(userId, said);
}

/**
 * What the end of the wipe of [userId]'s copy called now says itself of the given-up versions ({@link endSaysGivenUp});
 * where it told nothing, the count this tab last read for an end's question (vault/store.ts takeGivenUpCountReadAtRest),
 * or "read" where none was read since. Either way the count read is taken.
 */
function takeGivenUpSaidByEnd(userId: string): OwedSaidByEnd {
  const told = givenUpSaidByEnds.get(userId);
  givenUpSaidByEnds.delete(userId);
  const counted = takeGivenUpCountReadAtRest(userId);
  if (told !== undefined) return told;
  return counted === undefined ? "read" : (counted ?? 0);
}

/** Tells the wipe of [userId]'s copy called next, in this same step, that a start makes it: a start says none itself. */
function wipeAtStart(userId: string): void {
  endSaysOwed(userId, 0);
  endSaysGivenUp(userId, 0);
}

/** The count of owed conflict copies a copy kept at rest when its wipe was last tried, kept with the owed wipe's mark. */
const WIPE_OWED_COPIES_PREFIX = "andvari.wipeOwedCopies.";

/**
 * Keeps [n], read from the rows of [userId]'s copy that are there, as the count kept with its owed wipe: under the
 * account's key, and in the count a forgetting carried for it where there is one ({@link carryOwedToStart}).
 */
function keepOwedWithWipe(userId: string, n: number): void {
  try {
    if (n <= 0) localStorage.removeItem(WIPE_OWED_COPIES_PREFIX + userId);
    else localStorage.setItem(WIPE_OWED_COPIES_PREFIX + userId, String(n));
  } catch {
    /* storage unreachable: a start that cannot read the copy then says none */
  }
  const r = owedAtStartRecord();
  if (!r.waiting.has(userId)) return;
  if (n > 0) r.waiting.set(userId, n);
  else r.waiting.delete(userId);
  writeOwedAtStartRecord(r);
}

/** Where the count of given-up versions a copy kept when its wipe was last tried is kept: under the account's key. */
const givenUpWithWipeKey = (userId: string): string => `${WIPE_OWED_COPIES_PREFIX}${userId}.givenUp`;

/**
 * Keeps [g], the given-up versions the wipe of [userId]'s copy removes as read from rows that are there, with its owed
 * wipe, as {@link keepOwedWithWipe} keeps the copies still waiting: a wipe made later that cannot read them says this.
 */
function keepGivenUpWithWipe(userId: string, g: number): void {
  try {
    if (g <= 0) localStorage.removeItem(givenUpWithWipeKey(userId));
    else localStorage.setItem(givenUpWithWipeKey(userId), String(g));
  } catch {
    /* storage unreachable: a wipe made later that cannot read the copy says none */
  }
}

/** The count kept by {@link keepGivenUpWithWipe}; 0 where none is kept or it does not read. */
function keptGivenUpWithWipe(userId: string): number {
  try {
    const g = Number(localStorage.getItem(givenUpWithWipeKey(userId)) ?? "0");
    return isCount(g) ? g : 0;
  } catch {
    return 0;
  }
}

/** The count kept under the account's key alone; 0 where none is kept or it does not read. */
function keptUnderAccount(userId: string): number {
  try {
    const n = Number(localStorage.getItem(WIPE_OWED_COPIES_PREFIX + userId) ?? "0");
    return isCount(n) ? n : 0;
  } catch {
    return 0;
  }
}

/**
 * The count kept by {@link keepOwedWithWipe}: under the account's key, or, where a forgetting's walk removed that key,
 * the one the forgetting carried before the walk ({@link carryOwedToStart}). 0 where none is kept or it does not read.
 */
function keptOwedWithWipe(userId: string): number {
  const n = keptUnderAccount(userId);
  return n > 0 ? n : (owedAtStartRecord().waiting.get(userId) ?? 0);
}

/**
 * A forgetting of [userId]'s account (the click's, or a start's that finishes one, {@link settleForgettings}) carries the
 * count kept with the copy's owed wipe into the browser's own record, before its walk removes the account's keys: a count
 * kept is never removed before it is said. The wipe that is made says it where it cannot read the rows; the count goes
 * once that wipe is made ({@link noteOwedRemovedAtStart}).
 */
function carryOwedToStart(userId: string): void {
  const n = keptUnderAccount(userId);
  if (n <= 0) return;
  const r = owedAtStartRecord();
  r.waiting.set(userId, n);
  writeOwedAtStartRecord(r);
}

/**
 * The browser's record of the owed conflict copies that made wipes of copies removed and that their ends did not say
 * themselves: [toSay], one note per copy, each with its own id, to be said once; and [waiting], the counts a forgetting
 * carried for wipes not made yet, by account ({@link carryOwedToStart}). Not keyed by the account: a forgetting of that
 * account keeps it.
 */
const OWED_REMOVED_AT_START_KEY = "andvari.owedRemovedAtStart";

/**
 * One count to be said ([n]), under an id of its own ([id], a random number), so a page clears only the notes it drew.
 * [g]: the newer versions whose conflict copies were given up that the wipe removed, said after [n] ({@link
 * noteGivenUpRemovedAtStart}: a note of its own, [n] 0); absent where there is none.
 */
export type OwedRemovedNote = { readonly id: number; readonly n: number; readonly g?: number };

type OwedAtStartRecord = { toSay: OwedRemovedNote[]; readonly waiting: Map<string, number> };

const isCount = (n: unknown): n is number => typeof n === "number" && Number.isSafeInteger(n) && n > 0;

/** The record kept under {@link OWED_REMOVED_AT_START_KEY}; empty where nothing reads. */
function owedAtStartRecord(): OwedAtStartRecord {
  const r: OwedAtStartRecord = { toSay: [], waiting: new Map() };
  try {
    const kept: unknown = JSON.parse(localStorage.getItem(OWED_REMOVED_AT_START_KEY) ?? "null");
    if (kept === null || typeof kept !== "object") return r;
    const { toSay, waiting } = kept as { toSay?: unknown; waiting?: unknown };
    if (Array.isArray(toSay)) {
      for (const t of toSay) {
        if (!Array.isArray(t) || typeof t[0] !== "number" || !Number.isSafeInteger(t[0])) continue;
        // A note of given-up versions alone counts none of the copies still waiting ([n] 0).
        if (isCount(t[2]) && (t[1] === 0 || isCount(t[1]))) r.toSay.push({ id: t[0], n: t[1] as number, g: t[2] });
        else if (isCount(t[1])) r.toSay.push({ id: t[0], n: t[1] });
      }
    }
    if (Array.isArray(waiting)) for (const w of waiting) if (Array.isArray(w) && typeof w[0] === "string" && isCount(w[1])) r.waiting.set(w[0], w[1]);
  } catch {
    /* nothing reads: nothing kept */
  }
  return r;
}

/** Writes [r] in one step, each note as numbers only ([id, n], or [id, n, g]); the key goes where nothing is left in it. */
function writeOwedAtStartRecord(r: OwedAtStartRecord): void {
  try {
    if (r.toSay.length === 0 && r.waiting.size === 0) localStorage.removeItem(OWED_REMOVED_AT_START_KEY);
    else localStorage.setItem(OWED_REMOVED_AT_START_KEY, JSON.stringify({ toSay: r.toSay.map((t) => (t.g !== undefined && t.g > 0 ? [t.id, t.n, t.g] : [t.id, t.n])), waiting: [...r.waiting] }));
  } catch {
    /* storage unreachable */
  }
}

/** A random id for a note, none of [taken]'s. */
function freshNoteId(taken: readonly OwedRemovedNote[]): number {
  for (;;) {
    const [hi, lo] = crypto.getRandomValues(new Uint32Array(2));
    const id = (hi! & 0x1fffff) * 0x100000000 + lo!;
    if (!taken.some((t) => t.id === id)) return id;
  }
}

/**
 * Notes that the made wipe of [userId]'s copy removed [n] owed conflict copies with it that its end did not say (none
 * noted for 0), under a new note's id, in the same write that drops the count a forgetting carried for that wipe (the
 * account's id leaves the record there), and tells the page. [held]: the end that made it draws their line itself where
 * it can, so this tab's screens leave the note to it ({@link notesHeldForEnd}) and the page is not told. Answers the id.
 */
function noteOwedRemovedAtStart(userId: string, n: number, held = false): number | undefined {
  const r = owedAtStartRecord();
  const carried = r.waiting.delete(userId);
  const id = n > 0 ? freshNoteId(r.toSay) : undefined;
  if (id !== undefined) r.toSay.push({ id, n });
  if (id !== undefined && held) notesHeldForEnd.add(id);
  if (id !== undefined || carried) writeOwedAtStartRecord(r);
  if (id !== undefined && !held) tellOwedRemovedHeard();
  return id;
}

/**
 * Notes that the made wipe of a copy removed [g] newer versions whose conflict copies were given up that its end did not
 * say (none noted for 0): a note of its own, made after the wipe's note of the copies still waiting, so the screen says
 * its line right after theirs. Never held for an end: the next screen drawn says it. Tells the page.
 */
function noteGivenUpRemovedAtStart(g: number): void {
  if (g <= 0) return;
  const r = owedAtStartRecord();
  r.toSay.push({ id: freshNoteId(r.toSay), n: 0, g });
  writeOwedAtStartRecord(r);
  tellOwedRemovedHeard();
}

/**
 * The note a wipe makes for an end that counted the owed copies itself ({@link wipeUnderLock}). [atLeast]: the end's
 * own count of the owed copies at rest, the least the note counts, held or not. [held]: the note is held for the end
 * that draws its line, and the wipe hands back its [id].
 */
type HeldOwedNote = { readonly atLeast: number; readonly held: boolean; id?: number };

/**
 * The notes made in this tab that the end of a removal draws itself after it (a turn-off that waited, finished at an
 * opening): this tab's screens leave them to that end until it clears them or lets them go. Only in this tab's memory, so
 * a tab that ends first leaves them to the next start, as every note.
 */
const notesHeldForEnd = new Set<number>();

/**
 * The end that held note [id] drew its line, which counts [said] of the owed copies: the note is cleared, once that line
 * is on the screen, only where [said] is at least the note's count. Otherwise (or where the note does not read) it is
 * let go, and the screen drawn says it, even where the line said some of them: said twice, never lost.
 */
export function owedNoteDrawnByEnd(id: number, said: number): void {
  const n = owedRemovedAtStartToSay().find((t) => t.id === id)?.n;
  if (n === undefined || n > said) {
    owedNoteNotDrawnByEnd(id);
    return;
  }
  owedRemovedAtStartSaid([id]);
  notesHeldForEnd.delete(id);
}

/** The end that held note [id] could not draw its line (its vault closed first): the screen drawn says the note. */
export function owedNoteNotDrawnByEnd(id: number): void {
  if (notesHeldForEnd.delete(id)) tellOwedRemovedHeard();
}

function tellOwedRemovedHeard(): void {
  for (const fn of [...owedRemovedAtStartHeard]) fn();
}

/** What the page runs when a start's wipe noted owed conflict copies it removed ({@link onOwedRemovedAtStart}). */
const owedRemovedAtStartHeard = new Set<() => void>();

/**
 * Runs [fn] each time a wipe a start makes notes owed conflict copies it removed with the copy (the page then reads them
 * with {@link owedRemovedAtStartToSay}). Returns the way to stop.
 */
export function onOwedRemovedAtStart(fn: () => void): () => void {
  owedRemovedAtStartHeard.add(fn);
  return () => {
    owedRemovedAtStartHeard.delete(fn);
  };
}

/**
 * The notes, one per copy, of the owed conflict copies that made wipes removed and their ends did not say
 * ({@link wipeUnderLock}), still to be said. Only a wipe that was made is noted, and never a count of 0. Read without
 * clearing them: the page clears the notes it drew, by their ids, only once the line is on the screen
 * ({@link owedRemovedAtStartSaid}), so a tab closed before that says them at the next start.
 */
export function owedRemovedAtStartToSay(): OwedRemovedNote[] {
  return owedAtStartRecord().toSay;
}

/**
 * The notes still to be said that a page has not put in its line yet: those whose ids are not among [shown], the ids that
 * page drew and has not cleared, nor held for an end that draws their line itself ({@link notesHeldForEnd}). Another
 * page's note is never taken for one of this page's.
 */
export function owedRemovedNotesToDraw(shown: readonly number[]): OwedRemovedNote[] {
  return owedRemovedAtStartToSay().filter((t) => !shown.includes(t.id) && !notesHeldForEnd.has(t.id));
}

/** Clears the notes of [ids], read with {@link owedRemovedAtStartToSay} and now drawn; every other note stays to be said. */
export function owedRemovedAtStartSaid(ids: readonly number[]): void {
  const r = owedAtStartRecord();
  const left = r.toSay.filter((t) => !ids.includes(t.id));
  if (left.length === r.toSay.length) return;
  r.toSay = left;
  writeOwedAtStartRecord(r);
}

/** {@link owedRemovedAtStartToSay} and {@link owedRemovedAtStartSaid} in one step, for a caller that says them at once. */
export function takeOwedRemovedAtStart(): number[] {
  const out = owedRemovedAtStartToSay();
  owedRemovedAtStartSaid(out.map((t) => t.id));
  return out.map((t) => t.n);
}

/**
 * Empties this origin's Cache Storage, every cache in it. The web vault keeps nothing there itself, so whatever is there
 * (an answer of the API put there by an earlier build's worker or another script of this origin) goes when a session
 * ends here, as the offline copy does. The server's sign-out answer empties the HTTP cache; this is the part the page
 * itself controls. Never rejects: a browser without Cache Storage, or one that refuses, ends the session all the same.
 */
export async function emptyBrowserCaches(): Promise<void> {
  try {
    // Read inside the try: a document that may not use Cache Storage throws on the read itself.
    const store = (globalThis as { caches?: CacheStorage | null }).caches;
    if (store === undefined || store === null) return;
    for (const name of await store.keys()) {
      try {
        await store.delete(name);
      } catch {
        /* this cache refused: the others still go */
      }
    }
  } catch {
    /* Cache Storage unreachable: nothing to empty here */
  }
}

/** Whether a wipe of [userId]'s copy was asked for in this browser and not made yet (in any tab). */
export function wipeIsOwed(userId: string): boolean {
  try {
    return localStorage.getItem(WIPE_OWED_PREFIX + userId) !== null;
  } catch {
    return false;
  }
}

/** The copies whose wipe is owed. */
export function owedWipes(): string[] {
  const out: string[] = [];
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i);
      if (k !== null && k.startsWith(WIPE_OWED_PREFIX)) out.push(k.slice(WIPE_OWED_PREFIX.length));
    }
  } catch {
    /* storage unreachable */
  }
  return out;
}

/**
 * At each start of the app, with or without a session: every wipe owed from an earlier tab (a sign-out, Settings turning
 * the copy off, an account deletion, whose tab was closed while the wipe waited) is made now, so a person who signed out
 * does not find the copy still on disk. Each waits for the copy's lock as any wipe does. Never rejects.
 */
export async function finishOwedWipes(): Promise<void> {
  await Promise.all(owedWipes().map((u) => finishOwedWipe(u)));
  // A mark of an own turn-off whose tab closed in the middle goes too, under the copy's lock (afterOwnTurnOff): the copy
  // is as that run left it, and no change of the account waits for a run that is gone.
  await Promise.all(ownTurnOffsMarked().map((u) => afterOwnTurnOff(u)));
}

/** The copies an own turn-off is marked as running for (vault/policywipe.ts OWN_TURN_OFF_PREFIX). */
function ownTurnOffsMarked(): string[] {
  const out: string[] = [];
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i);
      if (k !== null && k.startsWith(OWN_TURN_OFF_PREFIX)) out.push(k.slice(OWN_TURN_OFF_PREFIX.length));
    }
  } catch {
    /* storage unreachable */
  }
  return out;
}

/**
 * True for a localStorage key that belongs to [userId]: every per-account key this client writes is `andvari.<what>.<userId>`
 * or `andvari.<what>.<userId>.<sub>` (`andvari.cs.<userId>.*` client state — the account-state copy and high-water seq, the
 * personal-wrap cache, the trust records —, the cache opt-in and consent markers, the auto-lock and last-export stamps, the
 * self-identity pin, and the post-cut-over stores `andvari.log2.<userId>.<vaultId>.*`, `andvari.as2.<userId>.*`,
 * `andvari.recmirror.<userId>`, `andvari.current.<userId>`, `andvari.onetap.<userId>`, `andvari.how.<userId>`). A userId is
 * a UUID, which carries no dot. Only the third segment names the account: a vault id elsewhere in another account's key
 * (a server chooses which vault ids a browser sees) never makes that key this account's.
 */
export function isAccountScopedKey(key: string, userId: string): boolean {
  return key.startsWith("andvari.") && key.split(".")[2] === userId;
}

/**
 * Account deletion (spec 03 §13, client duty) — after the server CONFIRMED the deletion, remove everything this browser holds
 * for the account: the session record and this tab's token slot ({@link clearSession}), every localStorage key scoped to the
 * userId ({@link isAccountScopedKey}), the spec 01 §5 self-identity records ({@link forgetSelfIdentity}: the pin, and the email
 * binding where it names this account), and the offline copy (the account's IndexedDB). Device-wide settings — theme, install
 * id, server address, an earlier version's browser-wide offline-copy no and the org's cache pin — are not account data and stay.
 *
 * The synchronous part runs before the first await, so the caller can drop its token pair right after the call and no
 * rotation hook writes the session back; the returned promise settles when the IndexedDB wipe has (idbcache's wipe never
 * rejects, and neither does this). Not for sign-out: a sign-out keeps the self-identity records on purpose (an admin
 * recovery revokes every session first, spec 01 §5).
 */
export async function wipeLocalAccountState(userId: string, email?: string, deletion: "confirmed" | "unconfirmed" = "confirmed"): Promise<void> {
  // A deletion whose outcome is not known (the person's "Forget" after the session ended during the request) keeps the
  // records of which account the address is and of its identity key, as a sign-out does: the account may still exist.
  const keepIdentity = deletion === "unconfirmed";
  clearSession();
  dropUnconfirmedRefresh(userId);
  // The names this page holds in memory of the account's items whose editors a lock closed go with the account, as its
  // record at rest does with its keys below.
  clearEditorCuts(userId);
  const doomed: string[] = [];
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i);
      if (k !== null && isAccountScopedKey(k, userId) && !(keepIdentity && k === selfIdentityPinKey(userId))) doomed.push(k);
    }
  } catch {
    /* storage unreachable: nothing persisted to remove */
  }
  for (const k of doomed) lsRemove(k);
  if (!keepIdentity) forgetSelfIdentity(userId, email);
  // The 2026-11-16 walk: the device record (one key for the whole browser) still mapped the account to its deviceId, and
  // its address hash to the account, after "this browser kept nothing of it".
  new DeviceIdentity().forget(userId);
  // A server's policy wipe's notice kept for the account's copy is a word owed to the person about changes that were
  // lost: it stays, to be said once, but under a key of its own and no longer under the account's id (as at a forgetting).
  try {
    detachPolicyWipeNotice(userId);
  } catch {
    /* storage unreachable: nothing persisted to move */
  }
  // The deletion's own words say that everything of the account goes, owed copies with it: no count is said apart, and a
  // count a forgetting carried for the copy leaves the record with the wipe. So do the given-up versions.
  endSaysOwed(userId, "all");
  endSaysGivenUp(userId, "all");
  await wipeVaultCache(userId);
}

/**
 * §E.4 / breaker #9: how many UNSYNCED offline edits (pending + staged-denied queue rows) a
 * wipe of this account's cache would destroy. Two callers, two jobs (H135 split them, R07
 * corrected this note): SignOutLink reads it at click time to arm the inline confirm that
 * BLOCKS a user sign-out ("N unsynced changes will be lost"), and App.signOut — the
 * unconditional wipe choke point — reads it to SURFACE the count on a definitive-401 wipe it
 * cannot block. Opens read-only then closes; 0 on a NullCache / unsupported IDB /
 * any error (a count failure must never wedge sign-out). The store owns the live count while a
 * vault is open (VaultStore.queuedMutationCount); this is the choke-point path where it is not.
 */
export async function pendingSyncCount(userId: string): Promise<number> {
  // Read as the copy is: counting never creates a copy, nor deletes one that cannot be opened.
  const w = await readWaiting(userId);
  // A conflict copy of an item with files that waits in the copy is one change not sent, as a queued change is.
  return w.kind === "read" ? w.pending.length + w.staged.length + w.conflictCopies : 0;
}

/**
 * What a wipe that leaves the held store loses of [userId]'s copy ([unsent]): the changes waiting in its queue (refused
 * for their vault or not) that are parked neither in the copy's own holding area (carried into the held store before the
 * copy goes, wipeUnderLock) nor in the held store; null where the copy cannot be read. And whether anything is held for
 * the account here ([held]: held copies in the copy's holding area or the held store). The copy and the held store are
 * read side by side. Asking makes nothing.
 * Where an account's end is owed for the copy and not made yet, that wipe takes the held store too, whichever wipe runs
 * (wipeUnderLock): then every change not sent goes ({@link unsentChangeCount}), and nothing held stays ([held] false).
 */
export async function lostKeepingHeld(userId: string): Promise<{ readonly unsent: number | null; readonly held: boolean }> {
  if (owedWipeTakesHeld(userId)) return { unsent: await unsentChangeCount(userId), held: false };
  const [w, held] = await Promise.all([readWaiting(userId), heldCopiesAtRest(userId)]);
  const kept = new Set(held.flatMap((h) => h.parked.map((m) => m.mutationId)));
  const unsent = w.kind === "unreadable" ? null : w.kind === "none" ? 0 : [...w.pending, ...w.staged].filter((m) => !kept.has(m.mutationId)).length + w.conflictCopies;
  return { unsent, held: held.length > 0 };
}

/**
 * {@link pendingSyncCount} for a wipe that leaves the held store (an end of the session the person did not ask for): the
 * changes waiting in the copy that go with it ({@link lostKeepingHeld}). 0 where nothing can be read, as pendingSyncCount.
 */
export async function pendingLostKeepingHeld(userId: string): Promise<number> {
  return (await lostKeepingHeld(userId)).unsent ?? 0;
}

/**
 * Design §4.4: how many changes made in this browser were not sent, for the line said before an
 * act that deletes this browser's copy of [userId]'s account. Counted as the shared code counts them: the queue's
 * pending and refused rows, and every change parked with a vault held back (never the number of held vaults, which
 * would say too few). The same count a server's policy wipe says afterwards (vault/policywipe.ts). Read while locked too: the
 * queue is in IndexedDB, so it can be counted without the keys. Null when a copy exists and cannot be read (another
 * schema, a failed read): this browser cannot tell, which is never said as none, and the copy is left as it is. 0 on a
 * browser that keeps no copy (nothing is queued without one); asking creates none. The changes parked with the held
 * copies a server's rule kept apart from the copy (the held store, which the account's own ends delete too) are counted
 * as well, each once wherever it is kept; a held store that cannot be read is "cannot tell".
 */
export async function unsentChangeCount(userId: string): Promise<number | null> {
  // The copy and the held store are read side by side, not one after the other.
  const [w, held] = await Promise.all([readWaiting(userId), heldKeptApart(userId)]);
  if (w.kind === "unreadable") return null;
  if (held === "unreadable") return null;
  const inCopy = w.kind === "none" ? 0 : w.pending.length + w.staged.length + w.parked + w.conflictCopies;
  return inCopy + (held?.parked ?? 0);
}

/**
 * What [userId]'s held store keeps apart from the copy (idbcache heldStoreCount: its held copies, and the changes parked
 * with them that the copy does not hold too); null where there is none; "unreadable" where it cannot be read. Asking
 * makes nothing.
 */
async function heldKeptApart(userId: string): Promise<{ readonly held: number; readonly parked: number } | null | "unreadable"> {
  try {
    return await heldStoreCount(userId);
  } catch {
    return "unreadable";
  }
}

/**
 * Whether this browser keeps held copies of [userId] apart from its copy (a server's rule removed the copy and kept them),
 * so that an end of the account asks first: also where they cannot be read. Asking makes nothing.
 */
export async function heldCopiesKeptApart(userId: string): Promise<boolean> {
  const held = await heldKeptApart(userId);
  return held === "unreadable" || (held !== null && held.held > 0);
}

/**
 * Whether this browser keeps held copies of [userId] anywhere (the copy's holding area or the held store), which an end
 * of the account removes: also where the held store cannot be read. Asking makes nothing.
 */
export async function heldCopiesHere(userId: string): Promise<boolean> {
  const [apart, all] = await Promise.all([heldCopiesKeptApart(userId), heldCopiesAtRest(userId)]);
  return apart || all.length > 0;
}

/** The ids of the changes that wait in [userId]'s copy to be sent (its queue's rows, refused for their vault or not);
 *  none where no copy is kept; null where the copy cannot be read. */
export async function waitingChangeIds(userId: string): Promise<string[] | null> {
  const w = await readWaiting(userId);
  if (w.kind === "none") return [];
  if (w.kind === "unreadable") return null;
  return [...w.pending, ...w.staged].map((m) => m.mutationId);
}

/**
 * Whether this browser keeps a copy of an account, and how many changes in it were not sent (null: cannot tell); and how
 * many changes to shared vaults the account signed here are held, not known to be stored ({@link heldSharedChanges}).
 */
export interface EarlierCopy {
  readonly kept: boolean;
  readonly unsent: number | null;
  readonly held: number | null;
  /** The owed conflict copies the copy keeps, which go with it (vault/store.ts copiesOwedAtRest), counted apart from the
   *  changes; absent where there is none. */
  readonly owed?: number;
  /** The newer versions whose conflict copies were given up that the copy and its held copies keep, which go with them
   *  (vault/store.ts givenUpTakenWithHolds), counted apart again; absent where there is none. */
  readonly givenUp?: number;
}

/**
 * The changes to shared vaults that [userId] signed in this browser and that are held, not known to be stored at the
 * server: what the shared-vault code keeps at rest outside the copy, one record per vault (`andvari.log2.<id>.<vault>.pending`),
 * named also by its index (`andvari.log2.<id>.pending-index`), and kept across a sign-out. A forgetting removes them. The
 * number of those the server's own answer said it did not store; 0 where none is held (or only ones it said it stored);
 * null, "cannot tell", where any one may have reached the server (its answer was lost or never came: it is never counted
 * as not sent) or a record cannot be read.
 */
export function heldSharedChanges(userId: string): number | null {
  const vaults = new Set<string>();
  try {
    for (const v of (localStorage.getItem(`andvari.log2.${userId}.pending-index`) ?? "").split(",")) if (v !== "") vaults.add(v);
    for (let i = 0; i < localStorage.length; i++) {
      const p = localStorage.key(i)?.split(".");
      if (p && p.length === 5 && p[0] === "andvari" && p[1] === "log2" && p[2] === userId && p[4] === "pending") vaults.add(p[3]!);
    }
  } catch {
    return null;
  }
  let n = 0;
  for (const v of vaults) {
    let raw: string | null;
    let flag: string | null;
    try {
      raw = localStorage.getItem(`andvari.log2.${userId}.${v}.pending`);
      flag = localStorage.getItem(`andvari.log2.${userId}.${v}.flag`);
    } catch {
      return null;
    }
    if (raw === null) continue; // the index names a vault with nothing held
    // A frozen vault holds nothing: its change was dropped at the freeze (a record kept from before that rule is not one).
    if (flag?.startsWith("frozen:") === true) continue;
    let held: { frame?: unknown; acked?: unknown; notStored?: unknown } | null;
    try {
      held = JSON.parse(raw) as typeof held;
    } catch {
      return null;
    }
    if (held === null || typeof held !== "object" || typeof held.frame !== "string") return null;
    if (held.acked === true) continue; // the server's own answer said it is stored
    if (held.notStored !== true) return null; // it may have arrived
    n++;
  }
  return n;
}

/**
 * What the second confirmation of "Forget the earlier account on this device" says of [userId]'s copy: whether this browser keeps one (any copy at all, also one it cannot read), and how many changes in it were
 * not sent, counted as {@link unsentChangeCount} counts them for a sign-out; and the changes to shared vaults it holds for
 * that account outside the copy ({@link heldSharedChanges}), which go with the forgetting too. Asking creates nothing.
 */
export async function earlierCopyOf(userId: string): Promise<EarlierCopy> {
  // The held copies a server's rule kept apart from the copy go with the forgetting too: they are a copy kept here, and
  // the changes parked with them are counted with the copy's (each once). The copy and the held store are read side by
  // side, not one after the other. The owed conflict copies the copy keeps go with it, counted apart from the changes.
  const [w, apart, owedAtRest, givenUpTaken] = await Promise.all([readWaiting(userId), heldKeptApart(userId), copiesOwedAtRest(userId), givenUpTakenWithHolds(userId)]);
  const held = heldSharedChanges(userId);
  const keptApart = apart === "unreadable" || (apart !== null && apart.held > 0);
  const owed = { ...(owedAtRest > 0 ? { owed: owedAtRest } : {}), ...(givenUpTaken > 0 ? { givenUp: givenUpTaken } : {}) };
  if (w.kind === "none" && !keptApart) return { kept: false, unsent: 0, held };
  if (w.kind === "unreadable" || apart === "unreadable") return { kept: true, unsent: null, held, ...owed };
  const inCopy = w.kind === "none" ? 0 : w.pending.length + w.staged.length + w.parked + w.conflictCopies;
  return { kept: true, unsent: inCopy + (apart?.parked ?? 0), held, ...owed };
}

/** What a forgetting of an earlier account came to. Nothing is sent to the server in any of them. */
export type ForgetEarlierResult =
  /** The address is new to this browser: nothing of the earlier account is left here. [owed]: the owed conflict copies its
   *  copy kept, which went with it (absent where there was none). [givenUp]: the newer versions whose conflict copies were
   *  given up that its copy and held copies kept, which went with them (absent where there was none). */
  | { readonly kind: "forgotten"; readonly owed?: number; readonly givenUp?: number }
  /** No record ties the address to that account any more, and no forgetting of it was begun: nothing was removed. */
  | { readonly kind: "nothing_to_forget" }
  /** The earlier account is the session this browser keeps (open or locked, in any tab), or a tab has it open: nothing was removed. */
  | { readonly kind: "account_open" }
  /** This browser has no Web Locks, so whether a tab has the earlier account open cannot be told: nothing was removed. */
  | { readonly kind: "open_cannot_tell" }
  /** What the second confirmation said of the copy is no longer so: nothing was removed; [copy] is what holds now. */
  | { readonly kind: "not_confirmed"; readonly copy: EarlierCopy }
  /**
   * What the offer was made for no longer holds: the address is now tied to the account the refused flow met, or the
   * earlier account is that account (the same account under another key is never forgotten). Nothing was removed.
   */
  | { readonly kind: "no_longer_holds" };

/**
 * "Forget the earlier account on this device", called only from the person's own click on the
 * second confirmation, with what that confirmation said ([shown]). It removes the record that ties [email] to the earlier
 * account [userId], that account's copy in this browser, and everything this browser keeps under that account's id at
 * this origin but the record of its identity key (its id-keyed pin, kept so that the account never comes back here under
 * another key); it leaves other accounts and everything known of the server (its card, its pin). Nothing is sent.
 *
 * - The earlier account's session is kept here (some tab may have it open), or a tab has the account open (it holds the
 *   account's lock, {@link holdAccountOpen}, also where its session record could not be written): `account_open`, nothing
 *   removed. Its sign-out comes first, and no other tab is left using records or a copy that are gone. Everything below
 *   runs under that lock taken exclusively, so a tab that already had the account open refuses it; a tab that opens the
 *   account while it runs is not held back (see {@link whileNotOpen}). A browser without Web Locks cannot tell whether a
 *   tab has the account open: `open_cannot_tell`, nothing removed.
 * - A forgetting of it begun and not finished (its mark stands) is finished and answered `forgotten`, even where the
 *   address's record is already gone; with no mark and no record, `nothing_to_forget`.
 * - [served] is the account the refused flow met (the offer's): where it is the earlier account itself, or the address is
 *   by now tied to it, `no_longer_holds`, nothing removed. The same account under another key is what the address's
 *   record exists to stop, never a remade account, and an address taken by the served account has nothing earlier left.
 * - The copy is counted again: where it differs from [shown], `not_confirmed` with what holds now.
 * - Otherwise the mark is written first (a mark that cannot be written throws, and nothing is removed), then everything
 *   goes, then the mark is taken away. A store that throws part-way leaves the mark: the next click, or the next start
 *   ({@link settleForgettings}), finishes it.
 */
export async function forgetEarlierAccount(email: string, userId: string, shown: EarlierCopy, served: string): Promise<ForgetEarlierResult> {
  const n = emailNorm(email);
  if (n === null) return { kind: "nothing_to_forget" };
  if (readPersisted()?.userId === userId) return { kind: "account_open" };
  if (served === userId) return { kind: "no_longer_holds" };
  const r = await whileNotOpen(userId, async (): Promise<ForgetEarlierResult> => {
    if (readPersisted()?.userId === userId) return { kind: "account_open" };
    const begun = forgettingMarks().some((m) => m.email === n && m.userId === userId);
    const bound = boundAccountAt(n);
    if (bound !== userId) {
      if (!begun) return bound !== null && bound === served ? { kind: "no_longer_holds" } : { kind: "nothing_to_forget" };
      const left = await copiesOwedAtRest(userId); // counted before the copy goes with the rest
      const leftGivenUp = await givenUpTakenWithHolds(userId); // and the given-up versions, apart
      await dropEarlierAccount(n, userId, left, leftGivenUp);
      return { kind: "forgotten", ...(left > 0 ? { owed: left } : {}), ...(leftGivenUp > 0 ? { givenUp: leftGivenUp } : {}) };
    }
    const now = await earlierCopyOf(userId);
    if (now.kept !== shown.kept || now.unsent !== shown.unsent || now.held !== shown.held || (now.givenUp ?? 0) !== (shown.givenUp ?? 0) || (now.owed ?? 0) !== (shown.owed ?? 0)) return { kind: "not_confirmed", copy: now };
    markForgetting(n, userId);
    await dropEarlierAccount(n, userId, now.owed ?? 0, now.givenUp ?? 0);
    return { kind: "forgotten", ...((now.owed ?? 0) > 0 ? { owed: now.owed } : {}), ...((now.givenUp ?? 0) > 0 ? { givenUp: now.givenUp } : {}) };
  });
  if (r.ran) return r.value;
  return r.why === "open" ? { kind: "account_open" } : { kind: "open_cannot_tell" };
}

/** The card that forgets the account with its session ({@link removeStoppedCopy}): the refresh token of the pair it holds
 *  (null: it holds none), and how that pair is dropped. */
export type HeldForgetting = { readonly refreshToken: string | null; readonly dropPair: () => void };

/**
 * The first screen's way out of a copy stopped after a jump of its server's counter, the
 * person's "Remove the copy" under the refusal of a kit's recovery or a sign-up for the address bound to [userId]: the
 * copy's wipe, in "Forget this server"'s order (Welcome.tsx forgetHeldSession), then its stop. That wipe leaves the held
 * store (the copy's own holding area carried into it first), except under "Forget this server" ([held]), which takes it.
 * The address's binding and the device record stay, and nothing is sent. Under the account's lock, as a
 * forgetting of an earlier account takes it: where a tab of this browser has the account open (or its session record is
 * this account's), `account_open`, and where the browser has no Web Locks, `open_cannot_tell`; nothing is removed then,
 * and the first screen says its own line for each (copy.ts STOPPED_COPY_NOT_REMOVED_OPEN and _CANNOT_TELL), not those of
 * "Forget the earlier account".
 *
 * "Forget this server" on a card that holds the account's session (Welcome.tsx forgetHeldSession) removes the copy here
 * too, with [held]: a session record that is that card's own, which it forgets with the copy (a card holds no account
 * lock, App.tsx holds it only while the vault is open), is not refused. It is the card's own where it names the account
 * with the card's refresh token, or with none where the card holds none (a session the server ended); a record of the
 * account with another pair, written meanwhile by another tab that signed the account in, is refused as above. Every
 * other refusal stays. The card's pair is dropped under the lock, before the wipe, so a refusal leaves the session as it was.
 *
 * Where the first screen's removal cannot first move the copy's own held copies into the held store, the copy is not
 * removed (wipeUnderLock): `held_not_moved`, and the stop stays; the wipe stays owed and the copy closed, and it is made
 * again at the next start. "Forget this server" takes the held store, so it moves nothing and never ends that way.
 */
export function removeStoppedCopy(userId: string): Promise<"removed" | "held_not_moved" | "account_open" | "open_cannot_tell">;
export function removeStoppedCopy(userId: string, held: HeldForgetting): Promise<"removed" | "account_open" | "open_cannot_tell">;
export async function removeStoppedCopy(userId: string, held?: HeldForgetting): Promise<"removed" | "held_not_moved" | "account_open" | "open_cannot_tell"> {
  const refused = (): boolean => {
    const s = loadSession();
    if (s?.userId !== userId) return false;
    return held === undefined || (s.tokens?.refreshToken ?? null) !== held.refreshToken;
  };
  if (refused()) return "account_open";
  const r = await whileNotOpen(userId, async (): Promise<"removed" | "held_not_moved" | "account_open"> => {
    if (refused()) return "account_open";
    held?.dropPair();
    // The stop goes with the copy: the wipe is owed from here as a removal of a stopped copy, so that where this tab
    // closes before the copy is removed, the start that makes the owed wipe ends the stop once the copy is gone.
    markWipeOwed(userId, held === undefined, true);
    // The first screen's removal (no [held]) is not one of the account's own ends: the held store stays, and the copy's own
    // holding area is carried into it first. "Forget this server" ([held]) is: it takes the held store too.
    const end = await wipeVaultCache(userId, { keepHeld: held === undefined }).catch(() => {});
    // The held copies could not be moved out first: the copy is not removed, so neither is its stop.
    if (end === "held_not_moved") return "held_not_moved";
    clearRestoreStop(userId);
    return "removed";
  });
  if (r.ran) return r.value;
  return r.why === "open" ? "account_open" : "open_cannot_tell";
}

/**
 * At each start of the app: every forgetting begun and not finished is finished where its first removal was made (the
 * address no longer names that account) and this browser keeps no session of that account; otherwise its mark is dropped
 * with nothing removed (it never got that far, or that account was signed in to here since). Only a mark the person's
 * click wrote is settled: nothing else starts a forgetting. A mark whose account a tab has open (or where that cannot be
 * told) is left for a later start.
 */
export async function settleForgettings(): Promise<void> {
  for (const m of forgettingMarks()) {
    if (boundAccountAt(m.email) !== m.userId && readPersisted()?.userId !== m.userId) await whileNotOpen(m.userId, () => dropEarlierAccount(m.email, m.userId, 0));
    else unmarkForgetting(m.email, m.userId);
  }
}

/** localStorage for a write that must not fail silently: every failure throws (browserStorage swallows them). */
const throwingLocalStore: KeyValue = {
  get: (k) => localStorage.getItem(k),
  set: (k, v) => localStorage.setItem(k, v),
  remove: (k) => localStorage.removeItem(k),
};

/**
 * Everything of the earlier account [userId] under the address [email], in the order the mark relies on; then the mark
 * goes. [owedSaid]: the owed copies the forgetting's own line says went with the copy (the click's), or 0 where it says
 * none (a start finishes a forgetting begun on an earlier visit, {@link settleForgettings}). [givenUpSaid]: the same of
 * the given-up versions the copy and its held copies kept.
 */
async function dropEarlierAccount(email: string, userId: string, owedSaid: number, givenUpSaid = 0): Promise<void> {
  // First the record that ties the address to the account: from here the address is new to this browser. The record of
  // the account's identity key (its id-keyed pin) is kept, here and in the walk below.
  forgetEarlierRecords(userId, email);
  // This tab's token slot and lock record, where they name that account (another tab's go with that tab). Their removal
  // swallows a failure, so it is read back: one still there throws, and the mark stands.
  const revokeNames = (): boolean => {
    try {
      return (JSON.parse(ssGet(TAB_LOCK_REVOKE_KEY) ?? "null") as { userId?: unknown } | null)?.userId === userId;
    } catch {
      return false; // a record that does not read names no account
    }
  };
  if (readSlot()?.userId === userId) clearTabTokens();
  if (revokeNames()) clearLockRevoke();
  dropUnconfirmedRefresh(userId); // a session of that account that ended unconfirmed: its token's one use is gone with it
  if (readSlot()?.userId === userId || revokeNames()) throw new Error("this tab's record of the account could not be removed");
  // Every key of this origin's storage scoped to the account's id, by what it is keyed with ({@link isAccountScopedKey}),
  // so that a kind added later goes too. Keys of the server (its pin), of the device and of other accounts stay, and so does
  // the record of this account's identity key. The count kept with the copy's owed wipe is first carried out of the
  // account's keys, so that the walk never removes it before the wipe that is made says it ({@link carryOwedToStart}).
  carryOwedToStart(userId);
  const keptPin = selfIdentityPinKey(userId);
  const doomed: string[] = [];
  for (let i = 0; i < localStorage.length; i++) {
    const k = localStorage.key(i);
    if (k !== null && k !== keptPin && isAccountScopedKey(k, userId)) doomed.push(k);
  }
  for (const k of doomed) localStorage.removeItem(k);
  // The device record's row for the account and every address hash that maps to it (the secret stays: it is the browser's),
  // written through a store that throws where the write fails, so that the mark stands and nothing is answered forgotten.
  new DeviceIdentity(throwingLocalStore).forget(userId);
  // The copy: its database, as a sign-out wipes it (owed until made, so a tab closed meanwhile finishes it at the next start).
  // A copy still there afterwards throws: the mark stands, and the next click or start finishes it. The wipe is told what
  // the forgetting's own line says of the owed copies it removes, so it says only the rest. So too of the given-up versions.
  endSaysOwed(userId, owedSaid);
  endSaysGivenUp(userId, givenUpSaid);
  await wipeVaultCache(userId);
  if ((await readWaiting(userId)).kind !== "none") throw new Error("the copy of the account could not be removed");
  // A server's policy wipe's notice for that copy stays (a word owed to the person), under a key that is not the account's
  // id, to be said; a wipe the policy still owed for the copy is not run again for an account this browser forgot.
  detachPolicyWipeNotice(userId);
  // The next account taken under the address is said once ("this browser now remembers the new account"), until dismissed.
  rememberNextAt(email);
  unmarkForgetting(email, userId);
}

/** The browser-wide "no offline copy" marker earlier versions wrote (on a declined offer, and on the Settings switch
 *  turned off), whoever answered. It is no longer written: each account's answer is its own ({@link cacheChoiceKey}).
 *  Where a browser still carries it, it is the answer of every account that has none of its own here: such an account
 *  is not offered the copy, and a yes it gave before the marker does not open its copy. An account whose own copy
 *  holds changes not sent is not shut out by it ({@link keepCopyWithWaitingChanges}). */
const CACHE_OPT_OUT_KEY = "andvari.cacheOptOut";
/** Each account's own answer about the offline copy on this browser, "yes" or "no" (the offer answered, or the Settings
 *  switch). One account's answer never changes another's; it goes with the account's other keys. */
const cacheChoiceKey = (userId: string): string => `andvari.cacheChoice.${userId}`;
/** design 2026-07-15-multi-tenant-endpoints §5.4.1: the per-(device, user) opt-IN marker. The
 *  durable cache now defaults OFF on EVERY origin (the origin heuristic is deleted — walk-up
 *  browsers are the T3 case everywhere) and turns on only via this explicit consent, written by
 *  the settings toggle, the one-time post-unlock nudge (B2-11), or the continuity boot migration
 *  ({@link migrateCacheConsentOnce}). Per-user so one member's consent on a shared browser never
 *  mints an at-rest artifact for another; localStorage is origin-partitioned, so the marker is
 *  (origin, device, user)-scoped by construction. */
const cacheOptInKey = (userId: string): string => `andvari.cacheOptIn.${userId}`;
/** §5.4.1 continuity: the one-time boot-migration flag — the pre-pivot cache (private-origin
 *  default-ON, no marker) has been reconciled into an explicit opt-in on this device. */
const CACHE_CONSENT_MIGRATED_KEY = "andvari.cacheConsentMigrated";
/** §E.4 policy row: the LAST-KNOWN `offlineCacheAllowed === false` pin, written on every successful
 *  ClientPolicy fetch ({@link applyOrgOfflineCachePolicy}) and honored on OFFLINE boot — a device that
 *  saw the org forbid caching keeps refusing to create one until a later fetch says otherwise
 *  (Android persisted-policy parity, spec 02 §8). Presence = disallowed; absence = allowed. The key
 *  (ORG_CACHE_OFF_KEY) lives in vault/policywipe.ts, where an open store reads it too. */
/** §B.5: navigator.storage.persist() has been REQUESTED once on this device (advisory, never
 *  re-nagged — Firefox surfaces a doorhanger). The settings toggle's explicit ON re-requests. */
const PERSIST_REQUEST_KEY = "andvari.persistRequested";

/** Guarded localStorage reads/writes — unreachable storage (non-window context, privacy mode)
 *  degrades to "marker absent" / silent no-op, matching the gate's historical fall-through. */
function lsGet(key: string): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}
function lsSet(key: string, value: string): void {
  try {
    localStorage.setItem(key, value);
  } catch {
    /* storage unreachable — the caller's behavior degrades to the origin default */
  }
}
function lsRemove(key: string): void {
  try {
    localStorage.removeItem(key);
  } catch {
    /* storage unreachable */
  }
}

/**
 * design 2026-07-13-web-offline-cache §F.1 / 2026-07-15-multi-tenant-endpoints §5.4.1 — the
 * durable-offline-cache GATING PREDICATE (the "dark-ship gate"). The two openVaultCache call sites
 * that stand up a durable cache — the returning-session unlock (unlock.ts) and the SignIn seed
 * (Welcome.tsx) — consult this and fall back to a cache-less NullCache when it is false.
 *
 * The origin heuristic is GONE (origin.ts deleted): origin is just an address, and every origin
 * gets the same formula —
 *
 *     idbUsable && !orgCacheOff && deviceOptIn(userId) && ownChoice(userId) != no && (ownChoice(userId) == yes || !oldBrowserWideNo)
 *
 *   1. IndexedDB is usable at all (Firefox private windows etc. refuse — idbSupported), AND
 *   2. the ORG allows it: the last-known `offlineCacheAllowed === false` pin is absent (§E.4 policy
 *      row — written on every successful policy fetch, honored on offline boot; false ⇒ NEVER cache,
 *      beating every device-level choice), AND
 *   3. THIS user has not said no here, and its yes is its own answer or no earlier version left the
 *      browser-wide "andvari.cacheOptOut" marker (one account's answer never changes another's), AND
 *   4. THIS user explicitly opted in on this device (settings toggle / one-time nudge / continuity
 *      migration). Default OFF everywhere: a walk-up browser is the T3 case on any origin, and
 *      `offlineCacheAllowed=true` from a (possibly hostile) server is necessary but NEVER sufficient
 *      (§2.3 trust table — a server may make the client safer, never laxer). Browser IndexedDB is
 *      origin-partitioned, so (origin, user) isolation holds by construction.
 */
export function webCacheEnabled(userId: string): boolean {
  if (!idbSupported()) return false;
  if (lsGet(ORG_CACHE_OFF_KEY) !== null) return false; // org policy: false ⇒ never cache (§E.4)
  return copyChosenHere(userId);
}

/**
 * The gate of {@link webCacheEnabled} without the server's rule: IndexedDB is usable, this user has not said no here, and
 * this user opted in here. A copy stopped after a jump of the server's counter that exists here is still found where that
 * rule or this choice closes the gate (ui/opensession.ts copyHere): the stop comes first, and the rule waits for the
 * person's sign-out.
 */
export function copyChosenHere(userId: string): boolean {
  if (!idbSupported()) return false;
  if (lsGet(cacheOptInKey(userId)) === null) return false; // explicit per-(device, user) opt-in only (§5.4.1)
  const choice = lsGet(cacheChoiceKey(userId));
  if (choice === "no") return false; // the account's own no
  if (choice === "yes") return true; // the account's own yes, whatever an earlier version's browser-wide no says
  return lsGet(CACHE_OPT_OUT_KEY) === null; // an earlier version's browser-wide no holds for a yes given before it
}

/** §E.4: the org policy currently pins the cache OFF on this device (last-known bit — see
 *  {@link applyOrgOfflineCachePolicy}). The settings card reads this to explain WHY the
 *  toggle is unavailable rather than showing a mysteriously-off switch. */
export function orgOfflineCacheDisallowed(): boolean {
  return lsGet(ORG_CACHE_OFF_KEY) !== null;
}

/**
 * §B.5: request durable (eviction-protected) storage for this origin — advisory, result surfaced in
 * the settings row via navigator.storage.persisted(). LOAD-BEARING beyond display: S4's offline-write
 * queue path (`store.offlineQueueAllowed`) is offered only while persisted() is TRUE, so until
 * persist() is REQUESTED at least once, offline writes stay push-or-throw everywhere. Records the
 * request under {@link PERSIST_REQUEST_KEY} so the once-per-device auto path never re-nags (Firefox
 * shows a user-visible doorhanger); an explicit settings-toggle ON calls this directly (a deliberate
 * user gesture may re-prompt). Never rejects; absent API ⇒ false and NO marker (a browser that gains
 * the API later still gets the one auto-request).
 */
export async function requestCachePersistence(): Promise<boolean> {
  try {
    const s = typeof navigator !== "undefined" ? navigator.storage : undefined;
    if (typeof s?.persist !== "function") return false;
    lsSet(PERSIST_REQUEST_KEY, String(Date.now()));
    return (await s.persist()) === true;
  } catch {
    return false;
  }
}

/**
 * §B.5: the ONCE-per-device persist() request, fired at cache-enable — the first time a DURABLE cache
 * is stood up (returning-session unlock, SignIn seed, settings toggle ON). Idempotent across the
 * multiple call sites via the request marker; fire-and-forget (the grant result is read live by the
 * settings row, never awaited on the unlock path).
 */
export function ensureCachePersistenceRequested(): void {
  if (lsGet(PERSIST_REQUEST_KEY) !== null) return; // already asked on this device — never re-nag
  void requestCachePersistence();
}

/**
 * §E.3.2 this account's "Keep an offline copy on this device" answer — the accept path of the one-time nudge (B2-11)
 * and the Settings switch's ON. Only [userId]'s own answer changes; every other account's stays as it was.
 *  - OFF: write this account's no FIRST (its gate closes synchronously, so a concurrent unlock can't re-create
 *    mid-wipe), drop its opt-in, then WIPE this account's cache DB — envelopes + queue + holding + cached accountKeys
 *    (§E.4 "opt-out toggled off" row; the queue is destroyed with it). The Settings switch does not call this: it
 *    sends what waits first and counts it ({@link turnOwnOfflineCopyOff}).
 *  - ON: write this account's yes and pin its explicit opt-in UNCONDITIONALLY — every origin is opt-in now (design
 *    2026-07-15 §5.4.1; the old `!isPrivateOrigin` guard is gone with origin.ts); then request eviction protection
 *    (§B.5 — an explicit gesture, so this bypasses the once-marker dedup). The cache itself is (re-)created by the next
 *    unlock / sign-in seed — this session's store keeps its current cache shape.
 */
export async function setOfflineCopyEnabled(userId: string, enabled: boolean): Promise<void> {
  // A14 F5: the session's pair follows the gate — read it under the OLD placement, re-place it after.
  const before = loadSession();
  if (!enabled) {
    writeOwnNo(userId);
    rehomeSessionTokens(before, userId); // off disk, into this tab, before the wipe's await
    // The account's own turn-off: the held store stays (wipeUnderLock). It says no owed copy itself, so the wipe says them.
    endSaysOwed(userId, 0);
    endSaysGivenUp(userId, 0);
    await wipeVaultCache(userId, { keepHeld: true });
    return;
  }
  lsSet(cacheChoiceKey(userId), "yes");
  lsSet(cacheOptInKey(userId), String(Date.now()));
  clearTurnOffWaits(userId);
  rehomeSessionTokens(before, userId);
  await requestCachePersistence();
}

/** [userId]'s own no: its opt-in dropped, its answer written, and no turn-off waits any more. */
function writeOwnNo(userId: string): void {
  lsSet(cacheChoiceKey(userId), "no");
  lsRemove(cacheOptInKey(userId));
  clearTurnOffWaits(userId);
}

/**
 * A turn-off of the account's own copy that waits for its changes to be sent: asked while the server could not be
 * reached, so nothing was removed and the copy stays on. The next opening of the vault here sends what waits once and
 * removes the copy only when every change was sent ({@link finishWaitingTurnOff}).
 */
const turnOffWaitsKey = (userId: string): string => TURN_OFF_WAITS_PREFIX + userId;

/** Whether a turn-off of [userId]'s own copy waits for its changes to be sent. */
export function turnOffWaits(userId: string): boolean {
  return lsGet(turnOffWaitsKey(userId)) !== null;
}

/** The turn-off of [userId]'s copy no longer waits: the person kept the copy, or it is gone. */
export function clearTurnOffWaits(userId: string): void {
  lsRemove(turnOffWaitsKey(userId));
}

/** What a tab holds of the account whose own copy it turns off (vault/policywipe.ts senderForCopy reads the first three). */
export interface OwnCopyTab {
  readonly client: Parameters<typeof senderForCopy>[0];
  readonly wire: Parameters<typeof senderForCopy>[1];
  /** The question asked of each change before it is sent ({@link policyWipeQuestion}). */
  readonly mayWrite: MayWrite;
  /** The account open in the tab, which seals a change over a flagged row above the item's archived versions; without
   *  it such a change is not sent. */
  readonly account?: Parameters<typeof senderForCopy>[4];
  /**
   * The open page's count of the owed conflict copies the removal meets (vault/store.ts owedCopiesAtRemoval), read under
   * the copy's lock just before the copy goes: those the copy keeps, and of them how many go with it and how many the page
   * holds and keeps in its memory. Without it, owed copies are not counted, and the turn-off is as before.
   */
  readonly owed?: () => Promise<OwedCopiesAtRemoval>;
  /** The server's name, as the lines after the removal say it. */
  readonly server?: string;
  /**
   * Whether the end of a removal that asks nothing first (the opening that finishes a turn-off that waited) draws the line
   * of the owed copies that went with the copy after it: asked once, as the removal is made (the vault still open in this
   * tab then). That removal always notes their count, as at a start ({@link noteOwedRemovedAtStart}). Where this answers
   * true, the note is held from this tab's screens and handed to the end ([OwnCopyOffResult.owedNote]), which clears it
   * once its line is drawn ({@link owedNoteDrawnByEnd}), or lets it go to the screen drawn ({@link owedNoteNotDrawnByEnd}).
   * Otherwise the next screen drawn says it. A tab that ends before either says it at the next start.
   */
  readonly drawsOwedAfter?: () => boolean;
}

/**
 * {@link OwnCopyTab.owed}'s count: the copy's owed copies, one for each version owed a copy ([atRest]), then those that
 * go and those the page keeps; the given-up versions the copy keeps, one for each too ([givenUpAtRest]: absent, none),
 * counted apart the same way.
 */
export type OwedCopiesAtRemoval = OwedAtRemoval & { readonly atRest: readonly string[]; readonly givenUpAtRest?: readonly string[] };

/** How a turn-off of the account's own copy ended. */
export interface OwnCopyOffResult {
  /** Whether the copy is gone now. */
  readonly gone: boolean;
  /** The changes the server's own answer says it took during this turn-off. */
  readonly sent: number;
  /** The changes in the copy the server is not known to hold now (refused, never sent, or no answer in time) that go
   *  with the copy: a change parked with a held copy is kept, and is not counted. Null: this browser cannot read the
   *  copy to tell. */
  readonly notSent: number | null;
  /** Nothing reached the server: no answer came to the first request, or it was held back before it left. */
  readonly unreachable: boolean;
  /** Whether the turn-off was tried at all: false where the tab holds no session of the account, or the run failed
   *  before it could count. Nothing was sent, read or removed then, and [notSent] says nothing. */
  readonly tried: boolean;
  /** Set where the copy was not removed because its held copies could not be moved out of it first: the copy stays,
   *  sealed (no store writes into it), and its removal is made at the next start in this browser. */
  readonly heldNotMoved?: true;
  /** The owed conflict copies the removal met ({@link OwnCopyTab.owed}), where the tab counts them; counted apart from
   *  the changes. */
  readonly owed?: OwedCopiesAtRemoval;
  /** Set where the copy is gone and this end says the owed copies at rest itself ([owed]'s [atRest]): in its question
   *  before the removal (the removal is told so), or in the line it draws after it ([owedNote]). Where it is not set,
   *  the removal says them on the next screen drawn, and this end draws none of them. */
  readonly owedSaidByEnd?: true;
  /** The id of the note the removal made of the owed copies it removed, held from this tab's screens for this end's line
   *  after it ({@link OwnCopyTab.drawsOwedAfter}): cleared once that line is drawn, or let go to the next screen drawn. */
  readonly owedNote?: number;
  /** Set where the copy is gone and this end said the given-up versions at rest itself ([owed]'s [givenUpAtRest]), in
   *  its question: the line after the removal says those that went with it. Where it is not set, the removal noted them
   *  for the next screen drawn, and this end draws none of them. */
  readonly givenUpSaidByEnd?: true;
}

/**
 * Settings' OFF for [userId]'s own copy, asked from [tab]. The changes that wait in the copy are sent once, as a server's
 * policy wipe sends them (vault/policywipe.ts sendWaitingOnce, through the tab's own session at every request), and the
 * changes the server took leave the queue; then what is still not sent and would go with the copy is counted (a change
 * parked with a held copy is kept, {@link notSentIn}). The copy is removed, with this
 * account's no, only when nothing is left unsent, or when [confirmed] carries the count the person was shown and it is
 * still the count now. Otherwise nothing is removed and the account's choice stays as it was; where nothing reached the
 * server, the turn-off waits for the next opening here ({@link turnOffWaits}). From a tab that does not
 * hold [userId]'s own session nothing is sent, read or removed. Runs under the copy's lock, the lock every wipe of a
 * copy takes. Never rejects.
 * Where the tab counts the owed conflict copies the removal meets ({@link OwnCopyTab.owed}), they are counted apart from
 * the changes, under the same lock, and asked about as the changes are: the copy goes with none counted, or at the count
 * [confirmed] carries ([owedAsks] false: they are counted and said, but hold nothing back, as at the opening that
 * finishes a turn-off that waited, {@link finishWaitingTurnOff}).
 */
export async function turnOwnOfflineCopyOff(
  userId: string,
  tab: OwnCopyTab,
  confirmed?: { readonly notSent: number | null; readonly owed?: OwedAtRemoval | null },
  opts: { readonly owedAsks?: boolean } = {},
): Promise<OwnCopyOffResult> {
  const untouched: OwnCopyOffResult = { gone: false, sent: 0, notSent: null, unreachable: false, tried: false };
  const holds = (): boolean => tab.client.getTokens() !== null && tab.client.boundUserId === userId;
  if (!holds()) return untouched;
  const before = loadSession();
  // Set by the run when it removes the copy: this origin's Cache Storage being emptied, waited for below.
  const caches: BrowserCachesEmptied = { emptied: null };
  try {
    return await exclusiveForCopy(userId, async () => {
      // The copy is this run's from its first count to its deletion: no store of the account, in this tab or another,
      // queues a change into it meanwhile (vault/store.ts waits for the run to end), so nothing is said saved in a copy
      // that then goes with it.
      markOwnTurnOff(userId);
      try {
        return await ownTurnOffRun(userId, tab, before, holds, caches, confirmed, opts.owedAsks !== false);
      } finally {
        // A copy left sealed (the held copies could not be moved out first) keeps the mark until its owed removal is made.
        if (!copySealed(userId)) clearOwnTurnOff(userId);
      }
    });
  } catch {
    return untouched;
  } finally {
    // Once the copy's lock is let go, the turn-off waits for Cache Storage at most CACHE_STORAGE_WAIT_MS, as the ends
    // of a session do: a Cache Storage that does not answer by then is left to finish on its own.
    if (caches.emptied !== null) await settledWithin(caches.emptied, CACHE_STORAGE_WAIT_MS);
  }
}

/** This origin's Cache Storage being emptied by a turn-off of the account's own copy; null while nothing was started. */
interface BrowserCachesEmptied {
  emptied: Promise<void> | null;
}

/** {@link turnOwnOfflineCopyOff}'s run, under the copy's lock and its own turn-off mark. */
async function ownTurnOffRun(
  userId: string,
  tab: OwnCopyTab,
  before: Session | null,
  holds: () => boolean,
  caches: BrowserCachesEmptied,
  confirmed: { readonly notSent: number | null; readonly owed?: OwedAtRemoval | null } | undefined,
  owedAsks: boolean,
): Promise<OwnCopyOffResult> {
  // Read with the rows the copy keeps flagged: a put over one leaves only sealed above the item's archived versions.
  const first = await readWaitingFlagged(userId);
  let sent: SentOnce | null = null;
  if (first.kind === "read" && first.pending.length > 0) {
    sent = await sendWaitingOnce(first.pending, senderForCopy(tab.client, tab.wire, userId, tab.mayWrite, tab.account), tab.mayWrite, first.flagged ?? null);
    if (sent.taken.size > 0 && first.kind === "read") await dropTaken(userId, sent.taken);
  }
  const now = first.kind === "none" ? first : await readWaiting(userId);
  // An account's end owed for the copy takes the held store with it (wipeUnderLock): then every change not sent goes.
  const notSent = owedWipeTakesHeld(userId) ? await notSentTakingHeld(now, sent, userId) : notSentIn(now, sent, now.kind === "read" ? await parkedWithHeld(userId) : new Set());
  const taken = sent?.taken.size ?? 0;
  const unreachable = sent !== null && taken === 0 && (sent.end === "never_left" || ((sent.end === "failed" || sent.end === "limit") && sent.unsure.size > 0));
  // The owed conflict copies, counted apart from the changes just before the copy goes (a count that cannot be read is
  // not said, and holds nothing back).
  const owed = tab.owed === undefined ? undefined : await tab.owed().catch(() => undefined);
  const owedAsked = owedAsks && owedAtRemovalCounted(owed);
  const sameOwed = !owedAsks || owed === undefined || (confirmed !== undefined && sameOwedCount(confirmed.owed, owed));
  const agreed = (notSent === 0 && !owedAsked) || (confirmed !== undefined && confirmed.notSent === notSent && sameOwed);
  const counted = owed === undefined ? {} : { owed };
  // Offline: nothing is removed, and the turn-off waits for the next opening here that sends ({@link finishWaitingTurnOff}).
  // Only changes not sent make it wait: the owed copies are asked about at once.
  if (!agreed && notSent !== 0 && unreachable && holds()) lsSet(turnOffWaitsKey(userId), String(Date.now()));
  if (!agreed || !holds()) return { gone: false, sent: taken, notSent, unreachable, tried: true, ...counted };
  writeOwnNo(userId);
  rehomeSessionTokens(before, userId);
  // This origin's Cache Storage goes with the copy, as at the ends of a session; the copy's removal never waits for it.
  caches.emptied = emptyBrowserCaches();
  // never the held store: only the account's own ends take it. The removal is told only what this end has said itself of
  // the owed copies counted at rest: all of them where it asked about them. Where it asks nothing first, always none, as
  // at a start: the removal notes their count at the one point where the wipe is made, so a tab closed or locked before
  // the end's line is drawn still says it on the next screen drawn. Where the end draws that line after the removal
  // ({@link OwnCopyTab.drawsOwedAfter}), the note is held from this tab's screens for it, and the end clears it once the
  // line is drawn where that line counts at least the note's count, or lets it go: said once in this tab where the
  // counts agree, never lost where they do not. Held or not, the note never counts fewer than this end counted
  // ([heldNote].atLeast), so a removal whose own read fails still says the page's count.
  const saysOwedItself = owed !== undefined && owedAsks;
  const heldNote: HeldOwedNote | undefined = !owedAsks && owed !== undefined ? { atLeast: owed.atRest.length, held: tab.drawsOwedAfter?.() === true } : undefined;
  // The given-up versions the copy keeps: this end says them itself where it asked about them (in its question, then in
  // the line after the removal); otherwise the removal notes them for the next screen drawn, in a note of their own.
  endSaysGivenUp(userId, saysOwedItself ? (owed.givenUpAtRest?.length ?? 0) : 0);
  const end = await wipeUnderLock(userId, true, saysOwedItself ? owed.atRest.length : 0, heldNote);
  // The held copies could not be moved out first: the copy stays, sealed, and its removal is made at the next start.
  if (end === "held_not_moved") return { gone: false, sent: taken, notSent, unreachable, tried: true, heldNotMoved: true, ...counted };
  const said = end === "gone" && (saysOwedItself || heldNote?.held === true) ? { owedSaidByEnd: true as const } : {};
  const note = end === "gone" && heldNote?.id !== undefined ? { owedNote: heldNote.id } : {};
  const givenUpSaid = end === "gone" && saysOwedItself ? { givenUpSaidByEnd: true as const } : {};
  return { gone: end === "gone", sent: taken, notSent, unreachable, tried: true, ...counted, ...said, ...note, ...givenUpSaid };
}

/** The changes the server took leave [userId]'s copy's queue, so they are neither counted nor sent again. */
async function dropTaken(userId: string, taken: ReadonlySet<string>): Promise<void> {
  const cache = await openVaultCache(userId);
  try {
    for (const id of taken) await cache.dequeue(id);
  } finally {
    cache.close();
  }
}

/**
 * What the copy's removal loses of what is not known to be at the server in the copy as [w] read it: its queued changes
 * (refused for their vault or not), the changes [sent] took left out, and those parked with a held copy ([kept]) left
 * out too. A change parked in the copy's own holding area is carried into the held store before the copy goes
 * (wipeUnderLock), and one parked in the held store stays there: neither is lost, so neither is counted.
 */
function notSentIn(w: WaitingRead, sent: SentOnce | null, kept: ReadonlySet<string>): number | null {
  if (w.kind === "none") return 0;
  if (w.kind === "unreadable") return null;
  const pending = w.pending.filter((m) => !(sent?.taken.has(m.mutationId) ?? false));
  return [...pending, ...w.staged].filter((m) => !kept.has(m.mutationId)).length + w.conflictCopies;
}

/**
 * {@link notSentIn} where the copy's removal takes the held store too (an account's end owed for the copy, wipeUnderLock):
 * every change not known to be at the server goes, so every one is counted, each once, as {@link unsentChangeCount}
 * counts them: the copy's queued changes ([sent]'s taken ones left out) and those parked in it, and the changes parked in
 * the held store. Null where the copy or the held store cannot be read.
 */
async function notSentTakingHeld(w: WaitingRead, sent: SentOnce | null, userId: string): Promise<number | null> {
  if (w.kind === "unreadable") return null;
  const held = await heldKeptApart(userId);
  if (held === "unreadable") return null;
  const inCopy = w.kind === "none" ? 0 : w.pending.filter((m) => !(sent?.taken.has(m.mutationId) ?? false)).length + w.staged.length + w.parked + w.conflictCopies;
  return inCopy + (held?.parked ?? 0);
}

/** The ids of the changes parked with [userId]'s held copies at rest, in the copy's holding area or the held store. */
async function parkedWithHeld(userId: string): Promise<Set<string>> {
  return new Set((await heldCopiesAtRest(userId)).flatMap((h) => h.parked.map((m) => m.mutationId)));
}

/**
 * The next opening of [userId]'s vault after a turn-off that waited ({@link turnOffWaits}): what waits is sent once
 * and the copy is removed only when every change was sent. Where some are still not sent, nothing is removed, the
 * turn-off still waits, and the result says how many, for the count to be asked again. Null where no turn-off waits. The
 * owed conflict copies do not hold it back: they are counted, and said after the removal or with the count asked again.
 * The removal notes those it removed, to be said on the next screen drawn; where the end draws their line after it
 * ({@link OwnCopyTab.drawsOwedAfter}), it clears that note once the line is drawn, or lets it go.
 */
export async function finishWaitingTurnOff(userId: string, tab: OwnCopyTab): Promise<OwnCopyOffResult | null> {
  if (!turnOffWaits(userId)) return null;
  return turnOwnOfflineCopyOff(userId, tab, undefined, { owedAsks: false });
}

/**
 * At a start of the app with [userId]'s session record, and at every opening of [userId]'s vault here (ui/opensession.ts
 * copyHere, so an account that signs in later in the page load is not left out), on a browser that carries an earlier
 * version's browser-wide no:
 * where this account's own copy holds changes not sent, and the account gave no answer of its own since, its copy is
 * not shut out: its yes is written, so its copy opens and what waits is sent. Every other account keeps the older no.
 */
export async function keepCopyWithWaitingChanges(userId: string | null): Promise<void> {
  if (!userId || lsGet(CACHE_OPT_OUT_KEY) === null) return;
  if (lsGet(cacheChoiceKey(userId)) !== null) return;
  // A copy whose wipe is owed was turned off or signed out of here: it is never given back, whatever still waits in it.
  if (wipeIsOwed(userId)) return;
  const count = await unsentChangeCount(userId);
  if (count === null || count === 0) return;
  lsSet(cacheChoiceKey(userId), "yes");
  lsSet(cacheOptInKey(userId), String(Date.now()));
}

/**
 * design 2026-07-15-multi-tenant-endpoints §5.4.1 CONTINUITY — the one-time boot migration. The
 * pre-pivot gate defaulted the cache ON on private origins with NO marker written; the new gate
 * requires an explicit per-user opt-in, so without this every existing private-origin member would
 * silently lose offline access at the flip. Rule (design wording): an existing cache DB with no
 * opt-out marker writes the opt-in marker — the member's standing cache IS the evidence of the old
 * default's consent, so it is adopted, not destroyed.
 *
 * Runs at App boot, BEFORE the first policy fetch / unlock (both consult the gate). One-shot
 * **per user** (`CACHE_CONSENT_MIGRATED_KEY.<userId>`) — NOT per device (review 2026-07-16): a
 * device-wide flag let the first account on a shared browser burn the one shot, so a second
 * pre-pivot account silently lost its standing cache. The flag is only written once a signed-in
 * user is actually evaluated — a signed-out boot has no cache to reconcile (sign-out wipes it,
 * §E.4) and must not burn the shot for the user who signs in later. The DB probe is
 * {@link offlineCopyStamp}: non-creating end-to-end, and an empty husk (no keys, no stamp) reads
 * as "no cache" — a contentless DB grandfathers nothing.
 */
export async function migrateCacheConsentOnce(userId: string | null): Promise<void> {
  if (!userId) return; // nothing to evaluate — leave the one shot for a signed-in boot
  const migratedKey = `${CACHE_CONSENT_MIGRATED_KEY}.${userId}`; // PER-USER — matches the per-user opt-in/nudge markers
  if (lsGet(migratedKey) !== null) return;
  lsSet(migratedKey, String(Date.now()));
  lsRemove("andvari.cacheOptIn"); // the legacy device-wide opt-in key (pre-pivot, writer unreachable)
  if (lsGet(CACHE_OPT_OUT_KEY) !== null) return; // an explicit opt-out always wins (§5.4.1)
  if ((await offlineCopyStamp(userId)) === null) return; // no standing cache — the new default (OFF) stands
  lsSet(cacheOptInKey(userId), String(Date.now()));
}

/**
 * design 2026-07-15-multi-tenant-endpoints §5.4.1 / B2-11 — the ORIGIN-MOVE NUDGE predicate: the
 * one-time "keep an encrypted offline copy on this device?" prompt fires on first unlock at ANY
 * (origin, device) where policy allows and no per-device marker exists. localStorage (and the cache
 * DB) are origin-partitioned, so a member following the household to a new origin lands with a
 * fresh marker namespace — the nudge fires once there and one tap ({@link setOfflineCopyEnabled}
 * ON) re-gains offline access instead of it silently vanishing. True iff the gate is OFF purely
 * for LACK OF AN ANSWER: IndexedDB usable, org policy allows (no §E.4 pin), no answer of THIS
 * user's own here (a prior "no" — from the toggle or a declined nudge — is never re-asked), no
 * earlier version's browser-wide no, and no opt-in for THIS user yet. Answering writes this
 * user's answer either way, so it can never fire twice for the same (origin, device, user), and
 * never answers for another user.
 */
export function shouldOfferCacheNudge(userId: string): boolean {
  if (!idbSupported()) return false;
  if (lsGet(ORG_CACHE_OFF_KEY) !== null) return false; // policy forbids — never advertise it
  if (lsGet(cacheChoiceKey(userId)) !== null) return false; // this account already answered here
  if (lsGet(CACHE_OPT_OUT_KEY) !== null) return false; // an earlier version's browser-wide no, for an account with no answer
  return lsGet(cacheOptInKey(userId)) === null; // unanswered ⇒ ask once
}

/** B2-11 decline path: "not on this device" is [userId]'s own no — the same answer the Settings switch's OFF writes —
 *  so the nudge never re-fires for this account here and its gate stays closed; no other account's answer changes. No
 *  wipe: the nudge only fires where the gate was already off, so no cache DB exists to remove (and the settings card
 *  remains the way back — toggle ON writes the account's yes). */
export function declineCacheNudge(userId: string): void {
  writeOwnNo(userId);
}

/**
 * §E.4 policy row (spec 02 §8 "re-evaluated on every successful policy fetch"): apply the org's
 * `offlineCacheAllowed` bit. false ⇒ pin the last-known bit (synchronously — webCacheEnabled consults
 * it from this instant, and an OFFLINE boot keeps honoring it) and FORCE-WIPE the signed-in account's
 * cache DB — deleteDatabase destroys the queue too (server-initiated, spec 03 §4-style silent drop;
 * unlike a user sign-out this cannot be blocked). true ⇒ clear the pin; nothing is created here —
 * creation stays with the gated unlock/sign-in paths. Called from App.loadPolicy on every successful
 * ClientPolicy fetch.
 *
 * Before the wipe, the changes that wait in the copy are sent ONCE ([sent.send], null when no live
 * session of the account is held: then nothing is sent and the wipe follows at once), and how many could not be sent is
 * kept apart from the copy with [sent.server]'s name, to be said once the copy is gone (vault/policywipe.ts
 * removeCopyForPolicy: one run per copy across tabs, the session checked at every request, one limit for the whole
 * attempt, the number read at the wipe). The pin above is set first: from that moment an open store queues nothing new
 * into the copy. Only a copy that exists is tried and counted: with none, nothing waits and nothing is said. Resolves to
 * what is to be said now that the copy is gone, or null (no copy; another run wiped it; or the wipe is not made yet, and
 * is said when it is). Without [sent] (no server to name) the copy is wiped and nothing is said. [sent.mayWrite] is
 * asked for every change at the moment its request is handed to the transport ({@link policyWipeQuestion}); a change it
 * holds back is counted as not sent. [jump] is the number of the server's last jump that the same answer carried (null
 * where it carried none): a copy that has not met that jump takes its stop instead and stays (vault/policywipe.ts).
 */
export async function applyOrgOfflineCachePolicy(
  allowed: boolean,
  userId: string | null,
  sent: { send: SendOnce | null; server: string; mayWrite: MayWrite } | null = null,
  limits: PolicyWipeLimits = {},
  jump: number | null = null,
): Promise<PolicyWipeNotice | null> {
  const before = loadSession(); // A14 F5: the pair follows the gate, like the device toggle
  if (allowed) {
    lsRemove(ORG_CACHE_OFF_KEY);
    rehomeSessionTokens(before, userId);
    // A policy that was lifted ends every wipe it asked for that was not made, with its notice: the copy is used again.
    dropHeldPolicyWipes();
    releaseCopiesAfterLift();
    return null;
  }
  lsSet(ORG_CACHE_OFF_KEY, String(Date.now()));
  rehomeSessionTokens(before, userId);
  if (!userId) return null;
  // From this moment only THIS account's copy is closed for new changes (a tab of another account goes on as before).
  markCopyBeingRemoved(userId);
  if (sent === null) {
    // A copy stopped after a jump of the server's counter is left as it is, as on the road below (no copy goes without its person): this browser's own stop, else the copy's own mark.
    if (restoreStopped(userId) || (await offlineCopyStopped(userId))) {
      clearCopyBeingRemoved(userId);
      return null;
    }
    // A removal by the server's rule is not one of the account's own ends: the held store stays. With no notice of its
    // own here, it says no owed copy itself, so the wipe says them, and the given-up versions with them.
    endSaysOwed(userId, 0);
    endSaysGivenUp(userId, 0);
    await wipeVaultCache(userId, { keepHeld: true });
    clearCopyBeingRemoved(userId);
    return null;
  }
  return (await removeCopyForPolicy(userId, sent.server, sent.send, sent.mayWrite, limits, jump)).notice;
}

/**
 * The question the one attempt before a policy's wipe asks of each change of [userId]'s copy. Where this tab has that account open ([open]) and a pull of this session has run the removal's rule, its
 * store's `mayWrite`, asked at each change: the verified log says there whether the vault's key still works. Before that
 * first pull (an unlock: the policy is read beside it), what the store knows of a log is what was verified at rest, which
 * a removal made while this browser was away has not reached: only the open account's personal vault may be written.
 * Where no account is open (a start, a locked tab, or another account open here), no verified state of any log is in
 * memory, so only the personal vault may be written: the one this browser's own session record of that account names.
 * That record is written only where an unlock opened the account (ui/opensession.ts, from `Account.personalVaultId`: the
 * vault of the genesis this account signed, and only when its own wrap opened), never from a label a server serves. No
 * record of that account, or one that names no personal vault: nothing may be written.
 */
export function policyWipeQuestion(open: OpenAccountQuestion | null, userId: string): MayWrite {
  if (open !== null && open.userId === userId) {
    return (vaultId) => (open.pulled() ? open.mayWrite(vaultId) : open.personalVaultId !== "" && vaultId === open.personalVaultId);
  }
  const record = loadSession();
  const personal = record !== null && record.userId === userId ? record.personalVaultId : "";
  return (vaultId) => personal !== "" && vaultId === personal;
}

/** What {@link policyWipeQuestion} asks of an account open in this tab (its store and its own personal vault). */
export interface OpenAccountQuestion {
  readonly userId: string;
  readonly personalVaultId: string;
  /** Whether a pull of this session has run the removal's rule (`VaultStore.pulledInThisSession`). */
  pulled(): boolean;
  mayWrite(vaultId: string): boolean;
}

/**
 * §E.3.4 Unlock transparency line: does THIS device hold a durable offline copy for `userId`, and
 * as of when? Returns null when there is no cache DB — the probe MUST NOT create one (an IDB open
 * creates on demand, which would mint an at-rest artifact just by rendering the Unlock card on the
 * public origin). NON-CREATING END-TO-END (S5 review F1): the DB is opened via {@link openIfExists}
 * — no version, a missing DB's just-started creation aborted + rolled back — and the stamp is read
 * through THAT handle. The previous exists-check-then-`openVaultCache` shape left a gap where a
 * concurrent wipe (org-policy flip / sign-out in another tab) could delete the DB between the two,
 * so the creating re-open minted an empty owner-stamped husk on a device where caching had just
 * been forbidden. An existing-but-empty DB (no cached accountKeys AND no sync stamp — e.g. the
 * husk a pre-wipe count left behind) also reads as null: there is nothing there to be transparent
 * about. Never rejects — the line is an affordance; unlock must render regardless.
 */
export async function offlineCopyStamp(userId: string): Promise<{ lastSyncAt: number | null } | null> {
  const db = await openIfExists(vaultDbName(userId));
  if (!db) return null;
  try {
    // Raw kv reads over the probe's own handle. "kv" + the key names + the { key, value } row
    // shape are the frozen idbcache §B.2 schema (design §A rows 1+6 name kv:lastSyncAt /
    // kv:accountKeys) — the VaultCache surface is deliberately NOT used here, because reaching
    // it requires the creating openVaultCache.
    const kv = db.transaction("kv", "readonly").objectStore("kv");
    const read = (key: string): Promise<unknown> =>
      new Promise((resolve, reject) => {
        const r = kv.get(key);
        r.onsuccess = () => resolve(r.result && typeof r.result === "object" ? (r.result as { value?: unknown }).value : undefined);
        r.onerror = () => reject(r.error ?? new Error("IndexedDB read failed"));
      });
    const [syncRaw, keysRaw] = await Promise.all([read("lastSyncAt"), read("accountKeys")]);
    const lastSyncAt = typeof syncRaw === "number" ? syncRaw : null;
    return (typeof keysRaw === "object" && keysRaw !== null) || lastSyncAt !== null ? { lastSyncAt } : null;
  } catch {
    return null; // kv store missing (coherence-broken DB) or a wipe raced the read — nothing to disclose
  } finally {
    try {
      db.close();
    } catch {
      /* already closed */
    }
  }
}

/**
 * Whether this device's copy of `userId` carries the stop after a jump of the server's counter (vault/restorestop.ts;
 * the copy's own mark, the frozen idbcache §B.2 row kv:restoreStop), read as {@link offlineCopyStamp} reads its stamp:
 * through a non-creating open, never minting a database. False where there is no copy, no mark, or the read fails.
 */
export async function offlineCopyStopped(userId: string): Promise<boolean> {
  const db = await openIfExists(vaultDbName(userId));
  if (!db) return false;
  try {
    const kv = db.transaction("kv", "readonly").objectStore("kv");
    const row = await new Promise<unknown>((resolve, reject) => {
      const r = kv.get("restoreStop");
      r.onsuccess = () => resolve(r.result);
      r.onerror = () => reject(r.error ?? new Error("IndexedDB read failed"));
    });
    return typeof row === "object" && row !== null && typeof (row as { value?: unknown }).value === "object" && (row as { value?: unknown }).value !== null;
  } catch {
    return false;
  } finally {
    try {
      db.close();
    } catch {
      /* already closed */
    }
  }
}

/**
 * Whether a database of `userId`'s copy exists on this device, asked through a non-creating open (as
 * {@link offlineCopyStopped} asks): never minting a database. False where there is none or the open fails.
 */
export async function offlineCopyExists(userId: string): Promise<boolean> {
  const db = await openIfExists(vaultDbName(userId));
  if (!db) return false;
  try {
    db.close();
  } catch {
    /* already closed */
  }
  return true;
}

/**
 * Non-creating open for the probe (see {@link offlineCopyStamp}): open WITHOUT a version — an
 * existing DB opens as-is; a MISSING one fires onupgradeneeded, where aborting the versionchange
 * tx ROLLS BACK the just-started creation and the request settles as an error ⇒ null. The
 * standard non-creating idiom, but returning the live handle so the caller's reads ride THIS
 * open — no exists-then-reopen gap for a concurrent wipe to slip a fresh create into. The handle
 * self-closes on versionchange (idbcache §D.5.3 posture) so a sibling deleteDatabase never blocks
 * on a lingering probe connection.
 */
function openIfExists(name: string): Promise<IDBDatabase | null> {
  let f: IDBFactory | undefined;
  try {
    f = (globalThis as { indexedDB?: IDBFactory }).indexedDB ?? undefined;
  } catch {
    return Promise.resolve(null); // privacy modes can THROW on access (idbcache §B.5)
  }
  if (!f) return Promise.resolve(null);
  return new Promise((resolve) => {
    let req: IDBOpenDBRequest;
    try {
      req = f.open(name);
    } catch {
      return resolve(null);
    }
    req.onupgradeneeded = () => {
      // Missing DB — this open began CREATING it. Abort the versionchange tx: the creation
      // rolls back (nothing is minted, no owner stamp) and the request errors (AbortError).
      try {
        req.transaction?.abort();
      } catch {
        /* already aborting */
      }
    };
    req.onsuccess = () => {
      const db = req.result;
      db.onversionchange = () => db.close(); // never block a sibling wipe (§D.5.3)
      resolve(db);
    };
    req.onerror = () => resolve(null); // AbortError from the rolled-back create, or a broken factory
  });
}

/**
 * After a password change (spec 03 §3, §D.2c/§E.4 S3-2): the offline cache's copy of the account keys takes the change's own new salt,
 * parameters and wrapped UVK, so the old password no longer opens the cached vault offline (spec 05 T3), and the
 * pending wraps kept beside it become [pending] (none once the change is made). Nothing is fetched: the values are the
 * ones this browser just sent, or the server's keys at a settle. Only where caching is on and a copy exists. A failed
 * write never fails the committed change, and it is never swallowed either: it answers `failed`, the screen says so,
 * and the next online unlock writes the server's keys again.
 */
export async function rekeyCachedAccountKeys(userId: string, keys: SessionKeys, pending: readonly SessionKeys[] = [], open: CopyOpener = gatedCopy): Promise<CopyWrite> {
  try {
    const cache = await open(userId);
    if (cache === null) return "none";
    try {
      const next = { kdfSalt: keys.kdfSalt, kdfParams: keys.kdfParams, wrappedUvk: keys.wrappedUvk };
      let any = false;
      const v2 = await cache.accountKeysV2();
      if (v2 !== null) {
        if (!(await cache.setAccountKeysV2({ ...v2, ...next }))) return "failed";
        any = true;
      }
      const held = await cache.accountKeys();
      if (held !== null) {
        if (!(await cache.setAccountKeys({ ...held, ...next }))) return "failed";
        any = true;
      }
      if (!any) return "none";
      return (await cache.setPendingWraps(pending)) ? "written" : "failed";
    } finally {
      cache.close();
    }
  } catch {
    return "failed";
  }
}

/**
 * Before a password change is sent: its wrap, with any earlier one still unanswered, is kept beside this browser's
 * offline copy of the account keys, so that after a lost answer and a reload the copy opens with the new password too.
 * `none` where caching is off or no copy is held.
 */
export async function keepPendingWraps(userId: string, pending: readonly SessionKeys[], open: CopyOpener = gatedCopy): Promise<CopyWrite> {
  try {
    const cache = await open(userId);
    if (cache === null) return "none";
    try {
      if ((await cache.accountKeysV2()) === null && (await cache.accountKeys()) === null) return "none";
      return (await cache.setPendingWraps(pending)) ? "written" : "failed";
    } finally {
      cache.close();
    }
  } catch {
    return "failed";
  }
}

/** The pending wraps kept beside this browser's offline copy, for an offline unlock; none where caching is off. */
export async function cachedPendingWraps(userId: string, open: CopyOpener = gatedCopy): Promise<SessionKeys[]> {
  try {
    const cache = await open(userId);
    if (cache === null) return [];
    try {
      // The wraps only: the day each was kept is read where it is said (onboardflow's unlock, through copyAtUnlock).
      return (await cache.pendingWraps()).map((w) => ({ kdfSalt: w.kdfSalt, kdfParams: { ...w.kdfParams }, wrappedUvk: w.wrappedUvk }));
    } finally {
      cache.close();
    }
  } catch {
    return [];
  }
}

/** Opens this browser's offline copy of [userId], or null where caching is off for it. */
export type CopyOpener = (userId: string) => Promise<VaultCache | null>;

const gatedCopy: CopyOpener = async (userId) => (webCacheEnabled(userId) ? openVaultCache(userId) : null);

/** The offline copy's keeper for a Settings session of [userId] (vault/settingsflow.ts CopyKeeper). */
export function cacheCopyKeeper(userId: string, open: CopyOpener = gatedCopy): CopyKeeper {
  return {
    keepPending: (pending) => keepPendingWraps(userId, pending, open),
    settle: (own, pending) => rekeyCachedAccountKeys(userId, own, pending, open),
  };
}

export function defaultBaseUrl(): string {
  // Same-origin when served by the andvari server; overridable for dev.
  return localStorage.getItem("andvari.baseUrl") ?? "";
}

const INSTALL_ID_KEY = "andvari.installId";

/**
 * Stable per-browser-install id (F28), minted once and kept under its OWN key so it
 * survives sign-out (clearSession touches only the session key). Sent with login so
 * the server can collapse repeat sign-ins from this browser onto one device row once
 * it supports upserting on it (today it ignores the field — see ApiClient.login).
 */
export function installId(): string {
  if (typeof localStorage === "undefined") return crypto.randomUUID(); // non-persistent fallback
  let id = localStorage.getItem(INSTALL_ID_KEY);
  if (!id) {
    id = crypto.randomUUID();
    localStorage.setItem(INSTALL_ID_KEY, id);
  }
  return id;
}

export function makeClient(session: Session | null, baseUrl: string): ApiClient {
  // SAME-USER guard: WHO this client's pair belongs to ([ApiClient.boundUserId]). On a shared
  // browser the persisted session can come to belong to a DIFFERENT account (user X's frozen tab
  // wakes after user Y signed in) — X's client must neither adopt Y's token pair nor write X's
  // rotations into Y's persisted session. A client created without a session (fresh sign-in form)
  // never adopts. A14 review W3: the bound account is no longer fixed at creation — the one client
  // lives for the whole tab, so a sign-in or register rebinds it to the account the server answered
  // for (Welcome), and until that account's own saveSession lands, its rotations are written nowhere.
  const client: ApiClient = new ApiClient(
    baseUrl,
    session?.tokens ?? null,
    (tokens) => {
      const cur = loadSession();
      const bound = client.boundUserId;
      if (cur && (bound === null || cur.userId === bound)) saveSession({ ...cur, tokens });
    },
    // F25 cross-tab refresh dedup: lets the client re-read, inside the Web Lock, a
    // pair another tab already rotated and adopt it instead of replaying ours —
    // only when that pair belongs to the SAME user this client is bound to.
    () => {
      const cur = loadSession();
      const bound = client.boundUserId;
      return bound !== null && cur?.userId === bound ? cur.tokens : null;
    },
  );
  client.boundUserId = session?.userId ?? null;
  // A refresh whose answer never came and had no try left: its token is kept for the next sign-in's name, under the
  // account the client is bound to (api/client.ts noTryLeft), and a client still holding it sends nothing.
  client.keepUnconfirmed = (t, owner) => {
    // A sign-in's placeholder binding names no account. Where this browser holds no session record at all (a sign-out
    // removed it, with the tokens it kept), a late answer keeps nothing: no record of a removed token is kept.
    if (isUuid(owner) && hasSessionRecord()) keepUnconfirmedRefresh(owner, t);
  };
  // A kept token is never sent, by any tab, whatever a tab still holds in its memory.
  client.isKeptUnconfirmed = (t) => isUnconfirmedRefresh(t);
  // With the offline copy on every tab shares one pair, and a tab's token leaves only while this browser's record holds
  // that same pair (or this tab's own slot does: its own pair from before the copy was turned on in another tab).
  client.sharedRecord = (t) => {
    const bound = client.boundUserId;
    if (bound === null || !tokensKeptAcrossLock(bound)) return undefined;
    const slot = readSlot();
    if (slot && slot.userId === bound && slot.tokens.refreshToken === t) return "holds";
    const rec = readPersisted();
    if (!rec || rec.userId !== bound) return unsavedShared?.userId === bound && unsavedShared.refreshToken === t ? "unsaved" : "gone";
    if (!rec.tokens) return "ended";
    return rec.tokens.refreshToken === t ? "holds" : "other";
  };
  // The app's client makes the one more try of a refresh whose answer never came by itself, inside its window.
  client.secondTryAfterMs = SECOND_TRY_AFTER_MS;
  return client;
}

/**
 * bug-web--0: best-effort server-side revocation on USER sign-out (spec 03: POST /auth/logout
 * revokes every session for this device). Without it "Sign out" leaves the refresh token
 * refreshable server-side for ~30 days and this browser listed as an active device — exactly
 * the bug the natives fixed by awaiting a bounded api.logout() before teardown. Bounded and
 * swallowed: a dead or hung server must never block the local wipe, so this always resolves
 * within ~LOGOUT_TIMEOUT_MS and never rejects. The bound is the client's OWN abort clock
 * (LOGOUT_TIMEOUT_MS), so giving up here also cancels the POST — an uncancelled revocation
 * would keep running past the sign-out and into whatever session comes next. Call it BEFORE
 * clearSession()/setTokens(null) — logout() captures the token pair synchronously at call time,
 * so even a fire-and-forget `void` call from a sync path revokes correctly as long as it is
 * issued first, and clearing the pair is the CALLER's job (logout() no longer does it).
 * Deliberately NOT used for the "expired"/"revoked" sign-out kinds (the session is already dead
 * server-side) and NOT on lock (locking keeps the session — spec 05 T3). Resolves true when the
 * server confirmed the revocation, false otherwise, so a caller can say so.
 */
/** Shown on the sign-in card after a USER sign-out whose server-side revocation was not confirmed
 *  (security review 2026-10): the device is wiped either way, but a copied refresh token may still
 *  be live, and a password change from another device is what ends every session. */
export const REVOKE_UNCONFIRMED =
  "Signed out of this browser, but the server didn't confirm it ended the session. If this was a shared computer, change your master password from another device to end every session.";

/** A14 review W1: shown on the unlock card when the lock's own revocation of this tab's pair was not
 *  confirmed — the pair is gone from this browser either way, but a copy of it may still be live. */
export const LOCK_REVOKE_UNCONFIRMED =
  "The server didn't confirm it ended this tab's session. If this was a shared computer, change your master password from another device to end every session.";

/**
 * What a sign-out's end reads of the client that holds the session: its logout and, where the client has them, the end of
 * its session by the pair's own refresh token, the one check of the operator account (ui/opensession.ts wires it) and the
 * accounts that session speaks as.
 */
type SessionHolder = Pick<ApiClient, "logout"> & Partial<Pick<ApiClient, "endSession" | "operatorCheck" | "boundUserId" | "flowNames">>;

/**
 * Whether the session [client] holds is the operator account's: the account the card this browser stores names as the
 * operator, by the client's own check. That session speaks as the account the client is bound to, and as the one a flow
 * under way under that binding answered for, as the transport reads a request of it. A client without that check, or
 * without the end by the refresh token, holds no such session.
 */
function operatorSessionIn(client: SessionHolder): client is SessionHolder & Pick<ApiClient, "endSession"> {
  const check = client.operatorCheck;
  if (check === undefined || client.endSession === undefined) return false;
  const flow = client.flowNames != null && client.flowNames.binding === client.boundUserId ? client.flowNames : null;
  return [client.boundUserId, flow?.answered].some((account) => account != null && check(account));
}

/**
 * The end a sign-out sends for the session [client] holds. For the operator account it is one request: `end-session` by
 * the pair's own refresh token, as the client's endSession() sends it, true only on the server's confirming answer. It is
 * never the logout, which goes by the access token and renews the pair first where that token has expired; the transport
 * sends neither for that account. It is bounded as the logout is. An end the server asks to try again after its named wait
 * may still go once this gives up; it carries that session's own token, so it ends nothing else. Every other account's
 * session ends by the logout, as above. Where the transport's own read of the card chain in front of that logout, or of
 * the renewing behind it, stores the card that names the account, the transport sends that one end in its place, by the
 * refresh token of the pair live at that point (api/client.ts logout).
 */
export async function revokeSessionBestEffort(client: SessionHolder | null): Promise<boolean> {
  if (!client) return false;
  if (operatorSessionIn(client)) return Promise.race([client.endSession(), new Promise<boolean>((resolve) => setTimeout(() => resolve(false), LOGOUT_TIMEOUT_MS))]);
  return Promise.race([
    // true only when the server CONFIRMED the revocation (security review 2026-10) — an expired
    // access token is refreshed once inside logout(), so false now means refused/unreachable/hung,
    // never "the access token had merely expired".
    client.logout().then((resp) => resp.ok, () => false), // refused/unreachable — best-effort
    new Promise<boolean>((resolve) => setTimeout(() => resolve(false), LOGOUT_TIMEOUT_MS)),
  ]);
}
