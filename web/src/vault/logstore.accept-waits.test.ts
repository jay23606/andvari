import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { browserStorage, type KeyValue, memoryStorage } from "../api/devicesecret";
import type { LogAppendRequest, LogPage } from "../api/wire";
import { adVkShared } from "../crypto/ad";
import { toB64, toHexLower } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { boxKeypairFromSeed, randomBytes, sha256Sync, signKeypairFromSeed } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { fromB64Canonical } from "../crypto/trust/grammar";
import { parseLogEntry } from "../crypto/trust/vaultlog";
import { type AccountDocument, EMPTY_DOCUMENT } from "./accountdoc";
import { contactKemOf, heldKemOf } from "./kemkey.testkit";
import { type Adoption, type LogWire, VaultLogStore } from "./logstore";
import { SHARE_ACCEPT_WAITS } from "../ui/copy";
import { shareAnswerText } from "../ui/SharedPrompts";

/**
 * An accepted invitation is taken only after a read of the vault's log of its own: a read that reached the server,
 * verified to the head it served, and whose fetch began after this store first saw the accept (its own, or one another
 * tab or device gave, found in the account's state). Until then the accept waits, and nothing opens the vault: not the
 * grant, not a wrap the server put into the row, not a reload, a lock or a second tab. No clock and no mark in the
 * browser's storage decide it: the clock of these stores never advances unless a case says so.
 */

/**
 * The browser's localStorage as the app's own seam (`browserStorage`) meets it: while [full] is set every write throws,
 * as a full storage does, and `browserStorage` swallows the failure.
 */
function stubLocalStorage(refuses: (key: string) => boolean = () => false) {
  const map = new Map<string, string>();
  const ls = { full: false, map };
  vi.stubGlobal("localStorage", {
    getItem: (k: string) => map.get(k) ?? null,
    setItem: (k: string, v: string) => {
      if (ls.full || refuses(k)) throw new DOMException("full", "QuotaExceededError");
      map.set(k, v);
    },
    removeItem: (k: string) => void map.delete(k),
  });
  return ls;
}

/** The same log server as the log store's own cases: it stores what it is sent and keeps the grant rows. */
class LogServer implements LogWire {
  logs = new Map<string, string[]>();
  grants = new Map<string, Map<string, { wrappedVk: string; signedGrant: string | null }>>();
  selfWraps: { vaultId: string; userId: string }[] = [];
  fetches = 0;
  offline = false;
  posted: LogAppendRequest[] = [];
  serve: ((vaultId: string, stored: string[]) => string[]) | null = null;
  caller = "";
  async logPage(vaultId: string, after: number | null): Promise<LogPage> {
    this.fetches++;
    if (this.offline) throw new TypeError("offline");
    const stored = this.logs.get(vaultId) ?? [];
    const all = this.serve ? this.serve(vaultId, stored) : stored;
    const from = after === null ? 0 : after + 1;
    const last = all[all.length - 1];
    const head = last ? { seq: all.length - 1, hash: toHexLower(sha256Sync(fromB64Canonical(last)!)), at: 1 } : { seq: -1, hash: "", at: 0 };
    return { entries: all.slice(from), head, purged: null, deleted: null };
  }
  async appendLog(vaultId: string, req: LogAppendRequest) {
    if (this.offline) throw new TypeError("offline");
    this.posted.push(req);
    const log = this.logs.get(vaultId) ?? [];
    const hashOf = (e: string) => toHexLower(sha256Sync(fromB64Canonical(e)!));
    if (log.includes(req.entry)) return { rev: 1, head: { seq: log.length - 1, hash: hashOf(log[log.length - 1]!), at: 1 }, deleted: null };
    this.logs.set(vaultId, [...log, req.entry]);
    const parsed = parseLogEntry(fromB64Canonical(req.entry)!);
    if (parsed.ok) {
      const e = parsed.value.entry;
      const rows = this.grants.get(vaultId) ?? new Map<string, { wrappedVk: string; signedGrant: string | null }>();
      if (e.kind === "genesis") rows.set(e.actor, { wrappedVk: req.wrappedVk ?? "", signedGrant: null });
      if (e.kind === "add") rows.set(e.member, { wrappedVk: "", signedGrant: req.grant ?? null });
      this.grants.set(vaultId, rows);
    }
    return { rev: 1, head: { seq: log.length, hash: hashOf(req.entry), at: 1 }, deleted: null };
  }
  async putSelfWrap(vaultId: string, wrappedVk: string) {
    if (this.offline) throw new TypeError("offline");
    this.selfWraps.push({ vaultId, userId: this.caller });
    const row = this.grants.get(vaultId)?.get(this.caller);
    if (row) row.wrappedVk = wrappedVk;
    return 1;
  }
}

