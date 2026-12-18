// A conflict copy of an item with files, raced by a second device of the same account (spec 03 §5, §9), over the real
// VaultStore against a fake server that keeps the real server's rules, its journal of answered rows included
// (conflictrace.testkit.ts).
//
// Bob's save on this device wins a conflict: Alice's version (her text changed, "receipt.png" added beside the item's
// "passport-scan.pdf") lands first and loses. So this device holds the displaced version and makes its copy under the
// copy id the item and its marked revision give: a copy that reads, seals again and uploads each file before its put,
// which takes a while. Bob's second device, with the vault open, pulls the marked row meanwhile and takes the road for a
// marked row it holds no push answer for.
//
// The rules:
// - That other device builds its copy from the displaced version, read from the item's history (the newest archived
//   version below the marked revision): each of its files read, sealed again and uploaded under an id of its own (never
//   an id this device's copy uses), as a durable copy job with the same rules for giving up. Only where the history answer
//   (a 200 whose list lacks that version) shows it is not kept does it copy the marked value, its text only. A history
//   read with no answer, or answered with a fault, a 404 or a 403, makes no copy and leaves the mark for a later pull.
// - This device never ends its copy on finding the copy id taken. It ends it only on the answer to its own put of the
//   copy, sent, or sent again, under the copy job's one mutation id; the server's journal answers a put sent again with
//   the first answer and applies nothing. A put of it that never landed is applied over a copy another device made: the
//   server marks it, and the road that never copies a marked conflict copy takes that mark off.
// - The other device says nothing of its copy in any state: every line about the copy is this device's.
// - The other device giving up leaves nothing under the copy id, and this device's copy still lands with its files.
//
// The end of every race: one copy under the copy id, holding the displaced version's fields and each of its files (each
// opened and compared byte for byte), nothing of either device applied twice, and the item's mark cleared once a copy
// landed. The server's onCall runs the other device while one of this device's calls is on its way back, so the two
// devices take turns exactly where a test says.
import { beforeAll, describe, expect, it } from "vitest";
import type { Mutation, WireItem } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { givenUpLine, linesSaid, toldCopyWaits } from "./conflictCopyFilesSeam";
import { BASE_DOC, carriesWinningText, LOSING_DOC, liveRows, openRow, PASSPORT, RECEIPT, refFor, reopenBob } from "./conflictfiles.testkit";
import {
  copyIdOf,
  copyIdOfRace,
  expectHoldsTheDisplacedVersion,
  expectOneCopyOfTheDisplacedVersion,
  expectWinnerStands,
  OTHER_DEVICE,
  playRace,
  type Race,
  type RaceFamily,
  raceFamily,
  settleBoth,
  settleOne,
  THIS_DEVICE,
} from "./conflictrace.testkit";
import { BOB, noticesOf } from "./fakesyncserver.testkit";

beforeAll(async () => {
  await initSodium();
});

/** Each test plays two devices of one account and many syncs: a longer limit than the default. */
const LIMIT = 90_000;

/** Syncs of the other device while this device's copy waits: more than the three a file that does not open is counted on. */
const OTHER_SYNCS = 4;

/** The notes of the other device's edit of the copy. */
const EDITED = "edited on the other device";

/** The other device says nothing of the copy: no line about a copy, no copy said to wait, no notice it did not hold before the race. */
function expectOtherSaysNothing(r: Race, why: string): void {
  expect(linesSaid(r.other, r.vaultId), `the other device says nothing of the copy (${why})`).toEqual([]);
  expect(toldCopyWaits(r.other, r.vaultId), `the other device does not say a copy waits (${why})`).toBe(false);
  expect(noticesOf(r.other, r.vaultId), `the other device raised no notice for the vault (${why})`).toEqual(r.otherNoticesBefore);
}

/**
 * This device says nothing false of a copy that landed with every file: no line says a file of it was left out or that it
 * was given up, nothing says it still waits, and no notice for the vault came that it did not hold before the race.
 */
function expectThisDeviceSaysNothingFalse(r: Race, why: string): void {
  const lines = linesSaid(r.bob, r.vaultId);
  expect(lines.filter((l) => l.includes(PASSPORT.name) || l.includes(RECEIPT.name)), `no line says a file of the copy was left out: it holds each (${why})`).toEqual([]);
  const givenUp = givenUpLine(BASE_DOC.name);
  if (givenUp !== null) expect(lines, `no line says the copy was given up: it landed (${why})`).not.toContain(givenUp);
  expect(toldCopyWaits(r.bob, r.vaultId), `nothing says the copy still waits once it landed (${why})`).toBe(false);
  expect(noticesOf(r.bob, r.vaultId), `this device raised no notice for the vault (${why})`).toEqual(r.bobNoticesBefore);
}

