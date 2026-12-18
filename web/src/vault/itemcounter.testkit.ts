// Support for the web tests of the per-item counter (store.item-counter.test.ts). A server that keeps old versions, as
// the real one does, and two browsers on it: Alice owns the shared vault "Family", Bob writes in it and holds an offline
// copy. The rig writes rows as a co-writer would (peerWrites), deletes them (peerDeletes) and plays what a server that
// keeps old versions can do with them: write an archived version back as the live row under a new rev (replay), with or
// without the conflict flag, an item deleted or not. A co-writer seals its rows here, with the counter the test chooses;
// nothing here asks the code under test to seal them, and every counter is read here, by the parse rule, from the opened
// envelope.
import "fake-indexeddb/auto";
import { expect } from "vitest";
import type { ItemDoc, Mutation, PushResponse, WireItem } from "../api/types";
import { adItem } from "../crypto/ad";
import { fromB64, fromUtf8, toB64, utf8 } from "../crypto/bytes";
import { open, seal } from "../crypto/envelope";
import { openAskGrace } from "./askanswer.testkit";
import { webAskGateOf } from "./askgate";
import { ALICE, BOB, browser, type Browser, contact, FakeSyncServer, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache, type VaultCache } from "./idbcache";
import { K, told as toldOf, type Told } from "./itemCounterSeam";
import type { VaultStore } from "./store";

/** The password of the version written at counter [n]. */
export const passwordAt = (n: number): string => `password at ${n}`;

/** The login the tests write at counter [n]: its password names the version. */
export const itemAt = (n: number, name = "Router"): ItemDoc => ({ type: "login", name, login: { username: "admin", password: passwordAt(n) } });

/** The password each of two browsers writes in an edit of its own. */
export const FIRST_PASSWORD = "the first browser's password";
export const SECOND_PASSWORD = "the second browser's password";

/**
 * [doc] as a writer's plaintext, with the counter written as the raw JSON token [token] at the top level (null: no
 * counter key at all). The token is written as given, so a test can seal what no honest client writes ("9", -1, 1.5).
 */
export function plaintextWithCounter(doc: ItemDoc, token: string | null): string {
  const rest = { ...(doc as unknown as Record<string, unknown>) };
  delete rest[K];
  const body = JSON.stringify(rest);
  return token === null ? body : `{"${K}":${token},${body.slice(1)}`;
}

/** An item envelope sealed by a co-writer who holds [key]: [doc] with the counter [token] (see {@link plaintextWithCounter}). */
export function sealWithCounter(key: Uint8Array, vaultId: string, itemId: string, doc: ItemDoc, token: string | null, formatVersion = 1): string {
  return toB64(seal(key, utf8(plaintextWithCounter(doc, token)), adItem(vaultId, itemId, formatVersion)));
}

/** The decrypted document of a sealed item envelope, opened here under [key], as JSON text. */
export function openedJson(key: Uint8Array, vaultId: string, itemId: string, formatVersion: number, blob: string): string {
  return fromUtf8(open(key, fromB64(blob), adItem(vaultId, itemId, formatVersion)));
}

/**
 * The counter a sealed item carries, opened here under [key] and read by the parse rule (a JSON number that is a whole
 * number from 0 to 2^53-1; anything else 0); null when the document has no counter key at all.
 */
export function counterIn(key: Uint8Array, vaultId: string, itemId: string, formatVersion: number, blob: string): number | null {
  const tree = JSON.parse(openedJson(key, vaultId, itemId, formatVersion, blob)) as Record<string, unknown>;
  if (!Object.prototype.hasOwnProperty.call(tree, K)) return null;
  const v = tree[K];
  return typeof v === "number" && Number.isSafeInteger(v) && v >= 0 ? v : 0;
}

/**
 * The fake server of fakesyncserver.testkit.ts, with every mutation a browser sends kept in [sent] (a re-send included),
 * and, while [grades] is on, puts graded as the real server grades them (spec 03 §5): a put over a live row whose rev is
 * not its base is applied, the stored row flagged, and the answer is `conflict` with the row it displaced. A put over a
 * deleted row brings the item back with no flag, as the server does today.
 */
export class CounterServer extends FakeSyncServer {
  sent: Mutation[] = [];
  grades = false;

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]): Promise<PushResponse> => {
      this.sent.push(...mutations);
      const before = new Map(mutations.map((m) => [m.mutationId, { fresh: !this.pushed.has(m.mutationId), prev: this.items.get(m.itemId) }]));
      const resp = await push(mutations);
      if (!this.grades) return resp;
      for (const r of resp.results) {
        const m = mutations.find((x) => x.mutationId === r.mutationId);
        const b = before.get(r.mutationId);
        if (m === undefined || b === undefined || !b.fresh || r.status !== "applied" || m.op !== "put") continue;
        const prev = b.prev;
        if (prev === undefined || prev.deleted || prev.rev === m.baseItemRev) continue;
        this.items.set(m.itemId, { ...this.items.get(m.itemId)!, conflict: true });
        r.status = "conflict";
        r.serverItem = { ...prev };
      }
      return resp;
    };
    return w;
  }
}

