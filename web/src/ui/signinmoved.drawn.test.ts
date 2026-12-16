import "fake-indexeddb/auto"; // the browser's IndexedDB, where an offline copy would live
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import { declaredOrigin, MOVED_CODE, MOVED_STATUS, movedLine, UNPROVEN_LINE } from "../api/originweb.seam.testkit";
import type { AccountKeysV2 } from "../api/wire";
import { LOGIN, PROOF_HEADER, proofMessage } from "../crypto/authproof";
import { fromB64, toB64, utf8 } from "../crypto/bytes";
import { randomBytes, signVerifyDetached } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { emailNorm } from "../crypto/trust/grammar";
import { vector } from "../crypto/trust/vectors";
import { buildRegistration } from "../vault/registration";
import { SIGN_IN } from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext, type WebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { FreshStart, WRONG_PASSWORD } from "./Welcome";

/**
 * Drawn: the web vault's sign-in at a server that moved (spec 03 §2.1, spec 01 §5.2). The browser still signs for the
 * address it pinned; the server's canonical origin is the new one. A login that names the old address gets the one moved
 * answer, which costs nothing and counts nothing; a login that names nothing is checked as before, against the new
 * address, and fails like a wrong password, counted on the address's back-off.
 *
 * On the moved answer the sign-in reads the card chain again, says where the server went in the approved words when a
 * verified card names it (the web cannot follow a move, §13), or the approved "says it moved" line when none does; it
 * never says the password was wrong, opens no session, and sends no second proof to any origin. Over the real form, the
 * real flow and the real transport; the server double answers as both of the server's names would.
 *
 * The chain is spec/test-vectors/instancecard.json's `base`: cards 0 and 1 at https://vault.example.org, card 2 moves
 * it to https://vault2.example.org:8443.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const ORIGIN2 = "https://vault2.example.org:8443";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const PASSWORD = "correct horse battery";
const EMAIL = "alice@example.org";
/** Every line the sign-in says for a wrong password (Welcome.tsx). */
const WRONG_LINES = ["Wrong email or master password.", "Wrong email, master password, or one-time code.", WRONG_PASSWORD];

const json = (body: unknown, status = 200, headers: Record<string, string> = {}) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", ...headers } });

const headerOf = (init: RequestInit, name: string): string | undefined => {
  const h = init.headers;
  if (h === undefined) return undefined;
  if (h instanceof Headers) return h.get(name) ?? undefined;
  const pairs: [string, string][] = Array.isArray(h) ? (h as [string, string][]) : Object.entries(h as Record<string, string>);
  return pairs.find(([k]) => k.toLowerCase() === name.toLowerCase())?.[1];
};

/** One request as the server double saw it. */
interface Seen {
  readonly origin: string;
  readonly route: string;
  readonly proved: boolean;
}

/**
 * The server, reached at either of its names. [canonical] is its canonical origin. A login that names an origin other
 * than [canonical] gets the moved answer before anything is checked or taken, and then [afterRefusal] runs once (a test
 * changes the chain served from that moment on). A login that names [canonical], or names nothing, is checked as the
 * server checks it: a live prelogin nonce for the address, spent, and the signature over M built from [canonical]; a
 * refused check is one more try on the address's back-off ([wrongTries]).
 */
class MovedServer {
  canonical = ORIGIN;
  served: string[] = BASE.slice(0, 2);
  afterRefusal: (() => void) | null = null;
  readonly seen: Seen[] = [];
  wrongTries = 0;
  accepted = 0;
  kdf: { kdfSalt: string; kdfParams: AccountKeysV2["kdfParams"] } | null = null;
  authPub: Uint8Array | null = null;
  loginAnswer: unknown = null;
  private readonly live = new Map<string, string>();

  install(): void {
    vi.stubGlobal("fetch", async (url: string | URL, init: RequestInit = {}) => this.answer(String(url), init));
    vi.stubGlobal(
      "WebSocket",
      class {
        send(): void {}
        close(): void {}
      },
    );
  }

  private answer(url: string, init: RequestInit): Response {
    const u = new URL(url, ORIGIN);
    const route = `${init.method ?? "GET"} ${u.pathname}`;
    const proof = headerOf(init, PROOF_HEADER);
    this.seen.push({ origin: u.origin, route, proved: proof !== undefined });
    if (route === "GET /api/v1/instance") return json({ cards: this.served, rotations: [] });
    if (route === "POST /api/v1/auth/prelogin" && this.kdf !== null) {
      const subject = emailNorm(String((JSON.parse(String(init.body)) as { email?: unknown }).email ?? "")) ?? "";
      const nonce = toB64(randomBytes(32));
      this.live.set(nonce, subject);
      return json({ ...this.kdf, nonce, expiresAt: 4_102_444_800_000 });
    }
    if (route === "POST /api/v1/auth/login") {
      const named = declaredOrigin(init);
      if (named !== null && named !== this.canonical) {
        const after = this.afterRefusal;
        this.afterRefusal = null;
        after?.();
        return json({ error: MOVED_CODE, message: "error" }, MOVED_STATUS, { "Cache-Control": "no-store" });
      }
      if (this.loginAnswer !== null && proof !== undefined && this.checks(proof, String(init.body ?? ""))) {
        this.accepted++;
        return json(this.loginAnswer);
      }
      this.wrongTries++;
      return json({ error: "invalid_credentials", message: "invalid_credentials" }, 401);
    }
    return json({});
  }

