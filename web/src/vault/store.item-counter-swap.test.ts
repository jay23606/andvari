// The conflict copy owed from a newer version held here, when the page lets go of its offline copy while it stays open:
// the Settings switch's OFF, a server's policy that forbids the copy, another tab's removal of the copy, the browser
// closing the copy under the page, and the breaker for a copy whose commits do not land. Bob holds the newer version of
// an item; the server serves an older one with the conflict flag, so the older one becomes the item and the newer one is
// the source of the copy this browser owes; the flag's clear waits on the item's archived versions. Where the copy is
// deleted or sealed for its removal, the source of the copy and its mark move together into the page's memory, in the
// step that lets go of the offline copy: every later send of the copy goes under the mark's own id and change id, the
// line that an older version won is said once over every page, a copy not yet taken is counted apart from that page's
// changes, as one owed only in the page, and a reload forgets both. Where the copy stays on disk, its source and its
// mark stay there as they are: the page that let go of it sends nothing more of a copy not yet taken and says nothing
// of it, and the copy's next opening sends it once, under the same id and change id, and says the line once.
import { forceCloseDatabase } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { Mutation, PushResponse, WireItem } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { applyOrgOfflineCachePolicy, type OwnCopyTab, turnOwnOfflineCopyOff, wipeVaultCache } from "../ui/session";
import { openAskGrace } from "./askanswer.testkit";
import { ALICE, BOB, browser, type Browser, contact, freshDb, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache, type VaultCache, vaultDbName } from "./idbcache";
import { edit, itemAt, passwordAt } from "./itemcounter.testkit";
import { CheckRig, CheckServer, triedOtherPuts, withPersistentStorage } from "./itemcountercheck.testkit";
import { KIND, OLDER_WON } from "./itemCounterSeam";
import { senderForCopy } from "./policywipe";
import { webStorage } from "./policywipe-held.testkit";

/** The lines that an older version won, as the store logs each one it says. */
let linesSaid = 0;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  linesSaid = 0;
  vi.spyOn(console, "warn").mockImplementation((...a: unknown[]) => {
    if (typeof a[0] === "string" && a[0].endsWith(`(${OLDER_WON})`)) linesSaid++;
  });
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

/** The ways the page lets go of its offline copy while it stays open. */
const ROADS = ["the Settings switch's OFF", "a server's policy that forbids the copy", "another tab's removal of the copy", "the browser closing the copy under the page"] as const;
type Road = (typeof ROADS)[number];

