// Where the browser's stop after a jump of the server's counter and the write gate of a shared vault meet. The stop: a
// browser with its offline copy that met the jump takes nothing and sends nothing until its person signs out. The write gate: a shared vault whose history lets nobody write to it here (frozen, or withheld)
// takes no item write. Where one save, deletion, move, upload or queue drain is asked both
// questions, both hold and the stop's is asked first: a stopped copy refuses with the
// stop's own refusal and sends nothing, whatever the vault; a copy that did not stop is refused by the write gate as
// before. Driven through the real VaultStore, SharedLogSession, VaultLogStore and IndexedDB copy against the shared fake
// server, with each standing and each stop reached as a browser reaches it.
import "fake-indexeddb/auto";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { AttachmentRef, ItemDoc } from "../api/types";
import { toB64, utf8 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { VaultKeyNotVerifiedError } from "./account";
import { ALICE, BOB, browser, type Browser, contact, FakeSyncServer, freshDb, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import { openAskGrace } from "./askanswer.testkit";
import { resetRestoreStopHoldsForTest, restoreStopped } from "./restorestop";
import { READ_ONLY_RESTORED_REFUSED, ReadOnlyCopyError, ServerCounterJumpedError } from "./store";

const CAROL = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";

/** The smallest jump the server's restore command makes. */
const RESTORE_JUMP = 1_000_000_000;

/**
 * The shared fake server, which can also be out of reach for item changes ([pushDown]: a request that never gets an
 * answer), and which serves a person the files of their own personal vault, as the real server does.
 */
class Server extends FakeSyncServer {
  pushDown = false;

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const s = this;
    return {
      ...w,
      async pushMutations(mutations: Parameters<typeof w.pushMutations>[0]) {
        if (s.pushDown) throw new TypeError("offline");
        return w.pushMutations(mutations);
      },
      async downloadAttachment(id: string): Promise<Uint8Array> {
        const a = s.attachments.get(id);
        if (a !== undefined && s.personals.get(a.vaultId) === userId) return a.body.slice();
        return w.downloadAttachment(id);
      },
    };
  }
}

/** The browser's localStorage: one per test, as a fresh browser profile has. [refusesWrites]: one whose quota is spent. */
function webStorage(refusesWrites = false): Storage {
  const m = new Map<string, string>();
  return {
    get length() {
      return m.size;
    },
    clear: () => m.clear(),
    getItem: (k: string) => m.get(k) ?? null,
    key: (i: number) => [...m.keys()][i] ?? null,
    removeItem: (k: string) => void m.delete(k),
    setItem: (k: string, v: string) => {
      if (refusesWrites) throw new Error("QuotaExceededError");
      m.set(k, v);
    },
  } as Storage;
}

type Standing = "frozen" | "withheld";

const idOf = (who: Browser, name: string): string => who.store.list().find((i) => i.doc.name === name)!.itemId;
const itemOf = (who: Browser, name: string) => who.store.list().find((i) => i.doc.name === name)!;

/** What a promise came to: "resolved", or what it rejected with. */
const outcomeOf = (p: Promise<unknown>): Promise<unknown> =>
  p.then(
    () => "resolved",
    (e: unknown) => e,
  );

async function saveWithFile(who: Browser, name: string, vaultId: string): Promise<void> {
  const data = utf8(`the file of ${name}`);
  const ref: AttachmentRef = { id: crypto.randomUUID(), name: "f", size: data.length, fileKey: toB64(randomBytes(32)) };
  await who.store.save(null, { type: "note", name, attachments: [ref] }, [{ id: ref.id, data }], undefined, vaultId);
}

/**
 * Alice owns "Family" with one login, "bank"; bob is a writer who accepted, carol a reader who accepted and then left
 * (bob's browser verified her leave). Bob keeps "deeds" (with a file) in the vault, "scrap" in its trash, and "photo"
 * (with a file) in his personal vault. Bob's browser keeps its offline copy, so a jump of the server's counter stops it.
 */
async function scene() {
  const server = new Server();
  server.keepsTrash = true;
  const a = person(ALICE);
  const b = person(BOB);
  const c = person(CAROL);
  const alice = await browser(server, a, [contact(b, "Bob"), contact(c, "Carol")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache: await openVaultCache(BOB) });
  const old = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(old, BOB, "writer");
  await alice.store.addVaultMember(old, CAROL, "reader");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, old);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await bob.store.sync();
  const carol = await browser(server, c, [contact(a, "Alice")]);
  expect((await carol.shared.answer(carol.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  const personal = bob.account.personalVaultId;
  await saveWithFile(bob, "deeds", old);
  await bob.store.save(null, { type: "note", name: "scrap", notes: "x" }, [], undefined, old);
  const scrapId = idOf(bob, "scrap");
  await bob.store.remove(scrapId);
  await saveWithFile(bob, "photo", personal);
  await bob.store.sync();
  const scrap = (await bob.store.deletedItems()).find((t) => t.itemId === scrapId);
  expect(scrap?.doc).toBeTruthy();
  const at = server.logs.get(old)!.length;
  await carol.store.leaveSharedVault(old);
  await bob.store.sync();
  expect(bob.shared.logs.verifiedState(old)?.head.seq).toBe(at);
  return { server, alice, bob, old, personal, at, scrapId, scrapDoc: scrap!.doc as ItemDoc };
}
type Scene = Awaited<ReturnType<typeof scene>>;

/** [s]'s vault turned [standing] on bob's browser, read by [reader] (bob's own tab, or another tab of his profile). */
async function close(s: Scene, standing: Standing, reader: Browser = s.bob): Promise<void> {
  if (standing === "frozen") {
    // Carol's leave, which bob verified, is taken out of the log, and alice's change is stored at its position.
    s.server.logs.set(s.old, s.server.logs.get(s.old)!.slice(0, s.at));
    await s.alice.store.setMemberRole(s.old, CAROL, "writer");
  } else {
    // The server serves the log only up to the entry before the one bob's account recorded.
    s.server.logCut.set(s.old, s.at - 1);
  }
  await reader.store.sync();
  expect(s.bob.shared.logs.status(s.old).kind).toBe(standing);
  expect(s.bob.account.logKeyRing().has(s.old)).toBe(true);
  expect(listed(s.bob.store, s.old)).toBe(true);
}

/** The write gate's question says no for [s]'s vault and yes for the personal vault: it would refuse the write too. */
function gateSaysNo(s: Scene): void {
  expect(s.bob.store.mayWrite(s.old)).toBe(false);
  expect(s.bob.store.mayWrite(s.personal)).toBe(true);
}

/** The operator puts the server back from a backup of what it holds now: its counter jumps, nothing else changes. */
function restoreServer(s: Scene): void {
  s.server.restoreTo(s.server.snapshot(), RESTORE_JUMP);
}

/** Every item row the server holds, for a comparison before and after. */
const rowsOf = (s: Scene): string[] => [...s.server.items.entries()].map(([id, row]) => JSON.stringify([id, row])).sort();

/** What [fn] answers, and every write the server was sent by it and by one more sync of bob's (all, and [s]'s vault's). */
async function tryRoad(s: Scene, fn: () => Promise<unknown>): Promise<{ answer: unknown; sent: string[]; all: string[] }> {
  const before = s.server.writes.length;
  const answer = await fn().then(
    (v) => ({ ok: v }),
    (e: unknown) => e,
  );
  await s.bob.store.sync();
  const all = s.server.writes.slice(before);
  return { answer, sent: all.filter((w) => w.endsWith(`:${s.old}`)), all };
}

/** The stop's own refusal of a write: the read-only copy's error with the stop's reason and the stop's sentence. */
const refusedByStop = (answer: unknown): void => {
  expect(answer).toBeInstanceOf(ReadOnlyCopyError);
  expect((answer as ReadOnlyCopyError).reason).toBe("restored");
  expect((answer as Error).message).toBe(READ_ONLY_RESTORED_REFUSED);
};

/** The write gate's refusal of a change of [vaultId]. */
const refusedByGate = (answer: unknown, vaultId: string): void => {
  expect(answer).toBeInstanceOf(VaultKeyNotVerifiedError);
  expect((answer as VaultKeyNotVerifiedError).vaultId).toBe(vaultId);
};

/**
 * Each road that writes an item into the vault or deletes one of it, and that asks both questions. [prepare] runs while
 * the vault can still be written (a screen keeps a gesture minted then) and returns the call.
 */
const ROADS: readonly (readonly [string, (s: Scene) => () => Promise<unknown>])[] = [
  [
    "deleting an item of it",
    (s) => {
      const bank = idOf(s.bob, "bank");
      return () => s.bob.store.remove(bank);
    },
  ],
  ['"Delete forever" of an item in its trash', (s) => () => s.bob.store.purgeDeleted(s.scrapId, s.old)],
  [
    "a change of an item with a new file attached (a save and an upload)",
    (s) => {
      const bank = itemOf(s.bob, "bank");
      const data = utf8("a new file");
      const ref: AttachmentRef = { id: crypto.randomUUID(), name: "f", size: data.length, fileKey: toB64(randomBytes(32)) };
      return () => s.bob.store.save(bank.itemId, { ...bank.doc, attachments: [ref] }, [{ id: ref.id, data }], undefined, s.old);
    },
  ],
  [
    "moving an item with a file into it from the personal vault (a move and an upload)",
    (s) => {
      const g = s.bob.store.newMoveGesture(idOf(s.bob, "photo"), s.old, true);
      return () => s.bob.store.runGesture(g);
    },
  ],
  [
    "moving an item out of it to the personal vault",
    (s) => {
      const g = s.bob.store.newMoveGesture(idOf(s.bob, "bank"), s.personal, true);
      return () => s.bob.store.runGesture(g);
    },
  ],
  ["bringing an item back from its trash", (s) => () => s.bob.store.restoreDeleted(s.scrapId, s.old, s.scrapDoc)],
  ["renaming it", (s) => () => s.bob.store.renameVault(s.old, "Renamed")],
  ["an import into it", (s) => () => s.bob.store.importDocs([{ itemId: crypto.randomUUID(), doc: { type: "note", name: "imported" } }], undefined, s.old)],
];

// Each test builds a full scene through the real stores with real crypto and waits on no clock; under heavy host load
// one took up to about 11 s. The limit gives about 2.7x that.
const SCENE_LIMIT_MS = 30_000;
// A test cut off by its limit keeps running: its body is awaited after it, before anything is reset. It may take as
// long again as the limit.
const SETTLE_LIMIT_MS = 2 * SCENE_LIMIT_MS;

/** The body of the test now running, until it settles: a late body writes the stop into whatever storage is current. */
let inFlight: Promise<unknown> | null = null;

/** [body], recorded as the test in flight, so that nothing of the next test starts before it has settled. */
const owned =
  (body: () => Promise<void>): (() => Promise<void>) =>
  () => {
    const p = body();
    inFlight = p;
    return p;
  };

describe("the browser's stop and the write gate of a shared vault, asked of the same write", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    freshDb();
    vi.stubGlobal("localStorage", webStorage());
  });
  afterEach(async () => {
    const late = inFlight;
    inFlight = null;
    if (late !== null) await late.catch(() => undefined);
    vi.unstubAllGlobals();
    resetRestoreStopHoldsForTest();
  }, SETTLE_LIMIT_MS);

  for (const standing of ["frozen", "withheld"] as const) {
    describe(`a shared vault ${standing} here, its key held`, () => {
      for (const [what, prepare] of ROADS) {
        it(`${what}, on a copy stopped at its own sync: the stop's refusal, and nothing at all is sent`, { timeout: SCENE_LIMIT_MS }, owned(async () => {
          const s = await scene();
          const road = prepare(s);
          await close(s, standing);
          restoreServer(s);
          expect(await outcomeOf(s.bob.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
          expect(s.bob.store.readOnlyCopyReason()).toBe("restored");
          // Still a vault the write gate says no for: both questions would refuse this write.
          expect(s.bob.shared.logs.status(s.old).kind).toBe(standing);
          gateSaysNo(s);
          const rows = rowsOf(s);
          const files = s.server.attachments.size;
          const syncs = s.server.syncs;
          const r = await tryRoad(s, road);
          refusedByStop(r.answer);
          expect(r.all).toEqual([]);
          expect(s.server.syncs).toBe(syncs);
          expect(s.server.attachments.size).toBe(files);
          expect(rowsOf(s)).toEqual(rows);
        }));

        it(`${what}, on a copy another tab stopped (its mark in this browser's storage): the stop's refusal, and nothing at all is sent`, { timeout: SCENE_LIMIT_MS }, owned(async () => {
          const s = await scene();
          const road = prepare(s);
          await close(s, standing);
          // A second tab of bob's profile over the same copy meets the jump; this tab has not looked since.
          const tab = await browser(s.server, s.bob.person, s.bob.contacts, { cache: await openVaultCache(BOB), again: s.bob.profile, sync: false });
          restoreServer(s);
          expect(await outcomeOf(tab.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
          expect(restoreStopped(BOB)).toBe(true);
          expect(s.bob.store.isReadOnlyCopy()).toBe(false);
          gateSaysNo(s);
          const rows = rowsOf(s);
          const files = s.server.attachments.size;
          const syncs = s.server.syncs;
          const r = await tryRoad(s, road);
          refusedByStop(r.answer);
          expect(s.bob.store.readOnlyCopyReason()).toBe("restored");
          expect(r.all).toEqual([]);
          expect(s.server.syncs).toBe(syncs);
          expect(s.server.attachments.size).toBe(files);
          expect(rowsOf(s)).toEqual(rows);
        }));

        it(`${what}, on a copy that did not stop: refused by the write gate as before, nothing sent for the vault`, { timeout: SCENE_LIMIT_MS }, owned(async () => {
          const s = await scene();
          const road = prepare(s);
          await close(s, standing);
          expect(s.bob.store.isReadOnlyCopy()).toBe(false);
          const rows = rowsOf(s);
          const files = s.server.attachments.size;
          const r = await tryRoad(s, road);
          refusedByGate(r.answer, s.old);
          expect(r.sent).toEqual([]);
          expect(s.server.attachments.size).toBe(files);
          expect(rowsOf(s)).toEqual(rows);
          expect(s.bob.store.isReadOnlyCopy()).toBe(false);
        }));
      }

      describe("the queue's drain, holding a queued change of this vault and one of the personal vault", () => {
        /** Bob's two changes queued while both vaults could be written (the server out of reach), then the vault closed by another tab. */
        async function queued(): Promise<{ s: Scene; bank: string; photo: string }> {
          const s = await scene();
          // The browser lets a change wait to be sent only where its storage is persistent.
          vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
          const bank = itemOf(s.bob, "bank");
          const photo = itemOf(s.bob, "photo");
          await openAskGrace(s.bob.store);
          s.server.pushDown = true;
          await s.bob.store.save(bank.itemId, { ...s.bob.store.openItem(bank.itemId)!.doc, name: "bank-queued" }, [], undefined, s.old);
          await s.bob.store.save(photo.itemId, { ...s.bob.store.openItem(photo.itemId)!.doc, name: "photo-queued" }, [], undefined, s.personal);
          s.server.pushDown = false;
          expect((await (await openVaultCache(BOB)).pending()).map((m) => m.itemId).sort()).toEqual([bank.itemId, photo.itemId].sort());
          // Another tab of bob's (without the copy, so its own sync drains nothing) reads the log and finds it closed.
          const tab = await browser(s.server, s.bob.person, s.bob.contacts, { again: s.bob.profile, sync: false });
          await close(s, standing, tab);
          return { s, bank: bank.itemId, photo: photo.itemId };
        }

        it("a copy stopped in another tab, only the copy's own mark kept (the browser's storage refused the other): nothing of the queue is sent", { timeout: SCENE_LIMIT_MS }, owned(async () => {
          const { s, bank, photo } = await queued();
          // What another tab's stop leaves when the browser's storage refuses its mark: the copy's own mark alone, written
          // under the copy's lock. This tab has not looked since.
          vi.stubGlobal("localStorage", webStorage(true));
          const other = await openVaultCache(BOB);
          const cursor = await other.cursor();
          expect(await other.setRestoreStop({ at: 1, cursor, served: cursor + RESTORE_JUMP })).toBe(true);
          expect(restoreStopped(BOB)).toBe(false);
          expect(s.bob.store.isReadOnlyCopy()).toBe(false);
          gateSaysNo(s);
          const rows = rowsOf(s);
          const writes = s.server.writes.length;
          const syncs = s.server.syncs;
          expect(await outcomeOf(s.bob.store.sync())).toBe("resolved");
          expect(s.bob.store.readOnlyCopyReason()).toBe("restored");
          expect(s.server.writes.slice(writes)).toEqual([]);
          expect(s.server.syncs).toBe(syncs);
          expect(rowsOf(s)).toEqual(rows);
          // Neither change is dropped: both still wait in the offline copy.
          expect((await (await openVaultCache(BOB)).pending()).map((m) => m.itemId).sort()).toEqual([bank, photo].sort());
        }));

        it("a copy that did not stop: the personal vault's change is sent, and this vault's stays queued, as before", { timeout: SCENE_LIMIT_MS }, owned(async () => {
          const { s, bank } = await queued();
          const writes = s.server.writes.length;
          expect(await outcomeOf(s.bob.store.sync())).toBe("resolved");
          expect(s.bob.store.isReadOnlyCopy()).toBe(false);
          expect(s.server.writes.slice(writes)).toEqual([`push:${s.personal}`]);
          expect((await (await openVaultCache(BOB)).pending()).map((m) => m.itemId)).toEqual([bank]);
        }));
      });
    });
  }
});
