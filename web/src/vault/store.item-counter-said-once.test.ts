// The conflict copy owed from a newer version held here, over the real web store on the counter rig: it is done only on
// this browser's own answer that the server kept its put, and the line that an older version won is said once, on that
// answer. Bob holds the newer version of an item; the server serves an older one with the conflict flag, so the older
// one becomes the item and the newer one is the source of the copy this browser owes. Before the copy's put leaves,
// its mark is at rest (in memory, where the browser keeps no offline copy), naming the item, its vault, the id the copy
// goes under and the put's change id: every later send of the copy goes under the same two, and the server's journal
// answers a send it took before. A row found under the copy's id never ends the copy; where this browser holds one
// that is not that version, the copy takes a fresh id. The line is said once over every page that shares the offline
// copy, from the put's own answer or from the journal's answer to a send again, also after a reload.
import { beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { Mutation, PushResponse, WireItem } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { ALICE, BOB, browser, type Browser, commitsFail, contact, freshDb, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache, type VaultCache, vaultDbName } from "./idbcache";
import { itemAt, passwordAt, readable, sealWithCounter, toldBy } from "./itemcounter.testkit";
import { CheckRig, CheckServer, triedOtherPuts, triedPutsOf } from "./itemcountercheck.testkit";
import { OLDER_WON } from "./itemCounterSeam";
import { conflictCopyId } from "./store";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
});

