import type { ApiClient, SessionEndKind } from "../api/client";
import type { DeviceIdentity, KeyValue } from "../api/devicesecret";
import { leavesStoppedCopy, SIGN_IN_ROUTES } from "../api/sends";
import type { AccountKeysV2 } from "../api/wire";
import { WireApi } from "../api/wireclient";
import type { BakedInstance } from "../vault/publicinstance";
import { Account } from "../vault/account";
import { askPasswordUnlocked, browserAskPlace } from "../vault/askgate";
import { accountId, type OpenedAccount } from "../vault/accountopen";
import { AccountStateStore, type StateWrite } from "../vault/accountdocstore";
import { bringHeldBack, type CopyAsItIs, endHeldCopies, HeldOnlyCache, heldStoreExists, heldStoreOwners, idbSupported, NullCache, openExistingVaultCache, openVaultCache, readCopyAsItIs, type VaultCache } from "../vault/idbcache";
import { type CardStatus, PinStore, type PinState, pinStopsTraffic, type WebPin } from "../vault/pinstore";
import { operatorCheckAt, storedCardNamesOperator } from "../vault/operatorcheck";
import { recordRecoveryChoiceWhereNone, writeMirror } from "../vault/recoverymirror";
import { clearRestoreStop, holdRestoreStopInTab, markRestoreStop, onRestoreStop, RESTORE_STOP, type RestoreStopMark, restoreStopped } from "../vault/restorestop";
import { exclusiveForCopy } from "../vault/policywipe";
import type { SessionKeys } from "../vault/sessionwrap";
import type { CopyAtUnlock } from "../vault/onboardflow";
import { loadSelfIdentityPub, recordSelfIdentityPub } from "../vault/selfidentity";
import { copiesGivenUpAtRest, copiesGivenUpOnlyInPage, copiesOwedAtRest, givenUpKeptWithHolds, heldRecordEnded, VaultStore } from "../vault/store";
import type { SessionHow } from "../vault/contactbook";
import { boundTo, SessionClosedError, SessionFence } from "../vault/sessionfence";
import { SharedLogSession } from "../vault/sharedlogs";
import { type SettingsSession, writeEscrowSeen, writeOwedRecord } from "../vault/settingsflow";
import { type QuietReKey, quietReKey } from "../vault/rekey";
import { emailNorm } from "../crypto/trust/grammar";
import { NONE } from "../crypto/trust/grammar";
import { net } from "./errors";
import { cacheCopyKeeper, copyChosenHere, ensureCachePersistenceRequested, finishOwedWipe, keepCopyWithWaitingChanges, loadSession, offlineCopyExists, offlineCopyStopped, orgOfflineCacheDisallowed, saveSession, type Session, turnOffWaits, waitingChangeIds, webCacheEnabled, wipeIsOwed } from "./session";
import { NO_OWED_COPIES, type OwedCopies } from "./sessionend";

/** What every signed-out screen works with: the one transport, its post-cut-over calls, the pins, and the origin that served this page. */
export interface WebContext {
  readonly client: ApiClient;
  readonly wire: WireApi;
  readonly pins: PinStore;
  /** The origin that served this web client: the only one it dials (§13). */
  readonly origin: string;
  readonly storage: KeyValue;
}

/**
 * The context App builds once per tab: the one transport, its wire client, the pin store of the origin it dials, and
 * the transport's traffic gate on that pin (design §4.4 "a fork stops traffic, not reading"). While the origin's pin is
 * forked or damaged nothing leaves this browser for it — no policy probe, socket, sync, usage flush, file or sign-out
 * POST — and an answer already on its way is dropped. "Forget this server" removes the mark, and traffic resumes.
 *
 * [screenHold] is a second stop beside the pin's: App passes {@link endedCopyHold} of its current screen, so that while the
 * copy of a session the server ended is open (§4.4 "nothing is sent and nothing is written while it stands so")
 * nothing leaves either, Settings' calls included.
 *
 * A third stop: while the copy of the account this client is bound to has stopped after a jump of the server's counter
 * (vault/restorestop.ts, read synchronously from localStorage), or the screen shows such a copy ([screenHold]), nothing of
 * that account leaves but the routes the tables of api/sends.ts allow over a stopped copy (the keys' read, the logout,
 * the session's end, the read of the account's reset requests, the Cancel of one of them by its id, and the renewing of
 * the pair behind one of those), in any tab, after a reload and after the
 * browser was closed; an answer already on its way is dropped. Its person's sign-out, or forgetting the server, ends it.
 */
export function createWebContext(client: ApiClient, origin: string, storage: KeyValue, baked: BakedInstance | null, device?: DeviceIdentity, screenHold?: () => string | null): WebContext {
  const wire = new WireApi(client, device);
  const pins = new PinStore(storage, (_origin, signal) => wire.instance(signal), baked);
  // Design §4.4, no credential before the card verifies: the transport's check in front of a request that carries one.
  client.cardFirst = {
    needed: () => pins.state(origin).kind === "pinned" && !pins.checkedHere(origin),
    held: () => pinStopsTraffic(pins.state(origin)) !== null || (pins.state(origin).kind === "pinned" && !pins.checkedHere(origin)),
    check: async (signal) => {
      const status = await pins.refresh(origin, signal);
      if (pins.checkedHere(origin)) return { kind: "verified" };
      if (status.kind === "fork") return { kind: "fork" };
      return { kind: "not_verified", verdict: status.kind === "not_verified" || status.kind === "refused" ? status.verdict : status.kind, ...(status.kind === "unreachable" ? { cause: status.error } : {}) };
    },
  };
  client.stoppedCopyGate = (sent) => {
    // A fork's reason comes first: the transport's other gate refuses with it.
    if (pinStopsTraffic(pins.state(origin)) !== null) return null;
    // The stopped account by the binding, by the screen, or by what a flow under way named under the binding it has
    // now (ui/tabsession.ts): the account its typed address is bound to here, or the one its call answered for.
    const f = client.flowNames !== null && client.flowNames.binding === client.boundUserId ? client.flowNames : null;
    const stopped = restoreStopGate(client.boundUserId) ?? (screenHold?.() === RESTORE_STOP ? RESTORE_STOP : null) ?? restoreStopGate(f?.typed ?? null) ?? restoreStopGate(f?.answered ?? null);
    if (stopped === null || leavesStoppedCopy(sent)) return null;
    // The person's own sign-in, begun with the typed address of the stopped account: its prelogin and its login go. An
    // account only the answer named is read to refuse, never to let a request through.
    const ownSignIn = f !== null && f.road === "sign_in" && restoreStopped(f.typed) && SIGN_IN_ROUTES.includes(sent.route);
    return ownSignIn ? null : stopped;
  };
  // The screen's hold, but for a stopped copy's: that one is the stop's own gate's above, which reads the route.
  const hold = screenHold === undefined ? undefined : (): string | null => {
    const h = screenHold();
    return h === RESTORE_STOP ? null : h;
  };
  client.trafficGate = (credentialed) => {
    const st = pins.state(origin);
    return pinStopsTraffic(st) ?? (credentialed ? noPinInForce(st) : null) ?? hold?.() ?? null;
  };
  // The one check of the operator account, asked immediately before every request leaves: nothing that speaks as the
  // account the card this browser stores names as the operator is sent, but that account's session's end.
  client.operatorCheck = operatorCheckAt(pins, origin);
  return { client, wire, pins, origin, storage };
}

