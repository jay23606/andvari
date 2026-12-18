// node --test. A vault's meta record (its name and settings) carries the counter `metaV` (spec 02 §4), which every rename
// raises. Core and the web keep the newer record when a lower one is served, and say so; the extension takes every record
// it is served. These tests pin the same rule in the extension, through the real background.ts driven by
// testing/bgharness.ts: an older record (a lower `metaV`) is not taken, on every pull (each is a whole list), and across a
// worker restart; the counter is read by core's and the web's rule (a whole JSON number from 0 to 2^53-1; anything else is
// 0, so it never stands above a real one). The records are sealed here (testing/itemcounterkit.ts) with the token each
// test chooses, written as given.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { toldMeta } from "./testing/itemcounterseam.ts";
import { counterServer, sealMeta, statusOf } from "./testing/itemcounterkit.ts";

/** An unlocked session holding shared vault V (a writer's), whose meta record is first served as [first] (JSON text). */
async function namedWorld(first: string) {
  let v = "";
  let kit: any = null;
  const made: any = await signedInWorld({
    setup: ({ server, acct }: any) => {
      v = acct.addSharedVault({ role: "writer" });
      kit = counterServer(server, acct);
      kit.metas.set(v, sealMeta(acct.vaultKeys.get(v), v, first));
    },
  });
  await settle(80);
  /** Serve V's meta record as [json] from the next pull on. */
  const serve = (json: string) => kit.metas.set(v, sealMeta(made.acct.vaultKeys.get(v), v, json));
  return { ...made, v, kit, serve };
}

/** V's name as the popup's list of vaults to save into shows it. */
async function nameOf(w: any, v: string): Promise<string | null | undefined> {
  return ((await w.popup({ type: "saveVaults" })).rows ?? []).find((r: any) => r.vaultId === v)?.name;
}

test("an older meta record (a lower metaV) is not taken: the newer name stays on every pull, and the status answer says so", async () => {
  const { w, v, serve } = await namedWorld('{"name":"Family v2","metaV":1}');
  assert.equal(await nameOf(w, v), "Family v2", "rig: the record at 1 is the vault's name");
  serve('{"name":"Family"}'); // the record from before the rename: no metaV, read as 0
  await w.alarm("resync");
  assert.equal(await nameOf(w, v), "Family v2", "the newer record is kept");
  assert.deepEqual(toldMeta(await statusOf(w)), [v], "and the status answer names the vault");
  await w.alarm("resync");
  assert.equal(await nameOf(w, v), "Family v2", "on the next pull too: each pull is a whole list, and the guard holds on each");
});

test("after a worker restart the newer record is still the one shown", async () => {
  const { world, w, v, serve } = await namedWorld('{"name":"Family v2","metaV":1}');
  serve('{"name":"Family","metaV":0}');
  await w.alarm("resync");
  await settle(80); // the pull's sealed snapshot reaches storage.session
  const next: any = await world.start();
  assert.equal((await statusOf(next)).unlocked, true, "rig: the session is restored unlocked");
  await next.alarm("resync");
  assert.equal(await nameOf(next, v), "Family v2");
});

test("the counter is read by core's and the web's rule: values that are not whole numbers read as 0 and stay below; 2.0 and 2e3 are numbers", async () => {
  const { w, v, serve } = await namedWorld('{"name":"Family v2","metaV":1}');
  for (const token of ['"999999"', "2.5", "-3", "99999999999999999999", "9007199254740992", "null", "true", "[5]", '{"v":5}']) {
    serve(`{"name":"Imposter","metaV":${token}}`);
    await w.alarm("resync");
    assert.equal(await nameOf(w, v), "Family v2", `metaV ${token} reads as 0, below the record held: not taken`);
  }
  serve('{"name":"Two","metaV":2.0}');
  await w.alarm("resync");
  assert.equal(await nameOf(w, v), "Two", "2.0 reads as 2, above 1: taken");
  serve('{"name":"Two thousand","metaV":2e3}');
  await w.alarm("resync");
  assert.equal(await nameOf(w, v), "Two thousand", "2e3 reads as 2000, above 2: taken");
  serve('{"name":"Back to two","metaV":2}');
  await w.alarm("resync");
  assert.equal(await nameOf(w, v), "Two thousand", "2 is below 2000: not taken");
});

test("control: a record with a higher metaV is taken", async () => {
  const { w, v, serve } = await namedWorld('{"name":"Family v2","metaV":1}');
  serve('{"name":"Family v3","metaV":2}');
  await w.alarm("resync");
  assert.equal(await nameOf(w, v), "Family v3");
  assert.deepEqual(toldMeta(await statusOf(w)), []);
});

test("control: two records without metaV both read 0, and the one served later is taken (equal is not lower)", async () => {
  const { w, v, serve } = await namedWorld('{"name":"Old name"}');
  assert.equal(await nameOf(w, v), "Old name");
  serve('{"name":"New name"}');
  await w.alarm("resync");
  assert.equal(await nameOf(w, v), "New name");
  assert.deepEqual(toldMeta(await statusOf(w)), []);
});
