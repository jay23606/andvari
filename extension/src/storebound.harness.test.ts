// node --test. Every operation on the trusted store is bounded (trustedkv.ts, TRUSTED_OP_TIMEOUT_MS): an open that
// has not answered by then ends as "timed out", and a worker whose first operation at start timed out has no trusted
// store for its whole life (chooseServer answers "storage"). Under the harness that bound is armed on the harness's own
// clock, which runs out only when a test says so, so a busy machine that is slow to give the fake store its turns
// never makes a start look like a store that did not answer. The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { TRUSTED_DB_NAME, TRUSTED_OP_TIMEOUT_MS } from "./trustedkv.ts";
import * as harness from "./testing/bgharness.ts";

const ORIGIN = "https://vault.smith.example";

/** A world with one server at ORIGIN whose trusted store's FIRST open waits on [hold]. */
function heldWorld(hold: () => Promise<void>) {
  const world = new harness.World();
  world.serve(ORIGIN, new harness.Chain({ origin: ORIGIN }));
  const state = { held: false };
  world.idbOpenHold = (name: string) => {
    if (state.held || name !== TRUSTED_DB_NAME) return null;
    state.held = true;
    return hold();
  };
  return { world, state };
}

test("a first open of the trusted store that answers only after the bound's length of real time still gives the worker its store", async () => {
  const { world, state } = heldWorld(() => new Promise((r) => setTimeout(r, TRUSTED_OP_TIMEOUT_MS + 500)));
  const w = await world.start();
  assert.equal(state.held, true, "the trusted store's first open was held");
  // Throws `chooseServer: {"ok":false,"code":"storage"}` where the bound ran out on real time.
  await harness.connect(w, ORIGIN);
  assert.equal((await w.popup({ type: "serverInfo" }))?.trustedStore, true);
});

test("the bound still ends a first open that does not answer when its time runs out: chooseServer then answers storage", async () => {
  let release = () => {};
  const freed = new Promise<void>((r) => (release = r));
  const { world, state } = heldWorld(() => freed);
  try {
    const starting = world.start();
    await harness.reached(() => state.held, "the trusted store's first open");
    await harness.settle();
    harness.expireStoreBounds();
    const w = await starting;
    assert.deepEqual(await w.popup({ type: "chooseServer", choice: "own", origin: ORIGIN }), { ok: false, code: "storage" });
    assert.equal((await w.popup({ type: "serverInfo" }))?.trustedStore, false);
  } finally {
    release();
  }
});
