// A copy of a version without files takes the same compare and keep as one with files: another device's copy under the
// copy id, edited by the person before this device's put reaches the server, is kept once.
//
// Driven through the worker's own roads (testing/bgharness.ts, testing/copyfilesrig.ts).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { CopyRig, ELSEWHERE_AT, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, SITE, type Doc, type Mutation } from "./testing/copyfilesrig.ts";
import { conflictCopyId } from "./conflictcopy.ts";

type Status = { copyNotices?: unknown[]; copiesWaiting?: unknown[] };

const status = async (rig: CopyRig): Promise<Status> => (await rig.w.popup({ type: "status" })) as Status;
const heldNames = (rig: CopyRig): string[] => [...rig.made.world.trusted().keys()].filter((k: string) => k.includes("conflictCopy:"));
const isCopyPut = (rig: CopyRig, m: Mutation): boolean => m.op === "put" && m.itemId !== rig.x && m.baseItemRev === 0;
const markedName = (at: number): string => `${ITEM_NAME} (conflict ${new Date(at).toISOString().slice(0, 10)})`;

const EDITED_NOTES = "edited on another device";

type Override = (m: string, path: string, body: any, headers: any) => unknown;

test("a copy without files: another device's copy under the copy id, edited by the person before this device's copy put reaches the server, is kept once", async () => {
  const rig = await CopyRig.make();
  try {
    const plain = (): Doc => ({ type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] } });
    let copyId = "";
    const inner = rig.made.server.override as Override;
    rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
      if (copyId === "" && m === "POST" && path === "/api/v1/sync/push") {
        const put = ((body?.mutations ?? []) as Mutation[]).find((x) => isCopyPut(rig, x));
        if (put !== undefined) {
          // Just before this device's copy put arrives: another device's copy of the same version is under the copy id,
          // and the person has edited it there.
          copyId = put.itemId;
          rig.write(copyId, { ...plain(), name: markedName(ELSEWHERE_AT), notes: EDITED_NOTES }, Date.now());
        }
      }
      return inner(m, path, body, headers);
    };
    const { saved } = await rig.startClash(() => {}, () => plain());
    await saved;
    await settle(40);
    await rig.sync();
    assert.notEqual(copyId, "", `the copy was put: ${rig.trail.join(" ")}`);
    assert.ok(rig.trail.includes(`put:${copyId}:conflict`), `the copy's put was answered conflict: ${rig.trail.join(" ")}`);
    const copyRow = rig.rowOf(copyId);
    assert.ok(copyRow !== undefined, "the copy stands");
    assert.equal(rig.openRow(copyRow!).notes, ELSEWHERE_NOTES, "the copy as put stands under its id");
    const keepId = conflictCopyId(copyId, copyRow!.rev);
    const kept = rig.rowOf(keepId);
    assert.ok(kept !== undefined, `the edit is kept under the id derived from the copy id and its put's revision: ${JSON.stringify(rig.namesOf(rig.others()))}; trail ${rig.trail.join(" ")}`);
    assert.equal(rig.openRow(kept!).notes, EDITED_NOTES, "the kept item holds the edit");
    assert.deepEqual(rig.others().map((r) => r.itemId).sort(), [copyId, keepId].sort(), `the copy and the kept edit, nothing else: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    const st = await status(rig);
    assert.deepEqual(st.copyNotices ?? [], [], "no copy line");
    assert.deepEqual(st.copiesWaiting ?? [], [], "no copy waits");
    assert.deepEqual(heldNames(rig), [], "no record held at rest");
    const sent = rig.sent.length;
    await rig.sync(2);
    assert.deepEqual(rig.copyPuts(sent), [], "kept once: nothing is sent again at later syncs");
    assert.deepEqual(rig.others().map((r) => r.itemId).sort(), [copyId, keepId].sort(), "and nothing more is made");
  } finally {
    rig.dispose();
  }
});

test("a copy without files held at rest, its put never sent before the worker stopped: the next worker life reads it back and puts it", async () => {
  const rig = await CopyRig.make();
  try {
    const plain = (): Doc => ({ type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] } });
    const { saved } = await rig.startClash(() => void (rig.dropPush = (ms) => ms.some((m) => isCopyPut(rig, m))), () => plain());
    await saved;
    await settle(40);
    const names = heldNames(rig);
    assert.equal(names.length, 1, `one copy held at rest, unsent: ${rig.trail.join(" ")}`);
    const copyId = names[0]!.slice(names[0]!.lastIndexOf(":") + 1);
    assert.equal(rig.rowOf(copyId), undefined, "nothing under the copy id yet");
    await rig.restartWorker();
    rig.lift();
    await rig.sync();
    const row = rig.rowOf(copyId);
    assert.ok(row !== undefined, `the copy is put by the next worker life: ${rig.trail.join(" ")}`);
    assert.equal(rig.openRow(row!).notes, ELSEWHERE_NOTES, "the copy holds the other version");
    assert.deepEqual(heldNames(rig), [], "no record held at rest once it landed");
  } finally {
    rig.dispose();
  }
});