describe("the conflict copy owed from a newer version held here, done on this browser's own answer and said once", () => {
  for (const withCopy of [true, false]) {
    it(`the copy's own put taken by the server and its answer lost${withCopy ? "" : ", in a browser that keeps no offline copy"}: it is sent again under its own change id, the server's journal answers, the line is said once on that answer, and the source goes once the flag's clear is taken`, async () => {
      const g = await rig({ withCopy });
      const x = await g.itemSeenAt([2, 3, 5]);
      g.replay(x, 3, true);
      const from = g.server.tried.length;
      g.server.losesAnswerFor = (m) => m.op === "put" && m.itemId !== x; // the copy's own put: stored, its answer lost
      await g.bob.store.sync().catch(() => undefined);
      g.server.losesAnswerFor = null;
      expect(passwordsOf(g, x), "rig: the server took the copy's own put").toEqual([passwordAt(5)]);
      await g.bob.store.sync();
      await g.bob.store.sync();
      expect(sends(g, x, from), "sent again once, under the same copy id and change id").toEqual({ puts: 2, copyIds: 1, changeIds: 1 });
      expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
      expect(toldBy(g.bob), "the line that an older version won is said once").toEqual(saidOnce(g.shared, "Router"));
      expect(g.server.items.get(x)!.conflict, "rig: the flag's clear was taken").toBe(false);
      expect(g.bob.store.copySourceOf(x), "the source is gone").toBeNull();
      if (withCopy) expect(await sourcesOf(x), "at rest too").toEqual([]);
    });
  }

  it("the page closed after the server took the copy's own put and before any answer reached it: after the reload the copy is sent again under the same change id, and the line is said once on the journal's answer", async () => {
    const g = await rig();
    const x = await g.itemSeenAt([2, 3, 5]);
    g.replay(x, 3, true);
    const from = g.server.tried.length;
    lock(g);
    const first = await loadWithoutSync(g, { fail: true }); // no commit of this page lands: it closes before one does
    g.server.losesAnswerFor = (m) => m.op === "put" && m.itemId !== x; // the server takes the copy's own put; no answer reaches the page
    await first.store.sync().catch(() => undefined);
    g.server.losesAnswerFor = null;
    expect(passwordsOf(g, x), "rig: the server took the copy's own put").toEqual([passwordAt(5)]);
    expect(toldBy(first), "rig: the closing page said nothing").toEqual([]);
    lock(g); // the page is closed
    const second = await g.reload();
    await second.store.sync();
    expect(sends(g, x, from), "sent again after the reload, under the same copy id and change id").toEqual({ puts: 2, copyIds: 1, changeIds: 1 });
    expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
    expect([...toldBy(first), ...toldBy(second)], "said once, after the reload").toEqual(saidOnce(g.shared, "Router"));
    expect(second.store.copySourceOf(x), "nothing is owed any more").toBeNull();
    expect(await sourcesOf(x), "at rest either").toEqual([]);
  });

  it("the control: the answer arrives, the line is said once and never again after a reload, and the mark naming the item, its vault, the copy's id and its put's change id was at rest before the copy's put left", async () => {
    const g = await rig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const flagged = g.replay(x, 3, true);
    const copyId = await conflictCopyId(x, flagged.rev);
    const atThePut: { marks: unknown[]; copyId: string; mutationId: string }[] = [];
    g.server.beforePut = async (mutations) => {
      for (const m of mutations) if (m.op === "put" && m.itemId !== x && m.baseItemRev === 0) atThePut.push({ marks: await marksOf(x), copyId: m.itemId, mutationId: m.mutationId });
    };
    await g.bob.store.sync();
    g.server.beforePut = null;
    expect(atThePut.map((p) => p.copyId), "one put of the copy, under the id every device gives it").toEqual([copyId]);
    const { mutationId } = atThePut[0]!;
    expect(atThePut[0]!.marks, "the mark is at rest when the copy's put reaches the server").toEqual([{ itemId: x, vaultId: g.shared, copyId, mutationId, state: "put" }]);
    expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
    expect(toldBy(g.bob), "said once, from the answer").toEqual(saidOnce(g.shared, "Router"));
    expect(await marksOf(x), "the mark now says the line is said").toEqual([{ itemId: x, vaultId: g.shared, copyId, mutationId, state: "said" }]);
    const first = g.bob;
    const from = g.server.tried.length;
    lock(g);
    const second = await g.reload();
    await second.store.sync();
    expect(triedOtherPuts(g.server, x, from), "nothing of the copy is sent after the reload").toEqual([]);
    expect([...toldBy(first), ...toldBy(second)], "never again after the reload").toEqual(saidOnce(g.shared, "Router"));
    expect(second.store.copySourceOf(x), "nothing is owed any more").toBeNull();
  });

  it("two pages of this browser open over one offline copy, the copy's own put taken and its answer lost: each send again goes under the same change id, and the line is said once over both pages", async () => {
    const g = await rig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const other = await secondPage(g);
    g.replay(x, 3, true);
    const from = g.server.tried.length;
    g.server.losesAnswerFor = (m) => m.op === "put" && m.itemId !== x; // the copy's own put: stored, its answer lost
    await g.bob.store.sync().catch(() => undefined);
    g.server.losesAnswerFor = null;
    expect(passwordsOf(g, x), "rig: the server took the copy's own put").toEqual([passwordAt(5)]);
    await Promise.all([g.bob.store.sync(), other.store.sync()]);
    await Promise.all([g.bob.store.sync(), other.store.sync()]);
    const s = sends(g, x, from);
    expect({ again: s.puts >= 2, copyIds: s.copyIds, changeIds: s.changeIds }, "sent again, every send under one copy id and one change id").toEqual({ again: true, copyIds: 1, changeIds: 1 });
    expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
    expect([...toldBy(g.bob), ...toldBy(other)], "said once over both pages").toEqual(saidOnce(g.shared, "Router"));
    other.store.close();
  });

  it("two pages of this browser open over one offline copy, the second one's pull behind: once the first page said the line, the second ends the copy on the mark at rest, sends nothing of it and says nothing", async () => {
    const g = await rig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const raw = await openVaultCache(BOB);
    const hold = holdAt();
    const behind = await browser(g.server, g.bob.person, g.bob.contacts, { cache: holdingAtSource(raw, hold), again: g.bob.profile, sync: false });
    await openAskGrace(behind.store);
    g.replay(x, 3, true);
    const pulling = behind.store.sync().catch(() => undefined);
    await hold.atSource; // its answer applied and the source set, before the copy is made
    await g.bob.store.sync();
    expect(passwordsOf(g, x), "rig: the first page made the copy").toEqual([passwordAt(5)]);
    expect(toldBy(g.bob), "rig: and said the line").toEqual(saidOnce(g.shared, "Router"));
    const from = g.server.tried.length;
    hold.release();
    await pulling;
    expect(triedOtherPuts(g.server, x, from), "the page behind sends nothing of the copy").toEqual([]);
    await Promise.all([g.bob.store.sync(), behind.store.sync()]);
    await Promise.all([g.bob.store.sync(), behind.store.sync()]);
    expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
    expect([...toldBy(g.bob), ...toldBy(behind)], "said once over both pages").toEqual(saidOnce(g.shared, "Router"));
    behind.store.close();
    raw.close();
  });

  it("a copy of that id another device put, of the same version, found held here: it never ends this browser's copy, which is put under that id all the same; the server keeps it, answering with a conflict, and the line is said once on that answer", async () => {
    const g = await rig();
    g.server.grades = true; // a put over a live row is answered as the server answers one: a conflict, the put kept
    const y = await g.itemSeenAt([2, 3, 5], { name: "Printer" });
    const flagged = g.replay(y, 3, true);
    const copyY = await conflictCopyId(y, flagged.rev);
    g.peerWrites(copyY, itemAt(5, conflictName("Printer", flagged.updatedAt)), 1); // another device's copy of the same version, under the id every device gives it
    await g.bob.store.sync();
    await g.bob.store.sync();
    const puts = triedPutsOf(g.server, copyY).filter((m) => m.baseItemRev === 0);
    expect(puts.map((m) => g.server.pushed.get(m.mutationId)?.status), "this browser put its own copy under that id once, and the server kept it with a conflict").toEqual(["conflict"]);
    expect(passwordOfRow(g, g.server.items.get(copyY)), "the copy holds the newer version").toBe(passwordAt(5));
    expect(passwordsOf(g, y), "one copy of the item").toEqual([passwordAt(5)]);
    expect(toldBy(g.bob), "the line is said once, on this browser's own answer").toEqual(saidOnce(g.shared, "Printer"));
    expect(g.bob.store.copySourceOf(y), "nothing is owed any more").toBeNull();
    expect(g.server.items.get(y)!.conflict, "the flag's clear was taken").toBe(false);
  });

  it("a copy whose put the server refuses is never given up and says nothing while it is refused: its mark waits with its source, each send under the same change id, and once a later send is taken, its answer lost, the line is said once on the journal's answer", async () => {
    const g = await rig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const flagged = g.replay(x, 3, true);
    const copyId = await conflictCopyId(x, flagged.rev);
    g.server.rejectRow = (m) => (m.itemId === copyId ? "refused" : null); // refused each time
    await g.bob.store.sync();
    await g.bob.store.sync();
    expect(g.server.items.has(copyId), "rig: the server took no copy").toBe(false);
    expect(toldBy(g.bob), "nothing is said while the copy's put is refused").toEqual([]);
    const refused = triedPutsOf(g.server, copyId);
    expect(new Set(refused.map((m) => m.mutationId)).size, "each send under the same change id").toBe(1);
    expect(await marksOf(x), "its mark waits").toEqual([{ itemId: x, vaultId: g.shared, copyId, mutationId: refused[0]?.mutationId, state: "put" }]);
    expect(await sourcePasswordsAtRest(g, x), "with its source").toEqual([passwordAt(5)]);
    g.server.rejectRow = null;
    g.server.losesAnswerFor = (m) => m.itemId === copyId; // taken now, its answer lost
    await g.bob.store.sync().catch(() => undefined);
    g.server.losesAnswerFor = null;
    await g.bob.store.sync();
    expect(new Set(triedPutsOf(g.server, copyId).map((m) => m.mutationId)).size, "every send under that one change id").toBe(1);
    expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
    expect(toldBy(g.bob), "said once").toEqual(saidOnce(g.shared, "Router"));
    expect(g.bob.store.copySourceOf(x), "nothing is owed any more").toBeNull();
  });

  it("two copies owed in one vault, both puts taken by the server and both answers lost: at the next pull the line is said once for the vault, counting both", async () => {
    const g = await rig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const y = await g.itemSeenAt([2, 3, 5], { name: "Printer" });
    const flaggedX = g.replay(x, 3, true);
    const flaggedY = g.replay(y, 3, true);
    const copies = [await conflictCopyId(x, flaggedX.rev), await conflictCopyId(y, flaggedY.rev)];
    g.server.losesAnswerFor = (m) => m.op === "put" && copies.includes(m.itemId); // each copy's own put: stored, its answer lost
    await g.bob.store.sync().catch(() => undefined);
    g.server.losesAnswerFor = null;
    expect(copies.map((id) => passwordOfRow(g, g.server.items.get(id))), "rig: the server took both copies' own puts").toEqual([passwordAt(5), passwordAt(5)]);
    expect(toldBy(g.bob), "rig: nothing is said while no answer has come").toEqual([]);
    await g.bob.store.sync();
    await g.bob.store.sync();
    expect(toldBy(g.bob), "one line for the vault, counting both copies").toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 2, itemName: null }]);
    expect([g.bob.store.copySourceOf(x), g.bob.store.copySourceOf(y)], "nothing is owed any more").toEqual([null, null]);
  });

  it("the flagged row served at the rev of an earlier conflict of the item, whose copy this browser holds and opens (an older version): that copy never ends this one; the newer version goes under a fresh id, kept and said once, and the earlier copy stays as it is", async () => {
    const g = await rig();
    const x = await g.itemSeenAt([2, 3]);
    const earlierRev = g.server.items.get(x)!.rev; // the row at 3: an earlier conflict of the item came at this rev
    const earlier = await conflictCopyId(x, earlierRev);
    g.peerWrites(earlier, itemAt(2, conflictName("Router", earlierRev)), 1); // that conflict's copy: the version it displaced
    await g.bob.store.sync();
    expect(readable(g.bob).openItem(earlier)?.doc.login?.password, "rig: this browser holds the earlier copy and opens it").toBe(passwordAt(2));
    g.peerWrites(x, itemAt(5), 5);
    await g.bob.store.sync();
    const replayed = g.replay(x, 3, true);
    g.server.items.set(x, { ...replayed, rev: earlierRev }); // served flagged at the earlier conflict's rev
    await g.bob.store.sync();
    await g.bob.store.sync();
    const others = g.copiesOf(x).filter((r) => r.itemId !== earlier);
    expect(others.map((r) => passwordOfRow(g, r)), "the newer version is kept once, under a fresh id").toEqual([passwordAt(5)]);
    expect(passwordOfRow(g, g.server.items.get(earlier)), "the earlier copy stays as it is").toBe(passwordAt(2));
    expect(triedPutsOf(g.server, earlier), "nothing is put under the earlier copy's id").toEqual([]);
    expect(toldBy(g.bob), "the line is said once").toEqual(saidOnce(g.shared, "Router"));
    expect(g.bob.store.copySourceOf(x), "nothing is owed any more").toBeNull();
    expect(g.server.items.get(x)!.conflict, "the flag's clear was taken").toBe(false);
  });

  it("a row under the copy's id that does not open here: the copy takes a fresh id, kept with its mark before its put leaves, the row stays as it is, and the line is said once", async () => {
    const g = await rig();
    g.server.grades = true; // a put over a live row is answered as the server answers one: a conflict, the put kept
    const x = await g.itemSeenAt([2, 3, 5]);
    const flagged = g.replay(x, 3, true);
    const copyId = await conflictCopyId(x, flagged.rev);
    const junk = sealWithCounter(g.keyOf(g.shared), g.shared, crypto.randomUUID(), itemAt(9, "Junk"), "9"); // sealed for another item: it opens nowhere as this one
    g.serveRaw(copyId, junk);
    const atThePut: { marks: unknown[]; copyId: string; mutationId: string }[] = [];
    g.server.beforePut = async (mutations) => {
      for (const m of mutations) if (m.op === "put" && m.itemId !== x && m.baseItemRev === 0) atThePut.push({ marks: await marksOf(x), copyId: m.itemId, mutationId: m.mutationId });
    };
    await g.bob.store.sync();
    await g.bob.store.sync();
    g.server.beforePut = null;
    expect(atThePut.length, "one put of the copy").toBe(1);
    const { copyId: fresh, mutationId } = atThePut[0]!;
    expect(fresh, "under a fresh id").not.toBe(copyId);
    expect(atThePut[0]!.marks, "kept with its mark before its put left").toEqual([{ itemId: x, vaultId: g.shared, copyId: fresh, mutationId, state: "put" }]);
    expect(g.server.items.get(copyId)!.blob, "the row under the copy's id stays as it is").toBe(junk);
    expect(passwordOfRow(g, g.server.items.get(fresh)), "the newer version is kept under the fresh id").toBe(passwordAt(5));
    expect(toldBy(g.bob), "the line is said once").toEqual(saidOnce(g.shared, "Router"));
    expect(g.bob.store.copySourceOf(x), "nothing is owed any more").toBeNull();
  });
});

