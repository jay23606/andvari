import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import {
  fill,
  OFFLINE_COPY_OFF_ARMED_LABEL,
  OFFLINE_COPY_OFF_KEEP,
  OFFLINE_COPY_OFF_SENT_MANY,
  OFFLINE_COPY_OFF_WAITS,
  UNSENT_LOST_MANY,
  UNSENT_LOST_ONE,
  UNSENT_SEND_FIRST_FAILED,
} from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { aliceWithOfflineEdits, heldAtServer, household, type Household, lock, offline, oneMoreWaiting, type Session, tabOf } from "./offline-copy-per-account.testkit";
import { copyChosenHere, offlineCopyExists, turnOffWaits } from "./session";
import { OfflineCopyCard } from "./Settings";

/**
 * Settings' switch turned off for this account's own offline copy, drawn over the real store and copy (the household rig
 * of the per-account tests): what waits is sent once and counted first. All sent: the copy goes and the line says how
 * many were sent. Not all sent: the lines say why and how many, under the switch, with the armed turn-off and the keep
 * buttons; offline, the line says nothing was sent and the turn-off waits for the next opening. Keep withdraws it.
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

/** Alice's Settings card over her open vault, whose copy holds her three offline edits. */
async function card(alice: Session): Promise<Drawn> {
  drawn = await draw(createElement(OfflineCopyCard, { store: alice.who.store, userId: ALICE, ownCopyTab: () => tabOf(h.server, alice) }));
  await vi.waitFor(() => expect(drawn!.page.querySelector("input[type=checkbox]")).not.toBeNull(), { timeout: 10_000, interval: 10 });
  return drawn;
}

const text = (d: Drawn): string => d.page.textContent ?? "";
const switchOf = (d: Drawn): HTMLInputElement => d.page.querySelector("input[type=checkbox]") as HTMLInputElement;
/** The polite region the card speaks through (BL-1): what a screen reader hears. */
const spoken = (d: Drawn): string => [...d.page.querySelectorAll("[aria-live]")].map((e) => e.textContent ?? "").join(" ");

/** The person turns the switch off, and the card settles on what it then says. */
async function turnTheSwitchOff(d: Drawn, until: (t: string) => boolean): Promise<void> {
  expect(switchOf(d).checked, "the switch is on").toBe(true);
  await click(switchOf(d));
  await vi.waitFor(() => expect(until(text(d))).toBe(true), { timeout: 30_000, interval: 20 });
  await settle();
}

