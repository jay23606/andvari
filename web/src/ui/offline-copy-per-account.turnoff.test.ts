import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB } from "../vault/fakesyncserver.testkit";
import { readWaiting } from "../vault/idbcache";
import { senderForCopy } from "../vault/policywipe";
import {
  aliceWithOfflineEdits,
  allPushes,
  heldAtServer,
  household,
  type Household,
  lock,
  offline,
  oneMoreWaiting,
  online,
  openAccount,
  pushesTo,
  tabOf,
  waitingIn,
} from "./offline-copy-per-account.testkit";
import { declineOfferFor, turnOwnCopyOff, turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import { applyOrgOfflineCachePolicy, copyChosenHere, offlineCopyExists, shouldOfferCacheNudge } from "./session";
import { signOutAsk } from "./SignOutLink";

/**
 * Alice turns her OWN offline copy off in Settings while changes she made offline wait in it. As the server's policy
 * wipe already does, the changes are sent once first and counted: how many the server took, how many it did not
 * (refused, or no connection). Nothing is wiped while any is left unsent, unless Alice confirms with that count shown,
 * and a count that moved since she saw it asks again. Offline at that moment, nothing is wiped and her choice waits:
 * her next opening sends them. Only Alice's own session can do any of this to Alice's copy.
 */

/**
 * How many changes for [vaultId] [who]'s store concluded as refused by the server, by its own road for a refusal
 * (the queue's denial classified after a pull, the edit put back) and said in its own notice of that refusal.
 */
function refusedByStore(who: { store: { notices(): readonly unknown[] } }, vaultId: string): number {
  let n = 0;
  for (const raw of who.store.notices()) {
    const notice = raw as { kind?: unknown; vaultId?: unknown; parkedCount?: unknown };
    if (notice.kind === "write-refused" && notice.vaultId === vaultId && typeof notice.parkedCount === "number") n += notice.parkedCount;
  }
  return n;
}

beforeAll(async () => {
  await initSodium();
});
let h: Household;
beforeEach(() => {
  h = household();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("turning one's own copy off sends what waits once, counts, then wipes", () => {
  it("with the server reachable: the three changes are sent once and the server holds them; then the copy is wiped, and only Alice's choice changed", async () => {
    await turnOwnCopyOn(BOB);
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const personal = alice.who.profile.personalVaultId;

    const off = await turnOwnCopyOff(ALICE, tabOf(h.server, alice));

    expect(off).toEqual({ gone: true, sent: 3, notSent: 0 });
    expect(heldAtServer(h.server, waiting), "the server holds each of the three").toEqual(waiting);
    expect(pushesTo(h.server, personal), "each was sent once").toBe(3);
    expect(await offlineCopyExists(ALICE), "the copy is gone").toBe(false);
    expect(copyChosenHere(ALICE)).toBe(false);
    expect(shouldOfferCacheNudge(ALICE), "Alice answered: she is not asked again").toBe(false);
    expect(copyChosenHere(BOB), "Bob's yes is his and stands").toBe(true);
    lock(alice);
  });

  it("the server refuses one: two are sent, and the refused one is never dropped without a word", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const refused = waiting[0]!;
    h.server.denyRow = (m) => m.mutationId === refused;
    const tab = tabOf(h.server, alice);
    const personal = alice.who.profile.personalVaultId;

    const first = await turnOwnCopyOff(ALICE, tab);

    expect(heldAtServer(h.server, waiting), "the server holds the other two").toEqual(waiting.slice(1));
    expect(first.sent, "two were sent").toBe(2);
    const stillWaiting = (await waitingIn(ALICE))?.includes(refused) === true;
    const concluded = refusedByStore(alice.who, personal);
    // Either road is accepted; dropping the refused change with no word is not.
    expect(stillWaiting || concluded > 0, "the refused change is still in the copy, or the store concluded it as refused").toBe(true);

    if (stillWaiting) {
      // (a) It still waits: counted as not sent, and nothing is wiped until Alice confirms with that count.
      expect(first).toEqual({ gone: false, sent: 2, notSent: 1 });
      expect(await offlineCopyExists(ALICE), "nothing was wiped").toBe(true);

      const confirmed = await turnOwnCopyOff(ALICE, tab, { notSent: first.notSent });

      expect(confirmed.gone, "confirmed with the count shown: wiped").toBe(true);
      expect(confirmed.notSent, "the count said is still the one that is lost").toBe(1);
      expect(await offlineCopyExists(ALICE)).toBe(false);
    } else {
      // (b) The store concluded it as refused by its own road before the count, and said so in its own notice: then
      // nothing waits, and the copy goes.
      expect(concluded, "the store's notice counts the one refused change").toBe(1);
      expect(first).toEqual({ gone: true, sent: 2, notSent: 0 });
      expect(await offlineCopyExists(ALICE)).toBe(false);
    }
    lock(alice);
  });

  it("offline at that moment: nothing is wiped, the three are counted as not sent, and Alice's next opening sends them once", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const profile = alice.who.profile;
    offline(h.server);

    const off = await turnOwnCopyOff(ALICE, tabOf(h.server, alice));

    expect(off).toEqual({ gone: false, sent: 0, notSent: 3 });
    expect(await offlineCopyExists(ALICE), "nothing was wiped").toBe(true);
    expect(await waitingIn(ALICE), "the three still wait in the copy").toEqual(waiting);
    lock(alice);

    online(h.server);
    const again = await openAccount(h.server, h.alice, profile);
    expect(again.cache.durable, "her choice waited: the opening finds her copy").toBe(true);
    expect(heldAtServer(h.server, waiting), "the server holds the three").toEqual(waiting);
    expect(pushesTo(h.server, profile.personalVaultId), "each was sent once").toBe(3);
    lock(again);
  });

  it("offline, and Alice confirms with the count shown: the copy is wiped, the count said is the three, and only her choice changed", async () => {
    await turnOwnCopyOn(BOB);
    const { alice } = await aliceWithOfflineEdits(h);
    offline(h.server);
    const tab = tabOf(h.server, alice);

    const first = await turnOwnCopyOff(ALICE, tab);
    expect(first.gone, "not wiped before the confirm").toBe(false);
    expect(first.notSent).toBe(3);

    const confirmed = await turnOwnCopyOff(ALICE, tab, { notSent: first.notSent });

    expect(confirmed).toEqual({ gone: true, sent: 0, notSent: 3 });
    expect(await offlineCopyExists(ALICE)).toBe(false);
    expect(copyChosenHere(ALICE)).toBe(false);
    expect(copyChosenHere(BOB), "Bob's yes is his and stands").toBe(true);
    lock(alice);
  });

  it("a confirm over a count that moved since it was shown wipes nothing and asks again with the new count", async () => {
    const { alice } = await aliceWithOfflineEdits(h);
    offline(h.server);
    const tab = tabOf(h.server, alice);

    const first = await turnOwnCopyOff(ALICE, tab);
    expect(first.notSent).toBe(3);
    await oneMoreWaiting(ALICE, alice.who.profile.personalVaultId); // another tab of Alice's, meanwhile

    const stale = await turnOwnCopyOff(ALICE, tab, { notSent: 3 });

    expect(stale).toEqual({ gone: false, sent: 0, notSent: 4 });
    expect(await offlineCopyExists(ALICE), "nothing was wiped").toBe(true);

    const confirmed = await turnOwnCopyOff(ALICE, tab, { notSent: 4 });
    expect(confirmed.gone).toBe(true);
    expect(confirmed.notSent).toBe(4);
    lock(alice);
  });

  it("with nothing waiting the copy goes at once, nothing is sent, and none is counted", async () => {
    await turnOwnCopyOn(ALICE);
    const alice = await openAccount(h.server, h.alice);
    expect(alice.cache.durable, "rig: Alice's copy is on").toBe(true);

    const off = await turnOwnCopyOff(ALICE, tabOf(h.server, alice));

    expect(off).toEqual({ gone: true, sent: 0, notSent: 0 });
    expect(allPushes(h.server), "no request was made").toBe(0);
    expect(await offlineCopyExists(ALICE)).toBe(false);
    lock(alice);
  });
});

describe("only an account's own session reaches its copy", () => {
  it("a turn-off of Alice's copy asked from Bob's tab sends nothing under Bob's session and wipes nothing, even with Alice's count given; her next opening sends her changes", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const profile = alice.who.profile;
    lock(alice);
    await turnOwnCopyOn(BOB);
    const bob = await openAccount(h.server, h.bob);
    const bobsTab = tabOf(h.server, bob);
    const before = allPushes(h.server);

    await turnOwnCopyOff(ALICE, bobsTab).catch(() => null);
    await turnOwnCopyOff(ALICE, bobsTab, { notSent: 3 }).catch(() => null);

    expect(allPushes(h.server), "nothing was sent").toBe(before);
    expect(await waitingIn(ALICE), "Alice's three still wait in her copy").toEqual(waiting);
    expect(copyChosenHere(ALICE), "Alice's yes stands").toBe(true);
    lock(bob);

    const again = await openAccount(h.server, h.alice, profile);
    expect(again.cache.durable).toBe(true);
    expect(heldAtServer(h.server, waiting)).toEqual(waiting);
    lock(again);
  });

  it("Bob turning his own copy off touches nothing of Alice's: her changes stay in her copy and none is sent", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const alicesVault = alice.who.profile.personalVaultId;
    lock(alice);
    await turnOwnCopyOn(BOB);
    const bob = await openAccount(h.server, h.bob);

    await turnOwnCopyOff(BOB, tabOf(h.server, bob));
    lock(bob);

    expect(await waitingIn(ALICE)).toEqual(waiting);
    expect(pushesTo(h.server, alicesVault)).toBe(0);
  });
});

