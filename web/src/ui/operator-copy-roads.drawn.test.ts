import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import type { Json } from "../api/decode";
import { memoryStorage } from "../api/devicesecret";
import { type AccountKeysV2, decodeAccountKeys, type NewDevice, type RecoveryCommitRequestV2, type RecoveryVerifyResponseV2, type SessionResponseV2 } from "../api/wire";
import type { SessionInstalled, WireApi } from "../api/wireclient";
import { b64, f3Accounts, honestGenesisB64, OTHER_USER, PERSONAL_VAULT, type RigAccount, USER } from "../crypto/accountf3rig.testkit";
import { adIdkey, adVkPersonal } from "../crypto/ad";
import { toB64 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { DEFAULT_KDF_PARAMS } from "../crypto/keys";
import { generate as kitPiece } from "../crypto/member-recovery";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { kitDisplayForm } from "../crypto/trust/recoverykit";
import type { Account } from "../vault/account";
import { openVaultCache } from "../vault/idbcache";
import { FIRST_EMAIL, FIRST_ORIGIN, FIRST_PASSWORD, firstCard, firstWrapKey, v2KeysJson } from "../vault/operatorfirst.web.testkit";
import { clearRestoreStop, markRestoreStop, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { recordSelfIdentityPub } from "../vault/selfidentity";
import type { VaultStore } from "../vault/store";
import {
  CARD_FORK, CREATE_ACCOUNT_HERE, ENDED_COPY_OPEN, ENDED_COPY_READ, fill, FORGET_DELETES_COPY, FORGET_DELETES_COPY_OPERATOR, FORGET_FORK_EXPORT_FIRST, FORGET_STOPPED_NO_BACKUP,
  FORGET_THIS_SERVER, FORKED_COPY_OPEN, FORKED_COPY_READ, FORKED_COPY_READ_OPERATOR, OPERATOR_KIT_RESET_NOT_ON_WEB, OPERATOR_NOT_ON_WEB, OPERATOR_UNSENT_MANY, OPERATOR_UNSENT_ONE,
  OPERATOR_UNSENT_UNKNOWN, RESTORED_ASK_OPERATOR, RESTORED_KEEP_SAVES, RESTORED_KEEP_SAVES_OPERATOR, RESTORED_STOPPED, SESSION_ENDED_HELD, SIGN_IN, SIGN_IN_FORGOT, STOPPED_COPY_KEEP,
  STOPPED_COPY_REMOVE, STOPPED_COPY_REMOVE_ASK, STOPPED_COPY_REMOVE_ASK_HELD, STOPPED_COPY_REMOVE_ASK_OPERATOR, STOPPED_COPY_REMOVE_CONFIRM, STOPPED_COPY_REMOVE_KEEP_HINT,
  STOPPED_COPY_REMOVED, UNSENT_LOST_MANY, UNSENT_SEND_FIRST_SIGN_IN, UNSENT_SEND_FIRST_UNLOCK, withoutLastSentence,
} from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { createWebContext, type WebContext } from "./opensession";
import { markAt, webStorage } from "./restorestop.testkit";
import { loadSession, makeClient, offlineCopyStamp, saveSession, type Session } from "./session";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL, SIGN_OUT_QUESTION, SIGN_OUT_QUESTION_OPERATOR } from "./SignOutLink";
import { useTabLocks, webLockRegistry } from "./weblocks.testkit";
import { Welcome } from "./Welcome";

/*
 * The ways into a copy this browser holds, for the account this browser's own stored card names as the operator: the
 * copy cards a held session shows (its server forked, the server ended the session, the copy stopped after a jump of the
 * server's counter), the sign-in form's way into a stopped copy, and the unlock card when the server gives no answer
 * (there the unlock's own first check reads the stored card, so the refusal comes before the fallback to the copy).
 * Whatever the account's genesis, nothing of the account is derived from a typed password or opened. The copy cards
 * offer no open of that copy: the copy's form says its read line in that account's words, with the operator line in the
 * form's own ink where the master password field and the open press were; the stopped copy's block and its Sign out say
 * that account's words too, and no card says the copy's stamp; the ended session's card is that account's card. A
 * stopped copy drawn before this browser stored such a card refuses its open in the form's own error place, sends
 * nothing and keeps the pair until its own sign-out, and the card is then that account's, saying the line once. The
 * cards of an account no stored card names are as they were, also where the server's answer names it: only this
 * browser's own stored, verified card brings that account's forms.
 *
 * The cards, the account keys and the genesis frames are the operator refusal's own test material
 * (vault/operatorfirst.web.testkit.ts, crypto/accountf3rig.testkit.ts), drawn over the real card, the real IndexedDB copy
 * and a server double.
 *
 * The held session's own cards for that account offer neither an unlock nor a sign-in: the unlock card with its pair and
 * the card of a session held without one say the operator line once, in the card's own ink, with Sign out, which asks in
 * that account's words with its count. The unlock card's held session is ended once, by its own token, when the card is
 * first drawn so, and nothing else is sent but the card's own reads of the server's card chain, which carry no
 * credential; drawn again, it ends nothing more. With no answer from the server that end cannot leave (the chain read in
 * front of it gets none either), and the pair goes all the same. A card stored while an unlock or a kit
 * recovery is under way (by another tab here) is read again before anything is derived from a password, sent or opened.
 * The fork card says what Forget this server removes, and its question counts in that account's words with no backup file
 * offered. Each road that ends a held session for that account ends it once.
 *
 * The first screen's "Remove this browser's copy" of a stopped copy asks, for that account, without the sentence that the
 * copy opens with the master password, counts in that account's words and gives no hint to keep the copy; after the
 * removal on the kit's recovery its line does not go on with the kit. That road takes no password and sends nothing.
 */

/** What an act reached: each derivation from a password, each open of an account's keys, and, in order, each end of a flow's session and of the card. */
const seen = vi.hoisted(() => ({ derived: 0, opened: [] as string[], log: [] as string[] }));
vi.mock("../crypto/keys", async (real) => {
  const r = await real<typeof import("../crypto/keys")>();
  return {
    ...r,
    masterKey: (...a: Parameters<typeof r.masterKey>) => {
      seen.derived += 1;
      return r.masterKey(...a);
    },
  };
});
vi.mock("../vault/accountopen", async (real) => {
  const r = await real<typeof import("../vault/accountopen")>();
  return {
    ...r,
    openAccount: (...a: Parameters<typeof r.openAccount>) => {
      seen.opened.push(a[0]);
      return r.openAccount(...a);
    },
  };
});
vi.mock("./tabsession", async (real) => {
  const r = await real<typeof import("./tabsession")>();
  return {
    ...r,
    abandonSignIn: (...a: Parameters<typeof r.abandonSignIn>) => {
      seen.log.push(`end of the ${a[1]?.kind ?? "no"} flow's session`);
      return r.abandonSignIn(...a);
    },
  };
});
/** A step to run once while a kit recovery's commit makes the new kit, after the new password's derivation began. */
const during = vi.hoisted(() => ({ kitPiece: null as (() => Promise<void>) | null }));
vi.mock("../crypto/member-recovery", async (real) => {
  const r = await real<typeof import("../crypto/member-recovery")>();
  return {
    ...r,
    generate: async (...a: Parameters<typeof r.generate>) => {
      const step = during.kitPiece;
      during.kitPiece = null;
      if (step !== null) await step();
      return r.generate(...a);
    },
  };
});
/** The changes this browser's copy holds unsent, as Sign out counts them at its click (null: it cannot tell). */
const queue = vi.hoisted(() => ({ unsent: 0 as number | null }));
/** What the first screen's "Remove this browser's copy" counts when it asks (null: the count the copy itself gives). */
const remove = vi.hoisted(() => ({ counted: null as { unsent: number | null; held: boolean } | null }));
vi.mock("./session", async (real) => {
  const r = await real<typeof import("./session")>();
  return { ...r, unsentChangeCount: async () => queue.unsent, lostKeepingHeld: async (userId: string) => remove.counted ?? r.lostKeepingHeld(userId) };
});

/** A request that ends a session by its own refresh token. */
const END_SESSION = `POST ${FIRST_ORIGIN}/api/v1/auth/end-session`;
/** A read of the server's card chain (it carries no credential). */
const INSTANCE = `GET ${FIRST_ORIGIN}/api/v1/instance`;

/**
 * The server double: every request the web client makes, the refresh token each end of a session carries, the cards it
 * serves, the account keys it serves ([keys]; none: an empty answer), a step run once while those keys are on their way
 * ([duringKeys]), and no answer at all once [offline].
 */
class Server {
  readonly requests: string[] = [];
  readonly ended: string[] = [];
  served: Uint8Array[] = [];
  keys: { [k: string]: Json } | null = null;
  duringKeys: (() => Promise<void>) | null = null;
  offline = false;
  install(): void {
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      const request = `${init?.method ?? "GET"} ${url}`;
      this.requests.push(request);
      if (request === END_SESSION) this.ended.push(String((JSON.parse(String(init?.body ?? "{}")) as { refreshToken?: unknown }).refreshToken));
      const keys = request === `GET ${FIRST_ORIGIN}/api/v1/account/keys`;
      if (keys && this.duringKeys !== null) {
        const step = this.duringKeys;
        this.duringKeys = null;
        await step();
      }
      if (this.offline) throw new TypeError("Failed to fetch");
      const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
      if (url.endsWith("/instance")) return json({ cards: this.served.map(b64), rotations: [] });
      if (keys && this.keys !== null) return json(this.keys);
      return json({});
    });
    vi.stubGlobal(
      "WebSocket",
      class {
        send(): void {}
        close(): void {}
      },
    );
  }
}

