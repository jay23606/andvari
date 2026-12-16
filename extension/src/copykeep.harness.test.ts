// A held conflict copy's own put answered conflict: the put was applied over a value under the copy id. That value is
// read (the answer's served item, or the copy's history when the answer leaves it out) and compared with the copy as
// put: an equal value, a deletion, one that does not open, or none to be read ends the copy as landed with nothing kept
// and nothing said; any other value (a person's edit of the copy, a rename that takes the mark off) is kept once as an
// item of its own, its files sent again under ids and keys of its own. And the push side makes its copy even when an
// item under the copy id is already in the store.
//
// Driven through the worker's own roads (testing/bgharness.ts, testing/copyfilesrig.ts). The rig serves no history
// route, so each case here adds one (History): the server's earlier versions of an item, newest first.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { CopyRig, ELSEWHERE_AT, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, PASSPORT, PASSPORT_NAME, RECEIPT, RECEIPT_NAME, SITE, type Doc, type Mutation, type Played, type Row } from "./testing/copyfilesrig.ts";
import { conflictCopyId, conflictMoveId } from "./conflictcopy.ts";
import { fromB64, toB64 } from "./crypto.ts";

type Status = { copyNotices?: unknown[]; copiesWaiting?: unknown[]; conflictCopiesWaiting?: number };

const status = async (rig: CopyRig): Promise<Status> => (await rig.w.popup({ type: "status" })) as Status;
const heldNames = (rig: CopyRig): string[] => [...rig.made.world.trusted().keys()].filter((k: string) => k.includes("conflictCopy:"));
const copyIdOf = (name: string): string => name.slice(name.lastIndexOf(":") + 1);
const isCopyPut = (rig: CopyRig, m: Mutation): boolean => m.op === "put" && m.itemId !== rig.x && m.baseItemRev === 0;
const markedName = (at: number): string => `${ITEM_NAME} (conflict ${new Date(at).toISOString().slice(0, 10)})`;
const same = (a: Uint8Array | null, b: Uint8Array): boolean => a !== null && a.length === b.length && a.every((x, i) => x === b[i]);
const bytesNamed = (name: string): Uint8Array => (name === PASSPORT_NAME ? PASSPORT : RECEIPT);

const EDITED_NOTES = "edited on another device";

/** The server's history route, and conflict answers to a copy's put that leave the displaced value out, as a test sets
 *  them; every other request goes on to the rig. */
class History {
  readonly asked: string[] = [];
  /** A conflict answer to a copy's put leaves out the value it displaced, as an answer from the journal may. */
  omitServed = false;
  /** The history read answers with no version at all. */
  empty = false;

  constructor(rig: CopyRig) {
    const inner = rig.made.server.override;
    rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
      const route = /^\/api\/v1\/items\/([0-9a-f-]{36})\/versions$/.exec(path);
      if (m === "GET" && route !== null) {
        if (rig.made.server.account(headers?.authorization) === null) return null;
        const id = route[1]!;
        this.asked.push(id);
        rig.trail.push(`versions:${id}`);
        const versions = this.empty ? [] : rig.earlierVersions(id).reverse().map((v: Row) => ({ rev: v.rev, blob: v.blob, formatVersion: v.formatVersion, archivedAt: v.updatedAt }));
        return new Response(JSON.stringify({ itemId: id, versions }), { status: 200, headers: { "content-type": "application/json" } });
      }
      const out = inner(m, path, body, headers);
      if (out === null || !this.omitServed || m !== "POST" || path !== "/api/v1/sync/push") return out;
      return Promise.resolve(out).then(async (resp: Response) => {
        const answer = await resp.json();
        for (const r of answer.results ?? []) {
          const sent = (body.mutations as Mutation[]).find((x) => x.mutationId === r.mutationId);
          if (r.status === "conflict" && sent !== undefined && isCopyPut(rig, sent)) delete r.serverItem;
        }
        return new Response(JSON.stringify(answer), { status: resp.status, headers: { "content-type": "application/json" } });
      });
    };
  }
}

