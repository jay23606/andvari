// node --test. What the worker tells of the items the per-item counter kept off, as its status answer carries it (the
// popup's words are itemreplay.ts's), through the real background.ts driven by testing/bgharness.ts:
// - each item counted once per vault and case, whatever number of its rows or revs was kept off;
// - an item set aside (nothing held for it) counted apart from one whose newer version stays, also in the same vault and
//   pull, and also where the record of marks does not read;
// - what was told kept with the session across a worker restart, until the lock;
// - a line the person dismissed: hidden until the lock, and only for what was shown, with nothing sent to the server and
//   no item changed; never by a page.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { ITEM_REPLAY_DELETED, ITEM_REPLAY_OLDER } from "./itemcounter.ts";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { counterServer, filled, loginAt, marksKey, passwordAt, reviveLast, seedAt, serveAt, SITE, statusOf, TAB, tombstone } from "./testing/itemcounterkit.ts";

/**
 * An unlocked session over two logins of the personal vault, "shop" (x) and "bank" (z), seeded at counter [k], and, with
 * [team], one login of a shared vault named "Team" (y) seeded at [k] too; the kit's counter server installed.
 */
async function heldAt(k: number, opts: { team?: boolean } = {}) {
  let x = "";
  let z = "";
  let y = "";
  let team = "";
  const made: any = await signedInWorld({
    setup: ({ acct }: any) => {
      x = seedAt(acct, acct.personalVaultId, loginAt(k), k);
      z = seedAt(acct, acct.personalVaultId, loginAt(k, "bank"), k);
      if (opts.team === true) {
        team = acct.addSharedVault({ role: "writer" });
        acct.vaultNames = new Map([[team, "Team"]]);
        y = seedAt(acct, team, loginAt(k, "team"), k);
      }
    },
  });
  counterServer(made.server, made.acct);
  return { ...made, x, z, y, team, personal: made.acct.personalVaultId as string };
}

/** The status answer's notices as the worker counts them: the vault, the reason, how many items, whether set aside. */
async function counted(w: any) {
  return ((await statusOf(w)).itemReplay ?? []).map((n: any) => ({ vaultId: n.vaultId, reason: n.reason, count: n.count, setAside: n.setAside === true }));
}

/** The same, with whether the person dismissed each line. */
async function shown(w: any) {
  return ((await statusOf(w)).itemReplay ?? []).map((n: any) => ({ vaultId: n.vaultId, reason: n.reason, count: n.count, setAside: n.setAside === true, dismissed: n.dismissed === true }));
}

/** The popup's dismissal of the line of [vaultId], [reason] and [setAside], as it showed it with [count] items. */
const dismiss = (w: any, vaultId: string, reason: string, setAside: boolean, count: number) => w.popup({ type: "dismissItemReplay", vaultId, reason, setAside, count });

/** Locks the session and unlocks it again with the account's password. */
async function lockAndUnlock(w: any, acct: any) {
  await w.popup({ type: "lock" });
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true, "rig: unlocked again");
}

// ==== what is counted ====

test("one item kept off at two revs is one item: its line counts the items, not the rows", async () => {
  const { w, acct, x, z, personal } = await heldAt(5);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(2), 2);
  await w.alarm("resync");
  serveAt(acct, z, loginAt(3, "bank"), 3);
  await w.alarm("resync");
  assert.equal(await filled(w), passwordAt(5), "rig: shop's newer version stays the item");
  assert.equal(await filled(w, "bank"), passwordAt(5), "rig: bank's newer version stays the item");
  assert.deepEqual(await counted(w), [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 2, setAside: false }], "three rows of two items: two items");
});

test("in one pull, an item kept off while its newer version stays and another set aside, in the same vault: counted apart, each under its own case", async () => {
  const { w, acct, x, z, personal } = await heldAt(5);
  await w.alarm("resync");
  // A whole list without "bank": the session no longer holds it, and its mark stays.
  const bank = acct.items.splice(
    acct.items.findIndex((r: any) => r.itemId === z),
    1,
  )[0];
  await w.alarm("resync");
  assert.equal(await filled(w, "bank"), undefined, "rig: bank is no longer held");
  // One pull: "shop" below its mark with its newer version held, "bank" below its mark with nothing held.
  acct.items.push(bank);
  serveAt(acct, x, loginAt(3), 3);
  serveAt(acct, z, loginAt(3, "bank"), 3);
  await w.alarm("resync");
  assert.equal(await filled(w), passwordAt(5), "rig: shop's newer version stays the item");
  assert.equal(await filled(w, "bank"), undefined, "rig: bank is set aside");
  assert.deepEqual(await counted(w), [
    { vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: false },
    { vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: true },
  ]);
});

test("the record of marks unreadable at an unlock: each row, nothing being held, is set aside and counted as set aside", async () => {
  const { w, world, acct, personal } = await heldAt(5);
  await w.alarm("resync");
  await settle(80); // the record of marks reaches the trusted store
  world.trusted().set(marksKey(world, acct.userId), structuredClone({ v: "not a record of marks" }));
  await lockAndUnlock(w, acct);
  assert.equal((await statusOf(w)).itemMarksUnknown, true, "rig: the record of marks does not read");
  assert.equal(await filled(w), undefined, "rig: nothing held, so the row is set aside");
  assert.deepEqual(await counted(w), [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 2, setAside: true }]);
});

// ==== a worker restart ====

