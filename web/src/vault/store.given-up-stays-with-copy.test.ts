// When the page lets go of its offline copy while the copy stays on disk (a newer version of the app opening the copy in
// another tab, the browser closing the copy under the page, three commits of the copy that do not land, or the page's own
// demotion of the copy), what the copy keeps for the conflict copies stays in it, for the next page loaded over it.
// A newer version whose conflict copy was given up stays at rest under the id of its copy's mark, which still says given
// up: it is not carried into the page's memory, it is counted at rest once and not also as kept only in the page, a page
// loaded later over the copy holds it, and nothing of it is sent. A conflict copy still owed, whose put was taken but
// whose answer was lost, keeps its source and its mark, still put, in the copy left on disk: the page that let go sends
// nothing of it, and the page loaded later over the copy sends it once and says its line once.
import { forceCloseDatabase, IDBVersionChangeEvent } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ItemDoc, Mutation, PushResponse, WireItem } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { BASE_DOC, conflictFamily, type ConflictFamily, PASSPORT, refFor, reopenBob, settle, WINNING_DOC } from "./conflictfiles.testkit";
import { ALICE, BOB, browser, type Browser, contact, freshDb, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache, owedCopyRowsAtRest, type VaultCache, vaultDbName } from "./idbcache";
import { itemAt, passwordAt } from "./itemcounter.testkit";
import { CheckRig, CheckServer, triedOtherPuts, withPersistentStorage } from "./itemcountercheck.testkit";
import { KIND, OLDER_WON } from "./itemCounterSeam";
import { webStorage } from "./policywipe-held.testkit";
import { copiesGivenUpAtRest, copiesGivenUpOnlyInPage, givenUpIdsAtRestRead } from "./store";

/** The lines that an older version won, as the store logs each one it says. */
let linesSaid = 0;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  linesSaid = 0;
  vi.spyOn(console, "warn").mockImplementation((...a: unknown[]) => {
    if (typeof a[0] === "string" && a[0].endsWith(`(${OLDER_WON})`)) linesSaid++;
  });
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

/** The ways the page lets go of its offline copy while the copy stays on disk. */
type Road = "upgrading" | "forced" | "stuck" | "demoted";
const ROADS: readonly { road: Road; name: string }[] = [
  { road: "upgrading", name: "a newer version of the app opening the offline copy in another tab" },
  { road: "forced", name: "the browser closing the offline copy under the page" },
  { road: "stuck", name: "three commits of the offline copy not landing" },
  { road: "demoted", name: "the page demoting its offline copy" },
];

describe("a newer version whose conflict copy was given up, kept in the offline copy, when the page lets go of that copy and it stays on disk", () => {
  for (const { road, name } of ROADS) {
    it(`${name}: the version stays in the copy left on disk under its own mark, still given up, counted there once and not also as kept only in the page; a page loaded again over the copy holds it, and nothing of it is sent`, async () => {
      const { f, x, seen, peerWrites } = await givenUpAtRest();
      const before = await owedCopyRowsAtRest(BOB);
      const markIds = [...(before?.marks.keys() ?? [])];
      expect(markIds, "rig: one copy's mark at rest").toHaveLength(1);
      const markId = markIds[0]!;
      expect(before!.marks.get(markId)?.state, "rig: the mark says given up").toBe("given-up");
      expect([...before!.sources.keys()], "rig: the version is kept at rest under the mark's id").toContain(markId);
      expect(await copiesGivenUpAtRest(BOB), "rig: counted at rest once").toBe(1);
      const mark = markNow(f, seen, x);

      await letGo(f.bob, road, peerWrites);
      await settle(f.bob, 1);
      const onlyInPage = await copiesGivenUpOnlyInPage(f.bob.store); // read once the page's move out of the copy has ended
      const rows = await owedCopyRowsAtRest(BOB);
      expect(rows?.marks.get(markId)?.state, "the mark at rest still says given up").toBe("given-up");
      expect([...(rows?.sources.keys() ?? [])], "the version is still kept at rest under the mark's id").toContain(markId);
      expect(await givenUpIdsAtRestRead(BOB), "and reads there as the given-up version of that mark").toEqual([markId]);
      expect(await copiesGivenUpAtRest(BOB), "counted at rest once").toBe(1);
      expect(onlyInPage, "the page that let go of the copy does not also count it as kept only in the page").toBe(0);
      nothingSentSince(f, x, seen, mark, "the page that let go of the copy");

      f.bob.store.close(); // the tab closes
      const again = await reopenBob(f);
      await settle(again, 3);
      await again.store.sendOwedCopiesOnce();
      expect(heldVersion(again, x)?.notes, "the page loaded again over the copy holds the version").toBe("third");
      expect(await markStates(), "still marked given up").toEqual(["given-up"]);
      expect(await copiesGivenUpAtRest(BOB), "still counted at rest once").toBe(1);
      expect(await copiesGivenUpOnlyInPage(again.store), "and not as kept only in the page").toBe(0);
      nothingSentSince(f, x, seen, mark, "the page loaded again over the copy");
    });
  }
});

