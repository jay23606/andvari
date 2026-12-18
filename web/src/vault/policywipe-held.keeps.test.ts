// A server's rule that forbids the offline copy removes the live copy and never a held one (spec 02 section 10.6: a held
// copy is never dropped at a time the server names, and the server can never make a device drop it). The copies of vaults
// the account no longer has, and the items set aside from vaults it still has, stay in this browser through the removal,
// sealed as before, with the day they already had; the account's next opening reads them and can copy them out; the
// notice counts them and never says that nothing was lost while any is kept. Everything else the rule removes is still
// removed, and what waits is still sent once and counted as before. Real VaultStore, SharedLogSession and VaultLogStore
// against the fake server of fakesyncserver.testkit.ts.
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { SyncResponse } from "../api/types";
import type { AccountKeysV2 } from "../api/wire";
import { sealWithNonce } from "../crypto/envelope";
import { initSodium } from "../crypto/sodium";
import { fill, POLICY_WIPE_NOTHING_LOST } from "../ui/copy";
import { openAskGrace } from "./askanswer.testkit";
import { BOB, heldOf, namesIn } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import { takePolicyWipeNotice } from "./policywipe";
import { heldAtRest, heldCountOf, liveAtRest, noticeText, offlineUnlockKeys, parkedCountOf } from "./policyWipeHeldSeam";
import { blobHolds, bobHoldsFamily, DAY, expectNeverNothingLost, familyWithBobsCopy, nextOpening, offline, removeBob, ruleForbids } from "./policywipe-held.testkit";

/** A copy of the account keys in the form an unlock writes them (the shape idbcache.restore-stop-read.test.ts keeps). */
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const KEYS = { kdfSalt: "salt", kdfParams: KDF, wrappedUvk: "wrapped", encryptedIdentitySeed: "seed", identityPub: "pub", recoveryConfirmed: true, personalWrap: "pw", genesis: "genesis" } as unknown as AccountKeysV2;

