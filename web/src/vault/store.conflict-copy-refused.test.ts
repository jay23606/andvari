// A conflict copy the server does not take: its put refused for the owner's room or for its files, its file upload
// refused, a server fault, or no answer at all, over the real VaultStore against the fake server of
// conflictfiles.testkit.ts. Spec 03 section 5: a conflicting write is never rejected and dropped. So while the refusal is
// one that can pass, until the copy has landed the conflict mark stays on the item, the losing version stays in the
// browser (waiting in the kept queue, or held), nothing lands in the copy's place (not the losing text without its files,
// not the winning value under the copy's name), and the person is told, by the store's own state
// (conflictCopyFilesSeam.toldCopyWaits). Once a refusal that passes is over, the copy lands with files of its own and only
// then the mark comes off.
//
// The error code decides, not the status. A refusal of the copy's put that the server repeats for as long as the copy is
// sent as it is (item_attachment_quota: the server counts only the files a put names against its per-item ceiling, so a
// copy of a version that already landed with the same files meets it only when that ceiling was lowered; and
// unknown_attachment once the copy's files went up once more and it is answered again) is never waited on: the copy is
// given up once, nothing of it is kept to send again, nothing of it is sent again, and the person is told once, in the
// approved line that says the copy could not be saved and that the change is still in the item's history. Every copy here
// is of a change made elsewhere, which the server keeps in the item's history.
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { fileBodiesKept, givenUpLine, linesSaid, toldCopyWaits, versionsKept } from "./conflictCopyFilesSeam";
import {
  BASE_DOC,
  carriesLosingText,
  type ConflictFamily,
  conflictFamily,
  expectCopyLanded,
  expectWinnerKept,
  holdsPlain,
  isNewItemPut,
  liveRows,
  LOSING_DOC,
  markOverADisplacedVersion,
  openRow,
  ORPHAN_TTL_MS,
  PASSPORT,
  type Played,
  playConflict,
  plainOnServer,
  RECEIPT,
  refFor,
  reopenBob,
  settle,
  type Shape,
  WINNING_DOC,
} from "./conflictfiles.testkit";

beforeAll(async () => {
  await initSodium();
});

type Refusal =
  | "copy put: unknown_attachment"
  | "copy put: item_attachment_quota"
  | "copy put: quota_exceeded"
  | "file upload: 413 quota_exceeded"
  | "file upload: 503"
  | "copy push: 503"
  | "no answer after the conflict";
const REFUSALS: readonly Refusal[] = [
  "copy put: unknown_attachment",
  "copy put: item_attachment_quota",
  "copy put: quota_exceeded",
  "file upload: 413 quota_exceeded",
  "file upload: 503",
  "copy push: 503",
  "no answer after the conflict",
];
/** The refusals that pass on their own (a fault, no answer): the copy must land once they are over. */
const PASSING: readonly Refusal[] = ["file upload: 503", "copy push: 503", "no answer after the conflict"];
/** The refusals the server repeats for as long as the copy is sent as it is: the copy is given up once, never left waiting. */
const FOR_GOOD: readonly Refusal[] = ["copy put: unknown_attachment", "copy put: item_attachment_quota"];
/** The refusals the copy waits out: every other one. */
const WAITS: readonly Refusal[] = REFUSALS.filter((r) => !FOR_GOOD.includes(r));

