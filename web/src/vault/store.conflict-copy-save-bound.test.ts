// A save waits for the conflict-copy runs it starts at most 5 s in all, the bound of the shared engine and the browser
// extension: past it the save is answered as saved with the copy said to wait, and the run goes on and ends by itself.
// A run that a lock stops reads as waiting too. Two devices of one account over the real VaultStore
// (conflictrace.testkit.ts), with the page's own timers driven by the test, never real seconds.
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BASE_DOC, LOSING_DOC, PASSPORT, RECEIPT, refFor, WINNING_DOC } from "./conflictfiles.testkit";
import { copyIdOfRace, raceFamily, type RaceFamily, THIS_DEVICE } from "./conflictrace.testkit";
import { BOB, noticesOf } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";

/** The bound, the same number as the shared engine's and the extension's. */
const BOUND_MS = 5_000;

beforeAll(async () => {
  await initSodium();
});

afterEach(() => {
  vi.useRealTimers();
});

/** Lets the page's own work go on, at most [turns] turns, until [done] holds; answers whether it does. */
async function turnsUntil(done: () => boolean, turns = 20_000): Promise<boolean> {
  for (let i = 0; i < turns && !done(); i++) {
    await new Promise<void>((r) => setImmediate(r));
    if (vi.isFakeTimers()) await vi.advanceTimersByTimeAsync(0);
  }
  return done();
}

/**
 * As playRace (conflictrace.testkit.ts), with the page's timers faked from Bob's winning save on: Alice's version with the
 * receipt lands first and loses, Bob's save on this device wins, and its copy of Alice's version starts in that save.
 * [onUpload] runs at this device's first upload of the copy, before its answer goes back.
 */
async function raceAtFirstCopyUpload(onUpload: (f: RaceFamily) => Promise<void>) {
  const f = await raceFamily();
  const { alice, bob, server, vaultId } = f;
  const passport = refFor(PASSPORT);
  await alice.store.save(null, { ...BASE_DOC, attachments: [passport] }, [{ id: passport.id, data: PASSPORT.bytes() }], undefined, vaultId);
  const itemId = alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
  await bob.store.sync();
  expect(bob.store.get(itemId), "rig: Bob holds the item before the conflict").toBeDefined();
  const receipt = refFor(RECEIPT);
  await alice.store.save(itemId, { ...LOSING_DOC, attachments: [passport, receipt] }, [{ id: receipt.id, data: RECEIPT.bytes() }], undefined, vaultId);
  let uploads = 0;
  server.onCall = async (device, entry) => {
    if (device === THIS_DEVICE && entry.startsWith("upload:") && uploads++ === 0) await onUpload(f);
  };
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
  let answer: "saved" | "failed" | null = null;
  void bob.store.save(itemId, { ...WINNING_DOC, attachments: [passport] }, [], undefined, vaultId).then(
    () => (answer = "saved"),
    () => (answer = "failed"),
  );
  return { ...f, itemId, answer: () => answer, uploads: () => uploads };
}

describe("a save waits at most 5 s for the conflict-copy runs it starts", () => {
  it("answers saved with the copy waiting while the run goes on past the bound, and the copy then lands by itself", async () => {
    let release: () => void = () => undefined;
    const held = new Promise<void>((r) => (release = r));
    let reached = false;
    const r = await raceAtFirstCopyUpload(async () => {
      reached = true;
      await held;
    });
    expect(await turnsUntil(() => reached), "rig: the copy's run reached its first upload").toBe(true);
    await vi.advanceTimersByTimeAsync(BOUND_MS - 1);
    expect(r.answer(), "within the bound the save waits for the run").toBe(null);
    await vi.advanceTimersByTimeAsync(1);
    expect(await turnsUntil(() => r.answer() !== null), "past the bound the save is answered").toBe(true);
    expect(r.answer(), "the save is answered as saved").toBe("saved");
    const copyId = copyIdOfRace(r);
    expect(r.server.items.get(copyId), "the copy has not landed yet").toBeUndefined();
    expect(noticesOf(r.bob, r.vaultId), "the save says the copy waits").toContain("conflict-copy-waits");
    release();
    const landed = () => r.server.items.get(copyId) !== undefined && !noticesOf(r.bob, r.vaultId).includes("conflict-copy-waits");
    expect(await turnsUntil(landed), `the run goes on and the copy lands by itself: ${r.server.trail.join(" ")}`).toBe(true);
  });

  it("reads a run that a lock stops as waiting: the save is answered as saved and the copy's job stays kept at rest", async () => {
    const r = await raceAtFirstCopyUpload(async (f) => {
      f.bob.store.close();
    });
    expect(await turnsUntil(() => r.answer() !== null), "the save is answered").toBe(true);
    expect(r.uploads(), "rig: the copy's run reached its first upload").toBeGreaterThan(0);
    expect(r.answer(), "a run the lock stopped reads as saved, not failed").toBe("saved");
    const copyId = copyIdOfRace(r);
    expect(r.server.items.get(copyId), "the copy did not land").toBeUndefined();
    const atRest = (await (await openVaultCache(BOB)).conflictCopyJobs()).filter((k) => k.owner === BOB).map((k) => k.copyId);
    expect(atRest, "the copy's job waits at rest for the next unlock").toContain(copyId);
  });
});
