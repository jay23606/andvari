import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { HeldOnlyCache, heldStoreExists } from "../vault/idbcache";
import { OFFLINE_COPY_REMOVED_NOW } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { heldCopy, SHARED } from "./offline-copy-held.testkit";
import { household, type Household, openAccount, type Session, tabOf } from "./offline-copy-per-account.testkit";
import { turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import { offlineCopyExists } from "./session";
import { OfflineCopyCard } from "./Settings";

/**
 * Settings' "Remove the offline copy now" is the account's own act, like the turn-off: the copy goes, and the held
 * copies a server's rule kept apart from it stay for their days. The line after it says the copy is made again at the
 * next unlock unless Offline copy is turned off, and, where held copies are kept, that they stay until their 30 days
 * end; where nothing is held, that last sentence is left out.
 */

/** The line's last sentence, which only a held copy kept here earns. */
const LAST = " Anything under Recently removed or Items set aside stays until its 30 days end.";

let h: Household;
let drawn: Drawn | null = null;

beforeAll(async () => {
  await initSodium();
  openPage();
  // React's page code reads the page's navigator when it is loaded: loaded now, before the rig stands in its own.
  await import("react-dom/client");
});
beforeEach(() => {
  h = household();
});
afterEach(async () => {
  if (drawn) await drawn.unmount();
  drawn = null;
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

/** Alice with her offline copy on and her vault open, nothing waiting in it. */
async function aliceOpen(): Promise<Session> {
  await turnOwnCopyOn(ALICE);
  const alice = await openAccount(h.server, h.alice);
  expect(alice.cache.durable, "rig: Alice's copy is on").toBe(true);
  return alice;
}

/** Alice's Settings card; she clicks "Remove the offline copy now", and the card settles on its line. */
async function removeNow(alice: Session): Promise<string> {
  drawn = await draw(createElement(OfflineCopyCard, { store: alice.who.store, userId: ALICE, ownCopyTab: () => tabOf(h.server, alice) }));
  await vi.waitFor(() => expect(drawn!.page.querySelector("input[type=checkbox]")).not.toBeNull(), { timeout: 10_000, interval: 10 });
  await vi.waitFor(() => buttonNamed(drawn!.page, "Remove the offline copy now"), { timeout: 10_000, interval: 10 });
  await click(buttonNamed(drawn.page, "Remove the offline copy now"));
  await vi.waitFor(() => expect(drawn!.page.textContent ?? "").toContain("Offline copy removed."), { timeout: 30_000, interval: 20 });
  await settle();
  return drawn.page.textContent ?? "";
}

describe("Settings: Remove the offline copy now", () => {
  it("held copies kept: the copy goes, the held store stays, and the whole line is said", async () => {
    const alice = await aliceOpen();
    await new HeldOnlyCache(ALICE).putHeld(heldCopy(SHARED, []));
    expect(await heldStoreExists(ALICE), "rig: a held copy is kept apart").toBe(true);

    const text = await removeNow(alice);

    expect(await offlineCopyExists(ALICE), "the copy is gone").toBe(false);
    expect(await heldStoreExists(ALICE), "the held store stays").toBe(true);
    expect(text).toContain(OFFLINE_COPY_REMOVED_NOW);
  });

  it("nothing held: the copy goes, and the line is said without its last sentence", async () => {
    const alice = await aliceOpen();

    const text = await removeNow(alice);

    expect(await offlineCopyExists(ALICE), "the copy is gone").toBe(false);
    expect(OFFLINE_COPY_REMOVED_NOW.endsWith(LAST), "rig: the line ends with the sentence left out").toBe(true);
    expect(text).toContain(OFFLINE_COPY_REMOVED_NOW.slice(0, -LAST.length));
    expect(text).not.toContain("Anything under Recently removed");
  });
});
