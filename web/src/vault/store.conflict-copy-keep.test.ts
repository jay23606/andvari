// A conflict copy's own put answered `conflict`: what it displaced is compared with the copy as put and kept once where it
// differs (a person's edit of the copy, a rename that takes the mark off, a file replaced by one of the same name and size),
// and a copy made from a marked row waits for the pull's own pass, so another device's copy and its edit are seen first.
// Two devices of one account over the real VaultStore (conflictrace.testkit.ts).
import { beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { openRow, PASSPORT, plainOnServer, refFor, liveRows } from "./conflictfiles.testkit";
import { copyIdOf, copyIdOfRace, OTHER_DEVICE, playRace, type Race, settleOne, THIS_DEVICE } from "./conflictrace.testkit";
import { type Browser, noticesOf } from "./fakesyncserver.testkit";
import type { PendingUpload } from "./store";

type Doc = Parameters<Browser["store"]["save"]>[1];

beforeAll(async () => {
  await initSodium();
});

/**
 * The push side (Bob's first browser) cannot read the passport, so its copy waits; his second device pulls the marked
 * item, and its copy made from the item's history lands under the copy id and is pulled.
 */
async function secondDeviceCopyFirst(): Promise<{ r: Race; copyId: string }> {
  const r = await playRace((f, _itemId, passport) => f.server.faultyOn.set(`${THIS_DEVICE}|${passport.id}`, 503));
  const copyId = copyIdOfRace(r);
  await settleOne(r.other, 2);
  expect(r.server.items.get(copyId), "rig: the second device's copy landed").toBeDefined();
  expect(r.other.store.get(copyId), "rig: the second device holds its copy").toBeDefined();
  return { r, copyId };
}

/** The copy's value as the server holds it, opened. */
const copyValue = (r: Race, copyId: string): Doc => openRow(r, r.server.items.get(copyId)!);

/** The person changes the copy on the second device. */
async function changeOnSecondDevice(r: Race, copyId: string, change: (doc: Doc) => Doc, uploads: PendingUpload[] = []): Promise<void> {
  await r.other.store.save(copyId, change(copyValue(r, copyId)), uploads, undefined, r.vaultId);
}

/** The push side comes back: its waiting copy is put over the second device's copy, and what that keeps lands. */
async function pushSideReturns(r: Race): Promise<void> {
  r.server.faultyOn.clear();
  await settleOne(r.bob, 3);
}

/** The item kept from what the push side's copy put displaced: the copy id and the revision that put was stored at. */
function keptIdOf(r: Race, copyId: string): string {
  const rev = r.server.markedRevOf(copyId);
  expect(rev, `rig: the push side's copy put was answered conflict: ${r.server.trail.join(" ")}`).toBeDefined();
  return copyIdOf(copyId, rev!);
}

const keptRow = (r: Race, copyId: string) => {
  const row = r.server.items.get(keptIdOf(r, copyId));
  expect(row !== undefined && !row.deleted, `the displaced value is kept as an item: ${r.server.trail.join(" ")}`).toBe(true);
  return row!;
};

describe("a conflict copy's put answered conflict keeps what it displaced where it differs", () => {
  it("keeps the person's edit of another device's copy once", async () => {
    const { r, copyId } = await secondDeviceCopyFirst();
    await changeOnSecondDevice(r, copyId, (d) => ({ ...d, notes: "edited" }));
    await pushSideReturns(r);
    expect(openRow(r, keptRow(r, copyId)).notes, "the kept item holds the edit").toBe("edited");
    expect(liveRows(r).filter((x) => openRow(r, x).notes === "edited").length, "the edit is kept once").toBe(1);
  });

  it("keeps a copy the person renamed with the mark taken off", async () => {
    const { r, copyId } = await secondDeviceCopyFirst();
    const plainName = copyValue(r, copyId).name.replace(/ \(conflict [^)]*\)$/, "");
    await changeOnSecondDevice(r, copyId, (d) => ({ ...d, name: plainName }));
    await pushSideReturns(r);
    expect(openRow(r, keptRow(r, copyId)).name, "the kept item holds the name the person gave it").toBe(plainName);
  });

  it("keeps a copy whose file was replaced by one of the same name and size", async () => {
    const { r, copyId } = await secondDeviceCopyFirst();
    const replaced = PASSPORT.bytes().slice();
    replaced[0] = replaced[0]! ^ 0x01;
    const ref = refFor({ ...PASSPORT, bytes: () => replaced });
    expect(ref.size, "rig: the new file has the size of the one it replaces").toBe(PASSPORT.bytes().length);
    await changeOnSecondDevice(r, copyId, (d) => ({ ...d, attachments: (d.attachments ?? []).map((a) => (a.name === PASSPORT.name ? ref : a)) }), [{ id: ref.id, data: replaced }]);
    await pushSideReturns(r);
    const kept = openRow(r, keptRow(r, copyId)).attachments ?? [];
    const keptPassport = kept.find((a) => a.name === PASSPORT.name);
    expect(keptPassport, "the kept item names the replaced file").toBeDefined();
    expect(plainOnServer(r, keptPassport!), "the kept file opens to the replacing bytes").toEqual(replaced);
  });

  it("ends as landed, keeping and saying nothing, where neither the answer nor the history holds the displaced value", async () => {
    const { r, copyId } = await secondDeviceCopyFirst();
    await changeOnSecondDevice(r, copyId, (d) => ({ ...d, notes: "edited" }));
    r.server.omitDisplaced = true;
    r.server.historyNotKept.add(copyId);
    await pushSideReturns(r);
    expect(r.server.trailOf(THIS_DEVICE), "the push side read the copy's history for the displaced value").toContain(`versions:${copyId}`);
    expect(r.server.items.get(keptIdOf(r, copyId)), "nothing is kept").toBeUndefined();
    const copyPuts = r.server.pushedRows.filter((p) => p.device === THIS_DEVICE && p.m.itemId === copyId && p.m.op === "put" && p.m.baseItemRev === 0);
    expect(copyPuts.length, "the copy's put went once and the job tries no more").toBe(1);
    const said = noticesOf(r.bob, r.vaultId).filter((k) => k.startsWith("conflict-copy") || k === "item-brought-back");
    expect(said, "nothing is said").toEqual([]);
  });
});

describe("a copy made from a marked row runs only in the pull's own pass", () => {
  /** Both devices' copies wait on the passport; then the push side's copy lands and is pulled. */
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

  it("leaves another device's copy and the person's edit of it in view", async () => {
    const { r, copyId } = await bothWaitThenPushSideLands();
    await r.bob.store.save(copyId, { ...copyValue(r, copyId), notes: "edited" }, [], undefined, r.vaultId);
    r.server.faultyOn.clear();
    await settleOne(r.other, 2);
    expect(r.server.newItemPutsTaken(OTHER_DEVICE, copyId), "the second device puts nothing over the copy").toEqual([]);
    expect(openRow(r, r.server.items.get(copyId)!).notes, "the copy keeps the edit").toBe("edited");
  });

  it("ends a waiting copy whose row comes back unmarked, in that pull's own pass", async () => {
    const { r, copyId } = await bothWaitThenPushSideLands();
    r.server.faultyOn.clear();
    await settleOne(r.other);
    expect(r.server.newItemPutsTaken(OTHER_DEVICE, copyId), "the second device puts nothing over the copy").toEqual([]);
    const held = (r.other.store as unknown as { unmadeConflictCopies: { job?: { road: string } }[] }).unmadeConflictCopies;
    expect(held.filter((h) => h.job?.road === "flagged").length, "no copy of a marked row waits after that pull").toBe(0);
  });
});