/** One browser's road to the server: reads or appends that fail, and a read whose answer is held back. */
class Wire implements LogWire {
  failReads = false;
  failAppends = false;
  /** The next read is answered by the server at once and handed to the browser only when [gate] resolves. */
  hold: { ready: () => void; gate: Promise<void> } | null = null;
  constructor(private readonly server: LogServer) {}
  async logPage(vaultId: string, after: number | null): Promise<LogPage> {
    if (this.failReads) {
      this.server.fetches++;
      throw new TypeError("offline");
    }
    const h = this.hold;
    this.hold = null;
    const page = await this.server.logPage(vaultId, after);
    if (h !== null) {
      h.ready();
      await h.gate;
    }
    return page;
  }
  async appendLog(vaultId: string, req: LogAppendRequest) {
    if (this.failAppends) throw new TypeError("offline");
    return this.server.appendLog(vaultId, req);
  }
  async putSelfWrap(vaultId: string, wrappedVk: string) {
    return this.server.putSelfWrap(vaultId, wrappedVk);
  }
}

class Account {
  doc: AccountDocument = EMPTY_DOCUMENT;
  refuse = false;
  local() {
    return this.doc;
  }
  async update(change: (d: AccountDocument) => AccountDocument) {
    if (this.refuse) return { kind: "refused" as const, code: "account_state_full" };
    this.doc = change(this.doc);
    return { kind: "written" as const, document: this.doc };
  }
}

function person(userId: string) {
  const seed = randomBytes(32);
  const box = boxKeypairFromSeed(seed);
  return { userId, box, sign: signKeypairFromSeed(seed), uvk: randomBytes(32), kem: heldKemOf(toB64(box.publicKey), seed) };
}

const A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const B = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

interface Opts {
  readonly wire?: LogWire;
  readonly clock?: () => number;
  readonly keys?: Map<string, Uint8Array>;
  readonly storage?: KeyValue;
}

function storeFor(p: ReturnType<typeof person>, server: LogServer, account: Account, contacts: Record<string, string>, o: Opts = {}) {
  return new VaultLogStore(p.userId, p.sign, p.box, p.uvk, o.wire ?? server, o.storage ?? memoryStorage(), account as never, {
    grantRow: (vaultId) => server.grants.get(vaultId)?.get(p.userId) ?? null,
    isCurrentContact: (u, key) => contacts[u] === key,
    currentContact: (u) => (contacts[u] ? { key: contacts[u]!, compared: true, ...contactKemOf(contacts[u]!) } : null),
    labelFor: (u, key) => (contacts[u] === key ? `label of ${u.slice(0, 1)}` : null),
    vaultName: () => "Family",
    sealMeta: () => "meta",
    serverOwnerName: () => null,
  }, (o.keys ?? new Map<string, Uint8Array>()) as never, o.clock ?? (() => 1_763_164_800_000), p.kem);
}

/** A creates a vault and adds B. */
async function shared(server: LogServer) {
  const a = person(A);
  const b = person(B);
  const ownerKeys = new Map<string, Uint8Array>();
  const owner = storeFor(a, server, new Account(), { [B]: toB64(b.box.publicKey) }, { keys: ownerKeys });
  const c = await owner.append(null, { kind: "create", name: "Family" });
  if (c.kind !== "appended") throw new Error("create");
  const added = await owner.append(c.vaultId, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false });
  if (added.kind !== "appended") throw new Error("add");
  const vaultId = c.vaultId;
  const contacts = { [A]: toB64(a.box.publicKey) };
  /** A wrap of the vault's key under B's UVK, as a server could put into B's grant row. */
  const wrapForB = () => toB64(seal(b.uvk, ownerKeys.get(vaultId)!, adVkShared(vaultId, B, owner.verifiedState(vaultId)!.genesisHash)));
  return { a, b, owner, vaultId, contacts, wrapForB };
}

