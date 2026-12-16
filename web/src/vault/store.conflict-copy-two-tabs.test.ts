// Two tabs of one browser (one account, one device, one offline copy at rest), each a VaultStore of its own over the same
// IndexedDB and with no lock between them. The tab whose save met the conflict keeps the job that copies the displaced
// value at rest; the other tab's sync of the marked row never writes its own copy's job over it, and a reload resumes
// that job. Over the real VaultStore and the race server of conflictrace.testkit.ts.
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import type { WireItem } from "../api/types";
import { fromUtf8 } from "../crypto/bytes";
import { initSodium } from "../crypto/sodium";
import { BASE_DOC, LOSING_DOC, PASSPORT, RECEIPT, refFor, WINNING_DOC } from "./conflictfiles.testkit";
import { copyIdOfRace, derivedFileIdOf, raceFamily, type RaceServer } from "./conflictrace.testkit";
import { BOB, browser, type Browser } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";

beforeAll(async () => {
  await initSodium();
});

/** The road of each conflict-copy record of [copyId] kept at rest for Bob, opened with [account]'s key. */
async function roadsAtRest(account: Browser["account"], copyId: string): Promise<string[]> {
  const kept = (await (await openVaultCache(BOB)).conflictCopyJobs()).filter((k) => k.owner === BOB && k.copyId === copyId);
  return kept.map((k) => {
    const plain = account.openLocalRecord("conflict-copy", k.sealed);
    return plain === null ? "does not open" : String((JSON.parse(fromUtf8(plain)) as { road?: unknown }).road);
  });
}

/** Another tab of Bob's browser: the same profile and offline copy at rest, a store and an unlock of its own. */
async function tabOf(bob: Browser, server: RaceServer): Promise<Browser> {
  const again = { storage: bob.profile.storage, personalVaultId: bob.profile.personalVaultId, personalVk: bob.profile.personalVk.slice() };
  return browser(server, bob.person, bob.contacts, { cache: await openVaultCache(BOB), again });
}

/**
 * Alice creates the item with the passport and Bob's first tab pulls it; Alice saves her version (the receipt added); Bob's
 * second tab opens; then Bob's first tab saves his version from the revision it holds and wins, while every upload is
 * answered 503: the copy of Alice's version waits at rest as that tab's job.
 */
async function pushJobAtRest() {
  const f = await raceFamily();
  const { alice, bob, server, vaultId } = f;
  const passport = refFor(PASSPORT);
  await alice.store.save(null, { ...BASE_DOC, attachments: [passport] }, [{ id: passport.id, data: PASSPORT.bytes() }], undefined, vaultId);
  const itemId = alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
  await bob.store.sync();
  expect(bob.store.get(itemId), "rig: Bob's first tab holds the item before the conflict").toBeDefined();
  const receipt = refFor(RECEIPT);
  await alice.store.save(itemId, { ...LOSING_DOC, attachments: [passport, receipt] }, [{ id: receipt.id, data: RECEIPT.bytes() }], undefined, vaultId);
  const tab2 = await tabOf(bob, server);
  let refusing = true;
  server.refuseUpload = () => (refusing ? new ApiError(503, "unavailable", "unavailable") : null);
  await bob.store.save(itemId, { ...WINNING_DOC, attachments: [passport] }, [], undefined, vaultId).catch(() => undefined);
  const copyId = copyIdOfRace({ server, itemId });
  expect(server.items.get(copyId), "rig: the copy has not landed").toBeUndefined();
  expect(await roadsAtRest(bob.account, copyId), "rig: the save's copy waits at rest as the job of the push answer").toEqual(["push"]);
  return { ...f, itemId, passport, receipt, tab2, copyId, stopRefusing: () => (refusing = false) };
}

describe("two tabs of one browser: the job of a conflict copy kept at rest is the one that makes it", () => {
  it("the other tab's sync of the marked row leaves the job at rest as kept, and a reload resumes it: the copy lands with the files of that job", async () => {
    const r = await pushJobAtRest();
    await r.tab2.store.sync().catch(() => undefined);
    expect(await roadsAtRest(r.bob.account, r.copyId), "the other tab's sync writes nothing over the job at rest").toEqual(["push"]);
    r.bob.store.close();
    r.tab2.store.close();
    r.stopRefusing();
    const reloaded = await tabOf(r.bob, r.server);
    await reloaded.store.sync().catch(() => undefined);
    const landed = r.server.items.get(r.copyId);
    const want = [derivedFileIdOf(r.copyId, r.passport.id), derivedFileIdOf(r.copyId, r.receipt.id)].sort();
    expect(landed?.attachmentIds.slice().sort(), `the reload lands the copy with the files of the job at rest: ${r.server.trail.join(" ")}`).toEqual(want);
    expect(await roadsAtRest(r.bob.account, r.copyId), "nothing waits at rest once the copy landed").toEqual([]);
    reloaded.store.close();
  });

  it("a copy of the marked row made in the other tab is not kept over the job at rest, and that tab holds no job of it", async () => {
    const r = await pushJobAtRest();
    const [kept] = (await (await openVaultCache(BOB)).conflictCopyJobs()).filter((k) => k.owner === BOB && k.copyId === r.copyId);
    const job = JSON.parse(fromUtf8(r.bob.account.openLocalRecord("conflict-copy", kept!.sealed)!)) as { row: WireItem; name: string; winnerRev: number };
    const doc = r.tab2.account.decryptItem(job.row);
    const inner = r.tab2.store as unknown as {
      makeConflictJob(copyId: string, row: WireItem, doc: unknown, name: string, winnerRev: number, road: string): Promise<unknown>;
      unmadeConflictCopies: { job?: { copyId: string } }[];
    };
    const made = await inner.makeConflictJob(r.copyId, job.row, doc, job.name, job.winnerRev, "flagged");
    expect(made, "no copy of the marked row is made over the job at rest").toBeUndefined();
    expect(inner.unmadeConflictCopies.some((h) => h.job?.copyId === r.copyId), "the other tab holds no job of that copy").toBe(false);
    expect(await roadsAtRest(r.bob.account, r.copyId), "the job at rest stands as kept").toEqual(["push"]);
    r.bob.store.close();
    r.tab2.store.close();
  });
});
