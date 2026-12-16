// A conflict copy's own put row answered "rejected" gives the copy up once, for every reason except quota_exceeded (it
// waits for room) and unknown_attachment (its files go up once more first): a reason this build does not know, or one
// that can never pass such as item_purged, never leaves the copy waiting for ever.
import { beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { fileBodiesKept, givenUpLine, linesSaid, toldCopyWaits, versionsKept } from "./conflictCopyFilesSeam";
import { BASE_DOC, carriesLosingText, expectWinnerKept, isNewItemPut, liveRows, playConflict, settle } from "./conflictfiles.testkit";

beforeAll(async () => {
  await initSodium();
});

describe("a copy put row rejected for any reason but quota_exceeded or unknown_attachment is given up once", () => {
  for (const reason of ["item_purged", "a_reason_this_build_does_not_know"]) {
    it(reason, async () => {
      const p = await playConflict("loser-added-a-file", {
        beforeSave: (f, itemId) => {
          f.server.refuseRowFor = (m) => (isNewItemPut(f, m, itemId) ? reason : null);
        },
      });
      const t = p.server.trail;
      await settle(p.bob, 3);
      const puts = t.filter((e) => e.startsWith("put:") && !e.startsWith(`put:${p.itemId}:`));
      expect(puts.length, `the copy is put once and given up at that answer (${reason}): ${t.join(" ")}`).toBe(1);
      expect((await versionsKept(p.bob)).some(carriesLosingText), `nothing of the copy waits once it is given up (${reason})`).toBe(false);
      expect((await fileBodiesKept(p.bob)).length, `no file body of the copy is kept (${reason})`).toBe(0);
      expect(toldCopyWaits(p.bob, p.vaultId), `no copy is said to wait (${reason})`).toBe(false);
      const line = givenUpLine(BASE_DOC.name);
      expect(line, "the given-up line exists in the approved wording").not.toBeNull();
      const said = linesSaid(p.bob, p.vaultId);
      expect(said.filter((l) => l === line).length, `the person is told once that the copy could not be saved (${reason}): ${JSON.stringify(said)}`).toBe(1);
      expect(liveRows(p).filter((r) => r.itemId !== p.itemId), `nothing landed in the copy's place (${reason})`).toEqual([]);
      expectWinnerKept(p, reason);
    });
  }
});
