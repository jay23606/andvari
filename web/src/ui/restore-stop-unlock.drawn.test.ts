import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2 } from "../api/wire";
import { toB64 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import type { Account } from "../vault/account";
import { EMPTY_DOCUMENT } from "../vault/accountdoc";
import { browser, FakeSyncServer, seedOfKeys } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { openFromCopy } from "../vault/onboardflow";
import { buildRegistration } from "../vault/registration";
import { clearRestoreStop, holdRestoreStopInTab, markRestoreStop, RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { loadSelfIdentityPub } from "../vault/selfidentity";
import { ServerCounterJumpedError, type VaultStore } from "../vault/store";
import { ENDED_COPY_OPEN, FORKED_NO_COPY, OFFLINE_COPY_ABOUT, OFFLINE_COPY_UNREADABLE, OPERATOR_NOT_ON_WEB } from "./copy";

// The verified card's operator, as a server could serve it: true for the account named here (null: the card's own answer).
let operatorFor: string | null = null;
vi.mock("../vault/pinstore", async (real) => {
  const r = await real<typeof import("../vault/pinstore")>();
  return { ...r, cardNamesOperator: (pin: unknown, userId: string) => (operatorFor !== null && userId === operatorFor) || r.cardNamesOperator(pin as never, userId) };
});
import { CARD_FORK, DEVICES_UNAVAILABLE, FORKED_COPY_OPEN, FORKED_COPY_READ, RESTORED_ASK_OPERATOR, RESTORED_KEEP_SAVES, RESTORED_KEEP_SAVES_OPERATOR, RESTORED_STATUS, RESTORED_STOPPED, SESSION_ENDED_HELD, TWO_STEP_CHECK_FAILED, UNSENT_SEND_FIRST_SIGN_IN, UNSENT_SEND_FIRST_UNLOCK } from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { UNREACHABLE } from "./errors";
import { copyRestoreStopped, createWebContext, enterVault, type LoginMeta, type WebContext } from "./opensession";
import { cardReadsCarriedNothing, failingOpens, login, markAt, RESTORE_JUMP, statusOf, watchCardReads, webStorage } from "./restorestop.testkit";
import { loadSession, type OwnCopyTab, policyWipeQuestion, saveSession, type Session, WIPE_OWED_PREFIX, wipeIsOwed } from "./session";
import type { Mutation } from "../api/types";
import { UNSENT_SEND_FIRST, unsentLine } from "./copy";
import { endedByServer } from "./sessionend";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL, SIGN_OUT_QUESTION } from "./SignOutLink";
import { Vault } from "./Vault";
import { Welcome, WRONG_PASSWORD } from "./Welcome";

/**
 * The way into a browser's copy that stopped after a jump of the server's counter (vault/restorestop.ts), after a reload: its session record still holds its tokens. The copy's own mark is read from the
 * copy, the vault opens in the stopped copy's own mode (read-only, nothing recorded, written or sent), and the unlock
 * card of an account that is not stopped, or whose pin is forked, is today's. Over the real card, the real IndexedDB
 * copy, the real transport and its gate, with a server double that counts every request and socket. These cases are
 * about the honest app with a server's data: a server that serves another page is out of reach of every one of them.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const OTHER: string[] = cards.chains.find((c: { name: string }) => c.name === "public").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const PASSWORD = "correct horse battery";
const EMAIL = "alice@example.org";
const LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES, RESTORED_ASK_OPERATOR];
/** The same block on the card of an account the card names as the operator: its second line in that account's words. */
const OPERATOR_LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES_OPERATOR, RESTORED_ASK_OPERATOR];
/** The open vault's read of the account's reset requests: a stopped copy still sends it. */
const ALERT_READ = `GET ${ORIGIN}/api/v1/account/recovery-requests`;
const CARD_READ = `GET ${ORIGIN}/api/v1/instance`;

/** The server double: every request and socket the web client makes. */
class CountingServer {
  readonly requests: string[] = [];
  readonly sockets: string[] = [];
  served = BASE.slice(0, 2);
  install(): void {
    const self = this;
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      self.requests.push(`${init?.method ?? "GET"} ${url}`);
      const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
      if (url.endsWith("/instance")) return json({ cards: self.served, rotations: [] });
      return json({});
    });
    vi.stubGlobal(
      "WebSocket",
      class {
        constructor(url: string) {
          self.sockets.push(url);
        }
        send(): void {}
        close(): void {}
      },
    );
  }
  get traffic(): string[] {
    return [...this.requests, ...this.sockets];
  }
}

/**
 * IndexedDB whose opens wait until [release] (a slow disk): each open is made on the real factory once released, and its
 * events are passed on. Everything else is the real factory's.
 */
function heldIndexedDb(real: IDBFactory): { factory: IDBFactory; release: () => void } {
  let release!: () => void;
  const gate = new Promise<void>((r) => (release = r));
  const open = (name: string, version?: number): IDBOpenDBRequest => {
    let req: IDBOpenDBRequest | null = null;
    const held: Record<string, unknown> = { onsuccess: null, onerror: null, onupgradeneeded: null, onblocked: null };
    for (const k of ["result", "error", "transaction", "readyState", "source"]) Object.defineProperty(held, k, { get: () => (req as unknown as Record<string, unknown> | null)?.[k] });
    void gate.then(() => {
      req = version === undefined ? real.open(name) : real.open(name, version);
      for (const ev of ["success", "error", "upgradeneeded", "blocked"]) {
        (req as unknown as Record<string, unknown>)[`on${ev}`] = (e: Event) => (held[`on${ev}`] as ((e: Event) => void) | null)?.call(held, e);
      }
    });
    return held as unknown as IDBOpenDBRequest;
  };
  const factory = { open, deleteDatabase: real.deleteDatabase.bind(real), cmp: real.cmp.bind(real), databases: real.databases?.bind(real) } as unknown as IDBFactory;
  return { factory, release };
}

/** A context as App builds it after a reload: the origin's pin settled, the transport bound to the kept session. */
async function pinnedContext(server: CountingServer): Promise<WebContext> {
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, memoryStorage(), null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  void server;
  return ctx;
}

async function registered(ctx: WebContext) {
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  return { keys, userId: reg.userId, personalVaultId: reg.personalVaultId };
}

/** The session kept after a reload, tokens and all, with this browser's copy of the account on. */
function keepSession(ctx: WebContext, userId: string, personalVaultId: string): Session {
  localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
  const tokens = { accessToken: "a", refreshToken: "r" };
  saveSession({ baseUrl: ORIGIN, userId, personalVaultId, email: EMAIL, tokens });
  ctx.client.setTokens(tokens);
  ctx.client.boundUserId = userId; // as makeClient binds it to the session it was built for
  return loadSession()!;
}

/**
 * Alice's browser after a reload: her copy (its keys, a cursor) and her kept session; the copy's stop written by its
 * own functions ([copyMark]: the copy's own mark, [localMark]: the localStorage mark).
 */