/** The server refuses the copy of item [itemId] as [refusal] says, and takes everything else. */
function arm(f: ConflictFamily, itemId: string, refusal: Refusal): void {
  const isCopy = (m: Mutation): boolean => isNewItemPut(f, m, itemId);
  const s = f.server;
  switch (refusal) {
    case "copy put: unknown_attachment":
      s.refuseRowFor = (m) => (isCopy(m) ? "unknown_attachment" : null);
      break;
    case "copy put: item_attachment_quota":
      s.refuseRowFor = (m) => (isCopy(m) ? "item_attachment_quota" : null);
      break;
    case "copy put: quota_exceeded":
      s.refuseRowFor = (m) => (isCopy(m) ? "quota_exceeded" : null);
      break;
    case "file upload: 413 quota_exceeded":
      s.refuseUpload = (id) => (id !== itemId ? new ApiError(413, "quota_exceeded", "quota exceeded") : null);
      break;
    case "file upload: 503":
      s.refuseUpload = (id) => (id !== itemId ? new ApiError(503, "unavailable", "unavailable") : null);
      break;
    case "copy push: 503":
      s.refusePush = (ms) => (ms.some(isCopy) ? new ApiError(503, "unavailable", "unavailable") : null);
      break;
    case "no answer after the conflict":
      s.offlineAfterConflict = true;
      break;
  }
}

function lift(f: ConflictFamily): void {
  f.server.refuseRowFor = null;
  f.server.refuseUpload = null;
  f.server.refusePush = null;
  f.server.offlineAfterConflict = false;
  f.server.offline = false;
}

/** While the copy has not landed: the mark stays, nothing stands in its place, the losing version is here, the person is told. */
async function heldAndTold(p: Played, why: string): Promise<void> {
  expect(p.server.items.get(p.itemId)!.conflict, `the mark stays while the copy has not landed (${why})`).toBe(true);
  expect(
    liveRows(p).filter((r) => r.itemId !== p.itemId).map((r) => openRow(p, r).name),
    `nothing landed in the copy's place (${why})`,
  ).toEqual([]);
  expect((await versionsKept(p.bob)).some(carriesLosingText), `the losing version is kept in the browser (${why})`).toBe(true);
  expect(toldCopyWaits(p.bob, p.vaultId), `the person is told the copy waits (${why})`).toBe(true);
  expectWinnerKept(p, why);
}

/** Once the copy is given up: nothing of it is kept to send again (no version, no file body), and nothing says it waits. */
async function givenUp(p: Played, why: string): Promise<void> {
  expect((await versionsKept(p.bob)).some(carriesLosingText), `nothing of the copy waits once it is given up (${why})`).toBe(false);
  expect((await fileBodiesKept(p.bob)).length, `no file body of the copy is kept once it is given up (${why})`).toBe(0);
  expect(toldCopyWaits(p.bob, p.vaultId), `no copy is said to wait once it is given up (${why})`).toBe(false);
}

/** Where the server's trail records a put of the copy (a put of any item but the played one), in order. */
const copyPuts = (p: Played): number[] => p.server.trail.flatMap((e, i) => (e.startsWith("put:") && !e.startsWith(`put:${p.itemId}:`) ? [i] : []));
/** Where the server's trail records an upload bound to the item [copyId], in order. */
const uploadsFor = (p: Played, copyId: string): number[] => p.server.trail.flatMap((e, i) => (e.startsWith("upload:") && e.endsWith(`:${copyId}`) ? [i] : []));

describe("a copy the server does not take keeps the mark and the losing version, and the person is told", () => {
  for (const refusal of WAITS) {
    for (const shape of ["loser-added-a-file", "both-kept-the-same-file"] as Shape[]) {
      it(`${refusal}, ${shape}`, async () => {
        const why = `${refusal}, ${shape}`;
        const p = await playConflict(shape, { beforeSave: (f, itemId) => arm(f, itemId, refusal) });
        await settle(p.bob);
        await heldAndTold(p, why);
        // Syncs go on and the refusal holds: still nothing dropped, nothing in its place, the mark still on.
        await settle(p.bob, 3);
        await heldAndTold(p, `${why}, later`);
      });
    }
  }

  for (const refusal of ["no answer after the conflict"] as Refusal[]) {
    it(`${refusal}, in a browser that keeps no copy at rest (the copy waits in memory)`, async () => {
      const why = `${refusal}, no copy at rest`;
      const p = await playConflict("loser-added-a-file", { durable: false, beforeSave: (f, itemId) => arm(f, itemId, refusal) });
      await settle(p.bob);
      await heldAndTold(p, why);
    });
  }
});

