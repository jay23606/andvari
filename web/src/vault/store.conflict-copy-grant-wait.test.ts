// A conflict copy refused by an answer that can mean this account lost the vault (its put answered 403 no_write_grant,
// or its row denied) is never given up at that answer: it is said to wait, as any waiting copy is, until a pull that
// started after the refusal has shown the vault; a run after that pull gives it up once, in the form the vault takes
// (still granted here: the form that points to the item's history).
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { fileBodiesKept, givenUpLine, linesSaid, toldCopyWaits, versionsKept } from "./conflictCopyFilesSeam";
import { BASE_DOC, carriesLosingText, expectWinnerKept, isNewItemPut, playConflict, settle } from "./conflictfiles.testkit";

beforeAll(async () => {
  await initSodium();
});

describe("a copy refused for its grant is said to wait, then given up once after a later pull", () => {
  for (const refusal of ["push 403 no_write_grant", "row denied"] as const) {
    it(refusal, async () => {
      const p = await playConflict("loser-added-a-file", {
        beforeSave: (f, itemId) => {
          const isCopy = (m: Mutation): boolean => isNewItemPut(f, m, itemId);
          if (refusal === "row denied") f.server.denyRow = (m: Mutation) => isCopy(m);
          else f.server.refusePush = (ms) => (ms.some(isCopy) ? new ApiError(403, "no_write_grant", "no write grant") : null);
        },
      });
      const line = givenUpLine(BASE_DOC.name);
      expect(line, "the given-up line exists in the approved wording").not.toBeNull();
      expect(toldCopyWaits(p.bob, p.vaultId), `said to wait before a pull showed the vault (${refusal})`).toBe(true);
      expect(linesSaid(p.bob, p.vaultId).filter((l) => l === line).length, `nothing given up at the answer (${refusal})`).toBe(0);
      expect((await versionsKept(p.bob)).some(carriesLosingText), `the losing version waits (${refusal})`).toBe(true);

      await settle(p.bob, 2);
      expect((await versionsKept(p.bob)).some(carriesLosingText), `nothing of the copy waits once it is given up (${refusal})`).toBe(false);
      expect((await fileBodiesKept(p.bob)).length, `no file body of the copy is kept (${refusal})`).toBe(0);
      expect(toldCopyWaits(p.bob, p.vaultId), `no copy is said to wait once it is given up (${refusal})`).toBe(false);
      const said = linesSaid(p.bob, p.vaultId);
      expect(said.filter((l) => l === line).length, `given up once, in the form for a vault still granted (${refusal}): ${JSON.stringify(said)}`).toBe(1);
      expectWinnerKept(p, refusal);
    });
  }
});
