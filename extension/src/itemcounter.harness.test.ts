// node --test. The per-item counter in the extension (spec 02 §2, §3, §7; spec 03 §5), through the real background.ts
// driven by testing/bgharness.ts. An item's seal binds its vault, its id and its format version, not its rev, so a server
// that keeps old versions can serve one again, or a deleted item, under a new rev. The sealed document carries a counter:
// every seal writes one above the highest the worker knows for the item, the worker keeps a high-water mark per item in
// its trusted store (beside the item homes), and a version below the mark is never filled. The extension pulls the
// whole list at every pull, with no cursor, so the guard holds on every pull. The rows a server serves are sealed here
// (testing/itemcounterkit.ts) with the counter each test chooses; the counters the worker writes are read here from the
// envelopes it sent.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { askOff, settle, signedInWorld } from "./testing/bgharness.ts";
import { CEILING, DELETED, marksUnknown, markOf, OLDER, told } from "./testing/itemcounterseam.ts";
import {
  caughtAndSaved,
  counterIn,
  counterServer,
  filled,
  listedNames,
  loginAt,
  marksKey,
  openedDoc,
  passwordAt,
  reviveLast,
  seedAt,
  seedRaw,
  sealWithCounter,
  sent,
  serveAt,
  SITE,
  statusOf,
  tombstone,
} from "./testing/itemcounterkit.ts";
import { conflictCopyId } from "./conflictcopy.ts";

/** An unlocked session over one login of the personal vault: [seed] puts it in the account's snapshot (by default at
 *  counter [k]), and the kit's server is installed. */
async function heldAt(k: number | null, seed: (acct: any) => string = (acct) => seedAt(acct, acct.personalVaultId, loginAt(k ?? 0), k)) {
  let x = "";
  const made: any = await signedInWorld({ setup: ({ acct }: any) => void (x = seed(acct)) });
  // The ask before a show is not the subject here (askagain.worker.harness.test.ts, askticker.harness.test.ts).
  await askOff(made.w, made.acct.password);
  const kit = counterServer(made.server, made.acct);
  const personal = made.acct.personalVaultId as string;
  const vk = made.acct.vaultKeys.get(personal);
  /** The counter of a put the worker sent. */
  const counterOfPut = (m: any) => counterIn(vk, m.vaultId, m.itemId, m.item.formatVersion, m.item.blob);
  /** The puts of [itemId] the worker sent, in order. */
  const putsOf = (itemId: string) => sent(made.server).filter((m: any) => m.op === "put" && m.itemId === itemId);
  return { ...made, kit, x, vk, personal, counterOfPut, putsOf };
}

/** The password the popup shows for [itemId] on an explicit reveal. */
const shown = async (w: any, itemId: string) => (await w.popup({ type: "reveal", itemId, host: SITE, explicit: true })).secret?.password;

// ==== an older version served again ====

test("an older version served under a new rev is never filled: the newer one stays, the mark stays, and the status answer says so once", async () => {
  const { w, world, acct, x, personal } = await heldAt(5);
  assert.equal(await filled(w), passwordAt(5), "rig: the version at 5 is filled");
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync"); // a whole list, as every pull of the extension is
  assert.equal(await filled(w), passwordAt(5), "the newer version stays the one filled, never the one at 3");
  assert.equal(await shown(w, x), passwordAt(5), "and the one the popup shows");
  assert.deepEqual(told(await statusOf(w)), [{ vaultId: personal, reason: OLDER, count: 1 }], "the status answer carries one notice: the vault, the reason, one item");
  assert.deepEqual(markOf(world, acct.userId, x), { v: 5, deleted: false }, "the mark stays where it was, in the trusted store");
  await w.alarm("resync");
  assert.equal(await filled(w), passwordAt(5), "the same row served again changes nothing");
  assert.deepEqual(told(await statusOf(w)), [{ vaultId: personal, reason: OLDER, count: 1 }], "and is not counted again");
});

test("after a worker restart, the version filled is still the newer one", async () => {
  const { w, world, acct, x } = await heldAt(5);
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  await settle(80); // the pull's sealed snapshot reaches storage.session
  const next: any = await world.start(); // the browser stopped the worker and started it again
  assert.equal((await statusOf(next)).unlocked, true, "rig: the session is restored unlocked");
  await next.alarm("resync");
  assert.equal(await filled(next), passwordAt(5), "never the version at 3");
});