// PROVES: a copy whose put the server refuses for good is given up once. Refused item_attachment_quota, it is put once
// and given up at that answer; refused unknown_attachment, its files go up once more, it is put a second time, and given
// up at the second such answer. Then: nothing stands in the copy's place, the version saved here is kept, nothing of the
// copy is kept in the browser to send again (no version, no file body) and nothing says it waits; later syncs send nothing
// of it (no put, no upload); the person is told once, in the approved line that says the copy could not be saved and that
// the change is still in the item's history (givenUpLine, found among linesSaid); and after the refusal is lifted no copy
// lands: it was given up, not left waiting. Whether the mark comes off at a give-up is not judged here.
//
// RED TODAY: nothing gives a copy up for a refusal of its put. Built to wait, as for a refusal that can pass (the version
// kept, said to wait, and the copy put again at every sync): "nothing of the copy waits once it is given up" fails.
//
// GREEN WITH: the copy's put answered item_attachment_quota, or unknown_attachment after its one re-upload, gives the copy
// up: its job, its kept version and its kept bodies removed together, a notice that linesSaid words as givenUpLine raised
// once, nothing of it sent again.
describe("a copy put refused for good is given up once: said once, nothing of it kept, nothing of it sent again", () => {
  for (const refusal of FOR_GOOD) {
    for (const shape of ["loser-added-a-file", "both-kept-the-same-file"] as Shape[]) {
      it(`${refusal}, ${shape}`, async () => {
        const why = `${refusal}, ${shape}`;
        const p = await playConflict(shape, { beforeSave: (f, itemId) => arm(f, itemId, refusal) });
        const t = p.server.trail;
        await settle(p.bob);
        expect(copyPuts(p).length, `rig: the copy's put was sent and refused (${why}): ${t.join(" ")}`).toBeGreaterThan(0);
        expect(
          liveRows(p).filter((r) => r.itemId !== p.itemId).map((r) => openRow(p, r).name),
          `nothing landed in the copy's place (${why})`,
        ).toEqual([]);
        expectWinnerKept(p, why);
        await givenUp(p, why);

        // Sent as the error code says, then given up at that answer: nothing of it goes up or is put after it.
        const puts = copyPuts(p);
        const copyId = t[puts[0]!]!.split(":")[1]!;
        const ups = uploadsFor(p, copyId);
        if (refusal === "copy put: unknown_attachment") {
          expect(puts.length, `refused unknown_attachment, the copy is put once more after its files go up again, then given up (${why}): ${t.join(" ")}`).toBe(2);
          const again = ups.filter((i) => i > puts[0]!);
          expect(again.length, `each of the copy's files goes up once more, and only once, after the first refusal (${why}): ${t.join(" ")}`).toBe((p.losing.attachments ?? []).length);
          expect(again.every((i) => i < puts[1]!), `the files go up again before the copy's second put (${why}): ${t.join(" ")}`).toBe(true);
        } else {
          expect(puts.length, `refused for good, the copy is put once and given up at that answer (${why}): ${t.join(" ")}`).toBe(1);
          expect(ups.filter((i) => i > puts[0]!), `nothing of the copy goes up after it is given up (${why}): ${t.join(" ")}`).toEqual([]);
        }
        const putsAtGiveUp = puts.length;
        const upsAtGiveUp = ups.length;

        await settle(p.bob, 3);
        expect(copyPuts(p).length, `a copy given up is never put again (${why}): ${t.join(" ")}`).toBe(putsAtGiveUp);
        expect(uploadsFor(p, copyId).length, `nor are its files uploaded again (${why}): ${t.join(" ")}`).toBe(upsAtGiveUp);
        await givenUp(p, `${why}, later`);
        const line = givenUpLine(BASE_DOC.name);
        expect(line, `the given-up line exists in the approved wording (${why})`).not.toBeNull();
        const said = linesSaid(p.bob, p.vaultId);
        expect(said.filter((l) => l === line).length, `the person is told once that the copy could not be saved (${why}): ${JSON.stringify(said)}`).toBe(1);

        lift(p);
        await settle(p.bob);
        expect(copyPuts(p).length, `no put of the copy after the lift: it was given up, not left waiting (${why}): ${t.join(" ")}`).toBe(putsAtGiveUp);
        expect(liveRows(p).filter((r) => r.itemId !== p.itemId), `no copy lands after the lift (${why})`).toEqual([]);
        expectWinnerKept(p, `${why}, after the lift`);
      });
    }
  }
});

