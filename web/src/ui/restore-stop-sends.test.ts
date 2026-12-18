import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient, sentRouteOf, type Tokens } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import { API_CLIENT_ROWS, leavesStoppedCopy, RENEWAL_ROUTE, type SendRow, stoppedCopySends, WIRE_API_ROWS } from "../api/sends";
import { WireApi } from "../api/wireclient";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { buildRegistration } from "../vault/registration";
import { markRestoreStop } from "../vault/restorestop";
import type { VaultStore } from "../vault/store";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createWebContext, endedCopyHold, type WebContext } from "./opensession";
import { abandonSignIn, beginSignIn, lockTabTokens, nameTypedAddress, revokeForSignOut, signInForm } from "./tabsession";
import { webStorage } from "./restorestop.testkit";
import { signedLoginAs } from "../testing/signedaccount.testkit";

/**
 * What a browser whose copy stopped after a jump of the server's counter (vault/restorestop.ts) still sends: the read of the account's keys, the logout, the session's end, the read of the account's reset
 * requests, the Cancel of one of them, and the renewing of the session's tokens behind one of those; nothing else, by any function of the transport or the wire client. Over the real
 * transport and its gate, with a server double that records every route and socket. A server that serves another page
 * is out of reach of every case here.
 */

const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const MARK = { at: 1, cursor: 10, served: 1_000_000_010 };
const KEYS = "GET /api/v1/account/keys";
const LOGOUT = "POST /api/v1/auth/logout";
const END = "POST /api/v1/auth/end-session";
const REFRESH = "POST /api/v1/auth/refresh";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;

/** The server double: every route (method and path) and socket; [answer] can answer a route itself. */
class RecordingServer {
  readonly routes: string[] = [];
  answer: ((route: string) => Response | null) | null = null;
  install(): void {
    const self = this;
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
      self.routes.push(route);
      const own = self.answer?.(route) ?? null;
      if (own !== null) return own;
      const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
      if (route.endsWith("/instance")) return json({ cards: BASE.slice(0, 2), rotations: [] });
      if (route.endsWith("/events/ticket")) return json({ ticket: "t" });
      return json({});
    });
    vi.stubGlobal(
      "WebSocket",
      class {
        onopen: (() => void) | null = null;
        onmessage: ((e: { data: string }) => void) | null = null;
        onclose: (() => void) | null = null;
        onerror: (() => void) | null = null;
        constructor(url: string) {
          self.routes.push(`WS ${new URL(url).pathname}`);
        }
        send(): void {}
        close(): void {}
      },
    );
  }
}

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

/** A context as App builds it, the origin's pin settled, bound to Alice's session; [screen] is App's screen for its hold. */
async function aliceContext(server: RecordingServer, screen?: () => { kind: string; store?: Pick<VaultStore, "readOnlyCopyReason"> }): Promise<WebContext> {
  let shown = false; // the pin settled before the vault was shown
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, memoryStorage(), null, undefined, screen ? () => (shown ? endedCopyHold(screen()) : null) : undefined);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  shown = true;
  ctx.client.boundUserId = ALICE;
  ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
  server.routes.length = 0;
  return ctx;
}

let server: RecordingServer;
beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  server = new RecordingServer();
  server.install();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("the sign-out and the lock of a stopped copy that holds a session", () => {
  it("the sign-out sends its logout and, the server answering it, reads as confirmed: no line that the server did not confirm it (a copy not stopped does the same)", async () => {
    const open = await aliceContext(server);
    expect(await revokeForSignOut(open.client, null)).toBe(true);
    expect(server.routes).toEqual([LOGOUT]);

    for (const screen of [undefined, () => ({ kind: "vault", store: { readOnlyCopyReason: () => "restored" as const } })]) {
      const ctx = await aliceContext(server, screen);
      markRestoreStop(ALICE, MARK);
      expect(await revokeForSignOut(ctx.client, null)).toBe(true);
      expect(server.routes).toEqual([LOGOUT]);
    }
    // App's sign-out says the server did not confirm it (REVOKE_UNCONFIRMED) only where this answer is false.
    const app = readFileSync(fileURLToPath(new URL("./App.tsx", import.meta.url)), "utf8");
    expect(app).toContain(": revoked ? lostCount : [lostCount, REVOKE_UNCONFIRMED].filter(Boolean).join(\" \");");
  });

  it("the lock sends the session's end and, the server answering it, reads as confirmed (a copy not stopped does the same)", async () => {
    const open = await aliceContext(server);
    const a = await lockTabTokens(open.client, { flush: null, flushWaitMs: 0, revoke: true });
    expect(await a.revoked).toBe(true);
    expect(server.routes).toEqual([END]);

    for (const screen of [undefined, () => ({ kind: "vault", store: { readOnlyCopyReason: () => "restored" as const } })]) {
      const ctx = await aliceContext(server, screen);
      markRestoreStop(ALICE, MARK);
      const r = await lockTabTokens(ctx.client, { flush: null, flushWaitMs: 0, revoke: true });
      expect(await r.revoked).toBe(true);
      expect(server.routes).toEqual([END]);
    }
  });
});

