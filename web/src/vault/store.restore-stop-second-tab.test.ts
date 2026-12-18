// A second tab on a copy that another tab of the same browser stopped after a jump of the server's counter
// (restorestop.ts), where the browser's storage refused the localStorage mark: this tab
// knows of the stop only from the copy's own mark. Each road of the store that sends or writes asks that mark first, so
// it sends nothing, writes nothing into the copy, and answers the stop's refusal. Over the real store, copy and log
// store and the shared fake server. A server that serves another page is out of reach of every case here.
import "fake-indexeddb/auto";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { AttachmentRef, ItemDoc } from "../api/types";
import { toB64, utf8 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { VaultKeyNotVerifiedError } from "./account";
import { ALICE, BOB, browser, type Browser, contact, FakeSyncServer, freezeByRecord, freshDb, person } from "./fakesyncserver.testkit";
import { openVaultCache, type VaultCache } from "./idbcache";
import { openAskGrace } from "./askanswer.testkit";
import { CopyBeingRemovedError, markCopyBeingRemoved } from "./policywipe";
import { RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "./restorestop";
import { MoveStoppedError, MoveWaitingError, NoPersonalVaultError, READ_ONLY_RESTORED_REFUSED, ReadOnlyCopyError, ServerCounterJumpedError } from "./store";

const CAROL = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const RESTORE_JUMP = 1_000_000_000;

/** A fake server that counts the attached files asked of it (a person's own vault's files included). */
class CountingServer extends FakeSyncServer {
  downloads = 0;
  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const s = this;
    return {
      ...w,
      async downloadAttachment(id: string): Promise<Uint8Array> {
        s.downloads++;
        const a = s.attachments.get(id);
        if (a !== undefined && s.personals.get(a.vaultId) === userId) return a.body.slice();
        return w.downloadAttachment(id);
      },
    };
  }
}

/** The browser's localStorage, one per test, refusing every write of the stop's mark (its quota spent for it). */
function webStorage(): Storage {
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
      if (k.startsWith(RESTORE_STOP_PREFIX)) throw new Error("QuotaExceededError");
      m.set(k, v);
    },
  } as Storage;
}

const itemOf = (who: Browser, name: string) => who.store.list().find((i) => i.doc.name === name)!;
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
 * Bob's browser with its copy: a writer of Alice's shared vault "Family" (with "bank", and "deeds" with a file), an item
 * of his own in the trash ("spare"), and a second share of Alice's ("Trip") waiting for his answer. His store here is
 * the second tab: it was open before the stop.
 */
async function scene() {
  const server = new CountingServer();
  server.keepsTrash = true;
  const a = person(ALICE);
  const b = person(BOB);
  const c = person(CAROL);
  const alice = await browser(server, a, [contact(b, "Bob"), contact(c, "Carol")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache: await openVaultCache(BOB) });
  const old = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(old, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, old);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await bob.store.sync();
  await saveWithFile(bob, "deeds", old);
  const personal = bob.account.personalVaultId;
  const spareDoc: ItemDoc = { type: "note", name: "spare", notes: "x" } as ItemDoc;
  await bob.store.save(null, spareDoc, [], undefined, personal);
  const spare = itemOf(bob, "spare").itemId;
  await bob.store.remove(spare);
  const trip = await alice.store.createSharedVault("Trip");
  await alice.store.addVaultMember(trip, BOB, "writer");
  await bob.store.sync();
  expect(bob.shared.pendingAsks().map((x) => x.vaultId)).toEqual([trip]);
  let pinAsks = 0;
  bob.store.attachPinRefresh(async () => {
    pinAsks++;
  });
  return { server, alice, bob, old, trip, personal, spare, spareDoc, pinAsks: () => pinAsks };
}
type Scene = Awaited<ReturnType<typeof scene>>;

