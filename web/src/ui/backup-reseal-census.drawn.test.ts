// The files' plain bytes the backup fetched are all zeros once the panel's run has ended, on every way it ends: a file
// made after one seal or after a second, no file because what it can read changed at every seal, and a lock during the
// first or the second seal. Every buffer the sealer was handed is zeros too. The census counts the buffers the store
// handed the panel (the objects themselves) and the buffers the sealer read.
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BACKUP_NOT_MADE_CHANGED } from "./copy";
import { closePage, settle } from "./dom.testkit";
import * as Seam from "./backupreseal.seam.testkit";
import { resetSealing, sealing } from "./backupreseal.hook.testkit";
import { allZero, backUp, backUpLocked, lockNow, panelWithFiles, vaultGoes, type World, world } from "./backupreseal.rig.testkit";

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

interface Fetched {
  bytes: Uint8Array;
  zeroWhenFetched: boolean;
}

/** Starts the census of the buffers the panel fetches through bob's store. */
function census(w: World): { fetched: Fetched[]; undo: () => void } {
  const fetched: Fetched[] = [];
  const undo = Seam.watchFetches(w.f.bob.store, (bytes) => fetched.push({ bytes, zeroWhenFetched: allZero(bytes) }));
  return { fetched, undo };
}

const left = (fetched: Fetched[]) => fetched.filter((x) => !allZero(x.bytes)).length + sealing.handed.filter((h) => !allZero(h.sealed)).length;

/** The census once the run has ended (a bounded wait for work after the panel's last line, a lock's included). */
async function countAfter(w: World, fetched: Fetched[]) {
  for (let i = 0; i < 40 && left(fetched) > 0; i++) await settle(10);
  return {
    everyFileFetched: fetched.length >= w.files.length,
    zeroWhenFetched: fetched.filter((x) => x.zeroWhenFetched).length,
    fetchedNotZeroed: fetched.filter((x) => !allZero(x.bytes)).length,
    sealedNotZeroed: sealing.handed.filter((h) => !allZero(h.sealed)).length,
  };
}

const ALL_ZEROED = { everyFileFetched: true, zeroWhenFetched: 0, fetchedNotZeroed: 0, sealedNotZeroed: 0 };

describe("the fetched files are zeroed once the backup's run ends, on every way it ends", () => {
  it("a file made after one seal", async () => {
    const w = await world();
    await panelWithFiles(w);
    const c = census(w);
    const written = await backUp(w);
    expect({ files: written.length, seals: sealing.seals }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, seals: 1 });
    expect(await countAfter(w, c.fetched)).toEqual(ALL_ZEROED);
    c.undo();
    await w.f.screen.unmount();
  }, 180_000);

  it("a file made after a second seal (a vault went during the first)", async () => {
    const w = await world({ spare: ["Spare 1"] });
    await panelWithFiles(w);
    const c = census(w);
    sealing.atStart = [vaultGoes(w, "Spare 1")];
    const written = await backUp(w);
    expect({ files: written.length, seals: sealing.seals }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, seals: 2 });
    expect(await countAfter(w, c.fetched)).toEqual(ALL_ZEROED);
    c.undo();
    await w.f.screen.unmount();
  }, 180_000);

  it("no file, because a vault went during each of the most seals", async () => {
    const n = Seam.MOST_SEALS;
    const names = Array.from({ length: n }, (_, i) => `Spare ${i + 1}`);
    const w = await world({ spare: names });
    await panelWithFiles(w);
    const c = census(w);
    sealing.atStart = names.map((name) => vaultGoes(w, name));
    const written = await backUp(w);
    expect({ files: written.length, said: w.f.screen.text().includes(BACKUP_NOT_MADE_CHANGED), seals: sealing.seals }).toEqual({ files: 0, said: true, seals: n });
    expect(await countAfter(w, c.fetched)).toEqual(ALL_ZEROED);
    c.undo();
    await w.f.screen.unmount();
  }, 300_000);

  it("no file, because a lock came during the first seal", async () => {
    const w = await world();
    await panelWithFiles(w);
    const c = census(w);
    sealing.atStart = [lockNow(w)];
    const written = await backUpLocked(w, 1);
    expect({ files: written.length, seals: sealing.seals, closed: w.f.bob.store.isClosed() }).toEqual({ files: 0, seals: 1, closed: true });
    expect(await countAfter(w, c.fetched)).toEqual(ALL_ZEROED);
    c.undo();
  }, 180_000);

  it("no file, because a lock came during the second seal (a vault went during the first)", async () => {
    const w = await world({ spare: ["Spare 1"] });
    await panelWithFiles(w);
    const c = census(w);
    sealing.atStart = [vaultGoes(w, "Spare 1"), lockNow(w)];
    const written = await backUpLocked(w, 2);
    expect({ files: written.length, seals: sealing.seals, closed: w.f.bob.store.isClosed() }).toEqual({ files: 0, seals: 2, closed: true });
    expect(await countAfter(w, c.fetched)).toEqual(ALL_ZEROED);
    c.undo();
  }, 180_000);
});
