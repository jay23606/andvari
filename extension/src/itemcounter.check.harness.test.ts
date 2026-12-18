// node --test. The per-item counter in the extension: the rules a second read of the first build added (spec 02 section 3,
// the conflict path; spec 03 section 5), through the real background.ts driven by testing/bgharness.ts, beside
// itemcounter.harness.test.ts, which stays as it is:
// - a save over a row served with the conflict flag goes above the highest counter among the item's archived versions
//   that open under the vault key, and nothing of it is sent while those versions cannot be read;
// - a row that does not open never replaces the version held;
// - with the record of marks unreadable, the marks count as the version held, and the record is never written over;
// - the mark rises from the worker's own put the server took; a row at a lower rev never moves the held row down to it.
// The rows and the archived versions a server serves are sealed here (testing/itemcounterkit.ts,
// testing/itemcountercheckkit.ts) with the counter each test chooses; the counters the worker writes are read here from
// the envelopes it sent. Items live in the personal vault: the rule is per item.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { askOff, settle, signedInWorld } from "./testing/bgharness.ts";
import { marksUnknown, markOf, OLDER, told } from "./testing/itemcounterseam.ts";
import { caughtAndSaved, counterIn, counterServer, filled, loginAt, marksKey, openedDoc, passwordAt, seedAt, sealWithCounter, sent, serveAt, SITE, statusOf } from "./testing/itemcounterkit.ts";
import { archived, FAILURES, offered, pressSaveAgain, versionsRoute, versionsThatDoNotOpen } from "./testing/itemcountercheckkit.ts";

/** An unlocked session over one login of the personal vault seeded at counter [k], the kit's counter server installed and
 *  the versions route laid over it. */
async function heldAt(k: number) {
  let x = "";
  const made: any = await signedInWorld({ setup: ({ acct }: any) => void (x = seedAt(acct, acct.personalVaultId, loginAt(k), k)) });
  // The ask before a show is not the subject here (askagain.worker.harness.test.ts, askticker.harness.test.ts).
  await askOff(made.w, made.acct.password);
  const kit = counterServer(made.server, made.acct);
  const versions = versionsRoute(made.server);
  const personal = made.acct.personalVaultId as string;
  const vk = made.acct.vaultKeys.get(personal);
  /** The counter of a put the worker sent. */
  const counterOfPut = (m: any) => counterIn(vk, m.vaultId, m.itemId, m.item.formatVersion, m.item.blob);
  /** The puts of [itemId] the worker sent, in order. */
  const putsOf = (itemId: string) => sent(made.server).filter((m: any) => m.op === "put" && m.itemId === itemId);
  return { ...made, kit, versions, x, vk, personal, counterOfPut, putsOf };
}

/** The password an edit made offline over the version at 1 set. */
const LATE = "the late edit's password";

/** The password the popup shows for [itemId] on an explicit reveal. */
const shown = async (w: any, itemId: string) => (await w.popup({ type: "reveal", itemId, host: SITE, explicit: true })).secret?.password;

/**
 * The server's story of the login while this worker was not pulling: another device of the account edited it up to 5,
 * then an edit made offline over the version at 1 was sent late and won as the live row at 2, flagged, and the versions
 * at 1 to 5 went into the item's history. [history] turns those five archived versions (newest first, at the revs
 * [from] + 1 to [from] + 5; the live row goes at [from] + 11) into what the versions route serves. Answers the flagged
 * row.
 */
function flaggedAfterFive(h: any, history: (five: any[], from: number) => any[] = (five) => five) {
  const { acct, versions, x, vk, personal } = h;
  const from = acct.rev;
  const five = [5, 4, 3, 2, 1].map((k) => archived(vk, personal, x, loginAt(k), k, from + k));
  versions.versions.set(x, history(five, from));
  acct.rev = from + 10;
  const row = serveAt(acct, x, { ...loginAt(1), login: { ...loginAt(1).login, password: LATE } }, 2);
  row.conflict = true;
  return row;
}

// ==== a save over a flagged row goes above the item's archived versions ====