let alice: RigAccount;
let bob: RigAccount;
let salt: Uint8Array;
let wk: Uint8Array;
let server: Server;
let drawn: Drawn[] = [];
let stores: VaultStore[] = [];
/** This browser's storage of the origin's pin, which the context of each of its tabs reads. */
let pinStorage = memoryStorage();
/** The server's first card, which names bob as the operator. */
let card0: Uint8Array;

beforeAll(async () => {
  await initSodium();
  [alice, bob] = f3Accounts() as [RigAccount, RigAccount];
  salt = randomBytes(16);
  wk = await firstWrapKey(salt);
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  server = new Server();
  server.install();
  seen.derived = 0;
  seen.opened.length = 0;
  seen.log.length = 0;
  queue.unsent = 0;
  remove.counted = null;
  during.kitPiece = null;
});
/** The ways back from the Web Locks a test put in place. */
let backs: (() => void)[] = [];
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  for (const s of stores) s.close();
  stores = [];
  for (const b of backs.reverse()) b();
  backs = [];
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

/** The server's card 1, signed by bob, which hands the server over to alice (account USER). */
const handoverCard = (): Uint8Array => firstCard(bob, 1, card0, alice, USER);

/**
 * The context App builds after a reload, with the origin's pin as this browser stored it: pinned through the Trust Gate
 * at the server's first card, which names bob as the operator. With [handover], a refresh then stored card 1, which
 * names alice: the stored card names her. [client]: the tab's client (App's own writes the session record's pair as it
 * changes).
 */
async function pinnedContext(handover: boolean, client: ApiClient = new ApiClient(FIRST_ORIGIN)): Promise<WebContext> {
  card0 = firstCard(bob, 0, null, bob, OTHER_USER);
  server.served = [card0];
  pinStorage = memoryStorage();
  const ctx = createWebContext(client, FIRST_ORIGIN, pinStorage, null);
  const g = await ctx.pins.begin(FIRST_ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
  ctx.pins.confirmTrustGate(g.ticket);
  if (handover) {
    server.served = [card0, handoverCard()];
    expect((await ctx.pins.refresh(FIRST_ORIGIN)).kind).toBe("ok");
  }
  expect(storedOperator(ctx), "the fixture: the operator the stored card names").toBe(handover ? USER : OTHER_USER);
  return ctx;
}

/** The operator the card this browser stored for the origin names, in force or kept under a fork. */
function storedOperator(ctx: WebContext): string | null {
  const st = ctx.pins.state(FIRST_ORIGIN);
  return st.kind === "pinned" || st.kind === "forked" ? st.pin.operator : null;
}

/** The context of another tab of this browser, with no account bound to its transport, over the same stored pin. */
const anotherTab = (): WebContext => createWebContext(new ApiClient(FIRST_ORIGIN), FIRST_ORIGIN, pinStorage, null);

/** Another tab of this browser stores card 1, which names alice: from then on the card this browser stored names her. */
async function anotherTabStoresTheHandover(ctx: WebContext): Promise<void> {
  server.served = [card0, handoverCard()];
  expect((await anotherTab().pins.refresh(FIRST_ORIGIN)).kind, "the fixture: the other tab's refresh").toBe("ok");
  expect(storedOperator(ctx), "the fixture: the stored card names alice now").toBe(USER);
}

/** A refresh that finds another chain at the origin (another card 0, which names alice as the operator): the stored pin is kept, forked. */
async function forked(ctx: WebContext): Promise<void> {
  server.served = [firstCard(alice, 0, null, alice, USER)];
  expect((await ctx.pins.refresh(FIRST_ORIGIN)).kind).toBe("fork");
  expect(ctx.pins.state(FIRST_ORIGIN).kind, "the fixture: the stored pin is forked").toBe("forked");
}

/** The pair a held session keeps. */
const HELD_PAIR = { accessToken: "a", refreshToken: "r" };

/** The session App keeps after a reload, with this browser's copy of the account on: its pair held, or none (the server ended it). */
function keptSession(ctx: WebContext, signedIn: boolean): Session {
  localStorage.setItem(`andvari.cacheOptIn.${USER}`, "1");
  const tokens = signedIn ? { ...HELD_PAIR } : null;
  saveSession({ baseUrl: FIRST_ORIGIN, userId: USER, personalVaultId: PERSONAL_VAULT, email: FIRST_EMAIL, tokens });
  if (tokens !== null) ctx.client.setTokens(tokens);
  ctx.client.boundUserId = USER; // as makeClient binds it to the session it was built for
  return loadSession()!;
}

/** The session App keeps after a reload in a browser without the copy of the account: no pair once locked. */
function heldWithoutPair(ctx: WebContext): Session {
  saveSession({ baseUrl: FIRST_ORIGIN, userId: USER, personalVaultId: PERSONAL_VAULT, email: FIRST_EMAIL, tokens: null });
  ctx.client.boundUserId = USER;
  return loadSession()!;
}

/** Alice's account keys, with her honest genesis of [version], as the server serves them. */
const aliceKeysJson = (version: 2 | 3): { [k: string]: Json } => ({ ...v2KeysJson(alice, salt, wk), genesis: honestGenesisB64(alice, version) });
/** The same, as this browser's copy holds them. */
const aliceKeys = (version: 2 | 3): AccountKeysV2 => decodeAccountKeys(aliceKeysJson(version));

/**
 * This browser's copy of alice's account (her keys and a cursor), and its stop after a jump of the server's counter: in
 * both its marks, in the localStorage mark only (a stop the test can lift), or none. The copy synced before (it holds
 * its last sync), so its stamp, which the cards of an account no stored card names say, is there from then on. [keys]:
 * the keys it holds, when they must be the ones the server serves.
 */
async function copyHere(version: 2 | 3, stop: "none" | "both marks" | "local mark", keys: AccountKeysV2 = aliceKeys(version)): Promise<void> {
  localStorage.setItem(`andvari.cacheOptIn.${USER}`, "1");
  const cache = await openVaultCache(USER);
  expect(await cache.setAccountKeysV2(keys), "the fixture: the copy holds the keys").toBe(true);
  await cache.setCursor(10);
  await cache.applyPull((b) => b.setLastSyncAt(1_763_164_800_000));
  if (stop === "both marks") expect(await cache.setRestoreStop(markAt(10))).toBe(true);
  cache.close();
  if (stop !== "none") markRestoreStop(USER, markAt(10));
  expect(await offlineCopyStamp(USER), "the fixture: the copy's stamp").not.toBeNull();
}

type Card = { readonly page: HTMLElement; readonly forgot: (string | undefined)[]; ready: () => number; unmount: () => Promise<void> };

/** The card App draws in [mode], and what it hands App: each vault it opens, and each end of the card with its notice. [policy]: the server's rules, as App read them. */
async function drawCard(ctx: WebContext, mode: { unlock: Session } | { fresh: true }, policy: Parameters<typeof Welcome>[0]["policy"] = null): Promise<Card> {
  openPage();
  const forgot: (string | undefined)[] = [];
  let ready = 0;
  const d = await draw(
    createElement(Welcome, {
      ctx, policy, policyError: false, onRetryPolicy: async () => {}, mode,
      onReady: (_account: Account, store: VaultStore) => {
        ready += 1;
        stores.push(store);
      },
      onForget: (notice?: string) => {
        seen.log.push(notice === OPERATOR_NOT_ON_WEB ? "the card's end with the operator line" : `the card's end with ${String(notice)}`);
        forgot.push(notice);
      },
    }),
  );
  drawn.push(d);
  // The card settles once its pin is (the first paint says the server is being checked).
  await vi.waitFor(() => expect(d.page.querySelector("form, [role=alert]") ?? buttonsNamed(d.page, SIGN_IN)[0] ?? buttonsNamed(d.page, SIGN_OUT_LABEL)[0] ?? null).not.toBeNull(), { timeout: 10_000, interval: 10 });
  await settle(10);
  const unmount = async () => {
    await d.unmount();
    drawn = drawn.filter((x) => x !== d);
  };
  return { page: d.page, forgot, ready: () => ready, unmount };
}

/**
 * Types the password into the form of the button named [button], runs [typed] when given (between the typing and the
 * press, with no drawing of the card between them), presses it, and waits for the act's end: the card left, a vault
 * opened, or a line in that form.
 */
async function pressWith(card: Card, button: string, typed?: () => Promise<void>): Promise<HTMLFormElement> {
  const [b] = buttonsNamed(card.page, button);
  expect(b, `the fixture: the card offers "${button}"`).toBeDefined();
  const form = b!.closest("form") as HTMLFormElement;
  await type(form.querySelector('input[type="password"]') as HTMLInputElement, FIRST_PASSWORD);
  if (typed !== undefined) await typed();
  await click(b!);
  await vi.waitFor(() => expect(card.forgot.length + card.ready() + form.querySelectorAll(".msg.err").length).toBeGreaterThan(0), { timeout: 60_000, interval: 20 });
  await settle(20);
  return form;
}

/** On the first screen: "Sign in", then the address and the password in its form, and the form's own "Sign in". */
async function signInWith(card: Card): Promise<HTMLFormElement> {
  await click(buttonsNamed(card.page, SIGN_IN)[0]!);
  const email = card.page.querySelector('input[type="email"]') as HTMLInputElement | null;
  expect(email, "the fixture: the sign-in form").not.toBeNull();
  await type(email!, FIRST_EMAIL);
  server.requests.length = 0;
  return pressWith(card, SIGN_IN);
}

/** Arms the card's Sign out with its first click, and gives the question it asks then: the notice box beside its armed press. */
async function armedQuestion(page: HTMLElement): Promise<string> {
  await click(buttonsNamed(page, SIGN_OUT_LABEL)[0]!);
  await vi.waitFor(() => expect(buttonsNamed(page, SIGN_OUT_ARMED_LABEL)).toHaveLength(1), { timeout: 10_000, interval: 10 });
  await settle();
  const boxes = [...(buttonsNamed(page, SIGN_OUT_ARMED_LABEL)[0]!.parentElement?.querySelectorAll(".msg.info") ?? [])];
  expect(boxes, "one question beside the armed press").toHaveLength(1);
  return boxes[0]!.textContent ?? "";
}

const saysInForm = (form: HTMLFormElement, line: string): boolean => [...form.querySelectorAll(".msg.err")].some((e) => (e.textContent ?? "").includes(line));
const textOf = (e: Element): string => (e.textContent ?? "").trim();
const has = (page: HTMLElement, text: string): boolean => (page.textContent ?? "").includes(text);

/** The copy's stamp beside an unlock: "Offline copy on this device", then when it last synced. */
const STAMP = "Offline copy on this device";
/** The stop's block of an account no stored card names, and of the operator account: its second line in that account's words. */
const STOP_LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES, RESTORED_ASK_OPERATOR];
const OPERATOR_STOP_LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES_OPERATOR, RESTORED_ASK_OPERATOR];
const READ_LINES = [FORKED_COPY_READ, FORKED_COPY_READ_OPERATOR, ENDED_COPY_READ];

