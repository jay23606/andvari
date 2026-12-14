import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2 } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { NullCache } from "../vault/idbcache";
import { openFromCopy } from "../vault/onboardflow";
import { buildRegistration } from "../vault/registration";
import type { VaultStore } from "../vault/store";
import { createWebContext, enterVault } from "./opensession";
import { webStorage } from "./restorestop.testkit";

/**
 * Spec 01 §2: a kit capture's entry stopped by an end sends nothing more. The real opening (enterVault) reads the entry's
 * signal before the first sync starts and before the quiet re-key (which reads it again before the policy is fetched and
 * before it derives from the typed password); an entry already stopped there opens nothing at the server. Without a
 * signal, or with one not aborted, the opening sends as before.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const PASSWORD = "correct horse battery";
const EMAIL = "alice@example.org";

let traffic: string[] = [];
const stores: VaultStore[] = [];

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  traffic = [];
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    traffic.push(`${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`);
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (url.endsWith("/instance")) return json({ cards: BASE.slice(0, 2), rotations: [] });
    return json({});
  });
  vi.stubGlobal("WebSocket", class {
    send(): void {}
    close(): void {}
  });
});
afterEach(() => {
  for (const s of stores.splice(0)) s.close();
  vi.unstubAllGlobals();
});

/** A signed-in browser's opening of Alice's account, online, with the password the sign-in verified. */
async function opening() {
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, memoryStorage(), null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
  const u = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId: reg.userId, password: PASSWORD, knownIdentityPub: null });
  if (u.kind !== "opened") throw new Error(u.kind);
  traffic = [];
  return (signal?: AbortSignal) =>
    enterVault(ctx, { opened: u.opened, keys, wrap: u.wrap, email: EMAIL, pin: u.pin, cardNotice: null, mode: "online", password: PASSWORD, ...(signal !== undefined ? { signal } : {}) }, async () => new NullCache());
}

const settle = async () => {
  for (let i = 0; i < 20; i++) await new Promise((r) => setTimeout(r, 0));
};

describe("the vault's opening: the entry's signal", () => {
  it("an entry stopped before its sends: no first sync, no policy fetch, no re-key", async () => {
    const enter = await opening();
    const stop = new AbortController();
    stop.abort();
    const r = await enter(stop.signal);
    stores.push(r.store);
    await settle();
    expect({ reKey: r.reKey, traffic }).toEqual({ reKey: "stopped", traffic: [] });
  });

  it("an entry not stopped: the first sync and the policy fetch go as before", async () => {
    const enter = await opening();
    const r = await enter(new AbortController().signal);
    stores.push(r.store);
    await settle();
    expect(r.reKey).not.toBe("stopped");
    expect(traffic.some((t) => t.endsWith("/client-policy"))).toBe(true);
    expect(traffic.some((t) => t.includes("/sync"))).toBe(true);
  });

  it("an entry stopped while the policy is fetched: the first sync it started sends nothing more (held changes, the pull, the leaves)", async () => {
    const enter = await opening();
    const real = fetch;
    let answerPolicy: () => void = () => {};
    const policyHeld = new Promise<void>((resolve) => (answerPolicy = resolve));
    let policyAsked = false;
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      if (url.endsWith("/client-policy")) {
        policyAsked = true;
        await policyHeld;
      }
      return real(url, init);
    });
    const stop = new AbortController();
    const entering = enter(stop.signal);
    for (let i = 0; i < 200 && !policyAsked; i++) await new Promise((r) => setTimeout(r, 0));
    stop.abort();
    const atStop = traffic.length;
    answerPolicy();
    const r = await entering;
    stores.push(r.store);
    await r.store.resendHeldChanges().catch(() => []);
    const pull = await r.store.sync().then(() => "sent", (e: unknown) => (e as Error).name);
    await r.shared.leaveAgainForDeclines().catch(() => {});
    await settle();
    expect({ policyAsked, pull, after: traffic.slice(atStop).filter((t) => !t.endsWith("/client-policy")) }).toEqual({ policyAsked: true, pull: "SessionClosedError", after: [] });
  });
});
