// AndvariApi engine tests (node --test, chrome-free — the manifest version is injected via the
// constructor and fetch is global/mockable). Covers the E1-2 header, the E1-9/AM1 refresh state
// machine, the AM6 single-flight, and the E1-3 ApiError parse. api.ts type-strips under node
// because it has no runtime imports (KdfParams is an `import type`) and no parameter properties.
import { strict as assert } from "node:assert";
import { afterEach, test } from "node:test";
import {
  AndvariApi,
  ApiError,
  AUTO_LOCK_MAX_SECONDS,
  CLIPBOARD_CLEAR_MAX_SECONDS,
  clampAutoLockSeconds,
  clampClipboardClearSeconds,
  RefreshUnansweredError,
} from "./api.ts";
import { authSignKeypair } from "./crypto.ts";

// A minimal Response stand-in. `json`-mode bodies parse; `text`-mode bodies make .json() throw
// (a non-JSON error body — the http_<status>/statusText fallback path).
function jsonResp(status: number, body: unknown): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    statusText: `HTTP ${status}`,
    json: async () => body,
    text: async () => JSON.stringify(body),
  } as unknown as Response;
}
function textResp(status: number, body: string): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    statusText: `HTTP ${status}`,
    json: async () => {
      throw new SyntaxError("not json");
    },
    text: async () => body,
  } as unknown as Response;
}

const realFetch = globalThis.fetch;
afterEach(() => {
  globalThis.fetch = realFetch;
});

const OK_SYNC = { rev: 0, vaults: [], grants: [], items: [] };

test("E1-2: sends X-Andvari-Client: extension/<version> on a json call AND the refresh POST", async () => {
  const calls: { url: string; headers: Record<string, string> }[] = [];
  let syncSeen = 0;
  globalThis.fetch = (async (url: string, init: { headers: Record<string, string> }) => {
    calls.push({ url, headers: init.headers });
    if (url.includes("/sync")) return ++syncSeen === 1 ? jsonResp(401, { error: "expired" }) : jsonResp(200, OK_SYNC);
    if (url.includes("/refresh")) return jsonResp(200, { accessToken: "a2", refreshToken: "r2" });
    throw new Error("unexpected " + url);
  }) as unknown as typeof fetch;

  const api = new AndvariApi("https://x", "1.2.3");
  api.setTokens("a1", "r1");
  await api.sync(0); // 401 → refresh → retry, so both header sites are exercised
  const syncCall = calls.find((c) => c.url.includes("/sync"))!;
  const refreshCall = calls.find((c) => c.url.includes("/refresh"))!;
  assert.equal(syncCall.headers["X-Andvari-Client"], "extension/1.2.3");
  assert.equal(refreshCall.headers["X-Andvari-Client"], "extension/1.2.3");
});

test("constructor default: no clientVersion → extension/0.0.0", async () => {
  let seen = "";
  globalThis.fetch = (async (_url: string, init: { headers: Record<string, string> }) => {
    seen = init.headers["X-Andvari-Client"];
    return jsonResp(200, { serverTime: 1 });
  }) as unknown as typeof fetch;
  await new AndvariApi("https://x").clientPolicy();
  assert.equal(seen, "extension/0.0.0");
});

test("E1-9: 401 → ONE rotation → retry with the fresh access token; onTokensChanged fired", async () => {
  const changes: { access: string | null; refresh: string | null }[] = [];
  let sawFreshAccess = false;
  globalThis.fetch = (async (url: string, init: { headers: Record<string, string> }) => {
    if (url.includes("/sync")) {
      if (init.headers["authorization"] === "Bearer a2") {
        sawFreshAccess = true;
        return jsonResp(200, OK_SYNC);
      }
      return jsonResp(401, { error: "expired" });
    }
    if (url.includes("/refresh")) return jsonResp(200, { accessToken: "a2", refreshToken: "r2" });
    throw new Error("unexpected " + url);
  }) as unknown as typeof fetch;

  const api = new AndvariApi("https://x", "1.2.3");
  api.onTokensChanged = () => void changes.push(api.getTokens());
  api.setTokens("a1", "r1");
  await api.sync(0);
  assert.ok(sawFreshAccess, "the retry used the rotated access token");
  assert.deepEqual(changes.at(-1), { access: "a2", refresh: "r2" });
});

