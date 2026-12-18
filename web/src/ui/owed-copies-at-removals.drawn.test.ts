import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, browser, type Browser, contact, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { CheckRig, CheckServer, triedOtherPuts } from "../vault/itemcountercheck.testkit";
import { webStorage } from "../vault/policywipe-held.testkit";
import { copiesOwedAtRest } from "../vault/store";
import { OFFLINE_COPY_OFF_ANYWAY_LABEL, OFFLINE_COPY_REMOVE_ANYWAY_LABEL, OWED_COPIES_AT_REST_REMOVED_ONE, OWED_COPIES_CARRIED_ONE, OWED_COPIES_REMOVE_ONE, offlineCopyRemovedNowText, UNSENT_SEND_FIRST } from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { webLocks } from "./offline-copy-per-account.testkit";
import { offlineCopyExists, type OwnCopyTab, setOfflineCopyEnabled } from "./session";
import { OfflineCopyCard } from "./Settings";

/**
 * Settings' own turn-off and "Remove the offline copy now", drawn over Bob's open page and his real offline copy, where
 * the copy keeps conflict copies Bob's page owes (the newer version of an item held here, which a served older one
 * displaced; its put got no answer): one the page holds, and one another page of this browser came to owe and left at
 * rest. The page sends its own once first. The question counts the copies apart from the changes: those that go with
 * the copy, then those the page keeps in its memory. After the removal only those that went with the copy are said; the
 * page's next sync sends the one it kept.
 */

let drawn: Drawn | null = null;

beforeAll(async () => {
  await initSodium();
  openPage();
  // React's page code reads the page's navigator when it is loaded: loaded now, before the rig stands in its own.
  await import("react-dom/client");
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  vi.stubGlobal("navigator", { locks: webLocks(), storage: { persist: async () => true, persisted: async () => true } });
  vi.spyOn(console, "warn").mockImplementation(() => undefined);
});
afterEach(async () => {
  if (drawn) await drawn.unmount();
  drawn = null;
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

const SERVER = "srv";
const CLIENT = { getTokens: (): unknown => ({}), boundUserId: BOB as string | null };
const everyVault = (): boolean => true;
/** A put of a conflict copy: a new row, sent with no base. */
const copyPut = (m: { op: string; baseItemRev?: number }): boolean => m.op === "put" && m.baseItemRev === 0;
/** The name of the item whose copy another page owes (the open page's is the kit's own, "Router"). */
const OTHER_NAME = "Printer";

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, on a check server that grades
 * puts as the server does and keeps old versions. Bob chose to keep an offline copy, and his page opens over it.
 */
async function rig(): Promise<CheckRig> {
  await setOfflineCopyEnabled(BOB, true);
  const server = new CheckServer();
  server.keepsTrash = true;
  server.grades = true;
  const a = person(ALICE);
  const b = person(BOB);
  const cache = await openVaultCache(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache });
  const shared = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(shared, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, shared);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind, "rig: Bob accepts the vault").toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, shared), "rig: Bob lists the vault").toBe(true);
  return new CheckRig(server, alice, bob, shared, true, cache);
}

/** Bob's open page owes the copy of its newer version of an item; the copy's put gets no answer. */
async function owedCopy(g: CheckRig): Promise<string> {
  const x = await g.itemSeenAt([2, 3, 5]);
  g.replay(x, 3, true);
  g.server.noAnswerFor = copyPut;
  await g.bob.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  expect(g.bob.store.copySourceOf(x), "rig: Bob's page holds the copy's source").not.toBeNull();
  return x;
}

