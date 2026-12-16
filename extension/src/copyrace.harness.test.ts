// node --test. Another device of the account writes under the conflict copy's id while the extension's own copy of the
// other version is still on its way: the race over the copy id, through the real background.ts (testing/bgharness.ts)
// against the copy rig's server (testing/copyfilesrig.ts). Every test plays the clash of copywithfiles.harness.test.ts:
// another device changes the login "shop" first (new text, and "receipt.png" beside its "passport-scan.pdf"), then a
// password captured here is saved from the older revision, so the server keeps the save, marks the login, and hands the
// other version back to this browser only. The extension holds that version as a copy to send: each file read from the
// server, sealed again and uploaded under the copy's own ids, then the copy put under its one id.
//
// Any other device of the account that pulls the marked login while that copy is on its way may write a copy of its own
// under the very same id: a copy of the live value, text only (a device that never had the other version), or a whole
// copy of the other version built from the item's history, its files under ids of that device's own. Once a copy
// stands, the person may also edit it on another device.
//
// The rules: the extension never ends its copy on finding the copy id taken. It ends the copy only on its own put's
// answer, and it sends that put, and sends it again, under the copy's one mutation id. The server answers a mutation id
// it already applied from its journal and applies it no more (the real server keeps its journal 180 days; every race
// here runs with the rig's journal on); a put it never applied, it applies over whatever stands under the copy id and
// answers `conflict`, which counts as landed. So a put that never landed is put over another device's copy, a put that
// landed is never applied twice, and whatever another device wrote over a landed put (its own copy, or the person's
// edit) stands. After the put's answer, the worker's own list holds the copy id once, as the server holds it. The end of
// every race whose put never landed: exactly one copy under the copy id, holding the other version's fields and each of
// its files, byte for byte. Nothing the extension says of the copy is false: once the copy holds the other version with
// every file, nothing says it waits, and no line says a file was left out or the copy was given up; a file the landed
// put left out is said exactly once.
//
// Names the change adds are taken only through testing/copyfilesseam.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { CopyRig, type Hold, ITEM_NAME, PASSPORT, PASSPORT_NAME, type Played, RECEIPT, RECEIPT_NAME, type Row } from "./testing/copyfilesrig.ts";
import * as Seam from "./testing/copyfilesseam.ts";

const both = () =>
  new Map([
    [PASSPORT_NAME, PASSPORT],
    [RECEIPT_NAME, RECEIPT],
  ]);

/** The copy rig with the server's journal on, as the real server keeps one: every race here runs on it. */
async function raceRig(): Promise<CopyRig> {
  const rig = await CopyRig.make();
  rig.journal = true;
  return rig;
}

/** The copy id of the clash just played: the server applied the save at the revision the login holds now. */
function copyIdOfClash(rig: CopyRig): string {
  return Seam.copyIdOf(rig.x, rig.rowOf(rig.x)!.rev);
}

/** The save itself lands (its answer is ok), and the worker settles. */
async function saveLands(saved: Promise<any>): Promise<void> {
  const answer = await saved;
  assert.equal(answer?.ok, true, `rig: the save itself lands: ${JSON.stringify(answer)}`);
  await settle(80);
}

/** Before the other device writes: no put of the copy went out, and nothing stands in the copy's place. */
function beforeItsPut(rig: CopyRig, why: string): void {
  assert.deepEqual(rig.copyPuts().map((m) => m.itemId), [], `rig: no put of the copy went out before the other device writes (${why}): ${rig.trail.join(" ")}`);
  assert.deepEqual(rig.others().map((r) => r.itemId), [], `rig: nothing stands in the copy's place yet (${why})`);
}

/** The new worker life holds the session, restored by the browser. */
async function sessionHeld(rig: CopyRig): Promise<void> {
  assert.equal((await rig.w.popup({ type: "status" })).unlocked, true, "rig: the session is restored in the new worker life");
}

/** The ids of the items the worker lists in the popup. */
async function listedIds(rig: CopyRig): Promise<string[]> {
  return ((await rig.w.popup({ type: "allItems" })).items as { itemId: string }[]).map((i) => i.itemId);
}

/**
 * The worker's own list, checked [after] the run that ends the copy and before any later pull: it holds the copy id
 * once, and that entry is the copy as the server holds it (its name, as the list shows it).
 */
async function listedOnce(rig: CopyRig, copyId: string, after: string, why: string): Promise<void> {
  const entries = ((await rig.w.popup({ type: "allItems" })).items as { itemId: string; name: string }[]).filter((i) => i.itemId === copyId);
  assert.equal(entries.length, 1, `${after}, the worker's own list holds the copy id once (${why}): ${entries.length} entries under it`);
  const row = rig.rowOf(copyId);
  assert.equal(entries[0]!.name, row === undefined ? null : rig.openRow(row).name, `and that entry is the copy as the server holds it (${why})`);
}

/**
 * Syncs one at a time, at most [max], until a put of the copy [copyId] goes out after [sentAt] in `sent`: what follows
 * then sees the worker's list as that put left it, before any later pull.
 */
async function syncUntilPut(rig: CopyRig, copyId: string, sentAt: number, max = 2): Promise<void> {
  for (let i = 0; i < max; i++) {
    await rig.sync();
    if (rig.copyPuts(sentAt).some((m) => m.itemId === copyId)) return;
  }
}

/** A put of a copy: a new item of the vault other than the login. */
function isCopyPut(rig: CopyRig, m: { op: string; itemId: string; baseItemRev: number }): boolean {
  return m.op === "put" && m.itemId !== rig.x && m.baseItemRev === 0;
}

/** The second file a copy uploads (the receipt) is answered 503 until the lift; the first goes up. */
function refuseSecondUpload(rig: CopyRig): void {
  let n = 0;
  let refused: string | null = null;
  rig.refuseUpload = (id, itemId) => {
    if (itemId === rig.x) return null;
    if (refused === null && ++n === 2) refused = id;
    return id === refused ? [503, "unavailable"] : null;
  };
}

/** The copy's first run went as far as the second file: one file up, the second refused, no put. */
function stoppedAtTheSecondUpload(rig: CopyRig, why: string): void {
  const ups = rig.trail.filter((t) => t.startsWith("upload:") && !t.endsWith(`:${rig.x}`));
  const refused = rig.trail.filter((t) => t.startsWith("refused-upload:"));
  assert.ok(ups.length === 1 && refused.length === 1, `rig: the first run put one file up and was refused the second (${why}): ${rig.trail.join(" ")}`);
}