describe("the conflict copy owed from a newer version held here, when the page lets go of its offline copy", () => {
  for (const road of ROADS) {
    it(`the copy's put kept and its line said, then ${road}: no second put and no second line, one copy of the newer version, and the flag's clear goes${road === ROADS[3] ? "; the copy left on disk then makes the page loaded again over it send nothing and say nothing" : ""}`, async () => {
      await withPersistentStorage(async () => {
        const g = await rig();
        const x = await g.itemSeenAt([2, 3, 5]);
        const says = new Says(g.shared);
        const from = g.server.tried.length;
        g.replay(x, 3, true);
        g.server.versionsFail = "fault"; // the flag's clear waits on the item's archived versions
        await g.bob.store.sync().catch(() => undefined);
        says.look(g.bob);
        expect(says.count(), "rig: the copy's put was kept and its line said").toEqual(ONCE);
        expect(g.bob.store.copySourceOf(x), "rig: its source stays while the flag's clear waits").not.toBeNull();
        await letGo(g, road);
        expect(g.bob.store.cacheDurable, "rig: the page runs without its offline copy").toBe(false);
        await g.bob.store.sync().catch(() => undefined);
        says.look(g.bob);
        const leftOnDisk = road === ROADS[3] ? await recordsAtRest(x) : null;
        g.server.versionsFail = null;
        await g.bob.store.sync();
        says.look(g.bob);
        await g.bob.store.sync();
        says.look(g.bob);
        let afterReload: unknown[] = [];
        if (road === ROADS[3]) {
          const atReload = g.server.tried.length;
          lock(g);
          const again = await g.reload();
          says.look(again);
          await again.store.sync();
          says.look(again);
          afterReload = triedOtherPuts(g.server, x, atReload).filter((m) => m.baseItemRev === 0);
          expect(again.store.copySourceOf(x), "the page loaded again owes nothing").toBeNull();
        }
        expect(sends(g, x, from), "one put of the copy, under one id and one change id").toEqual({ puts: 1, copyIds: 1, changeIds: 1 });
        expect(says.count(), "the line is said once").toEqual(ONCE);
        expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
        expect(g.server.items.get(x)!.conflict, "the flag's clear was taken").toBe(false);
        expect(g.bob.store.copySourceOf(x), "nothing is owed any more").toBeNull();
        expect(afterReload, "nothing of the copy is sent after the reload").toEqual([]);
        if (leftOnDisk !== null) expect(leftOnDisk, "the copy left on disk keeps its source and its mark as they are, the mark said, so no page loaded over it sends the copy").toEqual({ source: true, marks: ["said"] });
      });
    });
  }

  it("two pages of this browser open over one offline copy, both owing the copy whose put was kept and whose line was said, then the browser closing the copy under both: neither sends the copy again nor says the line again", async () => {
    await withPersistentStorage(async () => {
      const g = await rig();
      const x = await g.itemSeenAt([2, 3, 5]);
      const otherCache = await openVaultCache(BOB);
      const other = await browser(g.server, g.bob.person, g.bob.contacts, { cache: otherCache, again: g.bob.profile, sync: false });
      await openAskGrace(other.store);
      const says = new Says(g.shared);
      const from = g.server.tried.length;
      g.replay(x, 3, true);
      g.server.versionsFail = "fault";
      await g.bob.store.sync().catch(() => undefined);
      says.look(g.bob);
      await other.store.sync().catch(() => undefined);
      says.look(other);
      expect(says.count(), "rig: the first page said the line").toEqual(ONCE);
      expect([g.bob.store.copySourceOf(x) !== null, other.store.copySourceOf(x) !== null], "rig: both pages owe the copy while the flag's clear waits").toEqual([true, true]);
      await forceClose(g);
      await forceClose(g, other, otherCache);
      for (const page of [g.bob, other]) {
        await page.store.sync().catch(() => undefined);
        says.look(page);
      }
      other.store.close(); // the second page closes; the first one clears the flag
      g.server.versionsFail = null;
      await g.bob.store.sync();
      says.look(g.bob);
      await g.bob.store.sync();
      says.look(g.bob);
      expect(sends(g, x, from), "one put of the copy, under one id and one change id").toEqual({ puts: 1, copyIds: 1, changeIds: 1 });
      expect(says.count(), "the line is said once over both pages").toEqual(ONCE);
      expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
      expect(g.server.items.get(x)!.conflict, "the flag's clear was taken").toBe(false);
    });
  });

  it("the copy's put taken by the server and its answer lost, then the browser closing the copy under the page: the page sends nothing more of the copy, and the page loaded again over the copy left on disk sends it once, under the same id and change id, and says the line once on the journal's answer", async () => {
    await withPersistentStorage(async () => {
      const g = await rig();
      const x = await g.itemSeenAt([2, 3, 5]);
      const says = new Says(g.shared);
      const from = g.server.tried.length;
      g.replay(x, 3, true);
      g.server.versionsFail = "fault";
      g.server.losesAnswerFor = (m) => m.op === "put" && m.itemId !== x && m.baseItemRev === 0; // stored, its answer lost
      await g.bob.store.sync().catch(() => undefined);
      g.server.losesAnswerFor = null;
      says.look(g.bob);
      expect(passwordsOf(g, x), "rig: the server took the copy's own put").toEqual([passwordAt(5)]);
      expect(says.count(), "rig: nothing was said yet").toEqual(NONE);
      await forceClose(g);
      await g.bob.store.sync().catch(() => undefined);
      says.look(g.bob);
      g.server.versionsFail = null;
      await g.bob.store.sync();
      says.look(g.bob);
      await g.bob.store.sync();
      says.look(g.bob);
      const atReload = g.server.tried.length;
      lock(g);
      const again = await g.reload();
      says.look(again);
      await again.store.sync();
      says.look(again);
      expect(sends(g, x, from), "sent again once, under the same copy id and change id").toEqual({ puts: 2, copyIds: 1, changeIds: 1 });
      expect(says.count(), "said once, over both pages").toEqual(ONCE);
      expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
      expect(triedOtherPuts(g.server, x, atReload).filter((m) => m.baseItemRev === 0), "the page loaded again over the copy sends it once (the page that let go of the copy sent nothing of it)").toHaveLength(1);
      expect(g.server.items.get(x)!.conflict, "the flag's clear was taken").toBe(false);
      expect(again.store.copySourceOf(x), "nothing is owed any more").toBeNull();
    });
  });

  it("two pages of this browser open over one offline copy, both owing the copy whose put the server took with its answer lost, then the browser closing the copy under both: neither page sends the copy or says the line, the copy left on disk keeps its source and its mark, and the page loaded again over it sends the copy once, under the same id and change id, and says the line once over every page", async () => {
    await withPersistentStorage(async () => {
      const g = await rig();
      const x = await g.itemSeenAt([2, 3, 5]);
      const otherCache = await openVaultCache(BOB);
      const other = await browser(g.server, g.bob.person, g.bob.contacts, { cache: otherCache, again: g.bob.profile, sync: false });
      await openAskGrace(other.store);
      const says = new Says(g.shared);
      const from = g.server.tried.length;
      g.replay(x, 3, true);
      g.server.versionsFail = "fault";
      g.server.losesAnswerFor = (m) => m.op === "put" && m.itemId !== x && m.baseItemRev === 0; // stored, its answer lost
      for (const page of [g.bob, other]) {
        await page.store.sync().catch(() => undefined);
        says.look(page);
      }
      g.server.losesAnswerFor = null;
      expect(passwordsOf(g, x), "rig: the server took the copy's own put").toEqual([passwordAt(5)]);
      expect(says.count(), "rig: nothing was said yet").toEqual(NONE);
      expect([g.bob.store.copySourceOf(x) !== null, other.store.copySourceOf(x) !== null], "rig: both pages owe the copy").toEqual([true, true]);
      const atClose = g.server.tried.length;
      await forceClose(g);
      await forceClose(g, other, otherCache);
      for (let i = 0; i < 2; i++) {
        for (const page of [g.bob, other]) {
          await page.store.sync().catch(() => undefined);
          says.look(page);
        }
      }
      expect(sends(g, x, atClose), "neither page sends the copy after the close").toEqual({ puts: 0, copyIds: 0, changeIds: 0 });
      expect(says.count(), "nor says the line").toEqual(NONE);
      expect(await recordsAtRest(x), "the copy left on disk keeps its source and its mark, still put").toEqual({ source: true, marks: ["put"] });
      other.store.close();
      lock(g);
      const again = await g.reload();
      says.look(again);
      await again.store.sync().catch(() => undefined);
      says.look(again);
      expect(sends(g, x, atClose), "the page loaded again over the copy sends it once").toEqual({ puts: 1, copyIds: 1, changeIds: 1 });
      expect(sends(g, x, from), "every put of the copy goes under one id and one change id").toMatchObject({ copyIds: 1, changeIds: 1 });
      expect(says.count(), "the line is said once over every page").toEqual(ONCE);
      expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
    });
  });

  it("the copy's put taken by the server and its answer lost, then the browser closing the copy under the page, and the page closed before its next sync: its source and its mark stayed in the copy left on disk, so the page loaded again over it sends the copy once, under the same id and change id, and says the line once; until then the page did not count it as owed only in the page", async () => {
    await withPersistentStorage(async () => {
      const g = await rig();
      const x = await g.itemSeenAt([2, 3, 5]);
      const says = new Says(g.shared);
      const from = g.server.tried.length;
      g.replay(x, 3, true);
      g.server.versionsFail = "fault";
      g.server.losesAnswerFor = (m) => m.op === "put" && m.itemId !== x && m.baseItemRev === 0; // stored, its answer lost
      await g.bob.store.sync().catch(() => undefined);
      g.server.losesAnswerFor = null;
      says.look(g.bob);
      expect(passwordsOf(g, x), "rig: the server took the copy's own put").toEqual([passwordAt(5)]);
      expect(says.count(), "rig: nothing was said yet").toEqual(NONE);
      await forceClose(g);
      const unsent = await g.bob.store.unsentChangeCount();
      const owedInPage = await g.bob.store.copiesOwedOnlyInPage();
      const forgotten = new Set(triedOtherPuts(g.server, x, from).map((m) => m.mutationId));
      const atReload = g.server.tried.length;
      lock(g); // the page is closed
      g.server.versionsFail = null;
      const again = await g.reload();
      says.look(again);
      await again.store.sync();
      says.look(again);
      await again.store.sync();
      says.look(again);
      // The source and the mark stayed at rest as they were: the page loaded again over the copy sends it once, under the
      // mark's own change id, of the newer version held here, and says the line once.
      const copyPuts = triedOtherPuts(g.server, x, atReload).filter((m) => m.baseItemRev === 0);
      expect(copyPuts.filter((m) => forgotten.has(m.mutationId)), "the page loaded again sends the copy once, under the same change id").toHaveLength(1);
      expect(copyPuts.length, "and puts no other copy").toBe(1);
      expect(copyPuts.map((m) => g.openPut(m).login?.password).filter((p) => p !== passwordAt(5)), "of the newer version held here").toEqual([]);
      const copyLines = again.store.notices().filter((n) => n.kind.startsWith("conflict-copy-"));
      expect(copyLines.length, "at most once").toBeLessThanOrEqual(1);
      expect(says.count(), "the line is said once").toEqual(ONCE);
      expect(sends(g, x, from), "the put the server took and the one sent again, under one id and one change id").toEqual({ puts: 2, copyIds: 1, changeIds: 1 });
      expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
      expect(again.store.copySourceOf(x), "the page loaded again owes nothing").toBeNull();
      expect({ unsent, owedInPage }, "before the page closed, it did not count the copy left on disk as owed only in the page").toEqual({ unsent: 0, owedInPage: 0 });
    });
  });

  it("the copy renamed here, then the Settings switch's OFF: no second copy of the newer version is made, and the line is said once", async () => {
    await withPersistentStorage(async () => {
      const g = await rig();
      const x = await g.itemSeenAt([2, 3, 5]);
      const says = new Says(g.shared);
      const from = g.server.tried.length;
      g.replay(x, 3, true);
      g.server.versionsFail = "fault";
      await g.bob.store.sync().catch(() => undefined);
      says.look(g.bob);
      await g.bob.store.sync().catch(() => undefined); // the copy's row is held here once a pull brings it
      says.look(g.bob);
      const copyId = triedOtherPuts(g.server, x, from).find((m) => m.baseItemRev === 0)!.itemId;
      await edit(g.bob, copyId, (d) => ({ ...d, name: "Router, old one" }));
      expect(g.openRow(g.server.items.get(copyId)!).name, "rig: the server holds the copy renamed").toBe("Router, old one");
      await letGo(g, ROADS[0]);
      await g.bob.store.sync().catch(() => undefined);
      says.look(g.bob);
      g.server.versionsFail = null;
      await g.bob.store.sync();
      says.look(g.bob);
      await g.bob.store.sync();
      says.look(g.bob);
      expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
      expect(sends(g, x, from), "one put of the copy, under one id and one change id").toEqual({ puts: 1, copyIds: 1, changeIds: 1 });
      expect(says.count(), "the line is said once").toEqual(ONCE);
      expect(g.server.items.get(x)!.conflict, "the flag's clear was taken").toBe(false);
    });
  });

  it("three commits of the offline copy do not land, so the page lets go of it and the copy stays on disk: no second put and no second line, one copy of the newer version, and the page loaded again over the copy sends nothing and says nothing", async () => {
    const g = await rig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const says = new Says(g.shared);
    const from = g.server.tried.length;
    g.replay(x, 3, true);
    g.server.versionsFail = "fault";
    await g.bob.store.sync().catch(() => undefined);
    says.look(g.bob);
    expect(says.count(), "rig: the copy's put was kept and its line said").toEqual(ONCE);
    const stuck = vi.spyOn(g.cache!, "cursor").mockRejectedValue(new Error("the copy's reads fail")); // no commit lands from here
    const others = new Set<string>(); // the rows written so that each pull has one to commit: not copies
    for (const k of [1, 2, 3]) {
      const other = crypto.randomUUID();
      others.add(other);
      g.peerWrites(other, itemAt(k, "Printer"), 1);
      await g.bob.store.sync().catch(() => undefined);
      says.look(g.bob);
    }
    stuck.mockRestore();
    expect(g.bob.store.cacheDemoted, "rig: the page let go of its offline copy").toBe(true);
    expect(g.bob.store.cacheDurable, "rig: and runs without it").toBe(false);
    await g.bob.store.sync().catch(() => undefined);
    says.look(g.bob);
    const leftOnDisk = await recordsAtRest(x);
    g.server.versionsFail = null;
    await g.bob.store.sync();
    says.look(g.bob);
    await g.bob.store.sync();
    says.look(g.bob);
    const atReload = g.server.tried.length;
    lock(g);
    const again = await g.reload();
    says.look(again);
    await again.store.sync();
    says.look(again);
    expect(sends(g, x, from), "one put of the copy, under one id and one change id").toEqual({ puts: 1, copyIds: 1, changeIds: 1 });
    expect(says.count(), "the line is said once, over both pages").toEqual(ONCE);
    expect(passwordsOf(g, x, others), "one copy, of the newer version").toEqual([passwordAt(5)]);
    expect(triedOtherPuts(g.server, x, atReload).filter((m) => m.baseItemRev === 0), "nothing of the copy is sent after the reload").toEqual([]);
    expect(g.server.items.get(x)!.conflict, "the flag's clear was taken").toBe(false);
    expect(leftOnDisk, "the copy left on disk keeps its source and its mark as they are, the mark said, so no page loaded over it sends the copy").toEqual({ source: true, marks: ["said"] });
  });

  it("two pages of this browser open over one offline copy, both owing the copy whose put the server took with its answer lost, then three commits of the copy do not land in the first page, so it lets go of the copy, which the second page still uses: the first page sends the copy again under the same id and change id and says the line once, and the second page neither sends the copy again nor says the line", async () => {
    const g = await rig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const otherCache = await openVaultCache(BOB);
    const other = await browser(g.server, g.bob.person, g.bob.contacts, { cache: otherCache, again: g.bob.profile, sync: false });
    await openAskGrace(other.store);
    const says = new Says(g.shared);
    const from = g.server.tried.length;
    g.replay(x, 3, true);
    g.server.versionsFail = "fault";
    g.server.losesAnswerFor = (m) => m.op === "put" && m.itemId !== x && m.baseItemRev === 0; // stored, its answer lost
    for (const page of [g.bob, other]) {
      await page.store.sync().catch(() => undefined);
      says.look(page);
    }
    expect(passwordsOf(g, x), "rig: the server took the copy's own put").toEqual([passwordAt(5)]);
    expect([g.bob.store.copySourceOf(x) !== null, other.store.copySourceOf(x) !== null], "rig: both pages owe the copy").toEqual([true, true]);
    const stuck = vi.spyOn(g.cache!, "cursor").mockRejectedValue(new Error("the copy's reads fail")); // no commit of the first page lands from here
    const others = new Set<string>(); // the rows written so that each pull has one to commit: not copies
    for (const k of [1, 2, 3]) {
      const id = crypto.randomUUID();
      others.add(id);
      g.peerWrites(id, itemAt(k, "Printer"), 1);
      await g.bob.store.sync().catch(() => undefined);
      says.look(g.bob);
    }
    stuck.mockRestore();
    g.server.losesAnswerFor = null;
    expect(says.count(), "rig: nothing was said yet").toEqual(NONE);
    expect(g.bob.store.cacheDemoted, "rig: the first page let go of its offline copy").toBe(true);
    expect(other.store.cacheDurable, "rig: the second page still uses it").toBe(true);
    const atBreak = g.server.tried.length;
    for (let i = 0; i < 2; i++) {
      for (const page of [other, g.bob]) {
        await page.store.sync().catch(() => undefined);
        says.look(page);
      }
    }
    expect(sends(g, x, atBreak), "sent again once after the first page let go of the copy, under the copy's id and change id").toEqual({ puts: 1, copyIds: 1, changeIds: 1 });
    expect(sends(g, x, from), "every put of the copy goes under one id and one change id").toMatchObject({ copyIds: 1, changeIds: 1 });
    expect(says.count(), "the line is said once over both pages").toEqual(ONCE);
    expect(passwordsOf(g, x, others), "one copy, of the newer version").toEqual([passwordAt(5)]);
  });

  for (const withCopy of [true, false]) {
    it(`the copy's put taken by the server and its answer lost${withCopy ? ", then the Settings switch's OFF" : ", in a browser that keeps no offline copy"}: the copy not yet taken is owed in the page, counted apart from its changes, until its send again under the same change id is answered; the line is then said once`, async () => {
      await withPersistentStorage(async () => {
        const g = await rig({ withCopy });
        const x = await g.itemSeenAt([2, 3, 5]);
        const says = new Says(g.shared);
        const from = g.server.tried.length;
        g.replay(x, 3, true);
        g.server.losesAnswerFor = (m) => m.op === "put" && m.itemId !== x && m.baseItemRev === 0; // stored, its answer lost
        await g.bob.store.sync().catch(() => undefined);
        g.server.losesAnswerFor = null;
        says.look(g.bob);
        expect(passwordsOf(g, x), "rig: the server took the copy's own put").toEqual([passwordAt(5)]);
        if (withCopy) await letGo(g, ROADS[0]);
        const before = { owed: await g.bob.store.copiesOwedOnlyInPage(), changes: await g.bob.store.unsentChangeCount() };
        await g.bob.store.sync();
        says.look(g.bob);
        const after = { owed: await g.bob.store.copiesOwedOnlyInPage(), changes: await g.bob.store.unsentChangeCount() };
        expect({ before, after }, "counted as owed in the page, never as a change, until its send again is answered").toEqual({ before: { owed: 1, changes: 0 }, after: { owed: 0, changes: 0 } });
        expect(sends(g, x, from), "sent again under the same copy id and change id").toEqual({ puts: 2, copyIds: 1, changeIds: 1 });
        expect(says.count(), "the line is said once").toEqual(ONCE);
        expect(passwordsOf(g, x), "one copy, of the newer version").toEqual([passwordAt(5)]);
      });
    });
  }
});

