import { isB64_16 } from "../crypto/trust/grammar";
import type { LogWire } from "../vault/logstore";
import type { ItemWire } from "../vault/store";
import type { ApiClient } from "./client";
import type { WireApi } from "./wireclient";

/**
 * Which function of the item wire, the log wire and the api client changes something of a vault on the server, written
 * down once. Each table is typed over every function of its interface or class, so a
 * function added to one of them does not pass the type check until it has a row here. A row that changes a vault names
 * what it changes; one that does not says why.
 *
 * Every row also says whether its request leaves a copy stopped after a jump of the server's counter
 * (vault/restorestop.ts;, as for the phone and the computer): allowed, with the route it
 * sends, or refused. A row cannot be written without that class. The transport's gate (ui/opensession.ts) lets through
 * nothing but the routes of the allowed rows ({@link leavesStoppedCopy}).
 *
 * The names of the functions that change a vault are each unique in the web app's modules, so that every place naming
 * one can be found by searching for it (the item wire's `push` is called `pushMutations` for that reason). The test
 * beside this file counts every such place, and every place where a request of any other kind can start, in every module
 * of the web app that is not a test, and holds each to a closed list: each place there either asks `mayWrite` for the
 * vault it changes, or is exempt with its reason.
 */

/** Whether a row's request leaves a stopped copy: allowed, with the route it sends ("METHOD /path" below /api/v1), or refused. */
export type StoppedCopyClass = { readonly overStoppedCopy: "allowed"; readonly route: string } | { readonly overStoppedCopy: "refused" };

/** A row of the tables: changes a vault (and what), or does not (and why); and its class over a stopped copy. */
export type SendRow = ({ readonly changesAVault: true; readonly what: string } | { readonly changesAVault: false; readonly why: string }) & { readonly stopped: StoppedCopyClass };

/** The names of the functions of [T] (methods, and fields that hold a function). */
type FunctionsOf<T> = { [K in keyof T]-?: NonNullable<T[K]> extends (...args: never[]) => unknown ? K : never }[keyof T];

/** One row for every function of [T], and no other. */
type RowsOf<T> = { readonly [K in FunctionsOf<T>]: SendRow };

const changes = (what: string, stopped: StoppedCopyClass): SendRow => ({ changesAVault: true, what, stopped });
const not = (why: string, stopped: StoppedCopyClass): SendRow => ({ changesAVault: false, why, stopped });

/** Refused over a stopped copy: a request of this row (or of none) never leaves it. */
const REFUSED: StoppedCopyClass = { overStoppedCopy: "refused" };
/** Allowed over a stopped copy, with the one route this row sends. */
const allowed = (route: string): StoppedCopyClass => ({ overStoppedCopy: "allowed", route });

/** Without the keys' read a copy whose keys are kept at the server cannot be unlocked, so not read or backed up either. */
const KEYS_READ = allowed("GET /account/keys");

const READ = "a read";
const ACCOUNT = "the account's own records, keys or settings, not a vault's content";
const TRANSPORT = "the transport's own state, a hook the session sets, or a request function (counted on its own)";

/** The item routes (vault/store.ts ItemWire). */
export const ITEM_WIRE_ROWS: RowsOf<ItemWire> = {
  sync: not(READ, REFUSED),
  pushMutations: changes("a vault's items: puts and deletes", REFUSED),
  itemVersions: not(READ, REFUSED),
  deletedItems: not(READ, REFUSED),
  restoreItem: changes("a vault's items: an item brought back from the trash", REFUSED),
  purgeItem: changes("a vault's items: an item removed from the trash for good", REFUSED),
  uploadAttachment: changes("a vault's files: an attachment's bytes", REFUSED),
  downloadAttachment: not(READ, REFUSED),
};

/** The log routes (vault/logstore.ts LogWire). */
export const LOG_WIRE_ROWS: RowsOf<LogWire> = {
  logPage: not(READ, REFUSED),
  appendLog: changes("a vault's log: every entry (members, roles, a deletion, a move's steps, a leave)", REFUSED),
  putSelfWrap: changes("this account's own wrap of a vault's key, on its grant row of the vault", REFUSED),
};

