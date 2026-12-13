import "fake-indexeddb/auto";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2 } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { EMPTY_DOCUMENT } from "../vault/accountdoc";
import { browser, FakeSyncServer, seedOfKeys } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting } from "../vault/idbcache";
import { openFromCopy } from "../vault/onboardflow";
import { exclusiveForCopy } from "../vault/policywipe";
import { buildRegistration } from "../vault/registration";
import { clearRestoreStop, markRestoreStop, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { ServerCounterJumpedError } from "../vault/store";
import {
  CARD_FORK,
  CARD_RECORD_DAMAGED,
  CARD_RECORD_DAMAGED_FORGET_NO_SESSION,
  CARD_RECORD_DAMAGED_TITLE,
  fill,
  FORGET_ARMED_LABEL,
  FORGET_DELETES_COPY,
  FORGET_KEEP,
  FORGET_FORK_EXPORT_FIRST,
  FORGET_KEEPS_COPIES,
  FORGET_STOPPED_ARMED_LABEL,
  FORGET_STOPPED_EXPORT_FIRST,
  FORGET_STOPPED_NO_BACKUP,
  FORGET_THIS_SERVER,
  FORKED_COPY_OPEN,
  RESTORED_KEEP_SAVES,
  STOPPED_COPY_NOT_REMOVED_CANNOT_TELL,
  STOPPED_COPY_NOT_REMOVED_OPEN,
  UNSENT_LOST_MANY,
  UNSENT_LOST_ONE,
  UNSENT_UNKNOWN,
} from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { createWebContext, type WebContext } from "./opensession";
import { login, markAt, RESTORE_JUMP, webStorage } from "./restorestop.testkit";
import { accountOpenLockName, clearSession, finishOwedWipes, loadSession, offlineCopyExists, offlineCopyStopped, saveSession, type Session, SESSION_STORAGE_KEY, unsentChangeCount, wipeIsOwed, wipeVaultCache } from "./session";
import { SIGN_OUT_QUESTION, signOutAsk } from "./SignOutLink";
import { useTabLocks, webLockRegistry } from "./weblocks.testkit";
import { forgetServerAsk, Welcome } from "./Welcome";

const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const OTHER: string[] = cards.chains.find((c: { name: string }) => c.name === "public").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const PIN_KEY = `andvari.pin2.${ORIGIN}`;
const DAMAGED = "{not a record";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const PASSWORD = "correct horse battery";
const EMAIL = "alice@example.org";

let served = BASE.slice(0, 2);
let traffic: string[] = [];
function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    traffic.push(`${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`);
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (url.endsWith("/instance")) return json({ cards: served, rotations: [] });
    return json({});
  });
  vi.stubGlobal("WebSocket", class {
    constructor(url: string) {
      traffic.push(`WS ${url}`);
    }
    send(): void {}
    close(): void {}
  });
}

let drawn: Drawn[] = [];
/** This tab's Web Locks (a browser with them, as every browser andvari supports but the oldest), put back after each case. */
let locksBack: () => void = () => {};
let registry = webLockRegistry();

/**
 * Alice's browser with its copy stopped, a pin in force and (when [keep]) her session kept ("ended": with no pair).
 * [course] "restore": three items saved and sent, the server put back to a backup that has two of them, a sync stops the
 * copy (it holds "three", which the server no longer has; nothing unsent). "unsent": two items sent, a third saved while
 * the push fails (the server never got it), then the stop's two marks written by their own functions.
 */