// PROVES: a save this worker makes over a flagged row it took (it never saw the version the conflict displaced) is sealed
//   one above the highest counter among the item's archived versions that open (5): at 6, which a device that held the
//   version at 5 takes; a version sealed for another item (99) or under another key (98) opens nowhere and never counts.
// RED TODAY: the save spreads the opened document and seals it as it is: it carries the flagged row's own 2.
// GREEN WITH: a save over a row served with the conflict flag reads the item's archived versions and seals at the higher
//   of the worker's next value and one above the highest one that opens.
test("a save over a flagged row this worker took is sealed above the item's archived versions that open, never above one that opens nowhere", async () => {
  const h = await heldAt(1);
  const { w, x, vk, personal, putsOf, counterOfPut } = h;
  assert.equal(await filled(w), passwordAt(1), "rig: the version at 1 is filled");
  flaggedAfterFive(h, (five, from) => [...versionsThatDoNotOpen(vk, personal, x, loginAt(9), from + 5), ...five]);
  await w.alarm("resync");
  assert.equal(await filled(w), LATE, "the flagged row, above this worker's mark, is the item");
  const { saved } = await caughtAndSaved(w, "shop-new");
  assert.equal(saved.ok, true, "the save is said as saved");
  const put = putsOf(x).at(-1);
  assert.ok(put, "the save sent a put of the item");
  assert.equal(counterOfPut(put), 6, "above the archived version at 5 that opens; the ones at 99 and 98 never count");
  assert.equal(openedDoc(vk, personal, x, put.item.formatVersion, put.item.blob).login.password, "shop-new", "carrying the saved password");
});

for (const history of ["no archived version served", "no archived version that opens"]) {
  // PROVES: with an empty history, or one where nothing opens, a save over a flagged row goes at what the worker knows
  //   by itself (one above its mark and the version it holds, both 2), with no wait and never lower.
  // RED TODAY: the save carries the flagged row's own 2, not 3.
  // GREEN WITH: the archived counter counts as nothing when no version opens, and the seal is the ordinary next value.
  test(`with ${history}, a save over a flagged row is sealed one above what the worker knows by itself`, async () => {
    const h = await heldAt(1);
    const { w, x, vk, personal, putsOf, counterOfPut } = h;
    flaggedAfterFive(h, (_five, from) => (history === "no archived version served" ? [] : versionsThatDoNotOpen(vk, personal, x, loginAt(9), from + 5)));
    await w.alarm("resync");
    assert.equal(await filled(w), LATE, "the flagged row is the item");
    const { saved } = await caughtAndSaved(w, "shop-new");
    assert.equal(saved.ok, true, "the save is said as saved, with no wait");
    const put = putsOf(x).at(-1);
    assert.ok(put, "the save sent a put of the item");
    assert.equal(counterOfPut(put), 3, "one above the mark and the version held");
  });
}

for (const failure of FAILURES) {
  // PROVES: while the item's archived versions cannot be read (no answer, or a fault), a save over a flagged row sends
  //   nothing of the item and is not said as saved; the page keeps offering the save, after a sync too, so the person's
  //   change is kept; the press after the versions read sends one put, sealed above them (6), carrying the saved
  //   password.
  // RED TODAY: the save is sent at once, at the flagged row's own 2.
  // GREEN WITH: a save over a flagged row whose archived versions cannot be read is not sent and answers as not saved,
  //   leaving the capture offered; a later press seals it above them.
  test(`while the item's archived versions cannot be read (${failure}), a save over a flagged row sends nothing and is not said as saved; the page keeps offering it, and the press after they read sends it above them`, async () => {
    const h = await heldAt(1);
    const { w, x, vk, personal, versions, putsOf, counterOfPut } = h;
    flaggedAfterFive(h);
    await w.alarm("resync");
    assert.equal(await filled(w), LATE, "the flagged row is the item");
    versions.fail = failure;
    const { saved } = await caughtAndSaved(w, "shop-new");
    assert.deepEqual(putsOf(x), [], "nothing of the item is sent while its versions cannot be read");
    assert.notEqual(saved.ok, true, "and the save is not said as saved");
    assert.ok(await offered(w), "the page still offers the save: the person's change is kept");
    await w.alarm("resync");
    assert.ok(await offered(w), "and still after a sync while the versions cannot be read");
    assert.deepEqual(putsOf(x), [], "with nothing of the item sent");
    versions.fail = null;
    const again = await pressSaveAgain(w);
    assert.equal(again.ok, true, "once the versions read, the press saves it");
    const puts = putsOf(x);
    assert.equal(puts.length, 1, "one put");
    assert.equal(counterOfPut(puts[0]), 6, "sealed above the archived version at 5");
    assert.equal(openedDoc(vk, personal, x, puts[0].item.formatVersion, puts[0].item.blob).login.password, "shop-new", "carrying the saved password");
  });
}

