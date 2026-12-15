import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { act, createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import type { Json } from "../api/decode";
import { browserStorage, memoryStorage } from "../api/devicesecret";
import { type AccountKeysV2, decodeAccountKeys, type NewDevice, type RecoveryCommitRequestV2, type RecoveryVerifyResponseV2, type RegisterRequestV2, type SessionResponseV2 } from "../api/wire";
import type { SessionInstalled, WireApi } from "../api/wireclient";
import { b64, f3Accounts, honestGenesisB64, OTHER_USER, PERSONAL_VAULT, type RigAccount, USER } from "../crypto/accountf3rig.testkit";
import { adIdkey, adRecovery, adUvk, adVkPersonal } from "../crypto/ad";
import { fromB64, toB64 } from "../crypto/bytes";
import { open, seal } from "../crypto/envelope";
import { DEFAULT_KDF_PARAMS } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { kitDisplayForm } from "../crypto/trust/recoverykit";
import type { Account } from "../vault/account";
import { type OpenedAccount, wipeOpened } from "../vault/accountopen";
import { openVaultCache } from "../vault/idbcache";
import { commitKitRecovery } from "../vault/kitflow";
import { completeSignup, type OnboardWire, signIn } from "../vault/onboardflow";
import { FIRST_EMAIL, FIRST_ORIGIN, FIRST_PASSWORD, firstCard, firstWrapKey, FirstWire, v2KeysJson } from "../vault/operatorfirst.web.testkit";
import { PinStore } from "../vault/pinstore";
import { markRestoreStop, resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { recordSelfIdentityPub } from "../vault/selfidentity";
import type { VaultStore } from "../vault/store";
import { App } from "./App";
import { FORKED_COPY_OPEN, FORKED_COPY_READ_OPERATOR, IDENTITY_FAULT, KIT_RECOVERY_STORED_UNCHECKED, OFFLINE_TRY_SERVER, OPERATOR_KIT_RESET_NOT_ON_WEB, OPERATOR_NOT_ON_WEB, SIGN_IN, SIGN_IN_FORGOT } from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext, type WebContext } from "./opensession";
import { markAt, webStorage } from "./restorestop.testkit";
import { loadSession, makeClient, REVOKE_UNCONFIRMED, revokeSessionBestEffort, saveSession, type Session, SESSION_STORAGE_KEY } from "./session";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL } from "./SignOutLink";
import { Welcome } from "./Welcome";

/*
 * The web never holds the operator account: the account the card this browser stores for the origin names as the
 * operator. This file stores such a card at each point where a road waits, before each place where that account's keys
 * are opened or where a request speaks as it, and checks what the road does from then on.
 *
 * The places (the effects):
 *  - the unlock card's opening of the account: the server's keys taken, and the vault opened from this browser's copy
 *    when the server's wrap does not open (the copy's own wrap opened first);
 *  - the opening of a copy stopped after a jump of the server's counter, from its own card and from the sign-in form's
 *    way into it;
 *  - the kit recovery's check: the account key opened with the kit, the identity seed with it, and the account then
 *    weighed and handed on to the new master password's form;
 *  - the kit recovery's commit, as it is sent;
 *  - the sign-in's opening of the account after the login, and of this browser's copy of that account;
 *  - an open session's event socket, as it is opened.
 *
 * The points where a road waits before them: each request's answer, each derivation of a key, and each read of the card
 * chain the transport makes for a request (in front of a request that carries a credential, after a read of the chain
 * that got no answer or after another tab of this browser changed the stored card), and the road's own read of the chain.
 * At each point another tab of this browser stores card 1, which names alice (the account the road is for); at the
 * transport's reads this tab's own read stores it. The genesis of the account is version 2, then version 3.
 *
 * In every such cell: nothing of that account is opened after the store (no open of its keys, of its account key with
 * the kit, and no decryption under a label of its own keys); nothing is sent after it but a read of the card chain (which
 * carries no credential and speaks as no account) and the one end of a session the road holds; the road ends in its own
 * form for that account, which says the operator line once and no other fault's words; and every key derived on the
 * road, and every account opened on it, is wiped. Each cell has its control: the card stored names bob again, and the
 * road goes on as it always did. For a genesis of version 3 that is the vault opened; this web reads only version 3, so
 * for version 2 it is the road's end in the identity fault's words (the kit's recovery: the recovery stored and said to
 * be unchecked), as before this change. The cells of that account at version 2 show that its own form comes first.
 *
 * Cells that do not occur, and why:
 *  - The stopped copy's two ways in send nothing and read no chain (the stop asks the server nothing): their only wait
 *    before the open is the typed password's derivation.
 *  - The unlock derives nothing before the keys' read, and the sign-in nothing before the prelogin's answer.
 *  - The kit's check carries no genesis (the genesis is weighed at the commit's opening): its cells run under both
 *    versions all the same.
 *  - An open session's event socket opens nothing and reads no genesis: its cells run once.
 *  - The read of this browser's copy at a sign-in, and the derivation for the copy's own wrap, at version 2: the
 *    sign-in's opening of the account it signed in to is the identity fault there, so the road ends before the copy is
 *    read. They run at version 3. So does the account ID's derivation inside that opening: a version-2 genesis is
 *    refused before it.
 *  - For an address this browser does not bind to an account, nothing names the account before the kit's check answers:
 *    its prelogin and its check go (the transport refuses them as that account's only where this browser binds the
 *    address), and the answer's account is refused then, before anything of it is opened. Those cells say so. The same
 *    holds for a sign-in's login: its cells here are for an address this browser binds, as the refusal before anything is
 *    derived is.
 *
 * Also here: the two refusals of an address this browser binds to that account (the sign-in form and the kit's first
 * screen), and the five races found before this change, each as it was found. Then an open session in App after another
 * tab stored such a card, which ends at this tab's next request: the keys App held wiped, the event socket closed, and
 * the session's one end, by its own refresh token, with nothing renewed (with an expired access token too); a read-only
 * copy of that account in App (a fork, a copy stopped after a jump of the server's counter), which closes at the same
 * read with nothing sent; the two sign-outs that end such a session, a stopped copy's own Sign out and another tab's
 * sign-out in a tab that holds its own pair, each by the session's one end by its own refresh token, with no logout and
 * nothing renewed (with an expired access token too); a stopped copy's own Sign out decided before this browser stored
 * the card, where the transport's own read of the chain in front of its logout stores it, with the same one end in place
 * of the logout, and, where the access token has expired, the card stored while the logout's renewal or the first logout
 * is on its way, with that one end in place of the request the read was made for, by the pair live then (the same
 * sign-outs also through the product's own client and context, with and without this browser's copy); every send of
 * two tabs over the same storage after the store, the logout included, whose one end goes in its place; and the
 * registration's opening of the account it made, which opens nothing of that account once such a card is stored.
 *
 * The cards, the account keys and the genesis frames are the operator refusal's own test material
 * (vault/operatorfirst.web.testkit.ts, crypto/accountf3rig.testkit.ts), drawn over the real card, the real IndexedDB copy,
 * the real transport and a server double.
 */

/**
 * What a road did, as the product's own functions see it: each key derived (to see it wiped), each master key, each open
 * of an account's keys (openAccount) and each account it opened, each open of an account key with a kit (openUvk), each
 * decryption by its label, and each end of a flow's session and of the card.
 */
const seen = vi.hoisted(() => ({
  derived: [] as Uint8Array[],
  masterKeys: 0,
  opened: [] as string[],
  openedAccounts: [] as unknown[],
  kitOpened: 0,
  decrypted: [] as string[],
  log: [] as string[],
}));

/** Steps run once, each at the [nth] next reach of its point: a derivation, the account's own open, the read of this browser's copy. */
const steps = vi.hoisted(() => {
  const list: { point: string; nth: number; step: () => Promise<void> }[] = [];
  return {
    list,
    async reach(point: string): Promise<void> {
      const due = list.filter((s) => s.point === point && --s.nth === 0);
      for (const s of due) {
        list.splice(list.indexOf(s), 1);
        await s.step();
      }
    },
  };
});

