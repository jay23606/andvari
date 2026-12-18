// The conflict copy owed from a newer version held here, as a matrix over the real web store on the counter rig. Bob
// holds the newer version of an item; the server serves an older one with the conflict flag, so the older one becomes
// the item and the newer one is kept as the source of the copy this browser owes. Each way the source is set (a pull's
// answer, or a parked row judged at a load) runs with each state of the item when the owed copy runs and with each
// interruption. After two further syncs (and a load again where the page was closed), every cell holds that:
// - exactly one copy holds the newer version, and never the older content in its place;
// - the line that an older version won is said once;
// - until the copy is taken, whenever the offline copy holds anything but the newer version as the item, the newer
//   version is at rest as the copy's source; once the copy is taken and the item is no longer flagged, it is gone;
// - while the copy is taken but the flag's clear has had no answer, the item is still flagged here, and the newer
//   version is still kept as the copy's source, in memory and at rest.
// Every cell runs; none is left out. On a pull's road with nothing in between, the item is deleted (here, by a
// co-writer, or by a tombstone the server serves) while that pull runs, held where it writes the source it set to rest,
// after the verdict and before the owed copy: a deletion here does not wait for a running pull, and one made elsewhere
// is not in the answer that pull is working on.
import { beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { Mutation, PushResponse, WireItem } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { ALICE, BOB, browser, type Browser, commitsFail, contact, freshDb, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache, type VaultCache, vaultDbName } from "./idbcache";
import { counterIn, edit, itemAt, passwordAt, toldBy, withPassword } from "./itemcounter.testkit";
import { CheckRig, CheckServer, putKvAt } from "./itemcountercheck.testkit";
import { OLDER_WON } from "./itemCounterSeam";

/** The password Bob saves over the item where his put brings it back from a deletion. */
const NEWER = "bob's newer password";
/** A name that ends with the conflict mark. */
const MARKED = "Router (conflict 2026-11-02)";

const ROADS = [
  { key: "pull", title: "the source set by a pull's answer" },
  { key: "load", title: "the source set by a parked row judged at a load" },
] as const;
const STATES = [
  { key: "held", title: "the item still held" },
  { key: "deleted-here", title: "the item deleted on this browser" },
  { key: "deleted-co-writer", title: "the item deleted by a co-writer" },
  { key: "deleted-tombstone", title: "the item deleted by a tombstone the server serves" },
  { key: "renamed", title: "the item renamed with the conflict mark in its name" },
  { key: "brought-back", title: "the item brought back by an earlier answer" },
] as const;
const STOPS = [
  { key: "none", title: "nothing in between" },
  { key: "no-answer", title: "the copy's put unanswered once" },
  { key: "closed", title: "the page closed before the next commit, then loaded again" },
  { key: "even-older", title: "an even older version served flagged meanwhile" },
  { key: "clear-unanswered", title: "the copy taken but the flag's clear unanswered, then an even older version served flagged" },
  { key: "answer-lost", title: "the copy's put taken by the server, its answer lost" },
] as const;

type RoadKey = (typeof ROADS)[number]["key"];
type StateKey = (typeof STATES)[number]["key"];
type StopKey = (typeof STOPS)[number]["key"];

const DELETED: readonly StateKey[] = ["deleted-here", "deleted-co-writer", "deleted-tombstone"];

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
});

describe("the conflict copy owed from the newer version held here", () => {
  for (const road of ROADS) {
    for (const state of STATES) {
      for (const stop of STOPS) {
        it(`${road.title}, ${state.title}, ${stop.title}: one copy of the newer version, said once, its source at rest until taken`, async () => {
          await runCell(road.key, state.key, stop.key);
        });
      }
    }
  }
});