test("a worker restart between the sync and the popup's opening still tells the line of an older version kept off while the newer one stays", async () => {
  const { w, world, acct, x, personal } = await heldAt(5);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  assert.equal(await filled(w), passwordAt(5), "rig: the newer version stays the item");
  const before = await counted(w);
  assert.deepEqual(before, [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: false }], "rig: told before the restart");
  await settle(80); // the pull's sealed snapshot reaches storage.session
  const next: any = await world.start(); // the browser stopped the idle worker and started it again
  assert.equal((await statusOf(next)).unlocked, true, "rig: the session is restored unlocked");
  assert.deepEqual(await counted(next), before, "told again after the restart");
  await next.alarm("resync");
  assert.deepEqual(await counted(next), before, "and the next pull of the same row neither drops it nor counts it again");
});

test("a worker restart between the sync and the popup's opening still tells the line of an item set aside", async () => {
  const { w, world, acct, x, personal } = await heldAt(5);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  await lockAndUnlock(w, acct);
  assert.equal(await filled(w), undefined, "rig: nothing held, so the row is set aside");
  const before = await counted(w);
  assert.deepEqual(before, [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: true }], "rig: told before the restart");
  await settle(80);
  const next: any = await world.start();
  assert.equal((await statusOf(next)).unlocked, true, "rig: the session is restored unlocked");
  assert.deepEqual(await counted(next), before, "told again after the restart");
  await next.alarm("resync");
  assert.deepEqual(await counted(next), before, "and the next pull of the same row neither drops it nor counts it again");
});

// ==== a line dismissed ====

test("a dismissed line is marked dismissed in the status answer; the press reaches no server and changes no item", async () => {
  const { w, world, acct, x, personal } = await heldAt(5);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  const items = await w.popup({ type: "allItems" });
  const dialed = world.dialed().length;
  assert.equal((await dismiss(w, personal, ITEM_REPLAY_OLDER, false, 1))?.ok, true, "the dismissal is kept");
  await settle(40);
  assert.deepEqual(world.dialed().slice(dialed), [], "nothing was sent to the server");
  assert.deepEqual(await shown(w), [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: false, dismissed: true }]);
  assert.deepEqual(await w.popup({ type: "allItems" }), items, "no item changed");
  assert.equal(await filled(w), passwordAt(5), "the newer version is still the one filled");
});

test("a dismissal hides only what was shown: a higher count shows the line again, and a new case or a new vault shows on its own", async () => {
  const { w, acct, x, z, y, team, personal } = await heldAt(5, { team: true });
  await w.alarm("resync");
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  // A count above the one the line showed is not taken: what the line showed is dismissed, and no more.
  assert.equal((await dismiss(w, personal, ITEM_REPLAY_OLDER, false, 99))?.ok, true);
  assert.deepEqual(await shown(w), [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: false, dismissed: true }]);
  serveAt(acct, z, loginAt(3, "bank"), 3);
  await w.alarm("resync");
  assert.deepEqual(await shown(w), [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 2, setAside: false, dismissed: false }], "a second item shows the line again");
  assert.equal((await dismiss(w, personal, ITEM_REPLAY_OLDER, false, 2))?.ok, true);
  // A new case in the same vault: "bank" deleted, then served live again.
  tombstone(acct, z);
  await w.alarm("resync");
  reviveLast(acct, z);
  await w.alarm("resync");
  // A new vault: "team" deleted, then served live again.
  tombstone(acct, y);
  await w.alarm("resync");
  reviveLast(acct, y);
  await w.alarm("resync");
  assert.deepEqual(await shown(w), [
    { vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 2, setAside: false, dismissed: true },
    { vaultId: personal, reason: ITEM_REPLAY_DELETED, count: 1, setAside: false, dismissed: false },
    { vaultId: team, reason: ITEM_REPLAY_DELETED, count: 1, setAside: false, dismissed: false },
  ]);
});

test("a dismissal lasts until the lock: the next unlock tells the line again while the items stay set aside", async () => {
  const { w, acct, x, personal } = await heldAt(5);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  await lockAndUnlock(w, acct);
  assert.equal((await dismiss(w, personal, ITEM_REPLAY_OLDER, true, 1))?.ok, true);
  assert.deepEqual(await shown(w), [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: true, dismissed: true }]);
  await lockAndUnlock(w, acct);
  assert.equal(await filled(w), undefined, "rig: the item stays set aside");
  assert.deepEqual(await shown(w), [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: true, dismissed: false }]);
});

test("a dismissed line stays dismissed across a worker restart, until the lock", async () => {
  const { w, world, acct, x, personal } = await heldAt(5);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  assert.equal((await dismiss(w, personal, ITEM_REPLAY_OLDER, false, 1))?.ok, true);
  await settle(80);
  const next: any = await world.start();
  assert.equal((await statusOf(next)).unlocked, true, "rig: the session is restored unlocked");
  assert.deepEqual(await shown(next), [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: false, dismissed: true }]);
  await lockAndUnlock(next, acct);
  assert.deepEqual(await shown(next), [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: true, dismissed: false }], "told again after the lock");
});

test("a page cannot dismiss a line: a content script's dismissal is refused, and the line stays", async () => {
  const { w, acct, x, personal } = await heldAt(5);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  const r = await w.page({ type: "dismissItemReplay", vaultId: personal, reason: ITEM_REPLAY_OLDER, setAside: false, count: 1 }, TAB, SITE);
  assert.equal(r?.ok, false, "refused");
  assert.deepEqual(await shown(w), [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: false, dismissed: false }]);
});
