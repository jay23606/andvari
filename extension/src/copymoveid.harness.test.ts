// A copy moved aside (a newer app's value put back under the copy id) has an id of its own, never the id a kept value
// takes: so a later run that reads the displaced value never takes the moved copy for the kept value, and that value is
// kept once.
//
// Driven through the worker's own roads (testing/bgharness.ts, testing/copyfilesrig.ts).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { CopyRig, type Mutation, type Played } from "./testing/copyfilesrig.ts";

const heldNames = (rig: CopyRig): string[] => [...rig.made.world.trusted().keys()].filter((k: string) => k.includes("conflictCopy:"));
const copyIdOf = (name: string): string => name.slice(name.lastIndexOf(":") + 1);
const isCopyPut = (rig: CopyRig, m: Mutation): boolean => m.op === "put" && m.itemId !== rig.x && m.baseItemRev === 0;

const NEWER_NAME = "written by a newer app";

type Override = (m: string, path: string, body: any, headers: any) => unknown;

/** The rig's push answers, each conflict answer passed through [change] before the worker reads it. */
function changeAnswers(rig: CopyRig, change: (result: any) => void): void {
  const inner = rig.made.server.override as Override;
  rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
    const out = inner(m, path, body, headers);
    if (out === null || m !== "POST" || path !== "/api/v1/sync/push") return out;
    return Promise.resolve(out).then(async (resp: Response) => {
      const answer = await resp.json();
      for (const r of answer.results ?? []) if (r.status === "conflict") change(r);
      return new Response(JSON.stringify(answer), { status: resp.status, headers: { "content-type": "application/json" } });
    });
  };
}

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

test("a move whose put back had no answer, run again by a build that reads the newer value: that value is kept once, never taken for the moved copy", async () => {
  const rig = await CopyRig.make();
  try {
    const { copyId } = await heldUnsent(rig);
    rig.write(copyId, { ...rig.otherVersion!, name: NEWER_NAME, attachments: [] }, Date.now());
    rig.rows.find((r) => r.itemId === copyId)!.formatVersion = 99;
    // Once on, the conflict answer naming the newer value gives it at a format this extension reads (its sealed bytes
    // are bound to that format): the same value as a build that reads the newer format sees it.
    let readable = false;
    changeAnswers(rig, (r) => {
      if (readable && r.serverItem?.itemId === copyId && r.serverItem.formatVersion === 99) r.serverItem.formatVersion = 1;
    });
    rig.lift();
    rig.journal = true;
    // The put back never reaches the server.
    rig.dropPush = (ms) => ms.some((m) => m.op === "put" && m.itemId === copyId && m.baseItemRev !== 0);
    await rig.sync();
    assert.ok(rig.trail.includes(`put:${copyId}:conflict`), `the copy's put was answered conflict: ${rig.trail.join(" ")}`);
    assert.ok(rig.trail.includes("push-dropped"), `the put back had no answer: ${rig.trail.join(" ")}`);
    rig.lift();
    readable = true;
    await rig.sync(3);
    assert.ok(rig.trail.some((t) => t.startsWith(`replayed:${copyId}:conflict`)), `the re-send is answered from the journal: ${rig.trail.join(" ")}`);
    const names = rig.namesOf(rig.others());
    assert.equal(names.filter((n) => n === NEWER_NAME).length, 1, `the newer value is kept once: ${JSON.stringify(names)}; trail ${rig.trail.join(" ")}`);
    assert.deepEqual(heldNames(rig), [], "nothing held at rest once all landed");
  } finally {
    rig.dispose();
  }
});
