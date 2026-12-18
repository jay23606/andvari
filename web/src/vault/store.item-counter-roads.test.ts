// The per-item counter on three roads of the web store where an older version could still replace a newer one: the
// conflict copy owed for an item whose own name ends with the conflict mark, the one attempt to send what waits before
// the offline copy is wiped (a server's rule, or the person turning the copy off), and a save over a flagged row in a
// browser that cannot keep a change at rest. Each runs the real store and the real roads against the counter rig.
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { Mutation, PushResponse, WireItem } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { applyOrgOfflineCachePolicy, turnOwnOfflineCopyOff } from "../ui/session";
import { openAskGrace } from "./askanswer.testkit";
import { ALICE, BOB, browser, type Browser, commitsFail, contact, freshDb, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache, readWaiting, readWaitingFlagged, vaultDbName } from "./idbcache";
import { counterIn, counterRig, edit, itemAt, passwordAt, passwordOf, SECOND_PASSWORD, toldBy, withPassword } from "./itemcounter.testkit";
import { CheckRig, CheckServer, checkRig, kvValueAt, notesOf, putKvAt, triedOtherPuts, triedPutsOf, withPersistentStorage } from "./itemcountercheck.testkit";
import { OLDER_WON } from "./itemCounterSeam";
import { webStorage } from "./policywipe-held.testkit";
import { senderForCopy, sendWaitingOnce } from "./policywipe";
import { conflictCopyId, OfflineNotSavedError } from "./store";