/**
 * Design §4.4: a session this browser keeps, at an origin that holds no pin record (a move that stopped half-way, a
 * record that was lost). It is shown as a blocked server that can be forgotten: it does not unlock, it dials nothing,
 * and forgetting it ends it on the device without telling the server.
 */
export function heldWithoutPin(session: object | null, ctx: Pick<WebContext, "pins" | "origin">): boolean {
  return session !== null && ctx.pins.state(ctx.origin).kind === "none";
}

/** The stop reason for a credential to an origin with no pin in force (design §4.4). */
export const NO_PIN_STOP = "no_pin";

/**
 * Design §4.4 "No credential goes to an origin without a pin in force": with no pin record at the origin (a first
 * load, after "Forget this server", a record lost, or a storage read that failed and so reads as none), only the
 * requests of a first pin go out (the card chain, the policy), and they carry no credential. A forked or damaged
 * record is stopped whole by {@link pinStopsTraffic} before this is asked.
 */
export function noPinInForce(st: PinState): string | null {
  return st.kind === "pinned" ? null : NO_PIN_STOP;
}

/** The gate's stop for [userId], the account the transport is bound to, while its copy is stopped after a jump. */
export function restoreStopGate(userId: string | null): string | null {
  return restoreStopped(userId) ? RESTORE_STOP : null;
}

/**
 * The copy of [store]'s account stopped after a jump of the server's counter (here or in another tab): the live sockets
 * close now and the store freezes as the read-only copy (`restored`). Returns true when the session is now that copy.
 */
export function stopForRestore(ctx: Pick<WebContext, "client">, store: VaultStore, userId: string): boolean {
  if (!restoreStopped(userId) && store.readOnlyCopyReason() !== "restored") return false;
  ctx.client.cutLiveTraffic();
  store.freezeAsReadOnlyCopy("restored");
  return true;
}

/**
 * App's listener for a stop after a jump of the server's counter, noticed by this tab's sync or by another tab's
 * (vault/restorestop.ts). For a stop of [boundUserId], the account this tab's vault is open for, the open store
 * ([openStore], null while no vault is open) freezes as the read-only copy and the live traffic is cut
 * ({@link stopForRestore}); [stopped] is then called with that store, and App sets its read-only state. A stop of
 * another account does nothing. A mark written before the listener was set is acted on at once. Returns the function
 * that stops listening.
 */
export function listenForRestoreStop(ctx: Pick<WebContext, "client">, boundUserId: string, openStore: () => VaultStore | null, stopped: (store: VaultStore) => void): () => void {
  const react = (userId: string): void => {
    const store = openStore();
    if (userId !== boundUserId || store === null || !stopForRestore(ctx, store, userId)) return;
    stopped(store);
  };
  react(boundUserId);
  return onRestoreStop(react);
}

/**
 * The sign-out's step for a stop after a jump of the server's counter (vault/restorestop.ts): only the person's own
 * sign-out ([kind] `"user"`) ends it, by removing [userId]'s mark; an end of the session by the server or by this
 * browser never does. App.signOut calls it after the copy's wipe is owed. Returns whether the mark was removed.
 */
export function endRestoreStopAtSignOut(userId: string | null, kind: "user" | SessionEndKind): boolean {
  if (!userId || kind !== "user") return false;
  clearRestoreStop(userId);
  return true;
}

/**
 * Whether an end of the session that this browser makes by itself (App's endByClient: the pinned card names the account
 * as the operator, a recovery kit not confirmed in time) must wait for a stop after a jump of the server's counter: only
 * the person's own sign-out ends a stop, after its question about the backup file. The
 * account's stop is read from the localStorage mark, else from the copy as it is. A stop: the open [store] freezes as
 * the stopped copy and the localStorage mark is raised (which tells this tab's listeners, App's among them, so the vault
 * turns into the stopped one); the end waits. No stop, and a copy that cannot be read where the localStorage mark is
 * not there: the end goes on (only this browser's own mark makes a copy it cannot read a stopped one). [still] is asked
 * when the copy's read answers a stop: where it says no, nothing is frozen or raised (see {@link serverEndStopWithin}).
 */
export async function clientEndWaitsForStop(
  userId: string | null,
  store: Pick<VaultStore, "freezeAsReadOnlyCopy"> | null,
  read: (userId: string) => Promise<CopyAsItIs> = (u) => copyAsItIs(u, readCopyAsItIs, false),
  still: () => boolean = () => true,
): Promise<boolean> {
  if (userId === null) return false;
  let mark: RestoreStopMark | null = null;
  if (!restoreStopped(userId)) {
    const c = await read(userId);
    if (c.kind !== "read" || c.stop === null) return false;
    if (!still()) return false;
    mark = c.stop;
  }
  store?.freezeAsReadOnlyCopy("restored");
  if (mark !== null) markRestoreStop(userId, mark);
  return true;
}

