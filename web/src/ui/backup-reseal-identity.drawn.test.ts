// A guard: across all the seals of one backup, the sealer is never handed the same buffer twice (the same object, or a
// view over the same bytes of one buffer). The sealer zeroes each buffer it seals, so a buffer handed again is sealed as
// zeros. The hook records each buffer the panel hands; the guard's own scan is tried first on planted records.
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { closePage } from "./dom.testkit";
import * as Seam from "./backupreseal.seam.testkit";
import { resetSealing, sealing } from "./backupreseal.hook.testkit";
import { backUp, panelWithFiles, vaultGoes, world } from "./backupreseal.rig.testkit";

vi.mock("../export/export", async (importOriginal) => {
  const orig = await importOriginal<typeof import("../export/export")>();
  const { mockedExport } = await import("./backupreseal.hook.testkit");
  return mockedExport(orig);
});

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});
beforeEach(() => {
  resetSealing();
});

interface Handed {
  seal: number;
  index: number;
  bytes: Uint8Array;
}

/** Do [a] and [b] hold any byte of the same memory: the same object, or views over overlapping bytes of one buffer? */
function shareMemory(a: Uint8Array, b: Uint8Array): boolean {
  if (a === b) return true;
  if (a.buffer !== b.buffer || a.byteLength === 0 || b.byteLength === 0) return false;
  return a.byteOffset < b.byteOffset + b.byteLength && b.byteOffset < a.byteOffset + a.byteLength;
}

/** Every two handings whose buffers share memory, each named by its seal and its file's place in that seal. */
function handedTwice(handed: readonly Handed[]): string[] {
  const out: string[] = [];
  for (let i = 0; i < handed.length; i++) {
    for (let j = i + 1; j < handed.length; j++) {
      const a = handed[i]!;
      const b = handed[j]!;
      if (shareMemory(a.bytes, b.bytes)) out.push(`seal ${a.seal} file ${a.index} and seal ${b.seal} file ${b.index}`);
    }
  }
  return out;
}

/** The buffers the panel handed the sealer in this run (before any swap a test asked for). */
const handedNow = (): Handed[] => sealing.handed.map((h) => ({ seal: h.seal, index: h.index, bytes: h.given }));

/** How many buffers each seal was handed, by seal. */
const perSeal = (): Record<number, number> => {
  const out: Record<number, number> = {};
  for (const h of sealing.handed) out[h.seal] = (out[h.seal] ?? 0) + 1;
  return out;
};

describe("the guard's scan, on planted records", () => {
  const bytes = (n: number, fill: number) => new Uint8Array(n).fill(fill);

  it("names the same buffer handed in two seals", () => {
    const one = bytes(16, 3);
    expect(handedTwice([{ seal: 1, index: 0, bytes: one }, { seal: 2, index: 0, bytes: one }])).toEqual(["seal 1 file 0 and seal 2 file 0"]);
  });

  it("names a view over the same bytes as the same buffer", () => {
    const one = bytes(16, 3);
    expect(handedTwice([{ seal: 1, index: 0, bytes: one }, { seal: 2, index: 0, bytes: one.subarray(4, 12) }])).toEqual(["seal 1 file 0 and seal 2 file 0"]);
  });

  it("names the same buffer handed twice in one seal", () => {
    const one = bytes(16, 3);
    expect(handedTwice([{ seal: 1, index: 0, bytes: one }, { seal: 1, index: 1, bytes: one }])).toEqual(["seal 1 file 0 and seal 1 file 1"]);
  });

  it("names nothing for copies with the same bytes", () => {
    const one = bytes(16, 3);
    expect(handedTwice([{ seal: 1, index: 0, bytes: one }, { seal: 2, index: 0, bytes: one.slice() }])).toEqual([]);
  });

  it("names nothing for views over separate bytes of one buffer", () => {
    const one = bytes(16, 3);
    expect(handedTwice([{ seal: 1, index: 0, bytes: one.subarray(0, 8) }, { seal: 2, index: 0, bytes: one.subarray(8, 16) }])).toEqual([]);
  });
});

describe("the sealer is never handed the same buffer twice", () => {
  it("across two seals (a vault went during the first)", async () => {
    const w = await world({ spare: ["Spare 1"] });
    await panelWithFiles(w);
    sealing.atStart = [vaultGoes(w, "Spare 1")];
    const written = await backUp(w);
    // Both seals were handed both files (the rig reached the sealer each time).
    expect({ files: written.length, perSeal: perSeal() }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, perSeal: { 1: 2, 2: 2 } });
    expect(handedTwice(handedNow()), "buffers handed to the sealer more than once").toEqual([]);
    await w.f.screen.unmount();
  }, 180_000);

  it("across the most seals (a vault went during each seal but the last)", async () => {
    const n = Seam.MOST_SEALS;
    const names = Array.from({ length: n - 1 }, (_, i) => `Spare ${i + 1}`);
    const w = await world({ spare: names });
    await panelWithFiles(w);
    sealing.atStart = names.map((name) => vaultGoes(w, name));
    const written = await backUp(w);
    const expected: Record<number, number> = {};
    for (let s = 1; s <= n; s++) expected[s] = 2;
    expect({ files: written.length, perSeal: perSeal() }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, perSeal: expected });
    expect(handedTwice(handedNow()), "buffers handed to the sealer more than once").toEqual([]);
    await w.f.screen.unmount();
  }, 300_000);
});