test("after a lock and an unlock, an older version with no version held is never listed or filled, and the status answer says so", async () => {
  const { w, acct, x, personal } = await heldAt(5);
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  await w.popup({ type: "lock" });
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true, "rig: unlocked again");
  assert.equal(await filled(w), undefined, "a row below the mark that no held version can stand for is never filled");
  assert.deepEqual(await listedNames(w), [], "nor listed");
  assert.deepEqual(told(await statusOf(w)), [{ vaultId: personal, reason: OLDER, count: 1 }]);
});

// ==== a deleted item served again ====

test("a deleted item served live again at its mark is never filled, its mark stands deleted, and the status answer says so", async () => {
  const { w, world, acct, x, personal } = await heldAt(5);
  tombstone(acct, x);
  await w.alarm("resync");
  assert.equal(await filled(w), undefined, "rig: the deletion applied");
  assert.deepEqual(markOf(world, acct.userId, x), { v: 5, deleted: true }, "the mark keeps the item's highest counter, deleted");
  reviveLast(acct, x);
  await w.alarm("resync");
  assert.equal(await filled(w), undefined, "the item stays deleted: never filled");
  assert.deepEqual(await listedNames(w), [], "nor listed");
  assert.deepEqual(told(await statusOf(w)), [{ vaultId: personal, reason: DELETED, count: 1 }]);
  assert.deepEqual(markOf(world, acct.userId, x), { v: 5, deleted: true });
});

test("control: a deleted item restored elsewhere, at a counter above its mark, comes back", async () => {
  const { w, acct, x } = await heldAt(5);
  tombstone(acct, x);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(6), 6);
  await w.alarm("resync");
  assert.equal(await filled(w), passwordAt(6));
  assert.deepEqual(told(await statusOf(w)), []);
});

// ==== what a seal writes ====

test("a captured save over an item at 5 is sealed at 6, and the next pull of it says nothing", async () => {
  const { w, x, putsOf, counterOfPut } = await heldAt(5);
  const { saved } = await caughtAndSaved(w, "shop-new");
  assert.equal(saved.ok, true, "rig: the save is said as saved");
  const put = putsOf(x).at(-1);
  assert.ok(put, "rig: the save sent a put of the item");
  assert.equal(counterOfPut(put), 6, "one above the counter it was made over");
  await w.alarm("resync");
  assert.equal(await filled(w), "shop-new", "the server's row, which is this save, is filled");
  assert.deepEqual(told(await statusOf(w)), [], "a row of the worker's own save is no replay");
});

test("a save after a replay goes from the delivered rev, is built on the newer version, and is sealed one above the mark", async () => {
  const { w, acct, x, vk, personal, putsOf, counterOfPut } = await heldAt(5, (a) => seedAt(a, a.personalVaultId, { ...loginAt(5), notes: "version 5" }, 5));
  const replayed = serveAt(acct, x, { ...loginAt(3), notes: "version 3" }, 3);
  // The rev the replay was delivered at, read now: the save below changes the same row object the kit serves.
  const deliveredRev = replayed.rev;
  await w.alarm("resync");
  const { saved } = await caughtAndSaved(w, "shop-new");
  assert.equal(saved.ok, true, "rig: the save is said as saved");
  const put = putsOf(x).at(-1);
  assert.equal(put.baseItemRev, deliveredRev, "the save goes from the rev the server holds");
  assert.equal(counterOfPut(put), 6, "one above the mark");
  assert.equal(openedDoc(vk, personal, x, put.item.formatVersion, put.item.blob).notes, "version 5", "built on the newer version, never on the replay");
});

test("a conflict copy made by a save lands at 1 under its own id, the save itself one above the mark, and the saving worker is told of no replay", async () => {
  const { w, server, acct, kit, x, vk, personal, counterOfPut } = await heldAt(5);
  // Another device changed the same login meanwhile, to the version at 7: the server applies this save over it, flags
  // its row and hands that version back.
  kit.conflictNext = { itemId: x, vaultId: personal, rev: acct.rev + 1, deleted: false, formatVersion: 1, updatedAt: Date.UTC(2026, 10, 30, 12), blob: sealWithCounter(vk, personal, x, loginAt(7), "7") };
  const before = sent(server).length;
  const { saved } = await caughtAndSaved(w, "shop-new");
  assert.equal(saved.ok, true, "rig: a conflict is a landed write");
  const writes = sent(server).slice(before);
  assert.equal(writes.length, 2, "rig: the save, then a copy of the other version");
  const [own, copy] = writes;
  assert.equal(counterOfPut(own), 6, "the save is sealed one above the mark");
  assert.equal(copy.itemId, conflictCopyId(x, acct.items.find((r: any) => r.itemId === x).rev), "rig: the copy takes the id derived from the save's new rev");
  assert.equal(counterOfPut(copy), 1, "the counter belongs to the copy's own id: it starts at 1, never at the displaced version's number");
  assert.equal(openedDoc(vk, personal, copy.itemId, copy.item.formatVersion, copy.item.blob).login.password, passwordAt(7), "rig: the copy holds the other version");
  await w.alarm("resync");
  assert.equal(await filled(w, "shop"), "shop-new", "the server's row, this save, is the item");
  assert.deepEqual(told(await statusOf(w)), [], "a row of the worker's own landed save is no replay, flagged or not");
});