/** The stop's block on [page]: its paragraphs' text in order ([] when none). */
function stopBlock(page: HTMLElement): string[] {
  const block = [...page.querySelectorAll(".msg.err[role=alert]")].find((e) => e.textContent?.includes(RESTORED_STOPPED));
  return block ? [...block.querySelectorAll("p")].map(textOf) : [];
}

/** What a copy card shows: its welcome, the stop's block, the copy's read line, the password fields, the open and sign-in presses, the copy's stamp, Sign out, Forget this server. */
const shows = (page: HTMLElement) => ({
  welcomeBack: [...page.querySelectorAll("p")].some((p) => textOf(p) === "Welcome back"),
  stopLines: stopBlock(page),
  read: [...page.querySelectorAll("p")].map(textOf).find((t) => READ_LINES.includes(t)) ?? "",
  fields: page.querySelectorAll('input[type="password"]').length,
  open: buttonsNamed(page, FORKED_COPY_OPEN).length + buttonsNamed(page, ENDED_COPY_OPEN).length,
  signIn: buttonsNamed(page, SIGN_IN).length,
  stamp: has(page, STAMP),
  signOut: buttonsNamed(page, SIGN_OUT_LABEL).length,
  forget: buttonsNamed(page, FORGET_THIS_SERVER).length,
});

/** Where [page] says the operator line: as plain ink outside every notice box, in an error place, as a notice. */
const operatorLineAt = (page: HTMLElement) => ({
  ink: [...page.querySelectorAll("p")].filter((p) => p.closest(".msg") === null && textOf(p) === OPERATOR_NOT_ON_WEB).length,
  errorPlace: [...page.querySelectorAll(".msg.err")].filter((m) => textOf(m) === OPERATOR_NOT_ON_WEB).length,
  notice: [...page.querySelectorAll(".msg.info")].filter((m) => textOf(m) === OPERATOR_NOT_ON_WEB).length,
});

/** The operator line said once on [page], in the copy's form, in the form's own ink: no class (not quiet), no style (start-aligned), never an error plate or a notice. */
function inkOperatorLine(page: HTMLElement): void {
  expect(operatorLineAt(page), "the operator line, once, in the form's own ink").toEqual({ ink: 1, errorPlace: 0, notice: 0 });
  const p = [...page.querySelectorAll("p")].find((e) => e.closest(".msg") === null && textOf(e) === OPERATOR_NOT_ON_WEB)!;
  expect(p.closest("form"), "in the copy's form").not.toBeNull();
  expect({ className: p.className, style: p.getAttribute("style") }, "the form's body style").toEqual({ className: "", style: null });
}

/** As the unlock card ends the operator refusal: the end of the unlock flow's own session, then App's end of the card with the operator line. */
function endedAsTheUnlockCardEnds(card: Card): void {
  expect(card.forgot, "the card's ends").toEqual([OPERATOR_NOT_ON_WEB]);
  expect(seen.log, "the ends, in order").toEqual(["end of the unlock flow's session", "the card's end with the operator line"]);
}

/** Nothing of the account was derived from the typed password or opened, and no vault was handed to App. */
function nothingOpened(card: Card): void {
  expect(seen.derived, "derivations from the typed password").toBe(0);
  expect(seen.opened, "opens of the account's keys").toEqual([]);
  expect(card.ready(), "vaults handed to App").toBe(0);
}

/** Nothing ended: no flow's session and not the card, so the held pair stays, in this tab and in the session record. */
function nothingEnded(card: Card, ctx: WebContext): void {
  expect(card.forgot, "the card's ends").toEqual([]);
  expect(seen.log, "ends").toEqual([]);
  expect(ctx.client.getTokens(), "the held pair, in this tab").toEqual(HELD_PAIR);
  expect(loadSession()?.tokens, "the held pair, in the session record").toEqual(HELD_PAIR);
}

/**
 * A stopped copy's card for the operator account before any press: no welcome, the stop's block with its second line
 * in that account's words, the copy's form with its read line in those words and the operator line in the form's own ink
 * where the field and the open press were, no stamp, and Sign out; nothing sent, derived or opened, and nothing ended, so
 * the held pair stays until that copy's own sign-out.
 */
function stoppedOperatorCard(card: Card, ctx: WebContext): void {
  expect(shows(card.page)).toEqual({ welcomeBack: false, stopLines: OPERATOR_STOP_LINES, read: FORKED_COPY_READ_OPERATOR, fields: 0, open: 0, signIn: 0, stamp: false, signOut: 1, forget: 0 });
  inkOperatorLine(card.page);
  expect(server.requests, "requests").toEqual([]);
  nothingOpened(card);
  nothingEnded(card, ctx);
}

/**
 * As a stopped copy refuses the operator account at its open: the line in the copy's own form; nothing sent, derived or
 * opened; the card not left and no flow's session ended, so the held pair stays until that copy's own sign-out, which
 * the card still offers.
 */
function refusedAsAStoppedCopy(card: Card, form: HTMLFormElement, ctx: WebContext): void {
  expect(saysInForm(form, OPERATOR_NOT_ON_WEB), "the operator line in the copy's own form").toBe(true);
  expect(server.requests, "requests").toEqual([]);
  nothingOpened(card);
  nothingEnded(card, ctx);
  expect(buttonsNamed(card.page, SIGN_OUT_LABEL), "the stopped copy's Sign out").toHaveLength(1);
}

/** The copy opened: the typed password was used, the account's keys opened, the vault handed to App, the card not left. */
function openedFromTheCopy(card: Card): void {
  expect(card.forgot, "the card's ends").toEqual([]);
  expect(card.ready(), "vaults handed to App").toBe(1);
  expect(seen.derived, "derivations from the typed password").toBeGreaterThan(0);
  expect(seen.opened, "opens of the account's keys").toContain(USER);
}