// ==== a row that does not open ====

// PROVES: a row that does not open (an envelope sealed for another item, served as this login's row under a new rev)
//   never replaces the version held: that version is still the one filled and shown, after a worker restart too, and a
//   genuine newer version served later is filled.
// RED TODAY: every pull rebuilds the list from the rows that open: the login drops out and nothing is filled.
// GREEN WITH: a live row that cannot be opened, for a login held openable under a live mark, is parked and the version
//   held stays in the list.
test("a row that does not open never replaces the version held: it is still the one filled, after a restart too, and a genuine newer one is taken", async () => {
  const { w, world, acct, x, vk, personal } = await heldAt(5);
  assert.equal(await filled(w), passwordAt(5), "rig: the version at 5 is filled");
  const row = acct.items.find((r: any) => r.itemId === x);
  row.blob = sealWithCounter(vk, personal, crypto.randomUUID(), loginAt(9), "9");
  row.rev = ++acct.rev;
  await w.alarm("resync");
  assert.equal(await filled(w), passwordAt(5), "the version held is still the one filled");
  assert.equal(await shown(w, x), passwordAt(5), "and the one the popup shows");
  await settle(80); // the pull's sealed snapshot reaches storage.session
  const next: any = await world.start();
  assert.equal((await statusOf(next)).unlocked, true, "rig: the session is restored unlocked");
  await next.alarm("resync");
  assert.equal(await filled(next), passwordAt(5), "after a restart too: nothing unjudged is filled");
  serveAt(acct, x, loginAt(6), 6);
  await next.alarm("resync");
  assert.equal(await filled(next), passwordAt(6), "a genuine newer version is taken");
});

// ==== the record of marks unreadable while a version is held ====

// PROVES: with the record of item marks unreadable while a version is held (a worker restart keeps the session's list),
//   the mark counts as the version held: a version below it is kept off and said, one above it is taken, and the record
//   is never written over.
// RED TODAY: no mark is read: the version at 3 served again is filled.
// GREEN WITH: an unreadable record of marks reads, for each item held, as the held version's counter, and is left as
//   it is.
test("the record of item marks unreadable while a version is held: below it kept off and said, above it taken, the record never written over", async () => {
  const { w, world, acct, x, personal } = await heldAt(5);
  await w.alarm("resync");
  const key = marksKey(world, acct.userId);
  const damaged = { v: "not a record of marks" };
  world.trusted().set(key, structuredClone(damaged));
  await settle(80);
  const next: any = await world.start();
  assert.equal((await statusOf(next)).unlocked, true, "rig: the session is restored unlocked, with its list");
  assert.equal(await filled(next), passwordAt(5), "rig: the version at 5 is held and filled");
  serveAt(acct, x, loginAt(3), 3);
  await next.alarm("resync");
  assert.equal(await filled(next), passwordAt(5), "a version below the one held is kept off");
  assert.deepEqual(told(await statusOf(next)), [{ vaultId: personal, reason: OLDER, count: 1 }], "and said");
  assert.equal(marksUnknown(await statusOf(next)), true, "the status answer says the marks could not be read");
  serveAt(acct, x, loginAt(6), 6);
  await next.alarm("resync");
  assert.equal(await filled(next), passwordAt(6), "a version above the one held is taken");
  assert.deepEqual(world.trusted().get(key), damaged, "the record is never written over while it does not read");
});