/** Another tab of Bob's, on the same copy, meets the jump at its sync: it writes the copy's own mark (the localStorage one is refused). */
async function stoppedInAnotherTab(s: Scene): Promise<void> {
  const tab = await browser(s.server, s.bob.person, s.bob.contacts, { cache: await openVaultCache(BOB), again: s.bob.profile, sync: false });
  s.server.restoreTo(s.server.snapshot(), RESTORE_JUMP);
  expect(await outcomeOf(tab.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
  // What the other tab holds for itself lives in that tab's memory; here both tabs share one module, so it is let go.
  resetRestoreStopHoldsForTest();
  expect(restoreStopped(BOB), "the browser refused the localStorage mark").toBe(false);
  expect(s.bob.store.isReadOnlyCopy(), "this tab has not read the copy's mark yet").toBe(false);
}

async function copyRows(cache: VaultCache): Promise<unknown> {
  return {
    cursor: await cache.cursor(),
    items: (await cache.envelopes()).map((e) => [e.itemId, e.rev, e.deleted]).sort(),
    held: (await cache.heldVaults()).map((h) => [h.vault.vaultId, h.expungeAt, h.items.length]).sort(),
    pending: (await cache.pending()).map((m) => m.mutationId).sort(),
    staged: (await cache.stagedDenied()).map((m) => m.mutationId).sort(),
  };
}

/** Everything the server holds or was asked, as a value to compare before and after a road. */
const serverState = (s: Scene) => ({
  writes: s.server.writes.length,
  syncs: s.server.syncs,
  downloads: s.server.downloads,
  files: s.server.attachments.size,
  rows: [...s.server.items.entries()].map(([id, row]) => JSON.stringify([id, row])).sort(),
  logs: JSON.stringify([...s.server.logs.entries()]),
  pinAsks: s.pinAsks(),
});

/** Each road of the second tab, prepared before the stop; its call is made after it. */
const ROADS: readonly (readonly [string, (s: Scene) => () => Promise<unknown>])[] = [
  ["bring an item back from the trash", (s) => () => s.bob.store.restoreDeleted(s.spare, s.personal, s.spareDoc)],
  ["delete an item for good", (s) => () => s.bob.store.purgeDeleted(s.spare, s.personal)],
  ["an import", (s) => () => s.bob.store.importDocs([{ itemId: crypto.randomUUID(), doc: { type: "note", name: "imported", notes: "y" } as ItemDoc }])],
  ["delete an item", (s) => () => s.bob.store.remove(itemOf(s.bob, "bank").itemId)],
  ["copy a held vault to Personal", (s) => () => s.bob.store.copyHeldToPersonal(s.old)],
  ["copy a vault's set-aside items to Personal", (s) => () => s.bob.store.copySetAsideToPersonal(s.old)],
  ["rename a vault", (s) => () => s.bob.store.renameVault(s.old, "Family 2")],
  [
    "a copy of an item with a file out to the personal vault",
    (s) => {
      const g = s.bob.store.newMoveGesture(itemOf(s.bob, "deeds").itemId, s.personal, false);
      return () => s.bob.store.runGesture(g);
    },
  ],
  ['"Copy all to Personal"', (s) => () => s.bob.store.copyAllToPersonal(s.old)],
  ["send a held deletion of a vault", (s) => () => s.bob.store.sendHeldDeletion(s.old)],
  ["the late copy into a move", (s) => () => s.bob.store.copyLateIntoMove(s.old)],
  ['"Move everything to a new vault"', (s) => () => s.bob.store.moveEverything(s.old, { name: "Family 2", add: [] })],
  ["an entry of a vault's history (leaving it)", (s) => () => s.bob.store.leaveSharedVault(s.old)],
  [
    "the answer to a share",
    (s) => {
      const ask = s.bob.shared.pendingAsks()[0]!;
      return () => s.bob.shared.answer(ask, true);
    },
  ],
];

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
});
afterEach(() => {
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});