/** The name of a conflict copy the person kept and went on using. */
const KEPT_COPY = "Router (conflict 2026-11-02)";
const BOBS_CHANGE = "bob's change";
/** A tab that holds Bob's session. */
const CLIENT = { getTokens: () => ({}), boundUserId: BOB as string | null };
const everyVault = (): boolean => true;
/** The password Bob saves over the item in the tests of a put answered as bringing a deleted item back. */
const NEWER = "bob's newer password";
const sleep = (ms: number): Promise<void> => new Promise((r) => setTimeout(r, ms));

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("the conflict copy owed from the version held here", () => {
  it("an item whose own name ends with the conflict mark, served flagged below the mark: the newer version held here is kept as a copy and said", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5], { name: KEPT_COPY });
    g.replay(x, 3, true);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "the flagged row is the item").toBe(passwordAt(3));
    expect(
      g.copiesOf(x).map((r) => g.openRow(r).login?.password),
      "nothing is lost: the newer version is a copy",
    ).toEqual([passwordAt(5)]);
    expect(toldBy(g.bob), "and it is said").toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: KEPT_COPY }]);
    expect(g.bob.store.copySourceOf(x), "nothing is owed any more").toBeNull();
  });

  it("a flagged row of such an item that this browser holds nothing newer of is the item, and no copy of it is made", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3], { name: KEPT_COPY });
    g.peerWrites(x, itemAt(5, KEPT_COPY), 5, true);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x)).toBe(passwordAt(5));
    expect(g.copiesOf(x), "a copy of a conflict copy would only repeat the row's own text").toEqual([]);
    expect(toldBy(g.bob)).toEqual([]);
    expect(g.server.items.get(x)?.conflict, "the flag is cleared").toBe(false);
  });

  for (const bringsBack of [true, false]) {
    it(
      bringsBack
        ? "a put over an item deleted elsewhere, answered as bringing it back, then an older version served flagged at that rev: the newer version held here is kept as a copy and said"
        : "the same with the put taken as it is (the rig's control): the newer version held here is kept as a copy and said",
      async () => {
        const g = await rigOn(new BringsBackServer());
        const x = await g.itemSeenAt([3], { by: [g.bob, g.alice] });
        if (bringsBack) {
          g.peerDeletes(x); // deleted elsewhere; Bob has not pulled since
          await g.alice.store.sync();
        }
        g.server.bringsBack = bringsBack;
        await edit(g.bob, x, (d) => withPassword(d, NEWER));
        g.server.bringsBack = false;
        expect(passwordOf(g.bob, x), "rig: Bob holds his own newer version").toBe(NEWER);
        expect(g.bob.store.notices().filter((n) => n.kind === "item-brought-back").length, "rig: the answer said the item came back").toBe(bringsBack ? 1 : 0);
        // The server serves its archived version at counter 3 under the rev of Bob's own put, flagged.
        const live = g.server.items.get(x)!;
        const v3 = (g.server.versions.get(x) ?? []).find((v) => counterIn(g.keyOf(g.shared), g.shared, x, v.formatVersion, v.blob) === 3);
        expect(v3, "rig: the server keeps the version at 3").toBeDefined();
        g.server.items.set(x, { ...live, blob: v3!.blob, formatVersion: v3!.formatVersion, conflict: true });
        await g.bob.store.sync();
        expect(g.copiesOf(x).map((r) => g.openRow(r).login?.password), "nothing is lost: the newer version is a copy").toEqual([NEWER]);
        expect(toldBy(g.bob), "and it is said").toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: "Router" }]);
        expect(g.bob.store.copySourceOf(x), "nothing is owed any more").toBeNull();
      },
    );
  }

  it("a second older version served flagged while the copy's own put had no answer: the first newer version held stays the copy's source, and the copy holds it", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([2, 3, 5]);
    g.replay(x, 3, true);
    g.server.noAnswerFor = (m) => m.itemId !== x; // the copy's own put gets no answer, once
    await g.bob.store.sync().catch(() => undefined);
    g.server.noAnswerFor = null;
    const source = g.bob.store.copySourceOf(x);
    const sourcePassword = source === null ? null : g.openRow({ ...g.server.items.get(x)!, blob: source.blob, formatVersion: source.formatVersion }).login?.password;
    expect(sourcePassword, "rig: the newer version held (5) waits as the copy's source").toBe(passwordAt(5));
    expect(g.copiesOf(x), "rig: no copy was taken yet").toEqual([]);
    g.replay(x, 2, true);
    await g.bob.store.sync().catch(() => undefined);
    await g.bob.store.sync().catch(() => undefined);
    expect(g.copiesOf(x).map((r) => g.openRow(r).login?.password), "nothing is lost: the newer version is the copy").toEqual([passwordAt(5)]);
    expect(toldBy(g.bob), "and the notice that says so is said once").toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: "Router" }]);
    expect(g.bob.store.copySourceOf(x), "nothing is owed any more").toBeNull();
  });

  it("the copy's own put taken but the flag's clear unanswered, then an even older version served flagged: one copy, of the newer version, none of the older content, and the source kept until the clear is taken", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([2, 3, 5]);
    g.replay(x, 3, true);
    const before = g.server.tried.length;
    const older = (m: Mutation): boolean => [passwordAt(2), passwordAt(3)].includes(g.openPut(m).login?.password ?? "");
    g.server.noAnswerFor = (m) => m.itemId === x; // the flag's clear, a put of the item itself, gets no answer
    await g.bob.store.sync().catch(() => undefined);
    expect(g.copiesOf(x).map((r) => g.openRow(r).login?.password), "rig: the copy of the newer version was taken").toEqual([passwordAt(5)]);
    expect(g.server.items.get(x)!.conflict, "rig: the flag stays on the server").toBe(true);
    g.replay(x, 2, true);
    await g.bob.store.sync().catch(() => undefined);
    expect(passwordOf(g.bob, x), "rig: the even older flagged row is the item").toBe(passwordAt(2));
    expect(g.copiesOf(x).map((r) => g.openRow(r).login?.password), "one copy, of the newer version").toEqual([passwordAt(5)]);
    expect(triedOtherPuts(g.server, x, before).filter(older), "no copy of the older content is sent").toEqual([]);
    expect(sourcePasswordOf(g, x), "the source is kept while the flag's clear has had no answer").toBe(passwordAt(5));
    expect(await sourcePasswordAtRest(g, x), "at rest too").toBe(passwordAt(5));
    g.server.noAnswerFor = null;
    await g.bob.store.sync();
    expect(g.server.items.get(x)!.conflict, "the flag is cleared").toBe(false);
    expect(g.copiesOf(x).map((r) => g.openRow(r).login?.password), "still the one copy").toEqual([passwordAt(5)]);
    expect(toldBy(g.bob), "said once").toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: "Router" }]);
    expect(g.bob.store.copySourceOf(x), "the source goes once the clear is taken").toBeNull();
    expect(await sourcesAtRest(x), "at rest too").toEqual([]);
  });

  // The copy is owed whatever becomes of the item: it is made from the newer version kept here, also once the item is
  // deleted, whoever deleted it.
  for (const deletion of ["on this browser", "by a co-writer", "by a tombstone the server serves"] as const) {
    it(`the copy's own put had no answer, then the item was deleted ${deletion}: the newer version held is still kept as a copy, said once, and nothing is owed any more`, async () => {
      const g = await checkRig();
      const x = await g.itemSeenAt([2, 3, 5], { by: deletion === "by a co-writer" ? [g.bob, g.alice] : [g.bob] });
      g.replay(x, 3, true);
      g.server.noAnswerFor = (m) => m.itemId !== x; // the copy's own put gets no answer, once
      await g.bob.store.sync().catch(() => undefined);
      g.server.noAnswerFor = null;
      expect(sourcePasswordOf(g, x), "rig: the newer version held (5) waits as the copy's source").toBe(passwordAt(5));
      expect(g.copiesOf(x), "rig: no copy was taken yet").toEqual([]);
      if (deletion === "on this browser") await g.bob.store.remove(x);
      else if (deletion === "by a co-writer") await g.alice.store.remove(x);
      else g.peerDeletes(x);
      await g.bob.store.sync();
      await g.bob.store.sync();
      expect(g.server.items.get(x)?.deleted, "rig: the item stands deleted").toBe(true);
      expect(g.copiesOf(x).map((r) => g.openRow(r).login?.password), "nothing is lost: the newer version is a copy").toEqual([passwordAt(5)]);
      expect(toldBy(g.bob), "and it is said once").toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: null }]);
      expect(g.bob.store.copySourceOf(x), "nothing is owed any more").toBeNull();
      expect(await sourcesAtRest(x), "at rest either").toEqual([]);
    });
  }

  it("a deletion here taken while the pull that set the copy's source still runs, then the page closed before that pull committed: the newer version is at rest as the source, and is kept as a copy after a reload", async () => {
    const g = await rigOn(new HookedServer());
    const x = await g.itemSeenAt([2, 3, 5]);
    g.replay(x, 3, true);
    lock(g);
    const first = await loadWithoutSync(g, { fail: true }); // no commit of this page lands: it is closed before one does
    g.server.noAnswerFor = (m) => m.itemId !== x; // the copy's own put gets no answer
    let copySent: () => void = () => {};
    const atCopy = new Promise<void>((r) => (copySent = r));
    let release: () => void = () => {};
    const released = new Promise<void>((r) => (release = r));
    g.server.before = async (mutations) => {
      if (!mutations.some((m) => m.op === "put" && m.itemId !== x)) return;
      copySent();
      await released; // the pull waits here: the answer's rows applied, its commit not made
    };
    let deleted: () => void = () => {};
    const deletionTaken = new Promise<void>((r) => (deleted = r));
    g.server.after = (mutations) => {
      if (mutations.some((m) => m.op === "delete" && m.itemId === x)) deleted();
    };
    const pulling = first.store.sync().catch(() => undefined);
    await atCopy;
    const removing = first.store.remove(x);
    await deletionTaken;
    release();
    await pulling;
    await removing;
    g.server.before = null;
    g.server.after = null;
    g.server.noAnswerFor = null;
    expect(g.server.items.get(x)?.deleted, "rig: the deletion was taken").toBe(true);
    expect(g.copiesOf(x), "rig: no copy was taken yet").toEqual([]);
    expect(await sourcePasswordAtRest(g, x), "the newer version is at rest as the copy's source, with the deletion").toBe(passwordAt(5));
    lock(g); // the page is closed: no commit of it landed
    const second = await g.reload();
    await second.store.sync();
    expect(g.copiesOf(x).map((r) => g.openRow(r).login?.password), "nothing is lost: the newer version is a copy").toEqual([passwordAt(5)]);
    expect([...toldBy(first), ...toldBy(second)], "and it is said once").toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: null }]);
    expect(second.store.copySourceOf(x), "nothing is owed any more").toBeNull();
    expect(await sourcesAtRest(x), "at rest either").toEqual([]);
  });
});