async function stoppedCopy(course: "restore" | "unsent", keep: boolean | "ended") {
  const pinStore = memoryStorage();
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, pinStore, null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  const userId = reg.userId;
  localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
  let session: Session | null = null;
  if (keep) {
    // "ended": the record of a session the server ended, with no pair (the ended card).
    const tokens = keep === "ended" ? null : { accessToken: "a", refreshToken: "r" };
    saveSession({ baseUrl: ORIGIN, userId, personalVaultId: reg.personalVaultId, email: EMAIL, tokens });
    ctx.client.setTokens(tokens);
    ctx.client.boundUserId = userId;
    session = loadSession()!;
  }
  const unsealed = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId, password: PASSWORD, knownIdentityPub: null });
  if (unsealed.kind !== "opened") throw new Error(unsealed.kind);
  const a = unsealed.opened;
  const fake = new FakeSyncServer();
  fake.seedState(userId, a.uvk, EMPTY_DOCUMENT);
  const cache = await openVaultCache(userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  const before = await browser(fake, { userId, uvk: a.uvk, identity: a.identity, signing: a.signing, seed: seedOfKeys(userId, a.uvk, keys) }, [], { cache, again: { storage: memoryStorage(), personalVaultId: a.personalVaultId!, personalVk: a.personalVk! } });
  await before.store.save(null, login("one"));
  await before.store.save(null, login("two"));
  await before.store.sync();
  if (course === "restore") {
    const backup = fake.snapshot();
    await before.store.save(null, login("three"));
    await before.store.sync();
    fake.restoreTo(backup, RESTORE_JUMP);
    expect(await before.store.sync().catch((e: unknown) => e)).toBeInstanceOf(ServerCounterJumpedError);
    before.store.close();
  } else {
    const wire = (before.store as unknown as { wire: { pushMutations: (...x: never[]) => Promise<unknown> } }).wire;
    wire.pushMutations = () => Promise.reject(new TypeError("offline"));
    const nav = globalThis.navigator;
    vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
    await before.store.save(null, login("three-not-sent"));
    vi.stubGlobal("navigator", nav);
    before.store.close();
    const w = await readWaiting(userId);
    if (w.kind !== "read" || w.cursor === null) throw new Error(w.kind);
    const c2 = await openVaultCache(userId);
    expect(await c2.setRestoreStop(markAt(w.cursor))).toBe(true);
    c2.close();
    markRestoreStop(userId, markAt(w.cursor));
  }
  expect(restoreStopped(userId)).toBe(true);
  expect(await offlineCopyExists(userId)).toBe(true);
  return { ctx, pinStore, userId, session };
}

/** The fork, as a pin refresh by a client bound to no stopped account finds it (the stop's gate lets that one through). */
async function fork(ctx: WebContext, userId: string | null) {
  served = OTHER;
  ctx.client.boundUserId = null;
  expect((await ctx.pins.refresh(ORIGIN)).kind).toBe("fork");
  ctx.client.boundUserId = userId;
}

async function drawWelcome(ctx: WebContext, session: Session | null) {
  openPage();
  let forgot = 0;
  const card = await draw(
    createElement(Welcome, {
      ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: session ? { unlock: session } : { fresh: true },
      onReady: () => {},
      onForget: () => {
        forgot++;
      },
    } as never),
  );
  drawn.push(card);
  await vi.waitFor(() => expect(card.page.querySelector("form, [role=alert], button")).not.toBeNull(), { timeout: 10_000, interval: 10 });
  await settle(10);
  return { card, forgot: () => forgot };
}

/** What is drawn: the whole text, every message and the button labels. */
function shown(page: HTMLElement) {
  return {
    text: page.textContent ?? "",
    msgs: [...page.querySelectorAll(".msg")].map((m) => m.textContent ?? ""),
    buttons: [...page.querySelectorAll("button")].map((b) => b.textContent ?? ""),
  };
}

async function left(userId: string, pinStore: { get: (k: string) => string | null }) {
  return { copy: await offlineCopyExists(userId), stop: restoreStopped(userId), session: loadSession() !== null, pin: pinStore.get(PIN_KEY) !== null, wipeOwed: wipeIsOwed(userId) };
}
const ALL_KEPT = { copy: true, stop: true, session: true, pin: true, wipeOwed: false };
const ALL_GONE = { copy: false, stop: false, session: false, pin: false, wipeOwed: false };

/** The first click: it asks, and nothing is deleted yet. */
async function firstClick(card: Drawn, forgot: () => number, armedLabel: string) {
  await click(buttonsNamed(card.page, FORGET_THIS_SERVER)[0]!);
  await vi.waitFor(() => expect(buttonsNamed(card.page, armedLabel).length).toBe(1), { timeout: 10_000, interval: 10 });
  await settle(10);
  expect(forgot()).toBe(0);
  return shown(card.page);
}