/** The older-won line as a browser holds it, once: in [vaultId], counting one item, named [itemName]. */
const saidOnce = (vaultId: string, itemName: string | null) => [{ vaultId, reason: OLDER_WON, count: 1, itemName }];

/** [name] with the conflict mark dated from [updatedAt], as a copy is named. */
const conflictName = (name: string, updatedAt: number): string => `${name} (conflict ${new Date(updatedAt).toISOString().slice(0, 10)})`;

/** The passwords of [x]'s copies on the server (the live rows of the vault other than [x] and the rig's own). */
const passwordsOf = (g: CheckRig, x: string): (string | null)[] => g.copiesOf(x).map((r) => passwordOfRow(g, r));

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
 * The marks at rest in Bob's offline copy of the copies owed for [x], exactly as they are (none: an empty list). Read
 * with a connection of its own, as another tab would.
 */
async function marksOf(x: string): Promise<unknown[]> {
  return kvRowsOf("item.copyput.", x);
}

/**
 * The sources at rest in Bob's offline copy of the copies owed from versions of [x], exactly as they are (none: an empty
 * list), one row for each version. Read with a connection of its own, as another tab would.
 */
async function sourcesOf(x: string): Promise<unknown[]> {
  return kvRowsOf("item.copysource.", x);
}