/** The card of a session held for the operator account: no welcome, stop, copy, stamp, field or press of its own; Sign out alone. */
const HELD_OPERATOR_CARD = { welcomeBack: false, stopLines: [], read: "", fields: 0, open: 0, signIn: 0, stamp: false, signOut: 1, forget: 0 };

/** The operator line said once on [page], outside every notice box, in the card's own ink: no class (not quiet), no style (start-aligned). */
function plainOperatorLine(page: HTMLElement): void {
  expect(operatorLineAt(page), "the operator line, once, in the card's own ink").toEqual({ ink: 1, errorPlace: 0, notice: 0 });
  const p = [...page.querySelectorAll("p")].find((e) => e.closest(".msg") === null && textOf(e) === OPERATOR_NOT_ON_WEB)!;
  expect({ className: p.className, style: p.getAttribute("style") }, "the card's body style").toEqual({ className: "", style: null });
}

/**
 * The held session ended once, at the server by its own refresh token, and nothing else sent but the reads of the server's
 * card chain, which carry no credential: [requests], in order (each drawing of a card over the pinned origin reads the
 * chain as it settles, before its form is drawn). Its pair gone from this tab.
 */
function heldSessionEndedOnce(ctx: WebContext, requests: readonly string[]): void {
  expect(server.ended, "the end, by the held session's own refresh token").toEqual([HELD_PAIR.refreshToken]);
  expect(server.requests, "requests").toEqual(requests);
  expect(ctx.client.getTokens(), "the held pair, in this tab").toBeNull();
}

/** A card drawn once over the pinned origin: the chain read as the card settles, then the held session's end. */
const READ_THEN_END = [INSTANCE, END_SESSION];
/** The same card drawn again (a reload): its own read of the chain, and no second end. */
const READ_THEN_END_THEN_READ = [INSTANCE, END_SESSION, INSTANCE];

/** The server's rules App reads, with which the first screen offers the kit recovery. */
const KIT_POLICY = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: { ...DEFAULT_KDF_PARAMS } } as never;
/** A ticket as the server mints it: 32 bytes, base64url. */
const TICKET = "BQUF".repeat(10) + "BQU";
/** The new master password typed at the kit recovery. */
const NEW_PASSWORD = "a new Password 9 for alice";
const VERIFY = `POST ${FIRST_ORIGIN}/api/v1/recovery/self/verify`;
const COMMIT = `POST ${FIRST_ORIGIN}/api/v1/recovery/self/commit`;

/**
 * The server's side of alice's kit recovery, as the web's wire hands it on: the kit's check answers the piece the server
 * holds for her, and the commit stores the new password's keys and answers a member's session, whose pair this tab holds
 * first, as the wire holds it. Each call is one of the server's requests; [duringCommit] runs once while the commit is on
 * its way.
 */
class KitServer {
  readonly uvk = randomBytes(32);
  secret: Uint8Array = new Uint8Array(0);
  wrapped = "";
  answered: { accessToken: string; refreshToken: string } | null = null;
  duringCommit: (() => Promise<void>) | null = null;
  constructor(private readonly client: ApiClient) {}
  async made(): Promise<KitServer> {
    const piece = await kitPiece(USER, this.uvk);
    this.secret = piece.recoverySecret;
    this.wrapped = piece.recoveryWrappedUvk;
    return this;
  }
  newDevice(name: string): NewDevice {
    return { platform: "web", name, deviceSecret: "A".repeat(43) };
  }
  async recoverySelfVerify(_email: string, kitSignSecret: Uint8Array): Promise<RecoveryVerifyResponseV2> {
    server.requests.push(VERIFY);
    kitSignSecret.fill(0);
    return { recoveryTicket: TICKET, userId: USER, recoveryWrappedUvk: this.wrapped, encryptedIdentitySeed: toB64(seal(this.uvk, alice.seed.slice(), adIdkey(USER))), identityPub: alice.identityB64 };
  }
  async recoverySelfCommit(_email: string, req: RecoveryCommitRequestV2, kitSignSecret: Uint8Array, _origin: string, installed?: SessionInstalled): Promise<SessionResponseV2> {
    server.requests.push(COMMIT);
    kitSignSecret.fill(0);
    const step = this.duringCommit;
    this.duringCommit = null;
    if (step !== null) await step();
    const pair = { accessToken: toB64(randomBytes(32)), refreshToken: toB64(randomBytes(32)) };
    this.client.setTokens(pair);
    installed?.(pair, USER);
    this.answered = pair;
    const vk = randomBytes(32);
    const accountKeys = decodeAccountKeys({
      kdfSalt: req.newKdfSalt, kdfParams: { ...req.newKdfParams }, wrappedUvk: req.newWrappedUvk, encryptedIdentitySeed: toB64(seal(this.uvk, alice.seed.slice(), adIdkey(USER))),
      identityPub: alice.identityB64, recoveryConfirmed: false, personalWrap: { vaultId: PERSONAL_VAULT, wrappedVk: toB64(seal(this.uvk, vk, adVkPersonal(PERSONAL_VAULT, USER))) },
      genesis: honestGenesisB64(alice, 3),
    });
    return { userId: USER, deviceId: "d0000000-0000-4000-8000-000000000001", ...pair, accountKeys, role: "member", totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId: "p0000000-0000-4000-8000-000000000002" };
  }
}

/** The first screen's kit recovery, walked as a person does up to the new password's form: the kit typed, then checked by the server. */
async function recoverToTheNewPassword(card: Card, kit: KitServer): Promise<void> {
  await click(buttonsNamed(card.page, SIGN_IN)[0]!);
  await click(buttonsNamed(card.page, SIGN_IN_FORGOT)[0]!);
  await type(card.page.querySelector("textarea") as unknown as HTMLInputElement, kitDisplayForm(kit.secret));
  await type(card.page.querySelector('input[type="email"]') as HTMLInputElement, FIRST_EMAIL);
  await click(buttonsNamed(card.page, "Continue")[0]!);
  await click(buttonsNamed(card.page, "Continue")[0]!);
  await vi.waitFor(() => expect(card.page.querySelectorAll('input[type="password"]'), "the new password's form").toHaveLength(2), { timeout: 60_000, interval: 20 });
}