/** The puts of the copy as a new item that [device] sent and the server applied: `applied`, or `conflict` over a copy there. */
const copyPutsTaken = (r: Race, device: string) => r.server.newItemPutsTaken(device, copyIdOfRace(r));

/** Whether [device] sent anything at all under the copy id. */
function sentUnderTheCopyId(r: Race, device: string): boolean {
  const copyId = copyIdOfRace(r);
  return r.server.pushedRows.some((p) => p.device === device && p.m.itemId === copyId);
}

/** The ids [device] uploaded bound to the copy, in order. */
function uploadsForTheCopy(r: Race, device: string): string[] {
  const copyId = copyIdOfRace(r);
  return r.server.trailOf(device).filter((e) => e.startsWith("upload:") && e.endsWith(`:${copyId}`)).map((e) => e.split(":")[1]!);
}

/** The row under the copy id of [itemId], once the item is marked; read inside a step, so it asserts nothing. */
function copyRowOf(f: RaceFamily, itemId: string): WireItem | undefined {
  const rev = f.server.markedRevOf(itemId);
  return rev === undefined ? undefined : f.server.items.get(copyIdOf(itemId, rev));
}

/** Once, as this device's copy reads the receipt (before any of its uploads): the other device syncs; [after] then runs. Answers whether it ran. */
function otherSyncsWhileThisCopyReads(f: RaceFamily, receiptId: string, after: () => void = () => undefined): () => boolean {
  let ran = false;
  f.server.onCall = async (device, entry) => {
    if (!ran && device === THIS_DEVICE && entry === `download:${receiptId}`) {
      ran = true;
      await settleOne(f.other);
      after();
    }
  };
  return () => ran;
}

/** This device's first put of its copy applied and its answer lost; with [offlineAfter], no answer to it afterwards until cleared. */
function loseTheAnswerToThisDevicesCopyPut(f: RaceFamily, itemId: string, offlineAfter: boolean, lost: { done: boolean }): void {
  f.server.loseAnswerOf = (device, ms) => {
    if (!lost.done && device === THIS_DEVICE && ms.some((m) => m.op === "put" && m.itemId !== itemId && m.baseItemRev === 0)) {
      lost.done = true;
      if (offlineAfter) f.server.offlineDevices.add(THIS_DEVICE);
      return true;
    }
    return false;
  };
}