describe("once a refusal that passes is over, the copy lands with files of its own and only then the mark comes off", () => {
  for (const refusal of PASSING) {
    for (const shape of ["loser-added-a-file", "both-kept-the-same-file", "winner-removed-a-file"] as Shape[]) {
      it(`${refusal}, ${shape}`, async () => {
        const why = `${refusal}, ${shape}`;
        const p = await playConflict(shape, { beforeSave: (f, itemId) => arm(f, itemId, refusal) });
        await settle(p.bob);
        // Whether the person is told is the describe above's; here what the server holds before and after.
        expect(p.server.items.get(p.itemId)!.conflict, `the mark stays while the copy has not landed (${why})`).toBe(true);
        expect(liveRows(p).filter((r) => r.itemId !== p.itemId), `nothing landed in the copy's place (${why})`).toEqual([]);
        lift(p);
        await settle(p.bob);
        const copy = expectCopyLanded(p, p.losingPlain, true, why);
        expectWinnerKept(p, why);
        expect(p.server.items.get(p.itemId)!.conflict, `the mark is cleared once the copy landed (${why})`).toBe(false);
        const t = p.server.trail;
        expect(t.indexOf(`unmarked:${p.itemId}`), `the mark came off after the copy was applied (${why}): ${t.join(" ")}`).toBeGreaterThan(t.indexOf(`put:${copy.itemId}:applied`));
        expect(t.indexOf(`put:${copy.itemId}:applied`)).toBeGreaterThanOrEqual(0);
      });
    }
  }
});

// A refusal that lasts past the server's sweep. The copy is refused; two days pass on the server's clock and its sweep
// runs, which takes every original file only the losing version named (bound to the item, which no longer names it) and
// every upload made for the copy that never landed. The browser kept the losing version's file bytes at rest, sealed
// (fileBodiesKept: present, and no plaintext in them), and uploads the copy's files from those once the refusal is over:
// the copy lands with every file byte for byte the losing version's, in the same session and after a reload.
describe("a refusal that outlasts the server's sweep loses no file: the copy lands from the bytes the browser kept", () => {
  const LONG: readonly Refusal[] = ["copy put: quota_exceeded", "file upload: 413 quota_exceeded", "copy push: 503"];
  for (const reload of [false, true]) {
    for (const refusal of LONG) {
      for (const shape of ["loser-added-a-file", "winner-removed-a-file"] as Shape[]) {
        it(`${refusal}, ${shape}${reload ? ", after a reload" : ""}`, async () => {
          const why = `${refusal}, ${shape}${reload ? ", after a reload" : ""}`;
          const p = await playConflict(shape, { beforeSave: (f, itemId) => arm(f, itemId, refusal) });
          await settle(p.bob);
          expect(p.server.items.get(p.itemId)!.conflict, `the mark stays while the copy has not landed (${why})`).toBe(true);
          expect(liveRows(p).filter((r) => r.itemId !== p.itemId), `nothing landed in the copy's place (${why})`).toEqual([]);

          const loserOnly = (p.losing.attachments ?? []).filter((l) => !(p.winning.attachments ?? []).some((w) => w.id === l.id));
          expect(loserOnly.length, `this shape has a file only the losing version names (${why})`).toBeGreaterThan(0);
          const kept = await fileBodiesKept(p.bob);
          expect(kept.length, `the losing version's file bytes are kept in the browser while the copy waits (${why})`).toBeGreaterThan(0);
          for (const [name, plain] of p.losingPlain) {
            expect(kept.some((body) => holdsPlain(body, plain)), `${name} is kept sealed, never as plaintext (${why})`).toBe(false);
          }

          p.server.clock += 2 * ORPHAN_TTL_MS;
          const gone = p.server.sweepAsTheServerDoes();
          for (const ref of loserOnly) expect(gone, `${ref.name}: the server's original is swept, so nothing can be read back from it (${why})`).toContain(ref.id);
          expect(liveRows(p).filter((r) => r.itemId !== p.itemId), `still nothing in the copy's place (${why})`).toEqual([]);

          lift(p);
          const bob = reload ? await reopenBob(p) : p.bob;
          await settle(bob, 3);
          const copy = expectCopyLanded(p, p.losingPlain, true, why);
          expectWinnerKept(p, why);
          expect(p.server.items.get(p.itemId)!.conflict, `the mark is cleared once the copy landed (${why})`).toBe(false);
          const t = p.server.trail;
          expect(t.indexOf(`put:${copy.itemId}:applied`)).toBeGreaterThanOrEqual(0);
          expect(t.indexOf(`unmarked:${p.itemId}`), `the mark came off after the copy was applied (${why}): ${t.join(" ")}`).toBeGreaterThan(t.indexOf(`put:${copy.itemId}:applied`));

          // And the copy's own files outlive the next sweep too.
          p.server.clock += 2 * ORPHAN_TTL_MS;
          p.server.sweepAsTheServerDoes();
          for (const ref of openRow(p, p.server.items.get(copy.itemId)!).attachments ?? []) {
            expect(plainOnServer(p, ref), `${ref.name} of the copy is still on the server and opens (${why})`).toEqual(p.losingPlain.get(ref.name));
          }
        });
      }
    }
  }
});