/** The rig: the server, Alice, Bob (with his offline copy, unless asked otherwise) and the shared vault. */
export class CounterRig {
  /** Ids of the rows the rig's own set-up wrote (Alice's first login): never a copy in these tests. */
  private readonly baseline: Set<string>;

  constructor(
    readonly server: CounterServer,
    readonly alice: Browser,
    public bob: Browser,
    readonly shared: string,
    readonly withCopy: boolean,
    public cache: VaultCache | undefined,
  ) {
    this.baseline = new Set(server.items.keys());
  }

  get personal(): string {
    return this.bob.profile.personalVaultId;
  }

  keyOf(vaultId: string): Uint8Array {
    if (vaultId === this.bob.profile.personalVaultId) return this.bob.profile.personalVk;
    if (vaultId === this.alice.profile.personalVaultId) return this.alice.profile.personalVk;
    const k = this.alice.account.logKeyRing().get(vaultId);
    if (k === undefined) throw new Error(`rig: no key for ${vaultId}`);
    return k;
  }

  private archive(itemId: string): void {
    const prev = this.server.items.get(itemId);
    if (prev === undefined || prev.deleted || !prev.blob) return;
    this.server.versions.set(itemId, [{ rev: prev.rev, blob: prev.blob, formatVersion: prev.formatVersion, archivedAt: this.server.rev + 1 }, ...(this.server.versions.get(itemId) ?? [])]);
  }

  private putRow(itemId: string, vaultId: string, blob: string, formatVersion: number, conflict: boolean): WireItem {
    this.archive(itemId);
    const prev = this.server.items.get(itemId);
    const rev = ++this.server.rev;
    const row: WireItem = { itemId, vaultId, rev, createdAt: prev?.createdAt ?? rev, updatedAt: rev, deleted: false, conflict, formatVersion, attachmentIds: [], blob };
    this.server.items.set(itemId, row);
    return row;
  }

  /** [doc] written by a co-writer as the live row of [itemId] at a new rev, sealed with the counter [k] (null: none). */
  peerWrites(itemId: string, doc: ItemDoc, k: number | null, conflict = false, vaultId = this.shared): WireItem {
    return this.peerWritesRaw(itemId, doc, k === null ? null : String(k), conflict, vaultId);
  }

  /** As {@link peerWrites}, with the counter written as the raw JSON token [token]. */
  peerWritesRaw(itemId: string, doc: ItemDoc, token: string | null, conflict = false, vaultId = this.shared): WireItem {
    return this.putRow(itemId, vaultId, sealWithCounter(this.keyOf(vaultId), vaultId, itemId, doc, token), 1, conflict);
  }

  /** A co-writer deleted [itemId]: its last version is archived, the row is a tombstone at a new rev. */
  peerDeletes(itemId: string): WireItem {
    this.archive(itemId);
    const prev = this.server.items.get(itemId)!;
    const rev = ++this.server.rev;
    const row: WireItem = { ...prev, rev, updatedAt: rev, deleted: true, conflict: false, attachmentIds: [], blob: null };
    this.server.items.set(itemId, row);
    return row;
  }

  /**
   * The server writes the archived version of [itemId] that carries the counter [k] back as the live row under a new rev
   * (the live version, when there is one, archived first), with the conflict flag [conflict]. A deleted item comes back
   * live this way too.
   */
  replay(itemId: string, k: number, conflict = false): WireItem {
    const vaultId = this.server.items.get(itemId)!.vaultId;
    const key = this.keyOf(vaultId);
    const old = (this.server.versions.get(itemId) ?? []).find((v) => counterIn(key, vaultId, itemId, v.formatVersion, v.blob) === k);
    if (old === undefined) throw new Error(`rig: the server keeps no version of ${itemId} at counter ${k}`);
    return this.putRow(itemId, vaultId, old.blob, old.formatVersion, conflict);
  }

  /** A row whose blob was sealed for another item, served as [itemId]'s row. */
  serveRaw(itemId: string, blob: string): WireItem {
    return this.putRow(itemId, this.shared, blob, 1, false);
  }

  /**
   * A new item in the shared vault, written by a co-writer at each counter of [counters] in turn; after each write every
   * browser of [by] syncs. Answers its id.
   */
  async itemSeenAt(counters: number[], opts: { by?: Browser[]; name?: string } = {}): Promise<string> {
    const x = crypto.randomUUID();
    for (const k of counters) {
      this.peerWrites(x, itemAt(k, opts.name), k);
      for (const b of opts.by ?? [this.bob]) await b.store.sync();
    }
    return x;
  }

  counterOfRow(row: WireItem): number | null {
    if (!row.blob) throw new Error("rig: a tombstone carries no counter");
    return counterIn(this.keyOf(row.vaultId), row.vaultId, row.itemId, row.formatVersion, row.blob);
  }

  counterOfPut(m: Mutation): number | null {
    if (m.item === undefined) throw new Error("rig: a delete carries no counter");
    return counterIn(this.keyOf(m.vaultId), m.vaultId, m.itemId, m.item.formatVersion, m.item.blob);
  }