describe("Bob's second device pulls the marked row while his copy is on its way", () => {
  // PROVES: the other device's copy lands first, while this device's copy is still reading its files, and it is built
  // from the displaced version in the item's history, with each of its files; this device's copy then completes; and the
  // end is one copy under the copy id holding the displaced version and each of its files, the item's mark cleared after a
  // copy landed. The other device says nothing at any time, and this device says nothing false.
  // RED TODAY: the other device copies the marked value under the copy id, its file uploaded under the id this device's
  // copy derives for that file; this device's upload of it is refused as taken, its copy waits, and its next run finds the
  // copy id taken and ends quietly: "the copy holds the displaced version's fields" fails on the marked value.
  // GREEN WITH: the road for a marked row reading the item's history and making a full copy job of the displaced version
  // under file ids of its own; this device's put of its copy, which never landed, applied over the copy it finds.
  it("the other device's copy lands first, mid-run, and the end is one copy of the displaced version with its files", async () => {
    const seen: { first?: WireItem } = {};
    let ran = (): boolean => false;
    const r = await playRace((f, itemId, _passport, receipt) => {
      ran = otherSyncsWhileThisCopyReads(f, receipt.id, () => {
        seen.first = copyRowOf(f, itemId);
      });
    });
    const why = "the other device's copy lands while this device's copy reads its files";
    expect(ran(), `rig: the other device synced while this device's copy was reading its files: ${r.server.trail.join(" ")}`).toBe(true);
    expectOtherSaysNothing(r, `${why}, as its copy landed`);
    await settleBoth(r);

    expectOneCopyOfTheDisplacedVersion(r, why);
    expectHoldsTheDisplacedVersion(r, seen.first, `${why}: the other device's copy, as it landed first`);
    const theirs = r.server.trailOf(OTHER_DEVICE);
    const read = theirs.indexOf(`versions:${r.itemId}`);
    expect(read >= 0 && read < theirs.indexOf(`put:${copyIdOfRace(r)}:applied`), `the other device read the item's history, then put its copy (${why}): ${theirs.join(" ")}`).toBe(true);
    expectOtherSaysNothing(r, why);
    expectThisDeviceSaysNothingFalse(r, why);
  }, LIMIT);

  // PROVES: a device never ends its copy on finding the copy id taken: this device's copy waits (its read of the receipt
  // answered 503, on this device only), the other device's copy lands, this device pulls it (it holds the copy found under
  // the copy id) before any put of its copy went out, and then its copy runs: its put, which never landed, is applied over
  // the copy it found, and the end is one copy of the displaced version with each of its files.
  // RED TODAY: the other device's copy holds the marked value; this device's next run finds the copy id taken and ends
  // quietly, putting nothing: "the copy holds the displaced version's fields" fails on the marked value.
  // GREEN WITH: a copy job that ends only on the answer to its own put, sent under the job's one mutation id, never on
  // finding its id taken; the road for a marked row copying from the history.
  it("this device finds the other device's copy before any put of its copy went out, and its put is applied over it", async () => {
    const r = await playRace((f, _itemId, _passport, receipt) => {
      f.server.faultyOn.set(`${THIS_DEVICE}|${receipt.id}`, 503);
    });
    const why = "this device's copy waits, the other device's copy lands and this device pulls it, then this device's copy runs";
    const copyId = copyIdOfRace(r);
    expect(r.server.items.get(r.itemId)!.conflict && liveRows(r).length === 1, `rig: this device's copy waits, the item marked, nothing landed yet: ${r.server.trail.join(" ")}`).toBe(true);
    await settleOne(r.other);
    const first = r.server.items.get(copyId);
    expectOtherSaysNothing(r, `${why}, as its copy landed`);
    await settleOne(r.bob);
    expect(r.bob.store.get(copyId), `rig: this device holds the copy found under the copy id: ${r.server.trailOf(THIS_DEVICE).join(" ")}`).toBeDefined();
    expect(sentUnderTheCopyId(r, THIS_DEVICE), `rig: no put of this device's copy has gone out: ${r.server.trailOf(THIS_DEVICE).join(" ")}`).toBe(false);

    r.server.faultyOn.clear();
    await settleBoth(r);
    expectOneCopyOfTheDisplacedVersion(r, why);
    expect(copyPutsTaken(r, THIS_DEVICE).some((p) => p.status === "conflict"), `this device's put of its copy was applied over the copy it found (${why}): ${r.server.trailOf(THIS_DEVICE).join(" ")}`).toBe(true);
    expectHoldsTheDisplacedVersion(r, first, `${why}: the other device's copy, as it landed first`);
    expectOtherSaysNothing(r, why);
    expectThisDeviceSaysNothingFalse(r, why);
  }, LIMIT);

  // PROVES: where this device's copy lands first, the other device, pulling while the item is still marked and the copy is
  // there, makes nothing new: no upload, nothing sent under the copy id. The end is this device's one copy.
  // TODAY: green (a copy already present is not made again); it must stay green.
  it("this device's copy lands first, and the other device pulling afterwards makes nothing new", async () => {
    const state = { ran: false, marked: false };
    const r = await playRace((f, itemId) => {
      f.server.onCall = async (device, entry) => {
        const rev = f.server.markedRevOf(itemId);
        if (!state.ran && device === THIS_DEVICE && rev !== undefined && entry === `put:${copyIdOf(itemId, rev)}:applied`) {
          state.ran = true;
          state.marked = f.server.items.get(itemId)?.conflict === true;
          await settleOne(f.other);
        }
      };
    });
    const why = "this device's copy lands, and the other device pulls while the item is still marked";
    expect(state.ran && state.marked, `rig: the other device pulled right after this device's copy landed, the item still marked: ${r.server.trail.join(" ")}`).toBe(true);
    await settleBoth(r);
    const theirs = r.server.trailOf(OTHER_DEVICE);
    expect(theirs.filter((e) => e.startsWith("upload:")), `the other device uploads nothing for a copy that is there (${why})`).toEqual([]);
    expect(sentUnderTheCopyId(r, OTHER_DEVICE), `nor sends anything under the copy id (${why}): ${theirs.join(" ")}`).toBe(false);
    expectOneCopyOfTheDisplacedVersion(r, why);
    expect(copyPutsTaken(r, THIS_DEVICE).map((p) => p.status), `the copy is this device's, put once (${why})`).toEqual(["applied"]);
    expectOtherSaysNothing(r, why);
    expectThisDeviceSaysNothingFalse(r, why);
  }, LIMIT);

  // PROVES: where the server's answer shows the item's history no longer keeps the displaced version, the other device
  // copies the marked value, its text only (no file), under the copy id; this device's put of its copy, which never landed,
  // is applied over it; and the end is one copy of the displaced version with each of its files.
  // RED TODAY: the other device copies the marked value with its file, under the id this device's copy derives for that
  // file; this device's upload of it is refused as taken, and its next run ends quietly on the copy id taken: "the copy
  // holds the displaced version's fields" fails on the marked value.
  // GREEN WITH: the road for a marked row copying the marked value's text only where the history answer has no version below
  // the marked revision; this device's copy ending only on the answer to its own put, applied over the copy found.
  it("where the history no longer keeps the version, the other device copies the marked value's text only, and this device's put is applied over it", async () => {
    const seen: { first?: WireItem } = {};
    let ran = (): boolean => false;
    const r = await playRace((f, itemId, _passport, receipt) => {
      f.server.historyNotKept.add(itemId);
      ran = otherSyncsWhileThisCopyReads(f, receipt.id, () => {
        seen.first = copyRowOf(f, itemId);
      });
    });
    const why = "the history answers that it keeps no version below the marked revision";
    expect(ran(), `rig: the other device synced while this device's copy was reading its files: ${r.server.trail.join(" ")}`).toBe(true);
    await settleBoth(r);

    expectOneCopyOfTheDisplacedVersion(r, why);
    expect(seen.first, `the other device wrote a copy under the copy id (${why}): ${r.server.trail.join(" ")}`).toBeDefined();
    const doc = openRow(r, seen.first!);
    expect(carriesWinningText(doc), `the other device's copy held the marked value (${why}): ${JSON.stringify(doc.login)}`).toBe(true);
    expect((doc.attachments ?? []).length === 0 && seen.first!.attachmentIds.length === 0, `its text only: it named no file (${why}): ${(doc.attachments ?? []).map((a) => a.name).join(", ")}`).toBe(true);
    expect(r.server.trailOf(OTHER_DEVICE).filter((e) => e.startsWith("upload:")), `the other device uploaded no file for it (${why})`).toEqual([]);
    expect(copyPutsTaken(r, THIS_DEVICE).some((p) => p.status === "conflict"), `this device's put of its copy was applied over it (${why}): ${r.server.trailOf(THIS_DEVICE).join(" ")}`).toBe(true);
    expectOtherSaysNothing(r, why);
    expectThisDeviceSaysNothingFalse(r, why);
  }, LIMIT);
});