// A flagged row's copy is made by a browser that never held the change it keeps, from the item's history: it says nothing
// of that copy in any state (waiting, landed or given up); the browser whose save displaced the change tells the person.
describe("a flagged row whose copy is refused stays marked, and nothing stands in its place", () => {
  for (const refusal of ["file upload: 413 quota_exceeded", "copy push: 503"] as Refusal[]) {
    it(refusal, async () => {
      const f = await conflictFamily();
      const ref = refFor(PASSPORT);
      await f.alice.store.save(null, { ...WINNING_DOC, attachments: [ref] }, [{ id: ref.id, data: PASSPORT.bytes() }], undefined, f.vaultId);
      const itemId = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
      await settle(f.bob, 1);
      const kinds = (): string[] => f.bob.store.notices().filter((n) => n.vaultId === f.vaultId).map((n) => n.kind);
      const kindsBefore = kinds();
      // Alice's change (with a file of its own), which Bob never pulls, displaced by another device's put that won and
      // never made the copy: the row marked, Alice's change kept in the item's history.
      const receipt = refFor(RECEIPT);
      await markOverADisplacedVersion(f, itemId, { ...LOSING_DOC, attachments: [ref, receipt] }, [{ id: receipt.id, data: RECEIPT.bytes() }]);
      arm(f, itemId, refusal);
      await settle(f.bob, 3);
      expect(f.server.items.get(itemId)!.conflict, `the mark stays while the copy has not landed (${refusal})`).toBe(true);
      expect(liveRows(f).filter((r) => r.itemId !== itemId), `nothing landed in the copy's place (${refusal})`).toEqual([]);
      expect(toldCopyWaits(f.bob, f.vaultId), `nothing says the copy waits: a flagged row's copy says nothing (${refusal})`).toBe(false);
      expect(linesSaid(f.bob, f.vaultId), `no line about the copy (${refusal})`).toEqual([]);
      expect(kinds(), `no notice for the vault that was not there before (${refusal})`).toEqual(kindsBefore);
      expect(f.server.attachments.has(ref.id), "the item's file is untouched").toBe(true);
    });
  }
});
