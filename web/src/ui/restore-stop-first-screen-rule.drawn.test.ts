import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { browserStorage, memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2 } from "../api/wire";
import { fromB64 } from "../crypto/bytes";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import type { Account } from "../vault/account";
import { EMPTY_DOCUMENT } from "../vault/accountdoc";
import { FakeLoginProofs } from "../api/fakeproofs.testkit";
import { browser, FakeSyncServer, seedOfKeys } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting } from "../vault/idbcache";
import { openFromCopy } from "../vault/onboardflow";
import { ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import { buildRegistration } from "../vault/registration";
import { markRestoreStop, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { recordSelfIdentityPub } from "../vault/selfidentity";
import { App } from "./App";
import { randomBytes } from "../crypto/provider";
import { kitDisplayForm } from "../crypto/trust/recoverykit";
import {
  CREATE_ACCOUNT_HERE,
  fill,
  FORKED_NO_COPY,
  GATE_CANCEL,
  REMADE_ACCOUNT_FORGET_ACCOUNT_OPEN,
  REMADE_ACCOUNT_FORGET_CANNOT_TELL_OPEN,
  RESTORED_ASK_OPERATOR,
  RESTORED_KEEP_SAVES,
  RESTORED_STOPPED,
  SIGN_IN,
  SIGN_IN_FORGOT,
  STOPPED_COPY_KEEP,
  STOPPED_COPY_NOT_REMOVED_CANNOT_TELL,
  STOPPED_COPY_NOT_REMOVED_OPEN,
  STOPPED_COPY_REMOVE,
  STOPPED_COPY_REMOVE_ASK,
  STOPPED_COPY_REMOVE_CONFIRM,
  STOPPED_COPY_REMOVE_KEEP_HINT,
  STOPPED_COPY_REMOVED,
  stoppedCopyRemoveAsk,
  UNSENT_LOST_MANY,
  UNSENT_LOST_ONE,
  UNSENT_UNKNOWN,
  withoutLastSentence,
} from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext } from "./opensession";
import { login, markAt, webStorage } from "./restorestop.testkit";
import { POLICY_UNAVAILABLE } from "./errors";
import { accountOpenLockName, clearSession, loadSession, removeStoppedCopy, SESSION_STORAGE_KEY, wipeVaultCache } from "./session";
import { type TabLocks, useTabLocks, webLockRegistry } from "./weblocks.testkit";

/**
 * The first screen's road under a rule of the server that forbids copies ("no copy goes
 * without its person"; on 24 November: the sign-in from the first screen of a stopped account opens its copy). This
 * browser holds no session; its own record binds the typed address to an account whose copy here is stopped and holds
 * the account's keys and items. App is drawn whole, as the page's start, over the real transport, its gate, the pin
 * store and the real IndexedDB copy, with a server double that records every request and socket; the rules are read by
 * App's start from a body the decoder takes, and each case checks that the rule was applied.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const PASSWORD = "correct horse battery";
const EMAIL = "alice@example.org";
const LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES, RESTORED_ASK_OPERATOR];
const POLICY_READ = "GET /api/v1/client-policy";
const INSTANCE_READ = "GET /api/v1/instance";
const SYNCED = ["alpha-login", "beta-login"];
const WAITING = "waiting-change-login";
const ALL = [...SYNCED, WAITING].sort();

/** The rules' answer, with every field the decoder requires: copies forbidden. */
function forbidding(): Record<string, unknown> {
  return {
    minVersion: {}, kdfParams: KDF, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed: false, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
    attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, serverTime: Date.now(), signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
  };
}

let traffic: string[] = [];
function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    traffic.push(route);
    const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    if (route === INSTANCE_READ) return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === POLICY_READ) return json(forbidding());
    if (route === "POST /api/v1/auth/login") return json({ error: "invalid_credentials" }, 401);
    // A prelogin answers a nonce, so the kit's check reaches its send on the kit's proof.
    if (route === "POST /api/v1/auth/prelogin") return json(new FakeLoginProofs(ORIGIN).prelogin({ kdfSalt: "AAECAwQFBgcICQoLDA0ODw", kdfParams: KDF }));
    return json({});
  });
  vi.stubGlobal(
    "WebSocket",
    class {
      constructor(url: string) {
        traffic.push(`WS ${new URL(url, ORIGIN).pathname}`);
      }
      send(): void {}
      close(): void {}
    },
  );
}

