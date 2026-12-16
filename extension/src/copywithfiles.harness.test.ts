// node --test. A save in the extension that clashes with a change made elsewhere, over a login that has files, through
// the real background.ts (testing/bgharness.ts), against a server that keeps the real server's rules for files and
// conflicts (testing/copyfilesrig.ts). Every test plays the same clash (CopyRig.playClash): another device of this
// account changes the login "shop" first (new text, and a file "receipt.png" added beside its "passport-scan.pdf"),
// then a password captured here is saved from the older revision, so the server applies it and hands the other version
// back. The extension keeps no file bytes of its own: the copy's files can only come from the server.
//
// The rules: the other version's copy lands as a new item with the other version's text and every file re-uploaded
// under a fresh id bound to the copy, byte for byte; a source file the server answers 403 `no_grant` (it no longer
// holds the file for this caller) is left out, the copy's document names nothing of it, and the person is told once;
// any other answer (a fault, no answer) waits, and so does a refusal of the copy's own put: while a copy waits the mark
// stays, nothing stands in its place, the other version stays in this browser and readable, and the person is told;
// it is never dropped. A put of a copy never names a file of the version it copies: the worker refuses one itself.
//
// Names the change adds are taken only through testing/copyfilesseam.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { readFileSync } from "node:fs";
import { fromB64 } from "./crypto.ts";
import { openFile, openStream } from "./testing/copyfilebodies.ts";
import { CopyRig, type Doc, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, PASSPORT, PASSPORT_NAME, plainSignedInWorld, type Played, RECEIPT, RECEIPT_NAME, SAVED_HERE_PW, SITE } from "./testing/copyfilesrig.ts";
import * as Seam from "./testing/copyfilesseam.ts";

const both = () =>
  new Map([
    [PASSPORT_NAME, PASSPORT],
    [RECEIPT_NAME, RECEIPT],
  ]);

/** While the copy has not landed: nothing of it was put, the mark stays, nothing is in its place, the other version is kept and readable, the person is told. */
async function heldAndTold(rig: CopyRig, p: Played, why: string): Promise<void> {
  assert.deepEqual(rig.copyPutsNamingSourceFiles(p).map((m) => m.itemId), [], `no put of a copy names a file of the version it copies (${why}): ${rig.trail.join(" ")}`);
  assert.equal(rig.marked(), true, `the mark stays while the copy has not landed (${why}): ${rig.trail.join(" ")}`);
  assert.deepEqual(rig.namesOf(rig.others()), [], `nothing landed in the copy's place (${why})`);
  assert.ok((await Seam.versionsKept(rig.w)).some((d) => rig.carriesLosingText(d)), `the other version is kept in this browser, readable (${why})`);
  assert.equal(await Seam.toldCopyWaits(rig.w), true, `the person is told the copy waits (${why})`);
  rig.assertWinnerKept(p, why);
}

/** Once the copy landed: nothing of it waits, and nothing says it does. */
async function nothingWaits(rig: CopyRig, why: string): Promise<void> {
  assert.ok(!(await Seam.versionsKept(rig.w)).some((d) => rig.carriesLosingText(d)), `nothing waits once the copy landed (${why})`);
  assert.equal(await Seam.toldCopyWaits(rig.w), false, `no copy is said to wait once it landed (${why})`);
}

/**
 * PROVES: the other version's copy lands as one new item with the other version's text and BOTH files, each read from
 * the server, re-uploaded under a fresh id bound to the copy before the copy's one put, and opening under the copy's own
 * file key to the original bytes; the login keeps the version saved here and its own file; no file is deleted, no put is
 * refused, and if the mark comes off it comes off only after the copy was applied.
 *
 * RED TODAY: no copy lands. materializeConflictCopy puts the other version's document whole, so the copy's put names
 * the ORIGINAL file ids (attachmentIds mirror the document), both bound to the login; the server answers `rejected`
 * `attachment_mismatch`, and the worker, which acts only on a landed answer, drops the copy and says nothing. "exactly
 * one copy landed" fails with none.
 *
 * GREEN WITH: the worker's copy downloads each source file, uploads its body under a fresh id bound to the copy id,
 * puts the copy naming only those ids, and only then counts it as made.
 */
