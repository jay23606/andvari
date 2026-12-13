// A backup sealed again, because a vault went while it was sealed, keeps every attached file's exact bytes: the
// downloaded file is opened, and each file part's bytes, length and SHA-256 are what the server holds. One seal, two
// seals and the most seals the panel runs, each with the two files of the world (one of more than one chunk).
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BACKUP_NOT_MADE_CHANGED } from "./copy";
import { closePage } from "./dom.testkit";
import * as Seam from "./backupreseal.seam.testkit";
import { resetSealing, sealing } from "./backupreseal.hook.testkit";
import { backUp, fileNames, panelWithFiles, partsAgainstServer, vaultGoes, world } from "./backupreseal.rig.testkit";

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

/** One spare shared vault per seal a removal makes the panel run again. */
const spares = (n: number): string[] => Array.from({ length: n }, (_, i) => `Spare ${i + 1}`);

describe("a backup sealed again keeps every attached file's bytes", () => {
  it("control: the panel seals at least twice before it gives up", () => {
    expect(Seam.MOST_SEALS).toBeGreaterThanOrEqual(2);
  });

  it("control: one seal, and every file part is what the server holds", async () => {
    const w = await world();
    await panelWithFiles(w);
    const written = await backUp(w);
    expect({ files: written.length, seals: sealing.seals }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, seals: 1 });
    expect(await partsAgainstServer(w, written[0]!)).toEqual({ inFile: fileNames(w, "Passport scan", "Shed code"), differ: [] });
    await w.f.screen.unmount();
  }, 180_000);

  it("two seals: a vault went during the first, and every file part is still what the server holds", async () => {
    const w = await world({ spare: spares(1) });
    await panelWithFiles(w);
    sealing.atStart = [vaultGoes(w, "Spare 1")];
    const written = await backUp(w);
    expect({ files: written.length, seals: sealing.seals }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, seals: 2 });
    expect(await partsAgainstServer(w, written[0]!)).toEqual({ inFile: fileNames(w, "Passport scan", "Shed code"), differ: [] });
    await w.f.screen.unmount();
  }, 180_000);

  it("the most seals: a vault went during each seal but the last, and every file part is still what the server holds", async () => {
    const n = Seam.MOST_SEALS;
    const w = await world({ spare: spares(n - 1) });
    await panelWithFiles(w);
    sealing.atStart = spares(n - 1).map((name) => vaultGoes(w, name));
    const written = await backUp(w);
    expect({ files: written.length, seals: sealing.seals }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, seals: n });
    expect(await partsAgainstServer(w, written[0]!)).toEqual({ inFile: fileNames(w, "Passport scan", "Shed code"), differ: [] });
    await w.f.screen.unmount();
  }, 300_000);

  it("control: a vault went during each of the most seals, so no file is written and the panel says so", async () => {
    const n = Seam.MOST_SEALS;
    const w = await world({ spare: spares(n) });
    await panelWithFiles(w);
    sealing.atStart = spares(n).map((name) => vaultGoes(w, name));
    const written = await backUp(w);
    expect({ files: written.length, said: w.f.screen.text().includes(BACKUP_NOT_MADE_CHANGED), seals: sealing.seals }).toEqual({ files: 0, said: true, seals: n });
    await w.f.screen.unmount();
  }, 300_000);
});