let drawn: Drawn[] = [];

/**
 * This browser after a sign-out that left the account's copy (as a stop leaves it until its person's sign-out): no
 * session record; the copy on, holding the account's keys, two synced items and one change that waits; the record that
 * binds [EMAIL] to the account, written at an earlier unlock. The copy is not stopped yet: each case writes its marks.
 */
async function keptCopyWithItems(): Promise<{ userId: string; cursor: number }> {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  localStorage.setItem("andvari.baseUrl", ORIGIN);
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  localStorage.setItem(`andvari.cacheOptIn.${reg.userId}`, "1");
  localStorage.setItem(`andvari.cacheConsentMigrated.${reg.userId}`, "1");
  recordSelfIdentityPub(reg.userId, { identityPub: fromB64(keys.identityPub) } as unknown as Account, EMAIL);
  const unsealed = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId: reg.userId, password: PASSWORD, knownIdentityPub: null });
  if (unsealed.kind !== "opened") throw new Error(unsealed.kind);
  const a = unsealed.opened;
  const fake = new FakeSyncServer();
  fake.tamper = (s, _since, uid) => {
    const own = [...fake.personals].filter(([, u]) => u === uid).map(([vaultId]) => ({ vaultId, type: "personal", rev: s.rev, metaBlob: "", createdAt: 0 }) as (typeof s.vaults)[number]);
    return { ...s, vaults: [...s.vaults.filter((v) => !own.some((o) => o.vaultId === v.vaultId)), ...own] };
  };
  fake.seedState(reg.userId, a.uvk, EMPTY_DOCUMENT);
  const cache = await openVaultCache(reg.userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  const before = await browser(fake, { userId: reg.userId, uvk: a.uvk, identity: a.identity, signing: a.signing, seed: seedOfKeys(reg.userId, a.uvk, keys) }, [], { cache, again: { storage: memoryStorage(), personalVaultId: a.personalVaultId!, personalVk: a.personalVk! } });
  for (const name of SYNCED) await before.store.save(null, login(name));
  await before.store.sync();
  const wire = (before.store as unknown as { wire: { pushMutations: (...a: never[]) => Promise<unknown> } }).wire;
  wire.pushMutations = () => Promise.reject(new TypeError("offline"));
  const nav = globalThis.navigator;
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } }); // a change is kept offline only in a lasting store
  await before.store.save(null, login(WAITING));
  vi.stubGlobal("navigator", nav);
  before.store.close();
  const w = await readWaiting(reg.userId);
  if (w.kind !== "read" || w.cursor === null) throw new Error(w.kind);
  expect(w.cursor).toBeGreaterThan(0);
  expect(loadSession(), "no session is kept").toBeNull();
  return { userId: reg.userId, cursor: w.cursor };
}

/** What [userId]'s copy holds now: its stop, and how many changes wait in it (null: no copy). */
async function copyAsLeft(userId: string): Promise<{ stop: boolean; waiting: number } | null> {
  const w = await readWaiting(userId);
  if (w.kind === "none") return null;
  if (w.kind !== "read") throw new Error(w.kind);
  return { stop: w.stopped, waiting: w.pending.length };
}

function stopBlock(page: HTMLElement): string[] {
  const block = [...page.querySelectorAll(".msg.err[role=alert]")].find((e) => e.textContent?.includes(RESTORED_STOPPED));
  return block ? [...block.querySelectorAll("p")].map((p) => p.textContent ?? "") : [];
}

