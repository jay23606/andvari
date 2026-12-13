import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, type Profile } from "../vault/fakesyncserver.testkit";
import {
  aliceWithOfflineEdits,
  CAROL,
  EDITS,
  heldAtServer,
  household,
  type Household,
  lock,
  login,
  names,
  OLD_BROWSER_WIDE_NO,
  openAccount,
  pushesTo,
  tabOf,
  waitingIn,
} from "./offline-copy-per-account.testkit";
import { declineOfferFor, startOfApp, turnOwnCopyOff, turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import { offlineCopyExists, shouldOfferCacheNudge, unsentChangeCount } from "./session";

/**
 * A family computer, one browser. Alice keeps an offline copy; while the Wi-Fi is down she edits three logins, which the
 * real store keeps in her copy, and she locks. Then another member of the household answers "no" for themselves. At
 * Alice's next opening her copy is found, her three changes are sent once, the server holds them, and her vault shows
 * them. Over the real store, the real copy in IndexedDB and the fake server; the copy is opened as the vault's own
 * opening opens it.
 */

/** Alice opens her vault again with the server reachable: her copy, her three changes sent once, the server holding them. */
async function alicesNextOpeningSendsHerChanges(h: Household, profile: Profile, waiting: readonly string[]): Promise<void> {
  const again = await openAccount(h.server, h.alice, profile);
  try {
    expect(again.cache.durable, "Alice's opening finds her copy").toBe(true);
    const personal = again.who.profile.personalVaultId;
    expect(heldAtServer(h.server, waiting), "the server holds each of her three changes").toEqual([...waiting]);
    expect(pushesTo(h.server, personal), "each was sent once").toBe(waiting.length);
    expect(names(again.who).sort(), "her vault shows her edits").toEqual([...EDITS].sort());
    expect(await waitingIn(ALICE), "nothing of them waits any more, so no later opening sends them again").toEqual([]);
    expect(await unsentChangeCount(ALICE)).toBe(0);
  } finally {
    lock(again);
  }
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

describe("another account's no never strands Alice's offline changes", () => {
  it("Bob signs in on the same browser and declines the one-time offer: Alice's next opening sends her three changes once and the server holds them", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const profile = alice.who.profile;
    lock(alice);

    const bob = await openAccount(h.server, h.bob);
    expect(bob.cache.durable, "rig: Bob keeps no copy").toBe(false);
    expect(shouldOfferCacheNudge(BOB), "rig: Bob is offered one").toBe(true);
    await declineOfferFor(BOB);
    lock(bob);

    await alicesNextOpeningSendsHerChanges(h, profile, waiting);
  });

  it("Bob turns his own copy off in Settings: Alice's next opening sends her three changes once and the server holds them", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const profile = alice.who.profile;
    lock(alice);

    await turnOwnCopyOn(BOB);
    const bob = await openAccount(h.server, h.bob);
    expect(bob.cache.durable, "rig: Bob's copy is on").toBe(true);
    await bob.who.store.save(null, login("Bob's bike"));
    const off = await turnOwnCopyOff(BOB, tabOf(h.server, bob));
    expect(off.gone, "rig: Bob had nothing waiting, so his copy is gone").toBe(true);
    expect(await offlineCopyExists(BOB)).toBe(false);
    lock(bob);

    expect(await waitingIn(ALICE), "Bob's switch touched nothing of Alice's").toEqual(waiting);
    await alicesNextOpeningSendsHerChanges(h, profile, waiting);
  });

  it("an older version of the app left the browser-wide no on this browser: Alice's copy with unsent changes still opens and sends them; Carol, who keeps no copy, stays without one", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const profile = alice.who.profile;
    lock(alice);
    localStorage.setItem(OLD_BROWSER_WIDE_NO, String(Date.now())); // Bob's no, as an earlier version wrote it

    await startOfApp(null);
    await startOfApp(CAROL);
    const carol = await openAccount(h.server, h.carol);
    expect(carol.cache.durable, "Carol keeps no copy").toBe(false);
    expect(shouldOfferCacheNudge(CAROL), "the older no stands for Carol: she is not asked").toBe(false);
    lock(carol);
    expect(await offlineCopyExists(CAROL)).toBe(false);

    await startOfApp(ALICE);
    await alicesNextOpeningSendsHerChanges(h, profile, waiting);
  });
});

describe("no account opens or sends another account's copy", () => {
  it("Bob's own opening, with his copy on, never reads or sends Alice's waiting changes", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const alicesVault = alice.who.profile.personalVaultId;
    lock(alice);

    await turnOwnCopyOn(BOB);
    const bob = await openAccount(h.server, h.bob);
    expect(bob.cache.durable).toBe(true);
    expect((await bob.cache.pending()).map((m) => m.mutationId), "Bob's copy holds nothing of Alice's").toEqual([]);
    expect(names(bob.who), "Bob's vault shows nothing of Alice's").toEqual([]);
    lock(bob);

    expect(pushesTo(h.server, alicesVault), "nothing of Alice's was sent by Bob's session").toBe(0);
    expect(await waitingIn(ALICE), "Alice's changes still wait in her copy").toEqual(waiting);
  });
});