describe("the renewing of the session's tokens over a stopped copy", () => {
  /** The first request of [route] is answered 401 (the access token expired), the refresh with a new pair, then all 200. */
  const expiring = (route: string) => {
    let first = true;
    server.answer = (r) => {
      if (r === route && first) {
        first = false;
        return json({ error: "unauthorized" }, 401);
      }
      if (r === REFRESH) return json({ accessToken: "QUFBQg", refreshToken: "UlJSQg" });
      return null;
    };
  };

  it("behind an allowed request (the keys' read) it is sent, and the request is sent again; behind a refused one nothing leaves (a copy not stopped renews behind both)", async () => {
    expiring("GET /api/v1/account/devices");
    const open = await aliceContext(server);
    await open.wire.devices().catch(() => {});
    expect(server.routes.slice(0, 3)).toEqual(["GET /api/v1/account/devices", REFRESH, "GET /api/v1/account/devices"]);

    expiring(KEYS);
    const ctx = await aliceContext(server);
    markRestoreStop(ALICE, MARK);
    await ctx.wire.devices().catch(() => {});
    expect(server.routes).toEqual([]);
    await ctx.wire.accountKeys().catch(() => {});
    expect(server.routes).toEqual([KEYS, REFRESH, KEYS]);
  });

  /** Alice's context over a client whose pair is written through [onTokens], as App's is through its session record. */
  async function aliceContextWritingPair(onTokens: (t: Tokens | null) => void): Promise<WebContext> {
    const ctx = createWebContext(new ApiClient(ORIGIN, null, onTokens), ORIGIN, memoryStorage(), null);
    const g = await ctx.pins.begin(ORIGIN);
    if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
    ctx.pins.confirmTrustGate(g.ticket);
    ctx.client.boundUserId = ALICE;
    ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
    server.routes.length = 0;
    return ctx;
  }

  it("behind a refused request: the copy stops after that request's 401 came and before its renewing is sent, and nothing leaves after the stop (a copy not stopped renews and sends the request again)", async () => {
    for (const stops of [false, true]) {
      expiring("GET /api/v1/account/devices");
      let atStop: number | null = null;
      // The pair is written, with its mark, just before the renewing is sent: the stop comes at that moment.
      const ctx = await aliceContextWritingPair((t) => {
        if (stops && atStop === null && t?.refreshOutAt !== undefined) {
          markRestoreStop(ALICE, MARK);
          atStop = server.routes.length;
        }
      });
      await ctx.wire.devices().catch(() => {});
      if (!stops) {
        expect(server.routes, "a copy not stopped").toEqual(["GET /api/v1/account/devices", REFRESH, "GET /api/v1/account/devices"]);
        continue;
      }
      expect(atStop, "the stop came after the request's 401").toBe(1);
      expect(server.routes).toEqual(["GET /api/v1/account/devices"]);
    }
  });

  it("behind nothing (the tab's own second try of a renewing whose answer never came): over a stopped copy nothing leaves (a copy not stopped makes that try)", async () => {
    for (const stops of [false, true]) {
      let refreshes = 0;
      let first = true;
      server.answer = (r) => {
        if (r === KEYS && first) {
          first = false;
          return json({ error: "unauthorized" }, 401);
        }
        if (r === REFRESH && ++refreshes === 1) throw new TypeError("the renewing's answer never came");
        if (r === REFRESH) return json({ accessToken: "QUFBQg", refreshToken: "UlJSQg" });
        return null;
      };
      const ctx = await aliceContext(server);
      ctx.client.secondTryAfterMs = 30;
      await ctx.wire.accountKeys().catch(() => {});
      expect(server.routes, "the first renewing left behind the keys' read").toEqual([KEYS, REFRESH]);
      if (stops) markRestoreStop(ALICE, MARK);
      const atStop = server.routes.length;
      await new Promise((r) => setTimeout(r, 300));
      expect(server.routes.slice(atStop), stops ? "nothing after the stop" : "the tab's own second try").toEqual(stops ? [] : [REFRESH]);
      vi.stubGlobal("localStorage", webStorage());
    }
  });
});