/** Another page of this browser over the same copy comes to owe the copy of another item, and closes (see the node file). */
async function anotherPageOwes(g: CheckRig): Promise<string> {
  const cache = await openVaultCache(BOB);
  const other: Browser = await browser(g.server, g.bob.person, g.bob.contacts, { cache, again: g.bob.profile, sync: false });
  g.server.noAnswerFor = copyPut;
  await other.store.sync().catch(() => undefined);
  const y = await g.itemSeenAt([2, 3, 5], { by: [other], name: OTHER_NAME });
  g.replay(y, 3, true);
  await other.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  expect(other.store.copySourceOf(y), "rig: the other page owes its copy").not.toBeNull();
  other.store.close();
  cache.close();
  expect(g.bob.store.copySourceOf(y), "rig: the open page holds nothing of it").toBeNull();
  return y;
}

/** What Bob's open page holds to turn his own copy off from it, as App gives it to Settings. */
function ownTab(g: CheckRig): OwnCopyTab {
  const store = g.bob.store;
  return { client: CLIENT, wire: g.server.wireFor(BOB), mayWrite: everyVault, account: g.bob.account, owed: () => store.owedCopiesAtRemoval(), server: SERVER };
}

/**
 * The names of the rows of the shared vault the server holds that were not there in [before]: the copies made since.
 * (A page that syncs over a row served with the conflict flag makes that row's copy from the item's history as well,
 * whichever page owed it: this counts what the server holds, not why.)
 */
const newNames = (g: CheckRig, before: ReadonlySet<string>): string[] => g.liveRows().filter((r) => !before.has(r.itemId)).map((r) => g.openRow(r).name);

/** Bob's Settings card over his open page. */
async function card(g: CheckRig): Promise<Drawn> {
  drawn = await draw(createElement(OfflineCopyCard, { store: g.bob.store, userId: BOB, ownCopyTab: () => ownTab(g) }));
  await vi.waitFor(() => expect(drawn!.page.querySelector("input[type=checkbox]")).not.toBeNull(), { timeout: 10_000, interval: 10 });
  return drawn;
}

const text = (d: Drawn): string => d.page.textContent ?? "";
const switchOf = (d: Drawn): HTMLInputElement => d.page.querySelector("input[type=checkbox]") as HTMLInputElement;
/** The polite region the card speaks through: what a screen reader hears. */
const spoken = (d: Drawn): string => [...d.page.querySelectorAll("[aria-live]")].map((e) => e.textContent ?? "").join(" ");

/** The person acts on [el], and the card settles on what it then shows. */
async function actAndWait(d: Drawn, el: Element, until: (d: Drawn) => boolean): Promise<void> {
  await click(el);
  await vi.waitFor(() => expect(until(d)).toBe(true), { timeout: 30_000, interval: 20 });
  await settle();
}

/** The line of a turn-off that removed the copy. */
const TURNED_OFF = "Offline copy removed from this device.";
/** The card answered the switch's OFF: with the armed question, or with the line of a removal made without one. */
const turnOffAnswered = (d: Drawn): boolean => buttonsNamed(d.page, OFFLINE_COPY_OFF_ANYWAY_LABEL).length > 0 || text(d).includes(TURNED_OFF);
/** The card answered "Remove the offline copy now": with the armed question, or with the line of a removal made without one. */
const removeAnswered = (d: Drawn): boolean => buttonsNamed(d.page, OFFLINE_COPY_REMOVE_ANYWAY_LABEL).length > 0 || text(d).includes(offlineCopyRemovedNowText(false));