describe("a second tab on a copy another tab stopped, the localStorage mark refused", () => {
  for (const [what, prepare] of ROADS) {
    it(`${what}: the stop's refusal, nothing sent and nothing written into the copy, and the tab freezes`, async () => {
      const s = await scene();
      const road = prepare(s);
      await stoppedInAnotherTab(s);
      const cache = await openVaultCache(BOB);
      const rows = await copyRows(cache);
      const before = serverState(s);
      const answer = await outcomeOf(road());
      expect(answer).toBeInstanceOf(ReadOnlyCopyError);
      expect((answer as ReadOnlyCopyError).reason).toBe("restored");
      expect((answer as Error).message).toBe(READ_ONLY_RESTORED_REFUSED);
      expect(serverState(s)).toEqual(before);
      expect(await copyRows(cache)).toEqual(rows);
      expect(s.bob.store.readOnlyCopyReason()).toBe("restored");
    });
  }

  it("a file's download (a read): its request leaves once, the copy's mark is read beside it, and nothing of its answer is opened: the stop's refusal, and the tab freezes", async () => {
    const s = await scene();
    const deeds = itemOf(s.bob, "deeds");
    await stoppedInAnotherTab(s);
    const downloads = s.server.downloads;
    await openAskGrace(s.bob.store);
    const answer = await outcomeOf(s.bob.store.downloadAttachment(deeds, deeds.doc.attachments![0]!));
    expect(s.server.downloads).toBe(downloads + 1);
    expect(answer).toBeInstanceOf(ReadOnlyCopyError);
    expect((answer as ReadOnlyCopyError).reason).toBe("restored");
    expect(s.bob.store.readOnlyCopyReason()).toBe("restored");
  });

  it("the same download in a tab that is not stopped is sent and opens the file (the control)", async () => {
    const s = await scene();
    const deeds = itemOf(s.bob, "deeds");
    const downloads = s.server.downloads;
    await openAskGrace(s.bob.store);
    expect(await outcomeOf(s.bob.store.downloadAttachment(deeds, deeds.doc.attachments![0]!))).toBe("resolved");
    expect(s.server.downloads).toBe(downloads + 1);
    expect(s.bob.store.isReadOnlyCopy()).toBe(false);
  });

  it("a sync: the copy's mark is read before the pin is refreshed, so nothing is asked, and the tab freezes", async () => {
    const s = await scene();
    // Before the stop, a sync of this tab refreshes the pin first.
    await s.bob.store.sync();
    expect(s.pinAsks()).toBeGreaterThan(0);
    await stoppedInAnotherTab(s);
    const cache = await openVaultCache(BOB);
    const rows = await copyRows(cache);
    const before = serverState(s);
    expect(await outcomeOf(s.bob.store.sync())).toBe("resolved");
    expect(serverState(s)).toEqual(before);
    expect(await copyRows(cache)).toEqual(rows);
    expect(s.bob.store.readOnlyCopyReason()).toBe("restored");
  });
});

/** The roads above that, in this scene, refuse by themselves before they send (no held copy, nothing set aside, no move, nothing held): each sends in a scene of its own below. */
const SEND_IN_THEIR_OWN_SCENE = new Set(["copy a held vault to Personal", "copy a vault's set-aside items to Personal", "send a held deletion of a vault", "the late copy into a move"]);

describe("the same roads in a tab that is not stopped change what the server holds or was asked, or the copy", () => {
  for (const [what, prepare] of ROADS.filter(([w]) => !SEND_IN_THEIR_OWN_SCENE.has(w))) {
    it(`${what}: something changes`, async () => {
      const s = await scene();
      const road = prepare(s);
      const cache = await openVaultCache(BOB);
      const before = JSON.stringify([serverState(s), await copyRows(cache)]);
      await outcomeOf(road());
      expect(restoreStopped(BOB)).toBe(false);
      expect(s.bob.store.isReadOnlyCopy()).toBe(false);
      expect(JSON.stringify([serverState(s), await copyRows(cache)])).not.toBe(before);
    });
  }
});

/** What [server] holds or was asked, and what [userId]'s copy holds, as one value. */
async function everythingOf(server: CountingServer, userId: string): Promise<string> {
  return JSON.stringify([
    server.writes,
    server.syncs,
    server.downloads,
    server.attachments.size,
    [...server.items.entries()].map(([id, row]) => JSON.stringify([id, row])).sort(),
    [...server.logs.entries()],
    await copyRows(await openVaultCache(userId)),
  ]);
}