/**
 * {@link clientEndWaitsForStop} for an end of the session that the server orders (App's endByServer), within [waitMs]
 * (the start's bound by default): `stopped` or `not_stopped` as the read answers, and `not_read` where it does not answer
 * in time (a browser storage whose opens never answer). A server must not be able to keep a session open, or to have a
 * copy deleted, by what a storage does: the caller then ends the session as over a stopped copy, which drops the pair and
 * deletes nothing. A read that answers after its bound still freezes the store and raises the mark, as it would have in
 * time, but only while the session record still names that account when it lands: after the person's own sign-out (or
 * another tab's) has removed the record, and with it the stop, a late answer would stop again an account its sign-out
 * freed. A read that fails answers `not_read` too. Never rejects.
 */
export async function serverEndStopWithin(
  userId: string | null,
  store: Pick<VaultStore, "freezeAsReadOnlyCopy"> | null,
  opts: { waitMs?: number; read?: (userId: string) => Promise<CopyAsItIs> } = {},
): Promise<StartStop> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  let bounded = false;
  const late = new Promise<"not_read">((resolve) => {
    timer = setTimeout(() => {
      bounded = true;
      resolve("not_read");
    }, opts.waitMs ?? START_STOP_READ_MS);
  });
  const still = (): boolean => !bounded || loadSession()?.userId === userId;
  const waits = clientEndWaitsForStop(userId, store, opts.read, still).then(
    (w): StartStop => (w ? "stopped" : "not_stopped"),
    (): StartStop => "not_read",
  );
  const s = await Promise.race([waits, late]);
  clearTimeout(timer);
  return s;
}

/**
 * The conflict copies owed here and not yet taken at an end of [userId]'s session, counted apart from the changes
 * (sessionend.ts OwedCopies): those [userId]'s copy keeps at rest (vault/store.ts copiesOwedAtRest), and those the open
 * [store] keeps only in this page's memory, which go with the page. [readCopy] false: the copy is not asked (a storage
 * that did not answer in time). [pageWaitMs]: how long the page's own count is waited for; it waits on the storage only
 * while records move out of an offline copy the page let go of, and none is counted where it does not answer in time.
 * The page's count comes first, and the copy is read after it: a page letting go of its offline copy moves the records
 * of the copies it owes out of that copy into its memory, and its count waits for that move. The copy's read then
 * leaves out every copy the page carries, also where the move only read and the records stay at rest (a copy sealed for
 * its removal), so no copy is counted in both places, and one the page's sync took is counted in neither. Never rejects.
 * The newer versions whose conflict copies were given up are counted apart the same way, each only where there is some:
 * those only in the page (vault/store.ts copiesGivenUpOnlyInPage), those the copy keeps (copiesGivenUpAtRest), and those
 * its held copies keep (givenUpKeptWithHolds); [readCopy] false reads neither of the last two.
 */
export async function copiesOwedAtEnd(
  userId: string | null,
  store: Pick<VaultStore, "copiesOwedOnlyInPage"> | null,
  opts: { readonly readCopy?: boolean; readonly pageWaitMs?: number } = {},
): Promise<OwedCopies> {
  if (userId === null) return NO_OWED_COPIES;
  const inPage = store === null ? 0 : await countWithin(store.copiesOwedOnlyInPage(), opts.pageWaitMs);
  const givenUpInPage = store === null ? 0 : await countWithin(copiesGivenUpOnlyInPage(store), opts.pageWaitMs);
  const atRest = opts.readCopy === false ? 0 : await copiesOwedAtRest(userId);
  const givenUpAtRest = opts.readCopy === false ? 0 : await copiesGivenUpAtRest(userId);
  const givenUpHeld = opts.readCopy === false ? 0 : await givenUpKeptWithHolds(userId);
  return {
    atRest,
    inPage,
    ...(givenUpAtRest > 0 ? { givenUpAtRest } : {}),
    ...(givenUpInPage > 0 ? { givenUpInPage } : {}),
    ...(givenUpHeld > 0 ? { givenUpHeld } : {}),
  };
}

/** [count] once it answers, within [waitMs] where one is given; 0 where it fails or does not answer in time. */
async function countWithin(count: Promise<number>, waitMs: number | undefined): Promise<number> {
  const counted = count.catch(() => 0);
  if (waitMs === undefined) return counted;
  let timer: ReturnType<typeof setTimeout> | undefined;
  const late = new Promise<number>((resolve) => {
    timer = setTimeout(() => resolve(0), waitMs);
  });
  const n = await Promise.race([counted, late]);
  clearTimeout(timer);
  return n;
}

/** The stop reason while the copy of a session the server ended is open (design §4.4). */
export const ENDED_COPY_STOP = "session_ended";

/**
 * [screenHold] for {@link createWebContext}: stopped while the screen shows the copy of a session the server ended, and while
 * it shows a copy stopped after a jump of the server's counter (vault/restorestop.ts), so that a tab whose store froze
 * from the copy's own mark (the browser's storage refused the localStorage mark the gate reads) sends nothing more.
 */
export function endedCopyHold(screen: { readonly kind: string; readonly store?: Pick<VaultStore, "readOnlyCopyReason"> }): string | null {
  if (screen.kind !== "vault") return null;
  const reason = screen.store?.readOnlyCopyReason();
  if (reason === "ended" && endingAsOperator.has(screen.store!)) return null;
  return reason === "ended" ? ENDED_COPY_STOP : reason === "restored" ? RESTORE_STOP : null;
}

/** The stores App froze as it ends the operator account's open session ({@link endsAsOperator}). */
const endingAsOperator = new WeakSet<object>();

/**
 * App ends an open session whose account the card this browser stores names as the operator: its store is frozen as the
 * copy of an ended session, so nothing of the store is sent, and the hold above then lets the session's own end go, by
 * its own refresh token (`end-session`). The transport refuses every other request that speaks as that account, so the
 * hold has nothing else of that session to keep.
 */
export function endsAsOperator(store: object): void {
  endingAsOperator.add(store);
}

/** Whether App froze [store] as it ends the operator account's open session ({@link endsAsOperator}): that end is under way. */
export function operatorEndUnderWay(store: object): boolean {
  return endingAsOperator.has(store);
}

/**
 * Design §4.4, a fork (or a damaged pin) found while a vault is open: traffic stops at once (the gate already refuses
 * every request; the live sockets close now), and the store freezes as the read-only copy, so nothing queued is sent.
 * Returns true when the session is (now) the read-only copy.
 */