/**
 * Once the copy holds the other version with every file: nothing of it is kept to send or said to wait, and no line
 * says a file of it was left out or that it was given up.
 */
async function saysNothingFalse(rig: CopyRig, why: string): Promise<void> {
  assert.equal(await Seam.toldCopyWaits(rig.w), false, `nothing says the copy waits once it holds the other version (${why})`);
  assert.ok(!(await Seam.versionsKept(rig.w)).some((d) => rig.carriesLosingText(d)), `nothing of the copy is kept to send once it holds the other version (${why})`);
  const untrue = [Seam.givenUpLine(ITEM_NAME), Seam.filesLeftOutLine(ITEM_NAME, [RECEIPT_NAME]), Seam.filesLeftOutLine(ITEM_NAME, [PASSPORT_NAME]), Seam.filesLeftOutLine(ITEM_NAME, [PASSPORT_NAME, RECEIPT_NAME])].filter((l) => l !== null) as string[];
  const said = await Seam.linesSaid(rig.w);
  assert.deepEqual(said.filter((l) => untrue.includes(l)), [], `no line says a file was left out or the copy was given up (${why}): ${JSON.stringify(said)}`);
}

/** The puts of the copy the server applied, as the trail writes them; one answered from the journal is `replayed:`. */
function appliedPuts(rig: CopyRig, copyId: string): string[] {
  return rig.trail.filter((t) => t === `put:${copyId}:applied` || t === `put:${copyId}:conflict`);
}

/** Nothing applied twice: one put of the copy, the one that landed, is all the server applied. */
function appliedOnce(rig: CopyRig, copyId: string, why: string): void {
  assert.equal(appliedPuts(rig, copyId).length, 1, `nothing applied twice: the server applied one put of the copy (${why}): ${rig.trail.join(" ")}`);
}

/** Every put of the copy [copyId] that reached the server went under one mutation id, the one it was first sent under. */
function oneMutationId(rig: CopyRig, copyId: string, why: string): void {
  const ids = new Set(rig.copyPuts().filter((m) => m.itemId === copyId).map((m) => m.mutationId));
  assert.ok(ids.size <= 1, `every put of the copy goes under its one mutation id (${why}): ${ids.size} ids; trail ${rig.trail.join(" ")}`);
}