/** Another tab of [who]'s, on the same copy, meets the jump at its sync and writes the copy's own mark only. */
async function stoppedBesides(server: CountingServer, who: Browser): Promise<void> {
  const tab = await browser(server, who.person, who.contacts, { cache: await openVaultCache(who.person.userId), again: who.profile, sync: false });
  server.restoreTo(server.snapshot(), RESTORE_JUMP);
  expect(await outcomeOf(tab.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
  // What the other tab holds for itself lives in that tab's memory; here both tabs share one module, so it is let go.
  resetRestoreStopHoldsForTest();
  expect(restoreStopped(who.person.userId), "the browser refused the localStorage mark").toBe(false);
  expect(who.store.isReadOnlyCopy(), "this tab has not read the copy's mark yet").toBe(false);
}

/** Alice owns "Family" ("bank" in it), Bob is a writer; both keep their copies. */
async function ownerScene() {
  const server = new CountingServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")], { cache: await openVaultCache(ALICE) });
  const bob = await browser(server, b, [contact(a, "Alice")], { cache: await openVaultCache(BOB) });
  const old = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(old, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, old);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await bob.store.sync();
  return { server, alice, bob, old };
}

/** [ownerScene], with Alice's "Move everything" stopped at the old vault's deletion, whose answer never came: it waits. */
async function moveWaiting() {
  const s = await ownerScene();
  s.server.unanswered = "delete";
  expect(await outcomeOf(s.alice.store.moveEverything(s.old, { name: "Family 2", add: [BOB] }))).toBeInstanceOf(MoveStoppedError);
  s.server.unanswered = null;
  expect(s.alice.store.moveDeleteWaiting(s.old)).toBe(true);
  return s;
}

/**
 * A road of [who] in a scene where, not stopped, it sends or writes. [road] hands its progress to the function it is
 * given where it reports any; [reports]: whether it does, so that "no progress" shows the road refused before it began.
 */
interface OwnScene {
  server: CountingServer;
  who: Browser;
  road: (onProgress: (done: number, total: number) => void) => Promise<unknown>;
  reports: boolean;
}

const OWN_SCENES: readonly (readonly [string, () => Promise<OwnScene>])[] = [
  [
    "copy a held vault to Personal (Bob removed from it by its owner)",
    async () => {
      const s = await ownerScene();
      await s.alice.store.removeVaultMember(s.old, BOB);
      await s.bob.store.sync();
      expect(s.bob.store.heldVaults().map((h) => h.vaultId)).toEqual([s.old]);
      return { server: s.server, who: s.bob, road: (p) => s.bob.store.copyHeldToPersonal(s.old, p), reports: true };
    },
  ],
  [
    "copy a vault's set-aside items to Personal (an item of Bob's own left out of a fresh list)",
    async () => {
      const s = await ownerScene();
      const pv = s.bob.profile.personalVaultId;
      await s.bob.store.save(null, { type: "login", name: "my-own", login: { username: "b", password: "second" } }, [], undefined, pv);
      await s.bob.store.sync();
      const id = itemOf(s.bob, "my-own").itemId;
      s.server.tamper = (r, _since, userId) => (userId !== BOB ? r : { ...r, items: r.items.filter((i) => i.itemId !== id) });
      s.server.forgetHistory();
      await s.bob.store.sync();
      expect(s.bob.store.itemsSetAside().map((x) => x.itemCount)).toEqual([1]);
      return { server: s.server, who: s.bob, road: (p) => s.bob.store.copySetAsideToPersonal(pv, p), reports: true };
    },
  ],
  [
    "send a held deletion of a vault (Alice's deletion whose answer never came, asked again after an unlock)",
    async () => {
      const s = await ownerScene();
      s.server.unanswered = "delete";
      expect(await outcomeOf(s.alice.store.deleteSharedVault(s.old))).not.toBe("resolved");
      s.server.unanswered = null;
      const again = await browser(s.server, s.alice.person, s.alice.contacts, { cache: await openVaultCache(ALICE), again: s.alice.profile });
      expect(again.store.notices().filter((n) => n.kind === "held-delete-ask").map((n) => n.vaultId)).toEqual([s.old]);
      return { server: s.server, who: again, road: () => again.store.sendHeldDeletion(s.old), reports: false };
    },
  ],
  [
    "the late copy into a move (the move's deletion stored after its answer was lost, an item saved meanwhile)",
    async () => {
      const s = await moveWaiting();
      await s.bob.store.save(null, { type: "note", name: "late", notes: "added after the copies" }, [], undefined, s.old);
      await s.alice.store.sync();
      const frame = (JSON.parse(s.alice.profile.storage.get(`andvari.log2.${ALICE}.${s.old}.pending`)!) as { frame: string }).frame;
      await s.server.wireFor(ALICE).appendLog(s.old, { entry: frame });
      await s.alice.store.sync();
      expect(s.alice.store.moveLate(s.old)).toMatchObject({ added: 1 });
      return { server: s.server, who: s.alice, road: (p) => s.alice.store.copyLateIntoMove(s.old, p), reports: true };
    },
  ],
  [
    "\"Move everything to a new vault\" of the owner's vault",
    async () => {
      const s = await ownerScene();
      return { server: s.server, who: s.alice, road: (p) => s.alice.store.moveEverything(s.old, { name: "Family 2", add: [BOB] }, p), reports: true };
    },
  ],
];

describe("roads where the vault really is held, set aside, in a move, or holding a deletion, so that they send", () => {
  for (const [what, make] of OWN_SCENES) {
    it(`${what}, not stopped: it sends or writes`, async () => {
      const o = await make();
      const before = await everythingOf(o.server, o.who.person.userId);
      const progress: string[] = [];
      await outcomeOf(o.road((done, total) => progress.push(`${done}/${total}`)));
      expect(o.who.store.isReadOnlyCopy()).toBe(false);
      expect(await everythingOf(o.server, o.who.person.userId)).not.toBe(before);
      expect(progress.length > 0).toBe(o.reports);
    });

    it(`${what}, on a second tab after another tab's stop (only the copy's mark): the stop's refusal, nothing sent or written, and the tab freezes`, async () => {
      const o = await make();
      await stoppedBesides(o.server, o.who);
      const before = await everythingOf(o.server, o.who.person.userId);
      const progress: string[] = [];
      const answer = await outcomeOf(o.road((done, total) => progress.push(`${done}/${total}`)));
      expect(answer).toBeInstanceOf(ReadOnlyCopyError);
      expect((answer as ReadOnlyCopyError).reason).toBe("restored");
      expect(progress).toEqual([]);
      expect(await everythingOf(o.server, o.who.person.userId)).toBe(before);
      expect(o.who.store.readOnlyCopyReason()).toBe("restored");
    });
  }
});

/**
 * A road that also meets a refusal of its own, made where the copy's mark is read: on a second tab after another tab's
 * stop, its answer is the stop's refusal; the same road on a tab not stopped answers its own refusal.
 */
interface OwnRefusal {
  server: CountingServer;
  who: Browser;
  /** Puts the road's own refusal in place (after the stop, where there is one). */
  arm: () => void | Promise<void>;
  road: () => Promise<unknown>;
  own: abstract new (...a: never[]) => Error;
}

const OWN_REFUSALS: readonly (readonly [string, () => Promise<OwnRefusal>])[] = [
  [
    "delete an item while the copy is being removed by a server's policy",
    async () => {
      const s = await scene();
      return { server: s.server, who: s.bob, arm: () => markCopyBeingRemoved(BOB), road: () => s.bob.store.remove(itemOf(s.bob, "bank").itemId), own: CopyBeingRemovedError };
    },
  ],
  [
    "a copy of an item of Bob's own into a vault that may not be written here (frozen by its record)",
    async () => {
      const s = await scene();
      await s.bob.store.save(null, { type: "note", name: "mine", notes: "m" } as ItemDoc, [], undefined, s.personal);
      const g = s.bob.store.newMoveGesture(itemOf(s.bob, "mine").itemId, s.old, false);
      await freezeByRecord(s.bob, s.old);
      return { server: s.server, who: s.bob, arm: () => {}, road: () => s.bob.store.runGesture(g), own: VaultKeyNotVerifiedError };
    },
  ],
  ...(
    [
      ["rename a vault whose move's deletion waits", (s, bank) => s.alice.store.renameVault(s.old, "Renamed")],
      ["bring an item of it back from the trash while its move's deletion waits", (s, bank) => s.alice.store.restoreDeleted(bank.itemId, s.old, bank.doc)],
      ["delete an item of it for good while its move's deletion waits", (s, bank) => s.alice.store.purgeDeleted(bank.itemId, s.old)],
      ["an entry of its history (a member's role) while its move's deletion waits", (s) => s.alice.store.setMemberRole(s.old, BOB, "reader")],
    ] as const satisfies readonly (readonly [string, (s: Awaited<ReturnType<typeof moveWaiting>>, bank: ReturnType<typeof itemOf>) => Promise<unknown>])[]
  ).map(
    ([what, run]) =>
      [
        what,
        async (): Promise<OwnRefusal> => {
          const s = await moveWaiting();
          const bank = itemOf(s.alice, "bank");
          return { server: s.server, who: s.alice, arm: () => {}, road: () => run(s, bank), own: MoveWaitingError };
        },
      ] as const,
  ),
  ...(
    [
      ["an import, in a session with no personal vault", (who: Browser) => who.store.importDocs([{ itemId: crypto.randomUUID(), doc: { type: "note", name: "imported", notes: "y" } as ItemDoc }])],
      ['"Copy all to Personal", in a session with no personal vault', (who: Browser, old: string) => who.store.copyAllToPersonal(old)],
    ] as const
  ).map(
    ([what, run]) =>
      [
        what,
        async (): Promise<OwnRefusal> => {
          const s = await scene();
          const tab = await browser(s.server, s.bob.person, s.bob.contacts, { cache: await openVaultCache(BOB), again: { ...s.bob.profile, personalVaultId: null as unknown as string }, sync: false });
          return { server: s.server, who: tab, arm: () => {}, road: () => run(tab, s.old), own: NoPersonalVaultError };
        },
      ] as const,
  ),
];

describe("a road that also meets a refusal of its own: on a second tab after another tab's stop, the stop's refusal comes first", () => {
  for (const [what, make] of OWN_REFUSALS) {
    it(`${what}, not stopped: its own refusal`, async () => {
      const o = await make();
      await o.arm();
      const answer = await outcomeOf(o.road());
      expect(answer).toBeInstanceOf(o.own);
      expect(o.who.store.isReadOnlyCopy()).toBe(false);
    });

    it(`${what}, after another tab's stop (only the copy's mark): the stop's refusal, nothing sent or written`, async () => {
      const o = await make();
      await stoppedBesides(o.server, o.who);
      await o.arm();
      const before = await everythingOf(o.server, o.who.person.userId);
      const answer = await outcomeOf(o.road());
      expect(answer).toBeInstanceOf(ReadOnlyCopyError);
      expect((answer as ReadOnlyCopyError).reason).toBe("restored");
      expect(await everythingOf(o.server, o.who.person.userId)).toBe(before);
    });
  }
});

describe('"Copy all to Personal" of an empty vault on a second tab with only the copy\'s mark', () => {
  async function emptyVault() {
    const s = await ownerScene();
    const empty = await s.alice.store.createSharedVault("Empty");
    await s.alice.store.addVaultMember(empty, BOB, "writer");
    await s.bob.store.sync();
    expect((await s.bob.shared.answer(s.bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
    await s.bob.store.sync();
    expect(s.bob.store.list().filter((i) => i.vaultId === empty)).toEqual([]);
    return { ...s, empty };
  }

  it("not stopped: it resolves, with nothing to copy", async () => {
    const s = await emptyVault();
    expect(await s.bob.store.copyAllToPersonal(s.empty)).toEqual({ copied: 0 });
    expect(s.bob.store.isReadOnlyCopy()).toBe(false);
  });

  it("after another tab's stop: the stop's refusal, nothing sent", async () => {
    const s = await emptyVault();
    await stoppedBesides(s.server, s.bob);
    const before = await everythingOf(s.server, BOB);
    const answer = await outcomeOf(s.bob.store.copyAllToPersonal(s.empty));
    expect(answer).toBeInstanceOf(ReadOnlyCopyError);
    expect((answer as ReadOnlyCopyError).reason).toBe("restored");
    expect(await everythingOf(s.server, BOB)).toBe(before);
  });
});