/** The second click: the server is forgotten and the copy goes. */
async function secondClick(card: Drawn, forgot: () => number, armedLabel: string) {
  await click(buttonsNamed(card.page, armedLabel)[0]!);
  await vi.waitFor(() => expect(forgot()).toBe(1), { timeout: 10_000, interval: 10 });
  await settle(20);
}

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  served = BASE.slice(0, 2);
  traffic = [];
  install();
  registry = webLockRegistry();
  locksBack = useTabLocks(registry.tab());
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  locksBack();
  locksBack = () => {};
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

describe("Forget this server over a copy stopped after a jump of the server's counter, with the session kept", () => {
  it("a damaged record, nothing unsent: the first click asks (no backup file can be made here) and deletes nothing; Keep this server closes it; the second click removes copy, stop, session and pin, and nothing is sent", async () => {
    const s = await stoppedCopy("restore", true);
    expect(await unsentChangeCount(s.userId)).toBe(0);
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    expect(shown(card.page).text).toContain(CARD_RECORD_DAMAGED_TITLE);
    traffic = [];
    const d1 = await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(d1.msgs).toEqual([FORGET_STOPPED_NO_BACKUP]);
    expect(d1.buttons).toEqual([FORGET_STOPPED_ARMED_LABEL, FORGET_KEEP]);
    // The sign-out's own question names signing out, and the backup file it points to can't be made here.
    expect(d1.text).not.toContain(RESTORED_KEEP_SAVES);
    expect(d1.text).not.toContain(SIGN_OUT_QUESTION);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    await click(buttonsNamed(card.page, FORGET_KEEP)[0]!);
    await settle(10);
    expect(shown(card.page).buttons).toEqual([FORGET_THIS_SERVER]);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    await secondClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
    expect(traffic).toEqual([]);
  }, 180_000);

  it("with the copy switched off, the card holds its own pair in this tab and the session record holds none: the second click removes copy, stop, session and pin, says no refusal, and nothing is sent", async () => {
    const s = await stoppedCopy("restore", true);
    // The copy switched off: the record keeps no pair, and this tab keeps its own (session.ts saveSession).
    localStorage.removeItem(`andvari.cacheOptIn.${s.userId}`);
    saveSession({ ...s.session!, tokens: { accessToken: "a", refreshToken: "r" } });
    expect(JSON.parse(localStorage.getItem(SESSION_STORAGE_KEY)!).tokens).toBeNull();
    const session = loadSession()!;
    expect(session.tokens?.refreshToken).toBe("r");
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card, forgot } = await drawWelcome(s.ctx, session);
    await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    traffic = [];
    await click(buttonsNamed(card.page, FORGET_STOPPED_ARMED_LABEL)[0]!);
    await vi.waitFor(() => expect(forgot() > 0 || shown(card.page).text.includes(STOPPED_COPY_NOT_REMOVED_OPEN)).toBe(true), { timeout: 10_000, interval: 10 });
    await settle(20);
    expect(shown(card.page).text).not.toContain(STOPPED_COPY_NOT_REMOVED_OPEN);
    expect(forgot()).toBe(1);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
    expect(traffic).toEqual([]);
  }, 180_000);

  it("a damaged record, one change not sent: the first click asks with the count, under the approved armed label; the second removes everything", async () => {
    const s = await stoppedCopy("unsent", true);
    expect(await unsentChangeCount(s.userId)).toBe(1);
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    const d1 = await firstClick(card, forgot, FORGET_ARMED_LABEL);
    expect(d1.msgs).toEqual([`${FORGET_STOPPED_NO_BACKUP} ${UNSENT_LOST_ONE}`]);
    expect(d1.buttons).toEqual([FORGET_ARMED_LABEL, FORGET_KEEP]);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    await secondClick(card, forgot, FORGET_ARMED_LABEL);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
  }, 180_000);

  it("a fork: the first click asks for the backup file with the way to it (the copy opens here), the card's open button and line stay; the second click removes everything", async () => {
    const s = await stoppedCopy("restore", true);
    await fork(s.ctx, s.userId);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    const d0 = shown(card.page);
    expect(d0.text).toContain(CARD_FORK);
    expect(d0.text).toContain(FORGET_DELETES_COPY);
    traffic = [];
    const d1 = await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(d1.msgs.filter((m) => m !== CARD_FORK)).toEqual([FORGET_STOPPED_EXPORT_FIRST]);
    expect(buttonsNamed(card.page, FORKED_COPY_OPEN).length).toBe(1);
    expect(d1.text).not.toContain(FORGET_STOPPED_NO_BACKUP);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    await secondClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
    expect(traffic).toEqual([]);
  }, 180_000);

  it("the card of a session the server ended (no pair), damaged record: entry 12 reads whole; the first click asks; the second removes everything, and nothing is sent", async () => {
    const s = await stoppedCopy("restore", "ended");
    expect(s.session?.tokens).toBeNull();
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    const [p1, p2] = fill(CARD_RECORD_DAMAGED, ORIGIN).split("\n");
    const d0 = shown(card.page);
    expect(d0.text).toContain(CARD_RECORD_DAMAGED_TITLE);
    expect(d0.text).toContain(p1);
    expect(d0.text).toContain(p2);
    expect(d0.text).not.toContain(CARD_RECORD_DAMAGED_FORGET_NO_SESSION);
    traffic = [];
    const d1 = await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(d1.msgs).toEqual([FORGET_STOPPED_NO_BACKUP]);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    await secondClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
    expect(traffic).toEqual([]);
  }, 180_000);

  it("the card of a session the server ended (no pair), fork: the first click asks for the backup file; the second removes everything, and nothing is sent", async () => {
    const s = await stoppedCopy("restore", "ended");
    await fork(s.ctx, s.userId);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    traffic = [];
    const d1 = await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(d1.msgs.filter((m) => m !== CARD_FORK)).toEqual([FORGET_STOPPED_EXPORT_FIRST]);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    await secondClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
    expect(traffic).toEqual([]);
  }, 180_000);

  it("no pin record, one change not sent: the question's count is the sign-out's own count line for the same copy", async () => {
    const s = await stoppedCopy("unsent", true);
    s.ctx.pins.forget(ORIGIN);
    expect(await unsentChangeCount(s.userId)).toBe(1);
    const signOut = (await signOutAsk(s.userId))!.text;
    expect(signOut.endsWith(` ${UNSENT_LOST_ONE}`)).toBe(true);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    const d1 = await firstClick(card, forgot, FORGET_ARMED_LABEL);
    expect(d1.msgs).toHaveLength(1);
    expect(d1.msgs[0]!.endsWith(` ${UNSENT_LOST_ONE}`)).toBe(true);
    expect(d1.msgs[0]).toBe(`${FORGET_STOPPED_NO_BACKUP} ${UNSENT_LOST_ONE}`);
  }, 180_000);

  it("no pin record (entry 12 for the kept session): the first click asks as for a damaged record; the second removes copy, stop and session", async () => {
    const s = await stoppedCopy("restore", true);
    s.ctx.pins.forget(ORIGIN);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    expect(shown(card.page).text).toContain(CARD_RECORD_DAMAGED_TITLE);
    const d1 = await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(d1.msgs).toEqual([FORGET_STOPPED_NO_BACKUP]);
    expect(await left(s.userId, s.pinStore)).toEqual({ ...ALL_KEPT, pin: false });
    await secondClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
  }, 180_000);

  it.each(["damaged", "no_pin", "fork"] as const)("another tab has the account open (%s): the second click removes and forgets nothing (copy, stop, session with its pair, record) and says the approved line of an open account; nothing is sent", async (state) => {
    const s = await stoppedCopy("restore", true);
    if (state === "fork") await fork(s.ctx, s.userId);
    if (state === "no_pin") s.ctx.pins.forget(ORIGIN);
    if (state === "damaged") s.pinStore.set(PIN_KEY, DAMAGED);
    const record = s.pinStore.get(PIN_KEY);
    let release: () => void = () => {};
    const holding = new Promise<void>((r) => (release = r));
    let granted = false;
    void registry.tab().request(accountOpenLockName(s.userId), { mode: "shared" }, async () => {
      granted = true;
      await holding;
    });
    await vi.waitFor(() => expect(granted).toBe(true), { timeout: 5_000, interval: 10 });
    try {
      const { card, forgot } = await drawWelcome(s.ctx, s.session);
      traffic = [];
      await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
      await click(buttonsNamed(card.page, FORGET_STOPPED_ARMED_LABEL)[0]!);
      const lines = () => shown(card.page).msgs.filter((m) => m !== CARD_FORK);
      await vi.waitFor(() => expect(lines()).toEqual([STOPPED_COPY_NOT_REMOVED_OPEN]), { timeout: 10_000, interval: 10 });
      await settle(20);
      // The copy was not removed: the error strip says it (role=alert), once, and the polite region does not say it again.
      expect([...card.page.querySelectorAll(".msg.err[role=alert]")].map((r) => r.textContent).filter((t) => t !== CARD_FORK)).toEqual([STOPPED_COPY_NOT_REMOVED_OPEN]);
      expect([...card.page.querySelectorAll("[role=status]")].map((r) => r.textContent)).not.toContain(STOPPED_COPY_NOT_REMOVED_OPEN);
      expect(forgot()).toBe(0);
      expect(await left(s.userId, s.pinStore)).toEqual({ ...ALL_KEPT, pin: state !== "no_pin" });
      expect(s.pinStore.get(PIN_KEY)).toBe(record);
      expect(loadSession()?.tokens).toEqual({ accessToken: "a", refreshToken: "r" });
      expect(s.ctx.client.getTokens()).toEqual({ accessToken: "a", refreshToken: "r" });
      expect(buttonsNamed(card.page, FORGET_THIS_SERVER)).toHaveLength(1);
      expect(buttonsNamed(card.page, FORGET_KEEP)).toHaveLength(0);
      expect(traffic).toEqual([]);
    } finally {
      release();
    }
  }, 180_000);

  it("a browser without Web Locks can't tell whether a tab has it open: nothing is removed, and the approved line for that is said", async () => {
    locksBack();
    locksBack = useTabLocks(undefined);
    const s = await stoppedCopy("restore", true);
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    await click(buttonsNamed(card.page, FORGET_STOPPED_ARMED_LABEL)[0]!);
    await vi.waitFor(() => expect(shown(card.page).msgs).toEqual([STOPPED_COPY_NOT_REMOVED_CANNOT_TELL]), { timeout: 10_000, interval: 10 });
    await settle(20);
    expect(forgot()).toBe(0);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
  }, 180_000);
});