/** One cell: the source set by [road], the item put in [state] before the owed copy runs, after the interruption [stop]. */
async function runCell(road: RoadKey, state: StateKey, stop: StopKey): Promise<void> {
  const g = await matrixRig();
  const { x, newer } = await itemFor(g, state);
  const sessions: Browser[] = [g.bob];
  const problems: string[] = [];
  // While on: the copy's own put gets no answer, or, where the clear is the one unanswered, a put of the item itself;
  // where the answer is the one lost, the copy's own put is stored and its answer lost.
  const unanswered = (on: boolean): void => {
    g.server.noAnswerFor = !on || stop === "answer-lost" ? null : stop === "clear-unanswered" ? (m) => m.itemId === x : (m) => m.itemId !== x;
    g.server.losesAnswerFor = on && stop === "answer-lost" ? (m) => m.itemId !== x : null;
  };
  const look = async (step: string): Promise<void> => {
    const problem = await restProblem(g, x, newer);
    if (problem !== null) problems.push(`${step}: ${problem}`);
  };
  // On a pull's road with nothing in between, a deletion comes while the pull that sets the source runs.
  const deletedWhilePulling = road === "pull" && stop === "none" && DELETED.includes(state);

  // The source is set, with the interruption.
  if (road === "pull") {
    if (deletedWhilePulling) {
      await deleteWhilePulling(g, sessions, x, state);
      await look("the pull that set the source, the item deleted while it ran");
    } else if (stop === "closed") {
      close(g);
      const closing = { fail: false };
      await load(g, sessions, closing);
      closing.fail = true; // the page is closing: no commit of it lands, and no answer reaches it
      unanswered(true);
      await g.bob.store.sync().catch(() => undefined);
      await look("the pull whose commit did not land");
      close(g);
      unanswered(false);
      await load(g, sessions);
      await look("the page loaded again");
    } else {
      unanswered(stop !== "none");
      await g.bob.store.sync().catch(() => undefined);
      await look("the pull that set the source");
    }
  } else {
    await putKvAt(BOB, `item.unjudged.${x}`, g.server.items.get(x)!); // the server's row, parked at rest as a load reads it
    close(g);
    await load(g, sessions);
    await look("the load that set the source");
    if (stop === "closed") {
      close(g);
      await load(g, sessions);
      await look("the page loaded again");
    } else if (stop !== "none") {
      unanswered(true);
      await g.bob.store.sync().catch(() => undefined);
      await look(stop === "clear-unanswered" ? "the pull whose clear had no answer" : stop === "answer-lost" ? "the pull whose copy put was taken, its answer lost" : "the pull whose copy put had no answer");
    }
  }
  if (stop === "even-older" || stop === "clear-unanswered") {
    g.replay(x, 2, true);
    await g.bob.store.sync().catch(() => undefined);
    await look("the pull that served an even older version");
  }
  if (stop === "clear-unanswered") await keptWhileFlagged(g, x, newer, problems);
  unanswered(false);

  // The item's state when the owed copy runs (where the copy was taken already, the clear unanswered: when its source
  // can go). Where the item was deleted while the pull ran, it stands deleted already.
  if (!deletedWhilePulling) {
    if (state === "deleted-here") await g.bob.store.remove(x);
    else if (state === "deleted-co-writer") await g.alice.store.remove(x);
    else if (state === "deleted-tombstone") g.peerDeletes(x);
  }
  await look("the item's state set");

  for (const n of [1, 2]) {
    await g.bob.store.sync();
    await look(`further sync ${n}`);
  }

  const copies = g.copiesOf(x).map((r) => g.openRow(r).login?.password ?? null);
  if (copies.length !== 1 || copies[0] !== newer) problems.push(`the copies hold ${JSON.stringify(copies)}, not the newer version once`);
  const said = sessions.flatMap((b) => toldBy(b)).filter((t) => t.reason === OLDER_WON);
  const count = said.reduce((n, t) => n + (t.count ?? 0), 0);
  if (said.length !== 1 || count !== 1) problems.push(`the older-won line was said ${said.length} times, counting ${count}`);
  const row = g.server.items.get(x)!;
  if (copies.includes(newer)) {
    if (!row.deleted && row.conflict) problems.push("the item is still flagged on the server");
    else {
      if (g.bob.store.copySourceOf(x) !== null) problems.push("the source is still kept after its copy was taken");
      if ((await sourcesAtRest(x)).length > 0) problems.push("the source is still at rest after its copy was taken");
    }
  }
  expect(problems, problems.join("; ")).toEqual([]);
}

/**
 * The pull's road with nothing in between, the item deleted while that pull runs: Bob's page loaded again over his
 * offline copy, as [g.bob], held where its pull writes the source it set to rest (after the verdict, before the owed
 * copy). There the item is deleted in [state] (here, by a co-writer, or by a tombstone the server serves), and the hold
 * is let go once the deletion stands on the server, with no copy made yet. Every request is answered.
 */