/**
 * Road (b) up to the copy's put: a save over another device's change, whose conflict copy is held unsent (its put never
 * reaches the server: the device went offline before it), then another device's whole copy of the other version lands
 * under the copy id (that device's own files, its own keys). Answers the copy id and that device's copy.
 */
async function heldWhileAnotherCopyLands(rig: CopyRig): Promise<{ p: Played; copyId: string; full: Doc }> {
  const { p, copyId } = await heldUnsent(rig);
  const full = rig.writeFullCopy(copyId);
  return { p, copyId, full };
}

/** Road (b) up to the copy's put: a save over another device's change, whose conflict copy is held unsent (its put never
 *  reaches the server). Answers the copy id; nothing is under it yet. */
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

/** The id a value the copy's put displaced is kept under: derived from the copy id and the revision the server stored
 *  that put at (the copy's live row, which nothing writes over in these cases). */
const keptIdOf = (rig: CopyRig, copyId: string): string => conflictCopyId(copyId, rig.rowOf(copyId)!.rev);

/** The ids of the files [doc] names. */
const fileIdsOf = (doc: Doc): string[] => (doc.attachments ?? []).map((a) => a.id);

/** The copy under [copyId] holds the copy as this device put it: the other version, its files under ids of the copy's own. */
function assertCopyAsPut(rig: CopyRig, p: Played, copyId: string, why: string): void {
  const row = rig.rowOf(copyId);
  assert.ok(row !== undefined, `the copy stands (${why})`);
  rig.assertHoldsTheOtherVersion(p, copyId, row!, new Map([[PASSPORT_NAME, PASSPORT], [RECEIPT_NAME, RECEIPT]]), why);
}

/** The value kept under [keepId]: named [name], holding [notes], with both files, each under an id of its own (none of
 *  [srcIds]), bound to the kept item, opening under the key it names to that file's bytes. */
function assertKept(rig: CopyRig, keepId: string, name: string, notes: string, srcIds: readonly string[], why: string): void {
  const row = rig.rowOf(keepId);
  assert.ok(row !== undefined, `kept under the id derived from the copy id and the revision its put was stored at (${why}): ${JSON.stringify(rig.namesOf(rig.others()))}; trail ${rig.trail.join(" ")}`);
  const doc = rig.openRow(row!);
  assert.equal(doc.name, name, `the kept item's name is the displaced value's own (${why})`);
  assert.equal(doc.notes, notes, `the kept item holds the displaced value's text (${why})`);
  const refs = doc.attachments ?? [];
  assert.deepEqual(row!.attachmentIds, refs.map((a) => a.id), `the kept item's row names exactly the files its document names (${why})`);
  assert.deepEqual(refs.map((a) => a.name).sort(), [PASSPORT_NAME, RECEIPT_NAME].sort(), `the kept item's files (${why})`);
  for (const ref of refs) {
    assert.ok(!srcIds.includes(ref.id), `${ref.name}: an id of the kept item's own (${why})`);
    assert.equal(rig.files.get(ref.id)?.itemId, keepId, `${ref.name}: bound to the kept item (${why})`);
    assert.ok(same(rig.plainOf(ref), bytesNamed(ref.name)), `${ref.name}: opens to the displaced file's bytes (${why})`);
  }
}

/** Nothing is said and nothing waits. */
async function assertQuiet(rig: CopyRig, why: string): Promise<void> {
  const st = await status(rig);
  assert.deepEqual(st.copyNotices ?? [], [], `no copy line (${why})`);
  assert.deepEqual(st.copiesWaiting ?? [], [], `no copy waits (${why})`);
  assert.deepEqual(heldNames(rig), [], `no record held at rest (${why})`);
}