/** Said once, or never: as {@link Says.count} answers. */
const ONCE = { notices: 1, lines: 1 };
const NONE = { notices: 0, lines: 0 };

/** Each page's notices, told apart from another page's that may carry the same id. */
const pageTags = new WeakMap<object, string>();

/**
 * The lines that an older version won, said in [vaultId] by any page over time: the notices of that line, by page and
 * id, read after each step ({@link look}), and the lines the store logs as it says each one.
 */
class Says {
  private readonly seen = new Set<string>();
  constructor(private readonly vaultId: string) {}

  look(page: Browser): void {
    let tag = pageTags.get(page.store);
    if (tag === undefined) {
      tag = crypto.randomUUID();
      pageTags.set(page.store, tag);
    }
    for (const n of page.store.notices()) if (n.kind === KIND && n.reason === OLDER_WON && n.vaultId === this.vaultId) this.seen.add(`${tag} ${n.id}`);
  }

  count(): { notices: number; lines: number } {
    return { notices: this.seen.size, lines: linesSaid };
  }
}

/** What a tab holds of Bob's account, to turn his own copy off from it. */
function ownTab(g: CheckRig): OwnCopyTab {
  return { client: CLIENT, wire: g.server.wireFor(BOB), mayWrite: everyVault, account: g.bob.account };
}
const CLIENT = { getTokens: (): unknown => ({}), boundUserId: BOB as string | null };
const everyVault = (): boolean => true;

