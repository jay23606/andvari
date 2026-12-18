// node --test. A row served below an item's mark with the conflict flag while this worker holds the newer version,
// through the real background.ts driven by testing/bgharness.ts. The extension makes no conflict copy (the web vault
// and the apps make it), so it keeps such a row off as it keeps off any older row: the newer version held stays the
// item, with its own flag, under the higher of its own rev and the served one; the row never moves the mark; and the
// status answer says it once, as an older version, in one notice for its vault, counted with every other item kept off
// there as an older version. The rows the server serves are sealed here (testing/itemcounterkit.ts) with the counter
// each test chooses; the counters the worker writes are read here from the envelopes it sent.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { askOff, signedInWorld } from "./testing/bgharness.ts";
import { markOf, OLDER, told } from "./testing/itemcounterseam.ts";
import { caughtAndSaved, counterIn, counterServer, filled, HOST, listedNames, loginAt, openedDoc, passwordAt, seedAt, sent, serveAt, SITE, statusOf, TAB } from "./testing/itemcounterkit.ts";
import { versionsRoute } from "./testing/itemcountercheckkit.ts";

/** An unlocked session over one login of the personal vault, [doc] seeded at counter [k], with the kit's counter server
 *  installed. */
async function heldAt(doc: any, k: number) {
  let x = "";
  const made: any = await signedInWorld({ setup: ({ acct }: any) => void (x = seedAt(acct, acct.personalVaultId, doc, k)) });
  // The ask before a show is not the subject here (askagain.worker.harness.test.ts, askticker.harness.test.ts).
  await askOff(made.w, made.acct.password);
  counterServer(made.server, made.acct);
  const personal = made.acct.personalVaultId as string;
  const vk = made.acct.vaultKeys.get(personal);
  /** The counter of a put the worker sent. */
  const counterOfPut = (m: any) => counterIn(vk, m.vaultId, m.itemId, m.item.formatVersion, m.item.blob);
  /** The puts the worker sent, in order. */
  const puts = () => sent(made.server).filter((m: any) => m.op === "put");
  return { ...made, x, vk, personal, counterOfPut, puts };
}

/** An unlocked session over two logins of the personal vault for SITE, "shop" ([x]) and "other" ([y]), both seeded at
 *  counter 5, with the kit's counter server installed. */
async function twoHeldAt5() {
  let x = "";
  let y = "";
  const made: any = await signedInWorld({
    setup: ({ acct }: any) => {
      x = seedAt(acct, acct.personalVaultId, loginAt(5), 5);
      y = seedAt(acct, acct.personalVaultId, loginAt(5, "other"), 5);
    },
  });
  // The ask before a show is not the subject here (askagain.worker.harness.test.ts, askticker.harness.test.ts).
  await askOff(made.w, made.acct.password);
  counterServer(made.server, made.acct);
  return { ...made, x, y, personal: made.acct.personalVaultId as string };
}

/** The password of every login a page on SITE is offered, each as a fill takes it. */
async function filledAll(w: any): Promise<string[]> {
  const matches = (await w.page({ type: "matches", host: HOST }, TAB, SITE)).matches ?? [];
  const out: string[] = [];
  for (const m of matches) out.push((await w.page({ type: "reveal", itemId: m.itemId, host: HOST }, TAB, SITE)).secret?.password);
  return out;
}

/** The password the popup shows for [itemId] on an explicit reveal. */
const shown = async (w: any, itemId: string) => (await w.popup({ type: "reveal", itemId, host: SITE, explicit: true })).secret?.password;

test("an older version served with the conflict flag while the newer one is held is kept off: the newer one stays filled and listed, the older one is never filled, the mark stays, nothing is sent, and the status answer says so once, as an older version", async () => {
  const { w, world, acct, x, personal, puts } = await heldAt(loginAt(5), 5);
  assert.equal(await filled(w), passwordAt(5), "rig: the version at 5 is filled");
  serveAt(acct, x, loginAt(3), 3).conflict = true; // a late write of the version at 3 displaced the one at 5
  await w.alarm("resync"); // a whole list, as every pull of the extension is
  assert.deepEqual(await filledAll(w), [passwordAt(5)], "the newer version is the one filled, and the one at 3 never is");
  assert.deepEqual(await listedNames(w), ["shop"], "the item is listed once");
  assert.equal(await shown(w, x), passwordAt(5), "as the newer version");
  assert.deepEqual(told(await statusOf(w)), [{ vaultId: personal, reason: OLDER, count: 1 }], "one notice for its vault: an older version, one item");
  assert.deepEqual(markOf(world, acct.userId, x), { v: 5, deleted: false }, "the row moves no mark");
  assert.deepEqual(puts(), [], "nothing is sent: the extension makes no copy");
  await w.alarm("resync");
  assert.deepEqual(await filledAll(w), [passwordAt(5)], "the same row served again changes nothing");
  assert.deepEqual(told(await statusOf(w)), [{ vaultId: personal, reason: OLDER, count: 1 }], "and is not counted again");
});

test("a save after an older version served with the conflict flag goes from the served rev, is built on the newer version, is sealed one above the mark, and reads no archived version", async () => {
  const { w, server, acct, x, vk, personal, puts, counterOfPut } = await heldAt({ ...loginAt(5), notes: "version 5" }, 5);
  // A save over an item that carries the conflict flag reads the item's archived versions first. This server serves an
  // empty history, so such a save would still be sent.
  const versions = versionsRoute(server);
  const served = serveAt(acct, x, { ...loginAt(3), notes: "version 3" }, 3);
  served.conflict = true;
  // The rev the row was served at, read now: the save below changes the same row object the kit serves.
  const servedRev = served.rev;
  await w.alarm("resync");
  const { saved } = await caughtAndSaved(w, "shop-new");
  assert.equal(saved.ok, true, "the save is said as saved");
  const put = puts().at(-1);
  assert.ok(put, "the save sent a put");
  assert.equal(put.itemId, x, "of the item");
  assert.equal(openedDoc(vk, personal, x, put.item.formatVersion, put.item.blob).notes, "version 5", "built on the newer version, never on the row at 3");
  assert.equal(put.baseItemRev, servedRev, "from the rev the server holds");
  assert.equal(counterOfPut(put), 6, "one above the mark");
  assert.equal(versions.asked, 0, "the version held keeps its own flag: the save reads no archived version");
});

test("the status answer counts an older version served with the conflict flag and kept off in its vault: one such row counts 1, and an older row of another item kept off in the same vault makes one notice counting 2", async () => {
  const { w, acct, x, y, personal } = await twoHeldAt5();
  assert.deepEqual(await listedNames(w), ["other", "shop"], "rig: both logins are held at 5");
  serveAt(acct, x, loginAt(3), 3).conflict = true; // a late write of the version at 3 displaced the one at 5
  await w.alarm("resync");
  assert.deepEqual(told(await statusOf(w)), [{ vaultId: personal, reason: OLDER, count: 1 }], "the flagged row kept off counts 1 in its vault");
  serveAt(acct, y, loginAt(3, "other"), 3); // an older version of the other login, served without the flag
  await w.alarm("resync");
  assert.deepEqual(told(await statusOf(w)), [{ vaultId: personal, reason: OLDER, count: 2 }], "with an older row of another item kept off in the same vault, one notice counts 2");
  assert.deepEqual((await filledAll(w)).sort(), [passwordAt(5), passwordAt(5)], "both newer versions stay the ones filled");
});
