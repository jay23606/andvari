import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient, TrafficStoppedError, type Tokens } from "../api/client";
import { type KeyValue, memoryStorage } from "../api/devicesecret";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { markRestoreStop } from "../vault/restorestop";
import { createWebContext, type WebContext } from "./opensession";
import { signedLoginAs } from "../testing/signedaccount.testkit";
import { webStorage } from "./restorestop.testkit";

/**
 * Design §4.4: no credential goes to a pinned origin before the card chain it serves has verified against the pin in
 * this page load. A browser that kept its pin and its session from an earlier load meets another server at the pinned
 * address (another card, an empty chain, no card at all): no bearer token, no refresh token and no value derived from
 * the password reaches it; the pin and the session's pair are kept; once the real card is served again, the request goes.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const OTHER: string[] = cards.chains.find((c: { name: string }) => c.name === "public").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const PAIR = { accessToken: "acc-1", refreshToken: "ref-1" };
const CARD = `GET ${ORIGIN}/api/v1/instance`;

/** The server at the pinned address: every request, the ones that carried a credential, and what it serves as the card. */
class AddressServer {
  readonly requests: string[] = [];
  readonly credentialed: string[] = [];
  /** The card chain served; null answers the card's read with a page that is not the server's (404). */
  served: string[] | null = BASE.slice(0, 2);
  /** A route answered with this status instead of 200 (the session's expired access token). */
  status: { path: string; code: number } | null = null;
  /** A request to a path containing this waits until [release]. */
  holdPath: string | null = null;
  private held: (() => void) | null = null;
  release(): void {
    this.held?.();
  }
  install(): void {
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      const line = `${init?.method ?? "GET"} ${url}`;
      this.requests.push(line);
      const headers = (init?.headers ?? {}) as Record<string, string>;
      if (headers["Authorization"] || init?.body !== undefined || /\/api\/v\d+\/(auth|recovery\/self)\//.test(new URL(url).pathname)) this.credentialed.push(line);
      if (this.holdPath !== null && url.includes(this.holdPath)) await new Promise<void>((r) => (this.held = r));
      const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
      if (url.endsWith("/instance")) return this.served === null ? new Response("<html>not here</html>", { status: 404 }) : json({ cards: this.served, rotations: [] });
      if (this.status !== null && url.includes(this.status.path)) return json({ error: "unauthorized", message: "expired" }, this.status.code);
      return json([]);
    });
  }
}

/** The storage of a browser whose earlier page load pinned the origin on the base chain. */
async function pinnedEarlier(server: AddressServer): Promise<KeyValue> {
  const storage = memoryStorage();
  const earlier = createWebContext(new ApiClient(ORIGIN), ORIGIN, storage, null);
  const g = await earlier.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  earlier.pins.confirmTrustGate(g.ticket);
  server.requests.length = 0;
  return storage;
}

/** This page load: the kept pin, the kept session's pair, bound to its account, nothing read from the server yet. */
function thisLoad(storage: KeyValue): WebContext {
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, storage, null);
  ctx.client.boundUserId = ALICE;
  ctx.client.setTokens(PAIR);
  return ctx;
}

