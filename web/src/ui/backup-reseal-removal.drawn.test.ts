// A vault, and separately an item, goes while the backup's first seal runs (the removal carried out by bob's own real
// sync, as the removal tests carry it out). The file the panel then makes opens, lists only what is left, and every
// attached file left in it holds exactly the bytes the server holds.
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { closePage } from "./dom.testkit";
import { resetSealing, sealing } from "./backupreseal.hook.testkit";
import { backUp, fileNames, itemGoes, listedIn, panelWithFiles, partsAgainstServer, vaultGoes, world } from "./backupreseal.rig.testkit";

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

describe("a removal while the backup's first seal runs", () => {
  it("a vault goes: the file made lists only what is left, and every file left in it is what the server holds", async () => {
    // "Two" holds an item without a file and one with "Two.txt".
    const w = await world({ spare: ["Two"], withFile: ["Two"] });
    await panelWithFiles(w);
    sealing.atStart = [vaultGoes(w, "Two")];
    const written = await backUp(w);
    expect({ files: written.length, seals: sealing.seals }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, seals: 2 });
    expect(await listedIn(written[0]!)).toEqual({
      items: ["Garden gate", "Passport scan", "Shed code", "bank"].sort(),
      vaults: [w.personal, w.f.old].sort(),
      files: fileNames(w, "Passport scan", "Shed code"),
    });
    expect(await partsAgainstServer(w, written[0]!)).toEqual({ inFile: fileNames(w, "Passport scan", "Shed code"), differ: [] });
    await w.f.screen.unmount();
  }, 180_000);

  it("an item goes: the file made lists only what is left, and every file left in it is what the server holds", async () => {
    // Alice deletes "Shed code" (with "shed.jpg") from Family while the first seal runs.
    const w = await world({ spare: ["Two"], withFile: ["Two"] });
    await panelWithFiles(w);
    sealing.atStart = [itemGoes(w, "Shed code")];
    const written = await backUp(w);
    expect({ files: written.length, seals: sealing.seals }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, seals: 2 });
    expect(await listedIn(written[0]!)).toEqual({
      items: ["Garden gate", "Passport scan", "Two file item", "Two item", "bank"].sort(),
      vaults: [w.personal, w.f.old, w.vaults.get("Two")!].sort(),
      files: fileNames(w, "Passport scan", "Two file item"),
    });
    expect(await partsAgainstServer(w, written[0]!)).toEqual({ inFile: fileNames(w, "Passport scan", "Two file item"), differ: [] });
    await w.f.screen.unmount();
  }, 180_000);
});