describe("Forget this server over a stopped copy: what happens between the question and the second click", () => {
  it("another tab opens the account after the question shows: the second click removes nothing and says the open-tab line; once that tab lets go, the card asks again and then removes everything", async () => {
    const s = await stoppedCopy("restore", true);
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    traffic = [];
    await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    let release: () => void = () => {};
    const holding = new Promise<void>((r) => (release = r));
    let granted = false;
    const held = registry.tab().request(accountOpenLockName(s.userId), { mode: "shared" }, async () => {
      granted = true;
      await holding;
    });
    await vi.waitFor(() => expect(granted).toBe(true), { timeout: 5_000, interval: 10 });
    await click(buttonsNamed(card.page, FORGET_STOPPED_ARMED_LABEL)[0]!);
    await vi.waitFor(() => expect(shown(card.page).msgs).toEqual([STOPPED_COPY_NOT_REMOVED_OPEN]), { timeout: 10_000, interval: 10 });
    await settle(20);
    expect(forgot()).toBe(0);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    release();
    await held;
    const d2 = await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(d2.msgs).toEqual([FORGET_STOPPED_NO_BACKUP]);
    await secondClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
    expect(traffic).toEqual([]);
  }, 180_000);

  it("the line of a refusal is said until the next click: after Forget this server asks again and Keep this server closes it, the line is not said again", async () => {
    const s = await stoppedCopy("restore", true);
    s.pinStore.set(PIN_KEY, DAMAGED);
    let release: () => void = () => {};
    const holding = new Promise<void>((r) => (release = r));
    let granted = false;
    void registry.tab().request(accountOpenLockName(s.userId), { mode: "shared" }, async () => {
      granted = true;
      await holding;
    });
    await vi.waitFor(() => expect(granted).toBe(true), { timeout: 5_000, interval: 10 });
    try {
      const { card, forgot } = await drawWelcome(s.ctx, s.session);
      await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
      await click(buttonsNamed(card.page, FORGET_STOPPED_ARMED_LABEL)[0]!);
      await vi.waitFor(() => expect(shown(card.page).msgs).toEqual([STOPPED_COPY_NOT_REMOVED_OPEN]), { timeout: 10_000, interval: 10 });
      await settle(20);
      const announced = () => [...card.page.querySelectorAll("[role=status], [role=alert]")].map((r) => r.textContent ?? "");
      expect([...card.page.querySelectorAll(".msg.err[role=alert]")].map((r) => r.textContent)).toEqual([STOPPED_COPY_NOT_REMOVED_OPEN]);
      expect(announced().filter((t) => t === STOPPED_COPY_NOT_REMOVED_OPEN), "said once").toHaveLength(1);
      const d1 = await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
      expect(d1.msgs).toEqual([FORGET_STOPPED_NO_BACKUP]);
      await click(buttonsNamed(card.page, FORGET_KEEP)[0]!);
      await settle(20);
      expect(shown(card.page).msgs).toEqual([]);
      expect(shown(card.page).buttons).toEqual([FORGET_THIS_SERVER]);
      expect(announced()).not.toContain(STOPPED_COPY_NOT_REMOVED_OPEN);
      expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    } finally {
      release();
    }
  }, 180_000);

  it.each(["before the removal", "before the removal, in a browser without Web Locks", "while the removal takes the account's lock"] as const)("another tab signs the same account in afresh %s: the record is not the card's own, so nothing is removed or forgotten, the open-tab line is said, that tab's record and pair stay, and nothing is sent", async (when) => {
    if (when === "before the removal, in a browser without Web Locks") {
      locksBack();
      locksBack = useTabLocks(undefined);
    }
    const s = await stoppedCopy("restore", true);
    s.pinStore.set(PIN_KEY, DAMAGED);
    const fresh = { ...s.session!, tokens: { accessToken: "a2", refreshToken: "r2" } };
    if (when === "while the removal takes the account's lock") {
      // The other tab's sign-in lands just as this tab asks for the account's lock (between the two reads of the record).
      const tab = registry.tab();
      locksBack();
      locksBack = useTabLocks({
        request: (name: string, a: unknown, b?: unknown) => {
          if (name === accountOpenLockName(s.userId) && (a as { mode?: string }).mode === "exclusive") saveSession(fresh);
          return tab.request(name, a, b);
        },
        end: () => tab.end(),
      });
    }
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    traffic = [];
    await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    if (when !== "while the removal takes the account's lock") saveSession(fresh);
    await click(buttonsNamed(card.page, FORGET_STOPPED_ARMED_LABEL)[0]!);
    await vi.waitFor(() => expect(shown(card.page).msgs).toEqual([STOPPED_COPY_NOT_REMOVED_OPEN]), { timeout: 10_000, interval: 10 });
    await settle(20);
    expect(forgot()).toBe(0);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    expect(loadSession()?.tokens).toEqual({ accessToken: "a2", refreshToken: "r2" });
    expect(s.ctx.client.getTokens()).toEqual({ accessToken: "a", refreshToken: "r" });
    expect(traffic).toEqual([]);
  }, 180_000);

  it("another tab signs out while the question shows: the second click forgets the rest without a line, nothing is left half, and nothing is sent", async () => {
    const s = await stoppedCopy("restore", true);
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    // What the other tab's sign-out removes here: the copy (its wipe), its stop and the session record.
    await wipeVaultCache(s.userId);
    clearRestoreStop(s.userId);
    clearSession();
    traffic = [];
    await click(buttonsNamed(card.page, FORGET_STOPPED_ARMED_LABEL)[0]!);
    await vi.waitFor(() => expect(forgot()).toBe(1), { timeout: 10_000, interval: 10 });
    await settle(20);
    expect(shown(card.page).msgs).toEqual([]);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
    expect(s.ctx.client.getTokens()).toBeNull();
    expect(traffic).toEqual([]);
  }, 180_000);

  it("a reload while the question shows: nothing was removed, and the new card asks again before it removes", async () => {
    const s = await stoppedCopy("restore", true);
    s.pinStore.set(PIN_KEY, DAMAGED);
    const a = await drawWelcome(s.ctx, s.session);
    await firstClick(a.card, a.forgot, FORGET_STOPPED_ARMED_LABEL);
    await a.card.unmount();
    drawn = drawn.filter((d) => d !== a.card);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    const b = await drawWelcome(s.ctx, loadSession());
    expect(shown(b.card.page).buttons).toEqual([FORGET_THIS_SERVER]);
    const d1 = await firstClick(b.card, b.forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(d1.msgs).toEqual([FORGET_STOPPED_NO_BACKUP]);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_KEPT);
    await secondClick(b.card, b.forgot, FORGET_STOPPED_ARMED_LABEL);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
  }, 180_000);

  it("the copy's deletion fails in the middle: the forgetting still ends (session and record gone, nothing sent), the browser's stop goes, the copy that stays keeps its own stop and its wipe stays owed, and the next start removes it", async () => {
    const s = await stoppedCopy("restore", true);
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    const f = globalThis.indexedDB as unknown as { deleteDatabase: (n: string) => unknown };
    const del = f.deleteDatabase.bind(f);
    f.deleteDatabase = () => {
      throw new Error("refused");
    };
    try {
      traffic = [];
      await secondClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
      expect(await left(s.userId, s.pinStore)).toEqual({ copy: true, stop: false, session: false, pin: false, wipeOwed: true });
      expect(await offlineCopyStopped(s.userId)).toBe(true);
      expect(s.ctx.client.getTokens()).toBeNull();
      expect(traffic).toEqual([]);
    } finally {
      f.deleteDatabase = del;
    }
    await finishOwedWipes(); // the next start of the app in this browser
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
    expect(traffic).toEqual([]);
  }, 180_000);
});