describe("a conflict copy still owed, its put taken and its answer lost, when the page lets go of the offline copy and it stays on disk", () => {
  for (const { road, name } of ROADS) {
    it(`${name}: its source and its mark, still put, stay in the copy left on disk; the page that let go sends nothing of it, and the page loaded again over the copy sends it once and says its line once`, async () => {
      const body = async (): Promise<void> => {
        const g = await swapRig();
        const x = await g.itemSeenAt([2, 3, 5]);
        const says = new Says(g.shared);
        const from = g.server.tried.length;
        g.server.losesAnswerFor = (m) => m.op === "put" && m.itemId !== x && m.baseItemRev === 0;
        g.replay(x, 3, true);
        await g.bob.store.sync().catch(() => undefined);
        says.look(g.bob);
        expect(sends(g, x, from).puts, "rig: the copy's put was taken, its answer lost").toBeGreaterThan(0);
        expect(await recordsAtRest(x), "rig: the copy keeps its source and its mark, still put").toEqual({ source: true, marks: ["put"] });
        const others = new Set<string>(); // the rows written so that each pull on the stuck road has one to commit: not copies
        const write = (k: number): void => {
          const other = crypto.randomUUID();
          others.add(other);
          g.peerWrites(other, itemAt(k, "Printer"), 1);
        };
        await letGo(g.bob, road, write, () => says.look(g.bob));
        g.server.losesAnswerFor = null;
        const afterLetGo = g.server.tried.length;
        await g.bob.store.sync().catch(() => undefined);
        says.look(g.bob);
        await g.bob.store.sync().catch(() => undefined);
        says.look(g.bob);
        expect(await recordsAtRest(x), "the copy left on disk still keeps the source and its mark, still put").toEqual({ source: true, marks: ["put"] });
        expect(sends(g, x, afterLetGo).puts, "the page that let go of the copy sends nothing of it").toBe(0);
        const atReload = g.server.tried.length;
        lock(g);
        const again = await g.reload();
        says.look(again);
        await again.store.sync();
        says.look(again);
        await again.store.sync();
        says.look(again);
        expect(sends(g, x, atReload), "the page loaded again sends the copy once, under one id and one change id").toEqual({ puts: 1, copyIds: 1, changeIds: 1 });
        expect(says.count(), "the line is said once, over both pages").toEqual(ONCE);
        expect(passwordsOf(g, x, others), "one copy, of the newer version").toEqual([passwordAt(5)]);
      };
      if (road === "stuck") await body();
      else await withPersistentStorage(body);
    });
  }
});

/** The offline copy [page] uses. */
const copyOf = (page: Browser): VaultCache => (page.store as unknown as { cache: VaultCache }).cache;
/** The connection of the offline copy [page] uses. */
const connectionOf = (page: Browser): IDBDatabase => (copyOf(page) as unknown as { db: IDBDatabase }).db;

/**
 * [page] lets go of its offline copy by [road], while the copy stays on disk. On the stuck road, [write] puts a row on the
 * server before each of three syncs, so that each pull has one to commit, and [look] runs after each of those syncs.
 */
async function letGo(page: Browser, road: Road, write: (k: number) => void, look: () => void = () => undefined): Promise<void> {
  if (road === "upgrading") {
    // Another tab opens the copy at a newer version: this connection is told so, and closes. The copy is kept as it is,
    // so a page loaded later opens it again.
    const db = connectionOf(page);
    db.dispatchEvent(new IDBVersionChangeEvent("versionchange", { oldVersion: db.version, newVersion: db.version + 1 }) as unknown as Event);
  } else if (road === "forced") {
    forceCloseDatabase(connectionOf(page) as unknown as Parameters<typeof forceCloseDatabase>[0]);
  } else if (road === "demoted") {
    page.store.demoteCache();
  } else {
    const stuck = vi.spyOn(copyOf(page), "cursor").mockRejectedValue(new Error("the copy's reads fail")); // no commit lands from here
    try {
      for (const k of [1, 2, 3]) {
        write(k);
        await page.store.sync().catch(() => undefined);
        look();
      }
    } finally {
      stuck.mockRestore();
    }
    expect(page.store.cacheDemoted, "rig: the page let go of its offline copy").toBe(true);
  }
  for (let i = 0; i < 100 && page.store.cacheDurable; i++) await new Promise<void>((r) => setTimeout(r, 0));
  expect(page.store.cacheDurable, "rig: the page runs without its offline copy").toBe(false);
}