/** B declines on another device whose account writes are all lost: the leave is stored, the account knows nothing of it. */
async function declineElsewhere(server: LogServer, b: ReturnType<typeof person>, vaultId: string, contacts: Record<string, string>) {
  const other = storeFor(b, server, new Account(), contacts);
  await other.refresh(vaultId);
  const ask = await other.adoption(vaultId);
  if (ask.kind !== "ask") throw new Error(ask.kind);
  expect(await other.answerIncoming(ask, false)).toEqual({ kind: "declined", vaultId, leave: "stored" });
}

async function askOf(store: VaultLogStore, vaultId: string) {
  const ask = await store.adoption(vaultId);
  if (ask.kind !== "ask") throw new Error(ask.kind);
  return ask;
}

const waits = (vaultId: string): Adoption => ({ kind: "accept_waits", vaultId });

describe("the web's accept waits for a read of its own", () => {
  beforeAll(async () => {
    await initSodium();
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("an accept on a browser that read before the decline elsewhere reads first, finds the leave, and opens nothing", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { keys });
    expect((await mine.refresh(vaultId)).kind).toBe("verified");
    const ask = await askOf(mine, vaultId);
    await declineElsewhere(server, b, vaultId, contacts);
    server.caller = B;
    const fetched = server.fetches;
    const r = await mine.answerIncoming(ask, true);
    expect(r.kind).not.toBe("adopted");
    expect(server.fetches).toBeGreaterThan(fetched);
    expect(mine.status(vaultId)).toMatchObject({ kind: "removed", byOwner: false });
    expect(keys.has(vaultId)).toBe(false);
    expect(server.selfWraps).toEqual([]);
    expect(acct.doc.accepted.get(vaultId)).toMatchObject({ addSeq: 1, decision: "decline" });
  });

  it("while reads fail the accept waits; a reload with reads failing opens nothing and asks nothing; a read then shows the leave", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const storage = memoryStorage();
    const wire = new Wire(server);
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { wire, storage, keys });
    await mine.refresh(vaultId);
    const ask = await askOf(mine, vaultId);
    await declineElsewhere(server, b, vaultId, contacts);
    wire.failReads = true;
    server.caller = B;
    expect(await mine.answerIncoming(ask, true)).toEqual(waits(vaultId));
    expect(acct.doc.accepted.get(vaultId)).toMatchObject({ addSeq: 1, decision: "accept" });
    expect(keys.has(vaultId)).toBe(false);
    expect(await mine.adoption(vaultId)).toEqual(waits(vaultId));
    // A reload: a new store over the same storage, the key ring empty, reads still failing.
    const reloadKeys = new Map<string, Uint8Array>();
    const reloaded = storeFor(b, server, acct, contacts, { wire, storage, keys: reloadKeys });
    expect(await reloaded.adoption(vaultId)).toEqual(waits(vaultId));
    expect(await reloaded.readOnlyAdoption(vaultId, false)).toBeNull();
    expect(reloadKeys.has(vaultId)).toBe(false);
    wire.failReads = false;
    await reloaded.refresh(vaultId);
    expect(reloaded.status(vaultId).kind).toBe("removed");
    expect((await reloaded.adoption(vaultId)).kind).not.toBe("adopted");
    expect(reloadKeys.has(vaultId)).toBe(false);
    expect(server.selfWraps).toEqual([]);
  });

  it("a lock and an unlock keep the accept waiting, also where the server put a wrap of the key into the row", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts, wrapForB } = await shared(server);
    const acct = new Account();
    const storage = memoryStorage();
    const wire = new Wire(server);
    const keys = new Map<string, Uint8Array>();
    const first = storeFor(b, server, acct, contacts, { wire, storage, keys });
    await first.refresh(vaultId);
    const ask = await askOf(first, vaultId);
    await declineElsewhere(server, b, vaultId, contacts);
    wire.failReads = true;
    expect(await first.answerIncoming(ask, true)).toEqual(waits(vaultId));
    // The lock: the session's key ring goes; the server meanwhile puts a working wrap of the key into B's row.
    keys.clear();
    server.grants.get(vaultId)!.get(B)!.wrappedVk = wrapForB();
    const unlocked = storeFor(b, server, acct, contacts, { wire, storage, keys });
    expect(await unlocked.adoption(vaultId)).toEqual(waits(vaultId));
    expect(keys.has(vaultId)).toBe(false);
    wire.failReads = false;
    await unlocked.refresh(vaultId);
    expect(unlocked.status(vaultId).kind).toBe("removed");
    expect(keys.has(vaultId)).toBe(false);
  });

  it("the cached row: a wrap the server put into the row of a withheld log opens nothing at an unlock while the accept waits", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts, wrapForB } = await shared(server);
    const acct = new Account();
    const storage = memoryStorage();
    const wire = new Wire(server);
    const keys = new Map<string, Uint8Array>();
    const first = storeFor(b, server, acct, contacts, { wire, storage, keys });
    await first.refresh(vaultId);
    const ask = await askOf(first, vaultId);
    await declineElsewhere(server, b, vaultId, contacts);
    wire.failReads = true;
    expect(await first.answerIncoming(ask, true)).toEqual(waits(vaultId));
    // The server serves less than this browser verified: the log at rest is withheld.
    wire.failReads = false;
    server.serve = (_id, stored) => stored.slice(0, 1);
    expect((await first.refresh(vaultId, null, null, true)).kind).toBe("withheld");
    keys.clear();
    server.grants.get(vaultId)!.get(B)!.wrappedVk = wrapForB();
    wire.failReads = true;
    const unlocked = storeFor(b, server, acct, contacts, { wire, storage, keys });
    expect(unlocked.status(vaultId).kind).toBe("withheld");
    expect(await unlocked.readOnlyAdoption(vaultId, false)).toBeNull();
    expect(keys.has(vaultId)).toBe(false);
  });

  it("a read begun before the accept that completes after it does not count; the next read shows the leave", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const wire = new Wire(server);
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { wire, keys });
    await mine.refresh(vaultId);
    const ask = await askOf(mine, vaultId);
    // A pull's read is answered before the leave is stored and held in flight.
    let release = () => {};
    let ready = () => {};
    const answered = new Promise<void>((r) => (ready = r));
    wire.hold = { ready: () => ready(), gate: new Promise<void>((r) => (release = r)) };
    const pull = mine.refresh(vaultId, null, null, true);
    await answered;
    await declineElsewhere(server, b, vaultId, contacts);
    wire.failReads = true;
    expect(await mine.answerIncoming(ask, true)).toEqual(waits(vaultId));
    release();
    expect((await pull).kind).toBe("verified");
    expect(await mine.adoption(vaultId)).toEqual(waits(vaultId));
    expect(keys.has(vaultId)).toBe(false);
    wire.failReads = false;
    await mine.refresh(vaultId, null, null, true);
    expect(mine.status(vaultId).kind).toBe("removed");
    expect(keys.has(vaultId)).toBe(false);
  });

  it("a second tab whose last read began before the first tab's accept does not take it; a read it begins after does, with a clock that never moves", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const storage = memoryStorage();
    const wire = new Wire(server);
    const keysB = new Map<string, Uint8Array>();
    const tabB = storeFor(b, server, acct, contacts, { wire, storage, keys: keysB });
    await tabB.refresh(vaultId);
    expect((await tabB.adoption(vaultId)).kind).toBe("ask");
    const tabA = storeFor(b, server, acct, contacts, { wire, storage });
    const ask = await askOf(tabA, vaultId);
    wire.failReads = true;
    server.caller = B;
    expect(await tabA.answerIncoming(ask, true)).toEqual(waits(vaultId));
    await tabB.refresh(vaultId);
    expect(await tabB.adoption(vaultId)).toEqual(waits(vaultId));
    expect(keysB.has(vaultId)).toBe(false);
    wire.failReads = false;
    await tabB.refresh(vaultId);
    expect(await tabB.adoption(vaultId)).toEqual({ kind: "adopted", vaultId, source: "grant" });
  });

  it("a read begun after the accept and answered below the account's record takes the key read-only; nothing is sent", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { keys });
    await mine.refresh(vaultId);
    const ask = await askOf(mine, vaultId);
    // Every read from now on is served below the record the accept writes (head 1).
    server.serve = (_id, stored) => stored.slice(0, 1);
    server.caller = B;
    const posted = server.posted.length;
    expect(await mine.answerIncoming(ask, true)).toEqual({ kind: "adopted", vaultId, source: "grant" });
    expect(mine.status(vaultId).kind).toBe("withheld");
    expect(keys.has(vaultId)).toBe(true);
    expect(mine.writeAllowed(vaultId)).toBe(false);
    expect((await mine.append(vaultId, { kind: "role", member: A, role: "reader" })).kind).toBe("read_only");
    expect(server.posted.length).toBe(posted);
    expect(server.selfWraps).toEqual([]);
  });

  it("with a leave of this person held, a read begun after the accept and answered below the record gives no key, and the accept waits", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const wire = new Wire(server);
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { wire, keys });
    await mine.refresh(vaultId);
    const ask = await askOf(mine, vaultId);
    // A decline whose record is not written and whose leave gets no answer: the leave is held here.
    acct.refuse = true;
    wire.failAppends = true;
    expect((await mine.answerIncoming(ask, false)).kind).toBe("declined");
    expect(acct.doc.accepted.has(vaultId)).toBe(false);
    acct.refuse = false;
    wire.failAppends = false;
    const again = await askOf(mine, vaultId);
    server.serve = (_id, stored) => stored.slice(0, 1);
    expect(await mine.answerIncoming(again, true)).toEqual(waits(vaultId));
    expect(mine.status(vaultId).kind).toBe("withheld");
    expect(await mine.readOnlyAdoption(vaultId, true)).toBeNull();
    expect(keys.has(vaultId)).toBe(false);
  });

  it("a plain accept is taken after exactly one read; a reload with no connection opens it again with no read", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const storage = memoryStorage();
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { storage, keys });
    await mine.refresh(vaultId);
    const ask = await askOf(mine, vaultId);
    server.caller = B;
    const fetched = server.fetches;
    expect(await mine.answerIncoming(ask, true)).toEqual({ kind: "adopted", vaultId, source: "grant" });
    expect(server.fetches - fetched).toBe(1);
    expect(mine.writeAllowed(vaultId)).toBe(true);
    server.offline = true;
    const reloadKeys = new Map<string, Uint8Array>();
    const reloaded = storeFor(b, server, acct, contacts, { storage, keys: reloadKeys });
    const atReload = server.fetches;
    expect(await reloaded.adoption(vaultId)).toEqual({ kind: "adopted", vaultId, source: "self_wrap" });
    expect(server.fetches).toBe(atReload);
    expect([...reloadKeys.get(vaultId)!]).toEqual([...keys.get(vaultId)!]);
  });

  it("a full storage under the app's own storage seam: the accept is recorded and waits; a read whose result cannot be kept opens nothing; a read then shows the leave", async () => {
    const ls = stubLocalStorage();
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const wire = new Wire(server);
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { wire, storage: browserStorage, keys });
    await mine.refresh(vaultId);
    const ask = await askOf(mine, vaultId);
    await declineElsewhere(server, b, vaultId, contacts);
    wire.failReads = true;
    server.caller = B;
    ls.full = true;
    expect(await mine.answerIncoming(ask, true)).toEqual(waits(vaultId));
    expect(acct.doc.accepted.get(vaultId)).toMatchObject({ addSeq: 1, decision: "accept" });
    expect(keys.has(vaultId)).toBe(false);
    // Reads work again, the storage is still full and the account's state takes no write: the read finds the leave and
    // nothing keeps it.
    wire.failReads = false;
    acct.refuse = true;
    await mine.refresh(vaultId, null, null, true);
    expect(await mine.adoption(vaultId)).toEqual(waits(vaultId));
    expect(await mine.readOnlyAdoption(vaultId, true)).toBeNull();
    expect(keys.has(vaultId)).toBe(false);
    acct.refuse = false;
    ls.full = false;
    await mine.refresh(vaultId, null, null, true);
    expect(mine.status(vaultId).kind).toBe("removed");
    expect((await mine.adoption(vaultId)).kind).not.toBe("adopted");
    expect(keys.has(vaultId)).toBe(false);
    expect(server.selfWraps).toEqual([]);
  });

  it("a second tab that learns of the accept from the account's state, over a storage that refuses every write, waits until a read it begins after", async () => {
    const ls = stubLocalStorage();
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const wire = new Wire(server);
    const keysB = new Map<string, Uint8Array>();
    const tabB = storeFor(b, server, acct, contacts, { wire, storage: browserStorage, keys: keysB });
    await tabB.refresh(vaultId);
    const tabA = storeFor(b, server, acct, contacts, { wire, storage: browserStorage });
    const ask = await askOf(tabA, vaultId);
    ls.full = true;
    wire.failReads = true;
    server.caller = B;
    expect(await tabA.answerIncoming(ask, true)).toEqual(waits(vaultId));
    expect(await tabB.adoption(vaultId)).toEqual(waits(vaultId));
    expect(await tabB.readOnlyAdoption(vaultId, false)).toBeNull();
    expect(keysB.has(vaultId)).toBe(false);
    wire.failReads = false;
    const fetched = server.fetches;
    await tabB.refresh(vaultId);
    expect(server.fetches - fetched).toBe(1);
    expect(await tabB.adoption(vaultId)).toEqual({ kind: "adopted", vaultId, source: "grant" });
  });

  it("the clock set back after one tab's read, before the other tab's accept: the tab that read waits, and its next read shows the leave", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const storage = memoryStorage();
    const wire = new Wire(server);
    let now = 2_000;
    const clock = () => now;
    const keysB = new Map<string, Uint8Array>();
    const tabB = storeFor(b, server, acct, contacts, { wire, storage, clock, keys: keysB });
    await tabB.refresh(vaultId);
    const tabA = storeFor(b, server, acct, contacts, { wire, storage, clock });
    const ask = await askOf(tabA, vaultId);
    await declineElsewhere(server, b, vaultId, contacts);
    wire.failReads = true;
    server.caller = B;
    now = 1_000;
    expect(await tabA.answerIncoming(ask, true)).toEqual(waits(vaultId));
    expect(await tabB.adoption(vaultId)).toEqual(waits(vaultId));
    expect(keysB.has(vaultId)).toBe(false);
    wire.failReads = false;
    await tabB.refresh(vaultId, null, null, true);
    expect(tabB.status(vaultId).kind).toBe("removed");
    expect(keysB.has(vaultId)).toBe(false);
  });

  /** B on another device, whose store read the log at [vaultId] before anything else happened, accepts there. */
  async function otherDevice(server: LogServer, b: ReturnType<typeof person>, vaultId: string, contacts: Record<string, string>, acct: Account) {
    const wire = new Wire(server);
    const other = storeFor(b, server, acct, contacts, { wire });
    await other.refresh(vaultId);
    const ask = await askOf(other, vaultId);
    return async () => {
      wire.failReads = true;
      expect(await other.answerIncoming(ask, true)).toEqual(waits(vaultId));
    };
  }

  it("an accept given on another device during the run, with a leave of this person stored before it: this store waits, its next read shows the leave, nothing opens", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { keys });
    await mine.refresh(vaultId);
    expect((await mine.adoption(vaultId)).kind).toBe("ask");
    const accept = await otherDevice(server, b, vaultId, contacts, acct);
    await declineElsewhere(server, b, vaultId, contacts);
    server.caller = B;
    await accept();
    // This store's last completed read began before the accept was given.
    expect(await mine.adoption(vaultId)).toEqual(waits(vaultId));
    expect(await mine.readOnlyAdoption(vaultId, true)).toBeNull();
    expect(keys.has(vaultId)).toBe(false);
    await mine.refresh(vaultId);
    expect(mine.status(vaultId).kind).toBe("removed");
    expect((await mine.adoption(vaultId)).kind).not.toBe("adopted");
    expect(keys.has(vaultId)).toBe(false);
    expect(server.selfWraps).toEqual([]);
  });

  it("an accept given on another device during the run, with no leave: exactly one read after this store first sees it, then the key is taken", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { keys });
    await mine.refresh(vaultId);
    expect((await mine.adoption(vaultId)).kind).toBe("ask");
    const accept = await otherDevice(server, b, vaultId, contacts, acct);
    server.caller = B;
    await accept();
    expect(await mine.adoption(vaultId)).toEqual(waits(vaultId));
    const fetched = server.fetches;
    await mine.refresh(vaultId);
    expect(server.fetches - fetched).toBe(1);
    expect(await mine.adoption(vaultId)).toEqual({ kind: "adopted", vaultId, source: "grant" });
    expect(keys.has(vaultId)).toBe(true);
  });

  it("an accept here that the account did not record leaves no sight behind: the same accept given later on another device waits for a read begun after it", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { keys });
    await mine.refresh(vaultId);
    const accept = await otherDevice(server, b, vaultId, contacts, acct);
    acct.refuse = true;
    expect((await mine.answerIncoming(await askOf(mine, vaultId), true)).kind).toBe("not_recorded");
    acct.refuse = false;
    // A read after that answer, before the decline elsewhere.
    await mine.refresh(vaultId, null, null, true);
    expect((await mine.adoption(vaultId)).kind).toBe("ask");
    await declineElsewhere(server, b, vaultId, contacts);
    server.caller = B;
    await accept();
    expect(await mine.adoption(vaultId)).toEqual(waits(vaultId));
    expect(keys.has(vaultId)).toBe(false);
    await mine.refresh(vaultId);
    expect(mine.status(vaultId).kind).toBe("removed");
    expect(keys.has(vaultId)).toBe(false);
  });

  it("a fresh start with an accept in the account and no record of its adoption: the first completed read of the run opens it, whichever comes first", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    // Two browsers that verified the log in an earlier run; the accept was then given on another device.
    const readsFirst = memoryStorage();
    const asksFirst = memoryStorage();
    await storeFor(b, server, acct, contacts, { storage: readsFirst }).refresh(vaultId);
    await storeFor(b, server, acct, contacts, { storage: asksFirst }).refresh(vaultId);
    const accept = await otherDevice(server, b, vaultId, contacts, acct);
    server.caller = B;
    await accept();
    // A start that reads first: that read opens it.
    const first = storeFor(b, server, acct, contacts, { storage: readsFirst });
    let fetched = server.fetches;
    await first.refresh(vaultId);
    expect(server.fetches - fetched).toBe(1);
    expect(await first.adoption(vaultId)).toEqual({ kind: "adopted", vaultId, source: "grant" });
    // A start that asks first: it waits, and one read opens it.
    const second = storeFor(b, server, acct, contacts, { storage: asksFirst });
    expect(await second.adoption(vaultId)).toEqual(waits(vaultId));
    fetched = server.fetches;
    await second.refresh(vaultId);
    expect(server.fetches - fetched).toBe(1);
    expect((await second.adoption(vaultId)).kind).toBe("adopted");
  });

  it("with the record of the adopted add present the vault opens with no read, online and with no connection", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const storage = memoryStorage();
    const mine = storeFor(b, server, acct, contacts, { storage });
    await mine.refresh(vaultId);
    server.caller = B;
    expect((await mine.answerIncoming(await askOf(mine, vaultId), true)).kind).toBe("adopted");
    const atStart = server.fetches;
    const online = storeFor(b, server, acct, contacts, { storage });
    expect(await online.adoption(vaultId)).toEqual({ kind: "adopted", vaultId, source: "self_wrap" });
    server.offline = true;
    const offline = storeFor(b, server, acct, contacts, { storage });
    expect(await offline.adoption(vaultId)).toEqual({ kind: "adopted", vaultId, source: "self_wrap" });
    expect(server.fetches).toBe(atStart);
  });

  it("the record of the adopted add cannot be written under the app's own storage seam: the accept is taken after its read; a reload with no connection opens nothing; the next completed read opens it", async () => {
    stubLocalStorage((k) => k.endsWith(".adoptedAdd"));
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { storage: browserStorage, keys });
    await mine.refresh(vaultId);
    server.caller = B;
    let fetched = server.fetches;
    expect(await mine.answerIncoming(await askOf(mine, vaultId), true)).toEqual({ kind: "adopted", vaultId, source: "grant" });
    expect(server.fetches - fetched).toBe(1);
    server.offline = true;
    const reloadKeys = new Map<string, Uint8Array>();
    const reloaded = storeFor(b, server, acct, contacts, { storage: browserStorage, keys: reloadKeys });
    expect(await reloaded.adoption(vaultId)).toEqual(waits(vaultId));
    expect(await reloaded.readOnlyAdoption(vaultId, false)).toBeNull();
    expect(reloadKeys.has(vaultId)).toBe(false);
    server.offline = false;
    fetched = server.fetches;
    await reloaded.refresh(vaultId);
    expect(server.fetches - fetched).toBe(1);
    expect((await reloaded.adoption(vaultId)).kind).toBe("adopted");
    expect(reloadKeys.has(vaultId)).toBe(true);
  });

  it("a decline removes this browser's record of the add it adopted: an older account state served back opens nothing at a reload", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const storage = memoryStorage();
    const wire = new Wire(server);
    const first = storeFor(b, server, acct, contacts, { wire, storage });
    await first.refresh(vaultId);
    server.caller = B;
    expect((await first.answerIncoming(await askOf(first, vaultId), true)).kind).toBe("adopted");
    // The server serves an account state from before the accept: the invitation is asked again in a new tab and declined,
    // the decline's record refused and its leave held.
    const withAccept = acct.doc;
    acct.doc = { ...withAccept, accepted: new Map([...withAccept.accepted].filter(([id]) => id !== vaultId)) };
    const second = storeFor(b, server, acct, contacts, { wire, storage });
    await second.refresh(vaultId, null, null, true);
    const ask = await askOf(second, vaultId);
    acct.refuse = true;
    wire.failAppends = true;
    expect((await second.answerIncoming(ask, false)).kind).toBe("declined");
    // The accept is served again, and a reload has no connection.
    acct.refuse = false;
    acct.doc = withAccept;
    wire.failReads = true;
    const keys = new Map<string, Uint8Array>();
    const reloaded = storeFor(b, server, acct, contacts, { wire, storage, keys });
    expect((await reloaded.adoption(vaultId)).kind).not.toBe("adopted");
    expect(keys.has(vaultId)).toBe(false);
  });

  it("an accept seen, then a decline recorded for the same add before its leave is stored: when the old accept is served back, a read from before the stored leave does not count", async () => {
    const server = new LogServer();
    const { b, vaultId, contacts } = await shared(server);
    const acct = new Account();
    const keys = new Map<string, Uint8Array>();
    const mine = storeFor(b, server, acct, contacts, { keys });
    await mine.refresh(vaultId);
    const accept = await otherDevice(server, b, vaultId, contacts, acct);
    server.caller = B;
    await accept();
    const accepted = acct.doc;
    expect(await mine.adoption(vaultId)).toEqual(waits(vaultId));
    // The account records a decline of the same add, and this store reads before the decline's leave is stored.
    const answer = accepted.accepted.get(vaultId)!;
    const declined = new Map(accepted.accepted);
    declined.set(vaultId, { ...answer, decision: "decline" });
    acct.doc = { ...accepted, accepted: declined };
    expect((await mine.adoption(vaultId)).kind).not.toBe("adopted");
    await mine.refresh(vaultId, null, null, true);
    await declineElsewhere(server, b, vaultId, contacts);
    // The older account state with the accept is served back: the read above began before the leave was stored.
    acct.doc = accepted;
    expect(await mine.adoption(vaultId)).toEqual(waits(vaultId));
    expect(keys.has(vaultId)).toBe(false);
  });

  it("the line for an accept that waits is its own", () => {
    expect(shareAnswerText({ kind: "accept_waits", vaultId: "v" })).toBe(SHARE_ACCEPT_WAITS);
  });
});