test("at the ceiling a save writes the ceiling again, never past it", async () => {
  const { w, x, putsOf, counterOfPut } = await heldAt(CEILING - 1);
  assert.equal((await caughtAndSaved(w, "shop-c1")).saved.ok, true);
  await w.alarm("resync");
  assert.equal((await caughtAndSaved(w, "shop-c2")).saved.ok, true);
  assert.deepEqual(putsOf(x).map(counterOfPut), [CEILING, CEILING]);
  await w.alarm("resync");
  assert.equal(await filled(w), "shop-c2", "an equal counter is taken");
  assert.deepEqual(told(await statusOf(w)), []);
});

for (const token of ['"9"', "-1", "1.5"]) {
  test(`a counter that is not a whole number (${token}) opens and fills, reads as 0, and the next save is sealed at 1`, async () => {
    const { w, world, acct, x, putsOf, counterOfPut } = await heldAt(null, (a) => seedRaw(a, a.personalVaultId, loginAt(1), token));
    assert.equal(await filled(w), passwordAt(1), "a counter that is not one is never a shape problem");
    assert.deepEqual(markOf(world, acct.userId, x), { v: 0, deleted: false }, "it reads as 0");
    assert.equal((await caughtAndSaved(w, "shop-new")).saved.ok, true);
    assert.equal(counterOfPut(putsOf(x).at(-1)), 1, "one above 0");
  });
}

test("an item with no counter reads as 0, is marked at 0, and its first save is sealed at 1", async () => {
  const { w, world, acct, x, putsOf, counterOfPut } = await heldAt(null, (a) => seedAt(a, a.personalVaultId, loginAt(1), null));
  assert.equal(await filled(w), passwordAt(1), "an item written before the counter existed fills as before");
  assert.deepEqual(markOf(world, acct.userId, x), { v: 0, deleted: false }, "its first sight records a mark of 0");
  assert.equal((await caughtAndSaved(w, "shop-new")).saved.ok, true);
  assert.equal(counterOfPut(putsOf(x).at(-1)), 1);
});

// ==== the record of marks unreadable ====

test("the record of item marks unreadable, with no version held: what is served is set aside, never filled or listed, the record is never written over, and the status answer says so", async () => {
  const { w, world, acct, x } = await heldAt(5);
  await w.alarm("resync");
  await w.popup({ type: "lock" });
  const key = marksKey(world, acct.userId);
  const damaged = { v: "not a record of marks" };
  world.trusted().set(key, structuredClone(damaged));
  serveAt(acct, x, loginAt(3), 3);
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true, "rig: unlocked again");
  assert.equal(await filled(w), undefined, "with the marks unreadable and no version held, what is served is set aside: never filled");
  assert.deepEqual(await listedNames(w), [], "nor listed");
  assert.equal(marksUnknown(await statusOf(w)), true, "the status answer says the marks could not be read");
  await w.alarm("resync");
  assert.deepEqual(world.trusted().get(key), damaged, "the unreadable record is never written over: unknown, never empty");
});

// ==== controls: green before the change and after it ====

test("control: an honest edit made elsewhere, served at a higher counter, is filled", async () => {
  const { w, acct, x } = await heldAt(5);
  serveAt(acct, x, loginAt(6), 6);
  await w.alarm("resync");
  assert.equal(await filled(w), passwordAt(6));
  assert.deepEqual(told(await statusOf(w)), []);
});

test("control: a blob sealed for another item opens nowhere", async () => {
  const { w, acct, vk, personal } = await heldAt(5);
  const y = crypto.randomUUID();
  const z = crypto.randomUUID();
  acct.items.push({ itemId: z, vaultId: personal, rev: ++acct.rev, deleted: false, formatVersion: 1, blob: sealWithCounter(vk, personal, y, loginAt(9, "other"), "9") });
  await w.alarm("resync");
  assert.deepEqual(await listedNames(w), ["shop"], "the seal binds the item's id");
});