/** Bob's page lets go of its offline copy by [road], while it stays open. */
async function letGo(g: CheckRig, road: Road): Promise<void> {
  if (road === ROADS[0]) {
    // As Settings' switch does: what waits is sent once and the copy removed, then the page lets go of it.
    const r = await turnOwnOfflineCopyOff(BOB, ownTab(g));
    expect(r.gone, "rig: the switch removed the copy").toBe(true);
    g.bob.store.demoteCache();
  } else if (road === ROADS[1]) {
    const send = senderForCopy(CLIENT, g.server.wireFor(BOB), BOB, everyVault, g.bob.account);
    await applyOrgOfflineCachePolicy(false, BOB, { send, server: "srv", mayWrite: everyVault }, { deleteWaitMs: 50 });
  } else if (road === ROADS[2]) {
    await wipeVaultCache(BOB, { keepHeld: true, ownTurnOff: true }); // another tab's "Remove the offline copy now"
  } else {
    await forceClose(g);
  }
}

/**
 * The browser closes the connection of Bob's page ([page], over [cache]; by default the rig's own) to his offline copy,
 * as when its storage is cleared under it; the copy stays. The close is told once no transaction runs: this waits until
 * the page has let go of the copy.
 */
async function forceClose(g: CheckRig, page: Browser = g.bob, cache: VaultCache | undefined = g.cache): Promise<void> {
  const db = (cache as unknown as { db: IDBDatabase }).db;
  forceCloseDatabase(db as unknown as Parameters<typeof forceCloseDatabase>[0]);
  for (let i = 0; i < 100 && page.store.cacheDurable; i++) await new Promise<void>((r) => setTimeout(r, 0));
  expect(page.store.cacheDurable, "rig: the page let go of the copy the browser closed").toBe(false);
}