async function heldCopy(server: CountingServer, opts: { localMark: boolean; copyMark: boolean }) {
  const ctx = await pinnedContext(server);
  const { keys, userId, personalVaultId } = await registered(ctx);
  const session = keepSession(ctx, userId, personalVaultId);
  const cache = await openVaultCache(userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  await cache.setCursor(10);
  if (opts.copyMark) expect(await cache.setRestoreStop(markAt(10))).toBe(true);
  cache.close();
  if (opts.localMark) markRestoreStop(userId, markAt(10));
  server.requests.length = 0;
  return { ctx, userId, session };
}

type Opened = { account: Account; store: VaultStore; meta: LoginMeta };

/** The card App draws for a kept session, and what it hands App when a vault opens. */
async function drawCard(ctx: WebContext, session: Session): Promise<{ card: Drawn; opened: () => Opened | null; forgot: () => number }> {
  openPage();
  let opened: Opened | null = null;
  let forgot = 0;
  const card = await draw(
    createElement(Welcome, {
      ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { unlock: session },
      onReady: (account: Account, store: VaultStore, meta: LoginMeta) => {
        opened = { account, store, meta };
      },
      onForget: () => {
        forgot++;
      },
    }),
  );
  drawn.push(card);
  // The card settles once its pin is (the first paint shows "Checking this server…").
  await vi.waitFor(() => expect(card.page.querySelector("form, [role=alert]")).not.toBeNull(), { timeout: 10_000, interval: 10 });
  await settle();
  return { card, opened: () => opened, forgot: () => forgot };
}

/** The stop's block on [page]: its paragraphs' text in order ([] when none). */
function stopBlock(page: HTMLElement): string[] {
  const block = [...page.querySelectorAll(".msg.err[role=alert]")].find((e) => e.textContent?.includes(RESTORED_STOPPED));
  return block ? [...block.querySelectorAll("p")].map((p) => p.textContent ?? "") : [];
}

/** What the card shows. */
const cardOf = (page: HTMLElement) => ({
  welcomeBack: (page.textContent ?? "").includes("Welcome back"),
  lines: stopBlock(page),
  copyRead: (page.textContent ?? "").includes(FORKED_COPY_READ),
  open: buttonsNamed(page, FORKED_COPY_OPEN).length,
  unlock: buttonsNamed(page, "Unlock").length,
  signIn: page.querySelectorAll('input[type="email"]').length,
  signOut: buttonsNamed(page, SIGN_OUT_LABEL).length,
  notice: (page.textContent ?? "").includes(UNREACHABLE),
});

const STOPPED_CARD = { welcomeBack: true, lines: LINES, copyRead: true, open: 1, unlock: 0, signIn: 0, signOut: 1, notice: false };

/** Types [password] into the card's one password field and presses the button named [button]. */
async function submitWith(page: HTMLElement, password: string, button: string): Promise<void> {
  const fields = [...page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
  expect(fields.length).toBe(1);
  await type(fields[0]!, password);
  const [b] = buttonsNamed(page, button);
  expect(b, button).toBeDefined();
  await click(b!);
}

/** Waits for the vault to open (the copy is unsealed with the master password first). */
async function waitOpened(opened: () => Opened | null): Promise<Opened> {
  await vi.waitFor(() => expect(opened()).not.toBeNull(), { timeout: 60_000, interval: 20 });
  return opened()!;
}

/**
 * The vault App draws over an opened session (its transport is the session's, behind the gate), at the vault's own
 * address (its views are addressed by the page's path, and a case before may have left it on another view).
 */
async function drawOpenVault(o: Opened, ownCopyTab?: () => OwnCopyTab | null): Promise<Drawn> {
  openPage().history.replaceState(null, "", "/");
  const v = await draw(
    createElement(Vault, {
      account: o.account, store: o.store, client: o.meta.client, usageWire: o.meta.usageWire, email: EMAIL, policy: null, settings: o.meta.settings,
      readOnlyCopy: o.store.isReadOnlyCopy(), openedFromCopy: o.meta.openedFrom === "offline", isAdmin: false, mustChangePassword: false, offlineRecoveryReminder: false, onLock: () => {}, onRevoked: () => {},
      ...(ownCopyTab ? { ownCopyTab } : {}),
    }),
  );
  drawn.push(v);
  await settle(10);
  return v;
}

let drawn: Drawn[] = [];
let server: CountingServer;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  server = new CountingServer();
  server.install();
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

/**
 * An online sign-in (or an unlock) of an account whose copy here is stopped, as enterVault is called for it: this
 * browser's copy with its keys and a wrap left pending beside them, the stop's marks as asked, and a key set served at
 * the sign-in that differs from the copy's. Returns what the copy holds afterwards.
 */
async function enteredOverCopy(opts: { localMark: boolean; copyMark: boolean; copyOn?: boolean; mode?: "online" | "offline" }) {
  const ctx = await pinnedContext(server);
  const { keys, userId } = await registered(ctx);
  if (opts.copyOn !== false) localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
  const unsealed = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId, password: PASSWORD, knownIdentityPub: null });
  if (unsealed.kind !== "opened") throw new Error(unsealed.kind);
  const pending = { kdfSalt: unsealed.wrap.kdfSalt, kdfParams: unsealed.wrap.kdfParams, wrappedUvk: toB64(randomBytes(72)) };
  const cache = await openVaultCache(userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  expect(await cache.setPendingWraps([pending])).toBe(true);
  await cache.setCursor(10);
  if (opts.copyMark) expect(await cache.setRestoreStop(markAt(10))).toBe(true);
  cache.close();
  if (opts.localMark) markRestoreStop(userId, markAt(10));
  ctx.client.setTokens({ accessToken: "a", refreshToken: "r" }); // the pair the sign-in's login installed
  const served: AccountKeysV2 = { ...keys, kdfSalt: toB64(randomBytes(16)), wrappedUvk: toB64(randomBytes(72)) };
  server.requests.length = 0;
  const r = await enterVault(ctx, { opened: unsealed.opened, keys: served, wrap: unsealed.wrap, email: EMAIL, pin: unsealed.pin, cardNotice: null, mode: opts.mode ?? "online" });
  await settle(20);
  const after = await openVaultCache(userId);
  const copy = { keys: await after.accountKeysV2(), pending: (await after.pendingWraps()).map((w) => w.wrappedUvk) };
  after.close();
  return { r, userId, keys, served, pending, copy, ctx };
}

describe("enterVault for an account whose copy here is stopped", () => {
  it("online, known only from the copy's mark, with a served key set: the copy's keys and pending wraps stay as they were, and the store freezes as restored", async () => {
    const { r, userId, keys, pending, copy } = await enteredOverCopy({ localMark: false, copyMark: true });
    expect(copy).toEqual({ keys, pending: [pending.wrappedUvk] });
    expect(r.store.readOnlyCopyReason()).toBe("restored");
    expect(r.meta.openedFrom).toBe("restored_copy");
    expect(restoreStopped(userId), "the store's hydrate raised the localStorage mark again").toBe(true);
    // The records of the sign-in were written before the copy was read: the account's identity at this address, and
    // the session record with the pair the sign-in installed.
    expect(loadSession()).toMatchObject({ userId, email: EMAIL, tokens: { accessToken: "a", refreshToken: "r" } });
    expect(loadSelfIdentityPub(userId, EMAIL)).not.toBeNull();
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("online, with the localStorage mark at its start: the same, and the sign-in's records are written as before (the person's sign-out then finds the account and ends the stop)", async () => {
    const { r, userId, keys, pending, copy } = await enteredOverCopy({ localMark: true, copyMark: false });
    expect(copy).toEqual({ keys, pending: [pending.wrappedUvk] });
    expect(r.store.readOnlyCopyReason()).toBe("restored");
    expect(r.meta.openedFrom).toBe("restored_copy");
    expect(loadSession()).toMatchObject({ userId, email: EMAIL });
    expect(loadSelfIdentityPub(userId, EMAIL)).not.toBeNull();
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("an unlock from the copy while the server is out of reach (offline), with the copy's mark: opens as the stopped copy too", async () => {
    const { r, keys, pending, copy } = await enteredOverCopy({ localMark: false, copyMark: true, mode: "offline" });
    expect(copy).toEqual({ keys, pending: [pending.wrappedUvk] });
    expect(r.store.readOnlyCopyReason()).toBe("restored");
    expect(r.meta.openedFrom).toBe("restored_copy");
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("an account that is not stopped (so already): the served key set replaces the copy's, its pending wraps are settled, and its first sync is sent", async () => {
    const { r, served, copy } = await enteredOverCopy({ localMark: false, copyMark: false });
    expect(copy).toEqual({ keys: served, pending: [] });
    expect(r.store.isReadOnlyCopy()).toBe(false);
    expect(r.meta.openedFrom).toBe("online");
    await vi.waitFor(() => expect(server.requests.some((q) => q.includes("/sync"))).toBe(true), { timeout: 10_000, interval: 10 });
  }, 120_000);

  it("a mark with no copy behind it (the copy is off here): the vault opens read-only as the stopped copy, empty, and nothing is sent (so already)", async () => {
    const { r } = await enteredOverCopy({ localMark: true, copyMark: false, copyOn: false });
    expect(r.store.readOnlyCopyReason()).toBe("restored");
    expect(r.store.list()).toEqual([]);
    expect(server.traffic).toEqual([]);
  }, 120_000);
});

/** Opens the vault's Settings view. */
async function openSettings(v: Drawn): Promise<void> {
  const b = v.page.querySelector('button[aria-label="Settings"]');
  expect(b, "the Settings button").not.toBeNull();
  await click(b!);
  await settle(30);
}

describe("Settings of a stopped copy, over the real transport", () => {
  it("with both marks: the vault, then Settings, send nothing but the vault's read of the reset requests, and Settings says nothing of a two-step check that failed", async () => {
    const { r } = await enteredOverCopy({ localMark: true, copyMark: true });
    expect(r.store.readOnlyCopyReason()).toBe("restored");
    const v = await drawOpenVault(r);
    await openSettings(v);
    expect(v.page.textContent).toContain("Appearance");
    expect(v.page.textContent).not.toContain(TWO_STEP_CHECK_FAILED);
    expect(v.page.textContent).not.toContain(DEVICES_UNAVAILABLE);
    expect(server.traffic).toEqual([ALERT_READ]);
  }, 120_000);

  it("with the copy's mark only, where the browser refuses to keep the localStorage mark (the stop is then held for the tab): Settings asks nothing (the same Settings of an account that is not stopped asks for two-step sign-in and the devices)", async () => {
    const { r: open } = await enteredOverCopy({ localMark: false, copyMark: false });
    const control = await drawOpenVault(open);
    server.requests.length = 0;
    await openSettings(control);
    await vi.waitFor(() => expect(server.requests.map((q) => q.replace(ORIGIN, ""))).toEqual(expect.arrayContaining(["GET /api/v1/account/totp", "GET /api/v1/account/devices"])), { timeout: 10_000, interval: 10 });
    for (const d of drawn) await d.unmount();
    drawn = [];
    open.store.close();

    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { r, userId } = await enteredOverCopy({ localMark: false, copyMark: true });
    expect(r.store.readOnlyCopyReason()).toBe("restored");
    expect(restoreStopped(userId), "the mark could not be raised again: held for the tab").toBe(true);
    const v = await drawOpenVault(r);
    server.requests.length = 0;
    server.sockets.length = 0; // the socket of the vault above, which is not stopped
    await openSettings(v);
    await settle(20);
    expect(server.traffic).toEqual([]);
  }, 180_000);
});

describe("the offline copy's card in Settings of a stopped copy", () => {
  it("with the localStorage mark: the card is not drawn, so the copy cannot be turned off there (the stop ends by the sign-out)", async () => {
    const { r } = await enteredOverCopy({ localMark: true, copyMark: false });
    expect(r.store.readOnlyCopyReason()).toBe("restored");
    const v = await drawOpenVault(r);
    await openSettings(v);
    expect(v.page.textContent).toContain("Appearance");
    expect(v.page.textContent).not.toContain(OFFLINE_COPY_ABOUT);
  }, 120_000);

  it("with the stop held for the tab (the storage refused the mark, the start read the copy's own): the card is not drawn", async () => {
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { r, userId } = await enteredOverCopy({ localMark: false, copyMark: true });
    holdRestoreStopInTab(userId);
    expect(localStorage.getItem(RESTORE_STOP_PREFIX + userId), "the browser refused the localStorage mark").toBeNull();
    expect(restoreStopped(userId), "held for the tab").toBe(true);
    const v = await drawOpenVault(r);
    await openSettings(v);
    expect(v.page.textContent).toContain("Appearance");
    expect(v.page.textContent).not.toContain(OFFLINE_COPY_ABOUT);
    clearRestoreStop(userId);
  }, 120_000);

  it("its twin, a copy that is not stopped: the card is drawn and its switch turns the copy off as before", async () => {
    const { r, userId, ctx } = await enteredOverCopy({ localMark: false, copyMark: false });
    expect(r.store.isReadOnlyCopy()).toBe(false);
    // What App hands the card: this tab's client, bound to the account, and the wire to the server double.
    const open = { userId, personalVaultId: r.account.personalVaultId, pulled: () => r.store.pulledInThisSession(), mayWrite: (vaultId: string) => r.store.mayWrite(vaultId) };
    const tab: OwnCopyTab = { client: ctx.client, wire: ctx.wire, mayWrite: policyWipeQuestion(open, userId) };
    const v = await drawOpenVault(r, () => tab);
    await openSettings(v);
    expect(v.page.textContent).toContain(OFFLINE_COPY_ABOUT);
    const toggle = await vi.waitFor(() => {
      const t = v.page.querySelector<HTMLInputElement>(".check input[type=checkbox]");
      expect(t?.checked, "the copy is on").toBe(true);
      return t!;
    }, { timeout: 10_000, interval: 10 });
    await click(toggle);
    await vi.waitFor(() => expect(localStorage.getItem(`andvari.cacheChoice.${userId}`), "the account's own no").toBe("no"), { timeout: 10_000, interval: 10 });
  }, 120_000);
});

describe("the copy's own mark, read from the copy", () => {
  it("a copy carrying it answers yes and raises the localStorage mark again, with caching off too; a copy without it answers no", async () => {
    const ctx = await pinnedContext(server);
    const { keys, userId, personalVaultId } = await registered(ctx);
    keepSession(ctx, userId, personalVaultId);
    server.requests.length = 0; // the pin's first chain
    const cache = await openVaultCache(userId);
    expect(await cache.setAccountKeysV2(keys)).toBe(true);
    cache.close();
    expect(await copyRestoreStopped(userId)).toBe(false);
    const again = await openVaultCache(userId);
    expect(await again.setRestoreStop(markAt(10))).toBe(true);
    again.close();
    expect(restoreStopped(userId)).toBe(false);
    expect(await copyRestoreStopped(userId)).toBe(true);
    expect(restoreStopped(userId), "raised again").toBe(true);
    // The copy turned off for this account here: a stopped copy that exists is read all the same (it opens for its person).
    localStorage.removeItem(`andvari.cacheOptIn.${userId}`);
    expect(await copyRestoreStopped(userId)).toBe(true);
    expect(server.traffic).toEqual([]);
  }, 120_000);
});

describe("the unlock card of a stopped copy, after a reload", () => {
  it("shows the stopped card, opens the copy read-only with the master password, and the server counts no request from the first paint to the open vault but its read of the reset requests", async () => {
    const reads = watchCardReads();
    const { ctx, session } = await heldCopy(server, { localMark: true, copyMark: true });
    const { card, opened } = await drawCard(ctx, session);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    await submitWith(card.page, PASSWORD, FORKED_COPY_OPEN);
    const o = await waitOpened(opened);
    expect(o.store.isReadOnlyCopy()).toBe(true);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(o.meta.openedFrom).toBe("restored_copy");
    const vault = await drawOpenVault(o);
    expect(stopBlock(vault.page)).toEqual(LINES);
    expect(statusOf(vault.page)).toBe(RESTORED_STATUS);
    // Nothing left but the read of the reset requests: no pin refresh, no policy probe, no key request, no sync, no
    // socket; so no `revoked` frame could end the session, and no answer of the vault's could be taken.
    expect(server.traffic).toEqual([CARD_READ, ALERT_READ]);
    cardReadsCarriedNothing(reads);
  }, 120_000);

  it("only the copy's mark (the localStorage mark lost): the card reads it, raises the localStorage mark again, and sends nothing more", async () => {
    const { ctx, userId, session } = await heldCopy(server, { localMark: false, copyMark: true });
    expect(restoreStopped(userId)).toBe(false);
    const { card, opened } = await drawCard(ctx, session);
    await vi.waitFor(() => expect(stopBlock(card.page)).toEqual(LINES), { timeout: 10_000, interval: 10 });
    expect(restoreStopped(userId)).toBe(true);
    // The card's pin refresh left before the card had read the copy (the localStorage mark was gone); nothing after it.
    expect(server.traffic.map((r) => r.replace(ORIGIN, ""))).toEqual(["GET /api/v1/instance"]);
    server.requests.length = 0;
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    await submitWith(card.page, PASSWORD, FORKED_COPY_OPEN);
    const o = await waitOpened(opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("a submit of the unlock form made before the copy's mark was read waits for it, then shows the stopped card and sends nothing", async () => {
    const real = (globalThis as { indexedDB: IDBFactory }).indexedDB;
    const { ctx, userId, session } = await heldCopy(server, { localMark: false, copyMark: true });
    const slow = heldIndexedDb(real);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = slow.factory;
    const { card, opened } = await drawCard(ctx, session);
    server.requests.length = 0; // the card's pin refresh (see the case above)
    // The copy cannot be read yet: the card is today's unlock form.
    expect(cardOf(card.page)).toMatchObject({ unlock: 1, lines: [] });
    await submitWith(card.page, PASSWORD, "Unlock");
    expect(server.traffic, "the submit waits for the copy's read").toEqual([]);
    slow.release();
    await vi.waitFor(() => expect(stopBlock(card.page)).toEqual(LINES), { timeout: 20_000, interval: 10 });
    await settle(10);
    expect(restoreStopped(userId)).toBe(true);
    expect(opened()).toBeNull();
    expect(server.traffic).toEqual([]);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
  }, 120_000);

  it("the same where this browser's storage refuses the stop's mark: the submit's wait finds the stop, which is then held for the tab, and nothing is sent", async () => {
    const real = (globalThis as { indexedDB: IDBFactory }).indexedDB;
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { ctx, userId, session } = await heldCopy(server, { localMark: false, copyMark: true });
    const slow = heldIndexedDb(real);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = slow.factory;
    const { card, opened } = await drawCard(ctx, session);
    server.requests.length = 0;
    expect(cardOf(card.page)).toMatchObject({ unlock: 1, lines: [] });
    await submitWith(card.page, PASSWORD, "Unlock");
    slow.release();
    await vi.waitFor(() => expect(stopBlock(card.page)).toEqual(LINES), { timeout: 20_000, interval: 10 });
    await settle(20);
    expect(restoreStopped(userId), "the mark could not be raised again: held for the tab").toBe(true);
    expect(opened()).toBeNull();
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("only the localStorage mark (the copy's own mark not there): the stopped card at the first paint, and nothing is sent", async () => {
    const { ctx, session } = await heldCopy(server, { localMark: true, copyMark: false });
    const { card, opened } = await drawCard(ctx, session);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    await submitWith(card.page, PASSWORD, FORKED_COPY_OPEN);
    const o = await waitOpened(opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("a wrong password says so and sends nothing", async () => {
    const { ctx, session } = await heldCopy(server, { localMark: true, copyMark: true });
    const { card, opened } = await drawCard(ctx, session);
    await submitWith(card.page, "not the password", FORKED_COPY_OPEN);
    await vi.waitFor(() => expect(card.page.textContent).toContain(WRONG_PASSWORD), { timeout: 60_000, interval: 20 });
    expect(opened()).toBeNull();
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("after the stop's own course (a server put back from a backup, then a sync), a reload: the stopped card, the copy opens with every item it held, nothing is sent but the vault's read of the reset requests", async () => {
    const reads = watchCardReads();
    const ctx = await pinnedContext(server);
    const { keys, userId, personalVaultId } = await registered(ctx);
    const session = keepSession(ctx, userId, personalVaultId);
    // The session before the reload: the same account and its copy, syncing with a server that is then put back.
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
    const backup = fake.snapshot();
    await before.store.save(null, login("three"));
    await before.store.sync();
    fake.restoreTo(backup, RESTORE_JUMP);
    expect(await before.store.sync().catch((e: unknown) => e)).toBeInstanceOf(ServerCounterJumpedError);
    expect(restoreStopped(userId)).toBe(true);
    server.requests.length = 0;

    const { card, opened } = await drawCard(ctx, session);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    // The copy has synced, so the card's line about it shows, with its last sync.
    await vi.waitFor(() => expect(card.page.textContent).toContain("Offline copy on this device — last synced"), { timeout: 10_000, interval: 10 });
    await submitWith(card.page, PASSWORD, FORKED_COPY_OPEN);
    const o = await waitOpened(opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(o.store.list().map((i) => i.doc.name).sort()).toEqual(["one", "three", "two"]);
    const vault = await drawOpenVault(o);
    expect(stopBlock(vault.page)).toEqual(LINES);
    expect(vault.page.textContent).toContain("three");
    expect(server.traffic, "nothing but the vault's read of the reset requests").toEqual([CARD_READ, ALERT_READ]);
    cardReadsCarriedNothing(reads);
  }, 180_000);

  it("a session the server ended whose copy is stopped: the stopped card, not the ended card with its line and its sign-in, which would send (the store's rank puts the stop above the end)", async () => {
    // The same end without a stop: the ended card, its line, and a sign-in whose submit would ask the server.
    const plain = await heldCopy(server, { localMark: false, copyMark: false });
    saveSession({ ...plain.session, tokens: null });
    plain.ctx.client.setTokens(null);
    expect(endedByServer(loadSession())).toBe(true);
    const control = await drawCard(plain.ctx, loadSession()!);
    expect(control.card.page.textContent).toContain(SESSION_ENDED_HELD);
    expect(cardOf(control.card.page)).toMatchObject({ signIn: 1, lines: [] });
    await control.card.unmount();
    drawn = drawn.filter((d) => d !== control.card);

    const { ctx, session } = await heldCopy(server, { localMark: true, copyMark: true });
    saveSession({ ...session, tokens: null });
    ctx.client.setTokens(null);
    const ended = loadSession()!;
    expect(endedByServer(ended)).toBe(true);
    const { card, opened } = await drawCard(ctx, ended);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    expect(card.page.textContent).not.toContain(SESSION_ENDED_HELD);
    await submitWith(card.page, PASSWORD, FORKED_COPY_OPEN);
    const o = await waitOpened(opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("the armed sign-out of the stopped card asks first with the backup file's line and no send-first line, hands the ask to the live region, and the second click signs out", async () => {
    const { ctx, userId, session } = await heldCopy(server, { localMark: true, copyMark: true });
    // A copy that synced before it stopped (the sign-out's ask reads a copy by its keys of the older form or its last sync).
    const cache = await openVaultCache(userId);
    await cache.applyPull((b) => b.setLastSyncAt(1_763_164_800_000));
    cache.close();
    const { card, forgot } = await drawCard(ctx, session);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    await click(buttonsNamed(card.page, SIGN_OUT_LABEL)[0]!);
    const ask = () => [...card.page.querySelectorAll(".msg")].find((e) => (e.textContent ?? "").includes(SIGN_OUT_QUESTION))?.textContent ?? "";
    await vi.waitFor(() => expect(ask()).not.toBe(""), { timeout: 10_000, interval: 10 });
    expect(ask().startsWith(RESTORED_KEEP_SAVES)).toBe(true);
    for (const l of [UNSENT_SEND_FIRST_SIGN_IN, UNSENT_SEND_FIRST_UNLOCK]) expect(card.page.textContent).not.toContain(l);
    const live = [...card.page.querySelectorAll("[aria-live]")].map((e) => e.textContent ?? "");
    expect(live.some((t) => t.startsWith(RESTORED_KEEP_SAVES) && t.includes(SIGN_OUT_QUESTION))).toBe(true);
    expect(forgot()).toBe(0);
    await click(buttonsNamed(card.page, SIGN_OUT_ARMED_LABEL)[0]!);
    // The sign-out is handed over once the click's read of the copy has answered, which may outlast the click's settle.
    await vi.waitFor(() => expect(forgot()).toBe(1), { timeout: 10_000, interval: 10 });
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("the stopped card's three lines stand in one block that is announced (role alert), as the vault's do", async () => {
    const { ctx, session } = await heldCopy(server, { localMark: true, copyMark: true });
    const { card } = await drawCard(ctx, session);
    const blocks = [...card.page.querySelectorAll("[role=alert]")].filter((e) => LINES.some((l) => (e.textContent ?? "").includes(l)));
    expect(blocks.length).toBe(1);
    expect([...blocks[0]!.querySelectorAll("p")].map((p) => p.textContent ?? "")).toEqual(LINES);
  }, 120_000);

  it("enterVault in the mode of a stopped copy, over a copy that carries no mark: read-only as restored, nothing recorded, written or sent", async () => {
    const ctx = await pinnedContext(server);
    const { keys, userId, personalVaultId } = await registered(ctx);
    localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
    ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
    const cache = await openVaultCache(userId);
    expect(await cache.setAccountKeysV2(keys)).toBe(true);
    await cache.setCursor(10);
    cache.close();
    void personalVaultId;
    const copy = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId, password: PASSWORD, knownIdentityPub: null });
    if (copy.kind !== "opened") throw new Error(copy.kind);
    server.requests.length = 0;
    const r = await enterVault(ctx, { opened: copy.opened, keys: copy.keys, wrap: copy.wrap, email: EMAIL, pin: copy.pin, cardNotice: null, mode: "restored_copy" });
    await settle(20);
    expect(r.store.isReadOnlyCopy()).toBe(true);
    expect(r.store.readOnlyCopyReason()).toBe("restored");
    expect(r.meta.openedFrom).toBe("restored_copy");
    expect(r.reKey).toBeUndefined();
    // No session record and no identity record written; no settings copy keeper; nothing sent (the gate is open here).
    expect(loadSession()).toBeNull();
    expect(loadSelfIdentityPub(userId, EMAIL)).toBeNull();
    expect(r.meta.settings.copy).toBeUndefined();
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("a forked pin with a stop mark still shows the fork's stop screen and its own read-only open", async () => {
    const { ctx, userId, session } = await heldCopy(server, { localMark: false, copyMark: true });
    server.served = OTHER;
    ctx.client.boundUserId = null; // the fork is found by a refresh the gate lets through
    expect((await ctx.pins.refresh(ORIGIN)).kind).toBe("fork");
    ctx.client.boundUserId = userId;
    markRestoreStop(userId, markAt(10));
    server.requests.length = 0;
    const { card } = await drawCard(ctx, session);
    expect(card.page.textContent).toContain(CARD_FORK);
    expect(buttonsNamed(card.page, FORKED_COPY_OPEN).length).toBe(1);
    expect(stopBlock(card.page)).toEqual([]);
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("an account whose copy is not stopped shows today's card, whose submit asks the server", async () => {
    const { ctx, session } = await heldCopy(server, { localMark: false, copyMark: false });
    const { card } = await drawCard(ctx, session);
    await settle(10);
    expect(cardOf(card.page)).toMatchObject({ welcomeBack: true, lines: [], unlock: 1, open: 0 });
    server.requests.length = 0;
    await submitWith(card.page, PASSWORD, "Unlock");
    await vi.waitFor(() => expect(server.requests.length).toBeGreaterThan(0), { timeout: 60_000, interval: 20 });
  }, 120_000);
});

/** What [userId]'s copy holds once the browser's opens work again: its keys and the stop's own mark. */
async function copyHolds(userId: string): Promise<{ keys: boolean; mark: boolean }> {
  const c = await openVaultCache(userId);
  try {
    return { keys: (await c.accountKeysV2()) !== null, mark: (await c.restoreStop()) !== null };
  } finally {
    c.close();
  }
}

/**
 * The store's open of [userId]'s copy made to delete it, over [factory], the localStorage mark taken away first (an
 * account not known here to be stopped): it deletes the copy on an open-time failure.
 */
async function storeOpenOver(factory: IDBFactory, userId: string): Promise<void> {
  localStorage.removeItem(RESTORE_STOP_PREFIX + userId);
  const real = (globalThis as { indexedDB: IDBFactory }).indexedDB;
  (globalThis as { indexedDB: IDBFactory }).indexedDB = factory;
  (await openVaultCache(userId, { forDeletion: true })).close();
  (globalThis as { indexedDB: IDBFactory }).indexedDB = real;
}

const saysInForm = (page: HTMLElement, line: string): boolean => [...page.querySelectorAll(".msg.err")].some((e) => (e.textContent ?? "").includes(line));

describe("the stopped card's reads open the copy without deleting it", () => {
  it("both marks, the browser's opens failing while the card is drawn: afterwards the copy still holds its keys and its mark (the store's open over the same failing opens deletes them)", async () => {
    const real = (globalThis as { indexedDB: IDBFactory }).indexedDB;
    const { ctx, userId, session } = await heldCopy(server, { localMark: true, copyMark: true });
    const failing = failingOpens(real);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = failing.factory;
    const { card } = await drawCard(ctx, session);
    await settle(50);
    expect(failing.opens()).toBeGreaterThan(0);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = real;
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    expect(await copyHolds(userId)).toEqual({ keys: true, mark: true });
    // Control: the same failing opens through the store's open delete the copy.
    await storeOpenOver(failing.factory, userId);
    expect(await copyHolds(userId)).toEqual({ keys: false, mark: false });
  }, 120_000);

  it("where the browser refuses the localStorage mark and the opens fail: the card's draw deletes nothing, and its submit is sent (only the browser's own mark makes a copy that cannot be read a stopped one)", async () => {
    const real = (globalThis as { indexedDB: IDBFactory }).indexedDB;
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { ctx, userId, session } = await heldCopy(server, { localMark: false, copyMark: true });
    const failing = failingOpens(real);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = failing.factory;
    const { card } = await drawCard(ctx, session);
    await settle(50);
    server.requests.length = 0; // the card's pin refresh (the localStorage mark is not there to refuse it)
    // The card cannot tell: today's unlock form.
    expect(cardOf(card.page)).toMatchObject({ unlock: 1, lines: [] });
    (globalThis as { indexedDB: IDBFactory }).indexedDB = real;
    expect(await copyHolds(userId)).toEqual({ keys: true, mark: true });
    // Control: the same failing opens through the store's open delete the copy.
    await storeOpenOver(failing.factory, userId);
    expect(await copyHolds(userId)).toEqual({ keys: false, mark: false });
    (globalThis as { indexedDB: IDBFactory }).indexedDB = failing.factory;
    await submitWith(card.page, PASSWORD, "Unlock");
    await vi.waitFor(() => expect(server.requests.map((r) => r.replace(ORIGIN, ""))).toContain("GET /api/v1/account/keys"), { timeout: 20_000, interval: 10 });
    (globalThis as { indexedDB: IDBFactory }).indexedDB = real;
    expect(saysInForm(card.page, OFFLINE_COPY_UNREADABLE)).toBe(false);
  }, 120_000);

  it("the stopped card's open form submitted while the opens fail: nothing deleted, it says it cannot read the copy, and no vault opens", async () => {
    const real = (globalThis as { indexedDB: IDBFactory }).indexedDB;
    const { ctx, userId, session } = await heldCopy(server, { localMark: true, copyMark: true });
    const { card, opened } = await drawCard(ctx, session);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    const failing = failingOpens(real);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = failing.factory;
    await submitWith(card.page, PASSWORD, FORKED_COPY_OPEN);
    await vi.waitFor(() => expect(saysInForm(card.page, OFFLINE_COPY_UNREADABLE)).toBe(true), { timeout: 20_000, interval: 10 });
    expect(card.page.textContent).not.toContain(FORKED_NO_COPY);
    expect(opened()).toBeNull();
    (globalThis as { indexedDB: IDBFactory }).indexedDB = real;
    expect(await copyHolds(userId)).toEqual({ keys: true, mark: true });
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("the card's stamp over a copy whose non-creating open works and whose open with a version fails: nothing is deleted", async () => {
    const real = (globalThis as { indexedDB: IDBFactory }).indexedDB;
    const { ctx, userId, session } = await heldCopy(server, { localMark: true, copyMark: true });
    // A copy that synced, so the stamp finds it and reads it on.
    const cache = await openVaultCache(userId);
    await cache.applyPull((b) => b.setLastSyncAt(1_763_164_800_000));
    cache.close();
    const failing = failingOpens(real, (version) => version !== undefined);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = failing.factory;
    const { card } = await drawCard(ctx, session);
    await vi.waitFor(() => expect(card.page.textContent).toContain("Offline copy on this device — last synced"), { timeout: 10_000, interval: 10 });
    await settle(50);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = real;
    expect(await copyHolds(userId)).toEqual({ keys: true, mark: true });
    // Control: an open with a version over the same factory deletes the copy.
    await storeOpenOver(failing.factory, userId);
    expect(failing.opens()).toBeGreaterThan(0);
    expect(await copyHolds(userId)).toEqual({ keys: false, mark: false });
  }, 120_000);
});

/** The card App draws for a kept session, with every notice it hands App's onForget. */
async function drawCardNoting(ctx: WebContext, session: Session): Promise<{ card: Drawn; opened: () => Opened | null; notices: (string | undefined)[] }> {
  openPage();
  let opened: Opened | null = null;
  const notices: (string | undefined)[] = [];
  const card = await draw(
    createElement(Welcome, {
      ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { unlock: session },
      onReady: (account: Account, store: VaultStore, meta: LoginMeta) => {
        opened = { account, store, meta };
      },
      onForget: (notice?: string) => {
        notices.push(notice);
      },
    }),
  );
  drawn.push(card);
  await vi.waitFor(() => expect(card.page.querySelector("form, [role=alert]")).not.toBeNull(), { timeout: 10_000, interval: 10 });
  await settle();
  return { card, opened: () => opened, notices };
}

describe("a stopped account whose copy is off here", () => {
  it("the localStorage mark, no copy chosen, a record with no tokens: the stopped card, whose open says there is no copy and whose sign-out is there (the same record not stopped shows the sign-in)", async () => {
    const ctx = await pinnedContext(server);
    const { userId, personalVaultId } = await registered(ctx);
    saveSession({ baseUrl: ORIGIN, userId, personalVaultId, email: EMAIL, tokens: null });
    ctx.client.boundUserId = userId;
    // Control: the same record of an account that is not stopped: today's sign-in, the address fixed.
    const control = await drawCard(ctx, loadSession()!);
    expect(cardOf(control.card.page)).toMatchObject({ signIn: 1, lines: [], open: 0 });
    await control.card.unmount();
    drawn = drawn.filter((d) => d !== control.card);

    markRestoreStop(userId, markAt(10));
    server.requests.length = 0;
    const { card, opened } = await drawCard(ctx, loadSession()!);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    await submitWith(card.page, PASSWORD, FORKED_COPY_OPEN);
    await vi.waitFor(() => expect(saysInForm(card.page, FORKED_NO_COPY)).toBe(true), { timeout: 20_000, interval: 10 });
    expect(opened()).toBeNull();
    expect(cardOf(card.page)).toMatchObject({ signOut: 1 });
    expect(server.traffic).toEqual([]);
  }, 120_000);
});

describe("at the opening of a stopped copy, an operator's account is refused in the form's own error place", () => {
  it("the stopped card's open form over a card that names this account as the operator: App is handed nothing, the form says so, no vault opens, the copy and its marks stay, and the card's sign-out is there (the ended card of an account not stopped, over the same card, still hands App the notice)", async () => {
    onTestFinished(() => {
      operatorFor = null;
    });
    // Control: the ended card of an account that is not stopped hands App the operator's notice, as before.
    const plain = await heldCopy(server, { localMark: false, copyMark: false });
    saveSession({ ...plain.session, tokens: null });
    plain.ctx.client.setTokens(null);
    const control = await drawCardNoting(plain.ctx, loadSession()!);
    operatorFor = plain.userId;
    // The ended card holds two forms (its sign-in and the copy's open): the copy's own field.
    const openButton = buttonsNamed(control.card.page, ENDED_COPY_OPEN)[0]!;
    await type(openButton.closest("form")!.querySelector('input[type="password"]') as HTMLInputElement, PASSWORD);
    await click(openButton);
    await vi.waitFor(() => expect(control.notices).toEqual([OPERATOR_NOT_ON_WEB]), { timeout: 60_000, interval: 20 });
    await control.card.unmount();
    drawn = drawn.filter((d) => d !== control.card);
    operatorFor = null;

    const { ctx, userId, session } = await heldCopy(server, { localMark: true, copyMark: true });
    const { card, opened, notices } = await drawCardNoting(ctx, session);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    operatorFor = userId;
    await submitWith(card.page, PASSWORD, FORKED_COPY_OPEN);
    await vi.waitFor(() => expect(saysInForm(card.page, OPERATOR_NOT_ON_WEB) || notices.length > 0).toBe(true), { timeout: 60_000, interval: 20 });
    await settle(20);
    expect(notices).toEqual([]);
    expect(saysInForm(card.page, OPERATOR_NOT_ON_WEB)).toBe(true);
    expect(opened()).toBeNull();
    // The card is then that account's: the stop's block in its words (no backup file is made from a copy nothing opens).
    expect(cardOf(card.page)).toMatchObject({ lines: OPERATOR_LINES, signOut: 1 });
    expect(await copyHolds(userId)).toEqual({ keys: true, mark: true });
    expect(restoreStopped(userId)).toBe(true);
    expect(server.traffic.filter((r) => !r.endsWith("/instance"))).toEqual([]);
  }, 180_000);
});

const setIndexedDb = (f: IDBFactory): void => {
  (globalThis as { indexedDB: IDBFactory }).indexedDB = f;
};
const indexedDbNow = (): IDBFactory => (globalThis as { indexedDB: IDBFactory }).indexedDB;

/** The browser's localStorage, whose refusal of the stop's key starts when [refuse] is called (a browser that stops keeping it). */
function storageThatComesToRefuse(): { refuse: () => void } {
  let refusing = false;
  vi.stubGlobal("localStorage", webStorage((k) => refusing && k.startsWith(RESTORE_STOP_PREFIX)));
  return {
    refuse: () => {
      refusing = true;
    },
  };
}

/** Takes [d] off the page and out of the list the end of each case clears. */
async function takeDown(d: Drawn): Promise<void> {
  await d.unmount();
  drawn = drawn.filter((x) => x !== d);
}

const KEYS_REQUEST = "GET /api/v1/account/keys";
const sentNow = (): string[] => server.requests.map((r) => r.replace(ORIGIN, ""));

describe("only the browser's own mark makes a copy that cannot be read a stopped one", () => {
  it("the unlock card where the browser refuses the localStorage mark, the copy carries its own mark and the opens fail: today's unlock form, nothing deleted while it is drawn, and its submit is sent (with the localStorage mark, the same card over the same opens is the stopped card)", async () => {
    const real = indexedDbNow();
    const storage = storageThatComesToRefuse();
    const { ctx, userId, session } = await heldCopy(server, { localMark: true, copyMark: true });
    const failing = failingOpens(real);
    setIndexedDb(failing.factory);
    // Control: with the localStorage mark, the stopped card.
    const control = await drawCard(ctx, session);
    await settle(50);
    expect(cardOf(control.card.page)).toEqual(STOPPED_CARD);
    await takeDown(control.card);

    // The browser keeps the mark no more.
    localStorage.removeItem(RESTORE_STOP_PREFIX + userId);
    storage.refuse();
    expect(restoreStopped(userId)).toBe(false);
    const { card } = await drawCard(ctx, session);
    await settle(50);
    expect(failing.opens()).toBeGreaterThan(0);
    expect(cardOf(card.page)).toMatchObject({ welcomeBack: true, lines: [], unlock: 1, open: 0 });
    setIndexedDb(real);
    expect(await copyHolds(userId)).toEqual({ keys: true, mark: true });
    setIndexedDb(failing.factory);
    server.requests.length = 0;
    await submitWith(card.page, PASSWORD, "Unlock");
    await vi.waitFor(() => expect(sentNow()).toContain(KEYS_REQUEST), { timeout: 20_000, interval: 10 });
    expect(saysInForm(card.page, OFFLINE_COPY_UNREADABLE)).toBe(false);
    setIndexedDb(real);
  }, 120_000);

  it("the ended card's open form of an account that is not stopped (no marks), submitted while the opens fail: there is no copy to open, as before the stop's screens (with the localStorage mark the card is the stopped one, whose open says it cannot read the copy)", async () => {
    const real = indexedDbNow();
    const { ctx, userId, session } = await heldCopy(server, { localMark: true, copyMark: false });
    saveSession({ ...session, tokens: null });
    ctx.client.setTokens(null);
    const ended = loadSession()!;
    // Control: with the localStorage mark, the stopped card; its open over failing opens says the copy cannot be read.
    const control = await drawCard(ctx, ended);
    expect(cardOf(control.card.page)).toEqual(STOPPED_CARD);
    setIndexedDb(failingOpens(real).factory);
    await submitWith(control.card.page, PASSWORD, FORKED_COPY_OPEN);
    await vi.waitFor(() => expect(saysInForm(control.card.page, OFFLINE_COPY_UNREADABLE)).toBe(true), { timeout: 20_000, interval: 10 });
    setIndexedDb(real);
    await takeDown(control.card);

    localStorage.removeItem(RESTORE_STOP_PREFIX + userId);
    expect(restoreStopped(userId)).toBe(false);
    const { card, opened } = await drawCard(ctx, ended);
    expect(card.page.textContent).toContain(SESSION_ENDED_HELD);
    const failing = failingOpens(real);
    setIndexedDb(failing.factory);
    const openButton = buttonsNamed(card.page, ENDED_COPY_OPEN)[0]!;
    await type(openButton.closest("form")!.querySelector('input[type="password"]') as HTMLInputElement, PASSWORD);
    await click(openButton);
    await vi.waitFor(() => expect(saysInForm(card.page, FORKED_NO_COPY) || saysInForm(card.page, OFFLINE_COPY_UNREADABLE)).toBe(true), { timeout: 20_000, interval: 10 });
    setIndexedDb(real);
    expect(saysInForm(card.page, OFFLINE_COPY_UNREADABLE)).toBe(false);
    expect(saysInForm(card.page, FORKED_NO_COPY)).toBe(true);
    expect(failing.opens()).toBeGreaterThan(0);
    expect(opened()).toBeNull();
  }, 120_000);

  it("the stopped card's open form where the browser refused the localStorage mark, the card having read the copy's own mark at its draw, the opens failing at the submit: it says it cannot read the copy, no vault opens, nothing is deleted and nothing sent (the store's open over the same failing opens deletes the copy) (so already)", async () => {
    const real = indexedDbNow();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { ctx, userId, session } = await heldCopy(server, { localMark: false, copyMark: true });
    const { card, opened } = await drawCard(ctx, session);
    await vi.waitFor(() => expect(stopBlock(card.page)).toEqual(LINES), { timeout: 10_000, interval: 10 });
    expect(restoreStopped(userId), "the browser refuses the mark: held for the tab").toBe(true);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    server.requests.length = 0; // the card's pin refresh, which left before the card had read the copy
    const failing = failingOpens(real);
    setIndexedDb(failing.factory);
    await submitWith(card.page, PASSWORD, FORKED_COPY_OPEN);
    await vi.waitFor(() => expect(saysInForm(card.page, OFFLINE_COPY_UNREADABLE)).toBe(true), { timeout: 20_000, interval: 10 });
    expect(card.page.textContent).not.toContain(FORKED_NO_COPY);
    expect(opened()).toBeNull();
    setIndexedDb(real);
    expect(failing.opens()).toBeGreaterThan(0);
    expect(await copyHolds(userId)).toEqual({ keys: true, mark: true });
    expect(server.traffic).toEqual([]);
    // Control: the store's open over the same failing opens deletes the copy, in a tab that never read its stop (this
    // tab holds the stop its card read).
    resetRestoreStopHoldsForTest();
    await storeOpenOver(failing.factory, userId);
    expect(await copyHolds(userId)).toEqual({ keys: false, mark: false });
  }, 120_000);
});

/** The armed sign-out's ask on [page] ("" while there is none). */
const askOn = (page: HTMLElement): string => [...page.querySelectorAll(".msg")].find((e) => (e.textContent ?? "").includes(SIGN_OUT_QUESTION))?.textContent ?? "";

describe("a reload between two steps of a stopped copy", () => {
  it("the stopped card's sign-out clicked once, then the card drawn afresh: nothing deleted, the stop stands, and the next click asks again with the backup file's line first; only its second click signs out (so already)", async () => {
    const { ctx, userId, session } = await heldCopy(server, { localMark: true, copyMark: true });
    const cache = await openVaultCache(userId);
    await cache.applyPull((b) => b.setLastSyncAt(1_763_164_800_000));
    cache.close();
    const first = await drawCard(ctx, session);
    await click(buttonsNamed(first.card.page, SIGN_OUT_LABEL)[0]!);
    await vi.waitFor(() => expect(askOn(first.card.page)).not.toBe(""), { timeout: 10_000, interval: 10 });
    expect(first.forgot()).toBe(0);
    await takeDown(first.card);

    expect(await copyHolds(userId)).toEqual({ keys: true, mark: true });
    expect(restoreStopped(userId)).toBe(true);
    const { card, forgot } = await drawCard(ctx, session);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    expect(askOn(card.page)).toBe("");
    await click(buttonsNamed(card.page, SIGN_OUT_LABEL)[0]!);
    await vi.waitFor(() => expect(askOn(card.page)).not.toBe(""), { timeout: 10_000, interval: 10 });
    expect(askOn(card.page).startsWith(RESTORED_KEEP_SAVES)).toBe(true);
    expect(forgot()).toBe(0);
    // The second click is the one that hands App the sign-out (which deletes the copy and ends the stop). It is handed
    // over once the click's read of the copy has answered, which may outlast the click's settle.
    await click(buttonsNamed(card.page, SIGN_OUT_ARMED_LABEL)[0]!);
    await vi.waitFor(() => expect(forgot()).toBe(1), { timeout: 10_000, interval: 10 });
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("a wipe owed while the localStorage mark still stands (the state another road's sign-out leaves when its tab closes between the two): the next card makes the owed wipe and is the stopped card over no copy, its open says there is no copy, and its sign-out is there (with no wipe owed, the same card opens the copy) (so already; a mark with no copy)", async () => {
    const { ctx, userId, session } = await heldCopy(server, { localMark: true, copyMark: true });
    // Control: no wipe owed: the card's open opens the copy.
    const control = await drawCard(ctx, session);
    await submitWith(control.card.page, PASSWORD, FORKED_COPY_OPEN);
    const o = await waitOpened(control.opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    o.store.close();
    await takeDown(control.card);

    localStorage.setItem(WIPE_OWED_PREFIX + userId, "1");
    const { card, opened } = await drawCard(ctx, session);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    await submitWith(card.page, PASSWORD, FORKED_COPY_OPEN);
    await vi.waitFor(() => expect(saysInForm(card.page, FORKED_NO_COPY)).toBe(true), { timeout: 20_000, interval: 10 });
    expect(opened()).toBeNull();
    expect(wipeIsOwed(userId)).toBe(false);
    expect(await copyHolds(userId)).toEqual({ keys: false, mark: false });
    expect(restoreStopped(userId)).toBe(true);
    expect(cardOf(card.page)).toMatchObject({ lines: LINES, open: 1, signOut: 1 });
    expect(server.traffic).toEqual([]);
  }, 120_000);
});

describe("the stopped card's sign-out over a copy holding an unsent change", () => {
  it("the armed ask begins with the backup file's line, holds the unsent line and no send-first line (the same copy not stopped asks with the unlock's send-first line) (so already)", async () => {
    const { ctx, userId, session } = await heldCopy(server, { localMark: false, copyMark: false });
    const cache = await openVaultCache(userId);
    expect(await cache.enqueue({ mutationId: "m-x", op: "put", itemId: "ix", vaultId: "vx", baseItemRev: 0 } as Mutation)).toBe(true);
    cache.close();
    // Control: not stopped: today's card, whose ask offers to send first by unlocking.
    const control = await drawCard(ctx, session);
    expect(cardOf(control.card.page)).toMatchObject({ unlock: 1, lines: [] });
    await click(buttonsNamed(control.card.page, SIGN_OUT_LABEL)[0]!);
    await vi.waitFor(() => expect(askOn(control.card.page)).not.toBe(""), { timeout: 10_000, interval: 10 });
    expect(askOn(control.card.page)).toContain(UNSENT_SEND_FIRST_UNLOCK);
    expect(askOn(control.card.page)).toContain(unsentLine(1));
    await takeDown(control.card);

    const marked = await openVaultCache(userId);
    expect(await marked.setRestoreStop(markAt(10))).toBe(true);
    marked.close();
    markRestoreStop(userId, markAt(10));
    server.requests.length = 0;
    const { card, forgot } = await drawCard(ctx, session);
    expect(cardOf(card.page)).toEqual(STOPPED_CARD);
    await click(buttonsNamed(card.page, SIGN_OUT_LABEL)[0]!);
    await vi.waitFor(() => expect(askOn(card.page)).not.toBe(""), { timeout: 10_000, interval: 10 });
    expect(askOn(card.page).startsWith(RESTORED_KEEP_SAVES)).toBe(true);
    expect(askOn(card.page)).toContain(unsentLine(1));
    for (const l of [UNSENT_SEND_FIRST_SIGN_IN, UNSENT_SEND_FIRST_UNLOCK, UNSENT_SEND_FIRST]) expect(card.page.textContent).not.toContain(l);
    expect(forgot()).toBe(0);
    expect(server.traffic).toEqual([]);
  }, 120_000);
});