// A history read of the other device answered with [fault] (503, 404, or no answer) while this device's copy waits (its
// read of the receipt answered 503, on this device only): no copy from the other device, the mark stays, nothing said,
// over later pulls too. Then the history is served: the other device's next pull builds the copy from it, with each file.
// Then this device's copy runs, and the end is one copy of the displaced version with each of its files.
async function historyReadFails(fault: "503" | "404" | "no answer"): Promise<void> {
  const r = await playRace((f, _itemId, _passport, receipt) => {
    f.server.faultyOn.set(`${THIS_DEVICE}|${receipt.id}`, 503);
    if (fault === "503") f.server.historyFault = 503;
    else if (fault === "404") f.server.historyFault = 404;
    else f.server.historyUnreachable = true;
  });
  const why = `the other device's history read: ${fault}`;
  const others = (): WireItem[] => liveRows(r).filter((x) => x.itemId !== r.itemId);
  await settleOne(r.other);
  expect(others().map((x) => openRow(r, x).name), `no copy from the other device while its history read fails (${why}): ${r.server.trailOf(OTHER_DEVICE).join(" ")}`).toEqual([]);
  expect(r.server.items.get(r.itemId)!.conflict, `the mark stays for a later pull (${why}): ${r.server.trail.join(" ")}`).toBe(true);
  expect(r.server.trailOf(OTHER_DEVICE).some((e) => e.startsWith(`refused-versions:${r.itemId}:`)), `the other device asked for the item's history (${why}): ${r.server.trailOf(OTHER_DEVICE).join(" ")}`).toBe(true);
  expectOtherSaysNothing(r, `${why}, while its read fails`);
  await settleOne(r.other, 2);
  expect(others().length === 0 && r.server.items.get(r.itemId)!.conflict, `still no copy and still marked at later pulls (${why}): ${r.server.trail.join(" ")}`).toBe(true);
  expectOtherSaysNothing(r, `${why}, at later pulls`);

  r.server.historyFault = null;
  r.server.historyUnreachable = false;
  await settleOne(r.other);
  const copyId = copyIdOfRace(r);
  expectHoldsTheDisplacedVersion(r, r.server.items.get(copyId), `${why}, then served: a later pull builds the copy from the history`);
  const theirs = r.server.trailOf(OTHER_DEVICE);
  const read = theirs.lastIndexOf(`versions:${r.itemId}`);
  expect(read >= 0 && read < theirs.indexOf(`put:${copyId}:applied`), `read from the history, then put (${why}): ${theirs.join(" ")}`).toBe(true);
  expectOtherSaysNothing(r, `${why}, once its copy landed`);

  r.server.faultyOn.clear();
  await settleBoth(r);
  expectOneCopyOfTheDisplacedVersion(r, why);
  expectOtherSaysNothing(r, why);
  expectThisDeviceSaysNothingFalse(r, why);
}

