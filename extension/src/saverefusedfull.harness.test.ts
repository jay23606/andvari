// node --test. A save the server refuses for space (`rejected` with `quota_exceeded`) says whose space it is, picked by
// the vault the save went to as the storage-full line under a waiting copy is: the personal vault, or a shared vault
// this account owns, takes the line that says how to make room; a vault someone else owns takes the line that asks its
// owner to free up space. The real background.ts (testing/bgharness.ts), with every push refused for space.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as E from "./errors.ts";
import { settle, signedInWorld } from "./testing/bgharness.ts";

const SITE = "https://shop.example";
const TAB = 4;
const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

/** Every push refused for space, as the server refuses a write past the vault owner's limit. */
function refusesForSpace(server: { override: unknown }) {
  server.override = (method: string, path: string, body: unknown) => {
    if (method !== "POST" || path !== "/api/v1/sync/push") return null;
    const m = (body as { mutations: { mutationId: string }[] }).mutations[0]!;
    return Promise.resolve(json(200, { rev: 9, results: [{ mutationId: m.mutationId, status: "rejected", reason: "quota_exceeded" }] }));
  };
}

test("the two lines for a save refused for space, byte for byte, and which one each pick says", () => {
  assert.equal(
    E.SAVE_REJECTED_FULL_YOURS,
    "The server refused this save: you're out of space on this server. To make room, delete items you no longer need and then delete them forever from the trash in the web vault or the andvari apps, or ask the operator for more space. Then save again.",
  );
  assert.equal(E.SAVE_REJECTED_FULL_THEIRS, "The server refused this save: the vault's owner is out of space on this server. Ask them to free up space, then save again.");
  assert.equal(E.saveErrorCopy("rejected", "quota_exceeded", "yours"), E.SAVE_REJECTED_FULL_YOURS);
  assert.equal(E.saveErrorCopy("rejected", "quota_exceeded", "theirs"), E.SAVE_REJECTED_FULL_THEIRS);
  assert.equal(E.saveErrorCopy("rejected", "quota_exceeded"), E.SAVE_REJECTED_FULL_YOURS, "no pick said: the line for the account's own space");
  assert.equal(E.saveErrorCopy("rejected", "item_too_large", "theirs"), E.SAVE_REJECTED_TOO_LARGE, "whose space is read only for a refusal for space");
});

for (const [where, role, pick] of [
  ["the personal vault", null, "yours"],
  ["a shared vault this account owns", "owner", "yours"],
  ["a shared vault someone else owns, this account a writer", "writer", "theirs"],
] as const) {
  test(`a save refused for space in ${where} says the ${pick === "yours" ? "make-room" : "ask-the-owner"} line`, async () => {
    let vaultId: string | undefined;
    const made: any = await signedInWorld({
      setup: ({ acct }: { acct: any }) => {
        if (role === "owner") vaultId = acct.addOwnedSharedVault();
        else if (role !== null) vaultId = acct.addSharedVault({ role });
      },
    });
    await settle(80);
    const { world, server, w } = made;
    world.tabs.set(TAB, { id: TAB, url: `${SITE}/login`, active: true });
    if (vaultId !== undefined) assert.equal((await w.popup({ type: "setSaveVault", vaultId })).ok, true);
    const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
    refusesForSpace(server);
    const r = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending.offerSeq }, TAB, SITE);
    assert.equal(r.code, "rejected");
    assert.equal(r.reason, "quota_exceeded");
    assert.equal(r.storageFull, pick, "whose space it is, by the vault the save went to");
    assert.equal(E.saveErrorCopy(r.code, r.reason, r.storageFull), pick === "yours" ? E.SAVE_REJECTED_FULL_YOURS : E.SAVE_REJECTED_FULL_THEIRS);
  });
}
