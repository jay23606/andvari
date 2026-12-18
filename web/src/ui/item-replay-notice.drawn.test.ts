// The notice of an item set aside, drawn by the real Vault component over the real store on the counter rig: its press
// opens the item's history inside the notice. Only the notice's words are an alert. The history, with a value shown in
// it, sits outside every live region, so a screen reader does not read the notice again, or a shown value, as rows go
// in; a failed load of the history is an alert of its own, said once.
import { afterAll, beforeAll, beforeEach, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BOB, freshDb } from "../vault/fakesyncserver.testkit";
import { itemAt, passwordAt } from "../vault/itemcounter.testkit";
import { type CheckRig, checkRig, putKvAt } from "../vault/itemcountercheck.testkit";
import { markRowKey } from "../vault/itemCounterCheckSeam";
import { ITEM_REPLAY_SEE_EARLIER_VERSIONS, itemReplayNotice } from "./copy";
import { buttonNamed, click, closePage } from "./dom.testkit";
import { drawVault, type DrawnVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
});
afterAll(async () => {
  await closePage();
});

/** What a screen reader reads out as it changes: an alert, or any region marked live. */
const LIVE = '[role="alert"], [role="status"], [role="log"], [aria-live]';

/**
 * Bob's browser keeps a mark it cannot read for an item it holds no version of, and the server serves the item at 7
 * over an earlier version at 5: the row is set aside and told. Drawn with the notice's history opened by its press.
 */
async function historyOpened(prepare: (g: CheckRig) => void = () => {}): Promise<{ screen: DrawnVault; strip: HTMLElement; words: string }> {
  const g = await checkRig();
  const one = crypto.randomUUID();
  await putKvAt(BOB, markRowKey(one), "5:x");
  const again = await g.reload();
  g.peerWrites(one, itemAt(5), 5);
  g.peerWrites(one, itemAt(7), 7);
  await again.store.sync();
  for (const n of again.store.notices().filter((n) => n.kind !== "item-replay")) again.store.dismissNotice(n.id);
  const words = again.store.notices().map((n) => itemReplayNotice(n).body);
  expect(words, "rig: one notice, of the item set aside").toHaveLength(1);
  prepare(g);
  const screen = await drawVault(again);
  await click(buttonNamed(screen.page, ITEM_REPLAY_SEE_EARLIER_VERSIONS));
  const strip = [...screen.page.querySelectorAll<HTMLElement>("div.msg")].find((d) => d.textContent?.includes("Hide earlier versions"));
  expect(strip, "rig: the history opens inside the notice").toBeDefined();
  return { screen, strip: strip!, words: words[0]! };
}

it("the alert holds the notice's words, and not the history with the value shown in it", async () => {
  const { screen, strip, words } = await historyOpened();
  const show = strip.querySelector<HTMLElement>(".history-row button.reveal");
  expect(show, "rig: the version at 5 has a password to show").not.toBeNull();
  await click(show!);
  const field = strip.querySelector<HTMLInputElement>(".history-row input")!;
  expect(field.value, "rig: the value is shown").toBe(passwordAt(5));
  expect([...strip.querySelectorAll(LIVE)].map((r) => [r.getAttribute("role"), r.textContent]), "one live region in the notice: its words").toEqual([["alert", words]]);
  expect(strip.matches(LIVE), "the notice's strip is not itself a live region").toBe(false);
  expect(strip.querySelector(".field")?.closest(LIVE) ?? null, "the history is outside every live region").toBeNull();
  expect(field.closest(LIVE), "and so is the shown value").toBeNull();
  expect(strip.className, "the notice is drawn as before, in the warning's tone").toBe("msg err");
  await screen.unmount();
});

it("a failed load of the history is an alert of its own, outside the words' alert", async () => {
  const { screen, strip, words } = await historyOpened((g) => {
    g.server.versionsFail = "fault";
  });
  const alerts = [...strip.querySelectorAll(LIVE)];
  expect(alerts.map((r) => [r.getAttribute("role"), r.textContent])).toEqual([
    ["alert", words],
    ["alert", "Couldn't load history from the server."],
  ]);
  expect(alerts[1]!.parentElement?.closest(LIVE) ?? null, "said once: it stands in no other live region").toBeNull();
  await screen.unmount();
});