describe("Forget this server over a stopped copy: no click is taken while the forgetting runs", () => {
  it("while the removal waits for the copy's lock, the button is disabled, a click on it asks nothing and says nothing; then everything goes, and no refusal's line is ever said", async () => {
    const s = await stoppedCopy("restore", true);
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    let release: () => void = () => {};
    const holding = new Promise<void>((r) => (release = r));
    const busy = exclusiveForCopy(s.userId, () => holding);
    let seen: ReturnType<typeof shown>;
    try {
      await click(buttonsNamed(card.page, FORGET_STOPPED_ARMED_LABEL)[0]!);
      await settle(20);
      expect(forgot()).toBe(0);
      const button = buttonsNamed(card.page, FORGET_THIS_SERVER)[0] as HTMLButtonElement;
      expect(button.disabled).toBe(true);
      await click(button);
      await settle(20);
      seen = shown(card.page);
    } finally {
      release();
    }
    await busy;
    await vi.waitFor(() => expect(forgot()).toBe(1), { timeout: 10_000, interval: 10 });
    await settle(20);
    expect(seen.msgs).toEqual([]);
    expect(seen.buttons).toEqual([FORGET_THIS_SERVER]);
    expect(shown(card.page).text).not.toContain(STOPPED_COPY_NOT_REMOVED_OPEN);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
  }, 180_000);

  it("two clicks on the armed button in one go: one forgetting, everything gone, and no refusal's line", async () => {
    const s = await stoppedCopy("restore", true);
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card, forgot } = await drawWelcome(s.ctx, s.session);
    await firstClick(card, forgot, FORGET_STOPPED_ARMED_LABEL);
    const b = buttonsNamed(card.page, FORGET_STOPPED_ARMED_LABEL)[0]!;
    b.click();
    b.click();
    await vi.waitFor(() => expect(forgot()).toBeGreaterThan(0), { timeout: 10_000, interval: 10 });
    await settle(40);
    expect(forgot()).toBe(1);
    expect(shown(card.page).text).not.toContain(STOPPED_COPY_NOT_REMOVED_OPEN);
    expect(await left(s.userId, s.pinStore)).toEqual(ALL_GONE);
  }, 180_000);
});