/** The values of the rows under [prefix] at rest in Bob's offline copy that name [x] as their item, exactly as they are. */
async function kvRowsOf(prefix: string, x: string): Promise<unknown[]> {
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
    return rows.filter((row) => row.key.startsWith(prefix) && (row.value as { itemId?: unknown } | null)?.itemId === x).map((row) => row.value);
  } finally {
    db.close();
  }
}

/** The passwords of the sources of the copies owed for [x], as Bob's offline copy keeps them at rest (none: an empty list). */
async function sourcePasswordsAtRest(g: CheckRig, x: string): Promise<(string | null)[]> {
  return ((await sourcesOf(x)) as WireItem[]).map((source) => g.openRow(source).login?.password ?? null);
}

/** Bob's tab closes: the store lets go of its offline copy, which stays. */
function lock(g: CheckRig): void {
  g.bob.store.close();
  g.cache?.close();
}

/**
 * Bob's page loaded again from his offline copy without its first sync, as [g.bob]. [closing]: the copy's commits fail
 * while it holds (the page closes before one lands).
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

/** A second page of Bob's, open over the same offline copy beside [g.bob], without its first sync. */
async function secondPage(g: CheckRig): Promise<Browser> {
  const page = await browser(g.server, g.bob.person, g.bob.contacts, { cache: await openVaultCache(BOB), again: g.bob.profile, sync: false });
  expect(page.account.hasVault(g.shared), "rig: the second page holds the shared vault's key").toBe(true);
  await openAskGrace(page.store);
  return page;
}