describe("a parked row judged again at a load", () => {
  it("an older flagged row judged at a load while the newer version is held: the row, the source it sets and the parked row's removal reach rest together, so a page closed before its first sync still keeps the newer version as a copy", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const row = g.replay(x, 3, true); // the server's row: its archived 3, flagged; Bob has not pulled it
    await putKvAt(BOB, `item.unjudged.${x}`, row); // the same row, parked at rest as a load reads it
    lock(g);
    const first = await loadWithoutSync(g);
    expect(passwordOf(first, x), "rig: the load judged the parked row, and the flagged row is the item").toBe(passwordAt(3));
    expect(await passwordAtRest(g, x), "the older row is at rest").toBe(passwordAt(3));
    expect(await sourcePasswordAtRest(g, x), "with the newer version it displaced, as the copy's source").toBe(passwordAt(5));
    expect(await kvValueAt(BOB, `item.unjudged.${x}`), "and the parked row is gone").toBeUndefined();
    lock(g); // the page is closed before its first sync
    const second = await g.reload();
    expect(g.copiesOf(x).map((r) => g.openRow(r).login?.password), "nothing is lost: the newer version is a copy").toEqual([passwordAt(5)]);
    expect([...toldBy(first), ...toldBy(second)], "and it is said once").toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: "Router" }]);
    expect(second.store.copySourceOf(x), "nothing is owed any more").toBeNull();
    expect(await sourcesAtRest(x), "at rest either").toEqual([]);
  });

  it("a load whose one write does not land leaves the offline copy as it was: the row stays parked, the next load judges it again, and the newer version is kept as a copy", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const row = g.replay(x, 3, true);
    await putKvAt(BOB, `item.unjudged.${x}`, row);
    lock(g);
    const first = await loadWithoutSync(g, { fail: true }); // the page closes at its first write
    expect(await passwordAtRest(g, x), "the newer version is still the row at rest").toBe(passwordAt(5));
    expect(await kvValueAt(BOB, `item.unjudged.${x}`), "the row is still parked").toBeDefined();
    expect(await sourcePasswordAtRest(g, x), "and no source was written without the row").toBeNull();
    lock(g);
    const second = await g.reload();
    expect(passwordOf(second, x), "rig: the flagged row is the item").toBe(passwordAt(3));
    expect(g.copiesOf(x).map((r) => g.openRow(r).login?.password), "nothing is lost: the newer version is a copy").toEqual([passwordAt(5)]);
    expect([...toldBy(first), ...toldBy(second)], "and it is said once").toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: "Router" }]);
    expect(second.store.copySourceOf(x), "nothing is owed any more").toBeNull();
  });

  it("a load whose one write does not land, then the item deleted here and the page closed before a commit: the newer version reaches rest as the copy's source with the deletion, and is kept as a copy after a reload", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const row = g.replay(x, 3, true);
    await putKvAt(BOB, `item.unjudged.${x}`, row);
    lock(g);
    const commits = { fail: true };
    const first = await loadWithoutSync(g, commits); // no commit of this page lands; the page stays open
    expect(passwordOf(first, x), "rig: the load judged the parked row, and the flagged row is the item").toBe(passwordAt(3));
    expect(await sourcePasswordAtRest(g, x), "rig: no source is at rest yet").toBeNull();
    g.server.noAnswerFor = (m) => m.itemId !== x; // the copy's own put gets no answer
    await first.store.remove(x);
    g.server.noAnswerFor = null;
    expect(g.server.items.get(x)?.deleted, "rig: the deletion was taken").toBe(true);
    expect(g.copiesOf(x), "rig: no copy was taken yet").toEqual([]);
    expect(await sourcePasswordAtRest(g, x), "the newer version is at rest as the copy's source, with the deletion").toBe(passwordAt(5));
    lock(g); // the page is closed before any commit landed
    const second = await g.reload();
    await second.store.sync();
    expect(g.copiesOf(x).map((r) => g.openRow(r).login?.password), "nothing is lost: the newer version is a copy").toEqual([passwordAt(5)]);
    expect([...toldBy(first), ...toldBy(second)], "and it is said once").toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: null }]);
    expect(second.store.copySourceOf(x), "nothing is owed any more").toBeNull();
    expect(await sourcesAtRest(x), "at rest either").toEqual([]);
  });
});

