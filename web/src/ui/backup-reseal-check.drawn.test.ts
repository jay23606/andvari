// The check the panel runs before it says a backup was saved catches a wrong file part: when the bytes sealed for any
// file differ in length or SHA-256 from what was fetched (a buffer of zeros of the same length included), no file is
// written and the panel says no backup was made. The wrong bytes are handed to the real sealer by the hook, in place of
// the buffer the panel handed it; the panel, its sealer and its check are the product's, unchanged. The honest seal
// comes first, through the same hook and the same check.
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { closePage } from "./dom.testkit";
import * as Seam from "./backupreseal.seam.testkit";
import { resetSealing, sealing } from "./backupreseal.hook.testkit";
import { backUp, fileNames, panelWithFiles, partsAgainstServer, vaultGoes, type World, world } from "./backupreseal.rig.testkit";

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

/** A wrong buffer made from the panel's own, and which of the seal's files it takes the place of. */
interface Wrong {
  name: string;
  file: number;
  make: (b: Uint8Array) => Uint8Array;
}

const WRONG: Wrong[] = [
  { name: "zeros of the same length", file: 0, make: (b) => new Uint8Array(b.length) },
  { name: "zeros of the same length", file: 1, make: (b) => new Uint8Array(b.length) },
  {
    name: "one bit changed in the middle",
    file: 0,
    make: (b) => {
      const d = b.slice();
      const i = d.length >> 1;
      d[i] = d[i]! ^ 1;
      return d;
    },
  },
  { name: "one byte short", file: 1, make: (b) => b.slice(0, b.length - 1) },
  {
    name: "one byte more",
    file: 0,
    make: (b) => {
      const d = new Uint8Array(b.length + 1);
      d.set(b);
      d[b.length] = 7;
      return d;
    },
  },
];

/** What the panel shows and wrote after a run. */
const outcome = (w: World, written: Blob[]) => ({
  files: written.length,
  made: Seam.madeShown(w.f.screen.text()),
  notMade: Seam.notMadeShown(w.f.screen.text()),
});

/** How many buffers the hook swapped for wrong ones, and in which seals. */
const swapped = () => sealing.handed.filter((h) => h.sealed !== h.given).map((h) => `seal ${h.seal} file ${h.index}`);

describe("the check before a backup is said to be saved catches a wrong file part", () => {
  it("control: an honest seal through the same hook passes the same check, and the file is written", async () => {
    const w = await world();
    await panelWithFiles(w);
    sealing.damage = () => null;
    const written = await backUp(w);
    expect({ ...outcome(w, written), seals: sealing.seals, handed: sealing.handed.length, swapped: swapped() }, w.f.screen.text().slice(0, 600)).toEqual({
      files: 1,
      made: true,
      notMade: false,
      seals: 1,
      handed: 2,
      swapped: [],
    });
    expect(await partsAgainstServer(w, written[0]!)).toEqual({ inFile: fileNames(w, "Passport scan", "Shed code"), differ: [] });
    await w.f.screen.unmount();
  }, 180_000);

  for (const wrong of WRONG) {
    it(`${wrong.name} for file ${wrong.file} of the seal: no file is written, and the panel says no backup was made`, async () => {
      const w = await world();
      await panelWithFiles(w);
      sealing.damage = (seal, index, b) => (seal === 1 && index === wrong.file ? wrong.make(b) : null);
      const written = await backUp(w);
      // The rig did what it says: one wrong buffer, sealed in the first seal.
      expect(swapped(), "the wrong buffers the sealer was handed").toEqual([`seal 1 file ${wrong.file}`]);
      expect(outcome(w, written), w.f.screen.text().slice(0, 600)).toEqual({ files: 0, made: false, notMade: true });
      await w.f.screen.unmount();
    }, 180_000);
  }

  it("zeros for a file of the second seal (a vault went during the first): no file is written, and the panel says so", async () => {
    const w = await world({ spare: ["Spare 1"] });
    await panelWithFiles(w);
    sealing.atStart = [vaultGoes(w, "Spare 1")];
    sealing.damage = (seal, index, b) => (seal === 2 && index === 1 ? new Uint8Array(b.length) : null);
    const written = await backUp(w);
    expect({ seals: sealing.seals, swapped: swapped() }, "the rig's two seals").toEqual({ seals: 2, swapped: ["seal 2 file 1"] });
    expect(outcome(w, written), w.f.screen.text().slice(0, 600)).toEqual({ files: 0, made: false, notMade: true });
    await w.f.screen.unmount();
  }, 180_000);
});