describe("a history read of the other device that fails makes no copy and leaves the mark for a later pull", () => {
  // PROVES: a history read answered 503 or 404, or with no answer at all, makes no copy and leaves the mark, saying
  // nothing; a later pull with the history served builds the copy from it, with each file; the end is one copy of the
  // displaced version. The server answers this read 200, or 403 where the caller may not read the item, never 404: a
  // 404, like no answer, a 5xx or a 403, is a read that failed. Only a 200 whose list lacks the displaced version says
  // the version is no longer kept.
  // RED TODAY: the road for a marked row reads no history: it copies the marked value at once: "no copy from the other
  // device while its history read fails" fails.
  // GREEN WITH: the road for a marked row reading the history first, and making no copy and leaving the mark when that
  // read gets a fault, a 404 or no answer.
  for (const fault of ["503", "404", "no answer"] as const) {
    it(`answered ${fault}`, async () => {
      await historyReadFails(fault);
    }, LIMIT);
  }
});

// The other device gives up its copy [way] while this device's copy waits (its read of the receipt answered 503, on this
// device only): over four of the other device's syncs it says nothing and leaves nothing under the copy id. Then this
// device's fault is over (what made the other device give up stays), and this device's copy lands with its files.
async function otherDeviceGivesUp(way: "its copy put refused for good" | "a file that does not open there"): Promise<void> {
  const r = await playRace((f, itemId, passport, receipt) => {
    f.server.faultyOn.set(`${THIS_DEVICE}|${receipt.id}`, 503);
    if (way === "its copy put refused for good") {
      f.server.refuseRowOn = (device: string, m: Mutation) => (device === OTHER_DEVICE && m.op === "put" && m.itemId !== itemId && m.baseItemRev === 0 ? "item_attachment_quota" : null);
    } else {
      f.server.garbledOn.add(`${OTHER_DEVICE}|${passport.id}`);
    }
  });
  const why = `the other device gives up: ${way}`;
  for (let n = 1; n <= OTHER_SYNCS; n++) {
    await settleOne(r.other);
    expectOtherSaysNothing(r, `${why}, at its sync ${n}`);
  }
  const copyId = copyIdOfRace(r);
  expect(r.server.items.get(copyId), `the other device leaves nothing under the copy id (${why}): ${r.server.trailOf(OTHER_DEVICE).join(" ")}`).toBeUndefined();
  expect(copyPutsTaken(r, OTHER_DEVICE), `no put of the other device under the copy id was taken (${why})`).toEqual([]);

  r.server.faultyOn.delete(`${THIS_DEVICE}|${r.receipt.id}`);
  await settleBoth(r);
  expectOneCopyOfTheDisplacedVersion(r, why, false);
  expect(copyPutsTaken(r, THIS_DEVICE).map((p) => p.status), `the copy is this device's, put once (${why}): ${r.server.trailOf(THIS_DEVICE).join(" ")}`).toEqual(["applied"]);
  expectOtherSaysNothing(r, why);
  expectThisDeviceSaysNothingFalse(r, why);
}

