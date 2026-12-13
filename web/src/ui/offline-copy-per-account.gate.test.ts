import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, FakeSyncServer } from "../vault/fakesyncserver.testkit";
import { readWaiting } from "../vault/idbcache";
import { ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import { CAROL, household, OLD_BROWSER_WIDE_NO, oneMoreWaiting } from "./offline-copy-per-account.testkit";
import { declineOfferFor, openCopyAsTheVaultDoes, startOfApp, type Tab, turnOwnCopyOff, turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import { copyAsItIs } from "./opensession";
import { copyChosenHere, offlineCopyExists, shouldOfferCacheNudge, webCacheEnabled } from "./session";

/**
 * On a browser that several people use, whether this browser keeps an offline copy is each account's own answer: one
 * account's "no" (a declined offer, or its copy turned off in Settings) and one account's "yes" never change another
 * account's choice. The opening of the vault finds an account's copy by that account's answer alone, so a copy that
 * holds unsent changes is never hidden by someone else's "no". An older browser-wide "no" left by an earlier version
 * still holds for accounts that keep no copy here; an account whose own copy holds unsent changes is not shut out by it.
 *
 * These cases read the gate and the opening's opener with no store; the store's side (the changes sent once, the server
 * holding them) is in offline-copy-per-account.store.test.ts, the turn-off in offline-copy-per-account.turnoff.test.ts.
 */

/** A vault id the waiting changes of these cases name (the gate never reads it). */
const SOME_VAULT = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";

/** The ids of the changes waiting in the copy the vault's own opening finds for [userId]; null where it finds none. */
async function openedWaiting(userId: string): Promise<string[] | null> {
  const cache = await openCopyAsTheVaultDoes(userId);
  try {
    if (!cache.durable) return null;
    return (await cache.pending()).map((m) => m.mutationId);
  } finally {
    cache.close();
  }
}

/** Bob's tab with no vault open, for a turn-off of his own copy (he keeps nothing that waits). */
function bobsTab(): Tab {
  const tokens = { accessToken: "a-bob", refreshToken: "r-bob" };
  return { client: { getTokens: () => tokens, boundUserId: BOB }, wire: new FakeSyncServer().wireFor(BOB), store: null, mayWrite: () => true };
}

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  household();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("one account's answer about the offline copy is its own", () => {
  it("Bob declining the one-time offer leaves Alice's copy on, and the opening still finds it with the change that waits in it", async () => {
    await turnOwnCopyOn(ALICE);
    const waiting = await oneMoreWaiting(ALICE, SOME_VAULT);
    expect(shouldOfferCacheNudge(BOB), "rig: Bob is offered the copy once").toBe(true);

    await declineOfferFor(BOB);

    expect(copyChosenHere(ALICE), "Alice's own yes stands").toBe(true);
    expect(webCacheEnabled(ALICE)).toBe(true);
    expect((await copyAsItIs(ALICE)).kind, "the screens' read of Alice's copy finds it").toBe("read");
    expect(await openedWaiting(ALICE), "the vault's opening finds Alice's copy and the change waiting in it").toEqual([waiting]);
    // Bob's answer is his: no copy for him, and he is not asked again.
    expect(webCacheEnabled(BOB)).toBe(false);
    expect(shouldOfferCacheNudge(BOB)).toBe(false);
  });

  it("Bob declining does not answer for Alice: she is still asked once, and nothing is kept for her until she answers", async () => {
    await declineOfferFor(BOB);

    expect(shouldOfferCacheNudge(ALICE), "Alice gets her own one-time question").toBe(true);
    expect(webCacheEnabled(ALICE)).toBe(false);
    expect(await openedWaiting(ALICE)).toBeNull();
    expect(await offlineCopyExists(ALICE), "asking made no copy").toBe(false);
  });

  it("Bob turning his own copy on does not undo Alice's no: she is not asked again and nothing is kept for her", async () => {
    await declineOfferFor(ALICE);

    await turnOwnCopyOn(BOB);

    expect(webCacheEnabled(BOB)).toBe(true);
    expect(shouldOfferCacheNudge(ALICE), "Alice's no stands").toBe(false);
    expect(webCacheEnabled(ALICE)).toBe(false);
    expect(await openedWaiting(ALICE)).toBeNull();
    expect(await offlineCopyExists(ALICE), "no copy was made for Alice").toBe(false);
  });

  it("Bob turning his own copy off in Settings leaves Alice's copy on, with the change that waits in it", async () => {
    await turnOwnCopyOn(ALICE);
    await turnOwnCopyOn(BOB);
    const waiting = await oneMoreWaiting(ALICE, SOME_VAULT);

    await turnOwnCopyOff(BOB, bobsTab());

    expect(copyChosenHere(ALICE), "Alice's own yes stands").toBe(true);
    expect(await openedWaiting(ALICE)).toEqual([waiting]);
    expect(copyChosenHere(BOB), "Bob's copy is off for Bob").toBe(false);
    expect(shouldOfferCacheNudge(BOB), "Bob answered: he is not asked again").toBe(false);
  });
});

describe("a browser that carries the older browser-wide no", () => {
  it("an account whose own copy holds unsent changes is not shut out by it: after a start of the app its copy is found, with what waits", async () => {
    await turnOwnCopyOn(ALICE);
    const waiting = await oneMoreWaiting(ALICE, SOME_VAULT);
    localStorage.setItem(OLD_BROWSER_WIDE_NO, String(Date.now())); // left by an earlier version, on someone else's no

    await startOfApp(null);
    await startOfApp(ALICE);

    expect((await copyAsItIs(ALICE)).kind).toBe("read");
    expect(await openedWaiting(ALICE), "Alice's copy opens with the change waiting in it").toEqual([waiting]);
    expect((await readWaiting(ALICE)).kind, "nothing of it was wiped").toBe("read");
  });

  it("the same for a copy kept from before this browser asked for a yes: the unsent changes in it are found, not hidden", async () => {
    const waiting = await oneMoreWaiting(ALICE, SOME_VAULT); // a copy, and no yes of Alice's written here
    localStorage.setItem(OLD_BROWSER_WIDE_NO, String(Date.now()));

    await startOfApp(ALICE);

    expect(await openedWaiting(ALICE)).toEqual([waiting]);
  });

  it("an account that keeps no copy here keeps the older no: it is not asked, and no copy is made for it", async () => {
    localStorage.setItem(OLD_BROWSER_WIDE_NO, String(Date.now()));

    await startOfApp(null);
    await startOfApp(CAROL);

    expect(shouldOfferCacheNudge(CAROL)).toBe(false);
    expect(webCacheEnabled(CAROL)).toBe(false);
    expect(await openedWaiting(CAROL)).toBeNull();
    expect(await offlineCopyExists(CAROL), "no copy was made").toBe(false);
  });
});

describe("what stays as it is", () => {
  it("an account with no copy that declines stays without one", async () => {
    await declineOfferFor(CAROL);

    expect(shouldOfferCacheNudge(CAROL)).toBe(false);
    expect(webCacheEnabled(CAROL)).toBe(false);
    expect(await openedWaiting(CAROL)).toBeNull();
    expect(await offlineCopyExists(CAROL), "no copy was made").toBe(false);
  });

  it("an account's own no and own yes still work: its no closes its copy, its later yes opens it", async () => {
    await declineOfferFor(ALICE);
    expect(webCacheEnabled(ALICE)).toBe(false);
    expect(shouldOfferCacheNudge(ALICE)).toBe(false);

    await turnOwnCopyOn(ALICE);
    expect(webCacheEnabled(ALICE)).toBe(true);
  });

  it("the server's rule that forbids the copy still beats every account's yes, and nobody is offered one", async () => {
    await turnOwnCopyOn(ALICE);
    localStorage.setItem(ORG_CACHE_OFF_KEY, "1");

    expect(webCacheEnabled(ALICE)).toBe(false);
    expect(shouldOfferCacheNudge(BOB)).toBe(false);
    expect(await openedWaiting(BOB)).toBeNull();
  });
});