describe("Forget this server with no session kept: it deletes no copy, and the card does not say it does", () => {
  it("a damaged record: entry 12's first paragraph, and in place of its second the line that forgetting keeps the copies; one click forgets the record only, the stopped copy and its stop stay", async () => {
    const s = await stoppedCopy("restore", false);
    expect(loadSession()).toBeNull();
    s.pinStore.set(PIN_KEY, DAMAGED);
    const { card } = await drawWelcome(s.ctx, null);
    const [p1, p2] = fill(CARD_RECORD_DAMAGED, ORIGIN).split("\n");
    const d0 = shown(card.page);
    expect(d0.text).toContain(CARD_RECORD_DAMAGED_TITLE);
    expect(d0.text).toContain(p1);
    expect(d0.text).not.toContain(p2);
    expect(d0.text).toContain(CARD_RECORD_DAMAGED_FORGET_NO_SESSION);
    await click(buttonsNamed(card.page, FORGET_THIS_SERVER)[0]!);
    await settle(40);
    expect(await left(s.userId, s.pinStore)).toMatchObject({ copy: true, stop: true, session: false, pin: false });
  }, 180_000);

  it("a fork: not the line that forgetting removes the copy, but the one that it keeps them; one click forgets the record only, the copy and its stop stay", async () => {
    const s = await stoppedCopy("restore", false);
    await fork(s.ctx, null);
    const { card } = await drawWelcome(s.ctx, null);
    const d0 = shown(card.page);
    expect(d0.text).toContain(CARD_FORK);
    expect(d0.text).not.toContain(FORGET_DELETES_COPY);
    expect(d0.text).toContain(FORGET_KEEPS_COPIES);
    await click(buttonsNamed(card.page, FORGET_THIS_SERVER)[0]!);
    await settle(40);
    expect(await left(s.userId, s.pinStore)).toMatchObject({ copy: true, stop: true, session: false, pin: false });
  }, 180_000);
});