test("a clash over a login with files: the other version's copy lands with every file re-uploaded under fresh ids bound to it, byte for byte", async () => {
  const rig = await CopyRig.make();
  try {
    const p = await rig.playClash();
    await rig.sync();
    rig.assertCopyLanded(p, both(), "every file served");
    rig.assertWinnerKept(p, "every file served");
    assert.deepEqual(rig.trail.filter((t) => t.endsWith(":rejected")), [], `no put is sent that the server must refuse: ${rig.trail.join(" ")}`);
    await nothingWaits(rig, "every file served");
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: a source file the server answers 403 `no_grant` is left out, and only it: the copy lands with the other
 * version's text and the passport under a fresh id bound to the copy, byte for byte; the copy's row and document name
 * nothing of the receipt; the person is told once the approved line naming the item and the left-out file
 * (Seam.filesLeftOutLine, found among Seam.linesSaid), and a later sync does not say it again; afterwards nothing waits.
 *
 * RED TODAY: no copy lands. The worker never reads a file: its copy names both original ids, is refused
 * `attachment_mismatch` and dropped with no word. "exactly one copy landed" fails with none.
 *
 * GREEN WITH: the copy leaves out a source file whose download is answered 403 `no_grant`, takes its reference out of
 * the copy's document, lands with the rest, and gives the popup a notice that Seam.linesSaid words as
 * Seam.filesLeftOutLine.
 */
test("a source file the server no longer holds for this caller (403 no_grant) is left out: the copy lands with its text and the other file, and the person is told once", async () => {
  const rig = await CopyRig.make();
  const why = "receipt answered 403 no_grant";
  try {
    const p = await rig.playClash((pl) => void rig.withheld.add(pl.receipt.id));
    await rig.sync();
    const { row, doc } = rig.assertCopyLanded(p, new Map([[PASSPORT_NAME, PASSPORT]]), why);
    assert.ok(!row.attachmentIds.includes(p.receipt.id), `the copy's row does not name the left-out file (${why})`);
    assert.ok(!(doc.attachments ?? []).some((a) => a.id === p.receipt.id || a.name === RECEIPT_NAME), `the copy's document has no reference to the left-out file (${why})`);
    rig.assertWinnerKept(p, why);

    const line = Seam.filesLeftOutLine(ITEM_NAME, [RECEIPT_NAME]);
    assert.ok(line !== null, "the approved line for one left-out file, its name known");
    assert.ok(line.includes(ITEM_NAME) && line.includes(RECEIPT_NAME) && !line.includes(PASSPORT_NAME), `the line names the item and the left-out file only: ${line}`);
    const said = await Seam.linesSaid(rig.w);
    assert.equal(said.filter((l) => l === line).length, 1, `the person is told once which file was left out: ${JSON.stringify(said)}`);
    await rig.sync(2);
    const later = await Seam.linesSaid(rig.w);
    assert.ok(later.filter((l) => l === line).length <= 1, `a later sync does not say it again: ${JSON.stringify(later)}`);
    assert.equal(rig.others().length, 1, "and makes no second copy");
    await nothingWaits(rig, why);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: a source file answered with a fault (500), or with no answer at all, is never left out: no put of the copy is
 * sent, the mark stays, nothing stands in the copy's place, the other version stays in this browser and readable, and
 * the person is told the copy waits; three more syncs and that holds; once the server is healthy (lift) the copy lands
 * with BOTH files under fresh ids, and nothing waits after.
 *
 * RED TODAY: the copy's put is sent anyway, naming the original ids (the worker never reads a file), and refused
 * `attachment_mismatch`. "no put of the copy is sent while a source file cannot be read" fails on the first check.
 *
 * GREEN WITH: a copy that waits on any download answer but 403 `no_grant`, keeps the other version (Seam.versionsKept),
 * says so (Seam.toldCopyWaits), and is tried again at each sync.
 */
test("a source file answered with a fault or no answer waits: nothing lands, the other version is kept and said, over later syncs; after the lift the copy lands with both files", async () => {
  for (const fault of ["500", "no answer"]) {
    const rig = await CopyRig.make();
    const why = `receipt download: ${fault}`;
    try {
      const p = await rig.playClash((pl) => (fault === "500" ? void rig.faulty.set(pl.receipt.id, 500) : void rig.unreachable.add(pl.receipt.id)));
      await rig.sync();
      assert.deepEqual(rig.copyPuts().map((m) => m.itemId), [], `no put of the copy is sent while a source file cannot be read (${why}): ${rig.trail.join(" ")}`);
      await heldAndTold(rig, p, why);
      await rig.sync(3);
      assert.deepEqual(rig.copyPuts().map((m) => m.itemId), [], `still no put of the copy (${why}, later): ${rig.trail.join(" ")}`);
      await heldAndTold(rig, p, `${why}, later`);

      rig.lift();
      await rig.sync(2);
      rig.assertCopyLanded(p, both(), `${why}, after the lift`);
      rig.assertWinnerKept(p, `${why}, after the lift`);
      await nothingWaits(rig, `${why}, after the lift`);
    } finally {
      rig.dispose();
    }
  }
});

/**
 * PROVES: a waiting copy outlives the worker: the browser stops the worker and starts it again (a new worker life over
 * the same storage, the server still failing), and the mark still stays, the other version is still kept and readable,
 * the person is still told; once the server is healthy the copy lands with both files.
 *
 * RED TODAY: as the test above, before any new worker life: the copy's put is sent naming the original ids and refused.
 * "no put of the copy is sent while a source file cannot be read" fails.
 *
 * GREEN WITH: the waiting copy (the other version, held as ciphertext) kept in the browser's storage and picked up by
 * the next worker life.
 */
test("a waiting copy outlives a new worker life while the server still fails, and lands once it recovers", async () => {
  const rig = await CopyRig.make();
  const why = "receipt download: 500";
  try {
    const p = await rig.playClash((pl) => void rig.faulty.set(pl.receipt.id, 500));
    await rig.sync();
    assert.deepEqual(rig.copyPuts().map((m) => m.itemId), [], `no put of the copy is sent while a source file cannot be read (${why}): ${rig.trail.join(" ")}`);
    await heldAndTold(rig, p, why);

    await rig.restartWorker();
    assert.equal((await rig.w.popup({ type: "status" })).unlocked, true, "rig: the session is restored in the new worker life");
    await rig.sync(2);
    await heldAndTold(rig, p, `${why}, after a new worker life`);

    rig.lift();
    await rig.sync(2);
    rig.assertCopyLanded(p, both(), `${why}, after a new worker life and the lift`);
    rig.assertWinnerKept(p, why);
    await nothingWaits(rig, `${why}, after the lift`);
  } finally {
    rig.dispose();
  }
});

/** The server refuses the copy's own put (a put of a new item in the vault, not the login) as [refusal] says. */
function arm(rig: CopyRig, refusal: string): void {
  const isCopy = (m: { op: string; itemId: string; vaultId: string; baseItemRev: number }) => m.op === "put" && m.itemId !== rig.x && m.vaultId === rig.vaultId && m.baseItemRev === 0;
  if (refusal === "row quota_exceeded") rig.refuseRow = (m) => (isCopy(m) ? "quota_exceeded" : null);
  else if (refusal === "row item_attachment_quota") rig.refuseRow = (m) => (isCopy(m) ? "item_attachment_quota" : null);
  else rig.refusePush = (ms) => (ms.some(isCopy) ? [403, "no_grant"] : null);
}

/**
 * PROVES: a refusal of the copy's own put that can pass (its row `rejected` for the owner's room, or the whole push
 * answered 403) waits: no put of the copy names a source file, the mark stays, nothing stands in the copy's place, the
 * other version and its text stay in this browser, the person is told; syncs go on and that holds; once the refusal is
 * lifted the copy lands with both files. The version is never dropped.
 *
 * RED TODAY (the first refusal run, row `quota_exceeded`): the copy's put names the original file ids, the copy is
 * refused and dropped with no word. "no put of a copy names a file of the version it copies" fails.
 *
 * GREEN WITH: a refused copy put leaves the copy waiting with the other version kept and said, tried again at each
 * sync, its put naming only its own fresh files.
 */
test("a refused put of the copy itself waits: held and said over later syncs, and lands with both files after the lift; the version is never dropped", async () => {
  for (const refusal of ["row quota_exceeded", "push 403"]) {
    const rig = await CopyRig.make();
    const why = `copy put refused: ${refusal}`;
    try {
      const p = await rig.playClash(() => arm(rig, refusal));
      await rig.sync();
      await heldAndTold(rig, p, why);
      await rig.sync(3);
      await heldAndTold(rig, p, `${why}, later`);

      rig.lift();
      await rig.sync(2);
      rig.assertCopyLanded(p, both(), `${why}, after the lift`);
      rig.assertWinnerKept(p, `${why}, after the lift`);
      await nothingWaits(rig, `${why}, after the lift`);
    } finally {
      rig.dispose();
    }
  }
});

/** Once the copy is given up: nothing of it is kept to send again, and nothing says it waits. */
async function givenUp(rig: CopyRig, why: string): Promise<void> {
  assert.ok(!(await Seam.versionsKept(rig.w)).some((d) => rig.carriesLosingText(d)), `nothing of the copy waits once it is given up (${why})`);
  assert.equal(await Seam.toldCopyWaits(rig.w), false, `no copy is said to wait once it is given up (${why})`);
}

/**
 * PROVES: a refusal of the copy's own put that never passes by itself (its row `rejected` for the item's file room,
 * `item_attachment_quota`: the server counts only the files a put names against its per-item ceiling, so a copy of a
 * version that already landed with the same files meets it only when that ceiling was lowered) is given up once: no put
 * of the copy names a source file, nothing stands in the copy's place, the version saved here is kept, nothing of the
 * copy waits in this browser and nothing says it waits, and the person is told once, in the approved line that says the
 * copy could not be saved and that the change is still in the item's history (Seam.givenUpLine, found among
 * Seam.linesSaid). Later syncs send no put of the copy again, and after the refusal is lifted no copy lands: it was given
 * up, not left waiting.
 *
 * RED TODAY: the copy's put names the original file ids and is refused: "no put of a copy names a file of the version
 * it copies" fails. Built to wait, as for a refusal that can pass: "nothing of the copy waits once it is given up" fails.
 *
 * GREEN WITH: a copy put refused for good given up at once (the kept version and its record removed), the given-up line
 * said once, the copy never sent again.
 */
test("a put of the copy refused for good (the item's file room) is given up once: said once, nothing waits, and nothing lands after the lift", async () => {
  const rig = await CopyRig.make();
  const why = "copy put refused for good: row item_attachment_quota";
  try {
    const p = await rig.playClash(() => arm(rig, "row item_attachment_quota"));
    await rig.sync();
    assert.deepEqual(rig.copyPutsNamingSourceFiles(p).map((m) => m.itemId), [], `no put of a copy names a file of the version it copies (${why}): ${rig.trail.join(" ")}`);
    assert.ok(rig.copyPuts().length >= 1, `rig: the copy's put was sent and refused (${why}): ${rig.trail.join(" ")}`);
    assert.deepEqual(rig.namesOf(rig.others()), [], `nothing landed in the copy's place (${why})`);
    rig.assertWinnerKept(p, why);
    await givenUp(rig, why);

    const putsAtGiveUp = rig.copyPuts().length;
    await rig.sync(3);
    assert.equal(rig.copyPuts().length, putsAtGiveUp, `a copy given up is never sent again (${why}): ${rig.trail.join(" ")}`);
    await givenUp(rig, `${why}, later`);
    const line = Seam.givenUpLine(ITEM_NAME);
    assert.ok(line !== null, `the given-up line exists in the approved wording (${why})`);
    const said = await Seam.linesSaid(rig.w);
    assert.equal(said.filter((l) => l === line).length, 1, `the person is told once that the copy could not be saved (${why}): ${JSON.stringify(said)}`);

    rig.lift();
    await rig.sync(2);
    assert.equal(rig.copyPuts().length, putsAtGiveUp, `no put of the copy after the lift: it was given up, not left waiting (${why})`);
    assert.deepEqual(rig.namesOf(rig.others()), [], `no copy lands after the lift (${why})`);
    rig.assertWinnerKept(p, `${why}, after the lift`);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: through the worker's copy put path (Seam.sendConflictCopy) a copy whose document names a file of the version
 * it copies is refused by the worker itself (Seam.isCopyGuardRefusal) before anything of it reaches the server: no
 * upload for it, no put of it. The same path with a copy naming no file of that version lands, so it is the guard and
 * not a path that refuses everything. "Before sealing" cannot be seen from a test; "nothing reached the server" is
 * what is pinned.
 *
 * RED TODAY: the only copy put the worker has (the conflict road) has no such guard: the copy naming the passport's
 * original id is sealed and sent, and the server answers `attachment_mismatch`. "nothing of the copy reached the
 * server" fails with that put.
 *
 * GREEN WITH: a guard in the worker's copy put path that refuses a copy naming any id of copyOf, and Seam.sendConflictCopy
 * calling that path directly.
 */
test("a put of a copy naming a file of the version it copies is refused by the worker before anything is sent", async () => {
  const rig = await CopyRig.make();
  try {
    const source = [rig.passport!.id];
    const naming: Doc = { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [rig.passport!] };
    const trailAt = rig.trail.length;
    const sentAt = rig.sent.length;
    let caught: unknown = undefined;
    try {
      await Seam.sendConflictCopy(rig, naming, source);
    } catch (e) {
      caught = e;
    }
    assert.deepEqual(rig.copyTraffic(trailAt, sentAt), [], `nothing of the copy reached the server: ${rig.trail.slice(trailAt).join(" ")}`);
    assert.equal(Seam.isCopyGuardRefusal(caught), true, `the worker refused it itself: ${String(caught)}`);
  } finally {
    rig.dispose();
  }

  const rig2 = await CopyRig.make();
  try {
    const plain: Doc = { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [] };
    await Seam.sendConflictCopy(rig2, plain, [rig2.passport!.id]);
    const landed = rig2.others();
    assert.equal(landed.length, 1, `a copy naming no file of the version it copies lands: ${rig2.trail.join(" ")}`);
    assert.ok(rig2.carriesLosingText(rig2.openRow(landed[0]!)), "with the text it was given");
  } finally {
    rig2.dispose();
  }
});

// ---- rig controls: green today; a red one means the rig is wrong ----

/** PROVES: the file routes answer as configured (held opens; withheld and unknown are 403 no_grant; fault 500; no answer; taken id; no token). */
test("rig: the file routes answer as configured, at the rig's origin, with the account's token", async () => {
  const rig = await CopyRig.make();
  try {
    const origin = rig.made.server.origin as string;
    const auth = { authorization: `Bearer at-${rig.acct.userId}` };
    const get = (id: string, headers: Record<string, string> = auth) => fetch(`${origin}/api/v1/attachments/${id}`, { headers });
    const p = rig.passport!;
    const held = await get(p.id);
    assert.equal(held.status, 200);
    const body = new Uint8Array(await held.arrayBuffer());
    const opened = openFile(body, fromB64(p.fileKey));
    assert.ok(opened !== null && opened.length === PASSPORT.length && opened.every((v, i) => v === PASSPORT[i]), "a held file opens under its key to its bytes");
    assert.equal((await get(p.id, {})).status, 401, "no token: 401");
    rig.withheld.add(p.id);
    const w = await get(p.id);
    assert.equal(w.status, 403);
    assert.equal((await w.json()).error, "no_grant", "withheld: 403 no_grant");
    rig.lift();
    const unknown = await get(crypto.randomUUID());
    assert.equal(unknown.status, 403);
    assert.equal((await unknown.json()).error, "no_grant", "a file it does not hold: 403 no_grant, never 404");
    rig.faulty.set(p.id, 500);
    assert.equal((await get(p.id)).status, 500, "fault: as set");
    rig.lift();
    rig.unreachable.add(p.id);
    await assert.rejects(get(p.id), TypeError, "no answer: the fetch fails");
    rig.lift();
    const other = crypto.randomUUID();
    const taken = await fetch(`${origin}/api/v1/attachments/${p.id}?vaultId=${rig.vaultId}&itemId=${other}`, { method: "POST", headers: auth, body: new Uint8Array([1, 2, 3]) });
    assert.equal(taken.status, 400, "an id another item holds is refused");
    const fresh = crypto.randomUUID();
    const up = await fetch(`${origin}/api/v1/attachments/${fresh}?vaultId=${rig.vaultId}&itemId=${other}`, { method: "POST", headers: auth, body: new Uint8Array([4, 5, 6]) });
    assert.equal(up.status, 200);
    assert.equal(rig.files.get(fresh)?.itemId, other, "an upload is bound to the item it was sent for");
  } finally {
    rig.dispose();
  }
});

/** PROVES: the rig refuses a put naming a file bound to another item, or one it does not hold, where the harness's own server applies every put. */
test("rig: a put naming another item's file is rejected attachment_mismatch, an unknown one unknown_attachment; the plain harness server takes both", async () => {
  const rig = await CopyRig.make();
  const mutation = (ids: string[]) => ({ mutationId: crypto.randomUUID(), op: "put", itemId: crypto.randomUUID(), vaultId: rig.vaultId, baseItemRev: 0, item: { formatVersion: 1, attachmentIds: ids, blob: "AQE" } });
  try {
    const origin = rig.made.server.origin as string;
    const auth = { authorization: `Bearer at-${rig.acct.userId}`, "content-type": "application/json" };
    const r = await fetch(`${origin}/api/v1/sync/push`, { method: "POST", headers: auth, body: JSON.stringify({ mutations: [mutation([rig.passport!.id]), mutation([crypto.randomUUID()])] }) });
    const results = (await r.json()).results as { status: string; reason?: string }[];
    assert.deepEqual(results.map((x) => `${x.status}:${x.reason}`), ["rejected:attachment_mismatch", "rejected:unknown_attachment"]);
  } finally {
    rig.dispose();
  }
  const plain: any = await plainSignedInWorld();
  const origin = plain.server.origin as string;
  const r = await fetch(`${origin}/api/v1/sync/push`, { method: "POST", headers: { authorization: `Bearer at-${plain.acct.userId}` }, body: JSON.stringify({ mutations: [mutation([crypto.randomUUID()])] }) });
  assert.equal((await r.json()).results[0].status, "applied", "the plain harness server applies a put naming a file it never held");
});

/** PROVES: the rig's file codec is the format of spec 02 section 6: it opens every stream of the spec's vectors and refuses every tampered one. */
test("rig: the file codec opens the spec's secretstream vectors and refuses the tampered ones", () => {
  const v = JSON.parse(readFileSync(new URL("../../spec/test-vectors/secretstream.json", import.meta.url), "utf-8"));
  const key = fromB64(v.keyB64);
  for (const s of v.streams) {
    const out = openStream(key, fromB64(s.headerB64), (s.chunksCipherB64 as string[]).map(fromB64));
    assert.ok(out !== null, "a vector stream opens");
    assert.deepEqual(
      out.map((m) => Buffer.from(m).toString("base64")),
      (s.chunksPlainB64 as string[]).map((c) => Buffer.from(fromB64(c)).toString("base64")),
    );
  }
  for (const r of v.reject) assert.equal(openStream(key, fromB64(r.headerB64), (r.chunksCipherB64 as string[]).map(fromB64)), null, r.reason);
});

/** PROVES: the clash plays through the real worker with the rig's server: the login is marked and keeps the save, and a copy of a version with no files lands. */
test("rig: a clash whose other version has no files lands its copy through the real worker, and the login is marked", async () => {
  const rig = await CopyRig.make();
  try {
    const p = await rig.playClash(() => {}, () => ({ type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [] }));
    const row = rig.rows.find((r) => r.itemId === p.itemId)!;
    assert.equal(rig.openRow(row).login?.password, SAVED_HERE_PW, "the login holds the password saved here");
    assert.equal(rig.marked(), true, "the server marked it");
    assert.equal(rig.others().length, 1, `one copy: ${rig.trail.join(" ")}`);
    assert.ok(rig.carriesLosingText(rig.openRow(rig.others()[0]!)), "with the other version's text");
    assert.ok(rig.namesOf(rig.others())[0]!.startsWith(`${ITEM_NAME} (conflict 2026-11-30`), "named for the day of the other version");
  } finally {
    rig.dispose();
  }
});

/** PROVES: a new worker life over the same storage holds the session and its login (what the worker-life test stands on). */
test("rig: a new worker life over the same storage holds the session and the login", async () => {
  const rig = await CopyRig.make();
  try {
    await rig.restartWorker();
    assert.equal((await rig.w.popup({ type: "status" })).unlocked, true);
    const items = ((await rig.w.popup({ type: "allItems" })).items as { name: string }[]).map((i) => i.name);
    assert.deepEqual(items, [ITEM_NAME]);
    assert.equal(typeof (await rig.bg()).purgeOriginNamespace, "function", "the rig reaches the module of the life it drives");
  } finally {
    rig.dispose();
  }
});
