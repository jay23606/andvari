// node --test. What the worker tells the popup of items the per-item counter kept off, through the real background.ts
// driven by testing/bgharness.ts: an older version kept off while the newer version held stays the item, and the same
// row set aside after an unlock (nothing held), are told apart in the status answer, each with the name the popup shows
// its vault by; a deleted item served again in a named shared vault is told with that vault's name; and nothing is told
// where nothing was kept off. The popup's lines for each come from itemreplay.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { ITEM_REPLAY_DELETED, ITEM_REPLAY_OLDER } from "./itemcounter.ts";
import { itemReplayLines } from "./itemreplay.ts";
import { signedInWorld } from "./testing/bgharness.ts";
import { counterServer, loginAt, passwordAt, filled, reviveLast, seedAt, serveAt, statusOf, tombstone } from "./testing/itemcounterkit.ts";

/** An unlocked session over one login of the personal vault seeded at counter [k], and one of a shared vault named
 *  "Team" seeded at [k] too, with the kit's counter server installed. */
async function heldAt(k: number) {
  let x = "";
  let y = "";
  let team = "";
  const made: any = await signedInWorld({
    setup: ({ acct }: any) => {
      x = seedAt(acct, acct.personalVaultId, loginAt(k), k);
      team = acct.addSharedVault({ role: "writer" });
      acct.vaultNames = new Map([[team, "Team"]]);
      y = seedAt(acct, team, loginAt(k, "team"), k);
    },
  });
  counterServer(made.server, made.acct);
  return { ...made, x, y, team, personal: made.acct.personalVaultId as string };
}

test("an older version kept off while the newer one stays, and the same row set aside after an unlock, are told apart, each with its vault's shown name", async () => {
  const { w, acct, x, personal } = await heldAt(5);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(3), 3);
  await w.alarm("resync");
  assert.equal(await filled(w), passwordAt(5), "rig: the newer version stays the item");
  const held = (await statusOf(w)).itemReplay;
  assert.deepEqual(held, [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, vaultName: T.VAULT_ROW_PERSONAL }], "the newer version held: no set-aside mark");
  assert.deepEqual(itemReplayLines(held), [{ text: fillApproved(T.ITEM_REPLAY_OLDER_VAULT_ONE, T.VAULT_ROW_PERSONAL), warn: true }]);
  await w.popup({ type: "lock" });
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true, "rig: unlocked again");
  assert.equal(await filled(w), undefined, "rig: nothing held, so the row is set aside");
  const aside = (await statusOf(w)).itemReplay;
  assert.deepEqual(aside, [{ vaultId: personal, reason: ITEM_REPLAY_OLDER, count: 1, setAside: true, vaultName: T.VAULT_ROW_PERSONAL }], "set aside, counted apart");
  assert.deepEqual(itemReplayLines(aside), [{ text: fillApproved(T.ITEM_REPLAY_SET_ASIDE_VAULT_ONE, T.VAULT_ROW_PERSONAL), warn: true }]);
});

test("a deleted item served live again in a named shared vault is told with that vault's name, as a plain notice", async () => {
  const { w, acct, y, team } = await heldAt(5);
  await w.alarm("resync");
  tombstone(acct, y);
  await w.alarm("resync");
  reviveLast(acct, y);
  await w.alarm("resync");
  assert.equal(await filled(w, "team"), undefined, "rig: the item stays deleted");
  const told = (await statusOf(w)).itemReplay;
  assert.deepEqual(told, [{ vaultId: team, reason: ITEM_REPLAY_DELETED, count: 1, vaultName: "Team" }]);
  assert.deepEqual(itemReplayLines(told), [{ text: fillApproved(T.ITEM_REPLAY_DELETED_VAULT_ONE, "Team"), warn: false }]);
});

test("nothing is told where nothing was kept off: a newer version served is taken", async () => {
  const { w, acct, x } = await heldAt(5);
  await w.alarm("resync");
  serveAt(acct, x, loginAt(6), 6);
  await w.alarm("resync");
  assert.equal(await filled(w), passwordAt(6), "rig: the newer version is taken");
  const told = (await statusOf(w)).itemReplay;
  assert.deepEqual(told, []);
  assert.deepEqual(itemReplayLines(told), []);
});