describe("forgetServerAsk", () => {
  const UID = "4c1d1a7e-0000-4000-8000-000000000001";
  const stopped = async () => true;
  it("over a stopped copy it always asks, by where a backup file can be made, with the count when there is one", async () => {
    expect(await forgetServerAsk(UID, async () => 0, { stopped, where: "no_backup" })).toEqual({ text: FORGET_STOPPED_NO_BACKUP, unsent: 0, stopped: true });
    expect(await forgetServerAsk(UID, async () => 0, { stopped, where: "export" })).toEqual({ text: FORGET_STOPPED_EXPORT_FIRST, unsent: 0, stopped: true });
    expect(await forgetServerAsk(UID, async () => 2, { stopped, where: "export" })).toEqual({ text: `${FORGET_STOPPED_EXPORT_FIRST} ${fill(UNSENT_LOST_MANY, "2")}`, unsent: 2, stopped: true });
    expect(await forgetServerAsk(UID, async () => null, { stopped, where: "no_backup" })).toEqual({ text: `${FORGET_STOPPED_NO_BACKUP} ${UNSENT_UNKNOWN}`, unsent: null, stopped: true });
  });
  it("a copy that is not stopped asks only for changes not sent; a stop that can't be read is not said", async () => {
    expect(await forgetServerAsk(UID, async () => 0, { stopped: async () => false, where: "no_backup" })).toBeNull();
    expect(await forgetServerAsk(UID, async () => 0, { stopped: async () => { throw new Error("idb"); }, where: "export" })).toBeNull();
    expect(await forgetServerAsk(UID, async () => 1, { stopped: async () => false, where: "no_backup" })).toEqual({ text: UNSENT_LOST_ONE, unsent: 1 });
    expect(await forgetServerAsk(null, async () => 3, { stopped, where: "export" })).toBeNull();
  });
  it("on the fork card, with changes not sent or a count it can't tell, it offers the backup file first, then the count", async () => {
    expect(FORGET_FORK_EXPORT_FIRST).toBeTruthy();
    const notStopped = async () => false;
    expect(await forgetServerAsk(UID, async () => 2, { stopped: notStopped, where: "export" })).toEqual({ text: `${FORGET_FORK_EXPORT_FIRST} ${fill(UNSENT_LOST_MANY, "2")}`, unsent: 2 });
    expect(await forgetServerAsk(UID, async () => 1, { stopped: notStopped, where: "export" })).toEqual({ text: `${FORGET_FORK_EXPORT_FIRST} ${UNSENT_LOST_ONE}`, unsent: 1 });
    expect(await forgetServerAsk(UID, async () => null, { stopped: notStopped, where: "export" })).toEqual({ text: `${FORGET_FORK_EXPORT_FIRST} ${UNSENT_UNKNOWN}`, unsent: null });
    // Nothing waits: nothing is asked and nothing offered, as before.
    expect(await forgetServerAsk(UID, async () => 0, { stopped: notStopped, where: "export" })).toBeNull();
    // A stopped copy keeps its own line.
    expect(await forgetServerAsk(UID, async () => 2, { stopped, where: "export" })).toEqual({ text: `${FORGET_STOPPED_EXPORT_FIRST} ${fill(UNSENT_LOST_MANY, "2")}`, unsent: 2, stopped: true });
  });
});
