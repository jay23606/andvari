// The depth cap's line. A kept value's, a moved copy's or a put back's own put answered conflict has landed as it is and
// is never kept or moved again. Where what that put displaced differs from what was saved and opens here, one line
// says so, one per vault with a count, kept as the other copy lines are kept and said once; otherwise nothing is said.
// The page's toast takes only the forms that name nothing.
//
// Driven through the worker's own roads (testing/bgharness.ts, testing/copyfilesrig.ts), with a server on which another
// device writes a value of its own under an item's id just before a put of that item lands, so that put is answered
// conflict.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { CopyRig, ITEM_NAME, SITE, type Doc, type Mutation, type Played } from "./testing/copyfilesrig.ts";
import { conflictCopyId } from "./conflictcopy.ts";
import * as T from "./copy.ts";
import { toB64 } from "./crypto.ts";
import type { CopyToast } from "./messages.ts";
import { copyNoticeLine, copyNoticeLines, copyToastLine } from "./saveoffer.ts";

type Notice = { copyId: string; [k: string]: unknown };
type Status = { copyNotices?: Notice[]; copiesWaiting?: unknown[] };
type Answer = { ok: boolean; copyToast?: CopyToast };

const status = async (rig: CopyRig): Promise<Status> => (await rig.w.popup({ type: "status" })) as Status;
const heldNames = (rig: CopyRig): string[] => [...rig.made.world.trusted().keys()].filter((k: string) => k.includes("conflictCopy:"));
const copyIdOf = (name: string): string => name.slice(name.lastIndexOf(":") + 1);
/** The puts of anything but the login itself (a copy, a kept value, a moved copy, a put back) sent since [since]. */
const puts = (rig: CopyRig, since = 0): Mutation[] => rig.sent.slice(since).filter((m: Mutation) => m.op === "put" && m.itemId !== rig.x);
const isCopyPut = (rig: CopyRig, m: Mutation): boolean => m.op === "put" && m.itemId !== rig.x && m.baseItemRev === 0;

/** [template], an approved line of copy.ts, with its slots filled in order. */
function fill(template: unknown, ...values: string[]): string {
  assert.equal(typeof template, "string", "the line is one of copy.ts");
  return values.reduce((t: string, v, i) => t.replace(`{${i}}`, v), template as string);
}

const elsewhereName = (n: number): string => `${ITEM_NAME} elsewhere ${n}`;
/** The value another device writes the [n]th time: it opens here, and it differs from anything this worker saves. */
const elsewhereDoc = (n: number): Doc => ({ type: "login", name: elsewhereName(n), notes: `written elsewhere ${n}`, login: { username: "bob", password: `pw-e${n}`, uris: [SITE] }, attachments: [] });

/**
 * Another device writes under an item's id just before a put of that item that [when] picks reaches the server, so
 * the put is answered conflict over that write: by default [elsewhereDoc] counted from 1, or what [write] does.
 */
class Elsewhere {
  written = 0;

  constructor(rig: CopyRig, when: (m: Mutation) => boolean, write?: (m: Mutation, n: number) => void) {
    const inner = rig.made.server.override;
    rig.made.server.override = (method: string, path: string, body: any, headers: any) => {
      if (method === "POST" && path === "/api/v1/sync/push" && rig.made.server.account(headers?.authorization) !== null) {
        for (const m of (body?.mutations ?? []) as Mutation[]) {
          if (m.op !== "put" || m.itemId === rig.x || !when(m)) continue;
          this.written++;
          if (write !== undefined) write(m, this.written);
          else rig.write(m.itemId, elsewhereDoc(this.written), Date.now());
        }
      }
      return inner(method, path, body, headers);
    };
  }
}

/** A save over another device's change whose conflict copy is held unsent (its put never reaches the server). Answers
 *  the copy id; nothing is under it yet. */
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

/** A newer app's value (a format above what this extension reads) under [copyId]; answers its sealed bytes. */
function newerValueUnder(rig: CopyRig, copyId: string): string {
  rig.write(copyId, { ...rig.otherVersion!, name: "written by a newer app", attachments: [] }, Date.now());
  const newer = rig.rows.find((r) => r.itemId === copyId)!;
  newer.formatVersion = 99;
  return newer.blob;
}