  /** The counter of the envelope a browser holds for an item (its record's sealed envelope). */
  counterHeld(who: Browser, itemId: string): number | null {
    const it = who.store.get(itemId);
    if (it === undefined || it.sealed === undefined) throw new Error(`rig: ${itemId} is not held`);
    return counterIn(this.keyOf(it.vaultId), it.vaultId, it.itemId, it.formatVersion, it.sealed);
  }

  /** [row] opened whole here, as a member opens it. */
  openRow(row: WireItem): ItemDoc {
    return JSON.parse(openedJson(this.keyOf(row.vaultId), row.vaultId, row.itemId, row.formatVersion, row.blob!)) as ItemDoc;
  }

  /** [m]'s document opened whole here. */
  openPut(m: Mutation): ItemDoc {
    return JSON.parse(openedJson(this.keyOf(m.vaultId), m.vaultId, m.itemId, m.item!.formatVersion, m.item!.blob)) as ItemDoc;
  }

  /** Every put of [itemId] the server was sent, by either browser, in order. */
  putsOf(itemId: string): Mutation[] {
    return this.server.sent.filter((m) => m.itemId === itemId && m.op === "put");
  }

  /** The live rows of [vaultId] on the server. */
  liveRows(vaultId = this.shared): WireItem[] {
    return [...this.server.items.values()].filter((r) => !r.deleted && r.vaultId === vaultId);
  }

  /** The live rows of the shared vault other than [itemId] and the set-up's own: its conflict copies, in these tests. */
  copiesOf(itemId: string): WireItem[] {
    return this.liveRows().filter((r) => r.itemId !== itemId && !this.baseline.has(r.itemId));
  }

  /**
   * Bob's page loaded again: the same browser profile, with his offline copy (a new connection to the same IndexedDB)
   * when the rig keeps one, else with none (it starts from nothing and takes what the server holds).
   */
  async reload(): Promise<Browser> {
    const cache = this.withCopy ? await openVaultCache(BOB) : undefined;
    const again = await browser(this.server, this.bob.person, this.bob.contacts, { cache, again: this.bob.profile });
    expect(listed(again.store, this.shared), "rig: the reloaded page lists the shared vault again").toBe(true);
    expect(again.account.hasVault(this.shared), "rig: and holds its key again").toBe(true);
    this.bob = again;
    this.cache = cache;
    await openAskGrace(again.store);
    return again;
  }
}

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, as fakesyncserver.testkit.ts
 * `family` sets it up, on a {@link CounterServer} that keeps a trash and old versions. Bob keeps an offline copy unless
 * [withCopy] is false (the browser's default then: nothing at rest).
 */
export async function counterRig(opts: { withCopy?: boolean } = {}): Promise<CounterRig> {
  const withCopy = opts.withCopy ?? true;
  const server = new CounterServer();
  server.keepsTrash = true;
  const a = person(ALICE);
  const b = person(BOB);
  const cache = withCopy ? await openVaultCache(BOB) : undefined;
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache });
  const shared = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(shared, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, shared);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, shared)).toBe(true);
  // The ask before a show is not the subject here: each page's grace is opened through its real gate.
  await openAskGrace(alice.store);
  await openAskGrace(bob.store);
  return new CounterRig(server, alice, bob, shared, withCopy, cache);
}

/**
 * [who]'s store, checked to open now: its ask's grace is open (or the setting is off), so a read that finds nothing
 * means the item is not shown, never that the ask was closed. It throws otherwise.
 */
export function readable(who: Browser): VaultStore {
  const gate = webAskGateOf(who.store);
  if (gate === null || !gate.opensNow()) throw new Error("rig: the page's ask is closed; open its grace (openAskGrace) before a read");
  return who.store;
}

/** The password of [itemId] as [who] shows it whole (what a copy or a fill takes); undefined when it is not shown. */
export const passwordOf = (who: Browser, itemId: string): string | undefined => readable(who).openItem(itemId)?.doc.login?.password;

/** Whether [who] lists [itemId]. */
export const lists = (who: Browser, itemId: string): boolean => who.store.list().some((i) => i.itemId === itemId);

/** Every notice of the replayed-item kind [who] holds. */
export const toldBy = (who: Browser): Told[] => toldOf(who.store);

/** The kinds of every notice [who] holds. */
export const noticeKinds = (who: Browser): string[] => who.store.notices().map((n) => n.kind);

/** An edit of [itemId] as an editor makes one: the whole document [who] shows, changed by [change], saved to its vault. */
export async function edit(who: Browser, itemId: string, change: (doc: ItemDoc) => ItemDoc): Promise<void> {
  const it = readable(who).openItem(itemId);
  if (it === undefined) throw new Error(`rig: ${itemId} is not shown`);
  await who.store.save(itemId, change(it.doc), [], undefined, it.vaultId);
}

/** [doc] with its login's password set to [password]. */
export const withPassword = (doc: ItemDoc, password: string): ItemDoc => ({ ...doc, login: { ...doc.login, password } });
