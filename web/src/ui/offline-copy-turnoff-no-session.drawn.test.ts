import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { OFFLINE_COPY_OFF_ARMED_LABEL, UNSENT_SEND_FIRST_FAILED, UNSENT_UNKNOWN } from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { household, type Household, lock, openAccount, type Session, tabOf } from "./offline-copy-per-account.testkit";
import { turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import type { OwnCopyTab } from "./session";
import { OfflineCopyCard } from "./Settings";

/**
 * Settings' switch turned off for Alice's own copy from a tab that holds no session of hers now (it ended), with nothing
 * waiting in the copy. Nothing can be sent or removed from there, and nothing waits: the card never says that not every
 * change could be sent, never says it can't tell, and shows no turn-off button that does nothing.
 */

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

const text = (d: Drawn): string => d.page.textContent ?? "";
const switchOf = (d: Drawn): HTMLInputElement => d.page.querySelector("input[type=checkbox]") as HTMLInputElement;

describe("Settings: the turn-off asked from a tab with no session of the account", () => {
  it("with nothing waiting, says nothing of changes not sent and shows no armed button", async () => {
    await turnOwnCopyOn(ALICE);
    const alice: Session = await openAccount(h.server, h.alice);
    expect(alice.cache.durable, "rig: Alice's copy is on").toBe(true);
    let asked = 0;
    const noSession = (): OwnCopyTab => {
      asked++;
      const tab = tabOf(h.server, alice);
      return { client: { getTokens: () => null, boundUserId: null } as unknown as OwnCopyTab["client"], wire: tab.wire, mayWrite: tab.mayWrite };
    };
    drawn = await draw(createElement(OfflineCopyCard, { store: alice.who.store, userId: ALICE, ownCopyTab: noSession }));
    const d = drawn;
    await vi.waitFor(() => expect(switchOf(d)).not.toBeNull(), { timeout: 10_000, interval: 10 });
    expect(switchOf(d).checked, "rig: the switch is on").toBe(true);

    await click(switchOf(d));
    await vi.waitFor(() => expect(asked).toBeGreaterThan(0), { timeout: 10_000, interval: 10 });
    await vi.waitFor(() => expect(switchOf(d).disabled).toBe(false), { timeout: 30_000, interval: 20 });
    await settle(10);

    expect(text(d)).not.toContain(UNSENT_SEND_FIRST_FAILED);
    expect(text(d)).not.toContain(UNSENT_UNKNOWN);
    expect(buttonsNamed(d.page, OFFLINE_COPY_OFF_ARMED_LABEL), "no armed button").toEqual([]);
    lock(alice);
  }, 120_000);
});