/** A hold: [atSource] settles when it is reached, and the held write goes on once [release] is called. */
function holdAt(): { armed: boolean; atSource: Promise<void>; reached: () => void; released: Promise<void>; release: () => void } {
  let reached: () => void = () => {};
  const atSource = new Promise<void>((r) => (reached = r));
  let release: () => void = () => {};
  const released = new Promise<void>((r) => (release = r));
  return { armed: true, atSource, reached, released, release };
}

/** [cache], whose first write at rest of a copy's source (not its removal) waits at [hold] until it is released. */
function holdingAtSource(cache: VaultCache, hold: ReturnType<typeof holdAt>): VaultCache {
  return new Proxy(cache, {
    get(target, prop) {
      if (prop === "keepItemAtRest") {
        return async (...a: Parameters<VaultCache["keepItemAtRest"]>) => {
          const [, rows] = a;
          if (hold.armed && rows.some(([p, v]) => p === "item.copysource." && v !== null)) {
            hold.armed = false;
            hold.reached();
            await hold.released;
          }
          return target.keepItemAtRest(...a);
        };
      }
      const v = Reflect.get(target, prop, target) as unknown;
      return typeof v === "function" ? (v as (...x: unknown[]) => unknown).bind(target) : v;
    },
  });
}

/**
 * The check server, with two hooks on each push: [beforePut] is asked first, before anything of the push is stored,
 * and may wait; while [losesAnswerFor] answers true for one of its mutations, the push is stored and its answer is lost
 * (the fetch rejects after the server took it, as a dropped connection does).
 */
class SaidOnceServer extends CheckServer {
  beforePut: ((mutations: Mutation[]) => Promise<void>) | null = null;
  losesAnswerFor: ((m: Mutation) => boolean) | null = null;

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]): Promise<PushResponse> => {
      await this.beforePut?.(mutations);
      const resp = await push(mutations);
      const loses = this.losesAnswerFor;
      if (loses !== null && mutations.some((m) => loses(m))) throw new TypeError("Failed to fetch");
      return resp;
    };
    return w;
  }
}

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, set up as the check rig sets
 * them up, on a {@link SaidOnceServer}. Bob keeps an offline copy unless [withCopy] is false.
 */
async function rig(opts: { withCopy?: boolean } = {}): Promise<CheckRig & { server: SaidOnceServer }> {
  const withCopy = opts.withCopy ?? true;
  const server = new SaidOnceServer();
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
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind, "rig: Bob accepts the vault").toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, shared), "rig: Bob lists the vault").toBe(true);
  // The ask before a show is not the subject here: each page's grace is opened through its real gate.
  await openAskGrace(alice.store);
  await openAskGrace(bob.store);
  return new CheckRig(server, alice, bob, shared, withCopy, cache) as CheckRig & { server: SaidOnceServer };
}
