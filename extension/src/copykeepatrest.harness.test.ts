// While a kept value is held in this worker's memory only (its record could not be written), the copy's own record
// stays at rest, so a stopped worker still keeps the displaced value at the next run.
//
// Driven through the worker's own roads (testing/bgharness.ts, testing/copyfilesrig.ts).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { CopyRig, type Mutation, type Played } from "./testing/copyfilesrig.ts";
import { conflictCopyId } from "./conflictcopy.ts";

const heldNames = (rig: CopyRig): string[] => [...rig.made.world.trusted().keys()].filter((k: string) => k.includes("conflictCopy:"));
const copyIdOf = (name: string): string => name.slice(name.lastIndexOf(":") + 1);
const isCopyPut = (rig: CopyRig, m: Mutation): boolean => m.op === "put" && m.itemId !== rig.x && m.baseItemRev === 0;

const EDITED_NOTES = "edited on another device";

/** A save over another device's change, whose conflict copy is held unsent (its put never reaches the server). */
async function heldUnsent(rig: CopyRig): Promise<{ p: Played; copyId: string }> {
  const { played: p, saved } = await rig.startClash(() => void (rig.dropPush = (ms) => ms.some((m) => isCopyPut(rig, m))));
  await saved;
  await settle(40);
  const names = heldNames(rig);
  assert.equal(names.length, 1, `one copy held unsent: ${rig.trail.join(" ")}`);
  const copyId = copyIdOf(names[0]!);
  assert.equal(rig.rowOf(copyId), undefined, "nothing under the copy id yet");
  return { p, copyId };
}

test("a kept value whose record cannot be written is held in memory only: the copy's own record stays at rest, and after the worker stops the edit is still kept once", async () => {
  const rig = await CopyRig.make();
  try {
    const { copyId } = await heldUnsent(rig);
    const full = rig.writeFullCopy(copyId);
    rig.write(copyId, { ...full, notes: EDITED_NOTES }, Date.now());
    const world = rig.made.world as unknown as { idbFault?: (name: string, op: string, key: unknown) => boolean };
    // Every held record but the copy's own fails to be written.
    world.idbFault = (name, op, key) => name === "andvari-trusted" && op === "put" && String(key).includes("conflictCopy:") && !String(key).endsWith(copyId);
    rig.lift();
    rig.journal = true;
    await rig.sync(2);
    assert.ok(rig.trail.includes(`put:${copyId}:conflict`), `the copy's put was answered conflict: ${rig.trail.join(" ")}`);
    const firstKeepId = conflictCopyId(copyId, rig.rowOf(copyId)!.rev);
    assert.deepEqual(rig.trail.filter((t) => t.includes(firstKeepId)), [], `nothing of the kept value is sent while it is held in memory only (no file sealed under keys a stopped worker loses): ${rig.trail.join(" ")}`);
    assert.deepEqual(heldNames(rig).map(copyIdOf), [copyId], `the copy's own record stays at rest while the kept value is in memory only: ${rig.trail.join(" ")}`);
    world.idbFault = undefined;
    await rig.restartWorker();
    rig.lift();
    await rig.sync(2);
    const keepId = conflictCopyId(copyId, rig.rowOf(copyId)!.rev);
    const kept = rig.rowOf(keepId);
    assert.ok(kept !== undefined, `the edit is kept after the worker stopped: ${JSON.stringify(rig.namesOf(rig.others()))}; trail ${rig.trail.join(" ")}`);
    assert.equal(rig.openRow(kept!).notes, EDITED_NOTES, "the kept item holds the edit");
    assert.deepEqual(rig.others().map((r) => r.itemId).sort(), [copyId, keepId].sort(), `the copy and the kept edit, nothing else: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    assert.deepEqual(heldNames(rig), [], "nothing held at rest once both landed");
  } finally {
    rig.dispose();
  }
});
