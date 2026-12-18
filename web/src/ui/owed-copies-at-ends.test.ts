// The conflict copies this browser owes and has not seen taken, at the three ends of a session (the sign-out that deletes
// this browser's copy, the server's end, and the browser's own end) and at the person's own sign-out ask. Each is a newer
// version held here that a served older one displaced; it is no change made in this browser (it may be another member's
// edit), so it is counted apart from the changes, wherever it lives: in this browser's copy at rest, where the next page
// that opens the copy makes it and sends it, or only in the open page's memory, where nothing of it outlives the page.
// Each end says both kinds in the words of what that end does with them, and an end with none says what it said before.
import { forceCloseDatabase } from "fake-indexeddb";
import { readdirSync, readFileSync } from "node:fs";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, browser, contact, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache, type VaultCache } from "../vault/idbcache";
import { CheckRig, CheckServer, triedOtherPuts, withPersistentStorage } from "../vault/itemcountercheck.testkit";
import { webStorage } from "../vault/policywipe-held.testkit";
import { copiesOwedAtRest } from "../vault/store";
import {
  fill,
  KEPT_CHANGES_ONE,
  OWED_COPIES_AT_REST_REMOVED_MANY,
  OWED_COPIES_AT_REST_REMOVED_ONE,
  OWED_COPIES_AT_REST_STAY_MANY,
  OWED_COPIES_AT_REST_STAY_ONE,
  OWED_COPIES_IN_PAGE_MANY,
  OWED_COPIES_IN_PAGE_ONE,
  OWED_COPIES_SIGN_OUT_MANY,
  OWED_COPIES_SIGN_OUT_ONE,
  RESTORED_KEEP_SAVES,
  SIGN_IN_ENDED_KEPT,
  SIGN_IN_ENDED_KEPT_COPY,
  UNSENT_LOST_MANY,
  UNSENT_LOST_SESSION_ENDED_ONE,
  UNSENT_SEND_FIRST_SIGN_IN,
  UNSENT_SEND_FIRST_UNLOCK,
  UNSENT_UNKNOWN,
} from "./copy";
import { copiesOwedAtEnd } from "./opensession";
import { loadSession, makeClient, pendingLostKeepingHeld, pendingSyncCount, saveSession, unsentChangeCount } from "./session";
import { clientEndLine, endByClientDecision, heldEndNotice, keptChangesLine, lostChangesLine, NO_OWED_COPIES, sessionEndLine } from "./sessionend";
import { SIGN_OUT_QUESTION, signOutAsk } from "./SignOutLink";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  vi.spyOn(console, "warn").mockImplementation(() => undefined);
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const NOTICE = "The browser's own reason.";
const PAIR = { accessToken: "acc-b", refreshToken: "ref-b" };
/** One owed copy in this browser's copy at rest; one only in the page's memory. Each end test checks App counts it so. */
const AT_REST = { atRest: 1, inPage: 0 } as const;
const IN_PAGE = { atRest: 0, inPage: 1 } as const;

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, on a check server that grades
 * puts as the server does and keeps old versions. Bob keeps an offline copy unless [withCopy] is false.
 */
async function rig(withCopy: boolean): Promise<CheckRig> {
  const server = new CheckServer();
  server.keepsTrash = true;
  server.grades = true;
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
  return new CheckRig(server, alice, bob, shared, withCopy, cache);
}

/**
 * Bob holds the newer version of an item; the server serves an older one with the conflict flag, so Bob owes the copy of
 * his newer version. [taken] false: the copy's put gets no answer, nothing of it is stored, and the copy is not taken.
 * [taken] true: the put is kept, and the source stays while the flag's clear waits on the item's archived versions.
 */