describe("Settings: turning this account's own offline copy off", () => {
  it("online: the three are sent once, the copy goes, and the line says three were sent", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const d = await card(alice);
    const sent = fill(OFFLINE_COPY_OFF_SENT_MANY, "3");

    await turnTheSwitchOff(d, (t) => t.includes(sent));

    expect(heldAtServer(h.server, waiting), "the server holds the three").toEqual(waiting);
    expect(await offlineCopyExists(ALICE), "the copy is gone").toBe(false);
    expect(switchOf(d).checked, "the switch reads off").toBe(false);
    expect(buttonsNamed(d.page, OFFLINE_COPY_OFF_ARMED_LABEL), "nothing is asked").toEqual([]);
    expect(spoken(d)).toContain(sent);
    lock(alice);
  }, 120_000);

  it("offline: nothing is removed, the lines say nothing was sent and how many wait, and the turn-off waits", async () => {
    const { alice } = await aliceWithOfflineEdits(h);
    offline(h.server);
    const d = await card(alice);

    await turnTheSwitchOff(d, (t) => t.includes(OFFLINE_COPY_OFF_WAITS));

    const lines = `${OFFLINE_COPY_OFF_WAITS} ${fill(UNSENT_LOST_MANY, "3")}`;
    expect(text(d)).toContain(lines);
    expect(text(d)).not.toContain(UNSENT_SEND_FIRST_FAILED);
    expect(spoken(d), "the screen reader hears the same lines").toContain(lines);
    buttonNamed(d.page, OFFLINE_COPY_OFF_ARMED_LABEL);
    buttonNamed(d.page, OFFLINE_COPY_OFF_KEEP);
    expect(await offlineCopyExists(ALICE), "nothing was removed").toBe(true);
    expect(turnOffWaits(ALICE), "the turn-off waits for the next opening").toBe(true);
    expect(copyChosenHere(ALICE), "the copy is still on until then").toBe(true);
    expect(switchOf(d).checked, "the switch reads off").toBe(false);
    lock(alice);
  }, 120_000);

  it("offline, then Keep the offline copy: the turn-off no longer waits and the switch reads on again", async () => {
    const { alice } = await aliceWithOfflineEdits(h);
    offline(h.server);
    const d = await card(alice);
    await turnTheSwitchOff(d, (t) => t.includes(OFFLINE_COPY_OFF_WAITS));

    await click(buttonNamed(d.page, OFFLINE_COPY_OFF_KEEP));
    await vi.waitFor(() => expect(switchOf(d).checked).toBe(true), { timeout: 10_000, interval: 10 });

    expect(turnOffWaits(ALICE), "withdrawn").toBe(false);
    expect(text(d)).not.toContain(OFFLINE_COPY_OFF_WAITS);
    expect(buttonsNamed(d.page, OFFLINE_COPY_OFF_ARMED_LABEL)).toEqual([]);
    expect(await offlineCopyExists(ALICE)).toBe(true);
    expect(copyChosenHere(ALICE)).toBe(true);
    lock(alice);
  }, 120_000);

  it("offline, then the armed button: the copy goes at the count shown, and nothing waits any more", async () => {
    const { alice } = await aliceWithOfflineEdits(h);
    offline(h.server);
    const d = await card(alice);
    await turnTheSwitchOff(d, (t) => t.includes(OFFLINE_COPY_OFF_WAITS));

    await click(buttonNamed(d.page, OFFLINE_COPY_OFF_ARMED_LABEL));
    await vi.waitFor(async () => expect(await offlineCopyExists(ALICE)).toBe(false), { timeout: 30_000, interval: 20 });
    await settle();

    expect(turnOffWaits(ALICE)).toBe(false);
    expect(copyChosenHere(ALICE)).toBe(false);
    expect(buttonsNamed(d.page, OFFLINE_COPY_OFF_ARMED_LABEL)).toEqual([]);
    expect(text(d)).toContain("Offline copy removed from this device.");
    lock(alice);
  }, 120_000);

  it("a count that moved before the armed click: nothing is removed, the new count shows, and the next click removes at it", async () => {
    const { alice } = await aliceWithOfflineEdits(h);
    offline(h.server);
    const d = await card(alice);
    await turnTheSwitchOff(d, (t) => t.includes(fill(UNSENT_LOST_MANY, "3")));
    await oneMoreWaiting(ALICE, alice.who.profile.personalVaultId); // another tab of Alice's, meanwhile

    await click(buttonNamed(d.page, OFFLINE_COPY_OFF_ARMED_LABEL));
    await vi.waitFor(() => expect(text(d)).toContain(fill(UNSENT_LOST_MANY, "4")), { timeout: 30_000, interval: 20 });

    expect(await offlineCopyExists(ALICE), "nothing was removed").toBe(true);
    await click(buttonNamed(d.page, OFFLINE_COPY_OFF_ARMED_LABEL));
    await vi.waitFor(async () => expect(await offlineCopyExists(ALICE)).toBe(false), { timeout: 30_000, interval: 20 });
    lock(alice);
  }, 120_000);

  it("the server refuses one: two are sent, and the lines say not every change could be sent and the one that waits", async () => {
    const { alice, waiting } = await aliceWithOfflineEdits(h);
    const refused = waiting[0]!;
    h.server.denyRow = (m) => m.mutationId === refused;
    const d = await card(alice);

    await turnTheSwitchOff(d, (t) => t.includes(UNSENT_SEND_FIRST_FAILED));

    expect(text(d)).toContain(`${UNSENT_SEND_FIRST_FAILED} ${UNSENT_LOST_ONE}`);
    expect(text(d)).not.toContain(OFFLINE_COPY_OFF_WAITS);
    expect(heldAtServer(h.server, waiting)).toEqual(waiting.slice(1));
    expect(await offlineCopyExists(ALICE), "nothing was removed").toBe(true);
    expect(turnOffWaits(ALICE), "the server was reached: nothing waits for a later opening").toBe(false);
    buttonNamed(d.page, OFFLINE_COPY_OFF_ARMED_LABEL);
    buttonNamed(d.page, OFFLINE_COPY_OFF_KEEP);
    lock(alice);
  }, 120_000);
});
