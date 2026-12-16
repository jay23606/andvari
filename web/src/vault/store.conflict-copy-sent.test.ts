// A copy made from a marked row whose own put was sent and waits (answered conflict, the displaced value left out of the
// answer and the read of the copy's history failing once) is sent again under its one mutation id at the next pull. That
// pull serves the copy's own put under the copy id; finding it there never ends the job. The value the put displaced (the
// person's edit of another device's copy) is then compared and kept once. Two devices of one account over the real
// VaultStore (conflictrace.testkit.ts).
import { beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { liveRows, openRow } from "./conflictfiles.testkit";
import { copyIdOf, copyIdOfRace, OTHER_DEVICE, playRace, type Race, settleOne, THIS_DEVICE } from "./conflictrace.testkit";
import type { KeptConflictCopy } from "./idbcache";

beforeAll(async () => {
  await initSodium();
});

/** The second device's store, as far as the test reads its jobs at rest. */
interface JobsAtRest {
  cache: { conflictCopyJobs(): Promise<KeptConflictCopy[]> };
  keptJobOf(kept: KeptConflictCopy): { road: string; sent?: boolean } | null;
}

/**
 * Both devices' copies wait on the passport. The second device's copy, made from the marked row, runs in a pull's pass;
 * as its first file goes up (after that pull), the push side's copy lands under the copy id and the person edits it there.
 * The second device's put then displaces that edit: the server answers conflict without the displaced value, and the
 * read of the copy's history fails, so its job waits.
 */
async function flaggedPutWaitsOverAnEdit(): Promise<{ r: Race; copyId: string }> {
  const r = await playRace((f, _itemId, passport) => {
    f.server.faultyOn.set(`${THIS_DEVICE}|${passport.id}`, 503);
    f.server.faultyOn.set(`${OTHER_DEVICE}|${passport.id}`, 503);
  });
  const copyId = copyIdOfRace(r);
  await settleOne(r.other);
  expect(r.server.items.get(copyId), "rig: no copy landed while both wait").toBeUndefined();
  let ran = false;
  r.server.onCall = async (device, entry) => {
    if (ran || device !== OTHER_DEVICE || !entry.startsWith("upload:") || !entry.endsWith(`:${copyId}`)) return;
    ran = true;
    r.server.faultyOn.delete(`${THIS_DEVICE}|${r.passport.id}`);
    await settleOne(r.bob, 2);
    const landed = r.server.items.get(copyId);
    expect(landed, "rig: the push side's copy landed").toBeDefined();
    expect(r.bob.store.get(copyId), "rig: the push side holds its copy").toBeDefined();
    await r.bob.store.save(copyId, { ...openRow(r, landed!), notes: "edited" }, [], undefined, r.vaultId);
    r.server.omitDisplaced = true;
    r.server.historyFault = 503;
  };
  r.server.faultyOn.delete(`${OTHER_DEVICE}|${r.passport.id}`);
  await settleOne(r.other);
  r.server.onCall = null;
  const theirs = r.server.trailOf(OTHER_DEVICE);
  expect(ran, `rig: the push side's copy landed and was edited while the second device's copy went up: ${theirs.join(" ")}`).toBe(true);
  expect(theirs, "rig: the second device's put was answered conflict").toContain(`put:${copyId}:conflict`);
  expect(theirs, "rig: its read of the copy's history failed").toContain(`refused-versions:${copyId}:503`);
  r.server.historyFault = null;
  return { r, copyId };
}

describe("a copy made from a marked row, its put sent and waiting, is sent again and settles what it displaced", () => {
  it("the waiting job's record at rest says its put was sent", async () => {
    const { r, copyId } = await flaggedPutWaitsOverAnEdit();
    const store = r.other.store as unknown as JobsAtRest;
    const atRest = (await store.cache.conflictCopyJobs()).filter((k) => k.copyId === copyId).map((k) => store.keptJobOf(k));
    expect(atRest.map((j) => j?.road), "rig: the second device's job waits at rest").toEqual(["flagged"]);
    expect(atRest[0]?.sent, "the job's record at rest says its put was sent").toBe(true);
  });

  it("keeps the person's edit of the other device's copy once at the next pull", async () => {
    const { r, copyId } = await flaggedPutWaitsOverAnEdit();
    await settleOne(r.other, 2);
    const rev = r.server.markedRevOf(copyId);
    expect(rev, `rig: the copy's put was answered conflict: ${r.server.trail.join(" ")}`).toBeDefined();
    const theirs = r.server.trailOf(OTHER_DEVICE);
    const kept = r.server.items.get(copyIdOf(copyId, rev!));
    expect(kept !== undefined && !kept.deleted, `the displaced value is kept as an item: ${theirs.join(" ")}`).toBe(true);
    expect(openRow(r, kept!).notes, "the kept item holds the edit").toBe("edited");
    expect(liveRows(r).filter((x) => openRow(r, x).notes === "edited").length, "the edit is kept once").toBe(1);
    expect(theirs, `the put was sent again under its mutation id and answered from the journal: ${theirs.join(" ")}`).toContain(`replayed:put:${copyId}:conflict`);
  });
});