/**
 * App drawn as the page's start with no session: the first screen, whose start reads the rules and applies them; then
 * its sign-in form, the address and the master password typed and submitted. What left before the submit and after it.
 */
async function signInFromTheFirstScreen(userId: string): Promise<{ app: Drawn; beforeSubmit: string[]; afterSubmit: string[] }> {
  traffic = [];
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  await vi.waitFor(() => expect(buttonsNamed(app.page, SIGN_IN).length).toBeGreaterThan(0), { timeout: 30_000, interval: 10 });
  await vi.waitFor(() => expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied at the start").not.toBeNull(), { timeout: 15_000, interval: 10 });
  await click(buttonsNamed(app.page, SIGN_IN)[0]!);
  await settle(50);
  const beforeSubmit = [...traffic];
  await type(app.page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
  const pw = app.page.querySelector("input[type=password]") as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
  await vi.waitFor(() => expect(ALL.every((n) => (app.page.textContent ?? "").includes(n)) || (app.page.textContent ?? "").includes(FORKED_NO_COPY) || traffic.length > beforeSubmit.length).toBe(true), { timeout: 60_000, interval: 20 });
  await settle(300);
  expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule still stands").not.toBeNull();
  expect((await copyAsLeft(userId))?.waiting, "the copy is kept with its change").toBe(1);
  return { app, beforeSubmit, afterSubmit: traffic.slice(beforeSubmit.length) };
}

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  install();
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

describe("the first screen's road under a rule that forbids copies, for the address of an account whose copy here is stopped", () => {
  it("the copy's own mark: before the form's submit only the start's read of the rules and of the card leave; the typed password opens the copy read-only as the stopped copy, its items read, and nothing leaves after the submit", async () => {
    const c = await keptCopyWithItems();
    const cache = await openVaultCache(c.userId);
    expect(await cache.setRestoreStop(markAt(c.cursor))).toBe(true);
    cache.close();
    expect(restoreStopped(c.userId), "nothing outside the copy holds the stop").toBe(false);
    const { app, beforeSubmit, afterSubmit } = await signInFromTheFirstScreen(c.userId);
    expect([...new Set(beforeSubmit)].sort(), "before the submit: the rules' read and the card's reads, nothing else").toEqual([POLICY_READ, INSTANCE_READ].sort());
    const text = app.page.textContent ?? "";
    expect(text).not.toContain(FORKED_NO_COPY);
    for (const name of ALL) expect(text, name).toContain(name);
    expect(stopBlock(app.page), "the open vault says the stop").toEqual(LINES);
    expect(restoreStopped(c.userId), "the form's read raised the stop outside the copy again").toBe(true);
    expect(await copyAsLeft(c.userId), "the copy keeps its stop").toEqual({ stop: true, waiting: 1 });
    expect(afterSubmit, "nothing after the submit: no prelogin, no login, no key read, no sync, no socket").toEqual([]);
  }, 180_000);

  it("the mark outside the copy only (its own mark never written): the same", async () => {
    const c = await keptCopyWithItems();
    markRestoreStop(c.userId, markAt(c.cursor));
    expect(await copyAsLeft(c.userId), "no own mark in the copy").toEqual({ stop: false, waiting: 1 });
    const { app, beforeSubmit, afterSubmit } = await signInFromTheFirstScreen(c.userId);
    expect([...new Set(beforeSubmit)].sort(), "before the submit: the rules' read and the card's reads, nothing else").toEqual([POLICY_READ, INSTANCE_READ].sort());
    const text = app.page.textContent ?? "";
    expect(text).not.toContain(FORKED_NO_COPY);
    for (const name of ALL) expect(text, name).toContain(name);
    expect(stopBlock(app.page), "the open vault says the stop").toEqual(LINES);
    expect(restoreStopped(c.userId), "the stop stands").toBe(true);
    expect(afterSubmit,"nothing after the submit: no prelogin, no login, no key read, no sync, no socket").toEqual([]);
  }, 180_000);
});

describe("the first screen's read of the server's rules, refused by the stop of a copy", () => {
  it("after a sign-in for the address bound to a stopped account failed, \"Try again\" is refused by the stop: the line that the server was restored from a backup, not that it is briefly unavailable; a read that failed for another reason says that it is", async () => {
    const c = await keptCopyWithItems();
    markRestoreStop(c.userId, markAt(c.cursor));
    // No copy to open: the sign-in for the address goes to the server, which refuses its login.
    await wipeVaultCache(c.userId);
    let policyUp = false;
    const plain = globalThis.fetch;
    const proofs = new FakeLoginProofs(ORIGIN);
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
      const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
      if (route === POLICY_READ) {
        traffic.push(route);
        return policyUp ? json(forbidding()) : json({ error: "unavailable", message: "m" }, 503);
      }
      if (route === "POST /api/v1/auth/prelogin") {
        traffic.push(route);
        return json(proofs.prelogin({ kdfSalt: "AAECAwQFBgcICQoLDA0ODw", kdfParams: KDF }));
      }
      return plain(url, init);
    });
    traffic = [];
    openPage().history.replaceState(null, "", "/");
    const app = await draw(createElement(App));
    drawn.push(app);
    await vi.waitFor(() => expect(buttonsNamed(app.page, SIGN_IN).length).toBeGreaterThan(0), { timeout: 30_000, interval: 10 });
    const policyLine = (): string | null => [...app.page.querySelectorAll(".msg")].map((m) => m.textContent ?? "").find((t) => t.endsWith("Try again")) ?? null;
    await vi.waitFor(() => expect(policyLine(), "the start's read failed: the server is briefly unavailable").toBe(`${POLICY_UNAVAILABLE} Try again`), { timeout: 15_000, interval: 10 });

    // The sign-in for the stopped account's address: its prelogin and its login go, and the login is refused.
    await click(buttonsNamed(app.page, SIGN_IN)[0]!);
    await type(app.page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
    const pw = app.page.querySelector("input[type=password]") as HTMLInputElement;
    await type(pw, PASSWORD);
    await pressEnter(pw);
    await vi.waitFor(() => expect(traffic).toContain("POST /api/v1/auth/login"), { timeout: 60_000, interval: 20 });
    await settle(100);
    await click(buttonsNamed(app.page, "Back")[0]!);

    // "Try again": the server would answer now, but the stop refuses the read before it leaves.
    policyUp = true;
    const before = traffic.length;
    await click(buttonsNamed(app.page, "Try again")[0]!);
    await settle(100);
    expect(traffic.slice(before), "the read did not leave").not.toContain(POLICY_READ);
    expect(policyLine(), "the stop's own line").toBe(`${RESTORED_STOPPED} Try again`);
    expect(says(app.page, `${POLICY_UNAVAILABLE} Try again`)).toBe(false);

    // A later sign-in names another address: from then on the read is not refused, and "Try again" reads the rules.
    await click(buttonsNamed(app.page, SIGN_IN)[0]!);
    const email = app.page.querySelector("input[type=email]") as HTMLInputElement;
    await type(email, "bob@example.org");
    const pw2 = app.page.querySelector("input[type=password]") as HTMLInputElement;
    await type(pw2, PASSWORD);
    const logins = traffic.filter((r) => r === "POST /api/v1/auth/login").length;
    await pressEnter(pw2);
    await vi.waitFor(() => expect(traffic.filter((r) => r === "POST /api/v1/auth/login").length).toBe(logins + 1), { timeout: 60_000, interval: 20 });
    await settle(100);
    await click(buttonsNamed(app.page, "Back")[0]!);
    const again = traffic.length;
    await click(buttonsNamed(app.page, "Try again")[0]!);
    await vi.waitFor(() => expect(policyLine(), "the rules are read").toBeNull(), { timeout: 15_000, interval: 10 });
    expect(traffic.slice(again)).toContain(POLICY_READ);
  }, 180_000);
});

/**
 * The first screen's way out of a stopped copy: under the refusal of the kit's recovery or
 * of the sign-up for the address of an account whose copy here is stopped, "Remove this browser's copy". It asks first,
 * with the address and today's count; "Keep it" removes nothing; "Remove the copy" removes the copy and its stop and
 * sends nothing, and the form then works as for any address.
 */
const VERIFY = "POST /api/v1/recovery/self/verify";
const SIGNUP_START = "POST /api/v1/signup/start";

/** App drawn whole as the page's start with no session, on the first screen, with Web Locks as [locks] (none: undefined). */
async function firstScreen(locks: TabLocks | undefined): Promise<Drawn> {
  backs.push(useTabLocks(locks));
  traffic = [];
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  await vi.waitFor(() => expect(buttonsNamed(app.page, SIGN_IN).length).toBeGreaterThan(0), { timeout: 30_000, interval: 10 });
  await vi.waitFor(() => expect(buttonsNamed(app.page, CREATE_ACCOUNT_HERE).length).toBeGreaterThan(0), { timeout: 15_000, interval: 10 });
  await settle(20);
  return app;
}

/** The kit's recovery by the taps a person makes: "Sign in", "Forgot…", the kit and the address, "Continue" twice. */
async function kitCourse(page: HTMLElement): Promise<void> {
  await click(buttonsNamed(page, SIGN_IN)[0]!);
  await click(buttonsNamed(page, SIGN_IN_FORGOT)[0]!);
  await type(page.querySelector("textarea") as unknown as HTMLInputElement, kitDisplayForm(randomBytes(32)));
  await type(page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
  await click(buttonsNamed(page, "Continue")[0]!);
  await click(buttonsNamed(page, "Continue")[0]!);
  await settle(40);
}

/** "Create an account here", the address, "Send me a code". */
async function signUpCourse(page: HTMLElement): Promise<void> {
  await click(buttonsNamed(page, CREATE_ACCOUNT_HERE)[0]!);
  await type(page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
  await click(buttonsNamed(page, "Send me a code")[0]!);
  await settle(40);
}

const question = (page: HTMLElement): HTMLElement | null => page.querySelector('[data-testid="stopped-copy-remove"]');
const says = (page: HTMLElement, line: string): boolean => [...page.querySelectorAll(".msg")].some((m) => m.textContent === line);

let backs: (() => void)[] = [];
afterEach(() => {
  for (const b of backs.reverse()) b();
  backs = [];
});

describe("the first screen's way out of a stopped copy, under the refusal of the kit's recovery and of the sign-up", () => {
  /** From the refusal to the end: the question, "Keep it", the question again, "Remove the copy", and the line after it. */
  async function wayOut(app: Drawn, c: { userId: string }, after: string): Promise<void> {
    expect(says(app.page, RESTORED_STOPPED), "the refusal").toBe(true);
    await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE)[0]!);
    await vi.waitFor(() => expect(question(app.page)).not.toBeNull(), { timeout: 10_000, interval: 10 });
    expect([...question(app.page)!.querySelectorAll("p")].map((p) => p.textContent), "the question, with the address and the count").toEqual(stoppedCopyRemoveAsk(EMAIL, 1));
    expect([...question(app.page)!.querySelectorAll("p")][1]!.textContent).toBe(UNSENT_LOST_ONE);
    expect([...question(app.page)!.querySelectorAll("button")].map((b) => b.textContent), "the buttons, in order").toEqual([STOPPED_COPY_KEEP, STOPPED_COPY_REMOVE_CONFIRM]);
    const sentBefore = traffic.length;
    await click(buttonsNamed(app.page, STOPPED_COPY_KEEP)[0]!);
    expect(question(app.page), "\"Keep it\" closes the question").toBeNull();
    expect(says(app.page, RESTORED_STOPPED), "the refusal stays").toBe(true);
    expect(await copyAsLeft(c.userId), "the copy stays").not.toBeNull();
    expect(restoreStopped(c.userId), "and its stop").toBe(true);

    await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE)[0]!);
    await vi.waitFor(() => expect(question(app.page)).not.toBeNull(), { timeout: 10_000, interval: 10 });
    await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE_CONFIRM)[0]!);
    await vi.waitFor(() => expect(says(app.page, after)).toBe(true), { timeout: 15_000, interval: 10 });
    expect(traffic.slice(sentBefore), "nothing is sent from the click to the line after it").toEqual([]);
    expect(await copyAsLeft(c.userId), "no copy").toBeNull();
    expect(restoreStopped(c.userId), "no stop").toBe(false);
    expect(says(app.page, RESTORED_STOPPED), "the refusal goes").toBe(false);
    expect(buttonsNamed(app.page, STOPPED_COPY_REMOVE)).toEqual([]);
  }

  it("the kit's recovery: the question, \"Keep it\", \"Remove the copy\"; then the kit's verify sends its request", async () => {
    const c = await keptCopyWithItems();
    markRestoreStop(c.userId, markAt(c.cursor));
    const app = await firstScreen(webLockRegistry().tab());
    await kitCourse(app.page);
    expect(traffic).not.toContain(VERIFY);
    await wayOut(app, c, STOPPED_COPY_REMOVED);
    await click(buttonsNamed(app.page, "Continue")[0]!);
    await vi.waitFor(() => expect(traffic).toContain(VERIFY), { timeout: 30_000, interval: 20 });
  }, 180_000);

  it("\"Create an account\": the same, with the first two sentences of the line after it; then the request for the code is sent", async () => {
    const c = await keptCopyWithItems();
    markRestoreStop(c.userId, markAt(c.cursor));
    const app = await firstScreen(webLockRegistry().tab());
    await signUpCourse(app.page);
    expect(traffic).not.toContain(SIGNUP_START);
    await wayOut(app, c, withoutLastSentence(STOPPED_COPY_REMOVED));
    await click(buttonsNamed(app.page, "Send me a code")[0]!);
    await vi.waitFor(() => expect(traffic).toContain(SIGNUP_START), { timeout: 30_000, interval: 20 });
  }, 180_000);

  it("after the removal, the next submit the form refuses: the refusal shows and the line after the removal does not, on either form", async () => {
    for (const [course, submit, after] of [
      [kitCourse, "Continue", STOPPED_COPY_REMOVED],
      [signUpCourse, "Send me a code", withoutLastSentence(STOPPED_COPY_REMOVED)],
    ] as const) {
      const c = await keptCopyWithItems();
      markRestoreStop(c.userId, markAt(c.cursor));
      const app = await firstScreen(webLockRegistry().tab());
      await course(app.page);
      await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE)[0]!);
      await vi.waitFor(() => expect(question(app.page)).not.toBeNull(), { timeout: 10_000, interval: 10 });
      await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE_CONFIRM)[0]!);
      await vi.waitFor(() => expect(says(app.page, after), after).toBe(true), { timeout: 15_000, interval: 10 });
      // The address is refused again (its account stopped once more): the form refuses the next submit before it sends.
      markRestoreStop(c.userId, markAt(c.cursor));
      await click(buttonsNamed(app.page, submit)[0]!);
      await settle(40);
      expect(says(app.page, RESTORED_STOPPED), `${submit}: the refusal`).toBe(true);
      expect.soft(says(app.page, after), `${submit}: the line after the removal`).toBe(false);
      for (const d of drawn) await d.unmount();
      drawn = [];
    }
  }, 180_000);

  it("the kit's recovery after the removal: \"Cancel\" back to the kit's first step, then \"Continue\" with a kit and the address typed again: the confirm step comes back without the line after the removal", async () => {
    const c = await keptCopyWithItems();
    markRestoreStop(c.userId, markAt(c.cursor));
    const app = await firstScreen(webLockRegistry().tab());
    await kitCourse(app.page);
    await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE)[0]!);
    await vi.waitFor(() => expect(question(app.page)).not.toBeNull(), { timeout: 10_000, interval: 10 });
    await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE_CONFIRM)[0]!);
    await vi.waitFor(() => expect(says(app.page, STOPPED_COPY_REMOVED)).toBe(true), { timeout: 15_000, interval: 10 });
    await click(buttonsNamed(app.page, GATE_CANCEL)[0]!);
    expect(app.page.querySelector("textarea"), "the kit's first step").not.toBeNull();
    await type(app.page.querySelector("textarea") as unknown as HTMLInputElement, kitDisplayForm(randomBytes(32)));
    await type(app.page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
    await click(buttonsNamed(app.page, "Continue")[0]!);
    await settle(40);
    expect(buttonsNamed(app.page, GATE_CANCEL).length, "the confirm step again").toBe(1);
    expect(says(app.page, STOPPED_COPY_REMOVED), "the line after the removal").toBe(false);
  }, 180_000);

  it("a first screen drawn before another tab kept a session record of the stopped account, that tab since closed: \"Remove the copy\" answers that the account is open in another tab on every try, and nothing is removed; after a reload the stopped account's card shows; once the record is gone, the removal is made", async () => {
    const c = await keptCopyWithItems();
    markRestoreStop(c.userId, markAt(c.cursor));
    const app = await firstScreen(webLockRegistry().tab());
    // The other tab kept the account's session (Keep me signed in) and was then closed: its record stands, no tab holds a lock.
    const record = { baseUrl: ORIGIN, userId: c.userId, personalVaultId: "", email: EMAIL, tokens: { accessToken: "a", refreshToken: "r" } };
    localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify(record));
    await kitCourse(app.page);
    for (const attempt of ["first try", "try again"]) {
      await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE)[0]!);
      await vi.waitFor(() => expect(question(app.page)).not.toBeNull(), { timeout: 10_000, interval: 10 });
      const sentBefore = traffic.length;
      await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE_CONFIRM)[0]!);
      await vi.waitFor(() => expect(says(app.page, STOPPED_COPY_NOT_REMOVED_OPEN), attempt).toBe(true), { timeout: 15_000, interval: 10 });
      expect(traffic.slice(sentBefore), attempt).toEqual([]);
      expect((await copyAsLeft(c.userId))?.waiting, `${attempt}: the copy stays with its change`).toBe(1);
      expect(restoreStopped(c.userId), `${attempt}: and its stop`).toBe(true);
    }
    // A reload: the record of the kept session brings the stopped account's card, not the first screen.
    for (const d of drawn) await d.unmount();
    drawn = [];
    openPage().history.replaceState(null, "", "/");
    const again = await draw(createElement(App));
    drawn.push(again);
    await vi.waitFor(() => expect(stopBlock(again.page)).toEqual(LINES), { timeout: 30_000, interval: 10 });
    expect(buttonsNamed(again.page, SIGN_IN), "not the first screen").toEqual([]);
    // The card's sign-out removes the record first (clearSession); with the record gone, the removal is made (the page
    // taken down first, so that nothing of it reads the copy again meanwhile).
    for (const d of drawn) await d.unmount();
    drawn = [];
    clearSession();
    expect(await removeStoppedCopy(c.userId)).toBe("removed");
    expect((await copyAsLeft(c.userId))?.waiting ?? 0, "the copy's change went with it").toBe(0);
    expect(restoreStopped(c.userId), "no stop").toBe(false);
  }, 180_000);

  it("an address not stopped: no button on either form (the kit's verify and the request for the code are sent)", async () => {
    await keptCopyWithItems();
    const kit = await firstScreen(webLockRegistry().tab());
    await kitCourse(kit.page);
    await vi.waitFor(() => expect(traffic).toContain(VERIFY), { timeout: 30_000, interval: 20 });
    expect(buttonsNamed(kit.page, STOPPED_COPY_REMOVE)).toEqual([]);
    for (const d of drawn) await d.unmount();
    drawn = [];
    const signUp = await firstScreen(webLockRegistry().tab());
    await signUpCourse(signUp.page);
    await vi.waitFor(() => expect(traffic).toContain(SIGNUP_START), { timeout: 30_000, interval: 20 });
    expect(buttonsNamed(signUp.page, STOPPED_COPY_REMOVE)).toEqual([]);
  }, 180_000);

  it("a tab that has the account open, and a browser without Web Locks: nothing is removed, the question closes, the refusal stays, and the first screen's own line for that case is said", async () => {
    const c = await keptCopyWithItems();
    markRestoreStop(c.userId, markAt(c.cursor));
    const browserLocks = webLockRegistry();
    void browserLocks.tab().request(accountOpenLockName(c.userId), { mode: "shared" }, () => new Promise(() => {})); // another tab has it open
    for (const [locks, line] of [[browserLocks.tab(), STOPPED_COPY_NOT_REMOVED_OPEN], [undefined, STOPPED_COPY_NOT_REMOVED_CANNOT_TELL]] as const) {
      const app = await firstScreen(locks);
      await kitCourse(app.page);
      await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE)[0]!);
      await vi.waitFor(() => expect(question(app.page)).not.toBeNull(), { timeout: 10_000, interval: 10 });
      const sentBefore = traffic.length;
      await click(buttonsNamed(app.page, STOPPED_COPY_REMOVE_CONFIRM)[0]!);
      await vi.waitFor(() => expect(says(app.page, line), line).toBe(true), { timeout: 15_000, interval: 10 });
      expect(question(app.page)).toBeNull();
      expect(says(app.page, RESTORED_STOPPED), "the refusal stays").toBe(true);
      expect(traffic.slice(sentBefore)).toEqual([]);
      expect((await copyAsLeft(c.userId))?.waiting, "the copy stays with its change").toBe(1);
      expect(restoreStopped(c.userId), "and its stop").toBe(true);
      expect(says(app.page, REMADE_ACCOUNT_FORGET_ACCOUNT_OPEN) || says(app.page, REMADE_ACCOUNT_FORGET_CANNOT_TELL_OPEN), "not the lines of \"Forget the earlier account\"").toBe(false);
      for (const d of drawn) await d.unmount();
      drawn = [];
    }
  }, 180_000);

  it("the lines where the removal can't run are the owner's, approved on 26 November 2026", () => {
    expect(STOPPED_COPY_NOT_REMOVED_OPEN).toBe("This browser's copy wasn't removed, because andvari has this account open in another tab of this browser. Nothing was sent to the server. Close that tab, then try again.");
    expect(STOPPED_COPY_NOT_REMOVED_CANNOT_TELL).toBe("This browser's copy wasn't removed, because this browser can't tell whether andvari has this account open in another tab. Nothing was sent to the server. To remove it, clear this site's data in the browser; that removes every account andvari keeps in this browser.");
  });

  it("the question's count: none at 0, one, three, and where it cannot be counted", () => {
    const ask = (n: number | null) => stoppedCopyRemoveAsk(EMAIL, n);
    const first = fill(STOPPED_COPY_REMOVE_ASK, EMAIL);
    expect(ask(0)).toEqual([first, STOPPED_COPY_REMOVE_KEEP_HINT]);
    expect(ask(1)).toEqual([first, UNSENT_LOST_ONE, STOPPED_COPY_REMOVE_KEEP_HINT]);
    expect(ask(3)).toEqual([first, fill(UNSENT_LOST_MANY, "3"), STOPPED_COPY_REMOVE_KEEP_HINT]);
    expect(ask(null)).toEqual([first, UNSENT_UNKNOWN, STOPPED_COPY_REMOVE_KEEP_HINT]);
    expect(first.startsWith(`Remove this browser's copy of ${EMAIL}? `)).toBe(true);
  });
});