async function deleteWhilePulling(g: MatrixRig, sessions: Browser[], x: string, state: StateKey): Promise<void> {
  close(g);
  const raw = await openVaultCache(BOB);
  let reached: () => void = () => {};
  const atSource = new Promise<void>((r) => (reached = r));
  let release: () => void = () => {};
  const released = new Promise<void>((r) => (release = r));
  const page = await browser(g.server, g.bob.person, g.bob.contacts, { cache: holdingAtSource(raw, { armed: true, reached, released }), again: g.bob.profile, sync: false });
  expect(page.account.hasVault(g.shared), "rig: the page loaded again holds the shared vault's key").toBe(true);
  await openAskGrace(page.store);
  g.bob = page;
  g.cache = raw;
  sessions.push(page);
  let taken: () => void = () => {};
  const deletionTaken = new Promise<void>((r) => (taken = r));
  g.server.after = (mutations) => {
    if (mutations.some((m) => m.op === "delete" && m.itemId === x)) taken();
  };
  const pulling = page.store.sync().catch(() => undefined);
  await atSource;
  expect(page.store.copySourceOf(x), "rig: the pull set the source").not.toBeNull();
  let removing: Promise<unknown> = Promise.resolve();
  if (state === "deleted-here") removing = page.store.remove(x).catch((e: unknown) => e);
  else if (state === "deleted-co-writer") await g.alice.store.remove(x);
  else g.peerDeletes(x);
  if (state !== "deleted-tombstone") await deletionTaken;
  expect({ deleted: g.server.items.get(x)?.deleted, copies: g.copiesOf(x).length }, "rig: the item stands deleted on the server, and no copy is made yet").toEqual({ deleted: true, copies: 0 });
  release();
  await pulling;
  await removing;
  g.server.after = null;
}