async function owedCopy(g: CheckRig, taken: boolean): Promise<string> {
  const x = await g.itemSeenAt([2, 3, 5]);
  g.replay(x, 3, true);
  if (taken) g.server.versionsFail = "fault";
  else g.server.noAnswerFor = (m) => m.op === "put" && m.itemId !== x && m.baseItemRev === 0;
  await g.bob.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  expect(g.bob.store.copySourceOf(x), "rig: Bob holds the copy's source").not.toBeNull();
  expect(triedOtherPuts(g.server, x).filter((m) => m.baseItemRev === 0).length, "rig: the copy's put was tried").toBeGreaterThan(0);
  expect(g.copiesOf(x).length, taken ? "rig: the server took the copy" : "rig: the server took nothing of the copy").toBe(taken ? 1 : 0);
  return x;
}

/** The browser closes Bob's page's connection to his offline copy, which stays on disk: the page lets go of it. */
async function browserClosesTheCopy(g: CheckRig): Promise<void> {
  const db = (g.cache as unknown as { db: IDBDatabase }).db;
  forceCloseDatabase(db as unknown as Parameters<typeof forceCloseDatabase>[0]);
  for (let i = 0; i < 100 && g.bob.store.cacheDurable; i++) await new Promise<void>((r) => setTimeout(r, 0));
  expect(g.bob.store.cacheDurable, "rig: the page let go of the copy the browser closed").toBe(false);
}

/** Bob's session record with its pair, and a client bound to it, as a tab that holds the session has them. */
function bobsSession() {
  saveSession({ baseUrl: "", userId: BOB, personalVaultId: "", email: "bob@example.org", tokens: PAIR });
  return makeClient(loadSession(), "");
}

describe("the count: every owed copy not taken, where it lives", () => {
  it("in this browser's copy: counted at rest, none in the page; the page that keeps the copy holds it at rest only", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(true);
      await owedCopy(g, false);
      expect(await copiesOwedAtRest(BOB)).toBe(1);
      expect(await copiesOwedAtEnd(BOB, g.bob.store)).toEqual({ atRest: 1, inPage: 0 });
      expect(await copiesOwedAtEnd(BOB, null), "with no page open over the copy").toEqual({ atRest: 1, inPage: 0 });
    });
  });

  it("in a page that keeps no copy: counted in the page, none at rest", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(false);
      await owedCopy(g, false);
      expect(await copiesOwedAtRest(BOB)).toBe(0);
      expect(await copiesOwedAtEnd(BOB, g.bob.store)).toEqual({ atRest: 0, inPage: 1 });
    });
  });

  it("in a page that let go of its copy while the copy stays on disk: counted at rest, where it stays, and not again in the page", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(true);
      await owedCopy(g, false);
      await browserClosesTheCopy(g);
      expect(await copiesOwedAtEnd(BOB, g.bob.store)).toEqual({ atRest: 1, inPage: 0 });
    });
  });

  it("controls: no owed copy, or one taken, counts none anywhere", async () => {
    await withPersistentStorage(async () => {
      for (const withCopy of [true, false]) {
        freshDb();
        const g = await rig(withCopy);
        expect(await copiesOwedAtEnd(BOB, g.bob.store), `nothing owed, ${withCopy ? "with" : "without"} a copy`).toEqual(NO_OWED_COPIES);
        await owedCopy(g, true);
        expect(await copiesOwedAtEnd(BOB, g.bob.store), `the copy taken, ${withCopy ? "with" : "without"} a copy`).toEqual(NO_OWED_COPIES);
      }
    });
  });

  it("a storage not read in time is not asked, and the page's count is waited for within the bound only", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(true);
      await owedCopy(g, false);
      const never = { copiesOwedOnlyInPage: () => new Promise<number>(() => undefined) };
      const at = Date.now();
      expect(await copiesOwedAtEnd(BOB, never, { readCopy: false, pageWaitMs: 50 })).toEqual(NO_OWED_COPIES);
      expect(Date.now() - at, "within the bound").toBeLessThan(2_000);
      expect(await copiesOwedAtEnd(BOB, { copiesOwedOnlyInPage: async () => 2 }, { readCopy: false, pageWaitMs: 50 })).toEqual({ atRest: 0, inPage: 2 });
      expect(await copiesOwedAtEnd(BOB, { copiesOwedOnlyInPage: () => Promise.reject(new Error("no")) })).toEqual({ atRest: 1, inPage: 0 });
      expect(await copiesOwedAtEnd(null, g.bob.store), "no account: nothing").toEqual(NO_OWED_COPIES);
    });
  });
});

