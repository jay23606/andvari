// node --test. The build's passkey switch, off, as the Safari build has it (this file never turns it on): the worker answers every passkey request
// "not mine", registers no passkey script, and at startup unregisters the two passkey scripts a switched-on
// build left registered (they persist across sessions). The real background.ts through testing/pkxrig.ts's world.
// Change an assertion only with a written security review.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { PASSKEY_PAGE_SCRIPT_ID, PASSKEY_RELAY_SCRIPT_ID, PASSKEYS_ENABLED, passkeyScripts } from "./passkeyflag.ts";
import { settle } from "./testing/bgharness.ts";
import { PkxWorld } from "./testing/pkxrig.ts";

const sender = { id: "harness", tab: { id: 7, url: "https://login.example.com/" }, frameId: 0, origin: "https://login.example.com", url: "https://login.example.com/" };

test("switched off, the worker unregisters at startup the passkey scripts a switched-on build left", async () => {
  assert.equal(PASSKEYS_ENABLED, false, "the switch is off");
  const world = new PkxWorld();
  world.scripts.left = passkeyScripts(["https://*/*"], []);
  await world.start();
  await settle();
  assert.deepEqual(world.scripts.left.map((s: { id: string }) => s.id), [], "no passkey script is left registered");
  assert.ok(world.scripts.unregistered.includes(PASSKEY_RELAY_SCRIPT_ID), "the relay was unregistered");
  assert.ok(world.scripts.unregistered.includes(PASSKEY_PAGE_SCRIPT_ID), "the page script was unregistered");
});

test("control: switched off, every passkey request is answered not mine, and no passkey script is registered", async () => {
  const world = new PkxWorld();
  const w = await world.start();
  await settle();
  for (const kind of ["create", "get"]) assert.deepEqual(await w.send({ type: "passkeyRequest", kind }, sender), { outcome: "notMine" });
  assert.deepEqual(world.scripts.registered.map((s: { id: string }) => s.id).filter((id: string) => id.startsWith("passkey")), []);
});