test("road (b): a held copy put over the person's edit of another device's copy keeps the edit once as an item of its own, with both files, and says nothing more than a copy that lands", async () => {
  const rig = await CopyRig.make();
  try {
    const { p, copyId, full } = await heldWhileAnotherCopyLands(rig);
    rig.write(copyId, { ...full, notes: EDITED_NOTES }, Date.now());
    rig.lift();
    await rig.sync();
    const keepId = keptIdOf(rig, copyId);
    assertCopyAsPut(rig, p, copyId, "the copy as put stands under its id");
    assertKept(rig, keepId, full.name, EDITED_NOTES, fileIdsOf(full), "the edit");
    assert.deepEqual(rig.others().map((r) => r.itemId).sort(), [copyId, keepId].sort(), `the copy and the kept edit, nothing else: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    await assertQuiet(rig, "both landed whole");
    const sent = rig.sent.length;
    await rig.sync(2);
    assert.deepEqual(rig.copyPuts(sent), [], "kept once: nothing is sent again at later syncs");
    assert.deepEqual(rig.others().map((r) => r.itemId).sort(), [copyId, keepId].sort(), "and nothing more is made");
  } finally {
    rig.dispose();
  }
});

test("a served value equal to the copy apart from the mark's date, the file ids and the file keys: the served files are read and compared, the copy has landed, nothing is kept and nothing is said", async () => {
  const rig = await CopyRig.make();
  try {
    const { p, copyId } = await heldWhileAnotherCopyLands(rig);
    const other = rig.otherVersion!;
    const refs = (other.attachments ?? []).map((a) => rig.file(copyId, a.name, rig.plainOf(a)!));
    rig.write(copyId, { ...other, name: markedName(Date.UTC(2026, 11, 2)), attachments: refs }, Date.now());
    rig.lift();
    await rig.sync();
    for (const ref of refs) assert.ok(rig.trail.includes(`download:${ref.id}`), `${ref.name}: the served file is read to compare its content: ${rig.trail.join(" ")}`);
    assertCopyAsPut(rig, p, copyId, "landed");
    assert.deepEqual(rig.others().map((r) => r.itemId), [copyId], `nothing kept: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    await assertQuiet(rig, "an equal value");
  } finally {
    rig.dispose();
  }
});

test("a served value that does not open: the copy has landed, nothing is kept and nothing is said", async () => {
  const rig = await CopyRig.make();
  try {
    const { p, copyId } = await heldWhileAnotherCopyLands(rig);
    const row = rig.rows.find((r) => r.itemId === copyId)!;
    const sealed = fromB64(row.blob);
    sealed[sealed.length - 1] = sealed[sealed.length - 1]! ^ 0x01;
    row.blob = toB64(sealed);
    rig.lift();
    await rig.sync();
    assertCopyAsPut(rig, p, copyId, "landed");
    assert.deepEqual(rig.others().map((r) => r.itemId), [copyId], `nothing kept: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    await assertQuiet(rig, "a value that does not open");
  } finally {
    rig.dispose();
  }
});

test("the person renamed the other device's copy and took the mark off: that is a difference, kept once under its own name", async () => {
  const rig = await CopyRig.make();
  try {
    const { p, copyId, full } = await heldWhileAnotherCopyLands(rig);
    rig.write(copyId, { ...full, name: ITEM_NAME }, Date.now());
    rig.lift();
    await rig.sync();
    const keepId = keptIdOf(rig, copyId);
    assertCopyAsPut(rig, p, copyId, "the copy as put stands under its id");
    assertKept(rig, keepId, ITEM_NAME, ELSEWHERE_NOTES, fileIdsOf(full), "the rename");
    assert.deepEqual(rig.others().map((r) => r.itemId).sort(), [copyId, keepId].sort(), `the copy and the renamed value, nothing else: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    await assertQuiet(rig, "both landed whole");
  } finally {
    rig.dispose();
  }
});

test("a held copy put over another device's copy of the live value (its text only, marked for today): that value is the item itself, so the copy has landed, nothing is kept and nothing is said", async () => {
  const rig = await CopyRig.make();
  try {
    const { p, copyId } = await heldUnsent(rig);
    rig.writeWinnerCopy(copyId);
    rig.lift();
    await rig.sync();
    assertCopyAsPut(rig, p, copyId, "landed");
    assert.deepEqual(rig.others().map((r) => r.itemId), [copyId], `nothing kept: ${JSON.stringify(rig.namesOf(rig.others()))}; trail ${rig.trail.join(" ")}`);
    await assertQuiet(rig, "a copy of the live value");
    const sent = rig.sent.length;
    await rig.sync(2);
    assert.deepEqual(rig.copyPuts(sent), [], "nothing is sent again at later syncs");
  } finally {
    rig.dispose();
  }
});

test("the person edited another device's copy of the live value: that is a difference, kept once", async () => {
  const rig = await CopyRig.make();
  try {
    const { p, copyId } = await heldUnsent(rig);
    const winner = rig.writeWinnerCopy(copyId);
    rig.write(copyId, { ...winner, notes: EDITED_NOTES }, Date.now());
    rig.lift();
    await rig.sync();
    const keepId = keptIdOf(rig, copyId);
    assertCopyAsPut(rig, p, copyId, "the copy as put stands under its id");
    const kept = rig.rowOf(keepId);
    assert.ok(kept !== undefined, `the edit is kept under the derived id: ${JSON.stringify(rig.namesOf(rig.others()))}; trail ${rig.trail.join(" ")}`);
    assert.equal(rig.openRow(kept!).notes, EDITED_NOTES, "the kept item holds the edit");
    assert.deepEqual(rig.others().map((r) => r.itemId).sort(), [copyId, keepId].sort(), `the copy and the kept edit, nothing else: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    await assertQuiet(rig, "both landed whole");
  } finally {
    rig.dispose();
  }
});

test("a held copy put over a newer app's value (a format above what this extension reads): that value is put back as it is under the copy id, and the copy's own value is kept under the derived id with its files", async () => {
  const rig = await CopyRig.make();
  try {
    const { p, copyId } = await heldUnsent(rig);
    rig.write(copyId, { ...rig.otherVersion!, name: markedName(Date.now()), attachments: [] }, Date.now());
    const newer = rig.rows.find((r) => r.itemId === copyId)!;
    newer.formatVersion = 99;
    const newerBlob = newer.blob;
    rig.lift();
    await rig.sync();
    const live = rig.rowOf(copyId);
    assert.ok(live !== undefined && live.blob === newerBlob && live.formatVersion === 99, `the newer value is put back as it is under the copy id: ${rig.trail.join(" ")}`);
    const asPut = rig.earlierVersions(copyId).at(-1)!;
    rig.assertHoldsTheOtherVersion(p, copyId, asPut, new Map([[PASSPORT_NAME, PASSPORT], [RECEIPT_NAME, RECEIPT]]), "the copy as put, now in the copy's history");
    const keepId = conflictMoveId(copyId, asPut.rev);
    assert.notEqual(keepId, conflictCopyId(copyId, asPut.rev), "the moved copy's id is never the id a kept value takes");
    assertKept(rig, keepId, markedName(ELSEWHERE_AT), ELSEWHERE_NOTES, fileIdsOf(rig.openRow(asPut)), "the copy's own value");
    assert.deepEqual(rig.others().map((r) => r.itemId).sort(), [copyId, keepId].sort(), `the newer value and the copy, nothing else: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    await assertQuiet(rig, "both landed whole");
    const sent = rig.sent.length;
    await rig.sync(2);
    assert.deepEqual(rig.sent.slice(sent).filter((m: Mutation) => m.op === "put"), [], "nothing is sent again at later syncs");
  } finally {
    rig.dispose();
  }
});

test("a conflict answer that leaves the displaced value out, and a history that holds no version below the put: read once, the copy has landed, nothing is kept, nothing is said, and nothing is sent again", async () => {
  const rig = await CopyRig.make();
  try {
    const history = new History(rig);
    const { p, copyId, full } = await heldWhileAnotherCopyLands(rig);
    rig.write(copyId, { ...full, notes: EDITED_NOTES }, Date.now());
    history.omitServed = true;
    history.empty = true;
    rig.lift();
    await rig.sync();
    assert.deepEqual(history.asked, [copyId], `the copy's history is read once: ${rig.trail.join(" ")}`);
    assertCopyAsPut(rig, p, copyId, "landed");
    assert.deepEqual(rig.others().map((r) => r.itemId), [copyId], `nothing kept: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    await assertQuiet(rig, "no displaced value to read");
    const sent = rig.sent.length;
    await rig.sync(2);
    assert.deepEqual(rig.copyPuts(sent), [], "tries no more");
    assert.deepEqual(history.asked, [copyId], "and reads no more");
  } finally {
    rig.dispose();
  }
});

test("the copy's put over the person's edit lands with its answer lost; the journal's answer to the re-send leaves the displaced value out: it is read from the copy's history and the edit is kept once", async () => {
  const rig = await CopyRig.make();
  try {
    const history = new History(rig);
    const { p, copyId, full } = await heldWhileAnotherCopyLands(rig);
    rig.write(copyId, { ...full, notes: EDITED_NOTES }, Date.now());
    rig.lift();
    rig.journal = true;
    history.omitServed = true;
    rig.loseNextCopyPutAnswer();
    await rig.sync();
    assert.ok(rig.trail.includes("answer-lost"), `the put landed and its answer was lost: ${rig.trail.join(" ")}`);
    await rig.sync();
    assert.ok(rig.trail.some((t) => t.startsWith(`replayed:${copyId}:conflict`)), `the re-send is answered from the journal: ${rig.trail.join(" ")}`);
    assert.ok(history.asked.includes(copyId), `the copy's history is read: ${rig.trail.join(" ")}`);
    const keepId = keptIdOf(rig, copyId);
    assertCopyAsPut(rig, p, copyId, "the copy as put stands under its id");
    assertKept(rig, keepId, full.name, EDITED_NOTES, fileIdsOf(full), "the edit, read from the history");
    assert.deepEqual(rig.others().map((r) => r.itemId).sort(), [copyId, keepId].sort(), `the copy and the kept edit, nothing else: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    await assertQuiet(rig, "both landed whole");
  } finally {
    rig.dispose();
  }
});

test("the push side makes its copy even when an item under the copy id is already in the store: its put's conflict answer is compared, and an equal value is landed with nothing kept and nothing said", async () => {
  const rig = await CopyRig.make();
  try {
    // Another device's whole copy of the version the clash below displaces, already in this device's store: written
    // under the copy id the clash's save will be answered with (the save's put takes the revision after the clash's own
    // write), with files of that device's own, the same names and bytes.
    const start = rig.acct.rev;
    const copyId = conflictCopyId(rig.x, start + 3);
    const refs = [rig.file(copyId, PASSPORT_NAME, PASSPORT), rig.file(copyId, RECEIPT_NAME, RECEIPT)];
    rig.write(copyId, { type: "login", name: markedName(ELSEWHERE_AT), notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: refs }, Date.now());
    await rig.sync();
    const sent = rig.sent.length;
    const p = await rig.playClash();
    assert.equal(rig.rowOf(rig.x)!.rev, start + 3, "the save took the revision the copy id was made from");
    assert.ok(rig.copyPuts(sent).some((m) => m.itemId === copyId), `the push side made its copy and put it: ${rig.trail.join(" ")}`);
    for (const ref of refs) assert.ok(rig.trail.includes(`download:${ref.id}`), `${ref.name}: the served file is read to compare its content: ${rig.trail.join(" ")}`);
    assertCopyAsPut(rig, p, copyId, "landed");
    assert.deepEqual(rig.others().map((r) => r.itemId), [copyId], `nothing kept: ${JSON.stringify(rig.namesOf(rig.others()))}`);
    await assertQuiet(rig, "an equal value");
  } finally {
    rig.dispose();
  }
});