describe("a flow under way carries the stop of the address that was typed (the transport alone, no form asking first)", () => {
  /** A context as the first screen has it: the pin settled, no session, the transport bound to none. */
  async function firstScreen(): Promise<WebContext> {
    const ctx = await aliceContext(server);
    ctx.client.boundUserId = null;
    ctx.client.setTokens(null);
    return ctx;
  }
  const sent = async (call: () => Promise<unknown>): Promise<string[]> => {
    server.routes.length = 0;
    await call().catch(() => {});
    return [...server.routes];
  };
  const PRELOGIN = "POST /api/v1/auth/prelogin";
  const LOGIN = "POST /api/v1/auth/login";

  it("a kit recovery's verify and commit, and a sign-up's three requests, for the address bound to a stopped account: nothing leaves (for an account not stopped each is sent)", async () => {
    const ctx = await firstScreen();
    const roads = (typed: string) => [
      async () => {
        const done = nameTypedAddress(ctx.client, { road: "kit_recovery", typed });
        try {
          return await sent(() => ctx.wire.recoverySelfVerify("alice@example.org", new Uint8Array(64).fill(1), ORIGIN));
        } finally {
          done();
        }
      },
      async () => {
        beginSignIn(ctx.client, { road: "kit_recovery", typed });
        return sent(() => ctx.wire.recoverySelfCommit("alice@example.org", { recoveryTicket: NONCE32 } as never, new Uint8Array(64).fill(1), ORIGIN));
      },
      async () => {
        const done = nameTypedAddress(ctx.client, { road: "sign_up", typed });
        try {
          return [...(await sent(() => ctx.wire.signupStart({ email: "alice@example.org", ageConfirmed: true }))), ...(await sent(() => ctx.wire.signupVerify("alice@example.org", "123456")))];
        } finally {
          done();
        }
      },
      async () => {
        beginSignIn(ctx.client, { road: "sign_up", typed });
        return sent(() => ctx.wire.register({} as never));
      },
    ];
    const BOB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
    markRestoreStop(ALICE, MARK);
    for (const road of roads(BOB)) expect((await road()).length).toBeGreaterThan(0);
    for (const road of roads(ALICE)) expect(await road()).toEqual([]);
  });

  it("a sign-in begun with the address bound to a stopped account: its prelogin and its login go, then nothing but the list (the instance's read refused); an account not stopped reads the instance", async () => {
    const ctx = await firstScreen();
    form(ctx, null);
    expect(await sent(() => ctx.wire.instance())).toEqual(["GET /api/v1/instance"]);
    markRestoreStop(ALICE, MARK);
    form(ctx, ALICE);
    expect(await sent(() => ctx.wire.instance())).toEqual([]);
    expect(await sent(() => ctx.wire.prelogin("alice@example.org"))).toEqual([PRELOGIN]);
    expect(await sent(() => signedLoginAs(ctx.wire, "alice@example.org", "x"))).toEqual([LOGIN]);
    expect(await sent(() => ctx.wire.accountKeys())).toEqual([KEYS]);
    expect(await sent(() => ctx.wire.devices())).toEqual([]);
    expect(await sent(() => ctx.wire.putRecovery({} as never, { signSecret: new Uint8Array(64).fill(1), userId: ALICE, origin: ORIGIN }))).toEqual([]);
  });

  it("the account a login answered for is read only to refuse: once it answered for a stopped account nothing but the list leaves, and its own sign-in routes are refused too (before the answer they went)", async () => {
    const ctx = await firstScreen();
    markRestoreStop(ALICE, MARK);
    const flow = beginSignIn(ctx.client, { road: "sign_in", typed: null });
    expect(await sent(() => ctx.wire.devices())).toEqual(["GET /api/v1/account/devices"]);
    expect(await sent(() => ctx.wire.prelogin("alice@example.org"))).toEqual([PRELOGIN]);
    flow.installed({ accessToken: "a", refreshToken: "r" }, ALICE);
    expect(await sent(() => ctx.wire.devices())).toEqual([]);
    expect(await sent(() => ctx.wire.prelogin("alice@example.org"))).toEqual([]);
    expect(await sent(() => ctx.wire.accountKeys())).toEqual([KEYS]);
  });

  it("over the real wire client, a login the server answers for a stopped account hands that account to the flow: from the answer on nothing but the list leaves (the same login answered for an account not stopped refuses nothing after it)", async () => {
    const ctx = await firstScreen();
    const reg = await buildRegistration({
      email: "alice@example.org", displayName: "Alice", password: "correct horse battery", kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
      device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
    });
    const r = reg.request;
    const keys = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
    const answeredFor = (userId: string) => {
      server.answer = (route) => (route === LOGIN ? json({ userId, deviceId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd", accessToken: "QUFBQQ", refreshToken: "UlJSUg", accountKeys: keys, role: "member", totpEnrolled: false, mustEnrollTotp: false }) : null);
    };
    markRestoreStop(ALICE, MARK);
    const BOB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
    for (const [userId, after] of [
      [BOB, ["GET /api/v1/account/devices"]],
      [ALICE, []],
    ] as const) {
      ctx.client.boundUserId = null;
      ctx.client.setTokens(null);
      const flow = beginSignIn(ctx.client, { road: "sign_in", typed: null });
      expect(await sent(() => ctx.wire.devices()), "before the answer").toEqual(["GET /api/v1/account/devices"]);
      answeredFor(userId);
      expect(await sent(() => signedLoginAs(ctx.wire, "alice@example.org", "x", { installed: flow.installed }))).toEqual([LOGIN]);
      server.answer = null;
      expect(await sent(() => ctx.wire.devices()), userId).toEqual(after);
      expect(await sent(() => ctx.wire.accountKeys())).toEqual([KEYS]);
    }
  });

  it("the names hold only under the binding they were named under: after the flow's way out rebinds the client, or the name is taken away, what follows is not refused for them", async () => {
    const ctx = await firstScreen();
    markRestoreStop(ALICE, MARK);
    const flow = beginSignIn(ctx.client, { road: "kit_recovery", typed: ALICE });
    expect(await sent(() => ctx.wire.instance())).toEqual([]);
    void abandonSignIn(ctx.client, flow);
    expect(await sent(() => ctx.wire.instance())).toEqual(["GET /api/v1/instance"]);
    const done = nameTypedAddress(ctx.client, { road: "sign_up", typed: ALICE });
    expect(await sent(() => ctx.wire.instance())).toEqual([]);
    done();
    expect(await sent(() => ctx.wire.instance())).toEqual(["GET /api/v1/instance"]);
  });

  /** A sign-in form's submit for the typed address bound to [typed]. */
  function form(ctx: WebContext, typed: string | null): void {
    signInForm(ctx.client, () => false).submit(typed);
  }
});

const ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
/** A request's id as the server lists it (`b64_16`): the one id the veto's route takes over a stopped copy. */
const REQUEST_ID = "AAECAwQFBgcICQoLDA0ODw";

/** The rows that are no request of their own: a hook the session sets, the transport's own state, or a value made here. */
const NOT_CALLED = new Set([
  "trafficGate",
  "stoppedCopyGate",
  "operatorCheck",
  "onUpgradeRequired",
  "onRefreshRefused",
  "keepUnconfirmed",
  "isKeptUnconfirmed",
  "sharedRecord",
  "onEndedElsewhere",
  "onRefusedIds",
  "dropOnRefusedIds",
  "setTokens",
  "useSessionTokens",
  "getTokens",
  "assertTrafficAllowed",
  "cutLiveTraffic",
  "handedOn",
  "holdsSessionOf",
]);

/** The walk's arguments: five ids for every function, but for those that need a route or a file of their own. */
const ARGS: Record<string, unknown[]> = {
  fetchStatic: ["/downloads/manifest.json"],
  sendRequest: ["GET", "/api/v1/sync"],
  requestBytes: ["GET", `/api/v1/attachments/${ID}`],
  adminEscrowDrill: ["{}"],
  fullLog: [ID, null, 1],
  vetoRecoveryRequest: [REQUEST_ID, "statement"],
  // The proved calls: a fresh 64-byte sign secret each time (each call zeroes the one it is given), a 32-byte nonce and
  // the canonical origin, so each reaches its send.
  get signedLogin() {
    return ["alice@example.org", NONCE32, new Uint8Array(64).fill(1), ORIGIN, "x"];
  },
  get provedReauth() {
    return ["PUT", "/account/require-link", {}, { enabled: true }, new Uint8Array(64).fill(1), ID, ORIGIN];
  },
  get provedWithNonce() {
    return ["POST", "/recovery/self/verify", "recovery-verify", "alice@example.org", NONCE32, { email: "alice@example.org" }, new Uint8Array(64).fill(1), ORIGIN];
  },
  // The re-authenticated routes, each over provedReauth with its own fresh proof key.
  get changePassword() {
    return [{}, prover()];
  },
  get putRecovery() {
    return [{}, prover()];
  },
  get revokeDevice() {
    return [ID, prover()];
  },
  get setRequireLink() {
    return [true, prover()];
  },
  get totpSetup() {
    return [prover()];
  },
  get totpDisable() {
    return ["123456", prover()];
  },
  get deleteAccountWithLeaves() {
    return [{ confirmEmail: "alice@example.org", leaves: [] }, prover()];
  },
  // The kit's calls: the email, a fresh 64-byte kit sign secret and the canonical origin; the commit names a 32-byte ticket.
  get recoverySelfVerify() {
    return ["alice@example.org", new Uint8Array(64).fill(1), ORIGIN];
  },
  get recoverySelfCommit() {
    return ["alice@example.org", { recoveryTicket: NONCE32 }, new Uint8Array(64).fill(1), ORIGIN];
  },
  get recoverySelfSetup() {
    return [{}, prover()];
  },
};

/** A proof key the walk hands a re-authenticated route: a fresh 64-byte secret, the walk id and the canonical origin. */
function prover(): { signSecret: Uint8Array; userId: string; origin: string } {
  return { signSecret: new Uint8Array(64).fill(1), userId: ID, origin: ORIGIN };
}

/** 32 bytes of 7 as unpadded base64url: a nonce of the length a proof takes. */
const NONCE32 = "BwcH".repeat(10) + "Bwc";

/** A route of the API with the walk's id in it: "GET /x/:id" is "GET /api/v1/x/<id>" (a recovery request's: its own id). */
const api = (t: string): string => t.replace(" /", " /api/v1/").replace("/recovery/requests/:id/", `/recovery/requests/${REQUEST_ID}/`).replace(/:id/g, ID);

/** What each function of the rows sends when the walk calls it on a copy that is not stopped. */
const TABLE: Record<string, string[]> = {
  "client.accountDeletePreview": [api("GET /account/delete/preview")],
  "client.accountKeys": [KEYS],
  "client.accountState": [api("GET /account/state")],
  "client.adminAudit": [api("GET /admin/audit")],
  "client.adminDevices": [api("GET /admin/users/:id/devices")],
  "client.adminDisableUser": [api("POST /admin/users/:id/disable")],
  "client.adminEscrowDrill": [api("POST /admin/escrow/drill")],
  "client.adminInvite": [api("POST /admin/users")],
  "client.adminPolicy": [api("GET /admin/policy")],
  "client.adminRevokeDevice": [api("POST /admin/devices/:id/revoke")],
  "client.adminSetPolicy": [api("PUT /admin/policy")],
  "client.adminStatus": [api("GET /admin/status")],
  "client.adminUserEscrow": [api("GET /admin/users/:id/escrow")],
  "client.adminUsers": [api("GET /admin/users")],
  // An old road whose body would carry a key of the old sign-in form refuses before anything is sent: it sends nothing.
  "client.changePassword": [],
  "client.clientPolicy": [api("GET /client-policy")],
  "client.createVault": [api("POST /vaults")],
  "client.deleteAccount": [api("POST /account/delete")],
  "client.deleteTransferOffer": [api("DELETE /vaults/:id/transfer")],
  "client.deleteVault": [api("POST /vaults/:id/delete")],
  "client.deleteVaultMember": [api("DELETE /vaults/:id/members/:id")],
  "client.deletedVaults": [api("GET /vaults/deleted")],
  "client.endSession": [END],
  "client.events": [api("POST /events/ticket"), "WS /api/v1/events"],
  "client.fetchStatic": ["GET /downloads/manifest.json"],
  "client.hibpRange": [api("GET /hibp/range/:id")],
  "client.leaveVault": [api("POST /vaults/:id/leave")],
  // An old road whose body would carry a key of the old sign-in form refuses before anything is sent: it sends nothing.
  "client.login": [],
  "client.logout": [LOGOUT],
  "client.postTransferAccept": [api("POST /vaults/:id/transfer/accept")],
  "client.postTransferOffer": [api("POST /vaults/:id/transfer")],
  "client.postVaultMember": [api("POST /vaults/:id/members")],
  "client.prelogin": [api("POST /auth/prelogin")],
  "client.putAccountState": [api("PUT /account/state")],
  "client.recoveryPubkey": [api("GET /recovery-pubkey")],
  "client.recoverySelfCommit": [],
  "client.recoverySelfConfirm": [api("POST /recovery/self/confirm")],
  "client.recoverySelfSetup": [],
  "client.recoverySelfVerify": [],
  "client.register": [api("POST /auth/register")],
  "client.requestBytes": [api("GET /attachments/:id")],
  "client.restoreVault": [api("POST /vaults/:id/restore")],
  "client.sendRequest": [api("GET /sync")],
  "client.setVaultMemberRole": [api("PUT /vaults/:id/members/:id")],
  "client.totpConfirm": [api("POST /account/totp/confirm")],
  "client.totpStatus": [api("GET /account/totp")],
  "client.updateVaultMeta": [api("PUT /vaults/:id/meta")],
  "client.vaultMembers": [api("GET /vaults/:id/members")],
  "wire.accountKeys": [KEYS],
  "wire.accountState": [api("GET /account/state")],
  "wire.appendLog": [api("POST /vaults/:id/log")],
  "wire.changePassword": [api("POST /account/challenge")],
  "wire.clientPolicy": [api("GET /client-policy")],
  "wire.deleteAccountWithLeaves": [api("POST /account/challenge")],
  "wire.deletePreview": [api("GET /account/delete/preview")],
  "wire.deletedItems": [api("GET /items/deleted")],
  "wire.deletedVaults": [api("GET /vaults/deleted")],
  "wire.devices": [api("GET /account/devices")],
  "wire.downloadAttachment": [api("GET /attachments/:id")],
  "wire.fullLog": [api("GET /vaults/:id/log")],
  "wire.instance": [api("GET /instance")],
  "wire.itemVersions": [api("GET /items/:id/versions")],
  "wire.logPage": [api("GET /vaults/:id/log")],
  // The old password login fails closed the same way: it sends nothing.
  "wire.login": [],
  "wire.signedLogin": [api("POST /auth/login")],
  "wire.challenge": [api("POST /account/challenge")],
  // The walk's server serves no nonce for the challenge, so the proved send stops there: nothing is signed.
  "wire.provedReauth": [api("POST /account/challenge")],
  "wire.provedWithNonce": [api("POST /recovery/self/verify")],
  "wire.members": [api("GET /vaults/:id/members")],
  "wire.newDevice": [],
  "wire.prelogin": [api("POST /auth/prelogin")],
  "wire.purgeItem": [api("POST /items/:id/purge")],
  "wire.pushMutations": [api("POST /sync/push")],
  "wire.putAccountState": [api("PUT /account/state")],
  "wire.putEscrowSelf": [api("PUT /escrow/self")],
  "wire.putRecovery": [api("POST /account/challenge")],
  "wire.putSelfWrap": [api("PUT /vaults/:id/grant/self-wrap")],
  "wire.putUsage": [api("PUT /usage")],
  "wire.putVaultMeta": [api("PUT /vaults/:id/meta")],
  "wire.recoveryPubkey": [api("GET /recovery-pubkey")],
  "wire.recoveryRequests": [api("GET /account/recovery-requests")],
  "wire.recoverySelfCommit": [api("POST /recovery/self/commit")],
  "wire.recoverySelfConfirm": [api("POST /recovery/self/confirm")],
  "wire.recoverySelfSetup": [api("POST /account/challenge")],
  "wire.recoverySelfVerify": [api("POST /auth/prelogin")],
  "wire.register": [api("POST /auth/register")],
  "wire.restoreItem": [api("POST /items/:id/restore")],
  "wire.revokeDevice": [api("POST /account/challenge")],
  "wire.setRequireLink": [api("POST /account/challenge")],
  "wire.signupStart": [api("POST /signup/start")],
  "wire.signupVerify": [api("POST /signup/verify")],
  "wire.sync": [api("GET /sync")],
  "wire.totpDisable": [api("POST /account/challenge")],
  "wire.totpSetup": [api("POST /account/challenge")],
  "wire.uploadAttachment": [api("POST /attachments/:id")],
  "wire.usage": [api("GET /usage")],
  "wire.vetoRecoveryRequest": [api("POST /recovery/requests/:id/veto")],
};

/** Calls every function of the rows once, each alone, and records the routes and sockets each one sent. */
async function walk(ctx: WebContext): Promise<Record<string, string[]>> {
  const seen: Record<string, string[]> = {};
  for (const [label, target, rows] of [["client", ctx.client, API_CLIENT_ROWS], ["wire", ctx.wire, WIRE_API_ROWS]] as const) {
    for (const name of Object.keys(rows)) {
      if (NOT_CALLED.has(name)) continue;
      const fn = (target as unknown as Record<string, unknown>)[name];
      expect(typeof fn, `${label}.${name}`).toBe("function");
      ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
      server.routes.length = 0;
      try {
        const r: unknown = (fn as (...a: unknown[]) => unknown).apply(target, ARGS[name] ?? [ID, ID, ID, ID, ID]);
        if (typeof r === "function") {
          await new Promise((res) => setTimeout(res, 50));
          (r as () => void)(); // the events subscription's close
        } else await Promise.race([Promise.resolve(r).catch(() => {}), new Promise((res) => setTimeout(res, 2_000))]);
      } catch {
        /* refused, or its arguments refused before anything was sent */
      }
      await new Promise((res) => setTimeout(res, 0));
      seen[`${label}.${name}`] = [...server.routes];
    }
  }
  return seen;
}

/** The private helpers of the two classes: no row of their own, reached only through the functions of the rows. */
const PRIVATE: Record<"client" | "wire", string[]> = {
  client: ["afterRefresh", "asKept", "cardBeforeCredential", "clearSecondTry", "emitRefused", "endOrphaned", "endOrphanedAnswer", "json", "keepForNextSignIn", "limited", "markKept", "postEndSession", "raw", "rawBytes", "rawBytesSend", "rawSend", "refreshExclusive", "refreshNow", "refreshSend", "refuseOperator", "refuseWire", "reported", "scheduleSecondTry", "send", "session", "spendable", "text", "throwApiError", "tryRefresh"],
  wire: ["assertAnsweredKdf", "call", "callKeeping", "loginBody", "loginTaken", "ok", "pagedList", "reported", "sendProved", "signed"],
};

describe("the walk: every function of the transport and of the wire client", () => {
  it("is counted against the rows of the tables, both ways", () => {
    for (const [label, cls, rows, instance] of [
      ["client", ApiClient, API_CLIENT_ROWS, new ApiClient(ORIGIN)],
      ["wire", WireApi, WIRE_API_ROWS, new WireApi(new ApiClient(ORIGIN))],
    ] as const) {
      const proto = Object.getOwnPropertyNames(cls.prototype).filter((n) => n !== "constructor" && typeof Object.getOwnPropertyDescriptor(cls.prototype, n)!.value === "function");
      const named = new Set(Object.keys(rows));
      expect(proto.filter((n) => !named.has(n)).sort(), `${label}: functions with no row`).toEqual(PRIVATE[label]);
      for (const n of named) expect(proto.includes(n) || NOT_CALLED.has(n) || n in instance, `${label}.${n}`).toBe(true);
    }
  });

  it("the list is exactly the allowed rows' routes, each allowed row is held to its route, and a row cannot be written without its class", () => {
    expect(stoppedCopySends()).toEqual(["GET /account/keys", "GET /account/recovery-requests", "POST /auth/end-session", "POST /auth/logout", "POST /recovery/requests/:id/veto"]);
    expect(RENEWAL_ROUTE).toBe("POST /auth/refresh");
    for (const [label, rows] of [["client", API_CLIENT_ROWS], ["wire", WIRE_API_ROWS]] as const) {
      for (const [name, row] of Object.entries(rows) as [string, SendRow][]) {
        if (row.stopped.overStoppedCopy === "allowed") expect(TABLE[`${label}.${name}`], `${label}.${name}`).toEqual([api(row.stopped.route)]);
      }
    }
    // @ts-expect-error a row without its class over a stopped copy does not pass the type check
    const unclassed: SendRow = { changesAVault: false, why: "a read" };
    expect(unclassed.changesAVault).toBe(false);
  });

  it("over a stopped copy: nothing but the list leaves (the keys' read, the logout, the session's end, the read of the reset requests and the Cancel of one), the event socket and the download list included", async () => {
    const ctx = await aliceContext(server);
    markRestoreStop(ALICE, MARK);
    const seen = await walk(ctx);
    const left = Object.entries(seen).filter(([, r]) => r.length > 0);
    expect(Object.fromEntries(left)).toEqual({
      "client.accountKeys": [KEYS],
      "client.logout": [LOGOUT],
      "client.endSession": [END],
      "wire.accountKeys": [KEYS],
      "wire.recoveryRequests": [api("GET /account/recovery-requests")],
      "wire.vetoRecoveryRequest": [api("POST /recovery/requests/:id/veto")],
    });
  }, 300_000);

  it("its twin over a copy that is not stopped: every route of the table leaves", async () => {
    const ctx = await aliceContext(server);
    const seen = await walk(ctx);
    expect(seen).toEqual(TABLE);
    // Every row of the tables but those that are no request of their own is walked.
    const rows = [...Object.keys(API_CLIENT_ROWS).map((n) => `client.${n}`), ...Object.keys(WIRE_API_ROWS).map((n) => `wire.${n}`)].filter((n) => !NOT_CALLED.has(n.split(".")[1]!));
    expect(Object.keys(TABLE).sort()).toEqual(rows.sort());
  }, 300_000);
});

describe("the Cancel's route over a stopped copy takes exactly one request id (decided on 26 November 2026)", () => {
  const VETO = (id: string): string => `POST /recovery/requests/${id}/veto`;
  const route = (r: string, behind: string | null = null) => leavesStoppedCopy({ route: r, behind });

  it("a request's id of 22 characters that decodes to 16 bytes: the Cancel and the list's read leave", () => {
    expect(route(VETO(REQUEST_ID))).toBe(true);
    expect(route(VETO(encodeURIComponent(REQUEST_ID).replace("A", "%41"))), "an id written with an escape, decoded").toBe(true);
    expect(route("GET /account/recovery-requests")).toBe(true);
  });

  it("refused: an id of 21 or 23 characters, `..`, an id with a second segment, the veto's path read by GET, the request's poll and commit", () => {
    expect(route(VETO(REQUEST_ID)), "beside the one form that leaves").toBe(true);
    expect(route(VETO(REQUEST_ID.slice(0, 21))), "21 characters").toBe(false);
    expect(route(VETO(`${REQUEST_ID}A`)), "23 characters").toBe(false);
    expect(route(VETO("..")), "..").toBe(false);
    expect(route(VETO(`${REQUEST_ID}/${REQUEST_ID}`)), "a second segment").toBe(false);
    expect(route(VETO(`${REQUEST_ID}%2F`)), "a second segment, escaped").toBe(false);
    expect(route(VETO("AAECAwQFBgcICQoLDA0ODx")), "22 characters that are not canonical").toBe(false);
    expect(route(VETO(ID)), "an id of another grammar").toBe(false);
    expect(route(VETO("%E0%A4%A")), "an escape that does not decode").toBe(false);
    expect(route(VETO(":id")), "the row's own pattern").toBe(false);
    expect(route(`GET /recovery/requests/${REQUEST_ID}/veto`), "GET on the veto's path").toBe(false);
    expect(route(`POST /recovery/requests/${REQUEST_ID}/poll`), "the poll").toBe(false);
    expect(route(`POST /recovery/requests/${REQUEST_ID}/commit`), "the commit").toBe(false);
    expect(route(`${VETO(REQUEST_ID)}/`), "a trailing slash").toBe(false);
  });

  it("the renewing behind a Cancel is let through; behind a Cancel the route refuses, not", () => {
    expect(route(RENEWAL_ROUTE, VETO(REQUEST_ID))).toBe(true);
    expect(route(RENEWAL_ROUTE, "GET /account/recovery-requests")).toBe(true);
    for (const refused of [VETO(REQUEST_ID.slice(0, 21)), VETO(".."), `GET /recovery/requests/${REQUEST_ID}/veto`, `POST /recovery/requests/${REQUEST_ID}/poll`]) {
      expect(route(RENEWAL_ROUTE, refused), refused).toBe(false);
    }
  });

  it("a request is matched as the app builds it: under exactly `/api/v1` and with its query, so a query or another version prefix leaves no stopped copy, nor does the renewing behind one", () => {
    // As the transport reads a request it sends (api/client.ts send): the route of its URL, then the stop's match.
    const sent = (method: string, path: string, behind: string | null = null) => leavesStoppedCopy(sentRouteOf(ORIGIN + path, method, behind));
    const veto = `/api/v1/recovery/requests/${REQUEST_ID}/veto`;
    for (const [method, path] of [["POST", veto], ["GET", "/api/v1/account/recovery-requests"], ["GET", "/api/v1/account/keys"], ["POST", "/api/v1/auth/logout"], ["POST", "/api/v1/auth/end-session"]] as const) {
      expect(sent(method, path), `${method} ${path}, as the app builds it`).toBe(true);
    }
    for (const [method, path] of [
      ["POST", `${veto}?x=1`],
      ["POST", `${veto}?`],
      ["GET", "/api/v1/account/recovery-requests?since=1"],
      ["GET", "/api/v2/account/recovery-requests"],
      ["POST", `/api/v2/recovery/requests/${REQUEST_ID}/veto`],
      ["GET", "/api/v1/account/keys?x=1"],
      ["POST", "/api/v1/auth/logout?x"],
    ] as const) {
      expect.soft(sent(method, path), `${method} ${path}`).toBe(false);
    }
    expect.soft(sentRouteOf(`${ORIGIN}${veto}?x=1#y`, "POST").route, "the query up to the fragment").toBe(`POST /recovery/requests/${REQUEST_ID}/veto?x=1`);
    expect.soft(sentRouteOf(`${ORIGIN}${veto}#y?x`, "POST").route, "a `?` in the fragment is no query").toBe(`POST /recovery/requests/${REQUEST_ID}/veto`);
    expect.soft(sentRouteOf(`${ORIGIN}/api/v2/account/keys`, "GET").route, "another prefix stays as it is").toBe("GET /api/v2/account/keys");
    // The renewing is sent behind the route of the request it renews for.
    const renewing = (behindPath: string) => sent("POST", "/api/v1/auth/refresh", sentRouteOf(ORIGIN + behindPath, "POST").route);
    expect(renewing(veto), "behind the Cancel as the app builds it").toBe(true);
    expect.soft(renewing(`${veto}?x=1`), "behind the Cancel with a query").toBe(false);
  });

  it("over the real transport: the Cancel leaves a stopped copy, and so does the renewing behind it, then the Cancel again; a poll does not", async () => {
    const ctx = await aliceContext(server);
    markRestoreStop(ALICE, MARK);
    let first = true;
    const veto = api("POST /recovery/requests/:id/veto");
    server.answer = (r) => {
      if (r === veto && first) {
        first = false;
        return json({ error: "unauthorized" }, 401);
      }
      if (r === REFRESH) return json({ accessToken: "QUFBQg", refreshToken: "UlJSQg" });
      return r === veto ? new Response(null, { status: 204 }) : null;
    };
    await ctx.wire.vetoRecoveryRequest(REQUEST_ID, "statement");
    expect(server.routes).toEqual([veto, REFRESH, veto]);
    server.routes.length = 0;
    await ctx.wire.vetoRecoveryRequest(REQUEST_ID.slice(0, 21), "statement").catch(() => {});
    await ctx.client.sendRequest("POST", `/api/v1/recovery/requests/${REQUEST_ID}/poll`).catch(() => {});
    expect(server.routes, "refused by the route: nothing leaves").toEqual([]);
  });
});