describe("the sign-out that deletes this browser's copy (App signOut): both kinds are said, apart from the changes", () => {
  it("a copy at rest goes with the copy, after the lost changes' line; the person's own sign-out asked before, and says none", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(true);
      await owedCopy(g, false);
      const unsynced = await pendingLostKeepingHeld(BOB);
      expect(unsynced, "rig: no change waits").toBe(0);
      const owed = AT_REST;
      const line = sessionEndLine("expired");
      expect(lostChangesLine("expired", line, unsynced, owed)).toBe(`${line} ${OWED_COPIES_AT_REST_REMOVED_ONE}`);
      expect(lostChangesLine("expired", line, 1, owed)).toBe(`${line} ${UNSENT_LOST_SESSION_ENDED_ONE} ${OWED_COPIES_AT_REST_REMOVED_ONE}`);
      expect(lostChangesLine("user", NOTICE, 0, owed), "the browser's own end routed to the sign-out").toBe(`${NOTICE} ${OWED_COPIES_AT_REST_REMOVED_ONE}`);
      expect(lostChangesLine("user", undefined, 3, NO_OWED_COPIES), "the person's own sign-out").toBeUndefined();
      expect(await copiesOwedAtEnd(BOB, g.bob.store), "what App's signOut counts here").toEqual(owed);
    });
  });

  it("a copy only in the page goes with the session", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(false);
      await owedCopy(g, false);
      expect(await pendingLostKeepingHeld(BOB), "rig: no copy, nothing lost with it").toBe(0);
      const owed = IN_PAGE;
      expect(lostChangesLine("revoked", sessionEndLine("revoked"), 0, owed)).toBe(`${sessionEndLine("revoked")} ${OWED_COPIES_IN_PAGE_ONE}`);
      expect(lostChangesLine("expired", undefined, 0, owed)).toBe(OWED_COPIES_IN_PAGE_ONE);
      expect(await copiesOwedAtEnd(BOB, g.bob.store), "what App's signOut counts here").toEqual(owed);
    });
  });

  it("both kinds, many of each, after the count of changes", () => {
    expect(lostChangesLine("expired", NOTICE, 1, { atRest: 2, inPage: 3 })).toBe(
      `${NOTICE} ${UNSENT_LOST_SESSION_ENDED_ONE} ${fill(OWED_COPIES_AT_REST_REMOVED_MANY, "2")} ${fill(OWED_COPIES_IN_PAGE_MANY, "3")}`,
    );
  });

  it("control: with no owed copy, the line is what it was", () => {
    for (const kind of ["expired", "revoked", "unconfirmed", "user"] as const) {
      for (const n of [0, 1, 2]) expect(lostChangesLine(kind, NOTICE, n, NO_OWED_COPIES), `${kind} ${n}`).toBe(lostChangesLine(kind, NOTICE, n));
    }
    expect(lostChangesLine("expired", NOTICE, 0)).toBe(NOTICE);
  });
});