/** The password of the newer version Bob keeps as the source of the copy owed for [x]; null where none is kept. */
function sourcePasswordOf(g: CheckRig, x: string): string | null {
  const s = g.bob.store.copySourceOf(x);
  return s === null ? null : (g.openRow({ ...g.server.items.get(x)!, deleted: false, blob: s.blob, formatVersion: s.formatVersion }).login?.password ?? null);
}

/** [itemId]'s row in the items store of Bob's offline copy, exactly as it is at rest (undefined: none). */
async function rowAtRest(itemId: string): Promise<WireItem | undefined> {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const r = (globalThis as { indexedDB: IDBFactory }).indexedDB.open(vaultDbName(BOB));
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
  try {
    return await new Promise<WireItem | undefined>((resolve, reject) => {
      const r = db.transaction("items", "readonly").objectStore("items").get(itemId);
      r.onsuccess = () => resolve(r.result as WireItem | undefined);
      r.onerror = () => reject(r.error);
    });
  } finally {
    db.close();
  }
}

/** The password of [x]'s live row in Bob's offline copy, as it is at rest; null where none is kept. */
async function passwordAtRest(g: CheckRig, x: string): Promise<string | null> {
  const row = await rowAtRest(x);
  return row === undefined || row.deleted || typeof row.blob !== "string" ? null : (g.openRow(row).login?.password ?? null);
}

