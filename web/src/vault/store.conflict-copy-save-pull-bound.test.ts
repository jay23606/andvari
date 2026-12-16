// A save holds one 5 s bound for every conflict-copy run it starts, its reconcile pull's included: a copy made from a
// marked row that waits runs in that pull's own pass, and past the bound the save is answered as saved while the run
// goes on and ends by itself. Over the real VaultStore (conflictrace.testkit.ts), with the page's own timers driven by
// the test, never real seconds.
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { BASE_DOC, LOSING_DOC, PASSPORT, RECEIPT, refFor, WINNING_DOC } from "./conflictfiles.testkit";
import { copyIdOfRace, OTHER_DEVICE, raceFamily, THIS_DEVICE } from "./conflictrace.testkit";
import { BOB } from "./fakesyncserver.testkit";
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

describe("a save's reconcile pull holds the save's one bound", () => {
  it("a waiting copy of a marked row runs in the reconcile pull of another save: past the bound that save is answered as saved, and the copy then lands by itself", async () => {
    const { alice, bob, other, server, vaultId } = await raceFamily();
    const passport = refFor(PASSPORT);
    await alice.store.save(null, { ...BASE_DOC, attachments: [passport] }, [{ id: passport.id, data: PASSPORT.bytes() }], undefined, vaultId);
    const itemId = alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
    await bob.store.sync();
    await other.store.sync();
    const receipt = refFor(RECEIPT);
    await alice.store.save(itemId, { ...LOSING_DOC, attachments: [passport, receipt] }, [{ id: receipt.id, data: RECEIPT.bytes() }], undefined, vaultId);
    // The account's second device wins the conflict and is closed at its copy's first upload: the row stays marked and
    // that device makes no copy.
    server.onCall = async (device, entry) => {
      if (device === OTHER_DEVICE && entry.startsWith("upload:")) other.store.close();
    };
    await other.store.save(itemId, { ...WINNING_DOC, attachments: [passport] }, [], undefined, vaultId).catch(() => undefined);
    server.onCall = null;
    const copyId = copyIdOfRace({ server, itemId });
    // This browser's pull makes the copy of the marked row; every upload is answered 503, so that copy waits.
    let refusing = true;
    server.refuseUpload = () => (refusing ? new ApiError(503, "unavailable", "unavailable") : null);
    await bob.store.sync().catch(() => undefined);
    expect(server.items.get(copyId), "rig: the copy has not landed").toBeUndefined();
    const atRest = (await (await openVaultCache(BOB)).conflictCopyJobs()).filter((k) => k.owner === BOB).map((k) => k.copyId);
    expect(atRest, "rig: this browser's copy of the marked row waits at rest").toContain(copyId);
    refusing = false;
    let release: () => void = () => undefined;
    const held = new Promise<void>((r) => (release = r));
    let reached = false;
    server.onCall = async (device, entry) => {
      if (device !== THIS_DEVICE || !entry.startsWith("upload:") || reached) return;
      reached = true;
      await held;
    };
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
    let answer: "saved" | "failed" | null = null;
    void bob.store.save(null, { ...BASE_DOC, name: "Second login", attachments: [] }, [], undefined, vaultId).then(
      () => (answer = "saved"),
      () => (answer = "failed"),
    );
    expect(await turnsUntil(() => reached), "rig: the save's reconcile pull ran the waiting copy up to its first upload").toBe(true);
    await vi.advanceTimersByTimeAsync(BOUND_MS - 1);
    expect(answer, "within the bound the save waits for the run").toBe(null);
    await vi.advanceTimersByTimeAsync(1);
    expect(await turnsUntil(() => answer !== null), "past the bound the save is answered").toBe(true);
    expect(answer, "the save is answered as saved").toBe("saved");
    release();
    expect(await turnsUntil(() => server.items.get(copyId) !== undefined), `the run goes on and the copy lands by itself: ${server.trail.join(" ")}`).toBe(true);
  });
});