/** The new master password typed twice and set; waits for the commit's end, when that form has gone. */
async function setTheNewPassword(card: Card): Promise<void> {
  const [pw, again] = [...card.page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
  await type(pw!, NEW_PASSWORD);
  await type(again!, NEW_PASSWORD);
  await click(buttonsNamed(card.page, "Set the new master password")[0]!);
  await vi.waitFor(() => expect(card.page.querySelectorAll('input[type="password"]'), "the new password's form gone").toHaveLength(0), { timeout: 120_000, interval: 20 });
  await settle(20);
}

/** The line said in the kit recovery's own error place, once. */
const kitRefusal = (page: HTMLElement): string[] => [...page.querySelectorAll(".msg.err")].map(textOf);

describe.each([2, 3] as const)("the account the stored card names as the operator, its genesis version %i: on each way into its copy here", (version) => {
  it("the copy card of a forked server: the copy's form in that account's words, the operator line where the field and the open press were, and Forget this server; nothing sent, derived or opened, and nothing ended", async () => {
    const ctx = await pinnedContext(true);
    await forked(ctx);
    const session = keptSession(ctx, true);
    await copyHere(version, "none");
    server.requests.length = 0;
    const card = await drawCard(ctx, { unlock: session });
    expect(card.page.textContent, "the fixture: the fork's card").toContain(CARD_FORK);
    expect(shows(card.page)).toEqual({ welcomeBack: false, stopLines: [], read: FORKED_COPY_READ_OPERATOR, fields: 0, open: 0, signIn: 0, stamp: false, signOut: 0, forget: 1 });
    inkOperatorLine(card.page);
    expect(server.requests, "requests").toEqual([]);
    nothingOpened(card);
    nothingEnded(card, ctx);
  }, 120_000);

  it("the copy card of a session the server ended: that account's card, its line and Sign out, with neither the sign-in nor the copy (no stamp, read line or open); nothing derived or opened, and nothing ended", async () => {
    const ctx = await pinnedContext(true);
    const session = keptSession(ctx, false);
    await copyHere(version, "none");
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page)).toEqual({ welcomeBack: false, stopLines: [], read: "", fields: 0, open: 0, signIn: 0, stamp: false, signOut: 1, forget: 0 });
    expect(operatorLineAt(card.page), "the card's line, once").toEqual({ ink: 0, errorPlace: 0, notice: 1 });
    expect(has(card.page, SESSION_ENDED_HELD), "the line of a session the server ended, which offers the copy").toBe(false);
    nothingOpened(card);
    expect(card.forgot, "the card's ends").toEqual([]);
    expect(seen.log, "ends").toEqual([]);
  }, 120_000);

  it("the card of a copy stopped after a jump of the server's counter: the stop's block and the copy's form in that account's words, the operator line where the field and the open press were, no stamp, and a Sign out that asks in that account's words with its count and neither the backup file's line nor a way to send them first; nothing sent, derived or opened, and the held pair kept", async () => {
    const ctx = await pinnedContext(true);
    const session = keptSession(ctx, true);
    await copyHere(version, "both marks");
    queue.unsent = 2;
    server.requests.length = 0;
    const card = await drawCard(ctx, { unlock: session });
    stoppedOperatorCard(card, ctx);
    expect(await armedQuestion(card.page), "the Sign out question").toBe([SIGN_OUT_QUESTION_OPERATOR, fill(OPERATOR_UNSENT_MANY, "2")].join(" "));
    for (const line of [RESTORED_KEEP_SAVES, UNSENT_SEND_FIRST_UNLOCK, UNSENT_SEND_FIRST_SIGN_IN]) expect(has(card.page, line), line).toBe(false);
    expect(server.requests, "requests").toEqual([]);
    nothingEnded(card, ctx);
  }, 120_000);

  it("the card of a copy stopped after a jump, drawn before this browser stored the card that names the account: its open refused in the form's own error place, nothing sent, derived or opened, the held pair kept, and the card then that account's, with the line said once", async () => {
    const ctx = await pinnedContext(false);
    const session = keptSession(ctx, true);
    await copyHere(version, "both marks");
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page), "the fixture: the stopped copy's card of an account no stored card names").toMatchObject({ stopLines: STOP_LINES, read: FORKED_COPY_READ, fields: 1, open: 1 });
    // Another tab of this browser stores card 1, which names alice; this card was drawn before it.
    server.served = [card0, handoverCard()];
    expect((await anotherTab().pins.refresh(FIRST_ORIGIN)).kind, "the fixture: the other tab's refresh").toBe("ok");
    expect(storedOperator(ctx), "the fixture: the stored card names alice now").toBe(USER);
    server.requests.length = 0;
    refusedAsAStoppedCopy(card, await pressWith(card, FORKED_COPY_OPEN), ctx);
    expect(shows(card.page), "the card then").toEqual({ welcomeBack: false, stopLines: OPERATOR_STOP_LINES, read: FORKED_COPY_READ_OPERATOR, fields: 0, open: 0, signIn: 0, stamp: false, signOut: 1, forget: 0 });
    expect(operatorLineAt(card.page), "the operator line, once, in the form's error place").toEqual({ ink: 0, errorPlace: 1, notice: 0 });
  }, 120_000);

  it("once that copy's stop is lifted, the unlock card is that account's card (no stamp, field or press), and the held session the stopped copy kept is ended once, by its own token, when that card is drawn", async () => {
    const ctx = await pinnedContext(true);
    const session = keptSession(ctx, true);
    await copyHere(version, "local mark"); // a stop this test can lift: the copy itself carries no mark
    server.requests.length = 0;
    const stopped = await drawCard(ctx, { unlock: session });
    stoppedOperatorCard(stopped, ctx);
    // In the app only the person's sign-out or forgetting the server ends a stop, with the copy; this test lifts it.
    await stopped.unmount();
    clearRestoreStop(USER);
    const card = await drawCard(ctx, { unlock: loadSession()! });
    expect(card.page.textContent, "the fixture: the card of a copy without a stop").not.toContain(RESTORED_STOPPED);
    expect(shows(card.page)).toEqual(HELD_OPERATOR_CARD);
    expect(buttonsNamed(card.page, "Unlock"), "the unlock press").toHaveLength(0);
    plainOperatorLine(card.page);
    await vi.waitFor(() => expect(server.ended, "the held session's end").toHaveLength(1), { timeout: 10_000, interval: 10 });
    await settle(20);
    // The stopped card asked the server nothing; the unlock card read the chain as it settled, then ended the session.
    heldSessionEndedOnce(ctx, READ_THEN_END);
    expect(seen.log, "no flow's end, and the card is not left").toEqual([]);
    nothingOpened(card);
  }, 120_000);

  it("the unlock card drawn before this browser stored the card that names the account, that card stored while the account's keys are on their way: nothing derived or opened, and the card refuses that account as its first check does, ending the held session once by its own token", async () => {
    const ctx = await pinnedContext(false);
    const session = keptSession(ctx, true);
    const keys = aliceKeysJson(version);
    await copyHere(version, "none", decodeAccountKeys(keys));
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page), "the fixture: the unlock card of an account no stored card names").toMatchObject({ fields: 1, signOut: 1 });
    server.keys = keys;
    server.duringKeys = async () => {
      await anotherTabStoresTheHandover(ctx);
      server.requests.length = 0;
    };
    await pressWith(card, "Unlock");
    expect(server.duringKeys, "the fixture: the keys were asked for").toBeNull();
    endedAsTheUnlockCardEnds(card);
    nothingOpened(card);
    expect(server.ended, "the end, by the held session's own refresh token").toEqual([HELD_PAIR.refreshToken]);
    // Another tab stored the card, so this tab reads the chain in front of the end, which carries the held token.
    expect(server.requests, "requests after the card was stored: the chain read in front of the end, then the end").toEqual([INSTANCE, END_SESSION]);
    expect(ctx.client.getTokens(), "the held pair").toBeNull();
  }, 120_000);

  it("the sign-in form's way into a stopped copy: the operator line in the form, nothing derived or opened, and nothing sent", async () => {
    const ctx = await pinnedContext(true);
    await copyHere(version, "both marks");
    // This browser's own record binds the typed address to alice's account (as an earlier unlock here wrote it).
    recordSelfIdentityPub(USER, { identityPub: alice.identityPub } as unknown as Account, FIRST_EMAIL);
    const card = await drawCard(ctx, { fresh: true });
    const form = await signInWith(card);
    expect(saysInForm(form, OPERATOR_NOT_ON_WEB), "the operator line in the form").toBe(true);
    expect(card.forgot, "no session was made here, so none is ended").toEqual([]);
    expect(seen.log, "ends").toEqual([]);
    expect(server.requests, "requests").toEqual([]);
    nothingOpened(card);
  }, 120_000);

  it("the unlock card drawn before this browser stored the card that names the account, pressed when the server gives no answer: refused at its own first check before the fallback to the copy, nothing derived or opened, and the held session ended as the unlock card ends it", async () => {
    const ctx = await pinnedContext(false);
    const session = keptSession(ctx, true);
    await copyHere(version, "none");
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page), "the fixture: the unlock card of an account no stored card names").toMatchObject({ fields: 1, signOut: 1 });
    // The password is typed first: drawn again after the card is stored, the unlock card is that account's, with no press.
    await pressWith(card, "Unlock", async () => {
      await anotherTabStoresTheHandover(ctx);
      server.offline = true;
    });
    endedAsTheUnlockCardEnds(card);
    expect(ctx.client.getTokens(), "the held pair").toBeNull();
    nothingOpened(card);
  }, 120_000);
});

/** Paragraphs on [page], their text. */
const paragraphs = (page: HTMLElement): string[] => [...page.querySelectorAll("p")].map(textOf);

/** Arms Forget this server with its first click, and gives its question: the paragraphs of its box, or the box's text when it has none. */
async function forgetQuestion(page: HTMLElement): Promise<{ lines: string[]; box: HTMLElement }> {
  await click(buttonsNamed(page, FORGET_THIS_SERVER)[0]!);
  await vi.waitFor(() => expect(page.querySelectorAll(".msg.info").length, "the question").toBeGreaterThan(0), { timeout: 10_000, interval: 10 });
  await settle();
  const boxes = [...page.querySelectorAll(".msg.info")] as HTMLElement[];
  expect(boxes, "one question").toHaveLength(1);
  const paras = [...boxes[0]!.querySelectorAll("p")].map(textOf);
  return { lines: paras.length > 0 ? paras : [textOf(boxes[0]!)], box: boxes[0]! };
}