/** The password of the source of the copy owed for [x], as Bob's offline copy keeps it at rest (one version); null where none is. */
async function sourcePasswordAtRest(g: CheckRig, x: string): Promise<string | null> {
  const sources = (await sourcesAtRest(x)) as WireItem[];
  expect(sources.length, "at most one version of the item is kept at rest here").toBeLessThanOrEqual(1);
  return sources[0] === undefined ? null : (g.openRow(sources[0]).login?.password ?? null);
}

/**
 * The sources at rest in Bob's offline copy of the copies owed from versions of [x], exactly as they are (none: an empty
 * list), one row for each version. Read with a connection of its own, as another tab would.
 */
async function sourcesAtRest(x: string): Promise<unknown[]> {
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
    return rows.filter((row) => row.key.startsWith("item.copysource.") && (row.value as { itemId?: unknown } | null)?.itemId === x).map((row) => row.value);
  } finally {
    db.close();
  }
}

/**
 * Bob's page loaded again from his offline copy without its first sync, as [g.bob]. [closing]: the copy's commits fail
 * while it holds (the page closes at its first write).
 */
async function loadWithoutSync(g: CheckRig, closing?: { fail: boolean }): Promise<Browser> {
  const cache = await openVaultCache(BOB);
  const again = await browser(g.server, g.bob.person, g.bob.contacts, { cache: closing === undefined ? cache : commitsFail(cache, closing), again: g.bob.profile, sync: false });
  expect(again.account.hasVault(g.shared), "rig: the page loaded again holds the shared vault's key").toBe(true);
  g.bob = again;
  g.cache = cache;
  await openAskGrace(again.store);
  return again;
}

/**
 * The check server, answering a put over a deleted row as a server answers it that brings the item back, while
 * [bringsBack] is set: the item comes back (stored unflagged), and the answer is `conflict` with the deletion's mark.
 */
class BringsBackServer extends CheckServer {
  bringsBack = false;

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]): Promise<PushResponse> => {
      const prev = new Map(mutations.map((m) => [m.mutationId, this.items.get(m.itemId)]));
      const resp = await push(mutations);
      if (!this.bringsBack) return resp;
      for (const r of resp.results) {
        const m = mutations.find((x) => x.mutationId === r.mutationId);
        const p = prev.get(r.mutationId);
        if (m?.op === "put" && p?.deleted === true && r.status === "applied") {
          r.status = "conflict";
          r.serverItem = { ...p };
        }
      }
      return resp;
    };
    return w;
  }
}

/**
 * The check server, with a hook on each push: [before] is asked first, before anything of the push is stored, and may
 * wait; [after] is told once the push was answered.
 */
class HookedServer extends CheckServer {
  before: ((mutations: Mutation[]) => Promise<void>) | null = null;
  after: ((mutations: Mutation[]) => void) | null = null;

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]): Promise<PushResponse> => {
      await this.before?.(mutations);
      const resp = await push(mutations);
      this.after?.(mutations);
      return resp;
    };
    return w;
  }
}

/** The check rig's two browsers and shared vault, set up as checkRig sets them up, on [server]. */
async function rigOn<S extends CheckServer>(server: S): Promise<CheckRig & { server: S }> {
  server.keepsTrash = true;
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
  return new CheckRig(server, alice, bob, shared, true, cache) as CheckRig & { server: S };
}

/**
 * Bob's edit over a flagged row waits on the device while the item's archived versions cannot be read: the server holds
 * the row flagged at 2, its archived versions reach 5, and Alice's browser holds 5. Answers the waiting put, sealed at 3.
 * Runs in a browser that keeps changes at rest ({@link withPersistentStorage}).
 */
async function waitingEditOverFlaggedRow(): Promise<{ g: CheckRig; x: string; put: Mutation }> {
  const g = await checkRig();
  const x = await g.itemSeenAt([1], { by: [g.bob, g.alice] });
  for (const k of [2, 3, 4, 5]) g.peerWrites(x, itemAt(k), k);
  await g.alice.store.sync();
  const flagged = g.peerWrites(x, withPassword(itemAt(1), SECOND_PASSWORD), 2, true);
  g.peerWrites(await conflictCopyId(x, flagged.rev), { ...itemAt(5), name: "Router (conflict)" }, 1);
  g.server.versionsFail = "fault";
  await g.bob.store.sync().catch(() => undefined);
  await edit(g.bob, x, (d) => ({ ...d, notes: BOBS_CHANGE }));
  const put = (await waitingOf(x)).find((m) => m.op === "put");
  expect(put, "rig: the edit waits in the copy").toBeDefined();
  expect(g.counterOfPut(put!), "rig: sealed below the archived versions, while they cannot be read").toBe(3);
  return { g, x, put: put! };
}