/** The wire client (api/wireclient.ts), whose item and log routes the session hands to the store as its wires. */
export const WIRE_API_ROWS: RowsOf<WireApi> = {
  newDevice: not("makes a value; sends nothing", REFUSED),
  clientPolicy: not(READ, REFUSED),
  instance: not(READ, REFUSED),
  signupStart: not(ACCOUNT, REFUSED),
  signupVerify: not(ACCOUNT, REFUSED),
  register: not("the account's creation: its personal vault does not exist before it, and no other vault is named", REFUSED),
  prelogin: not(READ, REFUSED),
  login: not(ACCOUNT, REFUSED),
  signedLogin: not(ACCOUNT, REFUSED),
  challenge: not("a nonce for one proof of this account's own; no vault is named", REFUSED),
  provedReauth: not("a proved call on one of the account's own routes (its records, keys or settings); the caller names the route", REFUSED),
  provedWithNonce: not("a proved call before any session (a kit's check or commit); no vault is named", REFUSED),
  accountKeys: not(READ, KEYS_READ),
  accountState: not(READ, REFUSED),
  putAccountState: not(ACCOUNT, REFUSED),
  changePassword: not(ACCOUNT, REFUSED),
  putRecovery: not(ACCOUNT, REFUSED),
  putEscrowSelf: not(ACCOUNT, REFUSED),
  recoveryPubkey: not(READ, REFUSED),
  devices: not(READ, REFUSED),
  revokeDevice: not(ACCOUNT, REFUSED),
  setRequireLink: not(ACCOUNT, REFUSED),
  totpSetup: not(ACCOUNT, REFUSED),
  totpDisable: not(ACCOUNT, REFUSED),
  // A stopped copy still warns its person that someone asked the operator to reset the account, and still lets them cancel
  // it: the list's read and the Cancel of one request leave it, and no other request of the
  // recovery. The Cancel's id is exactly one path segment that, decoded, is a request's id (`b64_16`).
  recoveryRequests: not(READ, allowed("GET /account/recovery-requests")),
  vetoRecoveryRequest: not(ACCOUNT, allowed("POST /recovery/requests/:id/veto")),
  deletePreview: not(READ, REFUSED),
  deleteAccountWithLeaves: changes("a leave of each shared vault's log: the account's end carries one signed leave entry per shared vault it is in", REFUSED),
  recoverySelfVerify: not(READ, REFUSED),
  recoverySelfCommit: not(ACCOUNT, REFUSED),
  recoverySelfSetup: not(ACCOUNT, REFUSED),
  recoverySelfConfirm: not(ACCOUNT, REFUSED),
  sync: not(READ, REFUSED),
  pushMutations: changes("a vault's items: puts and deletes", REFUSED),
  itemVersions: not(READ, REFUSED),
  deletedItems: not(READ, REFUSED),
  restoreItem: changes("a vault's items: an item brought back from the trash", REFUSED),
  purgeItem: changes("a vault's items: an item removed from the trash for good", REFUSED),
  uploadAttachment: changes("a vault's files: an attachment's bytes", REFUSED),
  downloadAttachment: not(READ, REFUSED),
  usage: not(READ, REFUSED),
  putUsage: not("the usage ledger: sealed under the account's own key, not a vault's content", REFUSED),
  appendLog: changes("a vault's log", REFUSED),
  logPage: not(READ, REFUSED),
  fullLog: not(READ, REFUSED),
  members: not(READ, REFUSED),
  deletedVaults: not(READ, REFUSED),
  putVaultMeta: changes("a vault's meta (its name)", REFUSED),
  putSelfWrap: changes("this account's own wrap of a vault's key", REFUSED),
};