/** The line is said once: the popup dismisses it as it does after showing it, and later syncs neither send nor say more. */
async function assertSaidOnce(rig: CopyRig, notices: readonly Notice[], why: string): Promise<void> {
  await rig.w.popup({ type: "dismissCopyNotices", copyIds: notices.map((n) => n.copyId) });
  const since = rig.sent.length;
  await rig.sync(3);
  assert.deepEqual(puts(rig, since), [], `nothing is sent again (${why})`);
  assert.deepEqual((await status(rig)).copyNotices ?? [], [], `said once (${why})`);
  assert.deepEqual(heldNames(rig), [], `nothing held at rest (${why})`);
}

/** Nothing said, nothing held, and later syncs send nothing. */
async function assertQuiet(rig: CopyRig, why: string): Promise<void> {
  assert.deepEqual((await status(rig)).copyNotices ?? [], [], `no line (${why})`);
  assert.deepEqual(heldNames(rig), [], `nothing held at rest (${why})`);
  const since = rig.sent.length;
  await rig.sync(2);
  assert.deepEqual(puts(rig, since), [], `nothing is sent again (${why})`);
  assert.deepEqual((await status(rig)).copyNotices ?? [], [], `still no line (${why})`);
}

test("a server that answers conflict to every put: the copy's value is kept once, the kept value's own conflict lands, the sends end, and the line is said once, named in the popup and naming nothing on the page's toast", async () => {
  const rig = await CopyRig.make();
  try {
    new Elsewhere(rig, () => true);
    const { saved } = await rig.startClash();
    const answer = (await saved) as Answer;
    await rig.sync();
    const sent = puts(rig);
    assert.equal(sent.length, 2, `the copy's put and one kept value's, nothing more: ${rig.trail.join(" ")}`);
    const copyId = sent[0]!.itemId;
    assert.equal(sent[1]!.itemId, conflictCopyId(copyId, rig.rowOf(copyId)!.rev), "the second is the kept value's");
    assert.deepEqual(answer.copyToast, { state: "savedOver", count: 1 }, "the save's toast is told the line by its count only");
    const toast = copyToastLine(answer.copyToast!);
    assert.equal(toast, fill(T.SAVED_OVER_ONE_BLANK), "the toast's form names nothing");
    assert.ok(!toast.includes(elsewhereName(1)) && !toast.includes(T.VAULT_ROW_PERSONAL), `no item, no vault on the page: ${toast}`);
    const notices = (await status(rig)).copyNotices ?? [];
    assert.equal(notices.length, 1, `one line: ${JSON.stringify(notices)}`);
    assert.deepEqual(copyNoticeLines(notices as any), [fill(T.SAVED_OVER_ONE, elsewhereName(1), T.VAULT_ROW_PERSONAL)], "the popup names the kept value as saved, in the personal vault");
    assert.equal(heldNames(rig).length, 1, "the line is kept at rest until the popup has said it");
    await assertSaidOnce(rig, notices, "kept value");
  } finally {
    rig.dispose();
  }
});

test("a server that answers conflict to every put, over a newer app's value: one move per copy, the put back's and the moved copy's own conflicts land, the sends end, and one line for the vault counts both", async () => {
  const rig = await CopyRig.make();
  try {
    const { copyId } = await heldUnsent(rig);
    const newerBlob = newerValueUnder(rig, copyId);
    // Every put from here is answered conflict: the copy's own over the newer value, every other over a write of its own.
    new Elsewhere(rig, (m) => !(m.itemId === copyId && m.baseItemRev === 0));
    rig.lift();
    const since = rig.sent.length;
    await rig.sync();
    const sent = puts(rig, since);
    assert.equal(sent.length, 3, `the copy's put, the put back and the moved copy's put, nothing more: ${rig.trail.join(" ")}`);
    const live = rig.rowOf(copyId);
    assert.ok(live !== undefined && live.blob === newerBlob && live.formatVersion === 99, `the newer value is put back: ${rig.trail.join(" ")}`);
    const notices = (await status(rig)).copyNotices ?? [];
    assert.equal(notices.length, 1, `one line for the vault: ${JSON.stringify(notices)}`);
    assert.deepEqual(copyNoticeLines(notices as any), [fill(T.SAVED_OVER_MANY, "2", T.VAULT_ROW_PERSONAL)], "both counted in one line");
    await assertSaidOnce(rig, notices, "moved copy and put back");
  } finally {
    rig.dispose();
  }
});

test("a kept value's own put over a value equal to what it saved (another device's keep of the same value): landed, and nothing is said", async () => {
  const rig = await CopyRig.make();
  try {
    new Elsewhere(rig, () => true, (m) => rig.write(m.itemId, elsewhereDoc(1), Date.now()));
    const { saved } = await rig.startClash();
    const answer = (await saved) as Answer;
    await rig.sync();
    assert.equal(puts(rig).length, 2, `the copy's put and one kept value's, nothing more: ${rig.trail.join(" ")}`);
    assert.equal(answer.copyToast, undefined, "the toast says nothing of it");
    await assertQuiet(rig, "an equal value");
  } finally {
    rig.dispose();
  }
});