  private checks(proof: string, text: string): boolean {
    const [n, sig] = proof.split(".");
    if (n === undefined || sig === undefined || this.authPub === null) return false;
    const subject = emailNorm(String((JSON.parse(text) as { email?: unknown }).email ?? ""));
    const issuedTo = this.live.get(n);
    this.live.delete(n);
    if (subject === null || issuedTo !== subject) return false;
    try {
      return signVerifyDetached(this.authPub, fromB64(sig), proofMessage(LOGIN, this.canonical, subject, fromB64(n), utf8(text)));
    } catch {
      return false;
    }
  }

  logins(): Seen[] {
    return this.seen.filter((s) => s.route === "POST /api/v1/auth/login");
  }
}

let server: MovedServer;
let drawn: Drawn[] = [];

/** A context as App builds it for the page of the server it dials: the origin's pin taken through the Trust Gate on cards 0 and 1. */
async function pinnedContext(): Promise<WebContext> {
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, memoryStorage(), null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  return ctx;
}

/** An account of [EMAIL] registered at the pinned server, its keys served by the double; nothing of it is kept in this browser. */
async function registered(ctx: WebContext): Promise<void> {
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  server.kdf = { kdfSalt: keys.kdfSalt, kdfParams: keys.kdfParams };
  server.authPub = fromB64(r.authPub);
  server.loginAnswer = { userId: reg.userId, deviceId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd", accessToken: "QUFBQQ", refreshToken: "UlJSUg", accountKeys: keys, role: "member", totpEnrolled: false, mustEnrollTotp: false };
}

/** The first screen as App draws it with no session, its sign-in form open; [opened] says whether the sign-in reached the vault. */
async function firstScreen(ctx: WebContext): Promise<{ page: HTMLElement; opened: () => boolean }> {
  openPage().history.replaceState(null, "", "/");
  let opened = false;
  const screen = await draw(
    createElement(FreshStart, {
      ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, pin: ctx.pins.pinFor(ORIGIN)!, cardNotice: null,
      onReady: () => {
        opened = true;
      },
      onForget: () => {},
    }),
  );
  drawn.push(screen);
  await click(buttonsNamed(screen.page, SIGN_IN)[0]!);
  return { page: screen.page, opened: () => opened };
}

/** Types the address and [password] into the sign-in form and submits it, then waits until the form says something or the vault opened. */
async function signInWith(page: HTMLElement, opened: () => boolean, password = PASSWORD): Promise<void> {
  const before = server.seen.length;
  await type(page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
  const pw = page.querySelector("input[type=password]") as HTMLInputElement;
  await type(pw, password);
  await pressEnter(pw);
  const said = () => [...page.querySelectorAll(".msg")].some((m) => (m.textContent ?? "").trim() !== "");
  await vi.waitFor(() => expect(server.seen.length > before && (opened() || said())).toBe(true), { timeout: 90_000, interval: 20 });
  // Late work of the sign-in (a second login, a read elsewhere) has the time to show before the checks.
  await settle(10);
  await new Promise((r) => setTimeout(r, 200));
  await settle(10);
}

/** What the sign-in sent from its first request on: [at] marks where it began in the double's log. */
function sentSince(at: number): Seen[] {
  return server.seen.slice(at);
}

/**
 * The rule for what a sign-in that met the moved answer sent: everything to the pinned origin; at most one request
 * carried a proof, the login; after it, only reads of the card chain, at least one (the chain read again). With no proof
 * sent, only a prelogin and card reads.
 */
function expectNothingButCardReadsAfterTheProof(sent: readonly Seen[]): void {
  expect(sent.filter((s) => s.origin !== ORIGIN), "nothing went to any other origin").toEqual([]);
  const proofs = sent.map((s, i) => [s, i] as const).filter(([s]) => s.proved);
  expect(proofs.map(([s]) => s.route), "one proof at most, the login's").toEqual(proofs.length === 0 ? [] : ["POST /api/v1/auth/login"]);
  if (proofs.length === 0) {
    expect(sent.filter((s) => s.route !== "POST /api/v1/auth/prelogin" && s.route !== "GET /api/v1/instance"), "no proof sent: only a prelogin and card reads").toEqual([]);
    return;
  }
  const after = sent.slice(proofs[0]![1] + 1);
  expect(after.length, "after the moved answer the card chain was read again").toBeGreaterThan(0);
  expect(after.filter((s) => s.route !== "GET /api/v1/instance"), "after the moved answer only card reads").toEqual([]);
}

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  server = new MovedServer();
  server.install();
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

describe("a sign-in at a server that moved: the approved moved words, never a wrong password, no second proof", () => {
  it("the server moved after this page read its card: the login meets the moved answer, the card is read again, and the page says where the server went", async () => {
    const ctx = await pinnedContext();
    await registered(ctx);
    // The operator signed the move and set the new address as the canonical origin; this page read the chain before.
    server.canonical = ORIGIN2;
    server.afterRefusal = () => {
      server.served = BASE.slice(0, 3);
    };
    const at = server.seen.length;
    const { page, opened } = await firstScreen(ctx);
    await signInWith(page, opened);
    const text = page.textContent ?? "";
    for (const w of WRONG_LINES) expect(text, "never said as a wrong password").not.toContain(w);
    expect(server.wrongTries, "nothing counted as a wrong password").toBe(0);
    expect(text, "the approved words name where the server went").toContain(movedLine(ORIGIN2));
    expect(server.logins(), "one login").toHaveLength(1);
    expect(server.accepted).toBe(0);
    expectNothingButCardReadsAfterTheProof(sentSince(at));
    expect(opened(), "no vault opened").toBe(false);
    expect(ctx.client.getTokens(), "no session held").toBeNull();
    expect(ctx.pins.state(ORIGIN2).kind, "nothing pinned at the new address").toBe("none");
  }, 180_000);

  it("the server says it moved and no verified card names another address: the approved line that names none, never a guess at one", async () => {
    const ctx = await pinnedContext();
    await registered(ctx);
    server.canonical = ORIGIN2; // the chain still names this address
    const at = server.seen.length;
    const { page, opened } = await firstScreen(ctx);
    await signInWith(page, opened);
    const text = page.textContent ?? "";
    for (const w of WRONG_LINES) expect(text, "never said as a wrong password").not.toContain(w);
    expect(server.wrongTries, "nothing counted as a wrong password").toBe(0);
    expect(text, "the approved line").toContain(UNPROVEN_LINE);
    expect(text, "no address but the pinned one is named").not.toContain("vault2.example.org");
    expect(server.logins(), "one login").toHaveLength(1);
    expectNothingButCardReadsAfterTheProof(sentSince(at));
    expect(opened(), "no vault opened").toBe(false);
    expect(ctx.client.getTokens(), "no session held").toBeNull();
    expect(ctx.pins.state(ORIGIN2).kind, "nothing pinned at the new address").toBe("none");
  }, 180_000);

  it("the card already says the server moved when the sign-in starts: the approved words, no wrong password, at most the one login, nothing to the new address", async () => {
    const ctx = await pinnedContext();
    await registered(ctx);
    server.canonical = ORIGIN2;
    server.served = BASE.slice(0, 3);
    const at = server.seen.length;
    const { page, opened } = await firstScreen(ctx);
    await signInWith(page, opened);
    const text = page.textContent ?? "";
    for (const w of WRONG_LINES) expect(text, "never said as a wrong password").not.toContain(w);
    expect(server.wrongTries, "nothing counted as a wrong password").toBe(0);
    expect(text, "the approved words name where the server went").toContain(movedLine(ORIGIN2));
    expect(server.logins().length, "at most one login").toBeLessThanOrEqual(1);
    expect(server.accepted).toBe(0);
    expectNothingButCardReadsAfterTheProof(sentSince(at));
    expect(opened(), "no vault opened").toBe(false);
    expect(ctx.client.getTokens(), "no session held").toBeNull();
  }, 180_000);
});

describe("a server that did not move signs in as before (green today: controls)", () => {
  it("the right password opens the vault, with one login whose proof the server checked", async () => {
    const ctx = await pinnedContext();
    await registered(ctx);
    const { page, opened } = await firstScreen(ctx);
    await signInWith(page, opened);
    await vi.waitFor(() => expect(opened()).toBe(true), { timeout: 90_000, interval: 20 });
    expect(server.logins()).toHaveLength(1);
    expect([server.accepted, server.wrongTries]).toEqual([1, 0]);
    expect(server.seen.every((s) => s.origin === ORIGIN)).toBe(true);
  }, 180_000);

  it("a wrong password is still a wrong password, counted once", async () => {
    const ctx = await pinnedContext();
    await registered(ctx);
    const { page, opened } = await firstScreen(ctx);
    await signInWith(page, opened, "not the password");
    expect(page.textContent ?? "").toContain(WRONG_LINES[0]);
    expect([server.accepted, server.wrongTries]).toEqual([0, 1]);
    expect(server.logins()).toHaveLength(1);
    expect(opened()).toBe(false);
  }, 180_000);
});
