import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2 } from "../api/wire";
import { fromB64 } from "../crypto/bytes";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import type { Account } from "../vault/account";
import { EMPTY_DOCUMENT } from "../vault/accountdoc";
import { FakeLoginProofs } from "../api/fakeproofs.testkit";
import { browser, FakeSyncServer, seedOfKeys } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { openFromCopy, signIn } from "../vault/onboardflow";
import { buildRegistration } from "../vault/registration";
import { markRestoreStop, RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { recordSelfIdentityPub } from "../vault/selfidentity";
import type { VaultStore } from "../vault/store";
import { FORKED_COPY_OPEN, RESTORED_ASK_OPERATOR, RESTORED_KEEP_SAVES, RESTORED_STOPPED, SIGN_IN, UNSENT_SEND_FIRST_SIGN_IN, UNSENT_SEND_FIRST_UNLOCK } from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext, endRestoreStopAtSignOut, type LoginMeta, type WebContext } from "./opensession";
import { cardReadsCarriedNothing, failingOpens, login, markAt, RESTORE_JUMP, watchCardReads, webStorage } from "./restorestop.testkit";
import { OFFLINE_COPY_UNREADABLE, OPERATOR_NOT_ON_WEB } from "./copy";

// The verified card's operator, as a server could serve it: true for the account named here (null: the card's own answer).
let operatorFor: string | null = null;
vi.mock("../vault/pinstore", async (real) => {
  const r = await real<typeof import("../vault/pinstore")>();
  return { ...r, cardNamesOperator: (pin: unknown, userId: string) => (operatorFor !== null && userId === operatorFor) || r.cardNamesOperator(pin as never, userId) };
});
import { loadSession, saveSession, type Session, wipeVaultCache } from "./session";
import { CARD_WITHHELD, CREATE_ACCOUNT_HERE, FORGET_THIS_SERVER, IDENTITY_FAULT, KDF_NOT_USABLE, SIGN_IN_FORGOT } from "./copy";
import { kitDisplayForm } from "../crypto/trust/recoverykit";
import { vaultDbName } from "../vault/idbcache";
import { toB64 } from "../crypto/bytes";
import { adUvk } from "../crypto/ad";
import { seal } from "../crypto/envelope";
import { masterKey, wrapKey as deriveWrapKey } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { ContactCurrency } from "../vault/contactbook";
import type { CardStatus } from "../vault/pinstore";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL, SIGN_OUT_QUESTION } from "./SignOutLink";
import { Vault } from "./Vault";
import { FreshStart, Welcome, WRONG_PASSWORD } from "./Welcome";

// The sign-in flow itself, as it is; the cases see whether the form called it (only the one case of an address no record
// here binds answers for the server, which this file's server double cannot).
vi.mock("../vault/onboardflow", async (real) => {
  const r = await real<typeof import("../vault/onboardflow")>();
  return { ...r, signIn: vi.fn(r.signIn) };
});

/**
 * A sign-in from the first screen of an account whose copy here stopped after a jump of the server's counter
 * (vault/restorestop.ts): where this browser's own record binds the typed address to that
 * account and its copy holds the account's keys, the typed password opens the copy, read-only, and the server is asked
 * nothing; the session record then names the account, so that its person's sign-out ends the stop. Over the real form,
 * the real IndexedDB copy, the real transport and its gate, with a server double that counts every request and socket.
 * These cases are about the honest app with a server's data: a server that serves another page is out of reach of
 * every one of them.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const PASSWORD = "correct horse battery";
const EMAIL = "alice@example.org";
const LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES, RESTORED_ASK_OPERATOR];
const PRELOGIN = "POST /api/v1/auth/prelogin";
const LOGIN = "POST /api/v1/auth/login";

/** The server double: every request and socket the web client makes; a prelogin is answered with [kdf] when set. */
class CountingServer {
  readonly requests: string[] = [];
  readonly sockets: string[] = [];
  kdf: { kdfSalt: string; kdfParams: AccountKeysV2["kdfParams"] } | null = null;
  /** The login's answer when set (a session of the account); otherwise every login is refused. */
  loginAnswer: unknown = null;
  /** The public sign-in key of the account the prelogin serves; a login is answered only when its proof verifies for it. */
  authPub: Uint8Array | null = null;
  readonly proofs = new FakeLoginProofs(ORIGIN);
  install(): void {
    const self = this;
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      self.requests.push(`${init?.method ?? "GET"} ${url}`);
      const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
      if (url.endsWith("/instance")) return json({ cards: BASE.slice(0, 2), rotations: [] });
      if (url.endsWith("/auth/prelogin") && self.kdf !== null) return json(self.proofs.prelogin(self.kdf));
      if (url.endsWith("/auth/login") && self.loginAnswer !== null) {
        const v = self.proofs.checkLogin(init, self.authPub);
        return v.ok ? json(self.loginAnswer) : json({ error: v.error }, v.status);
      }
      if (url.endsWith("/auth/login")) return json({ error: "invalid_credentials" }, 401);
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
    return [...this.requests.map((r) => r.replace(ORIGIN, "")), ...this.sockets];
  }
}

/** A context as App builds it for the first screen: the origin's pin settled, no session, the transport bound to none. */
async function firstScreenContext(): Promise<WebContext> {
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, memoryStorage(), null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  return ctx;
}