/** The copy is still the first put's version as the server applied it: the same revision, the same sealed body. */
function keepsTheFirstPut(rig: CopyRig, copyId: string, first: Row, why: string): void {
  const row = rig.rowOf(copyId);
  assert.ok(row !== undefined && row.rev === first.rev && row.blob === first.blob, `the copy holds the first put's version, as the server applied it (${why}): ${row === undefined ? "no copy" : `revision ${row.rev}, the first put's ${first.rev}`}`);
}

/**
 * The end of a race the worker's put has to win (the other device's copy holds the live value), checked right after
 * that put, before any later pull: first, the copy under the copy id holds the other version's text, not the value saved
 * here; then the version was put once after the other device's copy; every put of the copy went under its one mutation
 * id; the worker's own list holds the copy id once, as the server holds it; the worker's copy is the one copy, with both
 * files byte for byte; the login keeps the save; later syncs send no put of it again; and nothing false is said.
 */
async function wonByThePutOver(rig: CopyRig, p: Played, copyId: string, sentAt: number, why: string): Promise<void> {
  const row = rig.rowOf(copyId);
  const doc = row === undefined ? null : rig.openRow(row);
  const putsAfter = rig.copyPuts(sentAt).filter((m) => m.itemId === copyId).length;
  const waits = await Seam.toldCopyWaits(rig.w);
  assert.ok(
    rig.carriesOtherFields(doc),
    `the copy under the copy id holds the other version's text, not the value saved here (${why}): it holds ${rig.whatItHolds(doc)}; puts of the copy sent after the other device's copy: ${putsAfter}; a copy said to wait: ${waits}; trail ${rig.trail.join(" ")}`,
  );
  assert.equal(putsAfter, 1, `the worker put the version it holds over the copy it found, once (${why}): ${rig.trail.join(" ")}`);
  oneMutationId(rig, copyId, why);
  await listedOnce(rig, copyId, "after its put", why);
  rig.assertOneCopyOfTheOtherVersion(p, copyId, both(), why);
  rig.assertWinnerKept(p, why);
  const putsNow = rig.copyPuts().length;
  await rig.sync(2);
  assert.equal(rig.copyPuts().length, putsNow, `once the put over has its answer, no put of it is sent again (${why}, later): ${rig.trail.join(" ")}`);
  rig.assertOneCopyOfTheOtherVersion(p, copyId, both(), `${why}, later`);
  await saysNothingFalse(rig, why);
}

/**
 * The end of a race where the other device's copy holds the other version with its files: no upload of the worker's is
 * refused once that copy stands; one copy under the copy id holds the other version's fields and both files, byte for
 * byte, whichever device's copy it is; the login keeps the save; right after the run, before any later pull, the
 * worker's own list holds the copy id once, as the server holds it; once a put of the copy has its answer, none is sent
 * again; nothing false is said.
 */
async function endsWithOneWholeCopy(rig: CopyRig, p: Played, copyId: string, trailAt: number, why: string): Promise<void> {
  assert.deepEqual(rig.trail.slice(trailAt).filter((t) => t.startsWith("refused-upload:")), [], `no upload of the worker's is refused once the other device's copy stands (${why}): ${rig.trail.join(" ")}`);
  rig.assertOneCopyOfTheOtherVersion(p, copyId, both(), why);
  rig.assertWinnerKept(p, why);
  await listedOnce(rig, copyId, "after the run", why);
  await rig.sync(2);
  assert.ok(rig.copyPuts().length <= 1, `once a put of the copy has its answer, none is sent again (${why}, later): ${rig.trail.join(" ")}`);
  assert.deepEqual(rig.trail.slice(trailAt).filter((t) => t.startsWith("refused-upload:")), [], `and none later (${why}): ${rig.trail.join(" ")}`);
  rig.assertOneCopyOfTheOtherVersion(p, copyId, both(), `${why}, later`);
  await saysNothingFalse(rig, why);
}

/**
 * What is said of the files of the put that landed: with [leftOut], the line for the receipt it left out, exactly once,
 * and no other line of the copy; with none left out, nothing false.
 */
async function saysLeftOutOnce(rig: CopyRig, leftOut: boolean, why: string): Promise<void> {
  if (!leftOut) return saysNothingFalse(rig, why);
  const line = Seam.filesLeftOutLine(ITEM_NAME, [RECEIPT_NAME]);
  assert.ok(line !== null, "the approved line for one left-out file, its name known");
  const said = await Seam.linesSaid(rig.w);
  assert.equal(said.filter((l) => l === line).length, 1, `the file the first put left out is said exactly once (${why}): ${JSON.stringify(said)}`);
  const other = [Seam.givenUpLine(ITEM_NAME), Seam.filesLeftOutLine(ITEM_NAME, [PASSPORT_NAME]), Seam.filesLeftOutLine(ITEM_NAME, [PASSPORT_NAME, RECEIPT_NAME])].filter((l) => l !== null) as string[];
  assert.deepEqual(said.filter((l) => other.includes(l)), [], `and no other line of the copy (${why}): ${JSON.stringify(said)}`);
}

/**
 * The end of a race with the worker's own put that landed while its answer was lost, checked right after the next run:
 * nothing applied twice (a put sent again under the same mutation id, answered from the journal, is allowed); every put
 * of the copy under its one mutation id; the copy keeps the first put's version ([first]), holding the other version's
 * fields and the files that put carried; the login keeps the save; nothing says the copy waits or keeps it; a file the
 * first put left out ([leftOut]) is said exactly once, and with none left out nothing false is said; the worker's own
 * list holds the copy id once. Later syncs send no put of the copy and change none of this.
 */
async function endsWithTheFirstPut(rig: CopyRig, p: Played, copyId: string, first: Row, leftOut: boolean, why: string): Promise<void> {
  appliedOnce(rig, copyId, why);
  oneMutationId(rig, copyId, why);
  keepsTheFirstPut(rig, copyId, first, why);
  rig.assertOneCopyOfTheOtherVersion(p, copyId, leftOut ? new Map([[PASSPORT_NAME, PASSPORT]]) : both(), why);
  rig.assertWinnerKept(p, why);
  assert.equal(await Seam.toldCopyWaits(rig.w), false, `nothing says the copy waits once its put landed (${why})`);
  assert.ok(!(await Seam.versionsKept(rig.w)).some((d) => rig.carriesLosingText(d)), `nothing of the copy is kept to send once its put landed (${why})`);
  await saysLeftOutOnce(rig, leftOut, why);
  await listedOnce(rig, copyId, "after the run", why);
  const putsNow = rig.copyPuts().length;
  await rig.sync(2);
  assert.equal(rig.copyPuts().length, putsNow, `later syncs send no put of the copy (${why}): ${rig.trail.join(" ")}`);
  appliedOnce(rig, copyId, `${why}, later`);
  keepsTheFirstPut(rig, copyId, first, `${why}, later`);
  await saysLeftOutOnce(rig, leftOut, `${why}, later`);
  assert.equal(rig.others().length, 1, `and makes no second copy (${why})`);
}

/**
 * The end of a race where the worker's own put landed (its answer lost) and another device then wrote over the copy,
 * checked right after the next run: the copy [stands] still stands (the same revision, the same sealed body); no put of
 * the copy is applied over it, so any put sent again was answered from the journal ([trailAt]: the trail as the other
 * device wrote); nothing applied twice; every put of the copy under its one mutation id; one copy; the login keeps the
 * save; nothing false is said; the worker's own list holds the copy id once, as the server holds it. Later syncs send no
 * put of the copy and change none of this.
 */
async function leavesItStanding(rig: CopyRig, p: Played, copyId: string, stands: Row, trailAt: number, why: string): Promise<void> {
  const check = async (when: string) => {
    const row = rig.rowOf(copyId);
    const doc = row === undefined ? null : rig.openRow(row);
    assert.ok(row !== undefined && row.rev === stands.rev && row.blob === stands.blob, `the copy written over the put still stands (${when}): the copy holds ${rig.whatItHolds(doc)}; trail ${rig.trail.join(" ")}`);
    const since = rig.trail.slice(trailAt).filter((t) => t.startsWith(`put:${copyId}:`) || t.startsWith(`replayed:${copyId}:`));
    assert.ok(since.every((t) => t.startsWith("replayed:")), `no put of the copy is applied over it; any put sent again is answered from the journal (${when}): ${since.join(" ")}`);
    appliedOnce(rig, copyId, when);
    oneMutationId(rig, copyId, when);
    assert.deepEqual(rig.others().map((r) => r.itemId), [copyId], `one copy, under the copy id (${when})`);
    rig.assertLoginKept(p, when);
    await saysNothingFalse(rig, when);
  };
  await check(why);
  await listedOnce(rig, copyId, "after the run", why);
  const putsNow = rig.copyPuts().length;
  await rig.sync(2);
  assert.equal(rig.copyPuts().length, putsNow, `later syncs send no put of the copy (${why}): ${rig.trail.join(" ")}`);
  await check(`${why}, later`);
}

/** The ways the receipt is answered, at the copy's first put and at the next run (true: 403 no_grant, false: served). */
const RECEIPT_WAYS: { atPut: boolean; atNext: boolean; served: string }[] = [
  { atPut: true, atNext: true, served: "the receipt answered 403 no_grant" },
  { atPut: false, atNext: false, served: "every file served" },
  { atPut: true, atNext: false, served: "the receipt answered 403 no_grant at the put, served at the next run" },
  { atPut: false, atNext: true, served: "every file served at the put, the receipt answered 403 no_grant at the next run" },
];

/** The receipt's download from here on: answered 403 no_grant, or served. */
function receiptFromNowOn(rig: CopyRig, p: Played, withheld: boolean): void {
  if (withheld) rig.withheld.add(p.receipt.id);
  else rig.withheld.delete(p.receipt.id);
}

/**
 * PROVES: the extension's copy, stopped before its put (a file's download answered 500, so the copy waits), is not
 * ended by another device's copy of the live value, text only, written under the copy id meanwhile: once the server
 * recovers, the next sync pulls that copy and the extension puts the version it holds over it, once, under the copy's
 * one mutation id; right after that put the worker's own list holds the copy id once, as the server holds it. In the end
 * one copy under the copy id holds the other version's fields and both files, byte for byte; the login keeps the save;
 * nothing says the copy waits, and no line says anything was left out or given up.
 *
 * RED TODAY: the run after that pull finds the copy id among the pulled items and ends the copy with nothing said and no
 * put sent (nothing was left out, so nothing was kept to say). The copy holds the value saved here. "the copy under the
 * copy id holds the other version's text" fails, with no put of the copy after the other device's copy.
 *
 * GREEN WITH: the copy never ends on finding its id, only on its own put's answer: its run puts the version it holds
 * under the copy's one mutation id, which the server never applied, so it is applied over the copy found and answered
 * `conflict`, counted as landed; and the landed put leaves one entry under the copy id in the worker's list.
 */
test("a copy stopped before its put by a failed download: another device's copy of the live value under the copy id is put over once the server recovers, and the one copy holds the other version with both files", async () => {
  const rig = await raceRig();
  const why = "stopped at a download answered 500, then another device's copy of the live value";
  try {
    const { played: p, saved } = await rig.startClash((pl) => void rig.faulty.set(pl.receipt.id, 500));
    await saveLands(saved);
    const copyId = copyIdOfClash(rig);
    beforeItsPut(rig, why);
    rig.writeWinnerCopy(copyId);
    const sentAt = rig.sent.length;
    rig.lift();
    await syncUntilPut(rig, copyId, sentAt);
    await wonByThePutOver(rig, p, copyId, sentAt, why);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: as above, with the copy stopped at an upload: its first file went up, the second was answered 503, so the
 * copy waits before its put. Another device's copy of the live value under the copy id is put over once the server
 * recovers (the file that went up goes up again as the very same bytes), the worker's own list holds the copy id once
 * after that put, and the one copy holds the other version with both files.
 *
 * RED TODAY: as above: the run after the pull finds the copy id taken and ends the copy with nothing said; the copy
 * holds the value saved here.
 *
 * GREEN WITH: as above.
 */
test("a copy stopped before its put by a refused upload: another device's copy of the live value under the copy id is put over once the server recovers, and the one copy holds the other version with both files", async () => {
  const rig = await raceRig();
  const why = "stopped at an upload answered 503, then another device's copy of the live value";
  try {
    const { played: p, saved } = await rig.startClash(() => refuseSecondUpload(rig));
    await saveLands(saved);
    const copyId = copyIdOfClash(rig);
    stoppedAtTheSecondUpload(rig, why);
    beforeItsPut(rig, why);
    rig.writeWinnerCopy(copyId);
    const sentAt = rig.sent.length;
    rig.lift();
    await syncUntilPut(rig, copyId, sentAt);
    await wonByThePutOver(rig, p, copyId, sentAt, why);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: while the extension's copy is in flight (its run held at a file's download, its put not sent), another
 * device's copy of the live value lands under the copy id and a sync pulls it into this browser; once the download is
 * answered, the run goes on and puts the version it holds over that copy, once, and right after that put the worker's
 * own list holds the copy id once, as the server holds it. The end is the same: one copy holding the other version with
 * both files; nothing false is said.
 *
 * RED TODAY: the run looks for its id only as it starts, so a run in flight goes on and puts over the copy found; but
 * the landed put adds the copy to the worker's list beside the entry the pull brought, so the list holds the copy id
 * twice until the next pull. "after its put, the worker's own list holds the copy id once" fails.
 *
 * GREEN WITH: a run never ends on finding its id; a landed put leaves one entry under the copy id in the worker's list,
 * the copy as the server holds it.
 */
test("a copy in flight, held at a download while another device's copy of the live value lands and is pulled: the run goes on and puts the version over it", async () => {
  const rig = await raceRig();
  const why = "held in flight at a download while another device's copy of the live value lands";
  try {
    let hold: Hold | undefined;
    const { played: p, saved } = await rig.startClash((pl) => void (hold = rig.hold((s) => s === `download:${pl.receipt.id}`)));
    await rig.held(hold!, "the copy's first run reaches the receipt's download");
    const copyId = copyIdOfClash(rig);
    beforeItsPut(rig, why);
    rig.writeWinnerCopy(copyId);
    const sentAt = rig.sent.length;
    await rig.sync();
    assert.ok((await listedIds(rig)).includes(copyId), `rig: the sync pulled the other device's copy into this browser while the run is held (${why})`);
    hold!.release();
    await saveLands(saved);
    await wonByThePutOver(rig, p, copyId, sentAt, why);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: another device's whole copy of the other version under the copy id (its text and both files, under file ids
 * of that device's own), written while the extension's copy waits after a refused upload, never gets the extension's
 * uploads refused, and the race ends with one copy under the copy id holding the other version's fields and both files,
 * byte for byte, whichever device's copy stands. Under the rules the extension puts the version it holds over that copy;
 * whether it does is not checked here, only the end and, right after the run (the sync that sends the put, or the
 * second sync), the worker's own list: it holds the copy id once, as the server holds it. Nothing false is said.
 *
 * GREEN TODAY: the run after the pull finds the id taken and ends the copy with nothing said and no put, so the list
 * holds only the entry the pull brought; the copy that stands is the other device's whole copy, which holds the other
 * version with both files. The list check bites only once the run puts over.
 *
 * GREEN WITH: the run puts over the other device's copy under the copy's one mutation id (answered `conflict`, landed);
 * the other devices' copies use file ids of their own, never ones derived from the copy id, so the extension's uploads
 * are never taken; the landed put leaves one entry under the copy id in the worker's list.
 */
test("another device's whole copy of the other version, written while the extension's copy waits after a refused upload: no upload is refused, and the one copy holds the other version with both files", async () => {
  const rig = await raceRig();
  const why = "stopped at an upload answered 503, then another device's whole copy of the other version";
  try {
    const { played: p, saved } = await rig.startClash(() => refuseSecondUpload(rig));
    await saveLands(saved);
    const copyId = copyIdOfClash(rig);
    stoppedAtTheSecondUpload(rig, why);
    beforeItsPut(rig, why);
    const trailAt = rig.trail.length;
    rig.writeFullCopy(copyId);
    const sentAt = rig.sent.length;
    rig.lift();
    await syncUntilPut(rig, copyId, sentAt);
    await endsWithOneWholeCopy(rig, p, copyId, trailAt, why);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: as above, with the extension's copy in flight: its run held at its second upload while another device's whole
 * copy of the other version lands under the copy id and a sync pulls it. Once the upload is answered it is not refused,
 * and the race ends with one copy holding the other version with both files, byte for byte; right after the run the
 * worker's own list holds the copy id once, as the server holds it. Nothing false is said.
 *
 * RED TODAY: the run in flight puts the version over the other device's copy, and the landed put adds the copy to the
 * worker's list beside the entry the pull brought, so the list holds the copy id twice until the next pull. "after the
 * run, the worker's own list holds the copy id once" fails.
 *
 * GREEN WITH: as above.
 */
test("another device's whole copy of the other version, written and pulled while the extension's copy is held at an upload: no upload is refused, and the one copy holds the other version with both files", async () => {
  const rig = await raceRig();
  const why = "held in flight at an upload while another device's whole copy of the other version lands";
  try {
    let ups = 0;
    let hold: Hold | undefined;
    const { played: p, saved } = await rig.startClash(() => void (hold = rig.hold((s) => s.startsWith("upload:") && !s.endsWith(`:${rig.x}`) && ++ups === 2)));
    await rig.held(hold!, "the copy's first run reaches its second upload");
    const copyId = copyIdOfClash(rig);
    beforeItsPut(rig, why);
    const trailAt = rig.trail.length;
    rig.writeFullCopy(copyId);
    await rig.sync();
    assert.ok((await listedIds(rig)).includes(copyId), `rig: the sync pulled the other device's copy into this browser while the run is held (${why})`);
    hold!.release();
    await saveLands(saved);
    await endsWithOneWholeCopy(rig, p, copyId, trailAt, why);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: the extension's put of the copy reached the server and landed while its answer was lost (so the copy waits,
 * as any put whose answer did not come). The next run in the same worker life applies nothing twice: a put sent again
 * under the copy's one mutation id is answered from the server's journal, which is allowed, and the copy keeps the first
 * put's version, with the files that put carried. A file the first put left out (the receipt, answered 403 no_grant) is
 * said exactly once, whatever the receipt's answer at the next run; with every file in the first put nothing false is
 * said, even when the receipt is refused at the next run. Nothing says the copy waits; right after the run the worker's
 * own list holds the copy id once; later syncs send nothing more. Four passes: the receipt refused at the put and at the
 * next run, served at both, refused at the put and served at the next run, served at the put and refused at the next run.
 *
 * GREEN TODAY: the run that finds the copy ends it with no put (today a run ends on finding its id whatever went
 * before), and says the files the put left out, kept in the sealed record before the put.
 *
 * GREEN WITH: the run never ends on finding the copy: it sends the put again under the copy's one mutation id and ends
 * on the journal's answer, which applies nothing. The files it says were left out are those of the put the server
 * applied, kept in the sealed record before that put was sent, never those of the put sent again (whose files may
 * differ); and the landed answer leaves one entry under the copy id in the worker's list.
 */
test("a copy put that landed with its answer lost: the next run in the same worker life applies nothing twice, the copy keeps the first put's version, and a file that put left out is said exactly once", async () => {
  for (const way of RECEIPT_WAYS) {
    const rig = await raceRig();
    const why = `answer lost, same worker life, ${way.served}`;
    try {
      const { played: p, saved } = await rig.startClash((pl) => {
        if (way.atPut) rig.withheld.add(pl.receipt.id);
        rig.loseNextCopyPutAnswer();
      });
      await saveLands(saved);
      const copyId = copyIdOfClash(rig);
      const first = structuredClone(rig.rowOf(copyId));
      assert.ok(rig.trail.includes("answer-lost") && first !== undefined, `rig: the copy's put landed at the server and only its answer was lost (${why}): ${rig.trail.join(" ")}`);
      receiptFromNowOn(rig, p, way.atNext);
      await rig.sync();
      await endsWithTheFirstPut(rig, p, copyId, first!, way.atPut, why);
    } finally {
      rig.dispose();
    }
  }
});

/**
 * PROVES: as above, with a new worker life between the lost answer and the next sync: the next run, rebuilt from the
 * sealed record alone, applies nothing twice, the copy keeps the first put's version, and a file the first put left out
 * is said exactly once, in the same four passes.
 *
 * GREEN TODAY: as above; the next worker life reads what the put left out from the sealed record.
 *
 * GREEN WITH: as above, with what the first put left out read again from the sealed record by the next worker life.
 */
test("a copy put that landed with its answer lost, then a new worker life: the next run, rebuilt from the sealed record, applies nothing twice, the copy keeps the first put's version, and a file that put left out is said exactly once", async () => {
  for (const way of RECEIPT_WAYS) {
    const rig = await raceRig();
    const why = `answer lost, a new worker life, ${way.served}`;
    try {
      const { played: p, saved } = await rig.startClash((pl) => {
        if (way.atPut) rig.withheld.add(pl.receipt.id);
        rig.loseNextCopyPutAnswer();
      });
      await saveLands(saved);
      const copyId = copyIdOfClash(rig);
      const first = structuredClone(rig.rowOf(copyId));
      assert.ok(rig.trail.includes("answer-lost") && first !== undefined, `rig: the copy's put landed at the server and only its answer was lost (${why}): ${rig.trail.join(" ")}`);
      receiptFromNowOn(rig, p, way.atNext);
      await rig.restartWorker();
      await sessionHeld(rig);
      await rig.sync();
      await endsWithTheFirstPut(rig, p, copyId, first!, way.atPut, why);
    } finally {
      rig.dispose();
    }
  }
});

/**
 * PROVES: a new worker life before the copy's put went out (its first run stopped at a download answered 500, so no put
 * went out), with another device's copy of the live value under the copy id meanwhile: the new life, rebuilt from the
 * sealed record, puts the version over that copy once the server recovers, and its list holds the copy id once after
 * that put. One copy holds the other version with both files; the login keeps the save; nothing false is said.
 *
 * RED TODAY: the new life's first run after its pull finds the copy id taken and ends the copy with nothing said; the
 * copy holds the value saved here. "the copy under the copy id holds the other version's text" fails.
 *
 * GREEN WITH: a copy never ends on finding its id: the new life puts the version it holds over the copy found, under the
 * copy's one mutation id, and keeps one entry under the copy id in its list.
 */
test("a new worker life before the copy's put went out (a download had failed), with another device's copy of the live value under the copy id: the new life puts the version over it", async () => {
  const rig = await raceRig();
  const why = "a new worker life after a download answered 500, then another device's copy of the live value";
  try {
    const { played: p, saved } = await rig.startClash((pl) => void rig.faulty.set(pl.receipt.id, 500));
    await saveLands(saved);
    const copyId = copyIdOfClash(rig);
    beforeItsPut(rig, why);
    rig.writeWinnerCopy(copyId);
    const sentAt = rig.sent.length;
    await rig.restartWorker();
    await sessionHeld(rig);
    rig.lift();
    await syncUntilPut(rig, copyId, sentAt);
    await wonByThePutOver(rig, p, copyId, sentAt, why);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: the browser stops the worker while its copy's first run waits on a download (before its put; that download is
 * never answered in that life), and another device's copy of the live value lands under the copy id: the next worker
 * life, rebuilt from the sealed record, puts the version over that copy, and its list holds the copy id once after that
 * put. One copy holds the other version with both files; the login keeps the save; nothing false is said.
 *
 * RED TODAY: as above: the next life's first run after its pull finds the copy id taken and ends the copy with nothing
 * said; the copy holds the value saved here.
 *
 * GREEN WITH: as above.
 */
test("the worker stopped while its copy waited on a download, before its put, and another device's copy of the live value under the copy id: the next worker life puts the version over it", async () => {
  const rig = await raceRig();
  const why = "the worker stopped in flight at a download, then another device's copy of the live value";
  try {
    let hold: Hold | undefined;
    const { played: p } = await rig.startClash((pl) => void (hold = rig.hold((s) => s === `download:${pl.passport.id}`)));
    await rig.held(hold!, "the copy's first run reaches the passport's download");
    const copyId = copyIdOfClash(rig);
    beforeItsPut(rig, why);
    rig.writeWinnerCopy(copyId);
    const sentAt = rig.sent.length;
    // The browser stops the worker while that download waits: it is never answered, and that life never runs again.
    await rig.restartWorker();
    await sessionHeld(rig);
    await syncUntilPut(rig, copyId, sentAt);
    await wonByThePutOver(rig, p, copyId, sentAt, why);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: the copy's put went out and was never applied (the request got no answer at all, and the server stored
 * nothing), so the copy waits; then another device writes its copy of the live value, text only, under the copy id. The
 * next run does not end on finding that copy: it sends the put again under the copy's one mutation id, which the server
 * never applied, so the server applies it over the other device's copy, once; right after that put the worker's own list
 * holds the copy id once. One copy holds the other version with both files, byte for byte; the login keeps the save;
 * nothing false is said.
 *
 * RED TODAY: the run after the pull finds the copy id taken and ends the copy with nothing said; the copy holds the
 * value saved here. "the copy under the copy id holds the other version's text" fails.
 *
 * GREEN WITH: the copy never ends on finding its id, only on its own put's answer; the put sent again under the copy's
 * one mutation id is applied over the other copy and answered `conflict`, counted as landed.
 */
test("a copy put that went out and was never applied (no answer, nothing stored), then another device's copy of the live value under the copy id: the next run puts the version over it", async () => {
  const rig = await raceRig();
  const why = "a put that got no answer and was never applied, then another device's copy of the live value";
  try {
    const { played: p, saved } = await rig.startClash(() => void (rig.dropPush = (ms) => ms.some((m) => isCopyPut(rig, m))));
    await saveLands(saved);
    const copyId = copyIdOfClash(rig);
    assert.ok(rig.trail.includes("push-dropped") && rig.rowOf(copyId) === undefined, `rig: the copy's put went out and nothing was stored (${why}): ${rig.trail.join(" ")}`);
    rig.writeWinnerCopy(copyId);
    const sentAt = rig.sent.length;
    rig.lift();
    await syncUntilPut(rig, copyId, sentAt);
    await wonByThePutOver(rig, p, copyId, sentAt, why);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: as above, with the copy's put answered 502 from in front of the server: the request reached no part of the
 * server that stores anything, so nothing was applied and nothing journaled. The put sent again goes under the same
 * mutation id as the one answered 502 (the extension cannot tell that it was not applied), the server applies it over
 * the other device's copy of the live value, and the end is the same.
 *
 * RED TODAY: as above.
 *
 * GREEN WITH: as above.
 */
test("a copy put that went out and was answered 502 from in front of the server, nothing stored, then another device's copy of the live value under the copy id: the next run puts the version over it", async () => {
  const rig = await raceRig();
  const why = "a put answered 502 from in front of the server and never applied, then another device's copy of the live value";
  try {
    const { played: p, saved } = await rig.startClash(() => void (rig.refusePush = (ms) => (ms.some((m) => isCopyPut(rig, m)) ? [502, "bad_gateway"] : null)));
    await saveLands(saved);
    const copyId = copyIdOfClash(rig);
    assert.ok(rig.trail.includes("push-refused:502") && rig.copyPuts().length === 1 && rig.rowOf(copyId) === undefined, `rig: the copy's put went out, was answered 502, and nothing was stored (${why}): ${rig.trail.join(" ")}`);
    rig.writeWinnerCopy(copyId);
    const sentAt = rig.sent.length;
    rig.lift();
    await syncUntilPut(rig, copyId, sentAt);
    await wonByThePutOver(rig, p, copyId, sentAt, why);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES: the copy's put landed while its answer was lost, and before this browser's next run another device put its
 * own copy of the live value over it, under the same copy id. The next run applies nothing twice: a put sent again under
 * the copy's one mutation id is answered from the server's journal and applied no more, and no put of the copy is
 * applied over the other device's copy, which stands. The version held here stays on the server among the copy's
 * earlier versions, with both its files, byte for byte. Nothing says the copy waits; nothing false is said; right after
 * the run the worker's own list holds the copy id once, as the server holds it; later syncs send nothing more.
 *
 * GREEN TODAY: the run after the pull finds the copy id taken and ends the copy with no put; the other device's copy
 * stands.
 *
 * GREEN WITH: the run sends the put again under the copy's one mutation id, the server answers it from its journal, and
 * the copy ends on that answer, never putting over the copy found (no put under any other mutation id); a landed answer
 * older than the entry listed under the copy id leaves that entry in the list.
 */
test("a copy put that landed with its answer lost, then another device's copy of the live value put over it: the next run applies nothing twice and that copy stands, the version held here kept among the copy's earlier versions", async () => {
  const rig = await raceRig();
  const why = "a put that landed with its answer lost, then another device's copy of the live value over it";
  try {
    const { played: p, saved } = await rig.startClash(() => rig.loseNextCopyPutAnswer());
    await saveLands(saved);
    const copyId = copyIdOfClash(rig);
    const first = structuredClone(rig.rowOf(copyId));
    assert.ok(rig.trail.includes("answer-lost") && first !== undefined && rig.carriesOtherFields(rig.openRow(first)), `rig: the copy's put landed at the server and only its answer was lost (${why}): ${rig.trail.join(" ")}`);
    const trailAt = rig.trail.length;
    rig.writeWinnerCopy(copyId);
    const theirs = structuredClone(rig.rowOf(copyId)!);
    await rig.sync();
    await leavesItStanding(rig, p, copyId, theirs, trailAt, why);
    const earlier = rig.earlierVersions(copyId);
    const kept = earlier.find((r) => r.rev === first!.rev);
    assert.ok(kept !== undefined && kept.blob === first!.blob, `the version held here, as its put was applied, is kept among the copy's earlier versions (${why}): revisions ${JSON.stringify(earlier.map((r) => r.rev))}, the put's ${first!.rev}`);
    rig.assertHoldsTheOtherVersion(p, copyId, kept!, both(), `${why}, the earlier version`);
  } finally {
    rig.dispose();
  }
});

/** The name the person gives the copy in the edit below. */
const EDITED_NAME = "shop old password";

/**
 * PROVES: the copy's put landed while its answer was lost, and the person then edited the copy on another device (an
 * ordinary edit at the copy's own revision: renamed, a note added, its files kept). The next run leaves the edit
 * standing: no put of the copy is applied over it, and nothing is applied twice (a put sent again under the copy's one
 * mutation id is answered from the journal). The edit's files stay bound to the copy; nothing says the copy waits;
 * nothing false is said; right after the run the worker's own list holds the copy id once and shows the edit; later
 * syncs send nothing more.
 *
 * GREEN TODAY: the run after the pull finds the copy id taken and ends the copy with no put.
 *
 * GREEN WITH: as above: the put sent again is answered from the journal and the copy ends on that answer; the edit,
 * newer than that answer, stays the entry listed under the copy id.
 */
test("a copy put that landed with its answer lost, then the person edits the copy on another device: the next run leaves the edit standing, puts nothing over it and applies nothing twice", async () => {
  const rig = await raceRig();
  const why = "a put that landed with its answer lost, then the person's own edit of the copy on another device";
  try {
    const { played: p, saved } = await rig.startClash(() => rig.loseNextCopyPutAnswer());
    await saveLands(saved);
    const copyId = copyIdOfClash(rig);
    const landed = structuredClone(rig.rowOf(copyId));
    assert.ok(rig.trail.includes("answer-lost") && landed !== undefined && rig.carriesOtherFields(rig.openRow(landed)), `rig: the copy's put landed at the server and only its answer was lost (${why}): ${rig.trail.join(" ")}`);
    const trailAt = rig.trail.length;
    // An ordinary edit at the copy's own revision: the person renames the copy and adds a note; its files stay.
    rig.write(copyId, { ...rig.openRow(landed!), name: EDITED_NAME, notes: "checked on the phone" }, Date.now());
    const edit = structuredClone(rig.rowOf(copyId)!);
    await rig.sync();
    await leavesItStanding(rig, p, copyId, edit, trailAt, why);
    assert.equal(rig.openRow(rig.rowOf(copyId)!).name, EDITED_NAME, `the copy is the edit (${why})`);
    for (const ref of rig.openRow(edit).attachments ?? []) assert.equal(rig.files.get(ref.id)?.itemId, copyId, `${ref.name}: the edit's file is still held, bound to the copy (${why})`);
  } finally {
    rig.dispose();
  }
});

/**
 * PROVES (control): with no other device writing, a held copy lands as it does today: one copy with the other version's
 * text and both files under fresh ids bound to it, byte for byte, its one put applied, nothing false said; and a put
 * that went out is never sent again, at later syncs or in a new worker life.
 */
test("control: with no other device the copy lands with both files as before, and its put is never sent again at later syncs or in a new worker life", async () => {
  const rig = await CopyRig.make();
  const why = "no other device";
  try {
    const p = await rig.playClash();
    await rig.sync();
    rig.assertCopyLanded(p, both(), why);
    rig.assertWinnerKept(p, why);
    await saysNothingFalse(rig, why);
    await rig.sync(3);
    await rig.restartWorker();
    await sessionHeld(rig);
    await rig.sync(2);
    assert.equal(rig.copyPuts().length, 1, `the copy's put went out once, and never again (${why}): ${rig.trail.join(" ")}`);
    rig.assertCopyLanded(p, both(), `${why}, later and in a new worker life`);
    await saysNothingFalse(rig, `${why}, later and in a new worker life`);
  } finally {
    rig.dispose();
  }
});

// ---- rig controls: green today; a red one means the rig is wrong ----

/** PROVES: a hold keeps a file request unanswered until released; an upload refusal answers as set and stores nothing; a lost answer applies the push whole and the request gets no answer; an item another device writes reaches the worker's list at the next sync. */
test("rig: a hold keeps a file request until released, an upload refusal answers as set, a lost answer applies the push with no answer, and another device's item reaches the worker", async () => {
  const rig = await CopyRig.make();
  try {
    const origin = rig.made.server.origin as string;
    const auth = { authorization: `Bearer at-${rig.acct.userId}` };
    const p = rig.passport!;
    const h = rig.hold((s) => s === `download:${p.id}`);
    let answered = false;
    const pending = fetch(`${origin}/api/v1/attachments/${p.id}`, { headers: auth }).then((r) => {
      answered = true;
      return r;
    });
    await rig.held(h, "the download is held");
    await settle(20);
    assert.equal(answered, false, "held: no answer yet");
    h.release();
    assert.equal((await pending).status, 200, "released: answered as the switches say");
    assert.ok(rig.trail.includes(`held:download:${p.id}`), rig.trail.join(" "));

    const elsewhere = crypto.randomUUID();
    rig.write(elsewhere, { type: "login", name: "elsewhere", login: { username: "bob", password: "elsewhere-pw", uris: ["https://elsewhere.example"] } }, Date.now());
    await rig.sync();
    assert.ok((await listedIds(rig)).includes(elsewhere), "an item another device writes reaches the worker's list at the next sync");

    const item = crypto.randomUUID();
    const fresh = crypto.randomUUID();
    rig.refuseUpload = (id) => (id === fresh ? [503, "unavailable"] : null);
    const up = await fetch(`${origin}/api/v1/attachments/${fresh}?vaultId=${rig.vaultId}&itemId=${item}`, { method: "POST", headers: auth, body: new Uint8Array([1, 2, 3]) });
    assert.equal(up.status, 503, "an upload refusal answers as set");
    assert.equal(rig.files.has(fresh), false, "and stores nothing");
    rig.lift();
    assert.equal(rig.refuseUpload, null, "lift turns it off");

    rig.loseNextCopyPutAnswer();
    const put = (itemId: string) => ({ mutationId: crypto.randomUUID(), op: "put", itemId, vaultId: rig.vaultId, baseItemRev: 0, item: { formatVersion: 1, attachmentIds: [], blob: "AQE" } });
    const send = (itemId: string) => fetch(`${origin}/api/v1/sync/push`, { method: "POST", headers: { ...auth, "content-type": "application/json" }, body: JSON.stringify({ mutations: [put(itemId)] }) });
    const first = crypto.randomUUID();
    await assert.rejects(send(first), TypeError, "a lost answer: no answer at all");
    assert.ok(rig.rowOf(first) !== undefined && rig.trail.includes("answer-lost"), "the push was applied whole");
    const second = crypto.randomUUID();
    assert.equal((await send(second)).status, 200, "the next push is answered");
  } finally {
    rig.dispose();
  }
});

/** PROVES: the copy id the seam names is the id under which the worker's own copy lands. */
test("rig: the copy id the seam names is the id the worker's copy lands under", async () => {
  const rig = await CopyRig.make();
  try {
    await rig.playClash();
    await rig.sync();
    assert.deepEqual(rig.others().map((r) => r.itemId), [copyIdOfClash(rig)], `one copy, under the seam's copy id: ${rig.trail.join(" ")}`);
  } finally {
    rig.dispose();
  }
});

/** PROVES: with the journal on, a mutation id already applied is answered from the journal and applied no more, while a fresh id is applied over the row; a dropped push gets no answer, stores nothing and is not in `sent`; the lift ends it. */
test("rig: with the journal on a mutation id already applied is answered again and applied no more; a dropped push stores nothing and gets no answer", async () => {
  const rig = await CopyRig.make();
  try {
    const origin = rig.made.server.origin as string;
    const headers = { authorization: `Bearer at-${rig.acct.userId}`, "content-type": "application/json" };
    const put = (mutationId: string, itemId: string, blob: string) => ({ mutationId, op: "put", itemId, vaultId: rig.vaultId, baseItemRev: 0, item: { formatVersion: 1, attachmentIds: [], blob } });
    const send = (m: unknown) => fetch(`${origin}/api/v1/sync/push`, { method: "POST", headers, body: JSON.stringify({ mutations: [m] }) });
    rig.journal = true;
    const item = crypto.randomUUID();
    const id = crypto.randomUUID();
    const first = (await (await send(put(id, item, "AQE"))).json()).results[0];
    assert.equal(first.status, "applied", "a fresh id is applied");
    const rev = rig.rowOf(item)!.rev;
    const again = (await (await send(put(id, item, "AgI"))).json()).results[0];
    assert.deepEqual([again.status, again.newItemRev], ["applied", first.newItemRev], "the same id again: the journal's answer");
    assert.equal(rig.rowOf(item)!.rev, rev, "and nothing applied again");
    assert.equal(rig.rowOf(item)!.blob, "AQE", "the row keeps the first put's body");
    assert.ok(rig.trail.includes(`replayed:${item}:applied`), rig.trail.join(" "));
    const fresh = (await (await send(put(crypto.randomUUID(), item, "AwM"))).json()).results[0];
    assert.equal(fresh.status, "conflict", "a new id is applied over the row");
    assert.equal(rig.rowOf(item)!.blob, "AwM", "with its own body");

    const sentBefore = rig.sent.length;
    rig.dropPush = () => true;
    const other = crypto.randomUUID();
    await assert.rejects(send(put(crypto.randomUUID(), other, "BAQ")), TypeError, "a dropped push: no answer at all");
    assert.equal(rig.rowOf(other), undefined, "nothing stored");
    assert.equal(rig.sent.length, sentBefore, "and nothing reached the server");
    assert.ok(rig.trail.includes("push-dropped"), rig.trail.join(" "));
    rig.lift();
    assert.equal(rig.dropPush, null, "the lift ends it");
  } finally {
    rig.dispose();
  }
});

/** PROVES: a row another device's write or an applied put replaces is kept among its item's earlier versions, oldest first; a put answered from the journal replaces nothing and keeps none. */
test("rig: a row replaced by another device's write or by an applied put is kept among its item's earlier versions; a put answered from the journal keeps none", async () => {
  const rig = await CopyRig.make();
  try {
    const origin = rig.made.server.origin as string;
    const headers = { authorization: `Bearer at-${rig.acct.userId}`, "content-type": "application/json" };
    const put = (mutationId: string, itemId: string, blob: string) => ({ mutationId, op: "put", itemId, vaultId: rig.vaultId, baseItemRev: 0, item: { formatVersion: 1, attachmentIds: [], blob } });
    const send = async (m: unknown) => (await (await fetch(`${origin}/api/v1/sync/push`, { method: "POST", headers, body: JSON.stringify({ mutations: [m] }) })).json()).results[0];
    rig.journal = true;
    const item = crypto.randomUUID();
    const id = crypto.randomUUID();
    assert.equal((await send(put(id, item, "AQE"))).status, "applied", "a new item");
    const first = structuredClone(rig.rowOf(item)!);
    assert.deepEqual(rig.earlierVersions(item), [], "a new item has no earlier version");
    rig.write(item, { type: "login", name: "kept", login: { username: "bob", password: "kept-pw", uris: ["https://kept.example"] } }, Date.now());
    const written = structuredClone(rig.rowOf(item)!);
    assert.deepEqual(rig.earlierVersions(item).map((r) => [r.rev, r.blob]), [[first.rev, first.blob]], "another device's write keeps the row it replaces");
    assert.equal((await send(put(id, item, "AgI"))).status, "applied", "the first id again: the journal's answer");
    assert.equal(rig.earlierVersions(item).length, 1, "a put answered from the journal keeps no version");
    assert.equal(rig.rowOf(item)!.blob, written.blob, "and the row written over the put stands");
    assert.equal((await send(put(crypto.randomUUID(), item, "AwM"))).status, "conflict", "a new id is applied over the row");
    assert.deepEqual(rig.earlierVersions(item).map((r) => r.rev), [first.rev, written.rev], "an applied put keeps the row it replaces, oldest first");
  } finally {
    rig.dispose();
  }
});