/** Bob's tab closes: the store lets go of its offline copy, which stays. */
function lock(g: CheckRig): void {
  g.bob.store.close();
  g.cache?.close();
}

/** The passwords of [x]'s copies on the server (the live rows of the vault other than [x], the rig's own and [apart]). */
const passwordsOf = (g: CheckRig, x: string, apart: ReadonlySet<string> = new Set()): (string | null)[] =>
  g
    .copiesOf(x)
    .filter((r) => !apart.has(r.itemId))
    .map((r) => passwordOfRow(g, r));

/** The password of [row], opened here; null where there is no live row. */
const passwordOfRow = (g: CheckRig, row: WireItem | undefined): string | null => (row === undefined || row.deleted ? null : (g.openRow(row).login?.password ?? null));

/**
 * The new copies' puts (of an item other than [x], at base 0) the server was asked to take from index [from] of its
 * tried list on, answered or not: how many, under how many ids and how many change ids.
 */
function sends(g: CheckRig, x: string, from: number): { puts: number; copyIds: number; changeIds: number } {
  const puts = triedOtherPuts(g.server, x, from).filter((m) => m.baseItemRev === 0);
  return { puts: puts.length, copyIds: new Set(puts.map((m) => m.itemId)).size, changeIds: new Set(puts.map((m) => m.mutationId)).size };
}