/** What the server saw of the copy after the rig was set: the copy puts it refused, and where its trail stood. */
interface Seen {
  copyPuts: number;
  trailAt: number;
}

/**
 * The family's item with one file: Alice saves it, Bob takes it and saves two newer versions of it, each naming the same
 * file; then the server, restored from a backup, serves the first version again as the live row with the conflict flag
 * and keeps no history of the newer ones. Bob's browser, with its offline copy, holds the newer version and owes the
 * copy; every put of a new item in the vault (the copy) is refused for good and counted, so the copy is given up and the
 * version is kept in the offline copy, its mark saying given up. [peerWrites] serves a login of Alice's again at a new
 * revision, so that Bob's next pull has one row to commit: not a copy.
 */
async function givenUpAtRest(): Promise<{ f: ConflictFamily; x: string; seen: Seen; peerWrites: () => void }> {
  const f = await conflictFamily({ durable: true });
  const ref = refFor(PASSPORT);
  await f.alice.store.save(null, { ...BASE_DOC, attachments: [ref] }, [{ id: ref.id, data: PASSPORT.bytes() }], undefined, f.vaultId);
  const x = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
  await f.bob.store.sync();
  expect(f.bob.store.get(x), "rig: Bob's browser holds the item").toBeDefined();
  await f.bob.store.save(x, { ...WINNING_DOC, attachments: [ref], notes: "second" }, [], undefined, f.vaultId);
  await f.bob.store.save(x, { ...WINNING_DOC, attachments: [ref], notes: "third" }, [], undefined, f.vaultId);
  await f.alice.store.save(null, { type: "login", name: "Printer", login: { username: "p", password: "printer" } }, [], undefined, f.vaultId);
  const printer = f.alice.store.list().find((i) => i.doc.name === "Printer")!.itemId;
  const live = f.server.items.get(x)!;
  const kept = f.server.versions.get(x) ?? [];
  const first = kept.reduce((a, b) => (b.rev < a.rev ? b : a));
  const rev = ++f.server.rev;
  f.server.versions.set(x, []);
  f.server.items.set(x, { ...live, rev, updatedAt: rev, conflict: true, formatVersion: first.formatVersion, blob: first.blob, attachmentIds: [ref.id] });
  f.server.keepsTrash = true;
  const seen: Seen = { copyPuts: 0, trailAt: f.server.trail.length };
  f.server.refuseRowFor = (m) => {
    if (m.op !== "put" || m.itemId === x || m.baseItemRev !== 0) return null;
    seen.copyPuts++;
    return "item_attachment_quota";
  };
  await settle(f.bob);
  expect(seen.copyPuts, "rig: the copy's put was refused").toBeGreaterThan(0);
  expect(await markStates(), "rig: the mark at rest says given up").toEqual(["given-up"]);
  expect(heldVersion(f.bob, x)?.notes, "rig: the newer version stays held").toBe("third");
  const peerWrites = (): void => {
    const row = f.server.items.get(printer)!;
    const at = ++f.server.rev;
    f.server.items.set(printer, { ...row, rev: at, updatedAt: at });
  };
  return { f, x, seen, peerWrites };
}

/** The version [b] holds as the source of the copy it owes for [x], opened; null where none is held. */
function heldVersion(b: Browser, x: string): ItemDoc | null {
  const s = b.store.copySourceOf(x);
  if (s === null) return null;
  return b.account.decryptItem({ itemId: s.itemId, vaultId: s.vaultId, rev: 0, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: s.formatVersion, attachmentIds: [], blob: s.blob });
}

/** The marks of the owed copies at rest in Bob's copy, by state. */
async function markStates(): Promise<string[]> {
  const rows = await owedCopyRowsAtRest(BOB);
  return [...(rows?.marks.values() ?? [])].map((m) => m.state);
}

/** Where the server stood: the copy puts it refused, its trail, and the item's flag. */
const markNow = (f: ConflictFamily, seen: Seen, x: string) => ({ copyPuts: seen.copyPuts, trail: f.server.trail.length, flag: f.server.items.get(x)!.conflict });

/** Nothing of the copy left the browser since [mark]: no copy put, no upload, and no put of the item (its flag's clear). */
function nothingSentSince(f: ConflictFamily, x: string, seen: Seen, mark: { copyPuts: number; trail: number; flag: boolean }, why: string): void {
  expect(seen.copyPuts, `no put of the copy (${why})`).toBe(mark.copyPuts);
  expect(f.server.trail.slice(mark.trail).filter((t) => t.startsWith("upload:") || t.startsWith(`put:${x}:`)), `no upload and no clear of the flag (${why})`).toEqual([]);
  expect(f.server.items.get(x)!.conflict, `the item's flag is as it was (${why})`).toBe(mark.flag);
}