/** The transport (api/client.ts). */
export const API_CLIENT_ROWS: RowsOf<ApiClient> = {
  trafficGate: not(TRANSPORT, REFUSED),
  stoppedCopyGate: not(TRANSPORT, REFUSED),
  operatorCheck: not(TRANSPORT, REFUSED),
  assertTrafficAllowed: not(TRANSPORT, REFUSED),
  cutLiveTraffic: not(TRANSPORT, REFUSED),
  handedOn: not(TRANSPORT, REFUSED),
  fetchStatic: not(TRANSPORT, REFUSED),
  setTokens: not(TRANSPORT, REFUSED),
  useSessionTokens: not(TRANSPORT, REFUSED),
  getTokens: not(TRANSPORT, REFUSED),
  onUpgradeRequired: not(TRANSPORT, REFUSED),
  onRefreshRefused: not(TRANSPORT, REFUSED),
  keepUnconfirmed: not(TRANSPORT, REFUSED),
  isKeptUnconfirmed: not(TRANSPORT, REFUSED),
  sharedRecord: not(TRANSPORT, REFUSED),
  onEndedElsewhere: not(TRANSPORT, REFUSED),
  onRefusedIds: not(TRANSPORT, REFUSED),
  dropOnRefusedIds: not(TRANSPORT, REFUSED),
  holdsSessionOf: not(TRANSPORT, REFUSED),
  endSession: not("ends this browser's session at the server", allowed("POST /auth/end-session")),
  sendRequest: not(TRANSPORT, REFUSED),
  requestBytes: not(TRANSPORT, REFUSED),
  prelogin: not(READ, REFUSED),
  register: not("the account's creation (the old route; the web app signs up through the wire client)", REFUSED),
  login: not(ACCOUNT, REFUSED),
  logout: not("ends this browser's session at the server", allowed("POST /auth/logout")),
  accountKeys: not(READ, KEYS_READ),
  clientPolicy: not(READ, REFUSED),
  createVault: changes("a new vault (an old route with no caller)", REFUSED),
  accountState: not(READ, REFUSED),
  putAccountState: not(ACCOUNT, REFUSED),
  vaultMembers: not(READ, REFUSED),
  postVaultMember: changes("a vault's members (an old route with no caller)", REFUSED),
  setVaultMemberRole: changes("a vault's members (an old route with no caller)", REFUSED),
  deleteVaultMember: changes("a vault's members (an old route with no caller)", REFUSED),
  deleteVault: changes("a vault's life (an old route with no caller)", REFUSED),
  restoreVault: changes("a vault's life (an old route with no caller)", REFUSED),
  deletedVaults: not(READ, REFUSED),
  leaveVault: changes("a vault's members (an old route with no caller)", REFUSED),
  postTransferOffer: changes("a vault's owner (an old route with no caller)", REFUSED),
  deleteTransferOffer: changes("a vault's owner (an old route with no caller)", REFUSED),
  postTransferAccept: changes("a vault's owner (an old route with no caller)", REFUSED),
  updateVaultMeta: changes("a vault's meta (its name)", REFUSED),
  recoveryPubkey: not(READ, REFUSED),
  recoverySelfVerify: not(READ, REFUSED),
  recoverySelfCommit: not(ACCOUNT, REFUSED),
  recoverySelfSetup: not(ACCOUNT, REFUSED),
  recoverySelfConfirm: not(ACCOUNT, REFUSED),
  totpStatus: not(READ, REFUSED),
  totpConfirm: not(ACCOUNT, REFUSED),
  changePassword: not(ACCOUNT, REFUSED),
  accountDeletePreview: not(READ, REFUSED),
  deleteAccount: not(
    "the account's end on the older route: it carries no entry of any vault's log and names no vault; the server refuses its body, which lacks the `leaves` the route requires (400 bad_request), so nothing is deleted",
    REFUSED,
  ),
  adminUsers: not(READ, REFUSED),
  adminInvite: not("an operator's route that names no vault", REFUSED),
  adminDisableUser: not("an operator's route that names no vault", REFUSED),
  adminDevices: not(READ, REFUSED),
  adminUserEscrow: not(READ, REFUSED),
  adminEscrowDrill: not("an operator's route that names no vault", REFUSED),
  adminRevokeDevice: not("an operator's route that names no vault", REFUSED),
  adminAudit: not(READ, REFUSED),
  adminPolicy: not(READ, REFUSED),
  adminSetPolicy: not("an operator's route that names no vault", REFUSED),
  adminStatus: not(READ, REFUSED),
  hibpRange: not(READ, REFUSED),
  events: not("the change bell: a read over a WebSocket, which sends only its ticket", REFUSED),
};

