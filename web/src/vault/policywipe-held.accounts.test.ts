// The held copies kept through a rule's removal are the account's own: another account's removal in the same browser
// never touches them (nor that account's live copy), and the account's own ends take them (a sign-out, a deletion of the
// account, "Forget this server", "Forget the earlier account on this device"). Real VaultStore, SharedLogSession and VaultLogStore against the fake server of
// fakesyncserver.testkit.ts; Alice's copy here is one a tab of hers left, with one change in it.
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { applyOrgOfflineCachePolicy, earlierCopyOf, forgetEarlierAccount, wipeLocalAccountState, wipeVaultCache } from "../ui/session";
import { forgetHeldSession } from "../ui/Welcome";
import { ALICE, BOB, heldOf } from "./fakesyncserver.testkit";
import { readWaiting } from "./idbcache";
import { heldAtRest, heldCountOf, liveAtRest } from "./policyWipeHeldSeam";
import { bobHoldsFamily, nextOpening, offline, rawCopyWith, ruleForbids, SERVER, takesAll } from "./policywipe-held.testkit";
import { recordSelfIdentityPub } from "./selfidentity";

const BOB_EMAIL = "bob@example.com";
/** The other account a refused sign-in met under Bob's address (the offer's). */
const SERVED = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";

const alicesChange: Mutation = { mutationId: "alice-1", op: "delete", itemId: "alice-item-1", vaultId: "alice-vault", baseItemRev: 1 };

/** Alice's copy on this browser, with one change in it, removed by the rule as her own tab would run it. */
async function alicesRemoval() {
  await rawCopyWith(ALICE, [alicesChange]);
  const notice = await applyOrgOfflineCachePolicy(false, ALICE, { send: takesAll, server: SERVER, mayWrite: () => true }, { deleteWaitMs: 50 });
  expect((await readWaiting(ALICE)).kind, "rig: Alice's copy was removed by the rule").toBe("none");
  return notice;
}

/** The day of Bob's held copy of [vaultId] at rest; undefined where none is kept. */
const bobsDay = async (vaultId: string): Promise<number | undefined> => (await heldAtRest(BOB)).find((h) => h.vaultId === vaultId && !h.setAside)?.expungeAt;

describe("another account's removal in the same browser", () => {
  beforeAll(async () => {
    await initSodium();
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("guard: Alice's removal leaves Bob's held copy and his live copy (one change waiting) as they are, and counts none of them", async () => {
    const { bob, old, expungeAt } = await bobHoldsFamily();
    const personal = bob.account.personalVaultId;
    await offline(bob, () => bob.store.save(null, { type: "note", name: "mine", notes: "x" }, [], undefined, personal));
    const notice = await alicesRemoval();
    expect(notice === null ? 0 : heldCountOf(notice), "Alice's notice counts none of Bob's copies").toBe(0);
    expect(await bobsDay(old), "Bob's held copy stays with its day").toBe(expungeAt);
    const bobs = await readWaiting(BOB);
    expect(bobs.kind === "read" ? bobs.pending.length : bobs.kind, "Bob's waiting change stays").toBe(1);
  });

  it("Bob's own removal kept his held copy; Alice's removal afterwards leaves it, and Bob's next opening reads it", async () => {
    const { server, bob, old, expungeAt } = await bobHoldsFamily();
    await ruleForbids(bob);
    expect(await bobsDay(old), "kept through Bob's own removal").toBe(expungeAt);
    const notice = await alicesRemoval();
    expect(notice === null ? 0 : heldCountOf(notice), "Alice's notice counts none of Bob's copies").toBe(0);
    expect(await bobsDay(old), "kept through Alice's removal").toBe(expungeAt);
    const again = await nextOpening(server, bob);
    expect(heldOf(again)).toEqual([old]);
  });
});

describe("the account's own ends still take its held copies", () => {
  beforeAll(async () => {
    await initSodium();
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("control: with no rule at all, a sign-out takes the held copy with the copy", async () => {
    await bobHoldsFamily();
    await wipeVaultCache(BOB);
    expect(await heldAtRest(BOB)).toEqual([]);
    expect(await liveAtRest(BOB)).toBeNull();
  });

  it("after a rule's removal kept the held copy, a sign-out still takes it, and the next opening reads none", async () => {
    const { server, bob, old, expungeAt } = await bobHoldsFamily();
    await ruleForbids(bob);
    expect(await bobsDay(old), "kept through the removal").toBe(expungeAt);
    await wipeVaultCache(BOB);
    expect(await heldAtRest(BOB), "the sign-out takes it").toEqual([]);
    const again = await nextOpening(server, bob);
    expect(heldOf(again)).toEqual([]);
  });

  it("after a rule's removal kept the held copy, a deletion of the account still takes it", async () => {
    const { bob, old, expungeAt } = await bobHoldsFamily();
    await ruleForbids(bob);
    expect(await bobsDay(old), "kept through the removal").toBe(expungeAt);
    await wipeLocalAccountState(BOB, "bob@example.com");
    expect(await heldAtRest(BOB), "the deletion takes it").toEqual([]);
  });

  it("after a rule's removal kept the held copy, 'Forget this server' on the card that holds Bob's session takes it", async () => {
    const { bob, old, expungeAt } = await bobHoldsFamily();
    await ruleForbids(bob);
    expect(await bobsDay(old), "kept through the removal").toBe(expungeAt);
    const card = { client: { getTokens: () => null, setTokens: () => {} } };
    expect(await forgetHeldSession(card as never, { session: { userId: BOB } } as never)).toBe("forgotten");
    expect(await heldAtRest(BOB), "forgetting the server takes it").toEqual([]);
  });

  it("after a rule's removal kept the held copy, forgetting Bob as the earlier account on this browser takes it", async () => {
    const { bob, old, expungeAt } = await bobHoldsFamily();
    recordSelfIdentityPub(BOB, bob.account, BOB_EMAIL);
    await ruleForbids(bob);
    expect(await bobsDay(old), "kept through the removal").toBe(expungeAt);
    expect(await forgetEarlierAccount(BOB_EMAIL, BOB, await earlierCopyOf(BOB), SERVED)).toEqual({ kind: "forgotten" });
    expect(await heldAtRest(BOB), "forgetting the earlier account takes it").toEqual([]);
  });
});