describe("the other device giving up leaves nothing under the copy id and says nothing; this device's copy lands", () => {
  // PROVES: the other device's copy put refused for good (its row rejected item_attachment_quota, the code every engine
  // gives a copy up for, on that device only) gives its copy up saying nothing and leaving nothing under the copy id, and
  // this device's copy still lands with its files.
  // RED TODAY: the other device's copy of the marked value waits on the refusal and says so ("conflict-copy-waits" on the
  // other device): "the other device does not say a copy waits" fails at its first sync.
  // GREEN WITH: a copy job of the road for a marked row that gives up on a refusal for good and raises no notice in any
  // state.
  it("its copy put refused for good", async () => {
    await otherDeviceGivesUp("its copy put refused for good");
  }, LIMIT);

  // PROVES: a file of the displaced version that does not open on the other device (the passport served to it with one
  // byte changed) gives the other device's copy up, saying nothing, leaving nothing under the copy id, and this device's
  // copy still lands with its files.
  // RED TODAY: the other device's copy of the marked value waits on the file that does not open and says the copy waits:
  // "the other device does not say a copy waits" fails at its first sync.
  // GREEN WITH: a copy job of the road for a marked row that gives up on a file that does not open there, leaving nothing
  // and raising no notice.
  it("a file that does not open there", async () => {
    await otherDeviceGivesUp("a file that does not open there");
  }, LIMIT);
});

// This device's put of its copy lands and its answer is lost; with [restart], its next pull gets no answer either and the
// browser reloads before it syncs again. Then both devices sync: nothing of this device's is applied twice, the copy holds
// the first put's version, and the end is one copy of the displaced version with each of its files.
async function lostAnswer(restart: boolean): Promise<void> {
  const lost = { done: false };
  const r = await playRace((f, itemId) => loseTheAnswerToThisDevicesCopyPut(f, itemId, restart, lost));
  const why = restart ? "the answer to this device's put of its copy lost, then a reload before any pull" : "the answer to this device's put of its copy lost";
  expect(lost.done, `rig: the answer to this device's put of the copy was lost: ${r.server.trail.join(" ")}`).toBe(true);
  const copyId = copyIdOfRace(r);
  const firstPut = r.server.items.get(copyId);
  expect(firstPut, `rig: this device's put of the copy landed: ${r.server.trail.join(" ")}`).toBeDefined();
  if (restart) {
    r.server.offlineDevices.clear();
    r.bob = await reopenBob(r);
  }
  await settleBoth(r);
  expect(copyPutsTaken(r, THIS_DEVICE), `nothing of this device's copy applied twice: a put of it sent again under the job's one mutation id is answered from the server's journal (${why}): ${r.server.trailOf(THIS_DEVICE).join(" ")}`).toHaveLength(1);
  expect(r.server.items.get(copyId)?.blob, `the copy holds the first put's version (${why})`).toBe(firstPut!.blob);
  expectOneCopyOfTheDisplacedVersion(r, why);
  expectThisDeviceSaysNothingFalse(r, why);
  expectOtherSaysNothing(r, why);
}

describe("a lost answer to this device's put of its copy applies nothing twice", () => {
  // PROVES: the answer to this device's put of its copy lost (the put landed): nothing is applied twice. Its next run ends
  // on the answer to its own put, sent again under the copy job's one mutation id and answered from the server's journal
  // (or on the pull that brings the copy); the copy holds the first put's version.
  // TODAY: green; it must stay green.
  it("in the same session", async () => {
    await lostAnswer(false);
  }, LIMIT);

  // PROVES: the same across a reload before any pull: the copy job and its one mutation id are kept at rest, and the run
  // after the reload applies nothing a second time.
  // TODAY: green (the job's put goes under a mutation id derived from the copy id, which the server's journal answers);
  // it must stay green.
  it("across a reload before any pull", async () => {
    await lostAnswer(true);
  }, LIMIT);

  // PROVES: an applied put of this device's copy whose answer was lost, then an ordinary edit of the copy on the other
  // device: this device's next run leaves the edit standing. This device's put lands, its answer is lost, and its next pull
  // gets no answer either; the other device pulls the copy and saves an edit of it (its notes); then this device syncs
  // again: the copy still holds the edit as saved, nothing of this device's copy is applied a second time, and the vault
  // holds the item and that one copy, nothing marked.
  // TODAY: green (the put sent again under the job's one mutation id is answered from the journal); it must stay green.
  it("then an edit of the copy on the other device: this device's next run leaves the edit standing", async () => {
    const lost = { done: false };
    const r = await playRace((f, itemId) => loseTheAnswerToThisDevicesCopyPut(f, itemId, true, lost));
    const why = "the answer to this device's put of its copy lost, then an edit of the copy on the other device";
    expect(lost.done, `rig: the answer to this device's put of the copy was lost: ${r.server.trail.join(" ")}`).toBe(true);
    const copyId = copyIdOfRace(r);
    expect(r.server.items.get(copyId), `rig: this device's put of the copy landed: ${r.server.trail.join(" ")}`).toBeDefined();
    await settleOne(r.other);
    await openAskGrace(r.other.store);
    const held = r.other.store.openItem(copyId);
    expect(held, `rig: the other device holds the copy: ${r.server.trailOf(OTHER_DEVICE).join(" ")}`).toBeDefined();
    await r.other.store.save(copyId, { ...held!.doc, notes: EDITED }, [], undefined, r.vaultId).catch(() => undefined);
    const editedRow = r.server.items.get(copyId)!;
    expect(openRow(r, editedRow).notes, `rig: the edit landed: ${r.server.trailOf(OTHER_DEVICE).join(" ")}`).toBe(EDITED);

    r.server.offlineDevices.clear();
    await settleBoth(r);
    const now = r.server.items.get(copyId)!;
    expect(openRow(r, now).notes, `the edit on the other device stands (${why}): ${r.server.trail.join(" ")}`).toBe(EDITED);
    expect(now.blob, `the copy holds the edit as it was saved, nothing put over it (${why})`).toBe(editedRow.blob);
    expect(copyPutsTaken(r, THIS_DEVICE), `nothing of this device's copy applied twice (${why}): ${r.server.trailOf(THIS_DEVICE).join(" ")}`).toHaveLength(1);
    expect(new Set(liveRows(r).map((x) => x.itemId)), `the vault holds the item and the one copy (${why})`).toEqual(new Set([r.itemId, copyId]));
    expect(now.conflict, `the copy is not marked (${why}): ${r.server.trail.join(" ")}`).toBe(false);
    expect(r.server.items.get(r.itemId)!.conflict, `the item's mark is cleared (${why}): ${r.server.trail.join(" ")}`).toBe(false);
    expectWinnerStands(r, why);
    expectOtherSaysNothing(r, why);
  }, LIMIT);
});

