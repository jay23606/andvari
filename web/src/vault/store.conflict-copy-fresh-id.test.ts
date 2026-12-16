// A copy made from a marked row ends on a row under its id only where that row opens to the version it would copy
// (compared as a keep compares). A row there of another version, or one that does not open, sends the copy under a fresh
// id of its own, and the row under the copy id stands. Two devices of one account over the real VaultStore
// (conflictrace.testkit.ts).
import { beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import type { WireItem } from "../api/types";
import { liveRows, openRow } from "./conflictfiles.testkit";
import { copyIdOfRace, expectHoldsTheDisplacedVersion, OTHER_DEVICE, playRace, type Race, settleOne, THIS_DEVICE } from "./conflictrace.testkit";
import { noticesOf } from "./fakesyncserver.testkit";

beforeAll(async () => {
  await initSodium();
});

/** Both devices' copies wait on the passport; then the push side's copy lands under the copy id and is pulled. */
async function bothWaitThenPushSideLands(): Promise<{ r: Race; copyId: string }> {
  const r = await playRace((f, _itemId, passport) => {
    f.server.faultyOn.set(`${THIS_DEVICE}|${passport.id}`, 503);
    f.server.faultyOn.set(`${OTHER_DEVICE}|${passport.id}`, 503);
  });
  const copyId = copyIdOfRace(r);
  await settleOne(r.other);
  expect(r.server.items.get(copyId), "rig: no copy landed while both wait").toBeUndefined();
  r.server.faultyOn.delete(`${THIS_DEVICE}|${r.passport.id}`);
  await settleOne(r.bob, 2);
  expect(r.server.items.get(copyId), "rig: the push side's copy landed").toBeDefined();
  expect(r.bob.store.get(copyId), "rig: the push side holds its copy").toBeDefined();
  return { r, copyId };
}

/** The live rows of the vault other than the item and the row under the copy id. */
const elsewhere = (r: Race, copyId: string): WireItem[] => liveRows(r).filter((x) => x.itemId !== r.itemId && x.itemId !== copyId);

/** The second device's copy jobs of marked rows that still wait. */
const flaggedJobsWaiting = (r: Race): number =>
  (r.other.store as unknown as { unmadeConflictCopies: { job?: { road: string } }[] }).unmadeConflictCopies.filter((h) => h.job?.road === "flagged").length;

describe("a copy made from a marked row ends on its id only where the row there opens to the version it would copy", () => {
  it("copies the displaced version under a fresh id where the row under the copy id opens to another version", async () => {
    const { r, copyId } = await bothWaitThenPushSideLands();
    await r.bob.store.save(copyId, { ...openRow(r, r.server.items.get(copyId)!), notes: "another version" }, [], undefined, r.vaultId);
    r.server.faultyOn.clear();
    const before = noticesOf(r.other, r.vaultId);
    await settleOne(r.other, 2);
    expect(r.server.newItemPutsTaken(OTHER_DEVICE, copyId), "nothing is put over the row under the copy id").toEqual([]);
    expect(openRow(r, r.server.items.get(copyId)!).notes, "the row under the copy id stands").toBe("another version");
    const fresh = elsewhere(r, copyId);
    expect(fresh.length, `the displaced version is copied once, under an id of its own: ${r.server.trail.join(" ")}`).toBe(1);
    expectHoldsTheDisplacedVersion(r, fresh[0], "under a fresh id");
    expect(flaggedJobsWaiting(r), "the copy's job ended").toBe(0);
    const said = noticesOf(r.other, r.vaultId).filter((k) => !before.includes(k) && (k.startsWith("conflict-copy") || k === "item-brought-back" || k === "saved-over-change"));
    expect(said, "nothing is said").toEqual([]);
  });

  it("copies the displaced version under a fresh id where the row under the copy id does not open", async () => {
    const r = await playRace((f, _itemId, passport) => f.server.faultyOn.set(`${THIS_DEVICE}|${passport.id}`, 503));
    const copyId = copyIdOfRace(r);
    const marked = r.server.items.get(r.itemId)!;
    // The item's own sealed value filed under the copy id: it is bound to the item's id, so it does not open there.
    const junk: WireItem = { ...marked, itemId: copyId, conflict: false, attachmentIds: [], rev: ++r.server.rev };
    r.server.items.set(copyId, junk);
    const before = noticesOf(r.other, r.vaultId);
    await settleOne(r.other, 2);
    expect(r.server.newItemPutsTaken(OTHER_DEVICE, copyId), "nothing is put over the row under the copy id").toEqual([]);
    expect(r.server.items.get(copyId)!.blob, "the row under the copy id stands").toBe(junk.blob);
    const fresh = elsewhere(r, copyId);
    expect(fresh.length, `the displaced version is copied once, under an id of its own: ${r.server.trail.join(" ")}`).toBe(1);
    expectHoldsTheDisplacedVersion(r, fresh[0], "under a fresh id");
    expect(flaggedJobsWaiting(r), "the copy's job ended").toBe(0);
    const said = noticesOf(r.other, r.vaultId).filter((k) => !before.includes(k) && (k.startsWith("conflict-copy") || k === "item-brought-back" || k === "saved-over-change"));
    expect(said, "nothing is said").toEqual([]);
  });

  it("ends where the row under the copy id opens to the same version: no second copy, and nothing is said", async () => {
    const { r, copyId } = await bothWaitThenPushSideLands();
    const before = noticesOf(r.other, r.vaultId);
    r.server.faultyOn.clear();
    await settleOne(r.other, 2);
    expect(r.server.newItemPutsTaken(OTHER_DEVICE, copyId), "nothing is put over the copy").toEqual([]);
    expect(elsewhere(r, copyId).map((x) => openRow(r, x).name), "no second copy is made").toEqual([]);
    expectHoldsTheDisplacedVersion(r, r.server.items.get(copyId), "the push side's copy stands");
    expect(flaggedJobsWaiting(r), "the copy's job ended").toBe(0);
    const said = noticesOf(r.other, r.vaultId).filter((k) => !before.includes(k) && (k.startsWith("conflict-copy") || k === "item-brought-back" || k === "saved-over-change"));
    expect(said, "nothing is said").toEqual([]);
  });
});
