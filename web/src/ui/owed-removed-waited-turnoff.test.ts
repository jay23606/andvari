// The removal of the offline copy that an opening makes after a turn-off that waited asks nothing first. The owed
// conflict copies it removes are said once in a tab, in every order:
// - the removal always notes their count where the wipe is made, as at a start, so a tab closed or reloaded before
//   anything is drawn says it at the next start;
// - where the vault is still open in the tab as the removal is made, the note is held from the tab's screens for the
//   end's line after it: the end clears it once that line is drawn, or lets it go to the screen drawn where the vault
//   closed first (a lock, a lock then a quick unlock);
// - the end clears it only where its line counts at least the note's count, and the note never counts fewer than the
//   page did: where either read failed, the note is said again rather than lost;
// - where the vault is closed by then, the next screen drawn says it, never at fewer than the page counted.
import { readFileSync } from "node:fs";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, browser, type Browser, contact, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache, owedCopyRowsAtRest, readWaiting } from "../vault/idbcache";
import { CheckRig, CheckServer } from "../vault/itemcountercheck.testkit";
import { TURN_OFF_WAITS_PREFIX } from "../vault/policywipe";
import { webStorage } from "../vault/policywipe-held.testkit";
import { copiesOwedAtRest, copyMarkId } from "../vault/store";
import { OWED_COPIES_AT_REST_REMOVED_ONE, OWED_COPIES_REMOVED_AT_START_ONE, owedAfterRemovalLines, owedCopiesLine } from "./copy";
import { webLocks } from "./offline-copy-per-account.testkit";
import * as thisTab from "./session";

const { finishWaitingTurnOff } = thisTab;
type OwnCopyTab = thisTab.OwnCopyTab;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  // One browser's Web Locks, and a storage that is persistent, so a change may wait in the offline copy.
  vi.stubGlobal("navigator", { locks: webLocks(), storage: { persist: async () => true, persisted: async () => true } });
  vi.spyOn(console, "warn").mockImplementation(() => undefined);
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const SERVER = "srv";
const CLIENT = { getTokens: (): unknown => ({}), boundUserId: BOB as string | null };
const everyVault = (): boolean => true;
/** A put of a conflict copy: a new row, sent with no base. */
const copyPut = (m: { op: string; baseItemRev?: number }): boolean => m.op === "put" && m.baseItemRev === 0;

type Tab = typeof thisTab;

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, on a check server that grades
 * puts as the server does and keeps old versions. Bob keeps an offline copy, and his page opens over it.
 */