export function stopSessionTraffic(ctx: Pick<WebContext, "client" | "pins" | "origin">, store: VaultStore): boolean {
  if (pinStopsTraffic(ctx.pins.state(ctx.origin)) === null) return store.isReadOnlyCopy();
  ctx.client.cutLiveTraffic();
  store.freezeAsReadOnlyCopy();
  return true;
}

/**
 * The pin refresh an open session runs beside every sync (design §4.4). A refresh that finds a fork (or a damaged
 * record) stops the session's traffic before the sync goes on, so nothing queued is sent. App also listens
 * (PinStore.onStopped), for a fork its policy probe finds, and shows the warning.
 */
export function pinRefreshFor(ctx: Pick<WebContext, "client" | "pins" | "origin">, store: VaultStore): () => Promise<CardStatus> {
  return async () => {
    try {
      return await ctx.pins.refresh(ctx.origin);
    } finally {
      stopSessionTraffic(ctx, store);
    }
  };
}

/** Design §12.2 rule 7: the verified card names the account as its operator; the web does not hold it. */
export class OperatorAccountError extends Error {
  constructor() {
    super("operator_account");
    this.name = "OperatorAccountError";
  }
}

/** What the vault shell needs to know about how this session came to be. */
export interface LoginMeta {
  readonly pin: WebPin;
  /** A card notice to show (withheld, moved, kind changed), or null. */
  readonly cardNotice: CardStatus | null;
  readonly email: string;
  /** The account ID shown on the kit (32-hex short identity fingerprint). */
  readonly accountId: string;
  /**
   * What the Settings flows (vault/settingsflow.ts) act for: this session's wire client, pins and origin, the
   * account's normalized address, and the opened keys (the same arrays the Account holds). A lock wipes neither: it
   * closes the session's fence (VaultStore.close), so nothing here can be sent afterwards, and leaves the arrays to the
   * collector (a wipe without that fence would seal under a zeroed key).
   */
  readonly settings: SettingsSession;
  /** This session's transport, behind its fence: what the vault's screens call (sockets, HIBP, devices, two-step). */
  readonly client: ApiClient;
  /** The usage ledger's transport: its last flush at a lock may land, but only while the tab is bound to this account. */
  readonly usageWire: WireApi;
  /**
   * How the vault was opened: `offline` is this browser's copy, opened while the server could not be reached;
   * `restored_copy` the copy of an account stopped after a jump of the server's counter, read-only.
   */
  readonly openedFrom: "online" | "offline" | "forked_copy" | "ended_copy" | "restored_copy";
  /**
   * Spec 01 §7: this session is a sign-in over this browser's copy of the same account, which the typed password did not
   * open; the copy now follows the server's keys, and the vault says so in one line for this session.
   */
  readonly copySealedElsewhere?: true;
  /**
   * Where a turn-off of this account's own copy waits (ui/session.ts turnOffWaits): the ids of the changes that waited in
   * the copy before this opening sent any (null: the copy could not be read), so that the line said if the copy is
   * removed counts only those the server really took. Absent where no turn-off waits.
   */
  readonly waitingAtOpening?: readonly string[] | null;
}

/**
 * This browser's own record of the account's identity key, looked up by the userId the server answered for: throws
 * (an identity fault) when its records bind the address to another account or disagree.
 */
export function knownIdentity(email: string): (userId: string) => Uint8Array | null {
  return (userId) => loadSelfIdentityPub(userId, email);
}

/** Whether [userId]'s copy is on here, and how it is opened (see {@link copyHere}). */
type CopyHere = "off" | "on" | "stopped";

/**
 * Whether [userId]'s copy is on here; a wipe of it still owed is made first, before an earlier version's browser-wide no
 * is released for a copy whose changes wait ({@link keepCopyWithWaitingChanges}). Every opening of the copy begins here. Where
 * the server's rule that forbids copies, or this device's own switches (the device-wide opt-out, this account not opted
 * in), close the gate, a copy that exists and is stopped after a jump of the server's counter (vault/restorestop.ts) is
 * on all the same, by whichever mark its stop is known (the mark outside the copy or the tab's hold, read by
 * `restoreStopped`, or the copy's own mark), so that its person can open it, read it, back it up and sign out of it
 * (the stop comes first, no copy goes without its person, and the operator's rule waits for
 * the sign-out). It is then `stopped`, and is opened by the open that never makes a database. The rule and the switches
 * go on hiding every other copy, and no copy is made under them.
 */
async function copyHere(userId: string): Promise<CopyHere> {
  const chosen = webCacheEnabled(userId);
  const stopped = !chosen && (await stoppedCopyIsHere(userId));
  // A wipe of this copy that is still owed (a sign-out whose tab closed while it waited) is made before the copy is used
  // again, so a later start never wipes a copy in use, and before any release below, so a copy whose wipe is owed is never
  // given back. Where it fails again (the browser refused the deletion), the copy that should be gone is not opened: the
  // vault opens without one, and a later start deletes it while nothing uses it.
  const owed = wipeIsOwed(userId);
  // A copy kept off for a wipe still owed (a copy-only one whose carry failed leaves the held store) does not hold back
  // the end of the held copies a server's rule kept apart: they still end on their day.
  const offEndingHeld = async (): Promise<CopyHere> => {
    await expireHeldCopies(userId);
    return "off";
  };
  if (chosen || stopped) {
    if (wipeIsOwed(userId)) await finishOwedWipe(userId);
    if (wipeIsOwed(userId)) return offEndingHeld();
    if (webCacheEnabled(userId)) return "on";
    // Under the rule or the switches, a stopped copy whose owed wipe was just made is gone, and nothing is made in its place.
    return owed ? offEndingHeld() : "stopped";
  }
  // The gate hides the copy: one whose wipe is owed stays hidden, its wipe made at a start while nothing uses it.
  if (owed) return offEndingHeld();
  // The held copies a server's rule kept apart for this account end on their day, also where nothing opens them.
  await expireHeldCopies(userId);
  // An earlier version's browser-wide no never hides this account's copy while changes in it wait to be sent: read at
  // every opening, so an account that signs in after the page started is not left out. Only a copy the gate hides is
  // released; a wipe of it owed was found above, and the release gives back no copy whose wipe is owed.
  await keepCopyWithWaitingChanges(userId).catch(() => {});
  return webCacheEnabled(userId) ? "on" : "off";
}