let server: AddressServer;
beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  server = new AddressServer();
  server.install();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("design §4.4: the card verifies before the first credential of a page load", () => {
  it("another card at the pinned address: no bearer, no sign-in; the card's read carries nothing; the pin forks; the pair is kept", async () => {
    const storage = await pinnedEarlier(server);
    const before = storage.get(`andvari.pin2.${ORIGIN}`);
    const ctx = thisLoad(storage);
    server.served = OTHER;
    await expect(ctx.wire.devices()).rejects.toBeInstanceOf(TrafficStoppedError);
    await expect(ctx.wire.prelogin("alice@example.org")).rejects.toBeInstanceOf(TrafficStoppedError);
    await expect(signedLoginAs(ctx.wire, "alice@example.org", "x")).rejects.toBeInstanceOf(TrafficStoppedError);
    expect(server.credentialed).toEqual([]);
    expect(server.requests).toEqual([CARD]);
    expect(ctx.pins.state(ORIGIN).kind).toBe("forked");
    expect(JSON.parse(storage.get(`andvari.pin2.${ORIGIN}`)!).hash).toBe(JSON.parse(before!).hash);
    expect(ctx.client.getTokens()).toEqual(PAIR);
  });

  for (const [what, served] of [["an empty chain", []], ["no card (a page that is not the server's)", null]] as const) {
    it(`${what} at the pinned address: nothing that carries a credential is sent, the pin and the pair are kept, and the real card lets it go`, async () => {
      const storage = await pinnedEarlier(server);
      const before = storage.get(`andvari.pin2.${ORIGIN}`);
      const ctx = thisLoad(storage);
      server.served = served === null ? null : [...served];
      const refused = await ctx.wire.devices().catch((e: unknown) => e);
      expect(refused, "answered as no answer: a change waits as it does offline").toBeInstanceOf(TypeError);
      await expect(signedLoginAs(ctx.wire, "alice@example.org", "x")).rejects.toBeInstanceOf(TypeError);
      await expect(ctx.client.logout()).rejects.toBeInstanceOf(TypeError);
      expect(server.credentialed).toEqual([]);
      expect(server.requests.every((r) => r === CARD)).toBe(true);
      expect(storage.get(`andvari.pin2.${ORIGIN}`)).toBe(before);
      expect(ctx.client.getTokens()).toEqual(PAIR);
      // The real card again: one read in front, then the request with its bearer; later ones need no new read.
      server.served = BASE.slice(0, 2);
      server.requests.length = 0;
      await ctx.wire.devices();
      await ctx.wire.devices();
      expect(server.requests).toEqual([CARD, `GET ${ORIGIN}/api/v1/account/devices`, `GET ${ORIGIN}/api/v1/account/devices`]);
    });
  }

  it("a refresh after a read of the card that did not verify: no refresh token leaves, and the pair is kept unmarked", async () => {
    const storage = await pinnedEarlier(server);
    const ctx = thisLoad(storage);
    // The request leaves while the card verifies, and its answer (an expired token) comes after a later read failed.
    server.holdPath = "/account/devices";
    server.status = { path: "/account/devices", code: 401 };
    const asked = ctx.wire.devices().catch((e: unknown) => e);
    await vi.waitFor(() => expect(server.requests).toContain(`GET ${ORIGIN}/api/v1/account/devices`));
    server.served = [];
    expect((await ctx.pins.refresh(ORIGIN)).kind).toBe("withheld");
    server.requests.length = 0;
    server.credentialed.length = 0;
    server.release();
    expect(await asked).toBeInstanceOf(TypeError);
    expect(server.requests).toEqual([CARD]);
    expect(server.credentialed).toEqual([]);
    expect(ctx.client.getTokens()).toEqual(PAIR);
  });

  it("a stopped copy: the one card read goes in front of its keys' read, with no credential; another card lets nothing more go", async () => {
    const storage = await pinnedEarlier(server);
    markRestoreStop(ALICE, { at: 1, cursor: 10, served: 1_000_000_010 });
    const ctx = thisLoad(storage);
    // A route the stop refuses starts no card read.
    await expect(ctx.wire.devices()).rejects.toBeInstanceOf(TrafficStoppedError);
    expect(server.requests).toEqual([]);
    await ctx.wire.accountKeys().catch(() => null);
    expect(server.requests).toEqual([CARD, `GET ${ORIGIN}/api/v1/account/keys`]);
    expect(server.credentialed).toEqual([`GET ${ORIGIN}/api/v1/account/keys`]);

    const other = thisLoad(await pinnedEarlier(server));
    server.requests.length = 0;
    server.credentialed.length = 0;
    server.served = OTHER;
    await expect(other.wire.accountKeys()).rejects.toBeInstanceOf(TrafficStoppedError);
    expect(server.requests).toEqual([CARD]);
    expect(server.credentialed).toEqual([]);
  });

  it("a refresh whose card read hangs, then a reload: nothing was marked or written, and the reloaded tab renews", { timeout: 12_000 }, async () => {
    // Its own limit, below the 15 s refresh fetch and the 20 s refresh lock wait this test must never wait out.
    const storage = await pinnedEarlier(server);
    // The pair as the browser keeps it for every tab, and every write of it.
    let kept: Tokens | null = { ...PAIR };
    const writes: (Tokens | null)[] = [];
    const keep = (t: Tokens | null) => {
      writes.push(t === null ? null : { ...t });
      kept = t === null ? null : { ...t };
    };
    const ctx = createWebContext(new ApiClient(ORIGIN, { ...PAIR }, keep, () => kept), ORIGIN, storage, null);
    ctx.client.boundUserId = ALICE;
    // The request leaves once the card verified; its answer (an expired token) comes after a later read did not verify.
    server.holdPath = "/account/devices";
    server.status = { path: "/account/devices", code: 401 };
    const asked = ctx.wire.devices().catch((e: unknown) => e);
    await vi.waitFor(() => expect(server.requests).toContain(`GET ${ORIGIN}/api/v1/account/devices`));
    server.served = [];
    expect((await ctx.pins.refresh(ORIGIN)).kind).toBe("withheld");
    server.requests.length = 0;
    server.credentialed.length = 0;
    // The refresh's card read hangs.
    server.holdPath = "/instance";
    server.release();
    await vi.waitFor(() => expect(server.requests).toEqual([CARD]));
    await new Promise((r) => setTimeout(r, 0));
    expect(writes, "nothing written while the card read hangs").toEqual([]);
    expect(kept).toEqual(PAIR);
    expect(ctx.client.getTokens()).toEqual(PAIR);

    // A reload past the window of a second try: the kept pair is the one this load starts from.
    const later = Date.now() + 60_000;
    const clock = vi.spyOn(Date, "now").mockReturnValue(later);
    try {
      server.holdPath = null;
      server.served = BASE.slice(0, 2);
      server.requests.length = 0;
      server.credentialed.length = 0;
      const reloaded = createWebContext(new ApiClient(ORIGIN, kept, keep, () => kept), ORIGIN, storage, null);
      reloaded.client.boundUserId = ALICE;
      await reloaded.wire.devices().catch(() => null);
      expect(server.credentialed, "the reloaded tab's refresh leaves after its card read").toContain(`POST ${ORIGIN}/api/v1/auth/refresh`);
      expect(server.requests[0]).toBe(CARD);
      expect(reloaded.client.getTokens(), "the session is not ended here").not.toBeNull();
    } finally {
      clock.mockRestore();
    }

    // The hung read ends with no card: the first tab's refresh is held back unsent, and it writes nothing.
    server.served = [];
    server.requests.length = 0;
    server.credentialed.length = 0;
    const writesBefore = writes.length;
    server.release();
    expect(await asked).toBeInstanceOf(TypeError);
    expect(server.credentialed).toEqual([]);
    expect(writes.length).toBe(writesBefore);
    expect(ctx.client.getTokens()).toEqual(PAIR);
  });
});