describe("the held session's own cards for the account the stored card names as the operator (genesis version 3)", () => {
  it("the unlock card with its pair, the copy on: no welcome, stamp, field or press, the operator line once in the card's own ink, and Sign out; the held session ended once, by its own token, when the card is first drawn, and nothing else sent; drawn again (another render, then a reload) it sends nothing more, and after the reload it is the card of a session ended here", async () => {
    const ctx = await pinnedContext(true, makeClient(null, FIRST_ORIGIN));
    const session = keptSession(ctx, true);
    await copyHere(3, "none");
    server.requests.length = 0;
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page)).toEqual(HELD_OPERATOR_CARD);
    expect(buttonsNamed(card.page, "Unlock"), "the unlock press").toHaveLength(0);
    plainOperatorLine(card.page);
    await vi.waitFor(() => expect(server.ended, "the held session's end").toHaveLength(1), { timeout: 10_000, interval: 10 });
    await settle(20);
    heldSessionEndedOnce(ctx, READ_THEN_END);
    expect(loadSession()?.tokens ?? null, "the held pair, in the session record").toBeNull();
    expect({ ends: card.forgot, flows: seen.log }, "the card not left, and no flow's end").toEqual({ ends: [], flows: [] });
    nothingOpened(card);
    // Another render of the same card: its Sign out armed, which asks in that account's words with its count.
    queue.unsent = 2;
    expect(await armedQuestion(card.page), "the Sign out question").toBe([SIGN_OUT_QUESTION_OPERATOR, fill(OPERATOR_UNSENT_MANY, "2")].join(" "));
    for (const line of [RESTORED_KEEP_SAVES, UNSENT_SEND_FIRST_UNLOCK, UNSENT_SEND_FIRST_SIGN_IN]) expect(has(card.page, line), line).toBe(false);
    // The reload: the card drawn again over the session record, which holds no pair now.
    await card.unmount();
    const again = await drawCard(ctx, { unlock: loadSession()! });
    await settle(50);
    expect(shows(again.page), "the card after the reload").toEqual(HELD_OPERATOR_CARD);
    expect(operatorLineAt(again.page), "its one line").toEqual({ ink: 0, errorPlace: 0, notice: 1 });
    heldSessionEndedOnce(ctx, READ_THEN_END_THEN_READ);
  }, 120_000);

  it("the same card in a browser without the copy: the held session ended once by its own token when the card is drawn, and after a reload the card of a session held without its pair, with nothing more sent", async () => {
    const ctx = await pinnedContext(true, makeClient(null, FIRST_ORIGIN));
    const session = keptSession(ctx, true);
    localStorage.removeItem(`andvari.cacheOptIn.${USER}`);
    server.requests.length = 0;
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page)).toEqual(HELD_OPERATOR_CARD);
    plainOperatorLine(card.page);
    await vi.waitFor(() => expect(server.ended, "the held session's end").toHaveLength(1), { timeout: 10_000, interval: 10 });
    await settle(20);
    heldSessionEndedOnce(ctx, READ_THEN_END);
    expect(loadSession()?.tokens ?? null, "the held pair, in the session record").toBeNull();
    await card.unmount();
    const again = await drawCard(ctx, { unlock: loadSession()! });
    await settle(50);
    expect(shows(again.page), "the card after the reload").toEqual(HELD_OPERATOR_CARD);
    plainOperatorLine(again.page);
    heldSessionEndedOnce(ctx, READ_THEN_END_THEN_READ);
  }, 120_000);

  it("the same card when the server gives no answer: the pair goes from this tab and the session record all the same; its end, tried once, never leaves, since the chain read in front of it gets no answer either; nothing else is sent", async () => {
    const ctx = await pinnedContext(true, makeClient(null, FIRST_ORIGIN));
    const session = keptSession(ctx, true);
    await copyHere(3, "none");
    server.requests.length = 0;
    server.offline = true;
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page)).toEqual(HELD_OPERATOR_CARD);
    await vi.waitFor(() => expect(ctx.client.getTokens(), "the held pair, in this tab").toBeNull(), { timeout: 10_000, interval: 10 });
    await settle(50);
    expect(loadSession()?.tokens ?? null, "the held pair, in the session record").toBeNull();
    expect(server.ended, "an end that reached the server").toEqual([]);
    // The chain read as the card settled, then the one read in front of the end: neither answered, so the end, which
    // carries the held token, was held back unsent.
    expect(server.requests, "requests: two reads of the chain, and nothing else").toEqual([INSTANCE, INSTANCE]);
    expect({ ends: card.forgot, flows: seen.log }, "the card not left, and no flow's end").toEqual({ ends: [], flows: [] });
  }, 120_000);

  it("the card of a session held without its pair: no welcome, sign-in, field or press, the operator line once in the card's own ink, and Sign out, which asks in that account's words with its count; nothing derived or sent", async () => {
    const ctx = await pinnedContext(true);
    const session = heldWithoutPair(ctx);
    queue.unsent = 2;
    server.requests.length = 0;
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page)).toEqual(HELD_OPERATOR_CARD);
    expect(card.page.querySelector('input[type="email"]'), "the sign-in's address").toBeNull();
    plainOperatorLine(card.page);
    expect(await armedQuestion(card.page), "the Sign out question").toBe([SIGN_OUT_QUESTION_OPERATOR, fill(OPERATOR_UNSENT_MANY, "2")].join(" "));
    for (const line of [UNSENT_SEND_FIRST_UNLOCK, UNSENT_SEND_FIRST_SIGN_IN]) expect(has(card.page, line), line).toBe(false);
    await settle(20);
    expect(server.requests, "requests: the chain read as the card settled, and nothing else").toEqual([INSTANCE]);
    nothingOpened(card);
    expect({ ends: card.forgot, flows: seen.log }, "the card not left, and no flow's end").toEqual({ ends: [], flows: [] });
  }, 120_000);

  it("each road that ends the held session for that account ends it once: the copy form of a session the server ended, its open refused for a card stored after the card was drawn", async () => {
    const ctx = await pinnedContext(false);
    const session = keptSession(ctx, false);
    await copyHere(3, "none");
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page), "the fixture: the ended card of an account no stored card names").toMatchObject({ read: ENDED_COPY_READ, open: 1 });
    await anotherTabStoresTheHandover(ctx);
    server.requests.length = 0;
    await pressWith(card, ENDED_COPY_OPEN);
    await settle(50);
    endedAsTheUnlockCardEnds(card);
    nothingOpened(card);
    expect(server.requests, "requests: no pair is held, so nothing ends at the server").toEqual([]);
  }, 120_000);

  it("each road that ends the held session for that account ends it once: the unlock card's fallback when the server gives no answer, for a card stored while the keys were on their way", async () => {
    const ctx = await pinnedContext(false);
    const session = keptSession(ctx, true);
    await copyHere(3, "none");
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page), "the fixture: the unlock card of an account no stored card names").toMatchObject({ fields: 1, signOut: 1 });
    server.duringKeys = async () => {
      await anotherTabStoresTheHandover(ctx);
      server.offline = true;
      server.requests.length = 0;
    };
    await pressWith(card, "Unlock");
    await settle(50);
    expect(server.duringKeys, "the fixture: the keys were asked for").toBeNull();
    endedAsTheUnlockCardEnds(card);
    nothingOpened(card);
    // With no answer from the server the end cannot reach it: in front of the end the transport reads the card another
    // tab stored, and that read gets no answer. So the held session ends here, once (the one flow's end above, its pair
    // gone from this tab), and nothing else is sent.
    expect(ctx.client.getTokens(), "the held pair, in this tab").toBeNull();
    expect(server.ended, "an end that reached the server").toEqual([]);
    expect(server.requests.filter((r) => r !== INSTANCE), "requests once the server gave no answer, besides the card's read").toEqual([]);
  }, 120_000);

  it("the fork card: the line above Forget this server says what it removes and nothing of the copy staying readable, and its question is the count in that account's words alone, with no backup file offered", async () => {
    const ctx = await pinnedContext(true);
    await forked(ctx);
    const session = keptSession(ctx, true);
    await copyHere(3, "none");
    queue.unsent = 2;
    server.requests.length = 0;
    const card = await drawCard(ctx, { unlock: session });
    const quiet = [...card.page.querySelectorAll("p")].filter((p) => [FORGET_DELETES_COPY, FORGET_DELETES_COPY_OPERATOR].includes(textOf(p)));
    expect(quiet.map(textOf), "the line above Forget this server").toEqual([FORGET_DELETES_COPY_OPERATOR]);
    expect(quiet[0]?.className, "a quiet line").toBe("muted");
    expect((await forgetQuestion(card.page)).lines, "the question").toEqual([fill(OPERATOR_UNSENT_MANY, "2")]);
    expect(has(card.page, FORGET_FORK_EXPORT_FIRST), FORGET_FORK_EXPORT_FIRST).toBe(false);
    expect(server.requests, "requests").toEqual([]);
    nothingOpened(card);
  }, 120_000);

  it("the fork card over a copy stopped after a jump: its question says no backup file can be made here, then the count in that account's words as a paragraph of its own, 8 px under it, in the body's ink", async () => {
    const ctx = await pinnedContext(true);
    await forked(ctx);
    const session = keptSession(ctx, true);
    await copyHere(3, "both marks");
    queue.unsent = 2;
    const card = await drawCard(ctx, { unlock: session });
    const { lines, box } = await forgetQuestion(card.page);
    expect(lines, "the question").toEqual([FORGET_STOPPED_NO_BACKUP, fill(OPERATOR_UNSENT_MANY, "2")]);
    const count = box.querySelectorAll("p")[1] as HTMLElement;
    expect({ marginTop: count.style.marginTop, color: count.style.color }, "the count's paragraph").toEqual({ marginTop: "8px", color: "var(--ink)" });
  }, 120_000);
});

