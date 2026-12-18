import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, browser, contact, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { CheckRig, CheckServer } from "../vault/itemcountercheck.testkit";
import { webStorage } from "../vault/policywipe-held.testkit";
import * as copy from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { webLocks } from "./offline-copy-per-account.testkit";
import { offlineCopyExists, type OwnCopyTab, setOfflineCopyEnabled } from "./session";
import { OfflineCopyCard } from "./Settings";

/**
 * Settings' "Remove the offline copy now", drawn over Bob's open page and his real offline copy, where the page owes a
 * conflict copy (the newer version of an item held here, which a served older one displaced; its put got no answer).
 * Where the question counts only owed copies and no change, its press does not name a loss of changes: it reads "Remove
 * anyway". Wherever changes are counted, the press stays "Remove it and lose them".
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

/** The press over owed copies alone, in the approved words. */
const REMOVE_ANYWAY = "Remove anyway";
/** The press over changes not sent. */
const WIPE_VERB = "Remove it and lose them";
const SERVER = "srv";
const CLIENT = { getTokens: (): unknown => ({}), boundUserId: BOB as string | null };
const everyVault = (): boolean => true;
/** A put of a conflict copy: a new row, sent with no base. */
const copyPut = (m: { op: string; baseItemRev?: number }): boolean => m.op === "put" && m.baseItemRev === 0;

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

/** What Bob's open page holds to turn his own copy off from it, as App gives it to Settings. */
function ownTab(g: CheckRig): OwnCopyTab {
  const store = g.bob.store;
  return { client: CLIENT, wire: g.server.wireFor(BOB), mayWrite: everyVault, account: g.bob.account, owed: () => store.owedCopiesAtRemoval(), server: SERVER };
}

/** Bob's Settings card over his open page. */
async function card(g: CheckRig): Promise<Drawn> {
  drawn = await draw(createElement(OfflineCopyCard, { store: g.bob.store, userId: BOB, ownCopyTab: () => ownTab(g) }));
  await vi.waitFor(() => expect(drawn!.page.querySelector("input[type=checkbox]")).not.toBeNull(), { timeout: 10_000, interval: 10 });
  return drawn;
}

const text = (d: Drawn): string => d.page.textContent ?? "";
/** The card answered "Remove the offline copy now": with the armed question, or with the line of a removal made without one. */
const removeAnswered = (d: Drawn): boolean => d.page.querySelector(".confirm-row") !== null || text(d).includes(copy.offlineCopyRemovedNowText(false));

/** The person acts on [el], and the card settles on what it then shows. */
async function actAndWait(d: Drawn, el: Element, until: (d: Drawn) => boolean): Promise<void> {
  await click(el);
  await vi.waitFor(() => expect(until(d)).toBe(true), { timeout: 30_000, interval: 20 });
  await settle();
}

describe("Remove the offline copy now: the press", () => {
  it("with only an owed copy counted and no change: the press reads Remove anyway, and removes the copy", async () => {
    const g = await rig();
    await owedCopy(g);
    const d = await card(g);
    g.server.noAnswerFor = copyPut; // the page's one send of its own gets no answer
    await actAndWait(d, buttonNamed(d.page, "Remove the offline copy now"), removeAnswered);
    g.server.noAnswerFor = null;
    expect(await offlineCopyExists(BOB), "nothing is removed before the person's yes").toBe(true);
    expect(text(d), "the question counts the owed copy alone").toContain(copy.OWED_COPIES_CARRIED_ONE);
    expect(text(d), "no change is counted").not.toContain(copy.UNSENT_LOST_ONE);
    expect(buttonsNamed(d.page, REMOVE_ANYWAY), "the press over owed copies alone").toHaveLength(1);
    expect(buttonsNamed(d.page, WIPE_VERB), "not the press over changes").toEqual([]);
    await actAndWait(d, buttonNamed(d.page, REMOVE_ANYWAY), (p) => text(p).includes(copy.offlineCopyRemovedNowText(false)));
    expect(await offlineCopyExists(BOB), "the copy is gone").toBe(false);
  }, 180_000);

  it("with a change counted as well: the press stays Remove it and lose them", async () => {
    const g = await rig();
    await owedCopy(g);
    // A change made on Bob's page that the server does not answer: it waits in the offline copy.
    g.server.noAnswerFor = () => true;
    await g.bob.store.save(null, { type: "login", name: "note", login: { username: "b", password: "pw2" } }).catch(() => undefined);
    expect(await g.bob.store.unsentChangeCount(), "rig: one change waits").toBe(1);
    const d = await card(g);
    await actAndWait(d, buttonNamed(d.page, "Remove the offline copy now"), removeAnswered);
    g.server.noAnswerFor = null;
    expect(await offlineCopyExists(BOB), "nothing is removed before the person's yes").toBe(true);
    expect(text(d), "the question counts the change, then the owed copy").toContain(`${copy.UNSENT_LOST_ONE} ${copy.OWED_COPIES_CARRIED_ONE}`);
    expect(buttonsNamed(d.page, WIPE_VERB), "the press over changes").toHaveLength(1);
    expect(buttonsNamed(d.page, REMOVE_ANYWAY)).toEqual([]);
  }, 180_000);

  it("the press is copy.ts's approved line", () => {
    expect((copy as Record<string, unknown>).OFFLINE_COPY_REMOVE_ANYWAY_LABEL).toBe(REMOVE_ANYWAY);
  });
});