describe("the other device's uploads never make this device's uploads fail", () => {
  // PROVES: with the other device's copy landing while this device's copy reads its files, no upload of this device's is
  // refused (as taken, or otherwise), each of its files goes up, and the two devices upload under ids of their own.
  // RED TODAY: the other device uploads the file the two versions share under the id this device's copy derives for it,
  // with other bytes: this device's upload of it is refused attachment_id_taken: "no upload of this device's is refused"
  // fails.
  // GREEN WITH: the road for a marked row uploading under fresh ids, never this device's derived ones.
  it("no upload of this device's is refused, and the two devices upload under ids of their own", async () => {
    let ran = (): boolean => false;
    const r = await playRace((f, _itemId, _passport, receipt) => {
      ran = otherSyncsWhileThisCopyReads(f, receipt.id);
    });
    const why = "the other device's copy lands while this device's copy reads its files";
    expect(ran(), `rig: the other device synced while this device's copy was reading its files: ${r.server.trail.join(" ")}`).toBe(true);
    await settleBoth(r);
    const mine = r.server.trailOf(THIS_DEVICE);
    expect(mine.filter((e) => e.startsWith("refused-upload:")), `no upload of this device's is refused, as taken or otherwise (${why})`).toEqual([]);
    const ours = new Set(uploadsForTheCopy(r, THIS_DEVICE));
    const theirs = new Set(uploadsForTheCopy(r, OTHER_DEVICE));
    expect(ours.size, `each file of this device's copy went up (${why}): ${mine.join(" ")}`).toBe(2);
    expect([...ours].filter((id) => theirs.has(id)), `the two devices upload under ids of their own (${why})`).toEqual([]);
  }, LIMIT);
});

// ---- controls: green today; a red control means the rig is wrong ----

