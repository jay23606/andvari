// A backup sealed a second time writes each attached file as it was fetched, and every buffer of a file's plain bytes
// the panel fetched is zeros once its run has ended: on a file fetched for an item that goes before the first seal, on
// a seal that throws, and on a check that finds a wrong file part.
import { act } from "react";
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import type { AttachmentRef } from "../api/types";
import type { VaultItem } from "../vault/store";
import { openBackup } from "../export/export";
import type { ExportYes } from "../export/exportask";
import { buttonNamed, closePage, settle } from "./dom.testkit";
import { answerExportAsk } from "./exportask.testkit";
import { filesWritten } from "./removal.testkit";
import * as Seam from "./backupreseal.seam.testkit";
import { resetSealing, sealing } from "./backupreseal.hook.testkit";
import { PW, allZero, itemGoes, panelWithFiles, runEnded, sameBytes, type World, world } from "./backupreseal.rig.testkit";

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

function census(w: World): { fetched: Fetched[]; undo: () => void } {
  const fetched: Fetched[] = [];
  const undo = Seam.watchFetches(w.f.bob.store, (bytes) => fetched.push({ bytes, zeroWhenFetched: allZero(bytes) }));
  return { fetched, undo };
}

const left = (fetched: Fetched[]) => fetched.filter((x) => !allZero(x.bytes)).length + sealing.handed.filter((h) => !allZero(h.sealed)).length;

async function countAfter(fetched: Fetched[], files: number) {
  for (let i = 0; i < 40 && left(fetched) > 0; i++) await settle(10);
  return {
    everyFileFetched: fetched.length >= files,
    zeroWhenFetched: fetched.filter((x) => x.zeroWhenFetched).length,
    fetchedNotZeroed: fetched.filter((x) => !allZero(x.bytes)).length,
    sealedNotZeroed: sealing.handed.filter((h) => !allZero(h.sealed)).length,
  };
}

/**
 * A bound for a run that never ends, never a pace: 10 s under the limit of each test here, so such a run fails at the
 * test's own check of the screen, not at the cut-off.
 */
const RUN_BOUND_MS = 170_000;

/**
 * Presses "Create encrypted backup" and draws as the run goes until the panel says the backup was made or not made, then
 * lets what is left settle: the files written. As the rig's backUp, but it waits on the panel's answer, not on settle:
 * a run of seals is one stretch of crypto and storage work that settle would count whole against its bound, and that
 * stretch grows with the host's load.
 */
async function backUp(w: World): Promise<Blob[]> {
  return filesWritten(w.f.screen, async () => {
    const end = performance.now() + RUN_BOUND_MS;
    await act(async () => buttonNamed(w.f.screen.page, "Create encrypted backup").click());
    await answerExportAsk(w.f.screen.page, { totalMs: null });
    while (!runEnded(w) && performance.now() < end) await act(async () => new Promise((r) => setTimeout(r, 5)));
    await settle(20);
  });
}

const ALL_ZEROED = { everyFileFetched: true, zeroWhenFetched: 0, fetchedNotZeroed: 0, sealedNotZeroed: 0 };

const outcome = (w: World, written: Blob[]) => ({
  files: written.length,
  made: Seam.madeShown(w.f.screen.text()),
  notMade: Seam.notMadeShown(w.f.screen.text()),
});

describe("each seal of a backup writes the files as they were fetched", () => {
  it("an item goes during the first seal: the file written holds the other file byte for byte", async () => {
    const w = await world();
    await panelWithFiles(w);
    sealing.atStart = [itemGoes(w, "Shed code")];
    const written = await backUp(w);
    expect({ ...outcome(w, written), seals: sealing.seals }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, made: true, notMade: false, seals: 2 });
    const o = await openBackup(PW, new Uint8Array(await written[0]!.arrayBuffer()));
    const passport = w.files.find((r) => r.fileName === "passport.pdf")!;
    expect(o.payload.attachments.map((a) => a.name)).toEqual(["passport.pdf"]);
    const got = o.readAttachment(o.payload.attachments[0]!);
    expect({ length: got.length, zeros: allZero(got), same: sameBytes(got, passport.plain) }).toEqual({ length: passport.plain.length, zeros: false, same: true });
    await w.f.screen.unmount();
  }, 180_000);
});

describe("the fetched files are zeroed once the backup's run ends, on the other ways it ends", () => {
  it("a file fetched for an item that goes before the first seal", async () => {
    const w = await world();
    await panelWithFiles(w);
    const c = census(w);
    // The item goes right after its file was fetched, before the panel seals anything.
    const store = w.f.bob.store as unknown as { downloadAttachment: (item: VaultItem, ref: AttachmentRef, leave?: ExportYes) => Promise<Uint8Array> };
    const watched = store.downloadAttachment;
    let gone = false;
    store.downloadAttachment = async (item: VaultItem, ref: AttachmentRef, leave?: ExportYes) => {
      const bytes = await watched(item, ref, leave);
      if (ref.name === "shed.jpg" && !gone) {
        gone = true;
        await itemGoes(w, "Shed code")();
      }
      return bytes;
    };
    const written = await backUp(w);
    expect({ ...outcome(w, written), seals: sealing.seals, gone }, w.f.screen.text().slice(0, 600)).toEqual({ files: 1, made: true, notMade: false, seals: 1, gone: true });
    expect(await countAfter(c.fetched, w.files.length)).toEqual(ALL_ZEROED);
    c.undo();
    await w.f.screen.unmount();
  }, 180_000);

  it("no file, because the seal threw", async () => {
    const w = await world();
    await panelWithFiles(w);
    const c = census(w);
    sealing.atStart = [
      async () => {
        throw new Error("the seal stopped");
      },
    ];
    const written = await backUp(w);
    expect({ ...outcome(w, written), seals: sealing.seals }, w.f.screen.text().slice(0, 600)).toEqual({ files: 0, made: false, notMade: true, seals: 1 });
    expect(await countAfter(c.fetched, w.files.length)).toEqual(ALL_ZEROED);
    c.undo();
    await w.f.screen.unmount();
  }, 180_000);

  it("no file, because the check found a wrong file part", async () => {
    const w = await world();
    await panelWithFiles(w);
    const c = census(w);
    sealing.damage = (seal, index, bytes) => (seal === 1 && index === 0 ? new Uint8Array(bytes.length) : null);
    const written = await backUp(w);
    expect({ ...outcome(w, written), seals: sealing.seals }, w.f.screen.text().slice(0, 600)).toEqual({ files: 0, made: false, notMade: true, seals: 1 });
    expect(await countAfter(c.fetched, w.files.length)).toEqual(ALL_ZEROED);
    c.undo();
    await w.f.screen.unmount();
  }, 180_000);
});
