import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { deleteAccountHere, forgetServerHere, signOutHere } from "../webCacheSeam";
import { accountDataLeft, type FakeCacheStorage, memoryWebStorage, seededCacheStorage } from "../webcache.testkit";
import { loadSession, saveSession } from "./session";

/**
 * When a session ends in this browser by the person's own act (the sign-out, the deletion of the account, "Forget this
 * server"), nothing of the account's sealed data stays in the browser's Cache Storage for this origin: the web vault
 * empties every answer of the API there (whatever put it there: a service worker of an earlier build, a script of this
 * origin), as it empties its offline copy. The browser's HTTP cache is emptied by the server's answer to the sign-out
 * (`Clear-Site-Data: "cache"`), so the sign-out still asks the server; Cache Storage is the part the page itself
 * controls, and the server's header names only the cache (naming "storage" would also take the pins and trust records a
 * sign-out keeps). A browser without Cache Storage ends the session all the same.
 */

const ORIGIN = "https://vault.example.org";
const g = globalThis as { indexedDB?: IDBFactory };
const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));

/** What the transport handed to the network, as `METHOD path`, with the bearer it carried. */
type Sent = { readonly what: string; readonly bearer: string | null };

function stubServer(reachable: boolean): Sent[] {
  const sent: Sent[] = [];
  vi.stubGlobal("fetch", async (url: string | URL, init?: RequestInit) => {
    sent.push({ what: `${init?.method ?? "GET"} ${new URL(String(url)).pathname}`, bearer: new Headers(init?.headers).get("Authorization") });
    if (!reachable) throw new TypeError("Failed to fetch");
    return new Response("ok", { status: 200, headers: { "Content-Type": "text/plain" } });
  });
  return sent;
}

let userId = "";
let cs: FakeCacheStorage;

/** A tab of [userId]'s session on this browser: its record, and a client that holds its pair. */
function signedInTab(): ApiClient {
  saveSession({ baseUrl: ORIGIN, userId, personalVaultId: crypto.randomUUID(), email: "alice@example.com", tokens: null });
  const client = new ApiClient(ORIGIN);
  client.boundUserId = userId;
  client.setTokens({ accessToken: "a", refreshToken: "r" });
  return client;
}

beforeAll(async () => {
  await initSodium();
});

beforeEach(async () => {
  g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", memoryWebStorage());
  vi.stubGlobal("sessionStorage", memoryWebStorage());
  userId = crypto.randomUUID();
  cs = await seededCacheStorage(ORIGIN);
  vi.stubGlobal("caches", cs);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("the person's sign-out", () => {
  it("control: asks the server's sign-out with the session's token, whose answer empties the HTTP cache, and drops the session", async () => {
    const sent = stubServer(true);
    const client = signedInTab();
    expect(await signOutHere(client, userId)).toBe(true);
    expect(sent).toContainEqual({ what: "POST /api/v1/auth/logout", bearer: "Bearer a" });
    expect(loadSession()).toBeNull();
    expect(client.getTokens()).toBeNull();
  });

  it("leaves no answer of the API in Cache Storage", async () => {
    stubServer(true);
    const client = signedInTab();
    expect(accountDataLeft(cs).length, "the rig: the account's answers are there before").toBe(3);
    await signOutHere(client, userId);
    expect(accountDataLeft(cs), "the account's sealed data left in Cache Storage").toEqual([]);
  });

  it("leaves none either when the server cannot be reached (its answer, and its header, never come)", async () => {
    stubServer(false);
    const client = signedInTab();
    expect(await signOutHere(client, userId), "the rig: the sign-out was not confirmed").toBe(false);
    expect(loadSession()).toBeNull();
    expect(accountDataLeft(cs), "the account's sealed data left in Cache Storage").toEqual([]);
  });
});

describe("the deletion of the account, and forgetting the server", () => {
  it("a deletion the server confirmed leaves no answer of the API in Cache Storage", async () => {
    stubServer(true);
    signedInTab();
    await deleteAccountHere(userId, "alice@example.com");
    expect(loadSession(), "the rig: the account's records went").toBeNull();
    expect(accountDataLeft(cs), "the account's sealed data left in Cache Storage").toEqual([]);
  });

  it("forgetting the server sends nothing and leaves no answer of the API in Cache Storage", async () => {
    const sent = stubServer(true);
    const client = signedInTab();
    expect(await forgetServerHere(client, userId)).toBe("forgotten");
    expect(sent, "nothing goes to an origin whose pin is not in force").toEqual([]);
    expect(accountDataLeft(cs), "the account's sealed data left in Cache Storage").toEqual([]);
  });
});

describe("controls", () => {
  it("a browser without Cache Storage ends the session in each of the three ways all the same", async () => {
    // As a browser that has none (an origin that is not a secure context): the name is not there at all.
    Reflect.deleteProperty(globalThis, "caches");
    expect("caches" in globalThis).toBe(false);
    stubServer(true);
    expect(await signOutHere(signedInTab(), userId)).toBe(true);
    expect(loadSession()).toBeNull();
    signedInTab();
    await deleteAccountHere(userId, "alice@example.com");
    expect(loadSession()).toBeNull();
    expect(await forgetServerHere(signedInTab(), userId)).toBe("forgotten");
    expect(loadSession()).toBeNull();
  });

  it("the seam's sign-out is App's: every call in it is a call of App's signOut, and the other two ends are the ones App and the first screen make", () => {
    const seam = readFileSync(here("../webCacheSeam.ts"), "utf8");
    const from = seam.indexOf("// mirror of App.signOut: begin");
    const to = seam.indexOf("// mirror of App.signOut: end");
    expect(from).toBeGreaterThan(-1);
    expect(to).toBeGreaterThan(from);
    const calls = [...seam.slice(from, to).matchAll(/([A-Za-z_$][\w$]*)\s*\(/g)].map((m) => m[1]!).filter((n) => !["await", "if", "return"].includes(n));
    expect(calls.length).toBeGreaterThan(3);
    const app = readFileSync(here("./App.tsx"), "utf8");
    const start = app.indexOf("const signOut = useCallback");
    const end = app.indexOf("const onAccountDeleted = useCallback", start);
    expect(start, "App's signOut moved: point this test at it").toBeGreaterThan(-1);
    expect(end).toBeGreaterThan(start);
    const signOut = app.slice(start, end);
    expect(calls.filter((n) => !signOut.includes(`${n}(`)), "calls of the seam's sign-out that App's signOut does not make").toEqual([]);
    // Deletion: App's onAccountDeleted makes the seam's call; Forget this server: the first screen calls forgetHeldSession.
    const deleted = app.slice(app.indexOf("const onAccountDeleted = useCallback"), app.indexOf("const lockChannelRef = "));
    expect(deleted).toContain("wipeLocalAccountState(userId, email,");
    expect(readFileSync(here("./Welcome.tsx"), "utf8")).toContain("await forgetHeldSession(ctx, held)");
  });
});