/** The changes of [itemId] that wait in Bob's copy. */
async function waitingOf(itemId: string): Promise<Mutation[]> {
  const read = await readWaiting(BOB);
  return read.kind === "read" ? read.pending.filter((m) => m.itemId === itemId) : [];
}

/** Bob's tab locks: the store lets go of its copy, which stays (the account stays open where a test hands it on). */
function lock(g: CheckRig): void {
  g.bob.store.close();
  g.cache?.close();
}

/** The items whose row Bob's copy keeps flagged, read as the one attempt's callers read them, with what waits. */
async function flagsAtRest(): Promise<ReadonlySet<string> | null> {
  const read = await readWaitingFlagged(BOB);
  return read.kind === "read" ? (read.flagged ?? null) : null;
}

/**
 * Bob's edit E1 of an item he holds at 1 (Alice holds 5) is on its way when he saves again: the second save's put waits
 * in the copy over a row not known to be flagged. E1 is answered as a conflict (it displaced Alice's 5), and the item's
 * archived versions cannot be read, so the drain keeps the later put back. Answers that put (sealed at 3), still waiting.
 * Runs in a browser that keeps changes at rest ({@link withPersistentStorage}).
 */
async function flagLearnedAfterALaterPut(): Promise<{ g: CheckRig; x: string; put: Mutation }> {
  const g = await checkRig();
  const x = await g.itemSeenAt([1], { by: [g.bob, g.alice] });
  for (const k of [2, 3, 4, 5]) g.peerWrites(x, itemAt(k), k);
  await g.alice.store.sync();
  g.server.grades = true;
  let release: () => void = () => {};
  const gate = new Promise<void>((r) => (release = r));
  let first = true;
  g.server.beforePush = async () => {
    if (!first) return;
    first = false;
    await gate;
  };
  const e1 = edit(g.bob, x, (d) => ({ ...d, notes: "E1" }));
  for (let i = 0; i < 400 && first; i++) await sleep(5);
  expect(first, "rig: E1's put is on its way").toBe(false);
  const e2 = edit(g.bob, x, (d) => ({ ...d, notes: BOBS_CHANGE }));
  let queued = false;
  for (let i = 0; i < 400 && !queued; i++) {
    queued = (await waitingOf(x)).some((m) => m.op === "put" && g.openPut(m).notes === BOBS_CHANGE);
    if (!queued) await sleep(5);
  }
  expect(queued, "rig: the later put waits in the copy before E1 is answered").toBe(true);
  g.server.versionsFail = "fault";
  release();
  await e1;
  await e2;
  g.server.beforePush = null;
  const row = g.server.items.get(x)!;
  expect({ notes: g.openRow(row).notes, conflict: row.conflict }, "rig: the server took E1 over Alice's 5, flagged").toEqual({ notes: "E1", conflict: true });
  const puts = (await waitingOf(x)).filter((m) => m.op === "put");
  expect(puts.map((m) => [g.openPut(m).notes, g.counterOfPut(m)]), "rig: the later put still waits, kept back by the drain").toEqual([[BOBS_CHANGE, 3]]);
  return { g, x, put: puts[0]! };
}