describe("the rig", () => {
  it("rig: Bob's second device holds the vault and its file, and the server tells the two devices apart", async () => {
    const f = await raceFamily();
    const passport = refFor(PASSPORT);
    await f.alice.store.save(null, { ...BASE_DOC, attachments: [passport] }, [{ id: passport.id, data: PASSPORT.bytes() }], undefined, f.vaultId);
    const itemId = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
    await f.bob.store.sync();
    await f.other.store.sync();
    const held = f.other.store.get(itemId);
    expect(held?.doc.name, "the second device holds the item of the shared vault").toBe(BASE_DOC.name);
    await openAskGrace(f.other.store);
    await openAskGrace(f.bob.store);
    expect(await f.other.store.downloadAttachment(held!, passport), "and its file opens there").toEqual(PASSPORT.bytes());
    const mineHeld = f.bob.store.get(itemId)!;

    f.server.faultyOn.set(`${OTHER_DEVICE}|${passport.id}`, 503);
    await expect(f.other.store.downloadAttachment(held!, passport), "a fault set for the other device: 503 there").rejects.toMatchObject({ status: 503 });
    expect(await f.bob.store.downloadAttachment(mineHeld, passport), "and nothing here").toEqual(PASSPORT.bytes());
    f.server.faultyOn.clear();

    f.server.garbledOn.add(`${OTHER_DEVICE}|${passport.id}`);
    await expect(f.other.store.downloadAttachment(held!, passport), "a body garbled for the other device does not open there").rejects.toBeDefined();
    expect(await f.bob.store.downloadAttachment(mineHeld, passport), "and still opens here").toEqual(PASSPORT.bytes());
    f.server.garbledOn.clear();
    expect(f.server.trailOf(OTHER_DEVICE)).toContain(`garbled-download:${passport.id}`);
    expect(f.server.trailOf(THIS_DEVICE)).toContain(`download:${passport.id}`);

    // The journal is each device's: the same mutation id from two devices is two rows; sent again by one device, it is
    // answered from that device's journal and applies nothing.
    f.server.nextDevice = OTHER_DEVICE;
    const theirs = f.server.wireFor(BOB);
    const mine = f.server.wireFor(BOB);
    const mutationId = crypto.randomUUID();
    const row = (id: string): Mutation => ({ mutationId, op: "put", itemId: id, vaultId: f.vaultId, baseItemRev: 0, item: { formatVersion: 1, attachmentIds: [], blob: "AA" } });
    const x = crypto.randomUUID();
    const y = crypto.randomUUID();
    expect((await mine.pushMutations([row(x)])).results[0]?.status, "a new row: applied").toBe("applied");
    const revOfX = f.server.items.get(x)!.rev;
    expect((await theirs.pushMutations([row(y)])).results[0]?.status, "the same mutation id from the other device: a row of its own, applied").toBe("applied");
    expect(f.server.items.has(y), "and stored").toBe(true);
    expect((await mine.pushMutations([row(x)])).results[0]?.status, "sent again by the same device: the first answer").toBe("applied");
    expect(f.server.items.get(x)!.rev, "and nothing applied again").toBe(revOfX);
    expect(f.server.trailOf(THIS_DEVICE)).toContain(`replayed:put:${x}:applied`);

    f.server.loseAnswerOf = (device) => device === OTHER_DEVICE;
    const z = crypto.randomUUID();
    await expect(theirs.pushMutations([{ ...row(z), mutationId: crypto.randomUUID() }]), "a push of the other device answered with nothing").rejects.toBeInstanceOf(TypeError);
    expect(f.server.items.has(z), "and still applied").toBe(true);
    f.server.loseAnswerOf = null;

    f.server.offlineDevices.add(OTHER_DEVICE);
    await expect(theirs.sync(0), "a device set offline gets no answer").rejects.toBeInstanceOf(TypeError);
    await expect(mine.sync(0), "the other gets its answer").resolves.toBeDefined();
    f.server.offlineDevices.clear();
  }, LIMIT);

  it("rig: the server keeps each item's history and answers its read as set", async () => {
    const f = await raceFamily();
    await f.alice.store.save(null, { ...BASE_DOC }, [], undefined, f.vaultId);
    const itemId = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
    const baseRev = f.server.items.get(itemId)!.rev;
    await f.alice.store.save(itemId, { ...LOSING_DOC }, [], undefined, f.vaultId);
    const wire = f.server.wireFor(BOB);
    const read = await wire.itemVersions(itemId);
    expect(read.versions.map((v) => v.rev), "the replaced version is kept, newest first").toEqual([baseRev]);
    expect(openRow(f, { ...f.server.items.get(itemId)!, rev: baseRev, blob: read.versions[0]!.blob }).name, "and opens").toBe(BASE_DOC.name);
    f.server.historyNotKept.add(itemId);
    expect((await wire.itemVersions(itemId)).versions, "a history no longer kept answers no versions").toEqual([]);
    f.server.historyNotKept.clear();
    f.server.historyFault = 503;
    await expect(wire.itemVersions(itemId), "a fault: 503").rejects.toMatchObject({ status: 503 });
    f.server.historyFault = null;
    f.server.historyUnreachable = true;
    await expect(wire.itemVersions(itemId), "no answer: a failed fetch").rejects.toBeInstanceOf(TypeError);
    f.server.historyUnreachable = false;
    expect(f.server.trailOf(THIS_DEVICE).slice(-4), "each read recorded as answered").toEqual([`versions:${itemId}`, `versions:${itemId}`, `refused-versions:${itemId}:503`, `refused-versions:${itemId}:offline`]);
  }, LIMIT);
});
