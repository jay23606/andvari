// A held store kept after an end of the session the person did not ask for (the server's end, or this browser's own:
// App.signOut wipes the copy with keepHeld then) keeps the rules every held copy keeps. It still ends on its day, at the
// app's start, with no opening needed; a held copy with a change parked in it is not removed at its day, as in the copy's
// own holding area. And it opens only at an opening with the server, of the same account: nothing kept here lets an
// unlock without the server open it, another account's opening reads none of it, and the server's end under the rule
// keeps no session record to unlock (the way back is a sign-in). Real VaultStore, SharedLogSession and VaultLogStore
// against the fake server of fakesyncserver.testkit.ts.
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { change, DAY as HELD_DAY, freshBrowser, heldCopy, heldStoreWith, heldVaultsAtRest, SHARED, U } from "../ui/offline-copy-held.testkit";
import { expireHeldCopies } from "../ui/opensession";
import { saveSession, wipeVaultCache } from "../ui/session";
import { endSessionByServer } from "../ui/sessionend";
import { ALICE, BOB, heldOf } from "./fakesyncserver.testkit";
import { heldStoreExists } from "./idbcache";
import { heldAtRest, offlineUnlockKeys, openingCache } from "./policyWipeHeldSeam";
import { bobHoldsFamily, DAY, nextOpening, ruleForbids } from "./policywipe-held.testkit";

/** The wipe an end of the session the person did not ask for makes (App.signOut, not the person's own). */
const notOwnEnd = (userId: string): Promise<unknown> => wipeVaultCache(userId, { keepHeld: true });

/** Bob's held copy of [vaultId] at rest, by its day; undefined where none is kept. */
const bobsDay = async (vaultId: string): Promise<number | undefined> => (await heldAtRest(BOB)).find((h) => h.vaultId === vaultId && !h.setAside)?.expungeAt;

describe("a held store kept after an end the person did not ask for still ends on its day", () => {
  beforeAll(async () => {
    await initSodium();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("kept the day before its day, gone the day after, at the app's start, and the held store with it", async () => {
    const { bob, old, expungeAt } = await bobHoldsFamily();
    await ruleForbids(bob);
    await notOwnEnd(BOB);
    expect(await bobsDay(old), "rig: kept through the rule's removal and the end").toBe(expungeAt);
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(expungeAt - DAY);
    await expireHeldCopies();
    expect(await bobsDay(old), "kept until its day").toBe(expungeAt);
    vi.setSystemTime(expungeAt + DAY);
    await expireHeldCopies();
    expect(await heldAtRest(BOB), "gone after its day").toEqual([]);
    expect(await heldStoreExists(BOB), "the held store went with its last held copy").toBe(false);
  });

  it("as in the copy's own holding area, a held copy with a change parked in it is not removed at its day; one without is", async () => {
    freshBrowser();
    const KEEPS = "vault-shared-keeps";
    await heldStoreWith([heldCopy(SHARED, [], Date.now() - HELD_DAY), heldCopy(KEEPS, [change("p1", KEEPS)], Date.now() - HELD_DAY)]);
    await notOwnEnd(U);
    expect(await heldVaultsAtRest(), "rig: both kept through the end").toEqual([KEEPS, SHARED].sort());
    await expireHeldCopies();
    expect(await heldVaultsAtRest(), "only the one with a parked change stays").toEqual([KEEPS]);
  });
});

describe("a held store kept after an end the person did not ask for opens only at an opening with the server, of the same account", () => {
  beforeAll(async () => {
    await initSodium();
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("no unlock without the server finds keys; another account's opening reads none of it; the same account's opening with the server reads it", async () => {
    const { server, bob, old } = await bobHoldsFamily();
    await ruleForbids(bob);
    await notOwnEnd(BOB);
    expect(await bobsDay(old), "rig: kept through the rule's removal and the end").not.toBeUndefined();
    expect(await offlineUnlockKeys(BOB), "nothing kept here opens the account or its held copy without the server").toBeNull();
    const alices = await openingCache(ALICE);
    try {
      expect((await alices.heldVaults()).map((h) => h.vault.vaultId), "another account's opening reads none of Bob's held copies").toEqual([]);
    } finally {
      alices.close();
    }
    const again = await nextOpening(server, bob);
    expect(heldOf(again), "Bob's opening with the server reads it").toEqual([old]);
  });

  it("the server's end under the rule keeps no session record to unlock: the way back is a sign-in", async () => {
    const { bob } = await bobHoldsFamily();
    await ruleForbids(bob);
    saveSession({ baseUrl: "https://vault.example.org", userId: BOB, personalVaultId: bob.account.personalVaultId, email: "bob@example.com", tokens: { accessToken: "a", refreshToken: "r" } });
    expect(endSessionByServer(null, "expired").kind, "the server's end is the sign-out, which clears the record").toBe("sign_out");
  });
});