describe("the kit recovery, for the account a card stored after the kit's check names as the operator (genesis version 3)", () => {
  /** The first screen's kit recovery, up to its new password's form, over a context whose server holds alice's kit. */
  async function toTheNewPassword(): Promise<{ ctx: WebContext; kit: KitServer; card: Card }> {
    const ctx = await pinnedContext(false);
    const kit = await new KitServer(ctx.client).made();
    const card = await drawCard({ ...ctx, wire: kit as unknown as WireApi }, { fresh: true }, KIT_POLICY);
    await recoverToTheNewPassword(card, kit);
    // The card read when the origin was pinned and when the first screen settled, then the kit checked by the server.
    expect(server.requests, "the fixture: the requests up to the new password's form").toEqual([INSTANCE, INSTANCE, VERIFY]);
    return { ctx, kit, card };
  }

  it("stored between the kit's check and the new password's commit: nothing derived from the new password, nothing sent, nothing opened, and the operator line in the form's own error place", async () => {
    const { ctx, card } = await toTheNewPassword();
    await anotherTabStoresTheHandover(ctx);
    server.requests.length = 0;
    await setTheNewPassword(card);
    expect(kitRefusal(card.page), "the line in the form's error place").toEqual([OPERATOR_NOT_ON_WEB]);
    expect(seen.derived, "derivations from the new password").toBe(0);
    expect(server.requests, "requests after the card was stored").toEqual([]);
    expect(seen.opened, "opens of the account's keys").toEqual([]);
    expect({ ends: card.forgot, vaults: card.ready() }, "nothing handed to App").toEqual({ ends: [], vaults: 0 });
  }, 120_000);

  it("stored while the commit makes the new kit, after the new password's derivation began: nothing derived after it, nothing sent, nothing opened, and the operator line in the form's own error place", async () => {
    const { ctx, card } = await toTheNewPassword();
    let derivedAtTheCard = -1;
    during.kitPiece = async () => {
      await anotherTabStoresTheHandover(ctx);
      server.requests.length = 0;
      derivedAtTheCard = seen.derived;
    };
    await setTheNewPassword(card);
    expect(derivedAtTheCard, "the fixture: the card stored after the derivation began").toBe(1);
    expect(seen.derived, "derivations once the card was stored").toBe(derivedAtTheCard);
    expect(kitRefusal(card.page), "the line in the form's error place").toEqual([OPERATOR_NOT_ON_WEB]);
    expect(server.requests, "requests after the card was stored").toEqual([]);
    expect(seen.opened, "opens of the account's keys").toEqual([]);
    expect({ ends: card.forgot, vaults: card.ready() }, "nothing handed to App").toEqual({ ends: [], vaults: 0 });
  }, 120_000);

  it("stored while the commit is on its way: the account is not opened, the line says the password was reset and the kit replaced, and the session the commit answered is ended once, by its own token", async () => {
    const { ctx, kit, card } = await toTheNewPassword();
    kit.duringCommit = async () => {
      await anotherTabStoresTheHandover(ctx);
      server.requests.length = 0;
    };
    await setTheNewPassword(card);
    expect(seen.opened, "opens of the account's keys").toEqual([]);
    expect(kitRefusal(card.page), "the line in the form's error place").toEqual([OPERATOR_KIT_RESET_NOT_ON_WEB]);
    await vi.waitFor(() => expect(server.ended, "the answered session's end").toHaveLength(1), { timeout: 10_000, interval: 10 });
    await settle(20);
    expect(server.ended, "the end, by the answered session's own refresh token").toEqual([kit.answered!.refreshToken]);
    // Another tab stored the card, so this tab reads the chain in front of the end, which carries the answered token.
    expect(server.requests, "requests after the card was stored: the chain read in front of the end, then the end").toEqual([INSTANCE, END_SESSION]);
    expect(ctx.client.getTokens(), "the answered pair, in this tab").toBeNull();
    expect({ ends: card.forgot, vaults: card.ready() }, "nothing handed to App").toEqual({ ends: [], vaults: 0 });
  }, 120_000);
});

/** The question of the first screen's "Remove this browser's copy". */
const REMOVE_ASK = '[data-testid="stopped-copy-remove"]';
/** The first sentence of the line said once the copy is removed, which each of its forms starts with. */
const REMOVED_FIRST = STOPPED_COPY_REMOVED.slice(0, STOPPED_COPY_REMOVED.indexOf(".") + 1);

/**
 * The first screen over this browser's copy of alice's account, stopped after a jump of the server's counter, the address
 * bound here to her account, with Web Locks (the removal takes the account's lock). With [handover] the stored card names
 * her as the operator. The question counts [counted]. Nothing sent before is kept in the server's list.
 */
async function firstScreenOverTheStoppedCopy(handover: boolean, counted: { unsent: number | null; held: boolean }): Promise<Card> {
  backs.push(useTabLocks(webLockRegistry().tab()));
  const ctx = await pinnedContext(handover);
  await copyHere(3, "both marks");
  recordSelfIdentityPub(USER, { identityPub: alice.identityPub } as unknown as Account, FIRST_EMAIL);
  remove.counted = counted;
  const card = await drawCard(ctx, { fresh: true }, KIT_POLICY);
  server.requests.length = 0;
  return card;
}

/** The kit's recovery for the address, by the taps a person makes, up to its refusal for the copy stopped here. */
async function kitRecoveryOfTheStoppedAddress(card: Card): Promise<void> {
  await click(buttonsNamed(card.page, SIGN_IN)[0]!);
  await click(buttonsNamed(card.page, SIGN_IN_FORGOT)[0]!);
  await type(card.page.querySelector("textarea") as unknown as HTMLInputElement, kitDisplayForm(randomBytes(32)));
  await type(card.page.querySelector('input[type="email"]') as HTMLInputElement, FIRST_EMAIL);
  await click(buttonsNamed(card.page, "Continue")[0]!);
  await click(buttonsNamed(card.page, "Continue")[0]!);
  await vi.waitFor(() => expect(buttonsNamed(card.page, STOPPED_COPY_REMOVE), "the refusal's way out").toHaveLength(1), { timeout: 30_000, interval: 10 });
}

/** The sign-up for the address, up to its refusal for the copy stopped here. */
async function signUpOfTheStoppedAddress(card: Card): Promise<void> {
  await click(buttonsNamed(card.page, CREATE_ACCOUNT_HERE)[0]!);
  await type(card.page.querySelector('input[type="email"]') as HTMLInputElement, FIRST_EMAIL);
  await click(buttonsNamed(card.page, "Send me a code")[0]!);
  await vi.waitFor(() => expect(buttonsNamed(card.page, STOPPED_COPY_REMOVE), "the refusal's way out").toHaveLength(1), { timeout: 30_000, interval: 10 });
}

/**
 * Presses "Remove this browser's copy" and gives its question as drawn: its paragraphs (the typed address put back as
 * {0}), the look of the paragraph under the first, its presses, and the password fields on the page then.
 */
async function removeAsk(page: HTMLElement): Promise<{ paragraphs: string[]; under: { marginTop: string; color: string } | null; presses: string[]; passwordFields: number }> {
  await click(buttonsNamed(page, STOPPED_COPY_REMOVE)[0]!);
  await vi.waitFor(() => expect(page.querySelector(REMOVE_ASK), "the question").not.toBeNull(), { timeout: 10_000, interval: 10 });
  await settle();
  const box = page.querySelector(REMOVE_ASK)!;
  const ps = [...box.querySelectorAll("p")] as HTMLElement[];
  const under = ps[1];
  return {
    paragraphs: ps.map((p, i) => (i === 0 ? textOf(p).split(FIRST_EMAIL).join("{0}") : textOf(p))),
    under: under === undefined ? null : { marginTop: under.style.marginTop, color: under.style.color },
    presses: [...box.querySelectorAll("button")].map(textOf),
    passwordFields: page.querySelectorAll('input[type="password"]').length,
  };
}

/** Presses "Remove the copy" and gives the line said once the copy is removed. */
async function removeTheCopy(page: HTMLElement): Promise<string[]> {
  await click(buttonsNamed(page, STOPPED_COPY_REMOVE_CONFIRM)[0]!);
  const removed = () => [...page.querySelectorAll(".msg.info")].map(textOf).filter((t) => t.startsWith(REMOVED_FIRST));
  await vi.waitFor(() => expect(removed(), "the line after the removal").toHaveLength(1), { timeout: 15_000, interval: 10 });
  await settle(20);
  return removed();
}