vi.mock("../crypto/keys", async (real) => {
  const r = await real<typeof import("../crypto/keys")>();
  return {
    ...r,
    masterKey: (...a: Parameters<typeof r.masterKey>) => {
      seen.masterKeys += 1;
      const k = r.masterKey(...a);
      seen.derived.push(k);
      return k;
    },
    authSignKeypair: async (...a: Parameters<typeof r.authSignKeypair>) => {
      const k = await r.authSignKeypair(...a);
      seen.derived.push(k.privateKey);
      return k;
    },
    wrapKey: async (...a: Parameters<typeof r.wrapKey>) => {
      await steps.reach("wrap key");
      const k = await r.wrapKey(...a);
      seen.derived.push(k);
      return k;
    },
  };
});
vi.mock("../crypto/hkdf", async (real) => {
  const r = await real<typeof import("../crypto/hkdf")>();
  return {
    ...r,
    hkdfSha256: async (...a: Parameters<typeof r.hkdfSha256>) => {
      const info = new TextDecoder().decode(a[2]);
      const kit = info === "andvari/v2|recovery-sign" ? "kit sign key" : info === "andvari/v1/recovery-wrap" ? "kit wrap key" : null;
      if (kit !== null) await steps.reach(kit);
      const k = await r.hkdfSha256(...a);
      if (kit !== null) seen.derived.push(k);
      return k;
    },
  };
});
vi.mock("../crypto/envelope", async (real) => {
  const r = await real<typeof import("../crypto/envelope")>();
  const hex = (b: Uint8Array): string => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
  return {
    ...r,
    open: (...a: Parameters<typeof r.open>) => {
      seen.decrypted.push(hex(a[2]));
      return r.open(...a);
    },
    openKey: (...a: Parameters<typeof r.openKey>) => {
      seen.decrypted.push(hex(a[2]));
      return r.openKey(...a);
    },
  };
});
vi.mock("../crypto/identityf3", async (real) => {
  const r = await real<typeof import("../crypto/identityf3")>();
  return {
    ...r,
    AccountKem: Object.freeze({
      ...r.AccountKem,
      fromIdentitySeed: async (seed: Uint8Array) => {
        const pair = await r.AccountKem.fromIdentitySeed(seed);
        await steps.reach("account open");
        return pair;
      },
    }),
    IdentityF3: Object.freeze({
      ...r.IdentityF3,
      compute: async (...a: Parameters<typeof r.IdentityF3.compute>) => {
        const f3 = await r.IdentityF3.compute(...a);
        await steps.reach("account id");
        return f3;
      },
    }),
  };
});
vi.mock("../crypto/member-recovery", async (real) => {
  const r = await real<typeof import("../crypto/member-recovery")>();
  return {
    ...r,
    recoverySignKeypair: async (...a: Parameters<typeof r.recoverySignKeypair>) => {
      const k = await r.recoverySignKeypair(...a);
      seen.derived.push(k.privateKey);
      return k;
    },
    openUvk: async (...a: Parameters<typeof r.openUvk>) => {
      seen.kitOpened += 1;
      const uvk = await r.openUvk(...a);
      seen.derived.push(uvk);
      return uvk;
    },
    generate: async (...a: Parameters<typeof r.generate>) => {
      await steps.reach("new kit");
      const piece = await r.generate(...a);
      seen.derived.push(piece.recoverySecret);
      return piece;
    },
  };
});
vi.mock("../vault/accountopen", async (real) => {
  const r = await real<typeof import("../vault/accountopen")>();
  return {
    ...r,
    openAccount: async (...a: Parameters<typeof r.openAccount>) => {
      seen.opened.push(a[0]);
      const o = await r.openAccount(...a);
      if (o.kind === "opened") seen.openedAccounts.push(o.account);
      return o;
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
/** Every context made for a tab of this browser, in order: App's own is the one its mount makes. */
const contexts = vi.hoisted(() => [] as import("./opensession").WebContext[]);
/** Every store a vault's entry opened, in order: App's own is the last one its unlock opened, to see it closed. */
const entered = vi.hoisted(() => [] as import("../vault/store").VaultStore[]);
vi.mock("./opensession", async (real) => {
  const r = await real<typeof import("./opensession")>();
  return {
    ...r,
    createWebContext: (...a: Parameters<typeof r.createWebContext>) => {
      const ctx = r.createWebContext(...a);
      contexts.push(ctx);
      return ctx;
    },
    enterVault: async (...a: Parameters<typeof r.enterVault>) => {
      const got = await r.enterVault(...a);
      entered.push(got.store);
      return got;
    },
    copyAtUnlock: async (...a: Parameters<typeof r.copyAtUnlock>) => {
      const copy = await r.copyAtUnlock(...a);
      await steps.reach("held copy");
      return copy;
    },
  };
});

const INSTANCE = `GET ${FIRST_ORIGIN}/api/v1/instance`;
const KEYS = `GET ${FIRST_ORIGIN}/api/v1/account/keys`;
const PRELOGIN = `POST ${FIRST_ORIGIN}/api/v1/auth/prelogin`;
const LOGIN = `POST ${FIRST_ORIGIN}/api/v1/auth/login`;
const VERIFY = `POST ${FIRST_ORIGIN}/api/v1/recovery/self/verify`;
const COMMIT = `POST ${FIRST_ORIGIN}/api/v1/recovery/self/commit`;
const END_SESSION = `POST ${FIRST_ORIGIN}/api/v1/auth/end-session`;
const EVENTS_TICKET = `POST ${FIRST_ORIGIN}/api/v1/events/ticket`;
const POLICY = `GET ${FIRST_ORIGIN}/api/v1/client-policy`;
const LOGOUT = `POST ${FIRST_ORIGIN}/api/v1/auth/logout`;
const REFRESH = `POST ${FIRST_ORIGIN}/api/v1/auth/refresh`;
/** The server's rules App reads at its start. */
const RULES = {
  minVersion: {}, kdfParams: { ...DEFAULT_KDF_PARAMS }, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed: true, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
  attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
};
/** A step's answer that drops its request, as a network that gives none. */
const NO_ANSWER = "no answer";
const noAnswer = async (): Promise<typeof NO_ANSWER> => NO_ANSWER;
/** A ticket as the server mints it: 32 bytes, base64url. */
const TICKET = "BQUF".repeat(10) + "BQU";
/** The event socket's ticket the server mints for a session, and the opening of that socket with it. */
const SOCKET_TICKET = "BgYG".repeat(10) + "BgY";
const SOCKET = `GET ${FIRST_ORIGIN.replace(/^http/, "ws")}/api/v1/events?ticket=${SOCKET_TICKET}`;
/** The new master password typed at the kit recovery. */
const NEW_PASSWORD = "a new Password 9 for alice";
/** The server's rules App reads, with which the first screen offers the kit recovery. */
const KIT_POLICY = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: { ...DEFAULT_KDF_PARAMS } } as never;

type Step = () => Promise<void | typeof NO_ANSWER>;

/**
 * The server double: every request the web client makes, each event socket it opens, the refresh token each end of a
 * session carries, the pair each session answer handed out, the cards it serves, alice's account keys (the keys' read,
 * the prelogin's salt, the login's answer), the kit's piece it holds for her, and the genesis a commit's answer carries.
 * A step runs once at the [nth] next request of its route, before the answer; its NO_ANSWER drops that request.
 * Also each request's bearer token and body, each event socket closed, and, where the held pair's access token has
 * expired, the logout it carries refused and the renewal by its refresh token answered with a new pair (each token of
 * it kept, to see where it goes).
 */
class Server {
  readonly requests: string[] = [];
  readonly sent: { readonly request: string; readonly bearer: string | null; readonly body: string }[] = [];
  readonly sockets: string[] = [];
  readonly socketsClosed: string[] = [];
  readonly ended: string[] = [];
  readonly pairs: { accessToken: string; refreshToken: string }[] = [];
  served: Uint8Array[] = [];
  keys: { [k: string]: Json } | null = null;
  kit: { wrapped: string; uvk: Uint8Array } | null = null;
  genesis: 2 | 3 = 3;
  expired = false;
  readonly renewedTokens: string[] = [];
  private readonly steps: { request: string; nth: number; step: Step }[] = [];
  on(request: string, nth: number, step: Step): void {
    this.steps.push({ request, nth, step });
  }
  install(): void {
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      const request = `${init?.method ?? "GET"} ${url}`;
      this.requests.push(request);
      const bearer = new Headers(init?.headers).get("Authorization");
      this.sent.push({ request, bearer, body: typeof init?.body === "string" ? init.body : "" });
      const body = (typeof init?.body === "string" ? JSON.parse(init.body) : {}) as { [k: string]: Json };
      if (request === END_SESSION) this.ended.push(String(body.refreshToken));
      const due = this.steps.filter((s) => s.request === request && --s.nth === 0);
      for (const s of due) {
        this.steps.splice(this.steps.indexOf(s), 1);
        if ((await s.step()) === NO_ANSWER) throw new TypeError("Failed to fetch");
      }
      const json = (b: unknown) => new Response(JSON.stringify(b), { status: 200, headers: { "Content-Type": "application/json" } });
      if (request === INSTANCE) return json({ cards: this.served.map(b64), rotations: [] });
      if (request === KEYS && this.keys !== null) return json(this.keys);
      if (request === PRELOGIN) return json({ kdfSalt: this.keys?.kdfSalt ?? toB64(salt), kdfParams: { ...DEFAULT_KDF_PARAMS }, nonce: toB64(randomBytes(32)), expiresAt: 4_102_444_800_000 });
      if (request === LOGIN && this.keys !== null) return json(this.session(this.keys, null));
      if (request === VERIFY && this.kit !== null) {
        return json({ recoveryTicket: TICKET, userId: USER, recoveryWrappedUvk: this.kit.wrapped, encryptedIdentitySeed: toB64(seal(this.kit.uvk, alice.seed.slice(), adIdkey(USER))), identityPub: alice.identityB64 });
      }
      if (request === EVENTS_TICKET) return json({ ticket: SOCKET_TICKET });
      if (request === POLICY) return json({ ...RULES, serverTime: Date.now() });
      if (request === LOGOUT && this.expired && bearer === `Bearer ${HELD_PAIR.accessToken}`) return new Response(null, { status: 401 });
      if (request === REFRESH && this.expired && body.refreshToken === HELD_PAIR.refreshToken) {
        const pair = { accessToken: toB64(randomBytes(32)), refreshToken: toB64(randomBytes(32)) };
        this.renewedTokens.push(pair.accessToken, pair.refreshToken);
        return json(pair);
      }
      if (request === COMMIT && this.kit !== null) {
        const vk = randomBytes(32);
        const accountKeys: Json = {
          kdfSalt: body.newKdfSalt!, kdfParams: body.newKdfParams!, wrappedUvk: body.newWrappedUvk!, encryptedIdentitySeed: toB64(seal(this.kit.uvk, alice.seed.slice(), adIdkey(USER))),
          identityPub: alice.identityB64, recoveryConfirmed: false, personalWrap: { vaultId: PERSONAL_VAULT, wrappedVk: toB64(seal(this.kit.uvk, vk, adVkPersonal(PERSONAL_VAULT, USER))) },
          genesis: honestGenesisB64(alice, this.genesis),
        };
        return json(this.session(accountKeys, "p0000000-0000-4000-8000-000000000002"));
      }
      return json({});
    });
    const sockets = this.sockets;
    const closed = this.socketsClosed;
    vi.stubGlobal(
      "WebSocket",
      class {
        private readonly opened: string;
        constructor(url: string) {
          this.opened = `GET ${url}`;
          sockets.push(this.opened);
        }
        send(): void {}
        close(): void {
          closed.push(this.opened);
        }
      },
    );
  }
  private session(accountKeys: Json, recoveryPieceId: string | null): Json {
    const pair = { accessToken: toB64(randomBytes(32)), refreshToken: toB64(randomBytes(32)) };
    this.pairs.push(pair);
    return { userId: USER, deviceId: "d0000000-0000-4000-8000-000000000001", ...pair, accountKeys, role: "member", totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId };
  }
}

let alice: RigAccount;
let bob: RigAccount;
/** The salt of alice's master password, and its wrap key; the salt of an earlier one this browser's copy holds, and its wrap key. */
let salt: Uint8Array;
let wk: Uint8Array;
let salt2: Uint8Array;
let wk2: Uint8Array;
let server: Server;
let drawn: Drawn[] = [];
let stores: VaultStore[] = [];
/** This browser's storage of the origin's pin, which the context of each of its tabs reads. */
let pinStorage = memoryStorage();
/** The server's first card, which names bob as the operator. */
let card0: Uint8Array;
/** The labels of alice's own keys, as the decryptions under them are counted. */
let labels: Map<string, string>;

const hex = (b: Uint8Array): string => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");

beforeAll(async () => {
  await initSodium();
  [alice, bob] = f3Accounts() as [RigAccount, RigAccount];
  salt = randomBytes(16);
  wk = await firstWrapKey(salt);
  salt2 = randomBytes(16);
  wk2 = await firstWrapKey(salt2);
  labels = new Map([
    [hex(adUvk(USER)), "the account key"],
    [hex(adIdkey(USER)), "the identity seed"],
    [hex(adRecovery(USER)), "the account key's copy for the kit"],
    [hex(adVkPersonal(PERSONAL_VAULT, USER)), "the personal vault's key"],
  ]);
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  server = new Server();
  server.install();
  seen.derived.length = 0;
  seen.masterKeys = 0;
  seen.opened.length = 0;
  seen.openedAccounts.length = 0;
  seen.kitOpened = 0;
  seen.decrypted.length = 0;
  seen.log.length = 0;
  steps.list.length = 0;
  contexts.length = 0;
  entered.length = 0;
  mark = null;
  roadFrom = { derived: 0, accounts: 0 };
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  for (const s of stores) s.close();
  stores = [];
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

/** Who the card stored on the road names: alice, the account the road is for (the cell), or bob again (its control). */
type Who = "the account" | "someone else";
const WHO: readonly Who[] = ["the account", "someone else"];
const VERSIONS = [2, 3] as const;
type Version = (typeof VERSIONS)[number];
const named = (who: Who): string => (who === "the account" ? "a card naming the account" : "the control, a card naming someone else");

/** Card [seq] after [prev], signed by bob (the operator before it): naming alice (account USER), or bob again. */
const nextCard = (seq: number, prev: Uint8Array, who: Who): Uint8Array => (who === "the account" ? firstCard(bob, seq, prev, alice, USER) : firstCard(bob, seq, prev, bob, OTHER_USER));

/** The origin pinned through the Trust Gate at card 0, which names bob; with [stored], card 1 stored since, naming [stored]. */
async function pinnedContext(stored: Who | null = null): Promise<WebContext> {
  card0 = firstCard(bob, 0, null, bob, OTHER_USER);
  server.served = [card0];
  pinStorage = memoryStorage();
  const ctx = createWebContext(new ApiClient(FIRST_ORIGIN), FIRST_ORIGIN, pinStorage, null);
  const g = await ctx.pins.begin(FIRST_ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
  ctx.pins.confirmTrustGate(g.ticket);
  if (stored !== null) {
    server.served = [card0, nextCard(1, card0, stored)];
    expect((await ctx.pins.refresh(FIRST_ORIGIN)).kind, "the fixture: card 1 stored").toBe("ok");
  }
  server.requests.length = 0;
  return ctx;
}

/** The operator the card this browser stored for the origin names. */
function storedOperator(ctx: WebContext): string | null {
  const st = ctx.pins.state(FIRST_ORIGIN);
  return st.kind === "pinned" || st.kind === "forked" ? st.pin.operator : null;
}

/** This browser's own record binds alice's address to her account (as an earlier unlock here wrote it). */
const bindTheAddress = (): void => recordSelfIdentityPub(USER, { identityPub: alice.identityPub } as unknown as Account, FIRST_EMAIL);

/** The pair a held session keeps. */
const HELD_PAIR = { accessToken: "a", refreshToken: "r" };

/** The session App keeps after a reload, with this browser's copy of the account on and its pair held. */
function keptSession(ctx: WebContext): Session {
  localStorage.setItem(`andvari.cacheOptIn.${USER}`, "1");
  saveSession({ baseUrl: FIRST_ORIGIN, userId: USER, personalVaultId: PERSONAL_VAULT, email: FIRST_EMAIL, tokens: { ...HELD_PAIR } });
  ctx.client.setTokens({ ...HELD_PAIR });
  ctx.client.boundUserId = USER; // as makeClient binds it to the session it was built for
  return loadSession()!;
}

/** Alice's account keys, with her honest genesis of [version], as the server serves them. */
const aliceKeysJson = (version: Version): { [k: string]: Json } => ({ ...v2KeysJson(alice, salt, wk), genesis: honestGenesisB64(alice, version) });

/** The same account's keys under an earlier master password's salt, as this browser's copy holds them: the same account key, another wrap. */
function heldCopyOf(keys: { [k: string]: Json }): AccountKeysV2 {
  const uvk = open(wk, fromB64(keys.wrappedUvk as string), adUvk(USER));
  try {
    return decodeAccountKeys({ ...keys, kdfSalt: toB64(salt2), wrappedUvk: toB64(seal(wk2, uvk, adUvk(USER))) });
  } finally {
    uvk.fill(0);
  }
}

/** This browser's copy of alice's account ([keys] and a cursor; it synced before), and its stop after a jump of the server's counter in both its marks, or none. */
async function copyHere(keys: AccountKeysV2, stop: "none" | "both marks"): Promise<void> {
  localStorage.setItem(`andvari.cacheOptIn.${USER}`, "1");
  const cache = await openVaultCache(USER);
  expect(await cache.setAccountKeysV2(keys), "the fixture: the copy holds the keys").toBe(true);
  await cache.setCursor(10);
  await cache.applyPull((b) => b.setLastSyncAt(1_763_164_800_000));
  if (stop === "both marks") expect(await cache.setRestoreStop(markAt(10))).toBe(true);
  cache.close();
  if (stop !== "none") markRestoreStop(USER, markAt(10));
}

/** The kit the server holds for alice (made by the product's own maker): its secret, which the kit's screen takes. */
async function kitHere(): Promise<Uint8Array> {
  const real = await vi.importActual<typeof import("../crypto/member-recovery")>("../crypto/member-recovery");
  const uvk = randomBytes(32);
  const piece = await real.generate(USER, uvk);
  server.kit = { wrapped: piece.recoveryWrappedUvk, uvk };
  return piece.recoverySecret;
}

type Card = { readonly page: HTMLElement; readonly forgot: (string | undefined)[]; ready: () => number };

/** The card App draws in [mode], and what it hands App: each vault it opens, and each end of the card with its notice. */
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
  await vi.waitFor(() => expect(d.page.querySelector("form, [role=alert]") ?? buttonsNamed(d.page, SIGN_IN)[0] ?? buttonsNamed(d.page, SIGN_OUT_LABEL)[0] ?? null).not.toBeNull(), { timeout: 10_000, interval: 10 });
  await settle(10);
  return { page: d.page, forgot, ready: () => ready };
}

/** Until the page is quiet: what a road ends with in the background (the end of a session) has left. */
async function quiet(): Promise<void> {
  await settle(30);
  await new Promise((r) => setTimeout(r, 250));
  await settle(30);
}

/**
 * Types the password into the form of the button named [button], runs [before] between the typing and the press, presses
 * it, and waits for the act's end: the card left, a vault opened, a line in an error place, or that form gone.
 */
async function pressWith(card: Card, button: string, before?: () => void | Promise<void>): Promise<HTMLFormElement> {
  const [b] = buttonsNamed(card.page, button);
  expect(b, `the fixture: the card offers "${button}"`).toBeDefined();
  const form = b!.closest("form") as HTMLFormElement;
  await type(form.querySelector('input[type="password"]') as HTMLInputElement, FIRST_PASSWORD);
  if (before !== undefined) await before();
  startRoad();
  await click(b!);
  await vi.waitFor(() => expect(card.forgot.length + card.ready() + errorsOn(card.page).length + (form.isConnected ? 0 : 1)).toBeGreaterThan(0), { timeout: 60_000, interval: 20 });
  await quiet();
  return form;
}

/** On the first screen: "Sign in", the address and the password in its form, [before], and the form's own "Sign in". */
async function signInWith(card: Card, before?: () => void | Promise<void>): Promise<HTMLFormElement> {
  await click(buttonsNamed(card.page, SIGN_IN)[0]!);
  const email = card.page.querySelector('input[type="email"]') as HTMLInputElement | null;
  expect(email, "the fixture: the sign-in form").not.toBeNull();
  await type(email!, FIRST_EMAIL);
  return pressWith(card, SIGN_IN, before);
}

/** On the first screen: the kit recovery's form, the kit and the address typed, and its first Continue: the screen that asks to go on. */
async function toTheKitsCheck(card: Card, secret: Uint8Array): Promise<void> {
  startRoad();
  await click(buttonsNamed(card.page, SIGN_IN)[0]!);
  await click(buttonsNamed(card.page, SIGN_IN_FORGOT)[0]!);
  await type(card.page.querySelector("textarea") as unknown as HTMLInputElement, kitDisplayForm(secret));
  await type(card.page.querySelector('input[type="email"]') as HTMLInputElement, FIRST_EMAIL);
  await click(buttonsNamed(card.page, "Continue")[0]!);
  await settle(10);
  expect(buttonsNamed(card.page, "Continue"), "the fixture: the kit's screen that asks to go on").toHaveLength(1);
}

/** Its Continue: the kit is checked; waits for the new password's form or a line in the kit's error place. */
async function checkTheKit(card: Card): Promise<void> {
  await click(buttonsNamed(card.page, "Continue")[0]!);
  await vi.waitFor(() => expect(card.page.querySelectorAll('input[type="password"]').length + errorsOn(card.page).length).toBeGreaterThan(0), { timeout: 60_000, interval: 20 });
  await quiet();
}

/** The new master password typed twice and set; waits for the commit's end, when that form has gone. */
async function setTheNewPassword(card: Card): Promise<void> {
  const [pw, again] = [...card.page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
  await type(pw!, NEW_PASSWORD);
  await type(again!, NEW_PASSWORD);
  await click(buttonsNamed(card.page, "Set the new master password")[0]!);
  await vi.waitFor(() => expect(card.page.querySelectorAll('input[type="password"]'), "the new password's form gone").toHaveLength(0), { timeout: 120_000, interval: 20 });
  await quiet();
}

const textOf = (e: Element): string => (e.textContent ?? "").trim();
const has = (page: HTMLElement, text: string): boolean => (page.textContent ?? "").includes(text);
/** The lines in the error places under [root]. */
const errorsOn = (root: ParentNode): string[] => [...root.querySelectorAll(".msg.err")].map(textOf);
/** How many times [page] says the operator line. */
const operatorLines = (page: HTMLElement): number => (page.textContent ?? "").split(OPERATOR_NOT_ON_WEB).length - 1;
/** What an unlock or copy card offers: its password fields, its Unlock and its copy's open. */
const shows = (page: HTMLElement) => ({
  fields: page.querySelectorAll('input[type="password"]').length,
  unlock: buttonsNamed(page, "Unlock").length,
  open: buttonsNamed(page, FORKED_COPY_OPEN).length,
});

// ---- The store, and what came after it ----

type Mark = { readonly requests: number; readonly sent: number; readonly opened: number; readonly kitOpened: number; readonly decrypted: number; readonly masterKeys: number };
/** Where the counts stood when the card was stored on the road. */
let mark: Mark | null = null;
function markNow(): void {
  mark = { requests: server.requests.length, sent: server.sent.length, opened: seen.opened.length, kitOpened: seen.kitOpened, decrypted: seen.decrypted.length, masterKeys: seen.masterKeys };
}
function theMark(): Mark {
  expect(mark, "the fixture: the card was stored on the road").not.toBeNull();
  return mark!;
}

/** Another tab of this browser stores [cards]: its own read of the chain, verified against the pin stored here. */
async function anotherTabStores(cards: Uint8Array[]): Promise<void> {
  server.served = cards;
  const other = new PinStore(pinStorage, async () => ({ cards: cards.map(b64), rotations: [] }), null);
  expect((await other.refresh(FIRST_ORIGIN)).kind, "the fixture: another tab's refresh").toBe("ok");
}

/** The cell's store: another tab stores card 1, naming [who]; then the mark. */
const storeCardOne =
  (who: Who) =>
  async (): Promise<void> => {
    await anotherTabStores([card0, nextCard(1, card0, who)]);
    markNow();
  };

/** This tab's own read of the chain stores card 1, naming [who]: the server serves it from this read on, and the mark is taken as the read is answered. */
const servedAtThisRead =
  (who: Who) =>
  async (): Promise<void> => {
    server.served = [card0, nextCard(1, card0, who)];
    markNow();
  };

/**
 * Another tab stores card 1, which names bob again (nothing changes for alice), so that this tab reads the chain in front
 * of its next request that carries a credential; by that read the server serves card 2, naming [who], and this tab's
 * read stores it: the mark is taken as that read is answered.
 */
const cardTwoAtTheNextRead =
  (who: Who) =>
  async (): Promise<void> => {
    const one = nextCard(1, card0, "someone else");
    await anotherTabStores([card0, one]);
    server.on(INSTANCE, 1, async () => {
      server.served = [card0, one, nextCard(2, one, who)];
      markNow();
    });
  };

/** Runs [step] once, at the [nth] next reach of [point]. */
const onStep = (point: string, nth: number, step: () => Promise<void>): void => {
  steps.list.push({ point, nth, step });
};

/** A read of the chain in this page load that gets no answer: from then on this tab's transport reads it again in front of a request that carries a credential. */
async function aReadGetsNoAnswer(ctx: WebContext): Promise<void> {
  server.on(INSTANCE, 1, noAnswer);
  expect((await ctx.pins.refresh(FIRST_ORIGIN)).kind, "the fixture: the lost read").toBe("unreachable");
  expect(ctx.pins.checkedHere(FIRST_ORIGIN), "the fixture: not checked here any more").toBe(false);
}

/** After the store: the requests (the card chain's reads apart), the opens of the account's keys and with the kit, and the decryptions under its own labels. */
function afterTheStore() {
  const m = theMark();
  const after = server.requests.slice(m.requests);
  return {
    speaking: after.filter((r) => r !== INSTANCE),
    opened: seen.opened.slice(m.opened),
    kitOpened: seen.kitOpened - m.kitOpened,
    decrypted: seen.decrypted.slice(m.decrypted).flatMap((h) => labels.get(h) ?? []),
  };
}

/** Nothing of the account opened after the store, and nothing sent after it but [ends] (the one end of a session the road holds) and the chain's reads. */
function nothingAfterTheStore(ends: readonly string[]): void {
  const a = afterTheStore();
  expect(a.opened, "opens of the account's keys after the store").toEqual([]);
  expect(a.kitOpened, "opens of the account key with the kit after the store").toBe(0);
  expect(a.decrypted, "decryptions under the account's own labels after the store").toEqual([]);
  expect(a.speaking, "requests after the store, the card chain's reads apart").toEqual(ends);
}

/** Where the road began: what was derived and opened before it is the fixture's (a kit made for the server double), not the road's. */
let roadFrom = { derived: 0, accounts: 0 };
function startRoad(): void {
  roadFrom = { derived: seen.derived.length, accounts: seen.openedAccounts.length };
}

/** Every key derived on the road wiped, and every account opened on it. */
function everythingWiped(): void {
  expect(seen.derived.slice(roadFrom.derived).filter((k) => k.some((x) => x !== 0)).length, "keys derived on the road and not wiped").toBe(0);
  const live = (seen.openedAccounts.slice(roadFrom.accounts) as OpenedAccount[]).filter((a) => a.uvk.some((x) => x !== 0) || a.identity.privateKey.some((x) => x !== 0) || a.signing.privateKey.some((x) => x !== 0));
  expect(live.length, "accounts opened on the road and not wiped").toBe(0);
}

/** A point where a road waits: what [set] puts in place before the press (a step there that stores the card), and the one end of a session the road then sends. */
interface Point {
  readonly at: string;
  readonly set: (who: Who, ctx: WebContext) => void | Promise<void>;
  readonly ends?: readonly string[];
}

// ---- The unlock card ----

const UNLOCK_POINTS: readonly Point[] = [
  { at: "the unlock's own read of the card chain", set: (who) => server.on(INSTANCE, 1, storeCardOne(who)) },
  {
    at: "the transport's own read of the chain in front of the keys' read, after the unlock's read got no answer",
    set: (who) => {
      server.on(INSTANCE, 1, noAnswer);
      server.on(INSTANCE, 2, servedAtThisRead(who));
    },
  },
  { at: "the keys' read", set: (who) => server.on(KEYS, 1, storeCardOne(who)) },
];

/** The unlock card's own form for the account: the card left with the operator line, its held session ended once by its own token, and nothing else said. */
function refusedAsTheUnlockCardRefuses(card: Card, ctx: WebContext): void {
  nothingAfterTheStore([END_SESSION]);
  expect(card.forgot, "the card's ends").toEqual([OPERATOR_NOT_ON_WEB]);
  expect(seen.log, "the ends, in order").toEqual(["end of the unlock flow's session", "the card's end with the operator line"]);
  expect(server.ended, "the held session ended once, by its own token").toEqual([HELD_PAIR.refreshToken]);
  expect(errorsOn(card.page), "another fault's words on the card").toEqual([]);
  expect(has(card.page, IDENTITY_FAULT), "the identity fault's line").toBe(false);
  expect(card.ready(), "vaults handed to App").toBe(0);
  expect(ctx.client.getTokens(), "the held pair, in this tab").toBeNull();
  everythingWiped();
}

/**
 * The road went on as it always did, the card not left and no operator line: an account of genesis version 3 opens and
 * its vault is handed to App; a version-2 genesis is one this web does not open (it reads only version 3), so that road
 * ends as it always did, in the identity fault's words.
 */
function asAlways(card: Card, version: Version): void {
  expect(card.forgot, "the card's ends").toEqual([]);
  expect(has(card.page, OPERATOR_NOT_ON_WEB), "the operator line").toBe(false);
  if (version === 3) {
    expect(card.ready(), "the vault handed to App").toBe(1);
    return;
  }
  expect(card.ready(), "vaults handed to App").toBe(0);
  // In an error place (on a stopped copy's card, beside the stop's own block).
  expect(errorsOn(card.page), "the identity fault's line, as always for a version-2 genesis").toContain(IDENTITY_FAULT);
}

describe.each(VERSIONS)("the unlock card with its pair, the server's keys taken (genesis version %i)", (version) => {
  const points: readonly Point[] = [...UNLOCK_POINTS, { at: "the typed password's derivation", set: (who) => onStep("wrap key", 1, storeCardOne(who)) }];
  for (const p of points) {
    for (const who of WHO) {
      it(`stored at ${p.at}: ${named(who)}`, async () => {
        const ctx = await pinnedContext();
        const session = keptSession(ctx);
        const keys = aliceKeysJson(version);
        await copyHere(decodeAccountKeys(keys), "none");
        server.keys = keys;
        const card = await drawCard(ctx, { unlock: session });
        expect(shows(card.page), "the fixture: the unlock card of an account no stored card names").toEqual({ fields: 1, unlock: 1, open: 0 });
        await pressWith(card, "Unlock", () => p.set(who, ctx));
        theMark();
        if (who === "the account") refusedAsTheUnlockCardRefuses(card, ctx);
        else asAlways(card, version);
      }, 120_000);
    }
  }
});

describe.each(VERSIONS)("the unlock card with its pair, the vault opened from this browser's copy where the server's wrap does not open (genesis version %i)", (version) => {
  const points: readonly Point[] = [
    ...UNLOCK_POINTS,
    { at: "the derivation for this browser's own wrap", set: (who) => onStep("wrap key", 1, storeCardOne(who)) },
    { at: "the derivation for the server's wrap", set: (who) => onStep("wrap key", 2, storeCardOne(who)) },
  ];
  for (const p of points) {
    for (const who of WHO) {
      it(`stored at ${p.at}: ${named(who)}`, async () => {
        const ctx = await pinnedContext();
        const session = keptSession(ctx);
        const keys = aliceKeysJson(version);
        await copyHere(decodeAccountKeys(keys), "none");
        // The server serves a wrap of the account key that the typed password does not open, one this browser never held.
        server.keys = { ...keys, wrappedUvk: toB64(seal(randomBytes(32), randomBytes(32), adUvk(USER))) };
        const card = await drawCard(ctx, { unlock: session });
        expect(shows(card.page), "the fixture: the unlock card of an account no stored card names").toEqual({ fields: 1, unlock: 1, open: 0 });
        await pressWith(card, "Unlock", () => p.set(who, ctx));
        theMark();
        if (who === "the account") refusedAsTheUnlockCardRefuses(card, ctx);
        else asAlways(card, version);
      }, 120_000);
    }
  }
});

// ---- A copy stopped after a jump of the server's counter ----

describe.each(VERSIONS)("a copy stopped after a jump of the server's counter, its open (genesis version %i)", (version) => {
  for (const who of WHO) {
    it(`from its own card, stored at the typed password's derivation: ${named(who)}`, async () => {
      const ctx = await pinnedContext();
      const session = keptSession(ctx);
      await copyHere(decodeAccountKeys(aliceKeysJson(version)), "both marks");
      const card = await drawCard(ctx, { unlock: session });
      expect(shows(card.page), "the fixture: the stopped copy's card of an account no stored card names").toMatchObject({ fields: 1, open: 1 });
      const form = await pressWith(card, FORKED_COPY_OPEN, () => onStep("wrap key", 1, storeCardOne(who)));
      theMark();
      if (who === "someone else") return asAlways(card, version);
      nothingAfterTheStore([]);
      // The copy's own form for that account: the line in its error place, once; the field and the open gone; its Sign out kept.
      expect(errorsOn(form), "the copy's form's error place").toEqual([OPERATOR_NOT_ON_WEB]);
      expect(operatorLines(card.page), "the operator line, once").toBe(1);
      expect(has(card.page, IDENTITY_FAULT), "the identity fault's line").toBe(false);
      expect(shows(card.page), "the card then").toMatchObject({ fields: 0, open: 0 });
      expect(buttonsNamed(card.page, SIGN_OUT_LABEL), "the stopped copy's Sign out").toHaveLength(1);
      // Nothing ended: the stop keeps the pair until that copy's own sign-out.
      expect(card.forgot, "the card's ends").toEqual([]);
      expect(seen.log, "ends").toEqual([]);
      expect(ctx.client.getTokens(), "the held pair, in this tab").toEqual(HELD_PAIR);
      expect(loadSession()?.tokens, "the held pair, in the session record").toEqual(HELD_PAIR);
      expect(card.ready(), "vaults handed to App").toBe(0);
      everythingWiped();
    }, 120_000);

    it(`from the sign-in form's way into it, stored at the typed password's derivation: ${named(who)}`, async () => {
      const ctx = await pinnedContext();
      await copyHere(decodeAccountKeys(aliceKeysJson(version)), "both marks");
      bindTheAddress();
      const card = await drawCard(ctx, { fresh: true });
      const form = await signInWith(card, () => onStep("wrap key", 1, storeCardOne(who)));
      theMark();
      if (who === "someone else") return asAlways(card, version);
      nothingAfterTheStore([]);
      expect(errorsOn(form), "the sign-in form's error place").toEqual([OPERATOR_NOT_ON_WEB]);
      expect(operatorLines(card.page), "the operator line, once").toBe(1);
      expect(has(card.page, IDENTITY_FAULT), "the identity fault's line").toBe(false);
      expect(card.forgot, "no session was made here, so none is ended").toEqual([]);
      expect(seen.log, "ends").toEqual([]);
      expect(card.ready(), "vaults handed to App").toBe(0);
      everythingWiped();
    }, 120_000);
  }
});

// ---- The kit recovery ----

/** A point of the kit's check, and what is sent after the store for an address this browser does not bind (the account is learned from the check's answer). */
interface KitPoint extends Point {
  readonly unbound: readonly string[];
}

const KIT_CHECK_POINTS: readonly KitPoint[] = [
  { at: "the kit's own derivation, before anything is sent", set: (who) => onStep("kit sign key", 1, storeCardOne(who)), unbound: [PRELOGIN, VERIFY] },
  {
    at: "the transport's own read of the chain in front of the prelogin, after a read that got no answer",
    set: async (who, ctx) => {
      await aReadGetsNoAnswer(ctx);
      server.on(INSTANCE, 1, servedAtThisRead(who));
    },
    unbound: [PRELOGIN, VERIFY],
  },
  { at: "the prelogin's answer", set: (who) => server.on(PRELOGIN, 1, storeCardOne(who)), unbound: [VERIFY] },
  { at: "the transport's own read of the chain in front of the check (card 2 stored at it)", set: (who) => server.on(PRELOGIN, 1, cardTwoAtTheNextRead(who)), unbound: [VERIFY] },
  { at: "the check's answer", set: (who) => server.on(VERIFY, 1, storeCardOne(who)), unbound: [] },
  { at: "the derivation inside the account key's open with the kit", set: (who) => onStep("kit wrap key", 1, storeCardOne(who)), unbound: [] },
  // After the identity seed's open: the account is not weighed or handed on, and no new master password is asked for.
  { at: "the account ID's derivation from the kit's seed, after the seed's open", set: (who) => onStep("account id", 1, storeCardOne(who)), unbound: [] },
];

/** The kit's own form for that account: the kit's first form again, the line in its error place once, no new password asked for. */
function refusedAsTheKitRefuses(card: Card, line: string): void {
  expect(errorsOn(card.page), "the kit's error place").toEqual([line]);
  expect((card.page.textContent ?? "").split(line).length - 1, "the line, once").toBe(1);
  expect(card.page.querySelectorAll('input[type="password"]'), "a new master password asked for").toHaveLength(0);
  expect(card.page.querySelector("textarea"), "the kit's first form").not.toBeNull();
  expect(card.ready(), "vaults handed to App").toBe(0);
  everythingWiped();
}

describe.each(VERSIONS)("the first screen's kit recovery, the kit's check (genesis version %i)", (version) => {
  for (const bound of [true, false]) {
    for (const p of KIT_CHECK_POINTS) {
      for (const who of WHO) {
        it(`${bound ? "an address this browser binds to the account" : "an address this browser does not bind"}, stored at ${p.at}: ${named(who)}`, async () => {
          const ctx = await pinnedContext();
          if (bound) bindTheAddress();
          const secret = await kitHere();
          server.genesis = version;
          const card = await drawCard(ctx, { fresh: true }, KIT_POLICY);
          await toTheKitsCheck(card, secret);
          await p.set(who, ctx);
          await checkTheKit(card);
          theMark();
          if (who === "someone else") {
            expect(errorsOn(card.page), "lines in an error place").toEqual([]);
            expect(card.page.querySelectorAll('input[type="password"]'), "the new password's form").toHaveLength(2);
            return;
          }
          nothingAfterTheStore(bound ? [] : p.unbound);
          refusedAsTheKitRefuses(card, OPERATOR_NOT_ON_WEB);
        }, 120_000);
      }
    }
  }
});

const KIT_COMMIT_POINTS: readonly (Point & { readonly line: string })[] = [
  { at: "the new password's derivation", set: (who) => onStep("wrap key", 1, storeCardOne(who)), line: OPERATOR_NOT_ON_WEB },
  { at: "the new kit's making", set: (who) => onStep("new kit", 1, storeCardOne(who)), line: OPERATOR_NOT_ON_WEB },
  {
    at: "the transport's own read of the chain in front of the commit, after a read that got no answer",
    set: async (who, ctx) => {
      await aReadGetsNoAnswer(ctx);
      server.on(INSTANCE, 1, servedAtThisRead(who));
    },
    line: OPERATOR_NOT_ON_WEB,
  },
  // The commit left before the store: the password was reset and the kit replaced; what it made is not opened, and its
  // session is ended once, by its own token.
  { at: "the commit's answer", set: (who) => server.on(COMMIT, 1, storeCardOne(who)), ends: [END_SESSION], line: OPERATOR_KIT_RESET_NOT_ON_WEB },
];

describe.each(VERSIONS)("the first screen's kit recovery, the commit (genesis version %i of the answered keys)", (version) => {
  for (const p of KIT_COMMIT_POINTS) {
    for (const who of WHO) {
      it(`stored at ${p.at}: ${named(who)}`, async () => {
        const ctx = await pinnedContext();
        const secret = await kitHere();
        server.genesis = version;
        const card = await drawCard(ctx, { fresh: true }, KIT_POLICY);
        await toTheKitsCheck(card, secret);
        await checkTheKit(card);
        expect(card.page.querySelectorAll('input[type="password"]'), "the fixture: the new password's form").toHaveLength(2);
        await p.set(who, ctx);
        await setTheNewPassword(card);
        theMark();
        if (who === "someone else") {
          // As always: the commit is sent and the account is opened after it. A version-3 account opens; a version-2
          // genesis is one this web does not open, so the recovery is stored and said to be unchecked, with the new kit.
          expect(server.requests, "the commit sent").toContain(COMMIT);
          expect(seen.opened, "the account's opening after its commit").toContain(USER);
          expect(has(card.page, OPERATOR_NOT_ON_WEB) || has(card.page, OPERATOR_KIT_RESET_NOT_ON_WEB), "an operator line").toBe(false);
          expect(errorsOn(card.page), "lines in an error place").toEqual(version === 3 ? [] : [KIT_RECOVERY_STORED_UNCHECKED]);
          return;
        }
        nothingAfterTheStore(p.ends ?? []);
        expect(server.ended, "the session the commit made, ended once by its own token").toEqual(p.ends === undefined ? [] : [server.pairs[0]!.refreshToken]);
        refusedAsTheKitRefuses(card, p.line);
      }, 120_000);
    }
  }
});

// ---- The sign-in ----

const SIGN_IN_POINTS: readonly Point[] = [
  { at: "the sign-in's own read of the card chain", set: (who) => server.on(INSTANCE, 1, storeCardOne(who)) },
  {
    at: "the transport's own read of the chain in front of the prelogin, after the sign-in's read got no answer",
    set: (who) => {
      server.on(INSTANCE, 1, noAnswer);
      server.on(INSTANCE, 2, servedAtThisRead(who));
    },
  },
  { at: "the prelogin's answer", set: (who) => server.on(PRELOGIN, 1, storeCardOne(who)) },
  { at: "the typed password's derivation", set: (who) => onStep("wrap key", 1, storeCardOne(who)) },
  { at: "the transport's own read of the chain in front of the login (card 2 stored at it)", set: (who) => onStep("wrap key", 1, cardTwoAtTheNextRead(who)) },
  // The login left before the store: the session it made is ended once, by its own token.
  { at: "the login's answer", set: (who) => server.on(LOGIN, 1, storeCardOne(who)), ends: [END_SESSION] },
  { at: "the account's own opening (its ML-KEM key's derivation)", set: (who) => onStep("account open", 1, storeCardOne(who)), ends: [END_SESSION] },
];

/**
 * The account's own opening, at the account ID's derivation, before its personal vault's key is opened. At genesis
 * version 3 only: a version-2 genesis is refused before the account ID is derived (this web reads only version 3).
 */
const ACCOUNT_ID_POINT: Point = { at: "the account's own opening (its account ID's derivation, before the personal vault's key)", set: (who) => onStep("account id", 1, storeCardOne(who)), ends: [END_SESSION] };

/** The sign-in form's own form for that account: the line in its error place, once; the flow's own session ended where its login made one. */
function refusedAsTheSignInRefuses(card: Card, form: HTMLFormElement, ends: readonly string[]): void {
  nothingAfterTheStore(ends);
  expect(errorsOn(form), "the sign-in form's error place").toEqual([OPERATOR_NOT_ON_WEB]);
  expect(operatorLines(card.page), "the operator line, once").toBe(1);
  expect(has(card.page, IDENTITY_FAULT), "the identity fault's line").toBe(false);
  expect(card.forgot, "the card's ends").toEqual([]);
  expect(seen.log, "the ends").toEqual(["end of the sign_in flow's session"]);
  expect(server.ended, "the session the login made, ended once by its own token").toEqual(ends.length === 0 ? [] : [server.pairs[0]!.refreshToken]);
  expect(card.ready(), "vaults handed to App").toBe(0);
  everythingWiped();
}

describe.each(VERSIONS)("the sign-in on the first screen, for an address this browser binds to the account, its opening after the login (genesis version %i)", (version) => {
  const points: readonly Point[] = [...SIGN_IN_POINTS, ...(version === 3 ? [ACCOUNT_ID_POINT] : [])];
  for (const p of points) {
    for (const who of WHO) {
      it(`stored at ${p.at}: ${named(who)}`, async () => {
        const ctx = await pinnedContext();
        bindTheAddress();
        server.keys = aliceKeysJson(version);
        const card = await drawCard(ctx, { fresh: true });
        const form = await signInWith(card, () => p.set(who, ctx));
        theMark();
        if (who === "the account") refusedAsTheSignInRefuses(card, form, p.ends ?? []);
        else asAlways(card, version);
      }, 120_000);
    }
  }
});

describe.each(VERSIONS)("the same sign-in over this browser's copy of the account, the copy's opening (genesis version %i)", (version) => {
  // The copy's own two points occur at genesis version 3 only: at version 2 the sign-in's opening of the account it signed
  // in to is the identity fault (this web reads only version 3), so that road ends there, before this browser's copy is
  // read or its wrap derived.
  const copyPoints: readonly Point[] = [
    { at: "the read of this browser's copy", set: (who) => onStep("held copy", 1, storeCardOne(who)), ends: [END_SESSION] },
    { at: "the derivation for the copy's own wrap", set: (who) => onStep("wrap key", 2, storeCardOne(who)), ends: [END_SESSION] },
  ];
  const points: readonly Point[] = [...SIGN_IN_POINTS, ...(version === 3 ? [ACCOUNT_ID_POINT, ...copyPoints] : [])];
  for (const p of points) {
    for (const who of WHO) {
      it(`stored at ${p.at}: ${named(who)}`, async () => {
        const ctx = await pinnedContext();
        bindTheAddress();
        const keys = aliceKeysJson(version);
        server.keys = keys;
        await copyHere(heldCopyOf(keys), "none");
        const card = await drawCard(ctx, { fresh: true });
        const form = await signInWith(card, () => p.set(who, ctx));
        theMark();
        if (who === "the account") refusedAsTheSignInRefuses(card, form, p.ends ?? []);
        else asAlways(card, version);
      }, 120_000);
    }
  }
});

// ---- An open session's event socket ----

/**
 * The event socket of an open session speaks as that session's account, as the request for its ticket does. Where a
 * card naming the account is stored before the socket would open, it is not opened, and its loop ends (no new ticket is
 * asked for); its control opens it, as always. The open vault's own end, with the operator line, is App's, once this tab
 * learns of the card.
 */
const SOCKET_POINTS: readonly Point[] = [
  { at: "the answer to the socket's ticket", set: (who) => server.on(EVENTS_TICKET, 1, storeCardOne(who)) },
  { at: "the transport's own read of the chain in front of the ticket's request, after another tab stored a card", set: (who) => cardTwoAtTheNextRead(who)() },
];

describe("an open session's event socket, as it is opened", () => {
  for (const p of SOCKET_POINTS) {
    for (const who of WHO) {
      it(`stored at ${p.at}: ${named(who)}`, async () => {
        const ctx = await pinnedContext();
        keptSession(ctx);
        await p.set(who, ctx);
        const close = ctx.client.events(() => {}, () => {}, () => {}, () => {});
        try {
          await vi.waitFor(() => expect(mark, "the card stored").not.toBeNull(), { timeout: 10_000, interval: 10 });
          // Past the first new try a socket's loop makes after a failed one (at most a second later).
          await new Promise((r) => setTimeout(r, 1_100));
          await settle(10);
        } finally {
          close();
        }
        if (who === "the account") {
          nothingAfterTheStore([]);
          expect(server.sockets, "event sockets opened").toEqual([]);
        } else expect(server.sockets, "the event socket opened, as always").toEqual([SOCKET]);
      }, 30_000);
    }
  }
});

// ---- An address this browser binds to the account the stored card names ----

describe("an address this browser's own record binds to the account the stored card names: refused at once, in the road's own form", () => {
  for (const who of WHO) {
    it(`the sign-in form: ${who === "the account" ? "nothing derived, nothing sent, the operator line in the form" : "the control, the stored card naming someone else: the sign-in goes on and opens"}`, async () => {
      const ctx = await pinnedContext(who);
      bindTheAddress();
      server.keys = aliceKeysJson(3);
      const card = await drawCard(ctx, { fresh: true });
      const form = await signInWith(card, () => {
        server.requests.length = 0;
      });
      if (who === "someone else") return asAlways(card, 3);
      expect(errorsOn(form), "the sign-in form's error place").toEqual([OPERATOR_NOT_ON_WEB]);
      expect(operatorLines(card.page), "the operator line, once").toBe(1);
      expect(seen.derived.slice(roadFrom.derived), "keys derived from the typed password").toEqual([]);
      expect(server.requests, "requests").toEqual([]);
      expect(seen.opened, "opens of the account's keys").toEqual([]);
      expect(seen.log, "ends").toEqual([]);
      expect(card.ready(), "vaults handed to App").toBe(0);
    }, 120_000);

    it(`the kit's first screen: ${who === "the account" ? "nothing derived from the kit, nothing sent, the operator line in the kit's form" : "the control, the stored card naming someone else: the kit is checked"}`, async () => {
      const ctx = await pinnedContext(who);
      bindTheAddress();
      const secret = await kitHere();
      const card = await drawCard(ctx, { fresh: true }, KIT_POLICY);
      await toTheKitsCheck(card, secret);
      server.requests.length = 0;
      await checkTheKit(card);
      if (who === "someone else") {
        expect(card.page.querySelectorAll('input[type="password"]'), "the new password's form").toHaveLength(2);
        return;
      }
      expect(seen.derived.slice(roadFrom.derived), "keys derived from the kit").toEqual([]);
      expect(server.requests, "requests").toEqual([]);
      expect(seen.kitOpened, "opens of the account key with the kit").toBe(0);
      refusedAsTheKitRefuses(card, OPERATOR_NOT_ON_WEB);
    }, 120_000);
  }
});

// ---- The five races found before this change, each as it was found ----

describe.each(VERSIONS)("found before: the unlock card drawn under card 0, Unlock pressed, card 1 stored by another tab while the typed password's wrap key is derived (genesis version %i)", (version) => {
  it("nothing of the account is opened once this browser stored the card that names it", async () => {
    const ctx = await pinnedContext();
    const session = keptSession(ctx);
    const keys = aliceKeysJson(version);
    await copyHere(decodeAccountKeys(keys), "none");
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page), "the fixture: the ordinary unlock card").toMatchObject({ fields: 1, unlock: 1 });
    server.keys = keys;
    onStep("wrap key", 1, storeCardOne("the account"));
    await pressWith(card, "Unlock");
    const m = theMark();
    expect(m.masterKeys, "the fixture: the store came after the re-check, once the master key was derived").toBe(1);
    expect(seen.opened.slice(m.opened), "opens of the account's keys after this browser stored the card that names it").toEqual([]);
  }, 240_000);
});

describe.each(VERSIONS)("found before: the stopped copy's card drawn under card 0, its copy's open pressed, card 1 stored by another tab while the typed password's wrap key is derived (genesis version %i)", (version) => {
  it("nothing of the account is opened once this browser stored the card that names it, and the operator line, never the identity fault's, is said", async () => {
    const ctx = await pinnedContext();
    const session = keptSession(ctx);
    await copyHere(decodeAccountKeys(aliceKeysJson(version)), "both marks");
    const card = await drawCard(ctx, { unlock: session });
    expect(shows(card.page), "the fixture: the stopped copy's card of an account no stored card names").toMatchObject({ fields: 1, open: 1 });
    onStep("wrap key", 1, storeCardOne("the account"));
    await pressWith(card, FORKED_COPY_OPEN);
    const m = theMark();
    expect(server.requests.slice(m.requests), "requests of this tab after the store (the stop rule)").toEqual([]);
    expect(has(card.page, IDENTITY_FAULT), "the identity fault's line on the card").toBe(false);
    expect(seen.opened.slice(m.opened), "opens of the account's keys after this browser stored the card that names it").toEqual([]);
  }, 240_000);
});

/** The kit's wire as the race was found with: the kit's check answers the piece the server holds for alice, with a step run once while the check is on its way. */
class KitWire {
  readonly uvk = randomBytes(32);
  secret: Uint8Array = new Uint8Array(0);
  wrapped = "";
  duringVerify: (() => Promise<void>) | null = null;
  constructor(private readonly client: ApiClient) {}
  async made(): Promise<KitWire> {
    const real = await vi.importActual<typeof import("../crypto/member-recovery")>("../crypto/member-recovery");
    const piece = await real.generate(USER, this.uvk);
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
    const step = this.duringVerify;
    this.duringVerify = null;
    if (step !== null) await step();
    return { recoveryTicket: TICKET, userId: USER, recoveryWrappedUvk: this.wrapped, encryptedIdentitySeed: toB64(seal(this.uvk, alice.seed.slice(), adIdkey(USER))), identityPub: alice.identityB64 };
  }
  async recoverySelfCommit(_email: string, req: RecoveryCommitRequestV2, kitSignSecret: Uint8Array, _origin: string, installed?: SessionInstalled): Promise<SessionResponseV2> {
    server.requests.push(COMMIT);
    kitSignSecret.fill(0);
    const pair = { accessToken: toB64(randomBytes(32)), refreshToken: toB64(randomBytes(32)) };
    this.client.setTokens(pair);
    installed?.(pair, USER);
    const vk = randomBytes(32);
    const accountKeys = decodeAccountKeys({
      kdfSalt: req.newKdfSalt, kdfParams: { ...req.newKdfParams }, wrappedUvk: req.newWrappedUvk, encryptedIdentitySeed: toB64(seal(this.uvk, alice.seed.slice(), adIdkey(USER))),
      identityPub: alice.identityB64, recoveryConfirmed: false, personalWrap: { vaultId: PERSONAL_VAULT, wrappedVk: toB64(seal(this.uvk, vk, adVkPersonal(PERSONAL_VAULT, USER))) },
      genesis: honestGenesisB64(alice, 3),
    });
    return { userId: USER, deviceId: "d0000000-0000-4000-8000-000000000001", ...pair, accountKeys, role: "member", totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId: "p0000000-0000-4000-8000-000000000002" };
  }
}

describe("found before: the first screen's kit recovery, card 1 stored by another tab while the kit's check is on its way", () => {
  it("the account's keys are not opened with the kit once this browser stored the card that names it, and no new master password is asked for that account", async () => {
    const ctx = await pinnedContext();
    const kit = await new KitWire(ctx.client).made();
    kit.duringVerify = storeCardOne("the account");
    const card = await drawCard({ ...ctx, wire: kit as unknown as WireApi }, { fresh: true }, KIT_POLICY);
    await toTheKitsCheck(card, kit.secret);
    await checkTheKit(card);
    const m = theMark();
    expect(storedOperator(ctx), "the fixture: the stored card names alice").toBe(USER);
    expect(seen.kitOpened - m.kitOpened, "opens of the account's UVK with the kit after this browser stored the card that names it").toBe(0);
    expect(card.page.querySelectorAll('input[type="password"]'), "a new master password asked for the account the stored card names").toHaveLength(0);
  }, 240_000);
});

describe("found before: the kit recovery's commit through the real transport, after a read of the card chain that got no answer in this page load", () => {
  it("the commit is not sent once this browser stored the card that names the account (the transport's own read in front of it stores card 1)", async () => {
    const ctx = await pinnedContext();
    const pin = ctx.pins.pinFor(FIRST_ORIGIN)!;
    await aReadGetsNoAnswer(ctx);
    // The handover meanwhile: the server serves card 1, which names alice; this browser has not stored it.
    server.served = [card0, nextCard(1, card0, "the account")];
    expect(storedOperator(ctx), "the fixture: the stored card names bob").toBe(OTHER_USER);
    // What the kit's check hands the commit for alice (the kit's piece made by the product's own maker).
    const real = await vi.importActual<typeof import("../crypto/member-recovery")>("../crypto/member-recovery");
    const uvk = randomBytes(32);
    const piece = await real.generate(USER, uvk.slice());
    server.kit = { wrapped: piece.recoveryWrappedUvk, uvk: uvk.slice() };
    const kitSign = await real.recoverySignKeypair(piece.recoverySecret);
    const verified = {
      email: FIRST_EMAIL, userId: USER, ticket: TICKET, uvk, kitSignSecret: kitSign.privateKey, endTicket: () => {},
      ticketUntil: Date.now() + 600_000, identityPub: alice.identityPub, pin, accountId: "the account",
    };
    const before = server.requests.length;
    await commitKitRecovery({ wire: ctx.wire, pins: ctx.pins, origin: FIRST_ORIGIN, verified: verified as never, newPassword: NEW_PASSWORD, kdfParams: { ...DEFAULT_KDF_PARAMS }, deviceName: "Firefox" });
    const sent = server.requests.slice(before);
    const storeAt = sent.indexOf(INSTANCE);
    expect(storedOperator(ctx), "the fixture: this browser stored card 1 on the commit's way").toBe(USER);
    expect(storeAt, "the fixture: the transport read the chain in front of the commit").toBeGreaterThanOrEqual(0);
    expect(sent.slice(storeAt + 1), "requests after this browser stored the card that names the account").toEqual([]);
  }, 240_000);
});

describe("found before: the sign-in over a held copy of the same account (genesis version 3), card 1 stored by another tab while the held copy is read", () => {
  it("nothing of the account is opened once this browser stored the card that names it", async () => {
    const served = [firstCard(bob, 0, null, bob, OTHER_USER)];
    const storage = memoryStorage();
    const fetchInstance = async () => ({ cards: served.map(b64), rotations: [] });
    const pins = new PinStore(storage, fetchInstance, null);
    const g = await pins.begin(FIRST_ORIGIN);
    if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
    pins.confirmTrustGate(g.ticket);
    const keys = aliceKeysJson(3);
    let opensAtTheStore = -1;
    const r = await signIn({
      wire: new FirstWire(keys, "member"), pins, origin: FIRST_ORIGIN, email: FIRST_EMAIL, password: FIRST_PASSWORD, deviceName: "Firefox", session: null, knownIdentityPub: null,
      heldCopy: async () => {
        // Another tab of this browser stores card 1, which names alice, while this browser's copy is read.
        served.push(firstCard(bob, 1, served[0]!, alice, USER));
        expect((await new PinStore(storage, fetchInstance, null).refresh(FIRST_ORIGIN)).kind, "the fixture: the other tab's refresh").toBe("ok");
        opensAtTheStore = seen.opened.length;
        return { kind: "copy", keys: decodeAccountKeys(keys), pending: [] };
      },
    });
    if (r.kind === "opened") wipeOpened(r.opened);
    const st = pins.state(FIRST_ORIGIN);
    expect(st.kind === "pinned" || st.kind === "forked" ? st.pin.operator : null, "the fixture: the stored card names alice").toBe(USER);
    expect(opensAtTheStore, "the fixture: the card was stored while the copy was read").toBeGreaterThanOrEqual(0);
    expect(seen.opened.slice(opensAtTheStore), "opens of the account's keys after this browser stored the card that names it").toEqual([]);
  }, 240_000);
});

// ---- An open session in App: its one end after the store, and what goes with it ----

/** App's origin pinned in this browser's own storage at card 0, which names bob (the Trust Gate passed then); alice's session held with its pair, her copy on. */
async function appHoldsTheSession(): Promise<void> {
  localStorage.setItem("andvari.baseUrl", FIRST_ORIGIN);
  card0 = firstCard(bob, 0, null, bob, OTHER_USER);
  server.served = [card0];
  const pinning = createWebContext(new ApiClient(FIRST_ORIGIN), FIRST_ORIGIN, browserStorage, null);
  const g = await pinning.pins.begin(FIRST_ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
  pinning.pins.confirmTrustGate(g.ticket);
  localStorage.setItem(`andvari.cacheOptIn.${USER}`, "1");
  localStorage.setItem(`andvari.cacheConsentMigrated.${USER}`, "1");
  saveSession({ baseUrl: FIRST_ORIGIN, userId: USER, personalVaultId: PERSONAL_VAULT, email: FIRST_EMAIL, tokens: { ...HELD_PAIR } });
  server.keys = aliceKeysJson(3);
}

type OpenApp = { readonly page: HTMLElement; readonly ctx: WebContext; readonly held: OpenedAccount[] };

/** App drawn over that session as a page load draws it, and her password typed on its unlock card: the vault open, and the account App holds. */
async function appVaultOpen(): Promise<OpenApp> {
  openPage().history.replaceState(null, "", "/");
  const before = contexts.length;
  const d = await draw(createElement(App));
  drawn.push(d);
  await vi.waitFor(() => expect(d.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 120_000, interval: 10 });
  const field = d.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(field, FIRST_PASSWORD);
  await pressEnter(field);
  await vi.waitFor(() => expect(buttonsNamed(d.page, "Lock"), "the vault open").toHaveLength(1), { timeout: 120_000, interval: 10 });
  await quiet();
  // App makes its one context in its start's own turns, which can end after the draw: it is read once the vault is open.
  expect(contexts.length, "the fixture: App's own context, made once after the draw").toBe(before + 1);
  const ctx = contexts[contexts.length - 1]!;
  expect(ctx.client.getTokens(), "the fixture: App's own client, holding the session's pair").toEqual(HELD_PAIR);
  return { page: d.page, ctx, held: seen.openedAccounts.slice() as OpenedAccount[] };
}

/** Whether every key of an opened account is zero: its account key, its identity and signing keys, its personal vault's key. */
const keysWiped = (a: OpenedAccount): boolean => [a.uvk, a.identity.privateKey, a.signing.privateKey, a.personalVk ?? new Uint8Array(0)].every((k) => k.every((x) => x === 0));

/** The vault's own press that asks the server again: Sync now, or its retry while the vault shows the offline copy. */
function syncPress(page: HTMLElement): HTMLButtonElement {
  const [b] = [...buttonsNamed(page, "Sync now"), ...buttonsNamed(page, OFFLINE_TRY_SERVER)];
  expect(b, "the fixture: the vault's Sync now").toBeDefined();
  return b!;
}

/** Another tab of this browser stores [cards] in this browser's own storage, where App's pin is: its own read of the chain. */
async function anotherTabStoresHere(cards: Uint8Array[]): Promise<void> {
  server.served = cards;
  const other = new PinStore(browserStorage, async () => ({ cards: cards.map(b64), rotations: [] }), null);
  expect((await other.refresh(FIRST_ORIGIN)).kind, "the fixture: another tab's refresh").toBe("ok");
}

/** The refresh token in a request's body, or null. */
function refreshTokenIn(body: string): string | null {
  try {
    const t = (JSON.parse(body) as { refreshToken?: unknown }).refreshToken;
    return typeof t === "string" ? t : null;
  } catch {
    return null;
  }
}

/** The requests after the store, the card chain's reads apart: each with the bearer token it carried and the refresh token in its body. */
const sentAfterTheStore = () =>
  server.sent
    .slice(theMark().sent)
    .filter((s) => s.request !== INSTANCE)
    .map((s) => ({ request: s.request, bearer: s.bearer, refreshToken: refreshTokenIn(s.body) }));

/** Whether a request carried a credential: a bearer token, or a refresh token in its body. */
const carriesACredential = (s: { readonly bearer: string | null; readonly body: string }): boolean => s.bearer !== null || s.body.includes('"refreshToken"');

/**
 * An open session in App: another tab of this browser stores card 1, and this tab sends its next request (the vault's
 * Sync now). App ends the session at the read of the card chain in front of it, and the request is refused: the
 * account's keys App held are wiped and the open event socket is closed; the session's one end goes by its own refresh
 * token (`end-session`), and no other request that carries a credential goes after the store, a renewal of the pair
 * included. Where its access token has expired, the same: the end carries no access token, so nothing is renewed for
 * it. The control: the card stored names bob again; the request goes, and the vault stays open.
 */
describe("an open session in App, card 1 stored by another tab, then this tab's next request: the keys wiped, the socket closed, and the session's one end by its own refresh token", () => {
  for (const expired of [false, true]) {
    for (const who of WHO) {
      it(`${expired ? "an expired access token: the same one end, nothing renewed" : "the end after the store"}: ${named(who)}`, async () => {
        await appHoldsTheSession();
        server.expired = expired;
        const app = await appVaultOpen();
        expect(app.held.length, "the fixture: the account App holds").toBeGreaterThan(0);
        expect(app.held.some((a) => !keysWiped(a)), "the fixture: its keys held").toBe(true);
        expect(server.sockets, "the fixture: the event socket open").toEqual([SOCKET]);
        await anotherTabStoresHere([card0, nextCard(1, card0, who)]);
        markNow();
        await click(syncPress(app.page));
        if (who === "someone else") {
          await vi.waitFor(() => expect(sentAfterTheStore().length, "this tab's next request").toBeGreaterThan(0), { timeout: 30_000, interval: 10 });
          await quiet();
          expect(sentAfterTheStore().map((s) => s.request), "an end of the session").not.toContain(END_SESSION);
          expect(sentAfterTheStore().map((s) => s.request), "a logout").not.toContain(LOGOUT);
          expect(buttonsNamed(app.page, "Lock"), "the vault open, as before").toHaveLength(1);
          expect(app.held.some((a) => !keysWiped(a)), "its keys held, as before").toBe(true);
          expect(server.socketsClosed, "the event socket open, as before").toEqual([]);
          return;
        }
        await vi.waitFor(() => expect(buttonsNamed(app.page, SIGN_IN), "the first screen").toHaveLength(1), { timeout: 60_000, interval: 10 });
        await quiet();
        expect(app.held.filter((a) => !keysWiped(a)).length, "accounts App held whose keys are not wiped").toBe(0);
        expect(server.socketsClosed, "the open event socket, closed").toEqual([SOCKET]);
        nothingAfterTheStore([END_SESSION]);
        expect(sentAfterTheStore(), "the one end, by the session's own refresh token").toEqual([{ request: END_SESSION, bearer: null, refreshToken: HELD_PAIR.refreshToken }]);
        expect(server.sent.slice(theMark().sent).filter(carriesACredential).map((s) => s.request), "requests that carried a credential, after the store").toEqual([END_SESSION]);
        expect(server.renewedTokens, "pairs the server renewed").toEqual([]);
        expect(app.ctx.client.getTokens(), "the pair, in this tab").toBeNull();
        expect(loadSession(), "the session record").toBeNull();
        // The first screen's one notice: the operator line, with no line that the server did not confirm the end.
        expect([...app.page.querySelectorAll(".msg.info")].map(textOf), "the first screen's notice").toEqual([OPERATOR_NOT_ON_WEB]);
        expect(errorsOn(app.page), "another fault's words").toEqual([]);
      }, 240_000);
    }
  }
});

type OpenStore = OpenApp & { readonly store: VaultStore };

/** App's vault open over alice's session, as above, with the store its unlock opened. */
async function appStoreOpen(): Promise<OpenStore> {
  await appHoldsTheSession();
  const app = await appVaultOpen();
  const store = entered[entered.length - 1];
  expect(store, "the fixture: the store App opened").toBeDefined();
  expect(app.held.some((a) => !keysWiped(a)), "the fixture: its keys held").toBe(true);
  return { ...app, store: store! };
}

/** How many times [page] shows the operator line: App's live regions for a screen reader apart, which repeat its notice unseen. */
function operatorLinesShown(page: HTMLElement): number {
  const shown = page.cloneNode(true) as HTMLElement;
  for (const unseen of [...shown.querySelectorAll(".visually-hidden")]) unseen.remove();
  return operatorLines(shown);
}

/**
 * After the read. For the account (the cell): the copy closed and every key of the account App held wiped; the account's
 * own form in place of the vault, with the operator line shown once; nothing sent after that read; and the pair and the
 * session record as the stop keeps them. For bob (the control): the copy open, read-only, with its keys.
 */
async function theCopyAfterTheRead(app: OpenStore, who: Who): Promise<void> {
  if (who === "someone else") {
    await quiet();
    expect(app.store.isClosed(), "the copy closed").toBe(false);
    expect(app.store.isReadOnlyCopy(), "the copy read-only").toBe(true);
    expect(app.held.some((a) => !keysWiped(a)), "its keys held").toBe(true);
    expect(operatorLines(app.page), "the operator line").toBe(0);
    return;
  }
  await vi.waitFor(() => expect(app.store.isClosed(), "the copy closed").toBe(true), { timeout: 10_000, interval: 10 });
  await vi.waitFor(() => expect(app.held.filter((a) => !keysWiped(a)).length, "accounts App held whose keys are not wiped").toBe(0), { timeout: 10_000, interval: 10 });
  await quiet();
  expect(buttonsNamed(app.page, "Lock"), "the vault").toHaveLength(0);
  expect(has(app.page, FORKED_COPY_READ_OPERATOR), "the account's own form").toBe(true);
  expect(shows(app.page), "a password field, an Unlock or an open of the copy").toEqual({ fields: 0, unlock: 0, open: 0 });
  expect(operatorLinesShown(app.page), "the operator line, shown").toBe(1);
  expect(server.sent.slice(theMark().sent).map((s) => s.request), "requests after the read").toEqual([]);
  expect(app.ctx.client.getTokens(), "the pair, in this tab").toEqual(HELD_PAIR);
  expect(loadSession()?.tokens ?? null, "the pair, in the session record").toEqual(HELD_PAIR);
}

/**
 * A read-only copy of the account in App, ended at the same read as an open vault. A fork found at this tab's read of
 * the chain, where the card kept under the fork names the account. A copy stopped after a jump of the server's counter,
 * once the stored card names the account: found as App ends the session at the read that stores that card (another tab
 * found the jump while the read was on its way, and only the copy's own mark holds it). Each: the copy closes and every
 * key of the account App held is wiped; the account's own form shows, with the operator line once; nothing is sent
 * after that read; and the pair and the session record stay, as the stop keeps them. The control: the card names bob
 * again; the copy stays open, read-only, with its keys.
 */
describe("a read-only copy of the account in App, at the read that finds the card: the copy closed, its keys wiped, the account's form with the line once, and nothing sent", () => {
  for (const who of WHO) {
    it(`a fork found at this tab's read: ${named(who)}`, async () => {
      const app = await appStoreOpen();
      // Another tab stores card 1, naming [who]; at this tab's next read the server serves another card 1: a fork.
      await anotherTabStoresHere([card0, nextCard(1, card0, who)]);
      server.on(INSTANCE, 1, async () => {
        server.served = [card0, nextCard(1, card0, who === "the account" ? "someone else" : "the account")];
        markNow();
      });
      await click(syncPress(app.page));
      await vi.waitFor(() => expect(app.store.readOnlyCopyReason(), "the fork found at this tab's read").toBe("forked"), { timeout: 60_000, interval: 10 });
      expect(storedOperator(app.ctx) === USER, "the fixture: the card kept under the fork names the account").toBe(who === "the account");
      await theCopyAfterTheRead(app, who);
    }, 240_000);

    it(`a copy stopped after a jump of the server's counter, found as App ends the session at the read: ${named(who)}`, async () => {
      const app = await appStoreOpen();
      await anotherTabStoresHere([card0, nextCard(1, card0, who)]);
      // While this tab's read is on its way, another tab finds a jump of the server's counter: only the copy's own mark
      // holds the stop.
      server.on(INSTANCE, 1, async () => {
        const cache = await openVaultCache(USER);
        expect(await cache.setRestoreStop(markAt(10)), "the fixture: the copy's own mark").toBe(true);
        cache.close();
        markNow();
      });
      await click(syncPress(app.page));
      await vi.waitFor(() => expect(app.store.readOnlyCopyReason(), "the stop found").toBe("restored"), { timeout: 60_000, interval: 10 });
      await theCopyAfterTheRead(app, who);
    }, 240_000);
  }
});

// ---- A sign-out's end of a session of the account: a stopped copy's own Sign out, and a sign-out in another tab ----

/** The one end of the account's session: `end-session` by the held pair's own refresh token, which carries no access token. */
const THE_ONE_END = [{ request: END_SESSION, bearer: null, refreshToken: HELD_PAIR.refreshToken }];

/**
 * A member's sign-out as it always was: the logout by the held pair's access token; where that token has expired, its
 * refusal, one renewal by the refresh token, and the logout again by the renewed access token.
 */
function theLogoutAsAlways(expired: boolean): { request: string; bearer: string | null; refreshToken: string | null }[] {
  const first = { request: LOGOUT, bearer: `Bearer ${HELD_PAIR.accessToken}`, refreshToken: null };
  if (!expired) return [first];
  return [first, { request: REFRESH, bearer: null, refreshToken: HELD_PAIR.refreshToken }, { request: LOGOUT, bearer: `Bearer ${server.renewedTokens[0] ?? "none renewed"}`, refreshToken: null }];
}

type AppCard = { readonly page: HTMLElement; readonly ctx: WebContext };

/**
 * App drawn over alice's session held with its pair and her copy on, that copy stopped after a jump of the server's
 * counter (both its marks), after another tab stored card 1, naming [who], before this page load (with no [who], card 0
 * stays the card stored): the stopped copy's card, which keeps the pair until its own Sign out.
 */
async function appOnTheStoppedCopy(who: Who | null): Promise<AppCard> {
  await appHoldsTheSession();
  await copyHere(decodeAccountKeys(aliceKeysJson(3)), "both marks");
  if (who !== null) await anotherTabStoresHere([card0, nextCard(1, card0, who)]);
  openPage().history.replaceState(null, "", "/");
  const before = contexts.length;
  const d = await draw(createElement(App));
  drawn.push(d);
  await vi.waitFor(() => expect(buttonsNamed(d.page, SIGN_OUT_LABEL), "the stopped copy's Sign out").toHaveLength(1), { timeout: 120_000, interval: 10 });
  await quiet();
  expect(contexts.length, "the fixture: App's own context, made once after the draw").toBe(before + 1);
  const ctx = contexts[contexts.length - 1]!;
  expect(storedOperator(ctx) === USER, "the fixture: the stored card names the account").toBe(who === "the account");
  expect(ctx.client.getTokens(), "the fixture: the pair the stop keeps, in App's own client").toEqual(HELD_PAIR);
  expect(buttonsNamed(d.page, "Lock"), "the fixture: no vault open").toHaveLength(0);
  return { page: d.page, ctx };
}

/** The card's Sign out: armed by its first click and confirmed by its second; then the first screen, once the page is quiet. */
async function pressSignOut(page: HTMLElement): Promise<void> {
  await click(buttonsNamed(page, SIGN_OUT_LABEL)[0]!);
  await vi.waitFor(() => expect(buttonsNamed(page, SIGN_OUT_ARMED_LABEL), "Sign out, armed").toHaveLength(1), { timeout: 10_000, interval: 10 });
  await click(buttonsNamed(page, SIGN_OUT_ARMED_LABEL)[0]!);
  await vi.waitFor(() => expect(buttonsNamed(page, SIGN_IN), "the first screen").toHaveLength(1), { timeout: 60_000, interval: 10 });
  await quiet();
}

/**
 * A stopped copy's own Sign out in App: the way out of a copy stopped after a jump of the server's counter, which keeps
 * the session's pair until then. For the account (another tab stored card 1, naming it, before this page load): that
 * session's one end, `end-session` by the kept pair's own refresh token, and nothing else, no logout and no renewal of
 * the pair, also where the access token has expired. The first screen says that the server did not confirm the end only
 * where the end got no confirming answer. The control: the card names bob, and the sign-out sends its logout as it
 * always did, renewed once where the access token has expired.
 */
describe("a stopped copy's own Sign out in App: for the account, the session's one end by the kept pair's own refresh token, and nothing else", () => {
  const CASES = [
    { at: "the access token valid", expired: false, answered: true },
    { at: "an expired access token", expired: true, answered: true },
    { at: "the end gets no answer", expired: false, answered: false },
  ] as const;
  for (const c of CASES) {
    for (const who of WHO) {
      it(`${c.at}: ${named(who)}`, async () => {
        const app = await appOnTheStoppedCopy(who);
        server.expired = c.expired;
        // The network gives the sign-out's request no answer: the end for the account, the logout for the control.
        if (!c.answered) server.on(who === "the account" ? END_SESSION : LOGOUT, 1, noAnswer);
        markNow();
        await pressSignOut(app.page);
        if (who === "the account") {
          expect(sentAfterTheStore(), "requests after the press, the card chain's reads apart: the one end").toEqual(THE_ONE_END);
          expect(server.ended, "the session ended once, by the kept pair's own refresh token").toEqual([HELD_PAIR.refreshToken]);
          expect(server.renewedTokens, "pairs the server renewed").toEqual([]);
        } else {
          expect(sentAfterTheStore(), "requests after the press, the card chain's reads apart: the logout, as always").toEqual(theLogoutAsAlways(c.expired));
          expect(server.ended, "an end by the refresh token").toEqual([]);
        }
        expect(has(app.page, REVOKE_UNCONFIRMED), "the line that the server did not confirm the end").toBe(!c.answered);
        expect(app.ctx.client.getTokens(), "the pair, in this tab").toBeNull();
        expect(loadSession(), "the session record").toBeNull();
      }, 240_000);
    }
  }
});

/**
 * The same Sign out, decided before this browser stored the card that names the account: card 0, which names bob, is the
 * card stored when Sign out is pressed, so the sign-out sends its logout. This page load has not read the chain (the stop
 * lets no read of its own go), so the transport reads it in front of that logout, and that read stores card 1, naming
 * [who]. For the account: the logout does not leave, and the session's one end, `end-session` by the kept pair's own
 * refresh token, goes in its place, with nothing else, no renewal of the pair, also where the access token has expired.
 * The first screen says that the server did not confirm the end only where that end got no confirming answer. The
 * control: card 1 names bob, and the sign-out sends its logout as it always did, renewed once where the access token
 * has expired.
 */
describe("a stopped copy's own Sign out in App, where the transport's own read of the card chain in front of its logout stores the card: for the account, the session's one end in place of the logout, and nothing else", () => {
  const CASES = [
    { at: "the access token valid", expired: false, answered: true },
    { at: "an expired access token", expired: true, answered: true },
    { at: "the end gets no answer", expired: false, answered: false },
  ] as const;
  for (const c of CASES) {
    for (const who of WHO) {
      it(`${c.at}: ${named(who)}`, async () => {
        const app = await appOnTheStoppedCopy(null);
        expect(app.ctx.pins.checkedHere(FIRST_ORIGIN), "the fixture: no read of the chain in this page load yet").toBe(false);
        // This tab's next read of the chain stores card 1, naming [who]: the mark is taken as that read is answered.
        server.on(INSTANCE, 1, servedAtThisRead(who));
        server.expired = c.expired;
        // The network gives the sign-out's request no answer: the end for the account, the logout for the control.
        if (!c.answered) server.on(who === "the account" ? END_SESSION : LOGOUT, 1, noAnswer);
        await pressSignOut(app.page);
        expect(storedOperator(app.ctx) === USER, "the fixture: the read in front of the logout stored card 1, naming the account").toBe(who === "the account");
        if (who === "the account") {
          expect(sentAfterTheStore(), "requests after the store, the card chain's reads apart: the one end, in place of the logout").toEqual(THE_ONE_END);
          expect(server.ended, "the session ended once, by the kept pair's own refresh token").toEqual([HELD_PAIR.refreshToken]);
          expect(server.renewedTokens, "pairs the server renewed").toEqual([]);
        } else {
          expect(sentAfterTheStore(), "requests after the store, the card chain's reads apart: the logout, as always").toEqual(theLogoutAsAlways(c.expired));
          expect(server.ended, "an end by the refresh token").toEqual([]);
        }
        expect(has(app.page, REVOKE_UNCONFIRMED), "the line that the server did not confirm the end").toBe(!c.answered);
        expect(app.ctx.client.getTokens(), "the pair, in this tab").toBeNull();
        expect(loadSession(), "the session record").toBeNull();
      }, 240_000);
    }
  }
});

/** While a request of the sign-out is on its way, another tab stores card 1, naming [who]: the mark is taken then. */
const cardOneStoredHere =
  (who: Who) =>
  async (): Promise<void> => {
    await anotherTabStoresHere([card0, nextCard(1, card0, who)]);
    markNow();
  };

/**
 * While a request of the sign-out is on its way, another tab stores card 1, which names bob again, so that this tab reads
 * the chain in front of its next request that carries a credential; by that read the server serves card 2, naming
 * [who], and this tab's read stores it: the mark is taken as that read is answered.
 */
const cardTwoAtThisTabsRead =
  (who: Who) =>
  async (): Promise<void> => {
    const one = nextCard(1, card0, "someone else");
    await anotherTabStoresHere([card0, one]);
    server.on(INSTANCE, 1, async () => {
      server.served = [card0, one, nextCard(2, one, who)];
      markNow();
    });
  };

/**
 * Where the card is stored on a sign-out decided at card 0 whose access token has expired, so that its first logout is
 * refused for that token and the sign-out renews the pair once and sends the logout again: while the renewal is on its
 * way (this tab's read of the chain in front of the second logout then stores it), or while the first logout is (this
 * tab's read in front of the renewal then stores it). The card that names the account is card 1, stored by another tab,
 * or card 2, which this tab's read stores first.
 */
const SIGN_OUT_STORES: readonly { readonly at: string; readonly during: string; readonly store: (who: Who) => () => Promise<void> }[] = [
  { at: "while the renewal is on its way, card 1 stored by another tab", during: REFRESH, store: cardOneStoredHere },
  { at: "while the renewal is on its way, card 2 stored by this tab's read in front of the second logout", during: REFRESH, store: cardTwoAtThisTabsRead },
  { at: "while the first logout is on its way, card 1 stored by another tab", during: LOGOUT, store: cardOneStoredHere },
  { at: "while the first logout is on its way, card 2 stored by this tab's read in front of the renewal", during: LOGOUT, store: cardTwoAtThisTabsRead },
];

/**
 * The session's one end after such a store, by the refresh token of the pair live then: the pair the renewal made once it
 * answered (that pair is in no record of this browser and in no other tab), the held pair before.
 */
function theEndAfter(during: string): { request: string; bearer: string | null; refreshToken: string | null }[] {
  return [{ request: END_SESSION, bearer: null, refreshToken: during === REFRESH ? (server.renewedTokens[1] ?? "none renewed") : HELD_PAIR.refreshToken }];
}

/** A member's sign-out after such a store, as it always went: the rest of the logout renewed once ([theLogoutAsAlways]). */
const theRestAsAlways = (during: string) => theLogoutAsAlways(true).slice(during === REFRESH ? 2 : 1);

/**
 * The same Sign out, decided at card 0, where the access token has expired, and the card that names the account stored
 * while its renewal or its first logout is on its way ([SIGN_OUT_STORES]). This tab's read of the chain in front of the
 * next request (the second logout, or the renewal) stores it. For the account: that request does not leave, and the
 * session's one end, `end-session`, goes in its place, once, by the refresh token of the pair live then (the pair the
 * renewal made, or the held pair); nothing else after the store, no logout and no renewal. The first screen says that the
 * server did not confirm the end only where that end got no confirming answer, and no pair or session record is left.
 * The control: the card names bob, and the sign-out goes on as it always did.
 */
describe("a stopped copy's own Sign out in App with an expired access token, the card stored while its renewal or its first logout is on its way: for the account, the session's one end by the pair live then, in place of the request this tab's read was made for", () => {
  for (const p of SIGN_OUT_STORES) {
    for (const answered of [true, false]) {
      for (const who of WHO) {
        it(`${p.at}${answered ? "" : ", the end gets no answer"}: ${named(who)}`, async () => {
          const app = await appOnTheStoppedCopy(null);
          server.expired = true;
          server.on(p.during, 1, p.store(who));
          // The network gives the sign-out's last request no answer: the end for the account, the second logout for the control.
          if (!answered) server.on(who === "the account" ? END_SESSION : LOGOUT, who === "the account" ? 1 : 2, noAnswer);
          await pressSignOut(app.page);
          expect(storedOperator(app.ctx) === USER, "the fixture: the card stored names the account").toBe(who === "the account");
          expect(server.renewedTokens.length / 2, "pairs the server renewed").toBe(p.during === REFRESH || who === "someone else" ? 1 : 0);
          if (who === "the account") {
            expect(sentAfterTheStore(), "requests after the store, the card chain's reads apart: the one end, by the pair live then").toEqual(theEndAfter(p.during));
            expect(server.ended, "the session ended once").toEqual([theEndAfter(p.during)[0]!.refreshToken]);
          } else {
            expect(sentAfterTheStore(), "requests after the store, the card chain's reads apart: the sign-out, as always").toEqual(theRestAsAlways(p.during));
            expect(server.ended, "an end by the refresh token").toEqual([]);
          }
          expect(has(app.page, REVOKE_UNCONFIRMED), "the line that the server did not confirm the end").toBe(!answered);
          expect(app.ctx.client.getTokens(), "the pair, in this tab").toBeNull();
          expect(loadSession(), "the session record").toBeNull();
        }, 240_000);
      }
    }
  }
});

/**
 * Alice's session in a tab, as App makes it, without App: the product's own client over it (ui/session.ts makeClient,
 * with this browser's record of the session and what it keeps) and its context (createWebContext: the read of the chain
 * in front of a request, the one check), her copy on (the pair in the record every tab shares) or off (this tab's own
 * pair); the origin pinned at card 0, which names bob, through the Trust Gate in this page load.
 */
async function tabHoldsTheSession(copyOn: boolean): Promise<WebContext> {
  localStorage.setItem("andvari.baseUrl", FIRST_ORIGIN);
  if (copyOn) {
    localStorage.setItem(`andvari.cacheOptIn.${USER}`, "1");
    localStorage.setItem(`andvari.cacheConsentMigrated.${USER}`, "1");
  }
  saveSession({ baseUrl: FIRST_ORIGIN, userId: USER, personalVaultId: PERSONAL_VAULT, email: FIRST_EMAIL, tokens: { ...HELD_PAIR } });
  card0 = firstCard(bob, 0, null, bob, OTHER_USER);
  server.served = [card0];
  const ctx = createWebContext(makeClient(loadSession(), FIRST_ORIGIN), FIRST_ORIGIN, browserStorage, null);
  const g = await ctx.pins.begin(FIRST_ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
  ctx.pins.confirmTrustGate(g.ticket);
  const recordPair = (JSON.parse(localStorage.getItem(SESSION_STORAGE_KEY) ?? "{}") as Partial<Session>).tokens ?? null;
  expect({ pair: ctx.client.getTokens(), bound: ctx.client.boundUserId, checkedHere: ctx.pins.checkedHere(FIRST_ORIGIN), recordPair }, "the fixture").toEqual({
    pair: HELD_PAIR, bound: USER, checkedHere: true, recordPair: copyOn ? HELD_PAIR : null,
  });
  return ctx;
}

/**
 * The same sign-outs through the product's own client and context and the sign-out's end App calls (ui/session.ts
 * revokeSessionBestEffort), without App: with this browser's copy on, and off, where no stopped copy can be and this tab
 * holds its own pair. The access token has expired, and the card that names the account is stored while the renewal or
 * the first logout is on its way ([SIGN_OUT_STORES]). For the account: the session's one end, once, by the refresh token
 * of the pair live then, and nothing else after the store; the sign-out confirmed by that end's answer. The control: the
 * card names bob, and the sign-out goes on as it always did.
 */
describe("a sign-out's end through the product's own client and context, with and without this browser's copy, its access token expired, the card stored while its renewal or its first logout is on its way: for the account, the session's one end by the pair live then", () => {
  for (const copyOn of [true, false]) {
    for (const p of SIGN_OUT_STORES) {
      for (const who of WHO) {
        it(`copy ${copyOn ? "on" : "off"}, ${p.at}: ${named(who)}`, async () => {
          const ctx = await tabHoldsTheSession(copyOn);
          server.expired = true;
          server.on(p.during, 1, p.store(who));
          const revoked = await revokeSessionBestEffort(ctx.client);
          await settle(10);
          expect(storedOperator(ctx) === USER, "the fixture: the card stored names the account").toBe(who === "the account");
          expect(server.renewedTokens.length / 2, "pairs the server renewed").toBe(p.during === REFRESH || who === "someone else" ? 1 : 0);
          if (who === "the account") {
            expect(sentAfterTheStore(), "requests after the store, the card chain's reads apart: the one end, by the pair live then").toEqual(theEndAfter(p.during));
            expect(server.ended, "the session ended once").toEqual([theEndAfter(p.during)[0]!.refreshToken]);
          } else {
            expect(sentAfterTheStore(), "requests after the store, the card chain's reads apart: the sign-out, as always").toEqual(theRestAsAlways(p.during));
            expect(server.ended, "an end by the refresh token").toEqual([]);
          }
          expect(revoked, "the sign-out confirmed by its last answer").toBe(true);
        }, 120_000);
      }
    }
  }
});

/**
 * App's origin pinned at card 0, which names bob; alice's session held without her copy, as a browser without the copy
 * holds it: the record names her with no pair, and this tab holds its own pair.
 */
async function appHoldsItsOwnPair(): Promise<void> {
  localStorage.setItem("andvari.baseUrl", FIRST_ORIGIN);
  card0 = firstCard(bob, 0, null, bob, OTHER_USER);
  server.served = [card0];
  const pinning = createWebContext(new ApiClient(FIRST_ORIGIN), FIRST_ORIGIN, browserStorage, null);
  const g = await pinning.pins.begin(FIRST_ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
  pinning.pins.confirmTrustGate(g.ticket);
  saveSession({ baseUrl: FIRST_ORIGIN, userId: USER, personalVaultId: PERSONAL_VAULT, email: FIRST_EMAIL, tokens: { ...HELD_PAIR } });
  expect((JSON.parse(localStorage.getItem(SESSION_STORAGE_KEY) ?? "{}") as Partial<Session>).tokens ?? null, "the fixture: the record keeps no pair").toBeNull();
  expect(loadSession()?.tokens, "the fixture: this tab's own pair").toEqual(HELD_PAIR);
  server.keys = aliceKeysJson(3);
}

/**
 * A sign-out in another tab, heard here as the removal of the session record, in a tab of the same account that holds its
 * own pair (a browser without the copy) with its vault open, after another tab stored card 1, naming the account: this
 * tab's own session ends by one request, `end-session` by its own refresh token, and nothing else, no logout and no
 * renewal of the pair, also where the access token has expired. The control: the card names bob, and this tab's own pair
 * is ended by its logout as it always was, renewed once where the access token has expired.
 */
describe("a sign-out in another tab, in App holding this tab's own pair: for the account, that pair's one end by its own refresh token, and nothing else", () => {
  for (const expired of [false, true]) {
    for (const who of WHO) {
      it(`${expired ? "an expired access token" : "the access token valid"}: ${named(who)}`, async () => {
        await appHoldsItsOwnPair();
        server.expired = expired;
        const app = await appVaultOpen();
        await anotherTabStoresHere([card0, nextCard(1, card0, who)]);
        markNow();
        // Another tab signs out: the session record goes, and this tab hears it as a storage event.
        const old = localStorage.getItem(SESSION_STORAGE_KEY);
        localStorage.removeItem(SESSION_STORAGE_KEY);
        await act(async () => {
          window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: null }));
        });
        await vi.waitFor(() => expect(buttonsNamed(app.page, SIGN_IN), "the first screen").toHaveLength(1), { timeout: 60_000, interval: 10 });
        await quiet();
        if (who === "the account") {
          expect(sentAfterTheStore(), "requests after the store, the card chain's reads apart: the one end").toEqual(THE_ONE_END);
          expect(server.ended, "this tab's session ended once, by its own refresh token").toEqual([HELD_PAIR.refreshToken]);
          expect(server.renewedTokens, "pairs the server renewed").toEqual([]);
        } else {
          expect(sentAfterTheStore(), "requests after the store, the card chain's reads apart: the logout, as always").toEqual(theLogoutAsAlways(expired));
          expect(server.ended, "an end by the refresh token").toEqual([]);
        }
        expect(app.ctx.client.getTokens(), "the pair, in this tab").toBeNull();
      }, 240_000);
    }
  }
});

// ---- Every tab, once this browser stores the card ----

/**
 * Every send of a tab's transport and of its wire client, each called once with stand-in arguments, as the fork's own
 * sweep calls them, the tab holding alice's session before each: all but the end of a session by its refresh token, which
 * is never refused (the one end that goes after the store), and the event socket, which is opened on its own. The logout
 * is one of them: where the transport refuses it, that session's one end by the pair's own refresh token goes in its
 * place. The number of sends walked.
 */
async function everySendOf(ctx: WebContext): Promise<number> {
  const id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
  const args = [id, id, id, id, id];
  const skip = new Set(["constructor", "setTokens", "useSessionTokens", "getTokens", "assertTrafficAllowed", "cutLiveTraffic", "endSession", "postEndSession", "events"]);
  let walked = 0;
  for (const target of [ctx.client, ctx.wire] as object[]) {
    const proto = Object.getPrototypeOf(target) as object;
    for (const name of Object.getOwnPropertyNames(proto)) {
      const d = Object.getOwnPropertyDescriptor(proto, name)!;
      if (skip.has(name) || typeof d.value !== "function") continue;
      walked++;
      ctx.client.setTokens({ ...HELD_PAIR });
      ctx.client.boundUserId = USER;
      try {
        const r: unknown = (d.value as (...a: unknown[]) => unknown).apply(target, args);
        if (typeof r === "function") (r as () => void)();
        else await Promise.race([Promise.resolve(r), new Promise((res) => setTimeout(res, 1_000))]);
      } catch {
        // Refused, or a stand-in argument refused before anything was sent.
      }
    }
  }
  return walked;
}

/**
 * A session the server made before the store: once this browser stores a card naming its account, the transport of every
 * tab refuses each send that carries that session's credential, and the opening of its event socket, from then until
 * that session ends (in a tab with that session open, at its next request): the tab that stored the card, and a second
 * tab whose session over the same storage read the chain before the store. Each tab's logout is refused too, and that
 * session's one end by the pair's own refresh token goes in its place: those two ends are the only requests that carry a
 * credential after the store. The control: the card stored names bob again, and the same sends go, and each tab's socket
 * opens.
 */
describe("once this browser stores a card naming the account, every tab's transport refuses that session's credentialed sends and its event socket", () => {
  for (const who of WHO) {
    it(`the tab that stored it, and a second tab's session over the same storage: ${named(who)}`, async () => {
      const a = await pinnedContext();
      keptSession(a);
      const b = createWebContext(new ApiClient(FIRST_ORIGIN), FIRST_ORIGIN, pinStorage, null);
      b.client.setTokens({ ...HELD_PAIR });
      b.client.boundUserId = USER;
      expect((await b.pins.refresh(FIRST_ORIGIN)).kind, "the fixture: the second tab's read before the store").toBe("ok");
      server.served = [card0, nextCard(1, card0, who)];
      expect((await a.pins.refresh(FIRST_ORIGIN)).kind, "the fixture: this tab stores card 1").toBe("ok");
      expect(storedOperator(b) === USER, "the fixture: the second tab reads the card stored").toBe(who === "the account");
      markNow();
      let walked = 0;
      for (const tab of [a, b]) {
        const close = tab.client.events(() => {}, () => {}, () => {}, () => {});
        await new Promise((r) => setTimeout(r, 1_100));
        await settle(10);
        close();
        walked += await everySendOf(tab);
      }
      expect(walked, "the sends walked in the two tabs").toBeGreaterThan(200);
      const credentialed = server.sent.slice(theMark().sent).filter(carriesACredential);
      if (who === "the account") {
        const sent = credentialed.map((s) => ({ request: s.request, bearer: s.bearer, refreshToken: refreshTokenIn(s.body) }));
        expect(sent, "requests that carried a credential, after the store: each tab's one end, in place of its logout").toEqual([...THE_ONE_END, ...THE_ONE_END]);
        expect(server.sockets, "event sockets opened after the store").toEqual([]);
      } else {
        expect(credentialed.length, "the control: that session's sends go").toBeGreaterThan(0);
        expect(server.sockets, "the control: each tab's event socket opens").toEqual([SOCKET, SOCKET]);
      }
    }, 600_000);
  }
});

// ---- The registration's opening of the account it made ----

/** The server's rules a registration reads: the cost of its key derivation. */
const SIGN_UP_RULES = { kdfParams: { ...DEFAULT_KDF_PARAMS }, signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 } } as never;

/**
 * A server that takes a registration and answers with the keys it was sent, as an honest server answers it; [atAnswer]
 * runs once the account exists, before that answer.
 */
class RegistrationWire implements OnboardWire {
  sent: RegisterRequestV2 | null = null;
  atAnswer: () => Promise<void> = async () => {};
  newDevice(name: string): NewDevice {
    return { platform: "web", name, deviceSecret: "A".repeat(43) };
  }
  async prelogin(): Promise<never> {
    throw new Error("test: no sign-in here");
  }
  async signedLogin(): Promise<never> {
    throw new Error("test: no sign-in here");
  }
  async signupStart(): Promise<void> {}
  async signupVerify(): Promise<never> {
    throw new Error("test: no address check here");
  }
  async accountKeys(): Promise<never> {
    throw new Error("test: no read of the keys here");
  }
  async register(req: RegisterRequestV2): Promise<SessionResponseV2> {
    this.sent = req;
    await this.atAnswer();
    const accountKeys: AccountKeysV2 = {
      kdfSalt: req.kdfSalt, kdfParams: req.kdfParams, wrappedUvk: req.wrappedUvk, encryptedIdentitySeed: req.encryptedIdentitySeed, identityPub: req.identityPub,
      recoveryConfirmed: false, personalWrap: req.personalWrap, genesis: req.genesis,
    };
    return { userId: req.userId, deviceId: "d0000000-0000-4000-8000-000000000001", accessToken: "a", refreshToken: "r", accountKeys, role: "member", totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId: "kit-1" };
  }
}

/**
 * The registration's own opening of the account it made (vault/onboardflow.ts completeSignup), once the server answered
 * that the account exists: another tab stores card 1, naming that new account as the operator, at the answer, at the
 * ML-KEM key's derivation inside the opening, or at its account ID's derivation, before the personal vault's key. For
 * the account: nothing of it is opened and nothing is decrypted after the store, and the registration ends as it ends at
 * any refusal once the account exists, its kit handed on to be shown. The control: card 1 names bob again, and the
 * account opens.
 */
describe("the registration's opening of the account it made: a card naming that account stored at the registration's answer, or at a wait inside that opening", () => {
  const POINTS = [
    { at: "the registration's answer, before the opening", step: null },
    { at: "the ML-KEM key's derivation inside the opening", step: "account open" },
    { at: "the account ID's derivation inside the opening, before the personal vault's key", step: "account id" },
  ] as const;
  for (const p of POINTS) {
    for (const who of WHO) {
      it(`${p.at}: ${named(who)}`, async () => {
        const ctx = await pinnedContext();
        const wire = new RegistrationWire();
        // Card 1 names the account the registration made (with alice's signing key, since only the account named is
        // read), or bob again; then the mark.
        const store = async (): Promise<void> => {
          await anotherTabStores([card0, who === "the account" ? firstCard(bob, 1, card0, alice, wire.sent!.userId) : nextCard(1, card0, "someone else")]);
          markNow();
        };
        // The derivations inside the opening are also made by the registration itself, before it is sent: their step is
        // set once the account exists.
        wire.atAnswer = async () => {
          if (p.step === null) await store();
          else onStep(p.step, 1, store);
        };
        const r = await completeSignup({
          wire, pins: ctx.pins, origin: FIRST_ORIGIN, pin: ctx.pins.pinFor(FIRST_ORIGIN)!, policy: SIGN_UP_RULES, email: FIRST_EMAIL, displayName: "Alice", password: FIRST_PASSWORD,
          signupTicket: "ticket", ageConfirmed: true, deviceName: "Firefox", nowMs: Date.now(),
        });
        expect(wire.sent, "the fixture: the registration was sent").not.toBeNull();
        expect(storedOperator(ctx) === wire.sent?.userId, "the fixture: the card stored names the account the registration made").toBe(who === "the account");
        const decryptedAfter = seen.decrypted.slice(theMark().decrypted);
        if (who === "the account") {
          expect(r.kind, "the registration's end, as at any refusal once the account exists: its kit handed on").toBe("stored_unchecked");
          expect(seen.openedAccounts.length, "accounts opened").toBe(0);
          expect(decryptedAfter, "decryptions after the store").toEqual([]);
        } else {
          expect(r.kind, "the control: the account opens").toBe("registered");
          expect(seen.openedAccounts.length, "the control: accounts opened").toBe(1);
        }
        if (r.kind === "registered") wipeOpened(r.opened);
      }, 240_000);
    }
  }
});