/** The check server, whose push is stored and its answer lost while [losesAnswerFor] answers true for one of its mutations. */
class SwapServer extends CheckServer {
  losesAnswerFor: ((m: Mutation) => boolean) | null = null;

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]): Promise<PushResponse> => {
      const resp = await push(mutations);
      const loses = this.losesAnswerFor;
      if (loses !== null && mutations.some((m) => loses(m))) throw new TypeError("Failed to fetch");
      return resp;
    };
    return w;
  }
}

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, on a {@link SwapServer} that
 * grades puts as the server does. Bob keeps an offline copy.
 */
async function swapRig(): Promise<CheckRig & { server: SwapServer }> {
  const server = new SwapServer();
  server.keepsTrash = true;
  server.grades = true; // a put over a live row is answered as the server answers one: a conflict, the put kept
  const a = person(ALICE);
  const b = person(BOB);
  const cache = await openVaultCache(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache });
  const shared = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(shared, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, shared);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind, "rig: Bob accepts the vault").toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, shared), "rig: Bob lists the vault").toBe(true);
  // The ask before a show is not the subject here: each page's grace is opened through its real gate.
  await openAskGrace(alice.store);
  await openAskGrace(bob.store);
  return new CheckRig(server, alice, bob, shared, true, cache) as CheckRig & { server: SwapServer };
}

const ONCE = { notices: 1, lines: 1 };

/** Each page's notices, told apart from another page's that may carry the same id. */
const pageTags = new WeakMap<object, string>();

/**
 * The lines that an older version won, said in [vaultId] by any page over time: the notices of that line, by page and
 * id, read after each step ({@link look}), and the lines the store logs as it says each one.
 */
class Says {
  private readonly seen = new Set<string>();
  constructor(private readonly vaultId: string) {}

  look(page: Browser): void {
    let tag = pageTags.get(page.store);
    if (tag === undefined) {
      tag = crypto.randomUUID();
      pageTags.set(page.store, tag);
    }
    for (const n of page.store.notices()) if (n.kind === KIND && n.reason === OLDER_WON && n.vaultId === this.vaultId) this.seen.add(`${tag} ${n.id}`);
  }

  count(): { notices: number; lines: number } {
    return { notices: this.seen.size, lines: linesSaid };
  }
}

/** Bob's tab closes: the store lets go of its offline copy, which stays. */
function lock(g: CheckRig): void {
  g.bob.store.close();
  g.cache?.close();
}

/** The passwords of [x]'s copies on the server (the live rows of the vault other than [x], the rig's own and [apart]). */
const passwordsOf = (g: CheckRig, x: string, apart: ReadonlySet<string> = new Set()): (string | null)[] =>
  g
    .copiesOf(x)
    .filter((r) => !apart.has(r.itemId))
    .map((r) => passwordOfRow(g, r));

/** The password of [row], opened here; null where there is no live row. */
const passwordOfRow = (g: CheckRig, row: WireItem | undefined): string | null => (row === undefined || row.deleted ? null : (g.openRow(row).login?.password ?? null));

/**
 * The new copies' puts (of an item other than [x], at base 0) the server was asked to take from index [from] of its
 * tried list on, answered or not: how many, under how many ids and how many change ids.
 */
function sends(g: CheckRig, x: string, from: number): { puts: number; copyIds: number; changeIds: number } {
  const puts = triedOtherPuts(g.server, x, from).filter((m) => m.baseItemRev === 0);
  return { puts: puts.length, copyIds: new Set(puts.map((m) => m.itemId)).size, changeIds: new Set(puts.map((m) => m.mutationId)).size };
}

/**
 * Whether Bob's offline copy keeps the source of a copy owed for [x] at rest (one row for each version, whatever its key),
 * and the states of the marks of its copies, exactly as they are. Read with a connection of its own, as another tab
 * would; only where the copy is still on disk.
 */
async function recordsAtRest(x: string): Promise<{ source: boolean; marks: unknown[] }> {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const r = (globalThis as { indexedDB: IDBFactory }).indexedDB.open(vaultDbName(BOB));
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
  try {
    const rows = await new Promise<{ key: string; value: unknown }[]>((resolve, reject) => {
      const r = db.transaction("kv", "readonly").objectStore("kv").getAll();
      r.onsuccess = () => resolve(r.result as { key: string; value: unknown }[]);
      r.onerror = () => reject(r.error);
    });
    const source = rows.some((row) => row.key.startsWith("item.copysource.") && (row.value as { itemId?: unknown } | null)?.itemId === x);
    const marks = rows
      .filter((row) => row.key.startsWith("item.copyput.") && (row.value as { itemId?: unknown } | null)?.itemId === x)
      .map((row) => (row.value as { state?: unknown }).state);
    return { source, marks };
  } finally {
    db.close();
  }
}