/** [cache], whose first write at rest of a copy's source (not its removal) waits at [hold] until [hold.released]. */
function holdingAtSource(cache: VaultCache, hold: { armed: boolean; reached: () => void; released: Promise<void> }): VaultCache {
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
 * The item of a cell in [state], with the server's row the older version (3) flagged, which Bob has not pulled; [newer]
 * is the password of the newer version Bob holds.
 */
async function itemFor(g: MatrixRig, state: StateKey): Promise<{ x: string; newer: string }> {
  if (state === "brought-back") {
    const x = await g.itemSeenAt([2, 3]);
    g.peerDeletes(x); // deleted elsewhere; Bob has not pulled since
    g.server.bringsBack = true;
    await edit(g.bob, x, (d) => withPassword(d, NEWER));
    g.server.bringsBack = false;
    expect(g.bob.store.notices().filter((n) => n.kind === "item-brought-back").length, "rig: the answer said the item came back").toBe(1);
    // The server serves its archived version at counter 3 under the rev of Bob's own put, flagged.
    const live = g.server.items.get(x)!;
    const v3 = (g.server.versions.get(x) ?? []).find((v) => counterIn(g.keyOf(g.shared), g.shared, x, v.formatVersion, v.blob) === 3);
    expect(v3, "rig: the server keeps the version at 3").toBeDefined();
    g.server.items.set(x, { ...live, blob: v3!.blob, formatVersion: v3!.formatVersion, conflict: true });
    return { x, newer: NEWER };
  }
  let x: string;
  if (state === "renamed") {
    x = crypto.randomUUID();
    g.peerWrites(x, itemAt(1), 1);
    await g.bob.store.sync();
    for (const k of [2, 3, 5]) {
      g.peerWrites(x, itemAt(k, MARKED), k); // renamed at 2, the name ending with the conflict mark
      await g.bob.store.sync();
    }
  } else {
    x = await g.itemSeenAt([2, 3, 5], { by: state === "deleted-co-writer" ? [g.bob, g.alice] : [g.bob] });
  }
  g.replay(x, 3, true);
  return { x, newer: passwordAt(5) };
}

/**
 * What breaks the source's rule at rest now, or null: until a copy holding [newer] is on the server, the offline copy
 * holds [newer] as [x]'s row, or keeps [newer] at rest as the copy's source.
 */
async function restProblem(g: MatrixRig, x: string, newer: string): Promise<string | null> {
  if (g.copiesOf(x).some((r) => g.openRow(r).login?.password === newer)) return null;
  const row = await rowAtRest(x);
  const live = row !== undefined && !row.deleted && typeof row.blob === "string" && row.blob !== "";
  const held = live ? (g.openRow(row).login?.password ?? null) : null;
  if (held === newer) return null;
  const kept = (await sourcesAtRest(x)).map((source) => g.openRow(source).login?.password ?? null);
  if (kept.includes(newer)) return null;
  return `the offline copy holds ${live ? JSON.stringify(held) : "no live row"} as the item, and ${kept.length === 0 ? "no source" : JSON.stringify(kept)} as the copy's source`;
}

/**
 * With the copy of [newer] taken and every clear of [x]'s flag unanswered, a live flagged row of the item is still held
 * here: what breaks the rule that its source is still kept, in memory and at rest, goes into [problems].
 */
async function keptWhileFlagged(g: MatrixRig, x: string, newer: string, problems: string[]): Promise<void> {
  const step = "the copy taken, the flag's clear unanswered";
  if (!g.copiesOf(x).some((r) => g.openRow(r).login?.password === newer)) problems.push(`${step}: rig: no copy of the newer version was taken`);
  if (g.server.items.get(x)?.conflict !== true) problems.push(`${step}: rig: the item is not flagged on the server`);
  const s = g.bob.store.copySourceOf(x);
  const inMemory = s === null ? null : (g.openRow({ ...g.server.items.get(x)!, deleted: false, blob: s.blob, formatVersion: s.formatVersion }).login?.password ?? null);
  if (inMemory !== newer) problems.push(`${step}: the source kept holds ${JSON.stringify(inMemory)}, not the newer version`);
  const kept = (await sourcesAtRest(x)).map((source) => g.openRow(source).login?.password ?? null);
  if (kept.length !== 1 || kept[0] !== newer) problems.push(`${step}: the source at rest holds ${JSON.stringify(kept)}, not the newer version`);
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

/**
 * The sources at rest in Bob's offline copy of the copies owed from versions of [x], exactly as they are (none: an empty
 * list), one row for each version. Read with a connection of its own, as another tab would.
 */
async function sourcesAtRest(x: string): Promise<WireItem[]> {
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
    return rows.filter((row) => row.key.startsWith("item.copysource.") && (row.value as { itemId?: unknown } | null)?.itemId === x).map((row) => row.value as WireItem);
  } finally {
    db.close();
  }
}

/** Bob's page closed: the store lets go of its offline copy, which stays. */
function close(g: MatrixRig): void {
  g.bob.store.close();
  g.cache?.close();
}

/**
 * Bob's page loaded again from his offline copy without its first sync, as [g.bob], kept in [sessions]. [closing]: the
 * copy's commits fail while it holds.
 */
async function load(g: MatrixRig, sessions: Browser[], closing?: { fail: boolean }): Promise<void> {
  const cache = await openVaultCache(BOB);
  const again = await browser(g.server, g.bob.person, g.bob.contacts, { cache: closing === undefined ? cache : commitsFail(cache, closing), again: g.bob.profile, sync: false });
  expect(again.account.hasVault(g.shared), "rig: the page loaded again holds the shared vault's key").toBe(true);
  g.bob = again;
  g.cache = cache;
  sessions.push(again);
  await openAskGrace(again.store);
}

/**
 * The check server, answering a put over a deleted row as a server answers one that brings the item back, while
 * [bringsBack] is set: the item comes back (stored unflagged), and the answer is `conflict` with the deletion's mark.
 * While [losesAnswerFor] answers true for one of a push's mutations, the push is stored and its answer is lost (the
 * fetch rejects after the server took it). [after] is told of each push once it is stored.
 */
class MatrixServer extends CheckServer {
  bringsBack = false;
  losesAnswerFor: ((m: Mutation) => boolean) | null = null;
  after: ((mutations: Mutation[]) => void) | null = null;

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]): Promise<PushResponse> => {
      const prev = new Map(mutations.map((m) => [m.mutationId, this.items.get(m.itemId)]));
      const resp = await push(mutations);
      this.after?.(mutations);
      const loses = this.losesAnswerFor;
      if (loses !== null && mutations.some((m) => loses(m))) throw new TypeError("Failed to fetch");
      if (!this.bringsBack) return resp;
      for (const r of resp.results) {
        const m = mutations.find((y) => y.mutationId === r.mutationId);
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

type MatrixRig = CheckRig & { server: MatrixServer };

/** The check rig's two browsers and shared vault, set up as checkRig sets them up, on a {@link MatrixServer}. */
async function matrixRig(): Promise<MatrixRig> {
  const server = new MatrixServer();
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
  return new CheckRig(server, alice, bob, shared, true, cache) as MatrixRig;
}