describe("the one attempt before the offline copy is wiped", () => {
  it("with the account open in the tab: a waiting put over a flagged row leaves sealed above the archived versions", async () => {
    await withPersistentStorage(async () => {
      const { g, x, put } = await waitingEditOverFlaggedRow();
      g.server.versionsFail = null;
      const before = g.server.tried.length;
      const send = senderForCopy(CLIENT, g.server.wireFor(BOB), BOB, everyVault, g.bob.account);
      const sent = await sendWaitingOnce(await waitingOf(x), send, everyVault, await flagsAtRest());
      expect(triedPutsOf(g.server, x, before).map((m) => [m.mutationId, g.counterOfPut(m)])).toEqual([[put.mutationId, 6]]);
      expect(sent.taken.has(put.mutationId)).toBe(true);
      await g.alice.store.sync();
      expect(notesOf(g.alice, x), "the browser that held 5 takes the person's change").toBe(BOBS_CHANGE);
      expect(toldBy(g.alice)).toEqual([]);
    });
  });

  it("a server's rule, while the versions cannot be read: the put is not sent, and the wipe's notice counts it as not sent", async () => {
    await withPersistentStorage(async () => {
      const { g, x } = await waitingEditOverFlaggedRow();
      lock(g);
      const before = g.server.tried.length;
      const send = senderForCopy(CLIENT, g.server.wireFor(BOB), BOB, everyVault, g.bob.account);
      const notice = await applyOrgOfflineCachePolicy(false, BOB, { send, server: "srv", mayWrite: everyVault }, { deleteWaitMs: 50 });
      expect(triedPutsOf(g.server, x, before)).toEqual([]);
      expect(notice).toEqual({ server: "srv", unsent: 1, unsure: 0, held: 0, parked: 0 });
    });
  });

  it("a server's rule read where no account is open in the tab: nothing here can open the versions, so the put is not sent, and is counted", async () => {
    await withPersistentStorage(async () => {
      const { g, x } = await waitingEditOverFlaggedRow();
      g.server.versionsFail = null;
      lock(g);
      const before = g.server.tried.length;
      const send = senderForCopy(CLIENT, g.server.wireFor(BOB), BOB, everyVault);
      const notice = await applyOrgOfflineCachePolicy(false, BOB, { send, server: "srv", mayWrite: everyVault }, { deleteWaitMs: 50 });
      expect(triedPutsOf(g.server, x, before)).toEqual([]);
      expect(notice).toEqual({ server: "srv", unsent: 1, unsure: 0, held: 0, parked: 0 });
    });
  });

  it("the person turning the copy off, with the account open: the waiting put leaves sealed above the archived versions", async () => {
    await withPersistentStorage(async () => {
      const { g, x, put } = await waitingEditOverFlaggedRow();
      g.server.versionsFail = null;
      lock(g);
      const before = g.server.tried.length;
      const off = await turnOwnOfflineCopyOff(BOB, { client: CLIENT, wire: g.server.wireFor(BOB), mayWrite: everyVault, account: g.bob.account });
      expect(triedPutsOf(g.server, x, before).map((m) => [m.mutationId, g.counterOfPut(m)])).toEqual([[put.mutationId, 6]]);
      expect(off).toMatchObject({ sent: 1, notSent: 0, tried: true });
    });
  });

  it("the person turning the copy off while the versions cannot be read: the put is not sent, it is counted as not sent, and the copy stays with it", async () => {
    await withPersistentStorage(async () => {
      const { g, x, put } = await waitingEditOverFlaggedRow();
      lock(g);
      const before = g.server.tried.length;
      const off = await turnOwnOfflineCopyOff(BOB, { client: CLIENT, wire: g.server.wireFor(BOB), mayWrite: everyVault, account: g.bob.account });
      expect(triedPutsOf(g.server, x, before)).toEqual([]);
      expect(off).toMatchObject({ gone: false, sent: 0, notSent: 1, tried: true });
      expect((await waitingOf(x)).map((m) => m.mutationId), "the change still waits in the copy").toEqual([put.mutationId]);
    });
  });

  it("asked without the rows the copy keeps flagged, the attempt holds every put back, counted as not sent; a deletion still goes", async () => {
    const put: Mutation = { mutationId: "p1", op: "put", itemId: "i1", vaultId: "v1", baseItemRev: 1, item: { formatVersion: 1, attachmentIds: [], blob: "b" } };
    const del: Mutation = { mutationId: "d2", op: "delete", itemId: "i2", vaultId: "v1", baseItemRev: 1 };
    const handed: string[] = [];
    const send = async (batch: Mutation[]): Promise<PushResponse> => {
      handed.push(...batch.map((m) => m.mutationId));
      return { rev: 1, results: batch.map((m) => ({ mutationId: m.mutationId, status: "applied" as const })) };
    };
    // A caller the type cannot hold to the argument (a cast, or plain script) leaves it out.
    const unheld = sendWaitingOnce as unknown as (pending: readonly Mutation[], send: unknown, mayWrite: () => boolean) => ReturnType<typeof sendWaitingOnce>;
    const r = await unheld([put, del], send, everyVault);
    expect(handed, "only the deletion is handed to the transport").toEqual(["d2"]);
    expect({ taken: [...r.taken], unsure: [...r.unsure] }, "the put is neither taken nor unsure: it counts as not sent").toEqual({ taken: ["d2"], unsure: [] });
  });
});