async function registered(ctx: WebContext, email: string) {
  const reg = await buildRegistration({
    email, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  return { keys, userId: reg.userId, personalVaultId: reg.personalVaultId, authPub: fromB64(r.authPub) };
}

/**
 * This browser after a sign-out that left the account's copy (as a stop leaves it until its person's sign-out): no
 * session record; the copy on, holding the account's keys; the record that binds [email] to the account, written at
 * an earlier unlock; and the stop's marks as asked ([copyMark]: the copy's own, [localMark]: the localStorage mark).
 * [bound] false: no record binds the address. [copy] false: the copy holds no keys.
 */
async function keptCopy(opts: { localMark: boolean; copyMark: boolean; bound?: boolean; copy?: boolean; email?: string }) {
  const email = opts.email ?? EMAIL;
  const ctx = await firstScreenContext();
  const { keys, userId, personalVaultId, authPub } = await registered(ctx, email);
  localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
  if (opts.bound !== false) recordSelfIdentityPub(userId, { identityPub: fromB64(keys.identityPub) } as unknown as Account, email);
  const cache = await openVaultCache(userId);
  if (opts.copy !== false) expect(await cache.setAccountKeysV2(keys)).toBe(true);
  await cache.applyPull((b) => {
    b.setCursor(10);
    b.setLastSyncAt(1_763_164_800_000);
  });
  if (opts.copyMark) expect(await cache.setRestoreStop(markAt(10))).toBe(true);
  cache.close();
  if (opts.localMark) markRestoreStop(userId, markAt(10));
  server.kdf = { kdfSalt: keys.kdfSalt, kdfParams: keys.kdfParams };
  server.authPub = authPub;
  server.requests.length = 0;
  return { ctx, keys, userId, personalVaultId, email };
}

type Opened = { account: Account; store: VaultStore; meta: LoginMeta };

/** The first screen as App draws it with no session, its sign-in form open. */
async function drawFirstScreen(ctx: WebContext): Promise<{ screen: Drawn; opened: () => Opened | null }> {
  openPage().history.replaceState(null, "", "/");
  let opened: Opened | null = null;
  const screen = await draw(
    createElement(FreshStart, {
      ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, pin: ctx.pins.pinFor(ORIGIN)!, cardNotice: null,
      onReady: (account: Account, store: VaultStore, meta: LoginMeta) => {
        opened = { account, store, meta };
      },
      onForget: () => {},
    }),
  );
  drawn.push(screen);
  await click(buttonsNamed(screen.page, SIGN_IN)[0]!);
  return { screen, opened: () => opened };
}

/** Types the address and the password into the sign-in form and submits it. */
async function signInWith(page: HTMLElement, email: string, password: string): Promise<void> {
  await type(page.querySelector("input[type=email]") as HTMLInputElement, email);
  const pw = page.querySelector("input[type=password]") as HTMLInputElement;
  await type(pw, password);
  await pressEnter(pw);
}

async function waitOpened(opened: () => Opened | null): Promise<Opened> {
  await vi.waitFor(() => expect(opened()).not.toBeNull(), { timeout: 60_000, interval: 20 });
  return opened()!;
}

/** Waits until the sign-in has sent its prelogin and its login (the server double refuses the login). */
async function waitSent(): Promise<void> {
  await vi.waitFor(() => expect(server.traffic).toEqual(expect.arrayContaining([PRELOGIN, LOGIN])), { timeout: 60_000, interval: 20 });
  await settle(10);
}

/** The vault App draws over the opened session, at the vault's own address. */
async function drawOpenVault(o: Opened): Promise<Drawn> {
  openPage().history.replaceState(null, "", "/");
  const v = await draw(
    createElement(Vault, {
      account: o.account, store: o.store, client: o.meta.client, usageWire: o.meta.usageWire, email: EMAIL, policy: null, settings: o.meta.settings,
      readOnlyCopy: o.store.isReadOnlyCopy(), openedFromCopy: o.meta.openedFrom === "offline", isAdmin: false, mustChangePassword: false, offlineRecoveryReminder: false, onLock: () => {}, onRevoked: () => {},
    }),
  );
  drawn.push(v);
  await settle(10);
  return v;
}

function stopBlock(page: HTMLElement): string[] {
  const block = [...page.querySelectorAll(".msg.err[role=alert]")].find((e) => e.textContent?.includes(RESTORED_STOPPED));
  return block ? [...block.querySelectorAll("p")].map((p) => p.textContent ?? "") : [];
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
  vi.mocked(signIn).mockClear();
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

describe("a sign-in from the first screen of an account whose copy here is stopped", () => {
  it("an address bound to an account that is not stopped signs in as today: its prelogin and its login are sent", async () => {
    const { ctx } = await keptCopy({ localMark: false, copyMark: false });
    const { screen } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    await waitSent();
    expect(signIn).toHaveBeenCalledTimes(1);
    expect(server.traffic).toEqual(expect.arrayContaining([PRELOGIN, LOGIN]));
  }, 120_000);

  it("the address bound to the stopped account: no prelogin and no login are sent, and the copy opens read-only as the stopped copy, the server still asked nothing", async () => {
    const { ctx, userId } = await keptCopy({ localMark: true, copyMark: true });
    const { screen, opened } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(opened);
    expect(signIn).not.toHaveBeenCalled();
    expect(o.account.userId).toBe(userId);
    expect(o.store.isReadOnlyCopy()).toBe(true);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(o.meta.openedFrom).toBe("restored_copy");
    const vault = await drawOpenVault(o);
    expect(stopBlock(vault.page)).toEqual(LINES);
    await settle(20);
    // Nothing left, before the open or after it: no prelogin, no login, no key request, no sync, no socket; so no 401
    // and no `revoked` frame could end the session, and no answer could be taken.
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("only the copy's mark (the localStorage mark lost, the storage working): the form reads it, raises the localStorage mark again, and sends nothing", async () => {
    const { ctx, userId } = await keptCopy({ localMark: false, copyMark: true });
    expect(restoreStopped(userId)).toBe(false);
    const { screen, opened } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(opened);
    expect(restoreStopped(userId), "raised again").toBe(true);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(signIn).not.toHaveBeenCalled();
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("only the localStorage mark (the copy's own mark not there): nothing is sent, and the copy opens as the stopped copy", async () => {
    const { ctx } = await keptCopy({ localMark: true, copyMark: false });
    const { screen, opened } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(signIn).not.toHaveBeenCalled();
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("where this browser's storage refuses the stop's mark: the form's read of the copy finds the stop, holds it for the tab, and nothing is sent", async () => {
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { ctx, userId } = await keptCopy({ localMark: false, copyMark: true });
    const { screen, opened } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(opened);
    expect(restoreStopped(userId), "the mark could not be raised again: held for the tab").toBe(true);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(signIn).not.toHaveBeenCalled();
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("a wrong password says the copy's line for it and sends nothing", async () => {
    const { ctx } = await keptCopy({ localMark: true, copyMark: true });
    const { screen, opened } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, "not the password");
    await vi.waitFor(() => expect(screen.page.textContent).toContain(WRONG_PASSWORD), { timeout: 60_000, interval: 20 });
    expect(opened()).toBeNull();
    expect(signIn).not.toHaveBeenCalled();
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("after the road, the session record names this account, its personal vault and its address, and holds no tokens; from it, the unlock card is the stopped one, and its sign-out asks about the backup file first", async () => {
    const { ctx, userId, personalVaultId } = await keptCopy({ localMark: true, copyMark: true });
    expect(ctx.client.getTokens()).toBeNull();
    const { screen, opened } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    await waitOpened(opened);
    const record = loadSession();
    expect(record).toMatchObject({ userId, personalVaultId, email: EMAIL });
    expect(record?.tokens ?? null).toBeNull();
    for (const d of drawn) await d.unmount();
    drawn = [];

    // A lock: the unlock card over that record.
    openPage();
    let forgot = 0;
    const card = await draw(
      createElement(Welcome, {
        ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { unlock: record as Session },
        onReady: () => {},
        onForget: () => {
          forgot++;
        },
      }),
    );
    drawn.push(card);
    await vi.waitFor(() => expect(stopBlock(card.page)).toEqual(LINES), { timeout: 10_000, interval: 10 });
    expect(buttonsNamed(card.page, FORKED_COPY_OPEN).length).toBe(1);
    expect(buttonsNamed(card.page, "Unlock").length).toBe(0);
    expect(card.page.querySelectorAll('input[type="email"]').length).toBe(0);
    await click(buttonsNamed(card.page, SIGN_OUT_LABEL)[0]!);
    const ask = () => [...card.page.querySelectorAll(".msg")].find((e) => (e.textContent ?? "").includes(SIGN_OUT_QUESTION))?.textContent ?? "";
    await vi.waitFor(() => expect(ask()).not.toBe(""), { timeout: 10_000, interval: 10 });
    expect(ask().startsWith(RESTORED_KEEP_SAVES)).toBe(true);
    for (const l of [UNSENT_SEND_FIRST_SIGN_IN, UNSENT_SEND_FIRST_UNLOCK]) expect(card.page.textContent).not.toContain(l);
    expect(forgot).toBe(0);
    await click(buttonsNamed(card.page, SIGN_OUT_ARMED_LABEL)[0]!);
    // The second press runs the same probe before it signs out: wait for the sign-out itself, not for time.
    await vi.waitFor(() => expect(forgot).toBe(1), { timeout: 10_000, interval: 10 });
    // App.signOut's own steps for the stop take the account from this record.
    expect(endRestoreStopAtSignOut(loadSession()?.userId ?? null, "user")).toBe(true);
    expect(restoreStopped(userId)).toBe(false);
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("after the stop's own course (a server put back from a backup, then a sync), the first screen: the password of the sign-in that met the jump opens the copy with every item, and nothing is sent", async () => {
    const ctx = await firstScreenContext();
    const { keys, userId } = await registered(ctx, EMAIL);
    localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
    // The session that met the jump: this account and its copy, syncing with a server that is then put back.
    const unsealed = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId, password: PASSWORD, knownIdentityPub: null });
    if (unsealed.kind !== "opened") throw new Error(unsealed.kind);
    const a = unsealed.opened;
    recordSelfIdentityPub(userId, { identityPub: a.identity.publicKey } as unknown as Account, EMAIL);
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
    await before.store.sync().catch(() => {});
    expect(before.store.readOnlyCopyReason()).toBe("restored");
    expect(restoreStopped(userId)).toBe(true);
    before.store.close();
    server.requests.length = 0;

    const { screen, opened } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(o.store.list().map((i) => i.doc.name).sort()).toEqual(["one", "three", "two"]);
    expect(signIn).not.toHaveBeenCalled();
    expect(server.traffic).toEqual([]);
  }, 180_000);

  it("no record here binds the address (its local records lost while the copy stayed): the sign-in leaves as today, then opens as the stopped copy (so already)", async () => {
    const { ctx, keys, userId } = await keptCopy({ localMark: true, copyMark: true, bound: false });
    // The server's answer to that sign-in, which this double cannot make: the account the address names, its keys.
    vi.mocked(signIn).mockImplementationOnce(async () => {
      const copy = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId, password: PASSWORD, knownIdentityPub: null });
      if (copy.kind !== "opened") throw new Error(copy.kind);
      return { kind: "opened", opened: copy.opened, session: { accountKeys: keys }, wrap: copy.wrap, pin: copy.pin, notice: null } as unknown as Awaited<ReturnType<typeof signIn>>;
    });
    const { screen, opened } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(opened);
    expect(signIn).toHaveBeenCalledTimes(1);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(o.meta.openedFrom).toBe("restored_copy");
  }, 120_000);

  it("a mark with no copy behind it (the copy holds no keys): the form signs in as today (so already)", async () => {
    const { ctx } = await keptCopy({ localMark: false, copyMark: true, copy: false });
    const { screen } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    await waitSent();
    expect(signIn).toHaveBeenCalledTimes(1);
    expect(server.traffic).toEqual(expect.arrayContaining([PRELOGIN, LOGIN]));
  }, 120_000);

  it("two restores: a stop, the road, the person's sign-out, a sign-in again from the first screen (not short-cut, because the mark went with the sign-out), then a second stop: the road again", async () => {
    const { ctx, userId, keys } = await keptCopy({ localMark: true, copyMark: true });
    const first = await drawFirstScreen(ctx);
    await signInWith(first.screen.page, EMAIL, PASSWORD);
    await waitOpened(first.opened);
    expect(signIn).not.toHaveBeenCalled();
    for (const d of drawn) await d.unmount();
    drawn = [];
    // The person's sign-out, as App.signOut makes it for this record: the copy wiped, then the stop ended.
    await wipeVaultCache(userId);
    expect(endRestoreStopAtSignOut(loadSession()?.userId ?? null, "user")).toBe(true);
    expect(restoreStopped(userId)).toBe(false);
    server.requests.length = 0;
    const again = await drawFirstScreen(ctx);
    await signInWith(again.screen.page, EMAIL, PASSWORD);
    await waitSent();
    expect(signIn).toHaveBeenCalledTimes(1);
    expect(server.traffic).toEqual(expect.arrayContaining([PRELOGIN, LOGIN]));
    for (const d of drawn) await d.unmount();
    drawn = [];

    // The second stop, on the copy the sign-in after the first one kept again (its keys, then the stop's two marks).
    const cache = await openVaultCache(userId);
    expect(await cache.setAccountKeysV2(keys)).toBe(true);
    expect(await cache.setRestoreStop(markAt(10))).toBe(true);
    cache.close();
    markRestoreStop(userId, markAt(10));
    server.requests.length = 0;
    vi.mocked(signIn).mockClear();
    const third = await drawFirstScreen(ctx);
    await signInWith(third.screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(third.opened);
    expect(signIn).not.toHaveBeenCalled();
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(server.traffic).toEqual([]);
  }, 180_000);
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

const saysInForm = (page: HTMLElement, line: string): boolean => [...page.querySelectorAll(".msg.err")].some((e) => (e.textContent ?? "").includes(line));

describe("the first screen's road reads the copy without deleting it", () => {
  it("both marks, the browser's opens failing: nothing deleted, nothing sent, and the form says it cannot read the copy", async () => {
    const real = (globalThis as { indexedDB: IDBFactory }).indexedDB;
    const { ctx, userId } = await keptCopy({ localMark: true, copyMark: true });
    const { screen, opened } = await drawFirstScreen(ctx);
    const failing = failingOpens(real);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = failing.factory;
    await signInWith(screen.page, EMAIL, PASSWORD);
    await vi.waitFor(() => expect(saysInForm(screen.page, OFFLINE_COPY_UNREADABLE)).toBe(true), { timeout: 60_000, interval: 20 });
    await settle(20);
    expect(failing.opens()).toBeGreaterThan(0);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = real;
    expect(opened()).toBeNull();
    expect(signIn).not.toHaveBeenCalled();
    expect(server.traffic).toEqual([]);
    expect(await copyHolds(userId)).toEqual({ keys: true, mark: true });
  }, 120_000);

  it("the browser refusing the localStorage mark, only the copy's mark, the opens failing: the prelogin and the login are sent, as for a copy without a stop (with both marks nothing is sent: the case above)", async () => {
    const real = (globalThis as { indexedDB: IDBFactory }).indexedDB;
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { ctx } = await keptCopy({ localMark: false, copyMark: true });
    const { screen, opened } = await drawFirstScreen(ctx);
    const failing = failingOpens(real);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = failing.factory;
    await signInWith(screen.page, EMAIL, PASSWORD);
    await vi.waitFor(() => expect(saysInForm(screen.page, OFFLINE_COPY_UNREADABLE) || server.traffic.includes(LOGIN)).toBe(true), { timeout: 60_000, interval: 20 });
    await settle(20);
    (globalThis as { indexedDB: IDBFactory }).indexedDB = real;
    expect(server.traffic.filter((r) => r === PRELOGIN || r === LOGIN)).toEqual([PRELOGIN, LOGIN]);
    expect(saysInForm(screen.page, OFFLINE_COPY_UNREADABLE)).toBe(false);
    expect(opened()).toBeNull();
  }, 120_000);
});

/** The first screen as App draws it with no session, its sign-in form open, with every notice it hands App's onForget. */
async function drawFirstScreenNoting(ctx: WebContext): Promise<{ screen: Drawn; opened: () => Opened | null; notices: (string | undefined)[] }> {
  openPage().history.replaceState(null, "", "/");
  let opened: Opened | null = null;
  const notices: (string | undefined)[] = [];
  const screen = await draw(
    createElement(FreshStart, {
      ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, pin: ctx.pins.pinFor(ORIGIN)!, cardNotice: null,
      onReady: (account: Account, store: VaultStore, meta: LoginMeta) => {
        opened = { account, store, meta };
      },
      onForget: (notice?: string) => {
        notices.push(notice);
      },
    }),
  );
  drawn.push(screen);
  await click(buttonsNamed(screen.page, SIGN_IN)[0]!);
  return { screen, opened: () => opened, notices };
}

describe("the address of a stopped account typed in another form", () => {
  const FORMS = [["upper case", "ALICE@example.org"], ["spaces around", "  alice@example.org  "], ["mixed case", "Alice@Example.Org"]] as const;
  it.each(FORMS)("%s: nothing is sent and the copy opens as the stopped copy", async (_what, typed) => {
    const { ctx } = await keptCopy({ localMark: true, copyMark: true });
    const { screen, opened } = await drawFirstScreen(ctx);
    await signInWith(screen.page, typed, PASSWORD);
    const o = await waitOpened(opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(signIn).not.toHaveBeenCalled();
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it.each(FORMS)("%s, for an address bound to an account that is not stopped (the control): its prelogin is sent", async (_what, typed) => {
    const { ctx } = await keptCopy({ localMark: false, copyMark: false });
    const { screen } = await drawFirstScreen(ctx);
    await signInWith(screen.page, typed, PASSWORD);
    await waitSent();
    expect(server.traffic).toContain(PRELOGIN);
  }, 120_000);
});

describe("the first screen's road over a card that names this account as the operator", () => {
  it("the form says the operator's line, the screen hands App nothing, nothing is sent, and the copy stays", async () => {
    onTestFinished(() => {
      operatorFor = null;
    });
    const { ctx, userId } = await keptCopy({ localMark: true, copyMark: true });
    const { screen, opened, notices } = await drawFirstScreenNoting(ctx);
    operatorFor = userId;
    await signInWith(screen.page, EMAIL, PASSWORD);
    await vi.waitFor(() => expect(saysInForm(screen.page, OPERATOR_NOT_ON_WEB) || notices.length > 0).toBe(true), { timeout: 60_000, interval: 20 });
    await settle(20);
    expect(notices).toEqual([]);
    expect(saysInForm(screen.page, OPERATOR_NOT_ON_WEB)).toBe(true);
    expect(opened()).toBeNull();
    expect(signIn).not.toHaveBeenCalled();
    expect(server.traffic).toEqual([]);
    expect(await copyHolds(userId)).toEqual({ keys: true, mark: true });
    expect(restoreStopped(userId)).toBe(true);
  }, 120_000);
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

/** Waits until the sign-in has sent its prelogin and its login, for at most [ms]. */
async function waitSentWithin(ms: number): Promise<void> {
  await vi.waitFor(() => expect(server.traffic).toEqual(expect.arrayContaining([PRELOGIN, LOGIN])), { timeout: ms, interval: 20 });
  await settle(10);
}

/** Writes [row] into the `kv` store of [userId]'s copy, as a copy another hand changed would hold it. */
async function putIntoCopy(userId: string, row: { key: string; value: unknown }): Promise<void> {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const r = indexedDbNow().open(vaultDbName(userId));
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
  await new Promise<void>((resolve) => {
    const tx = db.transaction("kv", "readwrite");
    tx.objectStore("kv").put(row);
    tx.oncomplete = () => resolve();
  });
  db.close();
}

describe("only the browser's own mark makes a copy that cannot be read a stopped one", () => {
  it("the browser refusing the localStorage mark, the copy carrying its own mark, the opens failing: the prelogin and the login are sent (with the localStorage mark, the same submit sends nothing and says it cannot read the copy)", async () => {
    const real = indexedDbNow();
    const storage = storageThatComesToRefuse();
    const { ctx, userId } = await keptCopy({ localMark: true, copyMark: true });
    const { screen } = await drawFirstScreen(ctx);
    const failing = failingOpens(real);
    setIndexedDb(failing.factory);
    // Control: with the localStorage mark, nothing is sent and the form says it cannot read the copy.
    await signInWith(screen.page, EMAIL, PASSWORD);
    await vi.waitFor(() => expect(saysInForm(screen.page, OFFLINE_COPY_UNREADABLE)).toBe(true), { timeout: 60_000, interval: 20 });
    await settle(20);
    expect(server.traffic).toEqual([]);

    // The browser keeps the mark no more.
    localStorage.removeItem(RESTORE_STOP_PREFIX + userId);
    storage.refuse();
    expect(restoreStopped(userId)).toBe(false);
    await signInWith(screen.page, EMAIL, PASSWORD);
    await waitSentWithin(20_000);
    expect(signIn).toHaveBeenCalledTimes(1);
    expect(failing.opens()).toBeGreaterThan(0);
    setIndexedDb(real);
  }, 120_000);

  const SPOILED = [
    ["a keys row that is not a key set", false, async (userId: string, keys: AccountKeysV2) => {
      const c = await openVaultCache(userId);
      expect(await c.setAccountKeysV2({ ...keys, genesis: "" } as AccountKeysV2)).toBe(true);
      c.close();
    }],
    ["an owner row of another account", true, async (userId: string) => putIntoCopy(userId, { key: "userId", value: "someone-else" })],
  ] as const;
  it.each(SPOILED)("an address bound to an account that is not stopped, whose copy here stays unreadable (%s): the prelogin and the login are sent (with the localStorage mark, the same copy keeps the sign-in from sending)", async (_what, withKeys, spoil) => {
    const { ctx, userId, keys } = await keptCopy({ localMark: true, copyMark: false, copy: withKeys });
    await spoil(userId, keys);
    const { screen } = await drawFirstScreen(ctx);
    // Control: with the localStorage mark, nothing is sent and the form says it cannot read the copy.
    await signInWith(screen.page, EMAIL, PASSWORD);
    await vi.waitFor(() => expect(saysInForm(screen.page, OFFLINE_COPY_UNREADABLE)).toBe(true), { timeout: 60_000, interval: 20 });
    await settle(20);
    expect(server.traffic).toEqual([]);

    localStorage.removeItem(RESTORE_STOP_PREFIX + userId);
    expect(restoreStopped(userId)).toBe(false);
    await signInWith(screen.page, EMAIL, PASSWORD);
    await waitSentWithin(20_000);
    expect(signIn).toHaveBeenCalledTimes(1);
  }, 120_000);
});

describe("the first screen's road at this head, as it is", () => {
  it("a stopped copy holding the keys of another password than the one typed (changed elsewhere since the stop): three submits, each refused as a wrong password, no prelogin and no login, and the first screen offers neither a sign-out nor the forgetting of the server (so already; an account not stopped sends both: the first case of this file)", async () => {
    const { ctx } = await keptCopy({ localMark: true, copyMark: true });
    const { screen, opened } = await drawFirstScreen(ctx);
    const pw = () => screen.page.querySelector("input[type=password]") as HTMLInputElement;
    for (let i = 0; i < 3; i++) {
      await signInWith(screen.page, EMAIL, "the password set elsewhere since");
      await vi.waitFor(() => expect(pw().value === "" && saysInForm(screen.page, WRONG_PASSWORD)).toBe(true), { timeout: 60_000, interval: 20 });
      await settle(10);
    }
    expect(server.traffic.filter((r) => r === PRELOGIN || r === LOGIN)).toEqual([]);
    expect(signIn).not.toHaveBeenCalled();
    expect(opened()).toBeNull();
    expect(buttonsNamed(screen.page, SIGN_OUT_LABEL)).toHaveLength(0);
    expect(buttonsNamed(screen.page, FORGET_THIS_SERVER)).toHaveLength(0);
  }, 180_000);
});

const BOB_EMAIL = "bob@example.org";

describe("a stopped copy beside an account that is not stopped", () => {
  it("Bob's sign-in from the first screen while Alice is stopped (both marks): it sends its prelogin and its login, then, answered, opens his vault online and sends its first sync; Alice's copy keeps its keys and both marks (so already)", async () => {
    const alice = await keptCopy({ localMark: true, copyMark: true });
    const bob = await keptCopy({ localMark: false, copyMark: false, email: BOB_EMAIL });
    const { screen } = await drawFirstScreen(bob.ctx);
    await signInWith(screen.page, BOB_EMAIL, PASSWORD);
    await waitSent();
    expect(signIn).toHaveBeenCalledTimes(1);
    for (const d of drawn) await d.unmount();
    drawn = [];

    // The server's answer to that sign-in, which this double cannot make: Bob's account and its keys.
    vi.mocked(signIn).mockImplementationOnce(async () => {
      const copy = await openFromCopy({ keys: bob.keys, pins: bob.ctx.pins, origin: ORIGIN, userId: bob.userId, password: PASSWORD, knownIdentityPub: null });
      if (copy.kind !== "opened") throw new Error(copy.kind);
      return { kind: "opened", opened: copy.opened, session: { accountKeys: bob.keys }, wrap: copy.wrap, pin: copy.pin, notice: null } as unknown as Awaited<ReturnType<typeof signIn>>;
    });
    server.requests.length = 0;
    const again = await drawFirstScreen(bob.ctx);
    await signInWith(again.screen.page, BOB_EMAIL, PASSWORD);
    const o = await waitOpened(again.opened);
    expect(o.account.userId).toBe(bob.userId);
    expect(o.store.isReadOnlyCopy()).toBe(false);
    expect(o.meta.openedFrom).toBe("online");
    await vi.waitFor(() => expect(server.requests.some((q) => q.includes("/sync"))).toBe(true), { timeout: 20_000, interval: 10 });
    o.store.close();
    expect(await copyHolds(alice.userId)).toEqual({ keys: true, mark: true });
    expect(restoreStopped(alice.userId)).toBe(true);
  }, 180_000);

  it("the first screen while the shared session record is Bob's, with his tokens: Alice's address typed, the road opens Alice's copy read-only, and its records take the place of Bob's record (so already; the first screen holding another account's record)", async () => {
    const alice = await keptCopy({ localMark: true, copyMark: true });
    const bob = await keptCopy({ localMark: false, copyMark: false, email: BOB_EMAIL });
    saveSession({ baseUrl: ORIGIN, userId: bob.userId, personalVaultId: bob.personalVaultId, email: BOB_EMAIL, tokens: { accessToken: "a", refreshToken: "r" } });
    expect(loadSession()).toMatchObject({ userId: bob.userId, tokens: { accessToken: "a" } });
    server.requests.length = 0;
    const { screen, opened } = await drawFirstScreen(alice.ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(signIn).not.toHaveBeenCalled();
    const record = loadSession();
    expect(record).toMatchObject({ userId: alice.userId, email: EMAIL });
    expect(record?.tokens ?? null).toBeNull();
    expect(server.traffic).toEqual([]);
  }, 180_000);
});

/** The server's answer to a sign-in of [who], which this double cannot make: the account and its keys, opened. */
function answerSignInAs(who: { ctx: WebContext; keys: AccountKeysV2; userId: string }): void {
  vi.mocked(signIn).mockImplementationOnce(async () => {
    const copy = await openFromCopy({ keys: who.keys, pins: who.ctx.pins, origin: ORIGIN, userId: who.userId, password: PASSWORD, knownIdentityPub: null });
    if (copy.kind !== "opened") throw new Error(copy.kind);
    return { kind: "opened", opened: copy.opened, session: { accountKeys: who.keys }, wrap: copy.wrap, pin: copy.pin, notice: null } as unknown as Awaited<ReturnType<typeof signIn>>;
  });
}

/** Takes every drawn screen off the page. */
async function takeAllDown(): Promise<void> {
  for (const d of drawn) await d.unmount();
  drawn = [];
}

/** The stop's two marks written on [userId]'s copy and in localStorage, as a stop leaves them. */
async function markStopped(userId: string): Promise<void> {
  const cache = await openVaultCache(userId);
  expect(await cache.setRestoreStop(markAt(10))).toBe(true);
  cache.close();
  markRestoreStop(userId, markAt(10));
}

const codeField = (page: HTMLElement): HTMLInputElement | null => page.querySelector('input[autocomplete="one-time-code"]');

describe("a two-step sign-in with a stop between its two submits", () => {
  it("the first submit of an account that is not stopped is asked for the two-step code; the marks are then written; the second submit, with the code, sends nothing more and opens the copy read-only (without the marks the second submit sends its login) (so already)", async () => {
    const { ctx, userId } = await keptCopy({ localMark: false, copyMark: false });
    const askCode = () => vi.mocked(signIn).mockImplementationOnce(async () => ({ kind: "totp_required" }) as unknown as Awaited<ReturnType<typeof signIn>>);
    // Control: no marks: the second submit, with the code, sends its login.
    askCode();
    const control = await drawFirstScreen(ctx);
    await signInWith(control.screen.page, EMAIL, PASSWORD);
    await vi.waitFor(() => expect(codeField(control.screen.page)).not.toBeNull(), { timeout: 60_000, interval: 20 });
    await type(codeField(control.screen.page)!, "123456");
    await pressEnter(codeField(control.screen.page)!);
    await waitSent();
    expect(signIn).toHaveBeenCalledTimes(2);
    await takeAllDown();

    vi.mocked(signIn).mockClear();
    askCode();
    const { screen, opened } = await drawFirstScreen(ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    await vi.waitFor(() => expect(codeField(screen.page)).not.toBeNull(), { timeout: 60_000, interval: 20 });
    expect(signIn).toHaveBeenCalledTimes(1);
    await markStopped(userId);
    server.requests.length = 0;
    await type(codeField(screen.page)!, "123456");
    await pressEnter(codeField(screen.page)!);
    const o = await waitOpened(opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(signIn).toHaveBeenCalledTimes(1);
    expect(server.traffic).toEqual([]);
  }, 180_000);
});

describe("the road's other refusals, each beside the same copy opening with the right password", () => {
  /**
   * The road over Alice's stopped copy opens it (the control); then, after [spoil], the same address and password on a
   * first screen drawn afresh say [line], open nothing and send nothing.
   */
  async function opensThenRefuses(spoil: (s: Awaited<ReturnType<typeof keptCopy>>) => Promise<void>, line: string): Promise<void> {
    const s = await keptCopy({ localMark: true, copyMark: true });
    const control = await drawFirstScreen(s.ctx);
    await signInWith(control.screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(control.opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    o.store.close();
    await takeAllDown();

    await spoil(s);
    server.requests.length = 0;
    const { screen, opened } = await drawFirstScreen(s.ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    await vi.waitFor(() => expect(saysInForm(screen.page, line)).toBe(true), { timeout: 60_000, interval: 20 });
    await settle(20);
    expect(opened()).toBeNull();
    expect(signIn).not.toHaveBeenCalled();
    expect(server.traffic).toEqual([]);
  }

  it("the account's id-keyed record disagreeing with the address's record: the identity line (so already)", async () => {
    await opensThenRefuses(async (s) => localStorage.setItem(`andvari.selfIdentityPub.${s.userId}`, toB64(randomBytes(32))), IDENTITY_FAULT);
  }, 180_000);

  it("a copy whose identity differs from the one its keys open to: the identity line (so already)", async () => {
    await opensThenRefuses(async (s) => {
      const c = await openVaultCache(s.userId);
      expect(await c.setAccountKeysV2({ ...s.keys, identityPub: toB64(randomBytes(32)) })).toBe(true);
      c.close();
    }, IDENTITY_FAULT);
  }, 180_000);

  it("a copy whose master password settings this app refuses: the settings line (so already)", async () => {
    await opensThenRefuses(async (s) => {
      const c = await openVaultCache(s.userId);
      expect(await c.setAccountKeysV2({ ...s.keys, kdfParams: { ...s.keys.kdfParams, v: 2 } as AccountKeysV2["kdfParams"] })).toBe(true);
      c.close();
    }, KDF_NOT_USABLE);
  }, 180_000);
});

const NEW_PASSWORD = "a newer master password";

describe("the road over a stopped copy that holds a pending wrap", () => {
  it("an item of the copy opens with the password of a change sent with no answer, whose wrap waits beside the copy, and the session keeps that wrap pending (without the pending wrap, that password cannot read the copy) (so already)", async () => {
    const s = await keptCopy({ localMark: false, copyMark: false });
    // The copy holds an item, saved and synced before the stop.
    const unsealed = await openFromCopy({ keys: s.keys, pins: s.ctx.pins, origin: ORIGIN, userId: s.userId, password: PASSWORD, knownIdentityPub: null });
    if (unsealed.kind !== "opened") throw new Error(unsealed.kind);
    const a = unsealed.opened;
    const salt = randomBytes(16);
    const mk = masterKey(NEW_PASSWORD, salt, KDF);
    const wk = await deriveWrapKey(mk);
    mk.fill(0);
    const pending = { kdfSalt: toB64(salt), kdfParams: KDF, wrappedUvk: toB64(seal(wk, a.uvk, adUvk(s.userId))) };
    const fake = new FakeSyncServer();
    fake.seedState(s.userId, a.uvk, EMPTY_DOCUMENT);
    const cache = await openVaultCache(s.userId);
    await cache.setCursor(0); // this server double starts from nothing
    const before = await browser(fake, { userId: s.userId, uvk: a.uvk, identity: a.identity, signing: a.signing, seed: seedOfKeys(s.userId, a.uvk, s.keys) }, [], { cache, again: { storage: memoryStorage(), personalVaultId: a.personalVaultId!, personalVk: a.personalVk! } });
    await before.store.save(null, login("one"));
    await before.store.sync();
    before.store.close();
    await markStopped(s.userId);
    server.requests.length = 0;

    // Control: no pending wrap: the newer password does not open the copy.
    const control = await drawFirstScreen(s.ctx);
    await signInWith(control.screen.page, EMAIL, NEW_PASSWORD);
    await vi.waitFor(() => expect(saysInForm(control.screen.page, WRONG_PASSWORD)).toBe(true), { timeout: 60_000, interval: 20 });
    expect(control.opened()).toBeNull();
    await takeAllDown();

    const c = await openVaultCache(s.userId);
    expect(await c.setPendingWraps([pending])).toBe(true);
    c.close();
    const { screen, opened } = await drawFirstScreen(s.ctx);
    await signInWith(screen.page, EMAIL, NEW_PASSWORD);
    const o = await waitOpened(opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(o.store.list().map((i) => i.doc.name)).toEqual(["one"]);
    expect(o.account.sessionWrap.pendingAll.map((w) => w.wrappedUvk)).toEqual([pending.wrappedUvk]);
    expect(signIn).not.toHaveBeenCalled();
    expect(server.traffic).toEqual([]);
  }, 240_000);
});

describe("what the road leaves of the session", () => {
  it("the shared-log session's record of how it was made stays what it was (here a sign-up's), as an unlock of a held copy leaves it (a password sign-in from the first screen records a password sign-in) (so already)", async () => {
    const alice = await keptCopy({ localMark: true, copyMark: true });
    const bob = await keptCopy({ localMark: false, copyMark: false, email: BOB_EMAIL });
    // Control: Bob's password sign-in, answered, records it as one over a sign-up's record.
    new ContactCurrency(bob.ctx.storage, bob.userId).setSessionHow("registered");
    answerSignInAs(bob);
    const control = await drawFirstScreen(bob.ctx);
    await signInWith(control.screen.page, BOB_EMAIL, PASSWORD);
    const ob = await waitOpened(control.opened);
    expect(ob.meta.openedFrom).toBe("online");
    expect(new ContactCurrency(bob.ctx.storage, bob.userId).sessionHow()).toBe("password");
    ob.store.close();
    await takeAllDown();

    new ContactCurrency(alice.ctx.storage, alice.userId).setSessionHow("registered");
    const { screen, opened } = await drawFirstScreen(alice.ctx);
    await signInWith(screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(opened);
    expect(o.meta.openedFrom).toBe("restored_copy");
    expect(new ContactCurrency(alice.ctx.storage, alice.userId).sessionHow()).toBe("registered");
  }, 180_000);

  it("a first screen drawn with a card notice: the notice shows before the submit, and after the road the session holds none (so already)", async () => {
    const { ctx } = await keptCopy({ localMark: true, copyMark: true });
    const notice: CardStatus = { kind: "withheld", pinned: ctx.pins.pinFor(ORIGIN)! };
    openPage().history.replaceState(null, "", "/");
    let opened: Opened | null = null;
    const screen = await draw(
      createElement(FreshStart, {
        ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, pin: ctx.pins.pinFor(ORIGIN)!, cardNotice: notice,
        onReady: (account: Account, store: VaultStore, meta: LoginMeta) => {
          opened = { account, store, meta };
        },
        onForget: () => {},
      }),
    );
    drawn.push(screen);
    // Control: the notice shows on the first screen.
    expect(screen.page.textContent).toContain(CARD_WITHHELD);
    await click(buttonsNamed(screen.page, SIGN_IN)[0]!);
    await signInWith(screen.page, EMAIL, PASSWORD);
    const o = await waitOpened(() => opened);
    expect(o.store.readOnlyCopyReason()).toBe("restored");
    expect(o.meta.cardNotice).toBeNull();
  }, 120_000);

  it("the ended card's sign-in form, the copy's own mark written after the card was drawn: a wrong password on the road leaves the transport bound to the account (the same form's submit over a copy that is not stopped binds it to its sign-in) (so already)", async () => {
    const { ctx, userId, personalVaultId } = await keptCopy({ localMark: false, copyMark: false });
    saveSession({ baseUrl: ORIGIN, userId, personalVaultId, email: EMAIL, tokens: null });
    const drawEnded = async () => {
      ctx.client.boundUserId = userId;
      openPage();
      const card = await draw(createElement(Welcome, { ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { unlock: loadSession() as Session }, onReady: () => {}, onForget: () => {} }));
      drawn.push(card);
      await vi.waitFor(() => expect(card.page.querySelector('input[type="email"]')).not.toBeNull(), { timeout: 10_000, interval: 10 });
      await settle(30);
      return card;
    };
    const wrongInSignIn = async (page: HTMLElement) => {
      const pw = page.querySelector('input[type="email"]')!.closest("form")!.querySelector('input[type="password"]') as HTMLInputElement;
      await type(pw, "not the password");
      await pressEnter(pw);
    };
    // Control: not stopped: the submit binds the transport to its sign-in and sends.
    const control = await drawEnded();
    server.requests.length = 0;
    await wrongInSignIn(control.page);
    await vi.waitFor(() => expect(server.traffic).toContain(PRELOGIN), { timeout: 60_000, interval: 20 });
    expect(ctx.client.boundUserId).not.toBe(userId);
    await takeAllDown();

    const card = await drawEnded();
    const cache = await openVaultCache(userId);
    expect(await cache.setRestoreStop(markAt(10))).toBe(true);
    cache.close();
    server.requests.length = 0;
    await wrongInSignIn(card.page);
    await vi.waitFor(() => expect(saysInForm(card.page, WRONG_PASSWORD)).toBe(true), { timeout: 60_000, interval: 20 });
    await settle(20);
    expect(ctx.client.boundUserId).toBe(userId);
    expect(signIn).toHaveBeenCalledTimes(1);
    expect(server.traffic).toEqual([]);
  }, 180_000);
});

/** The client policy a server with open sign-up serves: the first screen then offers "Create an account" and the kit. */
const OPEN_POLICY = { kdfParams: KDF, offlineCacheAllowed: true, signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false } } as never;
const VERIFY = "POST /api/v1/recovery/self/verify";
const COMMIT = "POST /api/v1/recovery/self/commit";
const SIGNUP_START = "POST /api/v1/signup/start";

/** The first screen as App draws it with no session and the policy read, on its first view. */
async function drawHome(ctx: WebContext): Promise<Drawn> {
  openPage().history.replaceState(null, "", "/");
  const screen = await draw(
    createElement(FreshStart, {
      ctx, policy: OPEN_POLICY, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, pin: ctx.pins.pinFor(ORIGIN)!, cardNotice: null,
      onReady: () => {},
      onForget: () => {},
    }),
  );
  drawn.push(screen);
  return screen;
}

/** The kit recovery by the buttons a person taps: "Sign in", "Forgot…", the kit's text and the address, "Continue" twice. */
async function kitCourse(page: HTMLElement, email: string): Promise<void> {
  await click(buttonsNamed(page, SIGN_IN)[0]!);
  await click(buttonsNamed(page, SIGN_IN_FORGOT)[0]!);
  await type(page.querySelector("textarea") as unknown as HTMLInputElement, kitDisplayForm(randomBytes(32)));
  await type(page.querySelector("input[type=email]") as HTMLInputElement, email);
  await click(buttonsNamed(page, "Continue")[0]!);
  await click(buttonsNamed(page, "Continue")[0]!);
  await settle(40);
}

/** "Create an account here", the address, "Send me a code". */
async function signUpCourse(page: HTMLElement, email: string): Promise<void> {
  await click(buttonsNamed(page, CREATE_ACCOUNT_HERE)[0]!);
  await type(page.querySelector("input[type=email]") as HTMLInputElement, email);
  await click(buttonsNamed(page, "Send me a code")[0]!);
  await settle(40);
}

/** The login's answer for the account [keys] belong to, as a server makes it. */
const sessionOf = (userId: string, keys: AccountKeysV2) => ({ userId, deviceId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd", accessToken: "QUFBQQ", refreshToken: "UlJSUg", accountKeys: keys, role: "member", totpEnrolled: false, mustEnrollTotp: false });

describe("the first screen's other roads for the address of a stopped account", () => {
  it("the recovery by kit: for an address bound to a stopped account neither its verify nor its commit is sent (for an address not stopped, the same taps send the verify)", async () => {
    const control = await keptCopy({ localMark: false, copyMark: false });
    const first = await drawHome(control.ctx);
    await kitCourse(first.page, EMAIL);
    await vi.waitFor(() => expect(server.traffic).toContain(VERIFY), { timeout: 30_000, interval: 20 });
    await takeAllDown();

    vi.stubGlobal("localStorage", webStorage());
    server.requests.length = 0;
    const { ctx } = await keptCopy({ localMark: true, copyMark: true });
    const home = await drawHome(ctx);
    await kitCourse(home.page, EMAIL);
    await settle(40);
    expect(server.traffic.filter((r) => r === VERIFY || r === COMMIT)).toEqual([]);
  }, 120_000);

  it("\"Create an account\" for an address bound to a stopped account: nothing is sent (for an address not stopped, the same taps send the request for the code)", async () => {
    const control = await keptCopy({ localMark: false, copyMark: false });
    const first = await drawHome(control.ctx);
    await signUpCourse(first.page, EMAIL);
    await vi.waitFor(() => expect(server.traffic).toContain(SIGNUP_START), { timeout: 30_000, interval: 20 });
    await takeAllDown();

    vi.stubGlobal("localStorage", webStorage());
    server.requests.length = 0;
    const { ctx } = await keptCopy({ localMark: true, copyMark: true });
    const home = await drawHome(ctx);
    await signUpCourse(home.page, EMAIL);
    await settle(40);
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("the sign-in where the stopped copy holds no keys: the prelogin and the login leave, and nothing else, up to the vault's screen and over a sync after it (an account not stopped sends more on the same course)", async () => {
    const course = async (stopped: boolean): Promise<{ o: Opened; traffic: string[] }> => {
      const k = await keptCopy({ localMark: stopped, copyMark: stopped, copy: false });
      server.loginAnswer = sessionOf(k.userId, k.keys);
      const { screen, opened } = await drawFirstScreen(k.ctx);
      await signInWith(screen.page, EMAIL, PASSWORD);
      const o = await waitOpened(opened);
      const vault = await drawOpenVault(o);
      if (stopped) expect(stopBlock(vault.page)).toEqual(LINES);
      await o.store.sync().catch(() => {});
      await settle(40);
      return { o, traffic: [...server.traffic] };
    };
    const open = await course(false);
    expect(open.o.store.isReadOnlyCopy()).toBe(false);
    expect(open.traffic.filter((r) => r !== PRELOGIN && r !== LOGIN).length).toBeGreaterThan(0);
    await takeAllDown();

    vi.stubGlobal("localStorage", webStorage());
    server.requests.length = 0;
    server.sockets.length = 0;
    const reads = watchCardReads();
    const stopped = await course(true);
    expect(stopped.o.store.readOnlyCopyReason()).toBe("restored");
    // Beside the sign-in's two, the routes a stopped copy still sends: the keys' read and the read of the reset requests.
    expect(stopped.traffic.filter((r) => r !== PRELOGIN && r !== LOGIN && r !== "GET /api/v1/account/keys" && r !== "GET /api/v1/account/recovery-requests")).toEqual(["GET /api/v1/instance"]);
    cardReadsCarriedNothing(reads);
    expect(stopped.traffic).toEqual(expect.arrayContaining([PRELOGIN, LOGIN]));
  }, 180_000);
});

describe("what the first screen says on the refused roads of a stopped address, and the way to a kit recovery", () => {
  it("the kit's form and the sign-up's form each say the stop's own first line (an address not stopped reads no such line on the same taps)", async () => {
    const control = await keptCopy({ localMark: false, copyMark: false });
    const a = await drawHome(control.ctx);
    await kitCourse(a.page, EMAIL);
    expect(saysInForm(a.page, RESTORED_STOPPED)).toBe(false);
    await takeAllDown();

    vi.stubGlobal("localStorage", webStorage());
    const { ctx } = await keptCopy({ localMark: true, copyMark: true });
    const kit = await drawHome(ctx);
    await kitCourse(kit.page, EMAIL);
    expect(saysInForm(kit.page, RESTORED_STOPPED)).toBe(true);
    await takeAllDown();
    const signUp = await drawHome(ctx);
    await signUpCourse(signUp.page, EMAIL);
    expect(saysInForm(signUp.page, RESTORED_STOPPED)).toBe(true);
    expect(server.traffic).toEqual([]);
  }, 120_000);

  it("a person who forgot the password of a stopped copy: once its person's sign-out has taken the copy and the mark (the stopped card's \"Sign out\"), the first screen's kit recovery sends its verify (before it, nothing)", async () => {
    const { ctx, userId } = await keptCopy({ localMark: true, copyMark: true });
    const before = await drawHome(ctx);
    await kitCourse(before.page, EMAIL);
    expect(server.traffic).toEqual([]);
    await takeAllDown();
    // App.signOut's own steps for the person's sign-out: the copy wiped, then the stop ended.
    await wipeVaultCache(userId);
    expect(endRestoreStopAtSignOut(userId, "user")).toBe(true);
    const after = await drawHome(ctx);
    await kitCourse(after.page, EMAIL);
    await vi.waitFor(() => expect(server.traffic).toContain(VERIFY), { timeout: 30_000, interval: 20 });
  }, 120_000);
});