describe("the server's end with the copy kept (App endByServer): both kinds are said, apart from the changes", () => {
  it("a copy at rest stays and is sent at the next sign-in, after the kept changes' line", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(true);
      await owedCopy(g, false);
      const owed = AT_REST;
      const kept = keptChangesLine(await pendingSyncCount(BOB), owed);
      expect(kept).toBe(OWED_COPIES_AT_REST_STAY_ONE);
      expect(heldEndNotice("expired", undefined, sessionEndLine("expired"), kept)).toBe(`${sessionEndLine("expired")} ${OWED_COPIES_AT_REST_STAY_ONE}`);
      expect(keptChangesLine(1, owed)).toBe(`${KEPT_CHANGES_ONE} ${OWED_COPIES_AT_REST_STAY_ONE}`);
      expect(await copiesOwedAtEnd(BOB, g.bob.store), "what App's endByServer counts here").toEqual(owed);
    });
  });

  it("a page that let go of its copy while the copy stays on disk: the owed copy stays with this browser's copy and is sent at the next sign-in", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(true);
      await owedCopy(g, false);
      await browserClosesTheCopy(g);
      const owed = AT_REST;
      expect(keptChangesLine(await pendingSyncCount(BOB), owed)).toBe(OWED_COPIES_AT_REST_STAY_ONE);
      expect(keptChangesLine(1, owed)).toBe(`${KEPT_CHANGES_ONE} ${OWED_COPIES_AT_REST_STAY_ONE}`);
      expect(await copiesOwedAtEnd(BOB, g.bob.store), "what App's endByServer counts here").toEqual(owed);
    });
  });

  it("both kinds, many of each", () => {
    expect(keptChangesLine(0, { atRest: 4, inPage: 2 })).toBe(`${fill(OWED_COPIES_AT_REST_STAY_MANY, "4")} ${fill(OWED_COPIES_IN_PAGE_MANY, "2")}`);
  });

  it("control: with no owed copy, the line is what it was", () => {
    for (const n of [0, 1, 2]) expect(keptChangesLine(n, NO_OWED_COPIES)).toBe(keptChangesLine(n));
    expect(keptChangesLine(0)).toBeUndefined();
  });
});

describe("the browser's own end (App endByClient): both kinds are said, and a copy at rest is never wiped unsaid", () => {
  it("a copy at rest with no change: the copy stays with it, and the line says so (it was signed out and wiped unsaid)", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(true);
      await owedCopy(g, false);
      const client = bobsSession();
      const unsent = await unsentChangeCount(BOB);
      expect(unsent, "rig: no change waits").toBe(0);
      const owed = AT_REST;
      const end = endByClientDecision(client, NOTICE, unsent, owed);
      expect(end.kind, "the copy is kept, not signed out and deleted").toBe("kept");
      expect(end.kind === "kept" && end.line).toBe(`${NOTICE} ${OWED_COPIES_AT_REST_STAY_ONE} ${SIGN_IN_ENDED_KEPT}`);
      expect(client.getTokens(), "no session stays").toBeNull();
      expect(loadSession()).toMatchObject({ userId: BOB, tokens: null });
      expect(await copiesOwedAtEnd(BOB, g.bob.store), "what App's endByClient counts here; the copy keeps the owed copy").toEqual(owed);
    });
  });

  it("a copy only in the page with nothing at rest: nothing stays, so the end is the sign-out, which says it goes with the session", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(false);
      await owedCopy(g, false);
      const client = bobsSession();
      const owed = IN_PAGE;
      expect(endByClientDecision(client, NOTICE, await unsentChangeCount(BOB), owed)).toEqual({ kind: "sign_out" });
      expect(client.getTokens(), "this step changes nothing").toEqual(PAIR);
      expect(lostChangesLine("expired", NOTICE, await pendingLostKeepingHeld(BOB), owed)).toBe(`${NOTICE} ${OWED_COPIES_IN_PAGE_ONE}`);
      expect(lostChangesLine("user", NOTICE, 0, owed)).toBe(`${NOTICE} ${OWED_COPIES_IN_PAGE_ONE}`);
      expect(await copiesOwedAtEnd(BOB, g.bob.store), "what App's endByClient and the sign-out it routes to count here").toEqual(owed);
    });
  });

  it("changes, copies at rest and copies only in the page: each counted and said; what stays is said without the changes", () => {
    bobsSession();
    const end = endByClientDecision(null, NOTICE, 2, { atRest: 1, inPage: 3 });
    expect(end.kind === "kept" && end.line).toBe(`${NOTICE} ${fill(UNSENT_LOST_MANY, "2")} ${OWED_COPIES_AT_REST_STAY_ONE} ${fill(OWED_COPIES_IN_PAGE_MANY, "3")} ${SIGN_IN_ENDED_KEPT_COPY}`);
    expect(clientEndLine(NOTICE, null, { atRest: 0, inPage: 1 })).toBe(`${NOTICE} ${UNSENT_UNKNOWN} ${OWED_COPIES_IN_PAGE_ONE} ${SIGN_IN_ENDED_KEPT_COPY}`);
    expect(clientEndLine(NOTICE, 0, { atRest: 2, inPage: 0 })).toBe(`${NOTICE} ${fill(OWED_COPIES_AT_REST_STAY_MANY, "2")} ${SIGN_IN_ENDED_KEPT}`);
  });

  it("control: with no owed copy, the decision and the line are what they were", () => {
    const client = bobsSession();
    expect(endByClientDecision(client, NOTICE, 0, NO_OWED_COPIES)).toEqual({ kind: "sign_out" });
    expect(client.getTokens()).toEqual(PAIR);
    for (const n of [1, 2, null]) expect(clientEndLine(NOTICE, n, NO_OWED_COPIES)).toBe(clientEndLine(NOTICE, n));
  });
});