describe("a flag learned from a push answer after a later put was queued over the row", () => {
  it("reaches rest with the answer: the copy keeps the row flagged while the later put waits", async () => {
    await withPersistentStorage(async () => {
      const { x } = await flagLearnedAfterALaterPut();
      expect((await flagsAtRest())?.has(x), "the flag the answer told is kept at rest").toBe(true);
    });
  });

  it("the person turning the copy off while the versions cannot be read: the later put is not sent, and is counted as not sent", async () => {
    await withPersistentStorage(async () => {
      const { g, x } = await flagLearnedAfterALaterPut();
      lock(g);
      const before = g.server.tried.length;
      const off = await turnOwnOfflineCopyOff(BOB, { client: CLIENT, wire: g.server.wireFor(BOB), mayWrite: everyVault, account: g.bob.account });
      expect(triedPutsOf(g.server, x, before)).toEqual([]);
      expect(off).toMatchObject({ sent: 0, notSent: 1, tried: true });
    });
  });

  it("a server's rule while the versions cannot be read: the later put is not sent, and the wipe's notice counts it as not sent", async () => {
    await withPersistentStorage(async () => {
      const { g, x } = await flagLearnedAfterALaterPut();
      lock(g);
      const before = g.server.tried.length;
      const send = senderForCopy(CLIENT, g.server.wireFor(BOB), BOB, everyVault, g.bob.account);
      const notice = await applyOrgOfflineCachePolicy(false, BOB, { send, server: "srv", mayWrite: everyVault }, { deleteWaitMs: 50 });
      expect(triedPutsOf(g.server, x, before)).toEqual([]);
      expect(notice).toEqual({ server: "srv", unsent: 1, unsure: 0, held: 0, parked: 0 });
    });
  });

  it("the person turning the copy off once the versions read: the later put leaves sealed above the archived versions", async () => {
    await withPersistentStorage(async () => {
      const { g, x, put } = await flagLearnedAfterALaterPut();
      g.server.versionsFail = null;
      lock(g);
      const before = g.server.tried.length;
      const off = await turnOwnOfflineCopyOff(BOB, { client: CLIENT, wire: g.server.wireFor(BOB), mayWrite: everyVault, account: g.bob.account });
      expect(triedPutsOf(g.server, x, before).map((m) => [m.mutationId, g.counterOfPut(m)])).toEqual([[put.mutationId, 6]]);
      expect(off).toMatchObject({ sent: 1, notSent: 0, tried: true });
    });
  });

  it("a server's rule once the versions read: the later put leaves sealed above the archived versions", async () => {
    await withPersistentStorage(async () => {
      const { g, x, put } = await flagLearnedAfterALaterPut();
      g.server.versionsFail = null;
      lock(g);
      const before = g.server.tried.length;
      const send = senderForCopy(CLIENT, g.server.wireFor(BOB), BOB, everyVault, g.bob.account);
      await applyOrgOfflineCachePolicy(false, BOB, { send, server: "srv", mayWrite: everyVault }, { deleteWaitMs: 50 });
      expect(triedPutsOf(g.server, x, before).map((m) => [m.mutationId, g.counterOfPut(m)])).toEqual([[put.mutationId, 6]]);
    });
  });
});

describe("a browser that cannot keep a change at rest", () => {
  it("refuses a save over a flagged row whose archived versions cannot be read, as it refuses an offline save", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([1]);
    for (const k of [2, 3, 4, 5]) g.peerWrites(x, itemAt(k), k);
    const flagged = g.peerWrites(x, withPassword(itemAt(1), SECOND_PASSWORD), 2, true);
    g.peerWrites(await conflictCopyId(x, flagged.rev), { ...itemAt(5), name: "Router (conflict)" }, 1);
    g.server.versionsFail = "fault";
    await g.bob.store.sync().catch(() => undefined);
    const shown = passwordOf(g.bob, x);
    const before = g.server.tried.length;
    const refused = await edit(g.bob, x, (d) => ({ ...d, notes: BOBS_CHANGE })).then(
      () => null,
      (e: unknown) => e,
    );
    expect(refused).toBeInstanceOf(OfflineNotSavedError);
    expect((refused as OfflineNotSavedError).reason).toBe("not_persistent");
    expect({ notes: notesOf(g.bob, x), password: passwordOf(g.bob, x) }, "the item is as it was").toEqual({ notes: undefined, password: shown });
    expect(g.bob.store.hasPendingSync(x), "and nothing waits").toBe(false);
    expect(await waitingOf(x)).toEqual([]);
    expect(triedPutsOf(g.server, x, before)).toEqual([]);
  });
});