/** Every function name that changes a vault, from the four tables. */
export function namesThatChangeAVault(): string[] {
  const out = new Set<string>();
  for (const rows of [ITEM_WIRE_ROWS, LOG_WIRE_ROWS, WIRE_API_ROWS, API_CLIENT_ROWS] as readonly Record<string, SendRow>[]) {
    for (const [name, row] of Object.entries(rows)) if (row.changesAVault) out.add(name);
  }
  return [...out].sort();
}

/**
 * The renewing of the session's tokens: no function of its own (the transport renews behind a request whose access
 * token expired, and inside the logout). Over a stopped copy it leaves only behind a request of an allowed row.
 */
export const RENEWAL_ROUTE = "POST /auth/refresh";

/** The read of the server's identity card chain: it carries no credential. */
export const CARD_READ_ROUTE = "GET /instance";

/**
 * Design §4.4, no credential before the card verifies: whether a stopped copy reads its server's card chain, with no
 * sign-in, in front of the first request of a page load that carries the session's token and that the stop lets go
 * (api/client.ts ApiClient.cardBeforeCredential); the read is asked of the stop as that request. Decided on
 * 3 December 2026. False: the read is refused as its own route, so such a copy sends nothing that carries a credential.
 */
export const CARD_READ_OVER_STOPPED_COPY = true;

/**
 * The person's own sign-in: its prelogin and its login leave a stopped copy only from a
 * sign-in flow begun with the address this browser binds to the stopped account (ui/tabsession.ts beginSignIn); the copy
 * stays stopped after it, and nothing but the allowed rows' routes follows. Their rows stay refused.
 */
export const SIGN_IN_ROUTES: readonly string[] = ["POST /auth/prelogin", "POST /auth/login"];

/** The routes of the allowed rows of the four tables: what leaves a stopped copy, besides a renewing behind one of them. */
export function stoppedCopySends(): string[] {
  const out = new Set<string>();
  for (const rows of [ITEM_WIRE_ROWS, LOG_WIRE_ROWS, WIRE_API_ROWS, API_CLIENT_ROWS] as readonly Record<string, SendRow>[]) {
    for (const row of Object.values(rows)) if (row.stopped.overStoppedCopy === "allowed") out.add(row.stopped.route);
  }
  return [...out].sort();
}

/** The allowed rows' routes, each split at its slashes: a segment `:id` stands for exactly one request id. */
const STOPPED_COPY_SENDS: readonly (readonly string[])[] = stoppedCopySends().map((r) => r.split("/"));

/** One segment of a sent path that, decoded, is a request's id (`b64_16`); a segment that does not decode is none. */
function isIdSegment(segment: string): boolean {
  try {
    return isB64_16(decodeURIComponent(segment));
  } catch {
    return false;
  }
}

/** Whether [route] is an allowed row's: segment for segment, `:id` matched by one id segment, every other one equal. */
function allowedRoute(route: string): boolean {
  const sent = route.split("/");
  return STOPPED_COPY_SENDS.some((p) => p.length === sent.length && p.every((seg, i) => (seg === ":id" ? isIdSegment(sent[i]!) : seg === sent[i])));
}

/**
 * Whether a request leaves a copy stopped after a jump of the server's counter: its [route] ("METHOD /path" below
 * exactly /api/v1, or the path itself under any other prefix, with the query where the URL has one: api/client.ts
 * sentRouteOf) is an allowed row's, or it is the renewing behind ([behind]) one of those. A route with a query, or
 * under another prefix, is none of them.
 */
export function leavesStoppedCopy(sent: { readonly route: string; readonly behind: string | null }): boolean {
  if (allowedRoute(sent.route)) return true;
  return sent.route === RENEWAL_ROUTE && sent.behind !== null && allowedRoute(sent.behind);
}
