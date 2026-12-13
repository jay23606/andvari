import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { readFileSync } from "node:fs";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { heldStoreExists, readWaiting } from "../vault/idbcache";
import { change, copyAtRest, freshBrowser, heldCopy, heldStoreWith, parkedAtRest, PERSONAL, SHARED, U, vaultRow } from "./offline-copy-held.testkit";
import * as session from "./session";

/**
 * Only the account's own ends take the held store (sign-out, account deletion, "Forget this server", "Forget the earlier
 * account"), each after a count that includes it. Every other end of a session or of a copy leaves it: the server's end
 * of the session and this browser's own end of it (App.signOut, from endByServer and endByClient), and a removal by a
 * server's rule that has no server to name. What such an end counts as lost is what goes with the copy only: a change
 * kept in the held store too is not lost.
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

const read = (p: string): string => readFileSync(new URL(p, import.meta.url), "utf8");

describe("a removal by the server's rule with no server to name", () => {
  it("removes the copy and leaves the held store with its parked changes", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal")], queued: [change("q1", PERSONAL)] });
    await heldStoreWith([heldCopy(SHARED, [change("p1", SHARED), change("p2", SHARED)])]);
    expect(await session.applyOrgOfflineCachePolicy(false, U)).toBeNull();
    expect((await readWaiting(U)).kind, "the copy is gone").toBe("none");
    expect(await heldStoreExists(U), "the held store stays").toBe(true);
    expect(await parkedAtRest()).toEqual(["p1", "p2"]);
  });
});

describe("the count of an end that leaves the held store", () => {
  it("counts the copy's waiting changes, less those the held store keeps too", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal"), vaultRow(SHARED, "shared")], queued: [change("q1", PERSONAL), change("q2", SHARED)] });
    await heldStoreWith([heldCopy(SHARED, [change("q2", SHARED), change("p3", SHARED)])]);
    const count = (session as unknown as { pendingLostKeepingHeld?: (u: string) => Promise<number> }).pendingLostKeepingHeld;
    expect(typeof count, "session.ts has the count").toBe("function");
    expect(await count!(U), "q2 is kept in the held store: only q1 goes with the copy").toBe(1);
    expect(await session.pendingSyncCount(U), "the copy's own count is unchanged").toBe(2);
  });
});

describe("App.signOut: the held store goes only with the person's own sign-out", () => {
  const app = read("./App.tsx");
  const signOut = app.slice(app.indexOf("const signOut = useCallback("), app.indexOf("// Account deletion (spec 03 §13 client duty"));
  const endByClient = app.slice(app.indexOf("const endByClient = useCallback("), app.indexOf("const liveUserId = "));

  it("an end that is not the person's own wipes the copy and keeps the held store, and counts only what goes with the copy", () => {
    expect(signOut).toContain('const own = kind === "user" && !byBrowser;');
    expect(signOut).toContain("const unsynced = uid ? await (own ? pendingSyncCount(uid) : pendingLostKeepingHeld(uid)) : 0;");
    expect(signOut).toContain("if (uid && !own) void wipeVaultCache(uid, { keepHeld: true });");
    expect(signOut).toContain("else if (uid) void wipeVaultCache(uid);");
    expect(signOut.indexOf("const own = ")).toBeLessThan(signOut.indexOf("const unsynced = "));
  });

  it("this browser's own end (endByClient) signs out as an end that is not the person's", () => {
    const calls = [...endByClient.matchAll(/signOut\([^;]*\);/g)].map((m) => m[0]);
    expect(calls).toEqual(["signOut(notice, kind, undefined, true);", "signOut(notice, kind, undefined, true);"]);
  });
});