describe("the first screen's \"Remove this browser's copy\", for the address of an account whose copy here is stopped (genesis version 3)", () => {
  it("the kit's recovery, for the account the stored card names as the operator: the question without the sentence that the copy opens with the password, the count in that account's words as a paragraph of its own, 8 px under it, in the body's ink, and no hint to keep the copy; Keep it and Remove the copy", async () => {
    const card = await firstScreenOverTheStoppedCopy(true, { unsent: 2, held: false });
    await kitRecoveryOfTheStoppedAddress(card);
    expect(await removeAsk(card.page)).toEqual({
      paragraphs: [STOPPED_COPY_REMOVE_ASK_OPERATOR, fill(OPERATOR_UNSENT_MANY, "2")],
      under: { marginTop: "8px", color: "var(--ink)" },
      presses: [STOPPED_COPY_KEEP, STOPPED_COPY_REMOVE_CONFIRM],
      passwordFields: 0,
    });
  }, 120_000);

  it("the same question where something is held for that account, and a count this browser cannot tell: the held line in the first paragraph, as for any account, then the count in that account's words", async () => {
    const card = await firstScreenOverTheStoppedCopy(true, { unsent: null, held: true });
    await kitRecoveryOfTheStoppedAddress(card);
    expect((await removeAsk(card.page)).paragraphs).toEqual([`${STOPPED_COPY_REMOVE_ASK_OPERATOR} ${STOPPED_COPY_REMOVE_ASK_HELD}`, OPERATOR_UNSENT_UNKNOWN]);
  }, 120_000);

  it("the sign-up's way to the same question, for that account, with one change not sent", async () => {
    const card = await firstScreenOverTheStoppedCopy(true, { unsent: 1, held: false });
    await signUpOfTheStoppedAddress(card);
    expect((await removeAsk(card.page)).paragraphs).toEqual([STOPPED_COPY_REMOVE_ASK_OPERATOR, OPERATOR_UNSENT_ONE]);
  }, 120_000);

  it("Remove the copy on the kit's recovery, for that account: the line after it ends where the sign-up's does, without going on with the kit; no password is asked on the way, nothing is derived or opened, and nothing is sent", async () => {
    const card = await firstScreenOverTheStoppedCopy(true, { unsent: 2, held: false });
    await kitRecoveryOfTheStoppedAddress(card);
    expect((await removeAsk(card.page)).passwordFields, "password fields when the question is asked").toBe(0);
    expect(await removeTheCopy(card.page), "the line after the removal").toEqual([withoutLastSentence(STOPPED_COPY_REMOVED)]);
    expect(restoreStopped(USER), "the copy's stop, gone with the copy").toBe(false);
    expect(server.requests, "requests from the first screen on").toEqual([]);
    expect({ derived: seen.derived, opened: seen.opened, ends: card.forgot, vaults: card.ready() }, "nothing derived, opened or handed to App").toEqual({ derived: 0, opened: [], ends: [], vaults: 0 });
  }, 120_000);

  it("for an account no stored card names, the road as it was: the whole question, the count, the hint to keep the copy, and after the removal the line that goes on with the kit; nothing sent", async () => {
    const card = await firstScreenOverTheStoppedCopy(false, { unsent: 2, held: false });
    await kitRecoveryOfTheStoppedAddress(card);
    expect(await removeAsk(card.page)).toEqual({
      paragraphs: [STOPPED_COPY_REMOVE_ASK, fill(UNSENT_LOST_MANY, "2"), STOPPED_COPY_REMOVE_KEEP_HINT],
      under: { marginTop: "", color: "" },
      presses: [STOPPED_COPY_KEEP, STOPPED_COPY_REMOVE_CONFIRM],
      passwordFields: 0,
    });
    expect(await removeTheCopy(card.page), "the line after the removal").toEqual([STOPPED_COPY_REMOVED]);
    expect(server.requests, "requests from the first screen on").toEqual([]);
  }, 120_000);
});

describe("an account no stored card names as the operator: each of these cards as it was, and its copy opens (genesis version 3)", () => {
  it("the copy card of a session the server ended: its welcome, the server's end line, the sign-in, the copy's stamp, read line and open", async () => {
    const ctx = await pinnedContext(false);
    const session = keptSession(ctx, false);
    await copyHere(3, "none");
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page)).toEqual({ welcomeBack: true, stopLines: [], read: ENDED_COPY_READ, fields: 2, open: 1, signIn: 1, stamp: true, signOut: 1, forget: 0 });
    expect(has(card.page, SESSION_ENDED_HELD), "the server's end line").toBe(true);
    expect(has(card.page, OPERATOR_NOT_ON_WEB)).toBe(false);
    await pressWith(card, ENDED_COPY_OPEN);
    openedFromTheCopy(card);
  }, 120_000);

  it("the card of a copy stopped after a jump of the server's counter: the stop's block, the copy's stamp, read line, field and open", async () => {
    const ctx = await pinnedContext(false);
    const session = keptSession(ctx, true);
    await copyHere(3, "both marks");
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page)).toEqual({ welcomeBack: true, stopLines: STOP_LINES, read: FORKED_COPY_READ, fields: 1, open: 1, signIn: 0, stamp: true, signOut: 1, forget: 0 });
    expect(has(card.page, OPERATOR_NOT_ON_WEB)).toBe(false);
    await pressWith(card, FORKED_COPY_OPEN);
    openedFromTheCopy(card);
  }, 120_000);

  it("the same stopped card's Sign out: the backup file's line first, the whole question and the count, and no way to send them first", async () => {
    const ctx = await pinnedContext(false);
    const session = keptSession(ctx, true);
    await copyHere(3, "both marks");
    queue.unsent = 2;
    const card = await drawCard(ctx, { unlock: session });
    expect(await armedQuestion(card.page), "the Sign out question").toBe([RESTORED_KEEP_SAVES, SIGN_OUT_QUESTION, fill(UNSENT_LOST_MANY, "2")].join(" "));
  }, 120_000);

  it("the sign-in form's way into a stopped copy, with nothing sent", async () => {
    const ctx = await pinnedContext(false);
    await copyHere(3, "both marks");
    recordSelfIdentityPub(USER, { identityPub: alice.identityPub } as unknown as Account, FIRST_EMAIL);
    const card = await drawCard(ctx, { fresh: true });
    await signInWith(card);
    openedFromTheCopy(card);
    expect(server.requests, "requests").toEqual([]);
  }, 120_000);

  it("the unlock card, with the copy's stamp, and its fallback when the server gives no answer", async () => {
    const ctx = await pinnedContext(false);
    const session = keptSession(ctx, true);
    await copyHere(3, "none");
    server.offline = true;
    const card = await drawCard(ctx, { unlock: session });
    expect(has(card.page, STAMP), "the copy's stamp beside the unlock").toBe(true);
    await pressWith(card, "Unlock");
    openedFromTheCopy(card);
  }, 120_000);

  it("the fork card: the line above Forget this server and its question, the backup file first, then the count", async () => {
    const ctx = await pinnedContext(false);
    await forked(ctx);
    const session = keptSession(ctx, true);
    await copyHere(3, "none");
    queue.unsent = 2;
    const card = await drawCard(ctx, { unlock: session });
    expect(paragraphs(card.page).filter((t) => [FORGET_DELETES_COPY, FORGET_DELETES_COPY_OPERATOR].includes(t)), "the line above Forget this server").toEqual([FORGET_DELETES_COPY]);
    expect((await forgetQuestion(card.page)).lines, "the question").toEqual([`${FORGET_FORK_EXPORT_FIRST} ${fill(UNSENT_LOST_MANY, "2")}`]);
  }, 120_000);
});

describe("a server's answer alone, without this browser's stored card naming the account, never brings that account's forms (genesis version 3)", () => {
  it("a forked server whose chain names the account as the operator, a card this browser never stored: the fork's card offers the copy's ordinary form, which opens", async () => {
    const ctx = await pinnedContext(false);
    await forked(ctx); // the chain the server serves now: its card 0 names alice as the operator
    expect(storedOperator(ctx), "the stored card, kept under the fork").toBe(OTHER_USER);
    const session = keptSession(ctx, true);
    await copyHere(3, "none");
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page)).toEqual({ welcomeBack: false, stopLines: [], read: FORKED_COPY_READ, fields: 1, open: 1, signIn: 0, stamp: false, signOut: 0, forget: 1 });
    expect(has(card.page, OPERATOR_NOT_ON_WEB)).toBe(false);
    await pressWith(card, FORKED_COPY_OPEN);
    openedFromTheCopy(card);
  }, 120_000);

  it("a stopped copy while the server serves card 1, which names the account as the operator: the stop asks the server nothing, the stored card stays the one before it, and the card offers the copy's ordinary form, which opens", async () => {
    const ctx = await pinnedContext(false);
    const session = keptSession(ctx, true);
    await copyHere(3, "both marks");
    server.served = [card0, handoverCard()];
    const card = await drawCard(ctx, { unlock: session });
    expect(storedOperator(ctx), "the card this browser stored").toBe(OTHER_USER);
    expect(shows(card.page)).toEqual({ welcomeBack: true, stopLines: STOP_LINES, read: FORKED_COPY_READ, fields: 1, open: 1, signIn: 0, stamp: true, signOut: 1, forget: 0 });
    expect(has(card.page, OPERATOR_NOT_ON_WEB)).toBe(false);
    await pressWith(card, FORKED_COPY_OPEN);
    openedFromTheCopy(card);
  }, 120_000);
});