/**
 * Whether Bob's offline copy keeps the source of a copy owed for [x] at rest (one row for each version, whatever its key),
 * and the states of the marks of its copies, exactly as they are. Read with a connection of its own, as another tab
 * would; only where the copy is still on disk.
 */
async function recordsAtRest(x: string): Promise<{ source: boolean; marks: unknown[] }> {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const r = (globalThis as { indexedDB: IDBFactory }).indexedDB.open(vaultDbName(BOB));
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
  try {
    const rows = await new Promise<{ key: string; value: unknown }[]>((resolve, reject) => {
      const r = db.transaction("kv", "readonly").objectStore("kv").getAll();
      r.onsuccess = () => resolve(r.result as { key: string; value: unknown }[]);
      r.onerror = () => reject(r.error);
    });
    const source = rows.some((row) => row.key.startsWith("item.copysource.") && (row.value as { itemId?: unknown } | null)?.itemId === x);
    const marks = rows
      .filter((row) => row.key.startsWith("item.copyput.") && (row.value as { itemId?: unknown } | null)?.itemId === x)
      .map((row) => (row.value as { state?: unknown }).state);
    return { source, marks };
  } finally {
    db.close();
  }
}

/** The check server, whose push is stored and its answer lost while [losesAnswerFor] answers true for one of its mutations. */
class SwapServer extends CheckServer {
  losesAnswerFor: ((m: Mutation) => boolean) | null = null;

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]): Promise<PushResponse> => {
      const resp = await push(mutations);
      const loses = this.losesAnswerFor;
      if (loses !== null && mutations.some((m) => loses(m))) throw new TypeError("Failed to fetch");
      return resp;
    };
    return w;
  }
}

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, set up as the check rig sets
 * them up, on a {@link SwapServer} that grades puts as the server does. Bob keeps an offline copy unless [withCopy] is
 * false.
 */
async function rig(opts: { withCopy?: boolean } = {}): Promise<CheckRig & { server: SwapServer }> {
  const withCopy = opts.withCopy ?? true;
  const server = new SwapServer();
  server.keepsTrash = true;
  server.grades = true; // a put over a live row is answered as the server answers one: a conflict, the put kept
  const a = person(ALICE);
  const b = person(BOB);
  const cache = withCopy ? await openVaultCache(BOB) : undefined;
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache });
  const shared = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(shared, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, shared);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind, "rig: Bob accepts the vault").toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, shared), "rig: Bob lists the vault").toBe(true);
  // The ask before a show is not the subject here: each page's grace is opened through its real gate.
  await openAskGrace(alice.store);
  await openAskGrace(bob.store);
  return new CheckRig(server, alice, bob, shared, withCopy, cache) as CheckRig & { server: SwapServer };
}