/**
 * The held copies a server's rule kept apart from the copy (idbcache held store) end on their day, as a held copy in the
 * copy's holding area does (vault/store.ts heldRecordEnded: past its date, with nothing of the person's waiting unsaved
 * in it), whether or not anything opens them: a held store is never left behind past its days. The held store goes with
 * its last held copy. Run at the opening of an account whose copy the gate hides or a wipe still owed keeps off, and at
 * every start of the app for every account with a held store here (or [only] that one). Each under the copy's lock, the
 * lock the policy's run and every wipe take. Never rejects.
 */
export async function expireHeldCopies(only?: string): Promise<void> {
  const owners = only !== undefined ? [only] : await heldStoreOwners();
  const now = Date.now();
  for (const userId of owners) {
    if (!(await heldStoreExists(userId))) continue; // nothing to end: the copy's lock is not waited for
    await exclusiveForCopy(userId, () => endHeldCopies(userId, (h) => heldRecordEnded(h, now))).catch(() => {});
  }
}

/** Whether [userId]'s copy is stopped and exists here; asked with opens that make nothing. */
async function stoppedCopyIsHere(userId: string): Promise<boolean> {
  if (restoreStopped(userId)) return offlineCopyExists(userId);
  return offlineCopyStopped(userId);
}

async function copyOnHere(userId: string): Promise<boolean> {
  return (await copyHere(userId)) !== "off";
}

/**
 * The opener of [userId]'s copy the vault's own opening uses by default: the copy where it is on here, otherwise one that
 * keeps nothing. Where only the server's rule closes the gate for an account that chose its copy here (no wipe of it
 * owed), the held copies kept through the rule's removal are still read and written at rest, sealed, in the account's
 * held store, and nothing else is kept (idbcache HeldOnlyCache): no live rows, no queue, no account keys. A copy that is
 * on again takes those held copies back into its own holding area.
 */
export async function gatedCache(userId: string): Promise<VaultCache> {
  const here = await copyHere(userId);
  // A held store the account's own turn-off of its copy kept (the copy off by its own choice) is read there too, so that
  // no held store is left with no way to it: its held copies and their parked changes are shown at the opening.
  if (here === "off") return ((orgOfflineCacheDisallowed() && copyChosenHere(userId)) || (await heldStoreExists(userId))) && !wipeIsOwed(userId) ? new HeldOnlyCache(userId) : new NullCache();
  // A stopped copy the gate lets through only for its stop is opened as it is: a deletion by another tab between the
  // check above and this open leaves no database behind.
  const c = here === "stopped" ? await openExistingVaultCache(userId) : await openVaultCache(userId);
  if (c.durable) ensureCachePersistenceRequested();
  if (here === "on" && c.durable) await bringHeldBack(userId, c);
  return c;
}

/** This browser's copy of the account keys with their genesis (spec 02 §8), or null where caching is off or none is held. */
export async function cachedAccountKeys(userId: string, openCache: (userId: string) => Promise<VaultCache> = gatedCache): Promise<AccountKeysV2 | null> {
  try {
    const cache = await openCache(userId);
    try {
      return await cache.accountKeysV2();
    } finally {
      cache.close();
    }
  } catch {
    return null;
  }
}

/**
 * Whether this browser's copy of [userId] carries the stop after a jump of the server's counter (vault/restorestop.ts),
 * read from the copy itself: false where caching is off, no copy is held, or it cannot be read. A copy found carrying it
 * raises the localStorage mark again, as the store's hydrate does, so the transport's gate refuses this account from then on.
 */
export async function copyRestoreStopped(userId: string, openCache: (userId: string) => Promise<VaultCache> = gatedCache): Promise<boolean> {
  try {
    const cache = await openCache(userId);
    try {
      const kept = await cache.restoreStop();
      if (kept === null) return false;
      if (!restoreStopped(userId)) markRestoreStop(userId, kept);
      return true;
    } finally {
      cache.close();
    }
  } catch {
    return false;
  }
}

/**
 * The screens' read of [userId]'s copy as it is (idbcache.ts {@link readCopyAsItIs}): no copy where caching is off for
 * the account here; a wipe of this copy still owed is made first, as at every opening; then the copy is read without
 * making, repairing or deleting anything, so an open-time failure of the browser's store reads as a copy that cannot be
 * read, never as none and never as no stop. A copy found carrying its stop raises the localStorage mark again
 * ([raise] false: the caller raises it), as {@link copyRestoreStopped} does. Never rejects.
 */
export async function copyAsItIs(userId: string, read: (userId: string) => Promise<CopyAsItIs> = readCopyAsItIs, raise = true): Promise<CopyAsItIs> {
  try {
    if (!(await copyOnHere(userId))) return { kind: "none" };
  } catch {
    return { kind: "unreadable" };
  }
  const c = await read(userId).catch((): CopyAsItIs => ({ kind: "unreadable" }));
  if (raise && c.kind === "read" && c.stop !== null && !restoreStopped(userId)) markRestoreStop(userId, c.stop);
  return c;
}

/** How long a start waits for the copy's own stop ({@link readStopAtStart}) before it goes on as before. */
export const START_STOP_READ_MS = 2_000;

/** What a start's read of the copy's own stop found: a stop, none, or nothing read (no read made, or none in time). */
export type StartStop = "stopped" | "not_stopped" | "not_read";

/**
 * A start of the app (App's first effect), before its first request leaves (a device looks
 * for the stop before it reads the server's rules). Where the session record names [userId], this browser has a store
 * the copy can be kept in, and the mark outside the copy says nothing (a storage that refused it), the copy's own stop
 * is read: one open and one read-only read, which make, repair and delete nothing (where no copy stands, the open finds
 * none and creates none). It is read whether or not the copy is still chosen here: a copy can outlive its choice (an
 * opt-out whose wipe did not finish, another account's device-wide opt-out). A stop found there is held for the life of
 * this tab and raised as the localStorage mark again where the storage takes it, so that the transport's gate refuses
 * the account's requests from the first one on, the policy's read and the instance's included.
 *
 * No read is made without a record, where the browser has no IndexedDB, or where a wipe of that copy is owed (the
 * person's own word, made at this start). A copy whose removal by a server's rule is marked under way is read all the
 * same: the mark may be left by a tab that closed, which holds nothing up, and another live tab's deletion holds the
 * read up only until its bound. A read that does not come back within [waitMs], and a copy that cannot be read, leave
 * the start as before: only the mark outside the copy makes a copy that cannot be read a stopped one. Never rejects.
 */
