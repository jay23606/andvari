// A server that wants a browser's held copy gone cannot get it gone with the rule that forbids the offline copy: not by
// turning the rule off and on again, with a start of the app in between, not by removing the person and forbidding the
// copy in the same moment (whichever the browser reads first), and not by forbidding first and removing later. Real VaultStore, SharedLogSession and VaultLogStore against the fake server of
// fakesyncserver.testkit.ts.
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BOB, heldOf, namesIn } from "./fakesyncserver.testkit";
import { type PolicyWipeNotice, retryHeldPolicyWipes } from "./policywipe";
import { heldAtRest } from "./policyWipeHeldSeam";
import { blobHolds, bobHoldsFamily, familyWithBobsCopy, nextOpening, ruleAllows, ruleForbids } from "./policywipe-held.testkit";

/** The day of the held copy of [vaultId] at rest for Bob; undefined where none is kept. */
const dayAtRest = async (vaultId: string): Promise<number | undefined> => (await heldAtRest(BOB)).find((h) => h.vaultId === vaultId && !h.setAside)?.expungeAt;

describe("the rule cannot be used to make a browser drop a held copy", () => {
  beforeAll(async () => {
    await initSodium();
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("the rule forbids, allows and forbids again, three times, with a start of the app after each read: the held copy stays with its day and the next opening reads it", async () => {
    const { server, bob, old, expungeAt } = await bobHoldsFamily();
    for (let round = 1; round <= 3; round++) {
      await ruleForbids(bob);
      await retryHeldPolicyWipes();
      expect(await dayAtRest(old), `round ${round}, forbidden`).toBe(expungeAt);
      await ruleAllows(BOB);
      await retryHeldPolicyWipes();
      expect(await dayAtRest(old), `round ${round}, allowed again`).toBe(expungeAt);
    }
    await ruleForbids(bob);
    await retryHeldPolicyWipes();
    expect(await dayAtRest(old), "forbidden at the end").toBe(expungeAt);
    const again = await nextOpening(server, bob);
    const row = again.store.heldVaults().find((h) => h.vaultId === old);
    expect({ items: row?.itemCount, day: row?.expungeAt }).toEqual({ items: 1, day: expungeAt });
  });

  it("the owner removes Bob and the rule is read as forbidding while Bob's browser pulls that removal: whichever lands first, a held copy with the vault's item is kept and the next opening reads it", async () => {
    const { server, alice, bob, old } = await familyWithBobsCopy();
    await alice.store.removeVaultMember(old, BOB);
    const box: { run: Promise<PolicyWipeNotice | null> | null } = { run: null };
    // The answer that names the removal is made, and in the same moment the rule is read as forbidding the copy: the
    // removal starts before Bob's browser has taken that answer in.
    server.tamper = (r, _since, userId) => {
      if (userId === BOB && r.removedGrants.includes(old) && box.run === null) box.run = ruleForbids(bob);
      return r;
    };
    await bob.store.sync().catch(() => {});
    server.tamper = null;
    expect(box.run, "rig: the rule was read while Bob's browser pulled the removal").not.toBeNull();
    await box.run!;
    await retryHeldPolicyWipes();
    expect((await heldAtRest(BOB)).find((h) => h.vaultId === old && !h.setAside)?.items, "the vault's copy is held at rest").toBe(1);
    const again = await nextOpening(server, bob);
    expect(again.store.heldVaults().find((h) => h.vaultId === old)?.itemCount, "the next opening reads it").toBe(1);
  });

  it("the owner has removed Bob at the server and the rule is read as forbidding BEFORE Bob's browser pulls: the copy of the vault is not wiped before the browser learns of the removal; it is held at rest and the next opening reads it", async () => {
    const { server, alice, bob, old } = await familyWithBobsCopy();
    await alice.store.removeVaultMember(old, BOB);
    await ruleForbids(bob);
    await retryHeldPolicyWipes();
    const kept = (await heldAtRest(BOB)).find((h) => h.vaultId === old && !h.setAside);
    expect(kept?.items, "the vault's copy is held at rest").toBe(1);
    expect(kept!.blobs.some((b) => blobHolds(b, "bank") || blobHolds(b, "pw1")), "kept sealed").toBe(false);
    const again = await nextOpening(server, bob);
    expect(again.store.heldVaults().find((h) => h.vaultId === old)?.itemCount, "the next opening reads it").toBe(1);
  });

  it("the rule forbids first; later in the same session the owner removes Bob and his open store pulls it: the held copy is written sealed at rest at once, outlives a reload, and the next opening reads it", async () => {
    const { server, alice, bob, old } = await familyWithBobsCopy();
    await ruleForbids(bob);
    expect((await heldAtRest(BOB)).filter((h) => h.vaultId === old), "rig: nothing of it is held yet").toEqual([]);
    const open = await nextOpening(server, bob);
    expect(namesIn(open, old), "rig: the vault is read under the rule").toEqual(["bank"]);
    await alice.store.removeVaultMember(old, BOB);
    await open.store.sync();
    expect(heldOf(open), "rig: the open store holds it").toEqual([old]);
    const kept = (await heldAtRest(BOB)).find((h) => h.vaultId === old && !h.setAside);
    expect(kept?.items, "held at rest at once").toBe(1);
    expect(kept!.blobs.some((b) => blobHolds(b, "bank") || blobHolds(b, "pw1")), "kept sealed").toBe(false);
    const reload = await nextOpening(server, open);
    const row = reload.store.heldVaults().find((h) => h.vaultId === old);
    expect({ items: row?.itemCount, day: row?.expungeAt }).toEqual({ items: 1, day: kept!.expungeAt });
  });
});