describe("a held copy outlives the rule's removal", () => {
  beforeAll(async () => {
    await initSodium();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("removed from Family, one change waiting: the change is sent once; the held copy stays at rest with its day, is counted, and the next opening reads it and copies it out", async () => {
    const { server, bob, old, expungeAt } = await bobHoldsFamily();
    const personal = bob.account.personalVaultId;
    await offline(bob, () => bob.store.save(null, { type: "note", name: "mine", notes: "x" }, [], undefined, personal));
    expect(await bob.store.queuedMutationCount(), "rig: one change waits").toBe(1);
    const before = server.writes.length;
    const notice = await ruleForbids(bob);
    expect(server.writes.slice(before), "the waiting change was sent once, and only it").toEqual([`push:${personal}`]);
    expect(notice, "the removal is said").not.toBeNull();
    expect({ unsent: notice!.unsent, unsure: notice!.unsure, held: heldCountOf(notice!) }).toEqual({ unsent: 0, unsure: 0, held: 1 });
    expectNeverNothingLost(notice!);
    // What the app shows is the notice kept apart from the copy: it carries the same count.
    const said = takePolicyWipeNotice();
    expect(said === null ? null : heldCountOf(said), "the notice the app shows counts the held copy").toBe(1);
    // At rest: kept, with its day and its one item, sealed.
    const kept = (await heldAtRest(BOB)).find((h) => h.vaultId === old && !h.setAside);
    expect({ day: kept?.expungeAt, items: kept?.items }).toEqual({ day: expungeAt, items: 1 });
    expect(kept!.blobs.some((b) => blobHolds(b, "bank") || blobHolds(b, "pw1")), "kept sealed").toBe(false);
    // The next opening reads it, with the same day, and its item can be copied out.
    const again = await nextOpening(server, bob);
    const row = again.store.heldVaults().find((h) => h.vaultId === old);
    expect({ items: row?.itemCount, day: row?.expungeAt, copyOut: row?.canCopyOut }).toEqual({ items: 1, day: expungeAt, copyOut: true });
    expect(await again.store.copyHeldToPersonal(old)).toMatchObject({ copied: 1 });
    expect(namesIn(again, personal)).toContain("bank");
  });

  it("control: everything else the rule removes is still removed: nothing of the live copy stays at rest, after the removal and after the next opening", async () => {
    const { server, bob } = await bobHoldsFamily();
    const personal = bob.account.personalVaultId;
    await offline(bob, () => bob.store.save(null, { type: "note", name: "mine", notes: "x" }, [], undefined, personal));
    const notice = await ruleForbids(bob);
    expect(notice, "the removal is said").not.toBeNull();
    expect(await liveAtRest(BOB), "nothing of the live copy stays at rest").toBeNull();
    await nextOpening(server, bob);
    expect(await liveAtRest(BOB), "nor after the next opening under the same rule").toBeNull();
  });

  it("nothing waiting, one held copy: the notice is never 'nothing was lost'; it counts the held copy", async () => {
    const { bob } = await bobHoldsFamily();
    const notice = await ruleForbids(bob);
    expect(notice).not.toBeNull();
    expect({ unsent: notice!.unsent, unsure: notice!.unsure, held: heldCountOf(notice!) }).toEqual({ unsent: 0, unsure: 0, held: 1 });
    expectNeverNothingLost(notice!);
  });

  it("control: with no held copy the notice is as before: 'nothing was lost', no held copy counted", async () => {
    const { bob } = await familyWithBobsCopy();
    const personal = bob.account.personalVaultId;
    await offline(bob, () => bob.store.save(null, { type: "note", name: "mine", notes: "x" }, [], undefined, personal));
    const notice = await ruleForbids(bob);
    expect(notice).not.toBeNull();
    expect({ unsent: notice!.unsent, unsure: notice!.unsure, held: heldCountOf(notice!) }).toEqual({ unsent: 0, unsure: 0, held: 0 });
    expect(noticeText(notice!)).toBe(fill(POLICY_WIPE_NOTHING_LOST, notice!.server));
  });

  it("Bob's offline edit of 'bank', parked with the held copy at his removal: the removal sends nothing of it, does not count it as not sent but beside the held copy, and it stays with the held copy, at rest and at the next opening", async () => {
    const { server, alice, bob, old } = await familyWithBobsCopy();
    const bank = bob.store.list().find((i) => i.vaultId === old)!;
    await openAskGrace(bob.store);
    await offline(bob, () => bob.store.save(bank.itemId, { ...bob.store.openItem(bank.itemId)!.doc, name: "bank edited" }, [], undefined, old));
    await removeBob(alice, bob, old);
    expect(bob.store.heldVaults().find((h) => h.vaultId === old)?.keepsUnsaved, "rig: the edit is parked with the held copy").toBe(true);
    const parked = (await heldAtRest(BOB)).find((h) => h.vaultId === old && !h.setAside)?.parked ?? [];
    expect(parked.length, "rig: one parked change at rest").toBe(1);
    const before = server.writes.length;
    const notice = await ruleForbids(bob);
    expect(server.writes.slice(before).filter((w) => w === `push:${old}`), "nothing of the held copy is sent").toEqual([]);
    expect(notice).not.toBeNull();
    expect({ unsent: notice!.unsent, held: heldCountOf(notice!), parked: parkedCountOf(notice!) }, "not counted as not sent; counted beside the held copy").toEqual({ unsent: 0, held: 1, parked: 1 });
    const said = takePolicyWipeNotice();
    expect(said === null ? null : { unsent: said.unsent, parked: parkedCountOf(said) }, "the notice the app shows says the same").toEqual({ unsent: 0, parked: 1 });
    expectNeverNothingLost(notice!);
    expect((await heldAtRest(BOB)).find((h) => h.vaultId === old && !h.setAside)?.parked, "its change stays with it").toEqual(parked);
    const again = await nextOpening(server, bob);
    expect(again.store.heldVaults().find((h) => h.vaultId === old)?.keepsUnsaved, "the held copy keeps its unsaved change").toBe(true);
    expect(server.writes.slice(before).filter((w) => w === `push:${old}`), "nor after the next opening").toEqual([]);
  });

  it("items set aside from Bob's personal vault (a full list left one out): kept through the removal with their day, counted, and read again at the next opening", async () => {
    const { server, bob } = await familyWithBobsCopy();
    const pv = bob.profile.personalVaultId;
    await bob.store.save(null, { type: "login", name: "my-own", login: { username: "b", password: "second" } }, [], undefined, pv);
    await bob.store.sync();
    const id = bob.store.list().find((i) => i.doc.name === "my-own")!.itemId;
    const leaveOut = (r: SyncResponse): SyncResponse => ({ ...r, items: r.items.filter((i) => i.itemId !== id) }) as SyncResponse;
    server.tamper = (r, _s, userId) => (userId !== BOB || !r.full ? r : leaveOut(r));
    server.forgetHistory();
    await bob.store.sync();
    const aside = bob.store.itemsSetAside();
    expect(aside.map((s) => [s.personal, s.itemCount]), "rig: the item is set aside").toEqual([[true, 1]]);
    const day = aside[0]!.expungeAt;
    const notice = await ruleForbids(bob);
    expect(notice).not.toBeNull();
    expect(heldCountOf(notice!)).toBe(1);
    expectNeverNothingLost(notice!);
    const kept = (await heldAtRest(BOB)).find((h) => h.setAside && h.vaultId === pv);
    expect({ day: kept?.expungeAt, items: kept?.items }).toEqual({ day, items: 1 });
    // From now on the server leaves the item out of every answer: the copy set aside is the only place its content is.
    server.tamper = (r, _s, userId) => (userId !== BOB ? r : leaveOut(r));
    const again = await nextOpening(server, bob);
    expect(again.store.itemsSetAside().map((s) => [s.personal, s.itemCount, s.expungeAt])).toEqual([[true, 1, day]]);
  });

  it("spec 05 R11: the account keys Bob's copy kept go with it; nothing kept here lets an unlock without the server open the account or the held copy kept under the rule", async () => {
    const { bob, old, expungeAt } = await bobHoldsFamily();
    const disk = await openVaultCache(BOB);
    expect(await disk.setAccountKeysV2(KEYS), "rig: the copy keeps the account keys, as an unlock with the copy on writes them").toBe(true);
    disk.close();
    expect(await offlineUnlockKeys(BOB), "rig: before the rule, an unlock without the server finds them").not.toBeNull();
    await ruleForbids(bob);
    expect((await heldAtRest(BOB)).find((h) => h.vaultId === old && !h.setAside)?.expungeAt, "kept through the removal").toBe(expungeAt);
    expect(await offlineUnlockKeys(BOB), "under the rule nothing kept here opens the account without the server").toBeNull();
    expect(await liveAtRest(BOB), "the copy of the keys went with the live copy").toBeNull();
  });

  it("control: a held copy still goes on its own day: kept the day before it, gone the day after, at rest too", async () => {
    const { server, bob, old, expungeAt } = await bobHoldsFamily();
    await ruleForbids(bob);
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(expungeAt - DAY);
    const dayBefore = await nextOpening(server, bob);
    expect(heldOf(dayBefore), "kept until its day").toEqual([old]);
    vi.setSystemTime(expungeAt + DAY);
    const dayAfter = await nextOpening(server, bob);
    expect(heldOf(dayAfter), "gone after its day").toEqual([]);
    expect((await heldAtRest(BOB)).filter((h) => h.vaultId === old && !h.setAside), "gone from rest too").toEqual([]);
  });

  it("rig: the kept-sealed check reads each blob's decoded bytes: it finds the item's name and password in a blob that is only the base64 of a text holding them (and in that text kept as it is), and neither in the same text sealed", () => {
    const text = JSON.stringify({ type: "login", name: "bank", login: { username: "a", password: "pw1" } });
    const encoded = Buffer.from(text).toString("base64url");
    expect(encoded.includes("bank") || encoded.includes("pw1"), "rig: the base64 text does not show them").toBe(false);
    expect([blobHolds(encoded, "bank"), blobHolds(encoded, "pw1"), blobHolds(text, "bank"), blobHolds(text, "pw1")], "rig: found where only encoded, or not encoded").toEqual([true, true, true, true]);
    const sealed = Buffer.from(sealWithNonce(new Uint8Array(32).fill(7), new Uint8Array(24).fill(9), new TextEncoder().encode(text), new Uint8Array(0))).toString("base64url");
    expect([blobHolds(sealed, "bank"), blobHolds(sealed, "pw1")], "rig: not found in the same text sealed").toEqual([false, false]);
  });
});