export async function readStopAtStart(userId: string | null, opts: { waitMs?: number; read?: (userId: string) => Promise<CopyAsItIs> } = {}): Promise<StartStop> {
  if (userId === null) return "not_read";
  if (restoreStopped(userId)) return "stopped";
  if (!idbSupported() || wipeIsOwed(userId)) return "not_read";
  const read = opts.read ?? readCopyAsItIs;
  let timer: ReturnType<typeof setTimeout> | undefined;
  const late = new Promise<null>((resolve) => {
    timer = setTimeout(() => resolve(null), opts.waitMs ?? START_STOP_READ_MS);
  });
  const c = await Promise.race([read(userId).catch((): CopyAsItIs => ({ kind: "unreadable" })), late]);
  clearTimeout(timer);
  if (c === null) return "not_read";
  if (c.kind !== "read" || c.stop === null) return "not_stopped";
  holdRestoreStopInTab(userId);
  markRestoreStop(userId, c.stop);
  return "stopped";
}

/** What a screen of a held session knows of its copy's stop. */
export type CopyStop = "stopped" | "not_stopped";

/**
 * {@link copyAsItIs} as a screen's question about the stop: the localStorage mark, else the copy's own mark. Only this
 * browser's own mark makes a copy that cannot be read a stopped one: without it, such a copy is not stopped.
 */
export async function copyStopOf(userId: string, read: (userId: string) => Promise<CopyAsItIs> = copyAsItIs): Promise<CopyStop> {
  if (restoreStopped(userId)) return "stopped";
  const c = await read(userId);
  return c.kind === "read" && c.stop !== null ? "stopped" : "not_stopped";
}

/**
 * {@link copyStopOf} within [waitMs] (the start's bound by default): a read that does not come back in time answers
 * `not_read`, and a read that fails answers `not_stopped`, as a copy that cannot be read does. Never rejects.
 */
export async function copyStopWithin(userId: string, opts: { waitMs?: number; read?: (userId: string) => Promise<CopyStop> } = {}): Promise<CopyStop | "not_read"> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const late = new Promise<"not_read">((resolve) => {
    timer = setTimeout(() => resolve("not_read"), opts.waitMs ?? START_STOP_READ_MS);
  });
  const s = await Promise.race([(opts.read ?? copyStopOf)(userId).catch((): CopyStop => "not_stopped"), late]);
  clearTimeout(timer);
  return s;
}

/** Whether this browser has IndexedDB at all (where the offline copy lives); the feature test openVaultCache makes too. */
export function browserHasStore(): boolean {
  try {
    return typeof globalThis.indexedDB !== "undefined" && globalThis.indexedDB !== null;
  } catch {
    // A getter that throws (a browser that forbids storage outright): no store.
    return false;
  }
}

/**
 * What this browser holds to compare the server's keys with at the unlock of a held session (spec 01 §7; the states are
 * {@link CopyAtUnlock}'s): `none` where the copy is off for this account here (no copy chosen, storage that keeps
 * nothing, a private window) or on with no keys written yet; `unreadable` where the copy is on and cannot be opened, or
 * its keys row is there and is not a usable key set, or reading it fails; otherwise the copy's keys and pending wraps.
 */
export async function copyAtUnlock(
  userId: string,
  openCache: (userId: string) => Promise<VaultCache> = gatedCache,
  copyOn: (userId: string) => boolean = webCacheEnabled,
  hasStore: () => boolean = browserHasStore,
): Promise<CopyAtUnlock> {
  // A browser with no store at all (no IndexedDB) holds no copy, whatever its setting says: the unlock is a sign-in's
  // checks, as on any browser that keeps nothing, and not a copy that cannot be read (which would send it to the sign-in
  // form at every unlock).
  if (!hasStore()) return { kind: "none" };
  if (!copyOn(userId)) return { kind: "none" };
  let cache: VaultCache;
  try {
    cache = await openCache(userId);
  } catch {
    return { kind: "unreadable" };
  }
  try {
    // The copy is on here, and the database did not open (openVaultCache answers a NullCache then).
    if (!cache.durable) return { kind: "unreadable" };
    const keys = await cache.accountKeysV2();
    if (keys === null) return (await cache.hasAccountKeysV2Row()) ? { kind: "unreadable" } : { kind: "none" };
    return { kind: "copy", keys, pending: await cache.pendingWraps() };
  } catch {
    return { kind: "unreadable" };
  } finally {
    cache.close();
  }
}

/**
 * The account-state `recovery` record of a sign-up on this browser and the browser's own mirror (§4.5, §7.7): the
 * choice made at sign-up, `{private, none, now}` by default or `{operator, fp, now}` when the registration sealed
 * the escrow to the offered key. Returns the write's kind; anything but
 * `written` or `unchanged` is shown to the person with a retry (it is never swallowed). [told], when given, is handed
 * the whole write before the kind is returned: the record step's line says which of those it was.
 */
export async function writeSignupRecovery(
  ctx: Pick<WebContext, "wire" | "storage">,
  opened: OpenedAccount,
  nowMs: number,
  choice: { readonly posture: "private" | "operator"; readonly fp: string } = { posture: "private", fp: NONE },
  told?: (w: StateWrite) => void,
): Promise<string> {
  const store = new AccountStateStore(opened.userId, opened.uvk, ctx.wire, ctx.storage);
  // Owed until it is seen written: a write that fails or never ends is written again at the next unlock (escrowAtUnlock).
  writeOwedRecord(ctx.storage, opened.userId, choice);
  // Written only where the account state holds no record: a record found there (another browser asked at its unlock
  // while this write's outcome was not known, or one this build cannot read) is left as it is, whatever it says.
  const w = await recordRecoveryChoiceWhereNone(store, ctx.storage, opened.userId, choice, nowMs);
  // The registration sealed the escrow to `fp` when the choice was operator: the escrow this browser knows of (§4.5).
  // A record found there that says the same as this choice is this choice in force (its own earlier write that landed):
  // the mirror follows it. Another record leaves the mirror and the escrow seen as they are.
  const found = w.kind === "unchanged" ? w.document.recovery : null;
  const same = found !== null && found.posture === choice.posture && found.fp === choice.fp;
  if (w.kind === "written" || same) writeEscrowSeen(ctx.storage, opened.userId, choice.posture === "operator" ? choice.fp : null);
  if (same) writeMirror(ctx.storage, opened.userId, { posture: found.posture, fp: found.fp, at: found.at });
  if (w.kind === "written" || w.kind === "unchanged") writeOwedRecord(ctx.storage, opened.userId, null);
  told?.(w);
  return w.kind;
}