describe("what stays as it is", () => {
  it("the server's policy wipe still sends once, counts, then wipes", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const personal = alice.who.profile.personalVaultId;
    lock(alice); // a start of the app reads the policy before any vault is open
    const tokens = { accessToken: "a-alice", refreshToken: "r-alice" };
    const client = { getTokens: () => tokens, boundUserId: ALICE as string | null };
    const mayWrite = (vaultId: string): boolean => vaultId === personal; // what the session record of Alice names

    const notice = await applyOrgOfflineCachePolicy(false, ALICE, { send: senderForCopy(client, h.server.wireFor(ALICE), ALICE, mayWrite), server: "Family", mayWrite });

    expect(notice).toEqual({ server: "Family", unsent: 0, unsure: 0, held: 0, parked: 0 });
    expect(heldAtServer(h.server, waiting)).toEqual(waiting);
    expect(pushesTo(h.server, personal), "each was sent once").toBe(3);
    expect((await readWaiting(ALICE)).kind, "then the copy was wiped").toBe("none");
  });

  it("the sign-out of an account with changes waiting still warns with their count, after another account declined", async () => {
    const { alice } = await aliceWithOfflineEdits(h);
    lock(alice);
    await declineOfferFor(BOB);

    const ask = await signOutAsk(ALICE);

    expect(ask, "the sign-out asks first").not.toBeNull();
    expect(ask?.unsent, "with the count of what is lost").toBe(3);
    expect(await signOutAsk(BOB), "Bob keeps nothing here: his sign-out asks nothing").toBeNull();
  });
});