// ==== when the mark rises; a row at a lower rev ====

// PROVES: the mark rises from the counter of the worker's own put that the server took (6), before any pull, so the
//   version from before the save (5), served again under a new rev, is kept off and said.
// RED TODAY: no mark is kept.
// GREEN WITH: a put answered as applied raises the mark in the trusted store to its own counter at once.
test("the mark rises from the worker's own put the server took, so the version from before the save, served again, is kept off and said", async () => {
  const { w, world, acct, x, personal } = await heldAt(5);
  const { saved } = await caughtAndSaved(w, "shop-new");
  assert.equal(saved.ok, true, "the save is said as saved");
  await settle(80); // the record of marks reaches the trusted store
  assert.deepEqual(markOf(world, acct.userId, x), { v: 6, deleted: false }, "the mark rises from the put the server took, before any pull");
  serveAt(acct, x, loginAt(5), 5);
  await w.alarm("resync");
  assert.equal(await filled(w), "shop-new", "the version from before the save is kept off");
  assert.deepEqual(told(await statusOf(w)), [{ vaultId: personal, reason: OLDER, count: 1 }], "and said");
});

// PROVES: a row served at a lower rev than the one held, carrying an older version (3), is kept off and said (its rev
//   differs from the held one), and the held row keeps its own rev: a save after it goes from that rev.
// RED TODAY: the worker takes the row as served: the version at 3 is filled.
// GREEN WITH: keep-held never moves the held row to a lower rev, and the notice counts any row whose rev differs.
test("a row served at a lower rev than the one held, older in content, is kept off and said, and the held row keeps its own rev", async () => {
  const { w, acct, x, vk, personal, putsOf } = await heldAt(5);
  acct.rev += 10;
  const row = serveAt(acct, x, loginAt(5), 5); // the same version under a new rev: equal, taken
  await w.alarm("resync");
  const heldRev = row.rev;
  // The server answers from an older copy of its database: the login under the lower rev it had there, at the version 3.
  row.blob = sealWithCounter(vk, personal, x, loginAt(3), "3");
  row.rev = heldRev - 5;
  await w.alarm("resync");
  assert.equal(await filled(w), passwordAt(5), "the version held stays the one filled");
  assert.deepEqual(told(await statusOf(w)), [{ vaultId: personal, reason: OLDER, count: 1 }], "a row at a lower rev is said too");
  const { saved } = await caughtAndSaved(w, "shop-new");
  assert.equal(saved.ok, true, "the save is said as saved");
  assert.equal(putsOf(x).at(-1)?.baseItemRev, heldRev, "the held row keeps its own rev: the save goes from it");
});

// ==== the rig's own addition ====

// PROVES: the versions route this file lays over the kit's server serves the versions sealed here until told to fail,
//   and the versions sealed to open nowhere do open nowhere as the item.
// RED TODAY: none: a control of the rig, green today.
// GREEN WITH: green as it is; it reads nothing the change adds.
test("rig: the versions route serves the versions sealed here, and fails while told to", async () => {
  const { server, versions, x, vk, personal } = await heldAt(1);
  const v = archived(vk, personal, x, loginAt(1), 1, 3);
  versions.versions.set(x, [v]);
  const url = `${server.origin}/api/v1/items/${x}/versions`;
  const ok = await fetch(url);
  assert.equal(ok.status, 200);
  assert.deepEqual(await ok.json(), { itemId: x, versions: [v] });
  versions.fail = "fault";
  assert.equal((await fetch(url)).status, 503);
  versions.fail = "no-answer";
  await assert.rejects(fetch(url), TypeError);
  versions.fail = null;
  assert.equal(versions.asked, 3);
  assert.equal(counterIn(vk, personal, x, 1, v.blob), 1, "an archived version sealed here opens as the item, at its counter");
  const elsewhere = versionsThatDoNotOpen(vk, personal, x, loginAt(9), 10);
  for (const u of elsewhere) assert.throws(() => counterIn(vk, personal, x, 1, u.blob), "a version sealed for another item or under another key opens nowhere as this item");
});