/**
 * The session record write of an entry of a session ([enterVault]: a sign-in, a sign-up, a kit recovery, an unlock asked
 * for online or offline): session.ts saveSession with a new sign-in mark ([Session.signInMark]), made here for this entry
 * alone. It is the only writer that makes one; a record written by any other path keeps the mark it read, or has none.
 */
export function saveSignedInSession(s: Session): void {
  saveSession({ ...s, signInMark: crypto.randomUUID() });
}

/**
 * Opens the vault for a session whose unlock checks passed: the session is persisted, the identity key recorded,
 * and the store hydrated and synced. Takes ownership of [opened]'s keys.
 */
export async function enterVault(
  ctx: WebContext,
  params: {
    opened: OpenedAccount;
    /** The account keys the unlock opened; a full set (with its genesis) is cached for the offline unlock. */
    keys: Pick<AccountKeysV2, "kdfSalt"> & Partial<AccountKeysV2>;
    /**
     * The wrap the unlock opened or sealed (spec 01 §7): kept in memory with the session, and every re-authentication of
     * the session is proven against it on this device before anything is sent.
     */
    wrap: SessionKeys;
    /** An unlock from the copy: the pending wraps kept beside it (vault/onboardflow.ts openFromCopy), kept pending here. */
    pendingWraps?: readonly SessionKeys[];
    email: string;
    pin: WebPin;
    cardNotice: CardStatus | null;
    /** How this session was made (§8.5): null for the unlock of a held session, which keeps what it recorded. */
    how?: SessionHow | null;
    /**
     * `online` (the default); `offline`, opened from this browser's copy while the server was unreachable;
     * `forked_copy`, the copy read under a forked pin (§4.4); `ended_copy`, the copy of a session the server ended
     * (§4.4); or `restored_copy`, the copy of an account stopped after a jump of the server's counter
     * (vault/restorestop.ts). In the last three nothing is sent, accepted or written, and the held session record is left
     * as it is.
     */
    mode?: "online" | "offline" | "forked_copy" | "ended_copy" | "restored_copy";
    /**
     * The master password of a full-password unlock that reached the server (spec 01 §7): only for the quiet re-key,
     * awaited here and not kept. Absent for every other way in (the copy, sign-up, a kit recovery).
     */
    password?: string;
    /**
     * Spec 01 §7, "leaves both" (onboardflow `opened_from_copy`): the vault opens from the copy while the server serves
     * keys this browser does not know. The copy and its pending wraps stay exactly as they are, the session keeps them
     * pending as at an offline unlock, the session is marked ({@link SessionWrap.serverKeysNotKnown}), and no quiet
     * re-key runs: its proof would be refused.
     */
    serverKeysNotKnown?: boolean;
    /** A sign-in over a copy of the same account sealed under another master password (onboardflow `copySealedElsewhere`). */
    copySealedElsewhere?: boolean;
    /**
     * A kit capture's entry (spec 01 §2, vault/kitcapture.ts): aborted by any end before the hand-over. Read only where
     * stopping leaves the account whole: before the first sync starts, and (in the quiet re-key) before the policy is
     * fetched and before anything is derived from the password. An entry stopped there sends nothing more and comes
     * back with `reKey: "stopped"`; its caller does not hand the keys over and wipes them.
     */
    signal?: AbortSignal;
  },
  openCache: (userId: string) => Promise<VaultCache> = gatedCache,
): Promise<{ account: Account; store: VaultStore; meta: LoginMeta; shared: SharedLogSession; reKey?: QuietReKey }> {
  const { opened, email } = params;
  const asked = params.mode ?? "online";
  // An account whose copy stopped after a jump of the server's counter (vault/restorestop.ts) opens as that copy, in
  // every way in but the forked copy's (a fork says more): known here from the localStorage mark, before anything is
  // recorded, and below from the copy's own mark, before anything is written into the copy.
  const stoppedAtStart = asked !== "forked_copy" && restoreStopped(opened.userId);
  let mode = stoppedAtStart ? "restored_copy" : asked;
  // Design §12.2 rule 7: the pinned card names this account as the operator: nothing of the session is kept.
  // The one check reads the card as this browser stores it, in force or kept under a fork; the road's own card is not read.
  if (storedCardNamesOperator(ctx.pins, ctx.origin, opened.userId)) throw new OperatorAccountError();
  // Where the typed master password opened the account's keys on this device, the ask's count of wrong answers and its
  // lock notice go for this account, before its store and gate are made: the unlock of a held session (the web has no
  // other unlock; online, or this browser's copy opened by password) and a sign-in with the password. A kit recovery
  // and a sign-up never checked the old password, so they keep them, as does an entry that names no way in.
  if (params.how === null || params.how === "password") askPasswordUnlocked(browserAskPlace(), opened.userId);
  const id = accountId(opened);
  // The shared-vault layer borrows the session's keys before the Account takes ownership of them.
  const parts = { userId: opened.userId, uvk: opened.uvk, identity: opened.identity, signing: opened.signing, kem: opened.kem };
  const account = Account.fromOpened(opened, params.wrap);
  // Every transport this session uses goes through its fence, which a lock or a sign-out closes
  // (VaultStore.close), so nothing the session started can go out later, under this account's token or another's.
  const fence = new SessionFence();
  const client = fence.wrap(ctx.client);
  const wire = fence.wrap(ctx.wire);
  // A kit capture's entry stopped by an end: the store's and the shared logs' transports (the first sync's held changes,
  // its pull and its leaves) refuse every later send, while the quiet re-key's password change, on the settings' own
  // wire, runs to its end. An entry not stopped, or with no signal, is not touched.
  const signal = params.signal;
  const gated = <T extends object>(t: T): T => (signal === undefined ? t : boundTo(t, () => !signal.aborted));
  const shared = new SharedLogSession(parts, gated(wire), ctx.storage, account.logKeyRing());
  if (params.how) shared.setSessionHow(params.how);
  ctx.client.boundUserId = account.userId;
  // The records of a sign-in or an unlock that was asked for (online or offline) are written even when its account is
  // found stopped: the person's sign-out reads the session record to end the stop (the stop
  // ends when its person signs out), and a sign-in from the first screen has no other. The ways into a copy that were
  // asked read-only keep the held record as it is. The record gets a new sign-in mark: every other tab then reads this
  // write as an entry of a session, never as a renewal (tabsession.anotherSignedInElsewhere).
  if (asked === "online" || asked === "offline") {
    recordSelfIdentityPub(account.userId, account, email);
    saveSignedInSession({ baseUrl: ctx.client.baseUrl, userId: account.userId, personalVaultId: account.personalVaultId, email, tokens: ctx.client.getTokens() });
  }
  let cache: VaultCache;
  try {
    cache = await openCache(account.userId);
  } catch {
    cache = new NullCache();
  }
  if (mode !== "forked_copy" && mode !== "restored_copy" && (await cache.restoreStop().catch(() => null)) !== null) mode = "restored_copy";
  const readOnly = mode === "forked_copy" || mode === "ended_copy" || mode === "restored_copy";
  // Spec 02 §8: an online unlock refreshes this browser's copy of the account keys, with the genesis openAccount
  // checks at the next offline unlock. Only a full, fenced set displaces the held one (idbcache keeps the old).
  const k = params.keys;
  const notKnown = params.serverKeysNotKnown === true;
  if (notKnown) {
    account.sessionWrap.markServerKeysNotKnown();
    if (params.pendingWraps !== undefined) account.sessionWrap.adoptPending(params.pendingWraps);
  } else if (mode === "online") {
    let own = false;
    if (typeof k.genesis === "string" && k.wrappedUvk !== undefined && k.kdfParams !== undefined && k.encryptedIdentitySeed !== undefined && k.identityPub !== undefined) {
      own = await cache.setAccountKeysV2(k as AccountKeysV2).catch(() => false);
    }
    // Spec 01 §7: the server's word settles every password change left pending beside the copy, whichever password
    // opened it: the copy takes the wrap the password just opened online, and nothing stays pending. A write that fails
    // leaves the pending wraps where they are (the copy then still opens with either password), and the next online
    // unlock tries again; the vault opens either way.
    try {
      if (!own) {
        const held = await cache.accountKeysV2();
        if (held !== null) own = await cache.setAccountKeysV2({ ...held, kdfSalt: params.wrap.kdfSalt, kdfParams: params.wrap.kdfParams, wrappedUvk: params.wrap.wrappedUvk });
      }
      if (own && (await cache.pendingWraps()).length > 0) await cache.setPendingWraps([]);
    } catch {
      /* kept as it was: see above */
    }
  } else if (params.pendingWraps !== undefined) {
    // An unlock from the copy: the changes an earlier session sent with no answer stay pending in this one too.
    account.sessionWrap.adoptPending(params.pendingWraps);
  }
  // The item layer (sync, push, history, trash, attachments) runs on the post-cut-over wire client.
  const store = new VaultStore(gated(client), account, cache, undefined, gated(wire));
  store.attachFence(fence);
  store.attachSharedLogs(shared);
  if (readOnly) store.freezeAsReadOnlyCopy(mode === "ended_copy" ? "ended" : mode === "restored_copy" ? "restored" : "forked");
  else {
    // The pin refresh the sync asks for goes out under the same gate.
    const refresh = pinRefreshFor(ctx, store);
    store.attachPinRefresh(signal === undefined ? refresh : async () => {
      if (signal.aborted) throw new SessionClosedError();
      return refresh();
    });
  }
  try {
    await store.hydrate();
  } catch {
    /* a cache that does not read is skipped; the sync below repopulates */
  }
  // `copy`: the offline copy's side of a password change, on the same cache this session opened (a closed gate keeps none).
  // `askPlace`: the store's ask place, so a wrong Settings re-check counts with the ask's wrong answers.
  const settings: SettingsSession = { wire, pins: ctx.pins, origin: ctx.origin, account: emailNorm(email) ?? email.trim().toLowerCase(), opened, wrap: account.sessionWrap, askPlace: browserAskPlace(), ...(readOnly ? {} : { copy: cacheCopyKeeper(account.userId, openCache) }) };
  // A turn-off of this account's own copy that waits: what waits in the copy is counted before this opening sends any.
  const waitingAtOpening = !readOnly && turnOffWaits(account.userId) ? await waitingChangeIds(account.userId).catch(() => null) : undefined;
  const meta: LoginMeta = { pin: params.pin, cardNotice: params.cardNotice, email, accountId: id, settings, client, usageWire: boundTo(ctx.wire, () => ctx.client.boundUserId === account.userId), openedFrom: mode, ...(params.copySealedElsewhere === true && mode === "online" && !notKnown ? { copySealedElsewhere: true as const } : {}), ...(waitingAtOpening !== undefined ? { waitingAtOpening } : {}) };
  // §4.4: a read-only copy sends nothing, so no retry and no first sync.
  if (readOnly) return { account, store, meta, shared };
  // A kit capture's entry stopped by an end before anything was sent: no first sync, no re-key.
  if (params.signal?.aborted === true) return { account, store, meta, shared, reKey: "stopped" };
  // The first sync's failure is the vault's to show (its offline and anomaly states), not a sign-in failure: the
  // account's keys are verified by now. A log append left pending by an earlier session is re-posted byte for byte
  // first (the pull that follows reads it); each one that did not happen is said, with what it was (the store's notices).
  void net(
    (async () => {
      await store.resendHeldChanges().catch(() => []);
      await store.sync();
      // A decline whose leave never got through, where the log still lists this account through the declined add.
      await shared.leaveAgainForDeclines();
    })(),
  ).catch(() => {});
  // Spec 01 §7 (F61): after a full-password unlock that reached the server, the quiet re-key, inline and before the vault
  // is shown; the password is handed in for this only and not kept. Never for an unlock from the copy (mode `offline`).
  const reKey = params.password === undefined || notKnown ? "not_counted" : await quietReKey({ settings, password: params.password, unlock: mode === "online" ? "full_password_online" : "offline_copy", policy: () => wire.clientPolicy(), ...(params.signal !== undefined ? { signal: params.signal } : {}) });
  return { account, store, meta, shared, reKey };
}