describe("Settings over a copy that keeps owed conflict copies", () => {
  it("the switch's OFF, with one copy the page keeps and one another page left: the question says both apart, the removal says only the other page's, and the kept one is sent at the next sync", async () => {
    const g = await rig();
    const x = await owedCopy(g);
    await anotherPageOwes(g);
    expect(await copiesOwedAtRest(BOB), "rig: both at rest").toBe(2);
    const before = new Set(g.server.items.keys());
    const at = g.server.tried.length;
    const d = await card(g);
    expect(switchOf(d).checked, "rig: the switch is on").toBe(true);

    g.server.noAnswerFor = copyPut; // the page's one send of its own gets no answer
    await actAndWait(d, switchOf(d), turnOffAnswered);
    g.server.noAnswerFor = null;
    expect(await offlineCopyExists(BOB), "nothing is removed before the person's yes").toBe(true);
    const asked = `${OWED_COPIES_REMOVE_ONE} ${OWED_COPIES_CARRIED_ONE}`;
    expect(text(d)).toContain(asked);
    expect(spoken(d), "the screen reader hears the same lines").toContain(asked);

    await actAndWait(d, buttonNamed(d.page, OFFLINE_COPY_OFF_ANYWAY_LABEL), (p) => text(p).includes(TURNED_OFF));
    expect(await offlineCopyExists(BOB), "the copy is gone").toBe(false);
    expect(text(d)).toContain(`${TURNED_OFF} ${OWED_COPIES_AT_REST_REMOVED_ONE}`);
    expect(text(d), "the kept one is not said").not.toContain(OWED_COPIES_CARRIED_ONE);
    expect(text(d), "nor said as unsure").not.toContain("may or may not have reached");

    expect(g.bob.store.copySourceOf(x), "the page keeps its own in its memory").not.toBeNull();
    await g.bob.store.sync();
    expect(newNames(g, before).filter((n) => n.startsWith("Router")), "the kept one is sent at the next sync").toHaveLength(1);
    const puts = triedOtherPuts(g.server, x, at).filter(copyPut).filter((m) => g.openPut(m).name.startsWith("Router"));
    expect(puts.length, "its put before the removal, and its put at the next sync").toBe(2);
    expect(new Set(puts.map((m) => m.mutationId)).size, "under one change id").toBe(1);
    expect(g.bob.store.copySourceOf(x), "and is owed no more").toBeNull();
  }, 180_000);

  it("the switch's OFF with only the copy the page keeps: the question says it; the removal says nothing more of it", async () => {
    const g = await rig();
    await owedCopy(g);
    const d = await card(g);
    g.server.noAnswerFor = copyPut;
    await actAndWait(d, switchOf(d), turnOffAnswered);
    g.server.noAnswerFor = null;
    expect(await offlineCopyExists(BOB), "nothing is removed before the person's yes").toBe(true);
    expect(text(d)).toContain(OWED_COPIES_CARRIED_ONE);
    expect(text(d)).not.toContain(OWED_COPIES_REMOVE_ONE);
    await actAndWait(d, buttonNamed(d.page, OFFLINE_COPY_OFF_ANYWAY_LABEL), (p) => text(p).includes(TURNED_OFF));
    expect(await offlineCopyExists(BOB), "the copy is gone").toBe(false);
    expect(text(d)).not.toContain(OWED_COPIES_AT_REST_REMOVED_ONE);
    expect(text(d)).not.toContain(OWED_COPIES_CARRIED_ONE);
  }, 180_000);

  it("Remove the offline copy now, with both: the question says both apart with no way to send changes first, and the removal says only the other page's", async () => {
    const g = await rig();
    await owedCopy(g);
    await anotherPageOwes(g);
    const d = await card(g);
    g.server.noAnswerFor = copyPut;
    await actAndWait(d, buttonNamed(d.page, "Remove the offline copy now"), removeAnswered);
    g.server.noAnswerFor = null;
    expect(await offlineCopyExists(BOB), "nothing is removed before the person's yes").toBe(true);
    expect(text(d)).toContain(`${OWED_COPIES_REMOVE_ONE} ${OWED_COPIES_CARRIED_ONE}`);
    expect(buttonsNamed(d.page, UNSENT_SEND_FIRST), "no change to send first").toEqual([]);
    await actAndWait(d, buttonNamed(d.page, OFFLINE_COPY_REMOVE_ANYWAY_LABEL), (p) => text(p).includes(offlineCopyRemovedNowText(false)));
    expect(await offlineCopyExists(BOB), "the copy is gone").toBe(false);
    expect(text(d)).toContain(`${offlineCopyRemovedNowText(false)} ${OWED_COPIES_AT_REST_REMOVED_ONE}`);
  }, 180_000);
});