describe("the person's own sign-out ask (SignOutLink): every owed copy is counted and said before it", () => {
  it("a copy at rest is said with the question, apart from the changes", async () => {
    await withPersistentStorage(async () => {
      const g = await rig(true);
      expect((await signOutAsk(BOB))?.text, "rig: before the copy is owed, the question alone").toBe(SIGN_OUT_QUESTION);
      await owedCopy(g, false);
      expect(await unsentChangeCount(BOB), "rig: no change waits").toBe(0);
      const ask = await signOutAsk(BOB, undefined, UNSENT_SEND_FIRST_UNLOCK);
      expect(ask?.text).toBe(`${SIGN_OUT_QUESTION} ${OWED_COPIES_SIGN_OUT_ONE} ${UNSENT_SEND_FIRST_UNLOCK}`);
      expect(ask?.unsent, "not counted among the changes").toBe(0);
    });
  });

  it("copies and no change: how to try sending first is said after the copies' line; never over a stopped copy, which sends nothing", async () => {
    const probes = { unsent: async () => 0, durable: async () => true, owed: async () => 2 };
    expect((await signOutAsk("u1", { ...probes, stopped: async () => false }, UNSENT_SEND_FIRST_SIGN_IN))?.text).toBe(
      `${SIGN_OUT_QUESTION} ${fill(OWED_COPIES_SIGN_OUT_MANY, "2")} ${UNSENT_SEND_FIRST_SIGN_IN}`,
    );
    expect((await signOutAsk("u1", { ...probes, stopped: async () => true }, UNSENT_SEND_FIRST_UNLOCK))?.text).toBe(
      `${RESTORED_KEEP_SAVES} ${SIGN_OUT_QUESTION} ${fill(OWED_COPIES_SIGN_OUT_MANY, "2")}`,
    );
  });

  it("changes and copies, many of each: the changes' line, the copies' line, then how to try sending first", async () => {
    const ask = await signOutAsk("u1", { unsent: async () => 2, durable: async () => true, stopped: async () => false, owed: async () => 3 }, UNSENT_SEND_FIRST_UNLOCK);
    expect(ask).toEqual({ text: `${SIGN_OUT_QUESTION} ${fill(UNSENT_LOST_MANY, "2")} ${fill(OWED_COPIES_SIGN_OUT_MANY, "3")} ${UNSENT_SEND_FIRST_UNLOCK}`, unsent: 2 });
  });

  it("a copy owed where no copy is kept is still asked about (with no way to try first given, none is said); a count that cannot be read is not said", async () => {
    expect((await signOutAsk("u1", { unsent: async () => 0, durable: async () => false, stopped: async () => false, owed: async () => 1 }))?.text).toBe(`${SIGN_OUT_QUESTION} ${OWED_COPIES_SIGN_OUT_ONE}`);
    expect(await signOutAsk("u1", { unsent: async () => 0, durable: async () => false, stopped: async () => false, owed: () => Promise.reject(new Error("no")) })).toBeNull();
  });

  it("control: with no owed copy, the ask is what it was", async () => {
    for (const unsent of [0, 1, null]) {
      for (const durable of [true, false]) {
        const probes = { unsent: async () => unsent, durable: async () => durable, stopped: async () => false };
        expect(await signOutAsk("u1", { ...probes, owed: async () => 0 }, UNSENT_SEND_FIRST_UNLOCK), `${unsent} ${durable}`).toEqual(await signOutAsk("u1", probes, UNSENT_SEND_FIRST_UNLOCK));
      }
    }
    expect(await signOutAsk("u1", { unsent: async () => 0, durable: async () => false, stopped: async () => false })).toBeNull();
  });
});