test("a kept value's own put over a value that does not open here (junk at a format read here, or a newer app's value): landed, and nothing is said", async () => {
  for (const how of ["junk", "newer"] as const) {
    const rig = await CopyRig.make();
    try {
      new Elsewhere(rig, () => true, (m, n) => {
        rig.write(m.itemId, elsewhereDoc(n), Date.now());
        if (n === 1) return;
        const row = rig.rows.find((r) => r.itemId === m.itemId)!;
        if (how === "junk") row.blob = toB64(crypto.getRandomValues(new Uint8Array(96)));
        else row.formatVersion = 99;
      });
      const { saved } = await rig.startClash();
      const answer = (await saved) as Answer;
      await rig.sync();
      assert.equal(puts(rig).length, 2, `the copy's put and one kept value's, nothing more (${how}): ${rig.trail.join(" ")}`);
      assert.equal(answer.copyToast, undefined, `the toast says nothing of it (${how})`);
      await assertQuiet(rig, how);
    } finally {
      rig.dispose();
    }
  }
});

test("a put back over this device's own copy, already moved aside (that copy stored again at a later revision): landed, and nothing is said", async () => {
  const rig = await CopyRig.make();
  try {
    const { copyId } = await heldUnsent(rig);
    const newerBlob = newerValueUnder(rig, copyId);
    new Elsewhere(rig, (m) => m.itemId === copyId && m.baseItemRev > 0, () => {
      const own = rig.rows.find((r) => r.itemId === copyId)!;
      own.rev = ++rig.acct.rev;
    });
    rig.lift();
    const since = rig.sent.length;
    await rig.sync();
    assert.equal(puts(rig, since).length, 3, `the copy's put, the put back and the moved copy's put, nothing more: ${rig.trail.join(" ")}`);
    const live = rig.rowOf(copyId);
    assert.ok(live !== undefined && live.blob === newerBlob && live.formatVersion === 99, `the newer value is put back: ${rig.trail.join(" ")}`);
    await assertQuiet(rig, "this device's own copy");
  } finally {
    rig.dispose();
  }
});

test("the line's six forms: one item named or not, in a vault named or not, and several items in a vault named or not", () => {
  const n = (itemName: string, itemIds: string[], vaultName?: string) => ({ copyId: "c", kind: "save" as const, itemName, fileNames: [], savedOver: { vaultId: "v", itemIds, ...(vaultName !== undefined ? { vaultName } : {}) } });
  const marked = `${ITEM_NAME} (conflict 2026-12-14)`;
  assert.equal(copyNoticeLine(n(marked, ["a"], "Team")), fill(T.SAVED_OVER_ONE, marked, "Team"), "one, item and vault named");
  assert.equal(copyNoticeLine(n(marked, ["a"])), fill(T.SAVED_OVER_ONE_NO_VAULT, marked), "one, no vault name to show");
  assert.equal(copyNoticeLine(n("", ["a"], "Team")), fill(T.SAVED_OVER_ONE_UNNAMED, "Team"), "one, no item name");
  assert.equal(copyNoticeLine(n("   ", ["a"], "Team")), fill(T.SAVED_OVER_ONE_UNNAMED, "Team"), "one, an item name of spaces only");
  assert.equal(copyNoticeLine(n("", ["a"])), fill(T.SAVED_OVER_ONE_BLANK), "one, neither named");
  assert.equal(copyNoticeLine(n("", ["a", "b", "c"], "Team")), fill(T.SAVED_OVER_MANY, "3", "Team"), "several, vault named");
  assert.equal(copyNoticeLine(n(marked, ["a", "b"])), fill(T.SAVED_OVER_MANY_NO_VAULT, "2"), "several, no vault name to show");
});

test("the page's toast takes only the forms that name nothing", () => {
  assert.equal(copyToastLine({ state: "savedOver", count: 1 } as CopyToast), fill(T.SAVED_OVER_ONE_BLANK), "one");
  assert.equal(copyToastLine({ state: "savedOver", count: 4 } as CopyToast), fill(T.SAVED_OVER_MANY_NO_VAULT, "4"), "several");
  for (const count of [1, 2, 4]) assert.ok(!copyToastLine({ state: "savedOver", count } as CopyToast).includes("“"), `no name in quotes (${count})`);
});