async function rig(): Promise<CheckRig> {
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

/**
 * Bob's open page holds the newer version of an item; the server serves an older one with the conflict flag, so the page
 * owes the copy of its newer version, and the offline copy keeps it at rest. The copy's put gets no answer.
 */
async function owedCopy(g: CheckRig): Promise<string> {
  const x = await g.itemSeenAt([2, 3, 5]);
  g.replay(x, 3, true);
  g.server.noAnswerFor = copyPut;
  await g.bob.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  expect(g.bob.store.copySourceOf(x), "rig: Bob's page holds the copy's source").not.toBeNull();
  expect(await copiesOwedAtRest(BOB), "rig: the copy keeps it at rest").toBe(1);
  return x;
}

/**
 * Another page of this browser, over the same offline copy, comes to owe the copy of a newer version of another item
 * (its put gets no answer there), and closes. Bob's open page never saw that item: only the copy at rest keeps that copy.
 */
async function anotherPageOwes(g: CheckRig): Promise<string> {
  const cache = await openVaultCache(BOB);
  const other: Browser = await browser(g.server, g.bob.person, g.bob.contacts, { cache, again: g.bob.profile, sync: false });
  g.server.noAnswerFor = copyPut;
  await other.store.sync().catch(() => undefined);
  const y = await g.itemSeenAt([2, 3, 5], { by: [other], name: "Printer" });
  g.replay(y, 3, true);
  await other.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  expect(other.store.copySourceOf(y), "rig: the other page owes its copy").not.toBeNull();
  other.store.close();
  cache.close();
  expect(g.bob.store.copySourceOf(y), "rig: the open page holds nothing of it").toBeNull();
  return y;
}

/** A change Bob makes while the server cannot be reached: it waits in his offline copy. */
async function changeWaits(g: CheckRig): Promise<void> {
  g.server.beforePush = async () => {
    throw new TypeError("Failed to fetch");
  };
  await g.bob.store.save(null, { type: "login", name: "mail", login: { username: "b", password: "pw2" } }, [], undefined, g.shared).catch(() => undefined);
  await g.bob.store.sync().catch(() => undefined);
  g.server.beforePush = null;
  const w = await readWaiting(BOB);
  expect(w.kind === "read" ? w.pending.length : -1, "rig: one change waits in the copy").toBe(1);
}

/** The person locks Bob's vault (or the tab ends): the page closes and lets go of the offline copy, which stays. */
function lock(g: CheckRig): void {
  g.bob.store.close();
  g.cache?.close();
}

/**
 * What Bob's open page holds to finish his turn-off, as App gives it: [open] answers whether the vault is still open;
 * [owed], where given, is the page's count of the owed copies in place of its store's own.
 */
function ownTab(g: CheckRig, open: () => boolean, owed?: () => Promise<thisTab.OwedCopiesAtRemoval>): OwnCopyTab {
  const store = g.bob.store;
  return { client: CLIENT, wire: g.server.wireFor(BOB), mayWrite: everyVault, account: g.bob.account, owed: owed ?? (() => store.owedCopiesAtRemoval()), server: SERVER, drawsOwedAfter: open };
}

/**
 * The page's count of the owed copies at rest, read with IndexedDB unreachable for that one read: its store answers none
 * at rest, as it does wherever that read fails. The removal's own read of the rows just after it succeeds.
 */
function pageReadFails(g: CheckRig): () => Promise<thisTab.OwedCopiesAtRemoval> {
  const store = g.bob.store;
  return async () => {
    const real = (globalThis as { indexedDB?: IDBFactory }).indexedDB;
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = undefined;
    try {
      return await store.owedCopiesAtRemoval();
    } finally {
      (globalThis as { indexedDB?: IDBFactory }).indexedDB = real;
    }
  };
}

/**
 * The page's count of the owed copies at rest reads as it is; then IndexedDB is unreachable for the one read after it,
 * the removal's own read of the rows, which so reads nothing (and no count was kept from an earlier try).
 */
function removalReadFails(g: CheckRig, missed: { n: number }): () => Promise<thisTab.OwedCopiesAtRemoval> {
  const store = g.bob.store;
  const asData = (value: unknown): void => {
    Object.defineProperty(globalThis, "indexedDB", { configurable: true, enumerable: true, writable: true, value });
  };
  return async () => {
    const counted = await store.owedCopiesAtRemoval();
    const real = (globalThis as { indexedDB?: IDBFactory }).indexedDB;
    Object.defineProperty(globalThis, "indexedDB", {
      configurable: true,
      enumerable: true,
      get: () => {
        missed.n++;
        asData(real);
        return undefined;
      },
      set: asData,
    });
    return counted;
  };
}

/** A start of the app in this browser, in [tab] (its finishers of owed wipes and forgettings). */
async function aStart(tab: Tab): Promise<void> {
  await Promise.all([tab.finishOwedWipes(), tab.settleForgettings().catch(() => {})]);
}

/** The next screen drawn in [tab]: the lines of the counts noted and not drawn yet, which it then clears by their ids. */
function nextScreen(tab: Tab): string[] {
  const notes = tab.owedRemovedNotesToDraw([]);
  tab.owedRemovedAtStartSaid(notes.map((t) => t.id));
  return notes.map((t) => owedCopiesLine(t.n, "removedAtStart") ?? "");
}

/** A new tab of this browser (a reload, or the next start after the tab closed): the page's code loaded afresh. */
async function nextTab(): Promise<Tab> {
  vi.resetModules();
  return await import("./session");
}

/** How many times this tab's page is told that a note waits to be drawn. */
function heardIn(tab: Tab): { n: number } {
  const c = { n: 0 };
  tab.onOwedRemovedAtStart(() => {
    c.n++;
  });
  return c;
}

/** The counts noted where the wipe kept them, whoever draws them. */
const noted = (tab: Tab): number[] => tab.owedRemovedAtStartToSay().map((t) => t.n);

const src = (f: string): string => readFileSync(new URL(f, import.meta.url), "utf8");
/** [text] holds each of [parts], in this order. */
function inOrder(text: string, parts: readonly string[], what: string): void {
  let at = -1;
  for (const p of parts) {
    const i = text.indexOf(p, at + 1);
    expect(i, `${what}: ${p}`).toBeGreaterThan(at);
    at = i;
  }
}
/** The part of [text] from [from] to [to]. */
function between(text: string, from: string, to: string): string {
  const a = text.indexOf(from);
  expect(a, from).toBeGreaterThan(-1);
  const b = text.indexOf(to, a + from.length);
  expect(b, to).toBeGreaterThan(a);
  return text.slice(a, b);
}

/**
 * The ids the copies owed for [itemIds] are counted under at rest: for each version Bob's copy keeps as a copy's source,
 * the id of its mark, made from the item and that version. Read from the copy as it is.
 */
async function owedIdsAtRest(itemIds: readonly string[]): Promise<string[]> {
  const ids: string[] = [];
  for (const row of (await owedCopyRowsAtRest(BOB))?.sources.values() ?? []) {
    const r = row as { itemId?: unknown; blob?: unknown };
    if (typeof r.itemId === "string" && typeof r.blob === "string" && itemIds.includes(r.itemId)) ids.push(await copyMarkId(r.itemId, r.blob));
  }
  return ids;
}

describe("the removal an opening makes after a turn-off that waited: the owed copies it removes are said once", () => {
  it("control: the person locks while the run sends, so the vault is closed as the removal is made: the removal notes the count, the next screen drawn says it once", async () => {
    const g = await rig();
    const x = await owedCopy(g);
    const owedIds = await owedIdsAtRest([x]);
    expect(owedIds.length, "rig: one version of the item owes its copy at rest").toBe(1);
    await changeWaits(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    let open = true;
    g.server.beforePush = async () => {
      if (!open) return;
      open = false;
      lock(g);
    };
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => open));
    g.server.beforePush = null;
    expect(open, "the lock landed during the run's send").toBe(false);
    expect(r?.gone, "removed").toBe(true);
    expect(r?.sent, "the waiting change was sent").toBe(1);
    expect(r?.owed?.atRest, "counted at rest").toEqual(owedIds);
    expect(r?.owedSaidByEnd, "the end draws none of them").toBeUndefined();
    expect(r?.owedNote, "no note held for the end").toBeUndefined();
    expect(heard.n, "the page is told at once").toBe(1);
    expect(thisTab.owedRemovedNotesToDraw([]).map((t) => t.n), "noted by the removal, for the screens to draw").toEqual([1]);
    expect(nextScreen(thisTab), "said on the next screen drawn").toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    await aStart(thisTab);
    expect(thisTab.takeOwedRemovedAtStart(), "never again").toEqual([]);
  });

  it("the tab is closed or reloaded after the removal and before the end's line is drawn: the note stays, and the next start says it once", async () => {
    const g = await rig();
    await owedCopy(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => true));
    expect(r?.gone, "removed").toBe(true);
    expect(noted(thisTab), "noted by the removal as it is made").toEqual([1]);
    expect(r?.owedSaidByEnd, "the end draws them where it can").toBe(true);
    expect(r?.owedNote, "the note's id handed to the end").toBe(thisTab.owedRemovedAtStartToSay()[0]?.id);
    expect(thisTab.owedRemovedNotesToDraw([]), "this tab's screens leave it to the end").toEqual([]);
    expect(heard.n, "the page is not told").toBe(0);
    // The tab ends here: nothing of App's runs after the removal.
    lock(g);
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "said once at the next start").toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    await aStart(next);
    expect(nextScreen(next), "never again").toEqual([]);
  });

  it("the vault stays open: the end draws its line once, then clears exactly that note; nothing is said at a later start", async () => {
    const g = await rig();
    await owedCopy(g);
    await anotherPageOwes(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => true));
    expect(r?.gone, "removed").toBe(true);
    expect(noted(thisTab).length, "noted by the removal as it is made").toBe(1);
    expect(r?.owed, "counted apart").toMatchObject({ remove: 1, carried: 1 });
    expect(r?.owedNote, "the note's id handed to the end").toBe(thisTab.owedRemovedAtStartToSay()[0]?.id);
    // App: the store lets go of the dead copy, then the line after the removal.
    g.bob.store.demoteCache();
    expect(owedAfterRemovalLines(await g.bob.store.owedCopiesGoneWith(r!.owed!.atRest), SERVER), "the end's line").toEqual([OWED_COPIES_AT_REST_REMOVED_ONE]);
    expect(thisTab.owedRemovedNotesToDraw([]), "the screens never draw it beside the end's line").toEqual([]);
    expect(noted(thisTab).length, "kept until the line is drawn").toBe(1);
    // App: the render that shows the bar has committed; its line counts the page's list, which covers the note.
    expect(r!.owed!.atRest.length, "the page's list covers the note").toBeGreaterThanOrEqual(thisTab.owedRemovedAtStartToSay()[0]!.n);
    thisTab.owedNoteDrawnByEnd(r!.owedNote!, r!.owed!.atRest.length);
    expect(noted(thisTab), "that note is cleared").toEqual([]);
    expect(heard.n, "the page is never told").toBe(0);
    expect(nextScreen(thisTab), "nothing more in this tab").toEqual([]);
    lock(g);
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "nothing at a later start").toEqual([]);
  });

  it("the person locks after the removal and before the end's line is drawn: the note is let go, and the screen drawn says it once", async () => {
    const g = await rig();
    await owedCopy(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    let open = true;
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => open));
    expect(r?.gone, "removed").toBe(true);
    expect(noted(thisTab), "noted by the removal as it is made").toEqual([1]);
    expect(r?.owedNote, "held for the end").toBeDefined();
    open = false;
    lock(g);
    expect(thisTab.owedRemovedNotesToDraw([]), "still the end's until it lets it go").toEqual([]);
    // App: the render after the lock has committed without the bar (or the vault was closed when the line was made).
    thisTab.owedNoteNotDrawnByEnd(r!.owedNote!);
    expect(heard.n, "the page is told once").toBe(1);
    expect(nextScreen(thisTab), "said on the screen drawn").toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    thisTab.owedNoteNotDrawnByEnd(r!.owedNote!);
    thisTab.owedNoteDrawnByEnd(r!.owedNote!, r!.owed!.atRest.length);
    expect(heard.n, "letting go twice tells nothing more").toBe(1);
    expect(nextScreen(thisTab), "nothing more in this tab").toEqual([]);
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "nothing at a later start").toEqual([]);
  });

  it("the person locks, then unlocks at once, before the end's line is drawn: the new session's screen says the note once, and the bar never does", async () => {
    const g = await rig();
    await owedCopy(g);
    await anotherPageOwes(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => true));
    expect(r?.gone, "removed").toBe(true);
    expect(noted(thisTab).length, "noted by the removal as it is made").toBe(1);
    g.bob.store.demoteCache();
    expect(owedAfterRemovalLines(await g.bob.store.owedCopiesGoneWith(r!.owed!.atRest), SERVER), "the line the end has ready").toEqual([OWED_COPIES_AT_REST_REMOVED_ONE]);
    // The lock and the new session land before the render that would show the bar: the new session closes the bar, so
    // the render that commits shows no bar, and the note is let go.
    lock(g);
    expect(thisTab.owedRemovedNotesToDraw([]), "not drawn by the screens meanwhile").toEqual([]);
    thisTab.owedNoteNotDrawnByEnd(r!.owedNote!);
    expect(heard.n, "the page is told once").toBe(1);
    expect(nextScreen(thisTab).length, "said once, on the new session's screen").toBe(1);
    expect(noted(thisTab), "cleared once drawn").toEqual([]);
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "nothing at a later start").toEqual([]);
  });

  it("the page's count fails (none at rest) while the removal reads both: the end's line counts fewer than the note, so the note is let go and said once on the next screen drawn", async () => {
    const g = await rig();
    await owedCopy(g);
    await anotherPageOwes(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => true, pageReadFails(g)));
    expect(r?.gone, "removed").toBe(true);
    expect(r?.owed?.atRest, "the page's count read none at rest").toEqual([]);
    expect(noted(thisTab), "the removal read both and noted them").toEqual([2]);
    expect(r?.owedNote, "held for the end").toBe(thisTab.owedRemovedAtStartToSay()[0]?.id);
    // App: the render that shows the bar (a line of the changes sent, say) has committed; its line counts the page's list.
    thisTab.owedNoteDrawnByEnd(r!.owedNote!, r!.owed!.atRest.length);
    expect(heard.n, "let go: the page is told once").toBe(1);
    expect(nextScreen(thisTab), "said once on the next screen drawn").toEqual([owedCopiesLine(2, "removedAtStart")]);
    expect(nextScreen(thisTab), "once").toEqual([]);
    lock(g);
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "nothing at a later start").toEqual([]);
  });

  it("control: the page's count agrees with the removal's read: the end's line covers the note, which is cleared as before", async () => {
    const g = await rig();
    await owedCopy(g);
    await anotherPageOwes(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => true));
    expect(r?.gone, "removed").toBe(true);
    expect(r?.owed?.atRest.length, "the page counts both at rest").toBe(2);
    expect(noted(thisTab), "the removal noted both").toEqual([2]);
    thisTab.owedNoteDrawnByEnd(r!.owedNote!, r!.owed!.atRest.length);
    expect(noted(thisTab), "cleared by its id").toEqual([]);
    expect(heard.n, "the page is never told").toBe(0);
    expect(nextScreen(thisTab), "nothing more in this tab").toEqual([]);
    lock(g);
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "nothing at a later start").toEqual([]);
  });

  it("the end has no line of them to show (the page carries the one it counts) while the note holds one: App lets the note go, never clears it, and it is said once", async () => {
    const g = await rig();
    await owedCopy(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => true));
    expect(r?.gone, "removed").toBe(true);
    expect(noted(thisTab), "noted by the removal").toEqual([1]);
    g.bob.store.demoteCache();
    expect(owedAfterRemovalLines(await g.bob.store.owedCopiesGoneWith(r!.owed!.atRest), SERVER), "no line of them to show").toEqual([]);
    // App's step where the end has no line to show: the note is let go.
    const step = between(between(src("./App.tsx"), "const finishTurnOffAtOpening = async (", "/** The bar's armed button"), "} else if (stillOpen(userId)) {", "// The vault closed before the line was drawn");
    expect(step, "no line: let go").toContain("if (note !== undefined) owedNoteNotDrawnByEnd(note);");
    expect(step, "no line: never cleared").not.toContain("owedNoteDrawnByEnd(");
    thisTab.owedNoteNotDrawnByEnd(r!.owedNote!);
    expect(heard.n, "the page is told once").toBe(1);
    expect(nextScreen(thisTab), "said once on the screen drawn").toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    lock(g);
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "nothing at a later start").toEqual([]);
  });

  it("the removal's own read fails (it counts none) while the page counts both, and the person locks before the end's line is drawn: the note still takes the page's count, and the screen drawn says it once", async () => {
    const g = await rig();
    await owedCopy(g);
    await anotherPageOwes(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    const missed = { n: 0 };
    let open = true;
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => open, removalReadFails(g, missed)));
    expect(missed.n, "the removal's read found no IndexedDB, once").toBe(1);
    expect(r?.gone, "removed").toBe(true);
    expect(r?.owed?.atRest.length, "the page counts both at rest").toBe(2);
    expect(noted(thisTab), "noted at the page's count").toEqual([2]);
    expect(r?.owedNote, "held for the end").toBe(thisTab.owedRemovedAtStartToSay()[0]?.id);
    open = false;
    lock(g);
    expect(thisTab.owedRemovedNotesToDraw([]), "still the end's until it lets it go").toEqual([]);
    thisTab.owedNoteNotDrawnByEnd(r!.owedNote!);
    expect(heard.n, "the page is told once").toBe(1);
    expect(nextScreen(thisTab), "said once on the screen drawn").toEqual([owedCopiesLine(2, "removedAtStart")]);
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "nothing at a later start").toEqual([]);
  });

  it("control: the removal's read agrees with the page's count, and the person locks before the end's line is drawn: let go, said once", async () => {
    const g = await rig();
    await owedCopy(g);
    await anotherPageOwes(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    let open = true;
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => open));
    expect(r?.gone, "removed").toBe(true);
    expect(noted(thisTab), "noted by the removal").toEqual([2]);
    open = false;
    lock(g);
    thisTab.owedNoteNotDrawnByEnd(r!.owedNote!);
    expect(heard.n, "the page is told once").toBe(1);
    expect(nextScreen(thisTab), "said once on the screen drawn").toEqual([owedCopiesLine(2, "removedAtStart")]);
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "nothing at a later start").toEqual([]);
  });

  it("the person locks while the run sends, so the vault is closed as the removal is told, and the removal's own read fails (it counts none) while the page counts both: the note is not held, still takes the page's count, and the next start says it once", async () => {
    const g = await rig();
    await owedCopy(g);
    await anotherPageOwes(g);
    await changeWaits(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    const missed = { n: 0 };
    let open = true;
    g.server.beforePush = async () => {
      if (!open) return;
      open = false;
      lock(g);
    };
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => open, removalReadFails(g, missed)));
    g.server.beforePush = null;
    expect(open, "the lock landed during the run's send").toBe(false);
    expect(missed.n, "the removal's read found no IndexedDB, once").toBe(1);
    expect(r?.gone, "removed").toBe(true);
    expect(r?.owed?.atRest.length, "the page counts both at rest").toBe(2);
    expect(r?.owedSaidByEnd, "the end draws none of them").toBeUndefined();
    expect(r?.owedNote, "no note held for the end").toBeUndefined();
    expect(noted(thisTab), "noted at the page's count").toEqual([2]);
    expect(heard.n, "the page is told at once").toBe(1);
    // The tab ends here, before any screen is drawn.
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "said once at the next start").toEqual([owedCopiesLine(2, "removedAtStart")]);
    await aStart(next);
    expect(nextScreen(next), "never again").toEqual([]);
  });

  it("control: the person locks while the run sends, and the removal's read agrees with the page's count: the note is not held, and the next start says it once", async () => {
    const g = await rig();
    await owedCopy(g);
    await anotherPageOwes(g);
    await changeWaits(g);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const heard = heardIn(thisTab);
    let open = true;
    g.server.beforePush = async () => {
      if (!open) return;
      open = false;
      lock(g);
    };
    const r = await finishWaitingTurnOff(BOB, ownTab(g, () => open));
    g.server.beforePush = null;
    expect(open, "the lock landed during the run's send").toBe(false);
    expect(r?.gone, "removed").toBe(true);
    expect(r?.owed?.atRest.length, "the page counts both at rest").toBe(2);
    expect(r?.owedNote, "no note held for the end").toBeUndefined();
    expect(noted(thisTab), "noted by the removal").toEqual([2]);
    expect(heard.n, "the page is told at once").toBe(1);
    const next = await nextTab();
    await aStart(next);
    expect(nextScreen(next), "said once at the next start").toEqual([owedCopiesLine(2, "removedAtStart")]);
    await aStart(next);
    expect(nextScreen(next), "never again").toEqual([]);
  });

  it("the wiring: the removal always notes, never fewer than the page counted; the note is held for the end only where the vault is open as it is made; App clears it where the bar is drawn and lets it go otherwise", () => {
    const session = src("./session.ts");
    inOrder(
      between(session, "async function ownTurnOffRun(", "\n}\n"),
      [
        "const saysOwedItself = owed !== undefined && owedAsks;",
        "!owedAsks && owed !== undefined ? { atLeast: owed.atRest.length, held: tab.drawsOwedAfter?.() === true } : undefined;",
        "await wipeUnderLock(userId, true, saysOwedItself ? owed.atRest.length : 0, heldNote);",
        "(saysOwedItself || heldNote?.held === true)",
        "{ owedNote: heldNote.id }",
      ],
      "ownTurnOffRun",
    );
    inOrder(
      between(session, "async function wipeUnderLock(", "\n}\n"),
      [
        "const unsaid = owedUnsaidByEnd(said, owedNow, owedAtWipe);",
        "const id = noteOwedRemovedAtStart(userId, heldNote === undefined ? unsaid : Math.max(unsaid, heldNote.atLeast), heldNote?.held === true);",
        "if (heldNote?.held === true) heldNote.id = id;",
        "if (gone) clearWipeOwed(userId);",
      ],
      "wipeUnderLock",
    );
    inOrder(
      between(session, "export function owedNoteDrawnByEnd(", "\n}\n"),
      ["const n = owedRemovedAtStartToSay().find((t) => t.id === id)?.n;", "if (n === undefined || n > said) {", "owedNoteNotDrawnByEnd(id);", "owedRemovedAtStartSaid([id]);"],
      "owedNoteDrawnByEnd",
    );
    expect(session).toContain("return owedRemovedAtStartToSay().filter((t) => !shown.includes(t.id) && !notesHeldForEnd.has(t.id));");
    const app = src("./App.tsx");
    expect(app).toContain("drawsOwedAfter: () => stillOpen(account.userId)");
    expect(app).not.toContain("owedNotDrawnAfterTurnOff");
    const finish = between(app, "const finishTurnOffAtOpening = async (", "/** The bar's armed button");
    inOrder(
      finish,
      [
        "const r = await finishWaitingTurnOff(userId, tab);",
        "const note = r.owedNote;",
        'setCopyOff({ kind: "done", userId, line: lines.join(" "), owedNote: note });',
        "if (note !== undefined) setOffOwedNote({ id: note, said: r.owed?.atRest.length ?? 0 });",
        "setCopyOff(null);",
        "if (note !== undefined) owedNoteNotDrawnByEnd(note);",
        "else if (note !== undefined) owedNoteNotDrawnByEnd(note);",
      ],
      "finishTurnOffAtOpening",
    );
    expect(finish, "the opening's step never clears a note itself").not.toContain("owedNoteDrawnByEnd(");
    inOrder(
      between(app, "const offOwedNoteShown = ", "}, [offOwedNote, offOwedNoteShown]);"),
      [
        "copyOffOpen !== null && copyOffOpen.copyOff.kind === \"done\" ? copyOffOpen.copyOff.owedNote : undefined;",
        "if (offOwedNoteShown === offOwedNote.id) owedNoteDrawnByEnd(offOwedNote.id, offOwedNote.said);",
        "else owedNoteNotDrawnByEnd(offOwedNote.id);",
        "setOffOwedNote(null);",
      ],
      "the bar's note",
    );
  });
});