test("AM1: consume-persist ordering — onTokensChanged sees refresh===null BEFORE the refresh POST", async () => {
  const observed: (string | null)[] = [];
  let refreshStarted = false;
  const api = new AndvariApi("https://x", "1.2.3");
  api.onTokensChanged = () => void observed.push(api.getTokens().refresh);
  globalThis.fetch = (async (url: string) => {
    if (url.includes("/sync")) return refreshStarted ? jsonResp(200, OK_SYNC) : jsonResp(401, { error: "expired" });
    if (url.includes("/refresh")) {
      refreshStarted = true;
      assert.deepEqual(observed, [null], "the consumed (refresh:null) state was persisted before the POST");
      return jsonResp(200, { accessToken: "a2", refreshToken: "r2" });
    }
    throw new Error("unexpected " + url);
  }) as unknown as typeof fetch;
  api.setTokens("a1", "r1");
  await api.sync(0);
  assert.deepEqual(observed, [null, "r2"], "then the success set fires with the new refresh token");
});

test("AM6: two concurrent 401s produce exactly ONE refresh POST (single-flight)", async () => {
  let refreshPosts = 0;
  let syncCalls = 0;
  globalThis.fetch = (async (url: string) => {
    if (url.includes("/sync")) {
      syncCalls++;
      return syncCalls <= 2 ? jsonResp(401, { error: "expired" }) : jsonResp(200, OK_SYNC);
    }
    if (url.includes("/refresh")) {
      refreshPosts++;
      await new Promise((r) => setTimeout(r, 10)); // stay in-flight while the 2nd 401 lands
      return jsonResp(200, { accessToken: "a2", refreshToken: "r2" });
    }
    throw new Error("unexpected " + url);
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.2.3");
  api.setTokens("a1", "r1");
  await Promise.all([api.sync(0), api.sync(0)]);
  assert.equal(refreshPosts, 1, "the single-use refresh token was spent exactly once");
});

test("E1-9: refresh 503 → refresh token RESTORED + notified; a later refresh reuses the SAME token", async () => {
  const changes: (string | null)[] = [];
  const refreshBodies: string[] = [];
  let failNext = true;
  const api = new AndvariApi("https://x", "1.2.3");
  api.onTokensChanged = () => void changes.push(api.getTokens().refresh);
  globalThis.fetch = (async (url: string, init: { headers: Record<string, string>; body: string }) => {
    if (url.includes("/sync")) return init.headers["authorization"] === "Bearer a2" ? jsonResp(200, OK_SYNC) : jsonResp(401, { error: "expired" });
    if (url.includes("/refresh")) {
      refreshBodies.push(JSON.parse(init.body).refreshToken);
      if (failNext) {
        failNext = false;
        return jsonResp(503, { error: "unavailable", message: "busy" });
      }
      return jsonResp(200, { accessToken: "a2", refreshToken: "r2" });
    }
    throw new Error("unexpected " + url);
  }) as unknown as typeof fetch;
  api.setTokens("a1", "r1");
  // The server's own answer for the moment: a renewal not done, never the request's 401 (read as the session's end).
  await assert.rejects(api.sync(0), (e: unknown) => e instanceof RefreshUnansweredError && e.kind === "unavailable");
  assert.equal(api.getTokens().refresh, "r1", "the transient failure restored the refresh token");
  assert.ok(changes.includes("r1"), "onTokensChanged fired on the restore");
  await api.sync(0); // now the refresh succeeds using the restored token
  assert.deepEqual(refreshBodies, ["r1", "r1"], "the later refresh reused the same, still-valid token");
});

test("E1-9: refresh network throw → the token is kept in memory for its one more try, and no record keeps it", async () => {
  const changes: (string | null)[] = [];
  const api = new AndvariApi("https://x", "1.2.3");
  api.onTokensChanged = () => void changes.push(api.getTokens().refresh);
  globalThis.fetch = (async (url: string) => {
    if (url.includes("/sync")) return jsonResp(401, { error: "expired" });
    if (url.includes("/refresh")) throw new TypeError("Failed to fetch");
    throw new Error("unexpected " + url);
  }) as unknown as typeof fetch;
  api.setTokens("a1", "r1");
  await assert.rejects(api.sync(0), (e: unknown) => e instanceof RefreshUnansweredError && e.kind === "unanswered");
  assert.equal(api.getTokens().refresh, null, "the server may have taken it: handed to no record");
  assert.ok(!changes.includes("r1"), "no record was written with it");
});

test("E1-9: refresh 401 → BOTH tokens cleared + notified (definitive death)", async () => {
  const changes: { access: string | null; refresh: string | null }[] = [];
  const api = new AndvariApi("https://x", "1.2.3");
  api.onTokensChanged = () => void changes.push(api.getTokens());
  globalThis.fetch = (async (url: string) => {
    if (url.includes("/sync")) return jsonResp(401, { error: "expired" });
    if (url.includes("/refresh")) return jsonResp(401, { error: "invalid_grant", message: "refused" });
    throw new Error("unexpected " + url);
  }) as unknown as typeof fetch;
  api.setTokens("a1", "r1");
  await assert.rejects(api.sync(0));
  assert.deepEqual(api.getTokens(), { access: null, refresh: null });
  assert.deepEqual(changes.at(-1), { access: null, refresh: null });
});

test("eventsTicket: POSTs /api/v1/events/ticket with the Bearer + client headers; returns the body", async () => {
  let seen: { url: string; method: string; headers: Record<string, string> } | undefined;
  globalThis.fetch = (async (url: string, init: { method: string; headers: Record<string, string> }) => {
    seen = { url, method: init.method, headers: init.headers };
    return jsonResp(200, { ticket: "tick-1", expiresInSeconds: 30 });
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.2.3");
  api.setTokens("a1", "r1");
  const t = await api.eventsTicket();
  assert.deepEqual(t, { ticket: "tick-1", expiresInSeconds: 30 });
  assert.equal(seen!.url, "https://x/api/v1/events/ticket");
  assert.equal(seen!.method, "POST");
  assert.equal(seen!.headers["authorization"], "Bearer a1");
  assert.equal(seen!.headers["X-Andvari-Client"], "extension/1.2.3");
});

test("sign-out revocation: logout POSTs /auth/logout with Bearer + client headers; text body tolerated", async () => {
  let seen: { url: string; method: string; headers: Record<string, string> } | undefined;
  globalThis.fetch = (async (url: string, init: { method: string; headers: Record<string, string> }) => {
    seen = { url, method: init.method, headers: init.headers };
    return textResp(200, "ok"); // the server answers plain text, not JSON — logout must not parse
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.2.3");
  api.setTokens("a1", "r1");
  assert.equal(await api.logout(), true);
  assert.equal(seen!.url, "https://x/api/v1/auth/logout");
  assert.equal(seen!.method, "POST");
  assert.equal(seen!.headers["authorization"], "Bearer a1");
  assert.equal(seen!.headers["X-Andvari-Client"], "extension/1.2.3");
});

test("sign-out revocation: an expired access token rotates ONCE so the revoke still lands", async () => {
  const logoutAuths: (string | undefined)[] = [];
  globalThis.fetch = (async (url: string, init: { headers: Record<string, string> }) => {
    if (url.includes("/logout")) {
      logoutAuths.push(init.headers["authorization"]);
      return init.headers["authorization"] === "Bearer a2" ? textResp(200, "ok") : textResp(401, "unauthorized");
    }
    if (url.includes("/refresh")) return jsonResp(200, { accessToken: "a2", refreshToken: "r2" });
    throw new Error("unexpected " + url);
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.2.3");
  api.setTokens("a1", "r1");
  assert.equal(await api.logout(), true);
  assert.deepEqual(logoutAuths, ["Bearer a1", "Bearer a2"], "the 401 spent one rotation, then the revoke landed");
});

test("sign-out revocation: logout NEVER throws — offline resolves false and the tokens are untouched", async () => {
  const api = new AndvariApi("https://x", "1.2.3");
  globalThis.fetch = (async () => {
    throw new TypeError("Failed to fetch");
  }) as unknown as typeof fetch;
  api.setTokens("a1", "r1");
  assert.equal(await api.logout(), false); // best-effort: the caller's local wipe proceeds regardless
  assert.deepEqual(api.getTokens(), { access: "a1", refresh: "r1" }, "token clearing stays with doLock");
});

test("quick-unlock: getAccountKeys GETs /account/keys with the Bearer + client headers", async () => {
  let seen: { url: string; method: string; headers: Record<string, string> } | undefined;
  const keys = { kdfSalt: "s", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 }, wrappedUvk: "w", encryptedIdentitySeed: "e", identityPub: "p" };
  globalThis.fetch = (async (url: string, init: { method: string; headers: Record<string, string> }) => {
    seen = { url, method: init.method, headers: init.headers };
    return jsonResp(200, keys);
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.2.3");
  api.setTokens("a1", "r1");
  assert.deepEqual(await api.getAccountKeys(), keys);
  assert.equal(seen!.url, "https://x/api/v1/account/keys");
  assert.equal(seen!.method, "GET");
  assert.equal(seen!.headers["authorization"], "Bearer a1");
  assert.equal(seen!.headers["X-Andvari-Client"], "extension/1.2.3");
});

test("forceRefresh: rotated → new pair held; consumed (refresh:null) persisted BEFORE the POST (AM1)", async () => {
  const observed: (string | null)[] = [];
  const api = new AndvariApi("https://x", "1.2.3");
  api.onTokensChanged = () => void observed.push(api.getTokens().refresh);
  globalThis.fetch = (async (url: string, init: { body: string }) => {
    if (url.includes("/refresh")) {
      assert.deepEqual(observed, [null], "the consumed refresh:null state was persisted before the POST");
      assert.equal(JSON.parse(init.body).refreshToken, "r1", "the POST spends the ORIGINAL refresh token");
      return jsonResp(200, { accessToken: "a2", refreshToken: "r2" });
    }
    throw new Error("unexpected " + url);
  }) as unknown as typeof fetch;
  api.setTokens("a1", "r1");
  assert.equal(await api.forceRefresh(), "rotated");
  assert.deepEqual(api.getTokens(), { access: "a2", refresh: "r2" });
  assert.deepEqual(observed, [null, "r2"]);
});

test("forceRefresh: a definitive 401 → 'revoked' + BOTH tokens cleared (drives the full-wipe path)", async () => {
  const api = new AndvariApi("https://x", "1.2.3");
  globalThis.fetch = (async () => jsonResp(401, { error: "invalid_grant", message: "refused" })) as unknown as typeof fetch;
  api.setTokens("a1", "r1");
  assert.equal(await api.forceRefresh(), "revoked");
  assert.deepEqual(api.getTokens(), { access: null, refresh: null });
});

test("forceRefresh: a 503 → 'transient' + the refresh token RESTORED (blob kept, master pw this time)", async () => {
  const api = new AndvariApi("https://x", "1.2.3");
  globalThis.fetch = (async () => jsonResp(503, { error: "unavailable", message: "busy" })) as unknown as typeof fetch;
  api.setTokens("a1", "r1");
  assert.equal(await api.forceRefresh(), "transient");
  assert.equal(api.getTokens().refresh, "r1", "the pair is restored so it isn't dead-ended");
});

test("forceRefresh: a network throw → 'transient' + restored; a missing refresh token → 'revoked'", async () => {
  const api = new AndvariApi("https://x", "1.2.3");
  globalThis.fetch = (async () => {
    throw new TypeError("Failed to fetch");
  }) as unknown as typeof fetch;
  api.setTokens("a1", "r1");
  assert.equal(await api.forceRefresh(), "transient");
  // The server may have taken it: the token stays in this worker's memory for its one more try, and no record keeps it.
  assert.equal(api.getTokens().refresh, null);
  api.setTokens("a1", null);
  assert.equal(await api.forceRefresh(), "revoked", "no refresh token ⇒ cannot rotate ⇒ definitive");
});

test("forceRefresh: an answer that arrives after another sign-in set its own pair changes nothing (doRefresh's outcome guard)", async () => {
  for (const answer of [() => jsonResp(200, { accessToken: "redeem-a2", refreshToken: "redeem-r2" }), () => jsonResp(401, { error: "invalid_grant", message: "refused" }), () => jsonResp(503, {})]) {
    const api = new AndvariApi("https://x", "1.2.3");
    let notified = 0;
    let release!: () => void;
    const held = new Promise<void>((r) => (release = r));
    let posted!: () => void;
    const onWire = new Promise<void>((r) => (posted = r));
    globalThis.fetch = (async () => {
      posted();
      await held;
      return answer();
    }) as unknown as typeof fetch;
    api.setTokens("redeem-a1", "redeem-r1");
    api.onTokensChanged = () => void notified++;
    const rot = api.forceRefresh();
    await onWire;
    // The person gave up on the PIN and signed in with the master password (as any account): its pair is installed.
    api.setTokens("signin-a", "signin-r");
    const before = notified;
    release();
    assert.equal(await rot, "transient", "the late answer is not this pair's");
    assert.deepEqual(api.getTokens(), { access: "signin-a", refresh: "signin-r" }, "the sign-in's pair stands");
    assert.equal(notified, before, "and nothing is persisted on its behalf");
  }
});

test("a refresh answered after a lock cleared the pair hands its outcome to onLateRefresh, and only then", async () => {
  const cases: { answer: () => Response; meanwhile: [string | null, string | null]; late: unknown }[] = [
    { answer: () => jsonResp(200, { accessToken: "a2", refreshToken: "r2" }), meanwhile: [null, null], late: ["a1", { access: "a2", refresh: "r2" }] },
    // A 503 page that is not the server's envelope: the server may have taken the token, so it is handed on to no one.
    { answer: () => jsonResp(503, {}), meanwhile: [null, null], late: ["a1", { access: "a1", refresh: null }] },
    { answer: () => jsonResp(503, { error: "unavailable", message: "busy" }), meanwhile: [null, null], late: ["a1", { access: "a1", refresh: "r1" }] },
    { answer: () => jsonResp(401, { error: "invalid_grant", message: "refused" }), meanwhile: [null, null], late: null },
    { answer: () => jsonResp(200, { accessToken: "a2", refreshToken: "r2" }), meanwhile: ["signin-a", "signin-r"], late: null },
  ];
  for (const c of cases) {
    const api = new AndvariApi("https://x", "1.2.3");
    let release!: () => void;
    const held = new Promise<void>((r) => (release = r));
    let posted!: () => void;
    const onWire = new Promise<void>((r) => (posted = r));
    globalThis.fetch = (async (url: string) => {
      if (!String(url).endsWith("/auth/refresh")) return jsonResp(401, { error: "unauthorized" });
      posted();
      await held;
      return c.answer();
    }) as unknown as typeof fetch;
    api.setTokens("a1", "r1");
    let late: unknown = null;
    api.onLateRefresh = async (consumed, pair) => void (late = [consumed, pair]);
    const call = api.getAccountKeys().catch(() => undefined);
    await onWire;
    api.setTokens(...c.meanwhile); // a lock that stopped waiting (cleared), or a sign-in's own pair
    release();
    await call;
    assert.deepEqual(late, c.late);
    assert.deepEqual(api.getTokens(), { access: c.meanwhile[0], refresh: c.meanwhile[1] }, "the client's pair is left as it was set");
  }
});

test("E1-3: ApiError parses the server {error, message} body", async () => {
  const api = new AndvariApi("https://x.example", "1.2.3");
  globalThis.fetch = (async () => jsonResp(401, { error: "invalid_credentials", message: "authentication failed" })) as unknown as typeof fetch;
  await assert.rejects(
    api.signedLogin("e@x.example", "A".repeat(43), authSignKeypair(new Uint8Array(32).fill(1)).secretKey, undefined as never),
    (e: unknown) => e instanceof ApiError && e.status === 401 && e.code === "invalid_credentials" && e.message === "authentication failed",
  );
});

test("a login answered 401 is the login's answer: no refresh, no re-send of the spent proof, the held pair untouched", async () => {
  for (const code of ["totp_required", "invalid_credentials"]) {
    const api = new AndvariApi("https://x.example", "1.2.3");
    api.setTokens("redeem-a1", "redeem-r1"); // a pair held meanwhile (a redeem)
    const posted: string[] = [];
    globalThis.fetch = (async (url: string) => {
      posted.push(String(url).replace("https://x.example", ""));
      if (String(url).endsWith("/auth/refresh")) return jsonResp(200, { accessToken: "a2", refreshToken: "r2" });
      return jsonResp(401, { error: code, message: "m" });
    }) as unknown as typeof fetch;
    await assert.rejects(
      api.signedLogin("e@x.example", "A".repeat(43), authSignKeypair(new Uint8Array(32).fill(1)).secretKey, undefined as never),
      (e: unknown) => e instanceof ApiError && e.status === 401 && e.code === code,
      code,
    );
    assert.deepEqual(posted, ["/api/v1/auth/login"], code);
    assert.deepEqual(api.getTokens(), { access: "redeem-a1", refresh: "redeem-r1" }, code);
  }
});

test("E1-3: non-JSON error body falls back to http_<status> + statusText", async () => {
  const api = new AndvariApi("https://x", "1.2.3");
  globalThis.fetch = (async () => textResp(502, "<html>bad gateway</html>")) as unknown as typeof fetch;
  await assert.rejects(
    api.clientPolicy(),
    (e: unknown) => e instanceof ApiError && e.status === 502 && e.code === "http_502" && e.message === "HTTP 502",
  );
});

test("E1-2/E1-3: body code upgrade_required fires onUpgradeRequired AND still throws the ApiError", async () => {
  const api = new AndvariApi("https://x", "1.2.3");
  let fired = 0;
  api.onUpgradeRequired = () => void fired++;
  globalThis.fetch = (async () => jsonResp(426, { error: "upgrade_required", message: "min extension 0.11.0" })) as unknown as typeof fetch;
  await assert.rejects(api.sync(0), (e: unknown) => e instanceof ApiError && e.status === 426 && e.code === "upgrade_required");
  assert.equal(fired, 1);
});

// ---- §2.3/B1-1 policy-timer clamps (design 2026-07-15) — ceilings live beside the constants ----
// they mirror; every branch is CLIENT-FLOOR-ONLY: a hostile self-host server may tighten a timer,
// never disable or stretch it. web/src/policy-clamps.test.ts pins the ceiling VALUES three-way
// (core/web/ext); these pin the ext clamp BEHAVIOR feeding background.fetchPolicyInto.

test("B1-1: clampAutoLockSeconds — 0/negative (the 'never lock' attempt) clamps to the CEILING", () => {
  assert.equal(clampAutoLockSeconds(0, 900), AUTO_LOCK_MAX_SECONDS);
  assert.equal(clampAutoLockSeconds(-5, 900), AUTO_LOCK_MAX_SECONDS);
});

test("B1-1: clampAutoLockSeconds — oversized clamps down; in-range passes; absent → bounded default", () => {
  assert.equal(clampAutoLockSeconds(86_400, 900), AUTO_LOCK_MAX_SECONDS); // a day-long window shrinks
  assert.equal(clampAutoLockSeconds(300, 900), 300); // the shipped wire default is never clamped
  assert.equal(clampAutoLockSeconds(AUTO_LOCK_MAX_SECONDS, 900), AUTO_LOCK_MAX_SECONDS);
  assert.equal(clampAutoLockSeconds(undefined, 900), 900); // policy absent → the conservative default
  assert.equal(clampAutoLockSeconds(Number.NaN, 900), 900);
  assert.equal(clampAutoLockSeconds(Number.POSITIVE_INFINITY, 900), 900);
  assert.equal(clampAutoLockSeconds("600", 900), 900); // a non-number never sneaks past (JS-bypass guard)
});

test("B1-1: clampClipboardClearSeconds — clamps into [1, ceiling]; absent → bounded default", () => {
  assert.equal(clampClipboardClearSeconds(0, 30), 1); // 'never clear' → the 1 s floor
  assert.equal(clampClipboardClearSeconds(-1, 30), 1);
  assert.equal(clampClipboardClearSeconds(3_600, 30), CLIPBOARD_CLEAR_MAX_SECONDS); // hours-long pin shrinks
  assert.equal(clampClipboardClearSeconds(30, 30), 30); // the shipped wire default is never clamped
  assert.equal(clampClipboardClearSeconds(undefined, 30), 30);
  assert.equal(clampClipboardClearSeconds(Number.NaN, 30), 30);
});

test("§4.1 rule 1 / B1-5: AndvariApi's origin is immutable — a fresh instance carries no token", async () => {
  // The STRUCTURAL property the origin-clean switch relies on: AndvariApi has no baseUrl setter, so the
  // only way to point at a new origin is a brand-new instance — which starts tokenless, so an old
  // origin's Bearer can never ride to the new one. This pins that property at the AndvariApi level; that
  // background.applyServerChange actually INSTALLS a fresh instance on switch (the wiring the reviewer
  // flagged as unguarded here) is driven end-to-end in serverswitch.test.ts against the real switch core.
  const seen: { url: string; auth: string | undefined }[] = [];
  globalThis.fetch = (async (url: string, init: { headers: Record<string, string> }) => {
    seen.push({ url, auth: init.headers["authorization"] });
    return jsonResp(200, OK_SYNC);
  }) as unknown as typeof fetch;

  // Old origin, authenticated.
  const oldApi = new AndvariApi("https://old.example", "1.0.0");
  oldApi.setTokens("access-OLD", "refresh-OLD");
  await oldApi.sync(0);
  assert.equal(seen.at(-1)!.auth, "Bearer access-OLD", "sanity: the old instance does send its token");

  // The switch: a fresh instance for the new origin holds NO tokens.
  const newApi = new AndvariApi("https://new.example", "1.0.0");
  assert.deepEqual(newApi.getTokens(), { access: null, refresh: null });
  await newApi.sync(0);
  const newCall = seen.at(-1)!;
  assert.ok(newCall.url.startsWith("https://new.example"));
  assert.equal(newCall.auth, undefined, "no Authorization header may cross the baseUrl change");

  // Belt: across EVERY recorded call, no request to the new origin ever carried the old token.
  for (const c of seen) {
    if (c.url.startsWith("https://new.example")) assert.notEqual(c.auth, "Bearer access-OLD");
  }
});

// ---- A16 review R4 (2026-10-23): while a server is pending or unknown, the api sends NOTHING ----
// Before, only the sign-in lanes were refused (at dispatch): a session hydrated under a block (the trusted store timed
// out while the seal's key answered) still synced, opened the socket's ticket, saved, refreshed, and sign-out still
// POSTed its logout. Background wires `mayDial` to `dialBlock === null`.
test("R4: mayDial false — no call, refresh or logout reaches the network, and the token pair is left as it was", async () => {
  let fetched = 0;
  globalThis.fetch = (async () => {
    fetched++;
    return jsonResp(200, OK_SYNC);
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.2.3") as AndvariApi & { mayDial: (() => boolean) | null };
  api.setTokens("a1", "r1");
  let open = false;
  api.mayDial = () => open;
  await assert.rejects(api.sync(0), (e: unknown) => e instanceof ApiError && e.code === "confirm_server" && e.status === 0);
  await assert.rejects(api.clientPolicy(), (e: unknown) => e instanceof ApiError && e.code === "confirm_server");
  await assert.rejects(api.eventsTicket(), (e: unknown) => e instanceof ApiError && e.code === "confirm_server");
  assert.equal(await api.forceRefresh(), "transient", "a redeem's forced refresh keeps the blob and sends nothing");
  assert.equal(await api.logout(), false);
  assert.equal(fetched, 0, "nothing was sent");
  assert.deepEqual(api.getTokens(), { access: "a1", refresh: "r1" }, "nothing consumed");
  open = true;
  await api.sync(0);
  assert.equal(fetched, 1, "allowed again once the block is lifted");
});

test("R4: a block that appears while a refresh is being persisted stops the POST, and the pair is restored", async () => {
  let fetched = 0;
  globalThis.fetch = (async (url: string) => {
    fetched++;
    if (url.includes("/sync")) return jsonResp(401, { error: "expired" });
    return jsonResp(200, { accessToken: "a2", refreshToken: "r2" });
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.2.3") as AndvariApi & { mayDial: (() => boolean) | null };
  api.setTokens("a1", "r1");
  let open = true;
  api.mayDial = () => open;
  api.onTokensChanged = async () => {
    open = false; // the block lands during the awaited persist of the consumed pair
  };
  await assert.rejects(api.sync(0));
  assert.equal(fetched, 1, "the sync went out (before the block); the refresh POST did not");
  assert.deepEqual(api.getTokens(), { access: "a1", refresh: "r1" }, "transient-keep: the consumed refresh token is restored");
});

test("no redirect is followed on the server's routes: every request asks for redirect manual, and a redirect is an answer that is not the server's", async () => {
  const redirects: Response[] = [
    { ok: false, status: 302, type: "basic", redirected: false, statusText: "Found", json: async () => ({}), text: async () => "" } as unknown as Response,
    { ok: false, status: 0, type: "opaqueredirect", redirected: false, statusText: "", json: async () => ({}), text: async () => "" } as unknown as Response,
  ];
  for (const answer of redirects) {
    const inits: RequestInit[] = [];
    globalThis.fetch = (async (_url: string, init: RequestInit) => {
      inits.push(init);
      return answer;
    }) as unknown as typeof fetch;
    const api = new AndvariApi("https://x", "1.2.3");
    api.setTokens("a1", "r1");
    await assert.rejects(api.sync(0), (e: unknown) => e instanceof ApiError && e.code === "redirect_refused" && e.status === 0);
    assert.equal(await api.logout(), false, "a redirected sign-out is not confirmed");
    assert.equal(await api.forceRefresh(), "transient", "a redirected refresh rotated nothing the browser can read");
    // A redirect is not the server's answer: the server may have taken the token, so no record is handed it again.
    assert.deepEqual(api.getTokens(), { access: "a1", refresh: null }, "the refresh token is kept for its one more try only");
    assert.ok(inits.length >= 3);
    for (const init of inits) assert.equal(init.redirect, "manual");
  }
});

// ---- A log page's whole answer, head and body, is bounded as on the web (the web's ANSWER_TIMEOUT_MS) ----
const LOG_VAULT = "0b0b0b0b-0000-4000-8000-000000000002";

/** [p], or a failure once [ms] pass without it settling: the test's own bound (its timer also keeps the run alive). */
async function within<T>(ms: number, p: Promise<T>): Promise<T> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([
      p,
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => reject(new Error(`still waiting after ${ms} ms`)), ms);
      }),
    ]);
  } finally {
    clearTimeout(timer);
  }
}

const noAnswerIn = (ms: number) => (e: unknown) => e instanceof TypeError && e.message === `no answer within ${ms} ms`;

test("a log page that never answers is ended by its whole-answer limit: no answer (a TypeError), and its fetch is aborted", async () => {
  let signal: AbortSignal | null | undefined;
  globalThis.fetch = ((_url: string, init: RequestInit) => {
    signal = init.signal;
    return new Promise<Response>(() => {});
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.2.3");
  api.setTokens("a1", "r1");
  api.logPageTimeoutMs = 50;
  await assert.rejects(within(2000, api.logPageBody(LOG_VAULT, null)), noAnswerIn(50));
  assert.equal(signal?.aborted, true, "the fetch was handed the limit's signal, and it fired");
});

test("a log page whose head came and whose body stalls is ended by the same limit, as an answer cut off", async () => {
  globalThis.fetch = (async () =>
    ({ ok: true, status: 200, statusText: "HTTP 200", json: () => new Promise<never>(() => {}) }) as unknown as Response) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.2.3");
  api.setTokens("a1", "r1");
  api.logPageTimeoutMs = 50;
  await assert.rejects(within(2000, api.logPageBody(LOG_VAULT, 3)), (e: unknown) => e instanceof ApiError && e.status === 0 && e.code === "bad_response");
});

test("where AbortSignal.timeout is missing a timer bounds the page; a page in time is its body; no other call is bounded", async () => {
  const page = { entries: [], head: { seq: 0, hash: "h", at: 1 } };
  const inits: RequestInit[] = [];
  let stall = true;
  globalThis.fetch = (async (_url: string, init: RequestInit) => {
    inits.push(init);
    if (stall) return new Promise<Response>(() => {});
    return jsonResp(200, page);
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.2.3");
  api.setTokens("a1", "r1");
  api.logPageTimeoutMs = 50;
  const withTimeout = AbortSignal as unknown as { timeout: unknown };
  const nativeTimeout = withTimeout.timeout;
  withTimeout.timeout = undefined;
  try {
    await assert.rejects(within(2000, api.logPageBody(LOG_VAULT, null)), noAnswerIn(50));
  } finally {
    withTimeout.timeout = nativeTimeout;
  }
  assert.equal(inits[0]!.signal?.aborted, true, "the fallback's signal fired");
  stall = false;
  assert.deepEqual(await within(2000, api.logPageBody(LOG_VAULT, 0)), page);
  await api.getAccountKeys().catch(() => undefined);
  assert.equal(inits.length, 3);
  assert.equal(inits[2]!.signal, undefined, "a call that is not a log page carries no limit of this kind");
});