describe("the wiring: each end counts both kinds before it says or deletes anything", () => {
  const read = (p: string) => readFileSync(new URL(p, import.meta.url), "utf8");
  const app = read("./App.tsx");
  const body = (from: string, to: string) => app.slice(app.indexOf(from), app.indexOf(to, app.indexOf(from)));

  it("signOut: an end the person did not ask for counts the page's copies and the copy's, before the wipe and the store's drop", () => {
    const b = body("const signOut = useCallback(", "\n  }, []);");
    const count = b.indexOf(
      "const owed = own ? NO_OWED_COPIES : await copiesOwedAtEnd(uid, shown.kind === \"vault\" && shown.account.userId === uid ? shown.store : null);",
    );
    expect(count).toBeGreaterThan(-1);
    expect(b).toContain("const shown = phaseRef.current;");
    expect(b).toContain("const lostCount = lostChangesLine(kind, notice, unsynced, owed);");
    for (const after of ["clearSession();", "if (uid && !own) void wipeVaultCache(uid, { keepHeld: true });", "setPhase("]) expect(b.indexOf(after), after).toBeGreaterThan(count);
  });

  it("endByServer: the kept road counts both, the page's within the read's bound where the storage did not answer; the other road is the sign-out, which counts them", () => {
    const b = body("const endByServer = useCallback(", "const endSession = ");
    expect(b).toContain(
      "const owed = await copiesOwedAtEnd(uid, p.kind === \"vault\" && p.account.userId === uid ? p.store : null, stop === \"not_read\" ? { readCopy: false, pageWaitMs: START_STOP_READ_MS } : {});",
    );
    expect(b).toContain("const kept = keptChangesLine(stop === \"not_read\" ? 0 : await pendingSyncCount(uid), owed);");
    expect(b).toMatch(/if \(end\.kind === "sign_out"\) \{[^}]*await signOut\(line, kind\);/);
  });

  it("endByClient: counts both after the changes, signs out only where neither a change nor a copy at rest is kept, and keeps the copy otherwise", () => {
    const b = body("const endByClient = useCallback(", "const liveUserId = ");
    const changes = b.indexOf("const unsent = uid === null ? 0 : await unsentChangeCount(uid);");
    const copies = b.indexOf("const owed = await copiesOwedAtEnd(uid, p.kind === \"vault\" && p.account.userId === uid ? p.store : null);");
    expect(changes).toBeGreaterThan(-1);
    expect(copies).toBeGreaterThan(changes);
    expect(b).toMatch(/if \(unsent === 0 && owed\.atRest === 0\) \{\s*await signOut\(notice, kind, undefined, true\);/);
    expect(b).toContain("const end = endByClientDecision(clientRef.current, notice, unsent, owed);");
    expect(b.split("signOut(notice, kind, undefined, true);").length - 1).toBe(2);
  });

  it("the ask is drawn only where no vault is open in the tab (Welcome), so the copies it counts are those at rest", () => {
    const dir = new URL("./", import.meta.url);
    const drawnIn = readdirSync(dir).filter((f) => f.endsWith(".tsx") && readFileSync(new URL(f, dir), "utf8").includes("<SignOutLink"));
    expect(drawnIn).toEqual(["Welcome.tsx"]);
    expect(read("./SignOutLink.tsx")).toContain("const owedProbe = probes?.owed ?? copiesOwedAtRest;");
  });
});
