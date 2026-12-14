import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { PROOF_HEADER, proofMessage } from "../crypto/authproof";
import { fromB64, toB64, utf8 } from "../crypto/bytes";
import { authSignKeypair } from "../crypto/keys";
import { signVerifyDetached } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { ApiClient, ApiError } from "./client";
import { DeviceIdentity, memoryStorage } from "./devicesecret";
import { BAD_NONCE, WireApi } from "./wireclient";

/** The signed proofs as the web sends them: the bytes hashed are the bytes sent, the nonce comes from the server, and the sign secret is zeroed. */

const U1 = "11111111-1111-4111-8111-111111111111";
const D1 = "d0000000-0000-4000-8000-000000000001";
const KEY32 = "dmn5TI1-jtERdRVMZoWG5QFr3LXPGreVJcHDayMnGio";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const ORIGIN = "https://vault.example.org";
const NONCE = "BwcH".repeat(10) + "Bwc";
const MK = new Uint8Array(32).fill(3);

const accountKeys = {
  kdfSalt: "c2FsdHNhbHRzYWx0c2FsdA",
  kdfParams: KDF,
  wrappedUvk: "AQEAAA",
  encryptedIdentitySeed: "AQEAAA",
  identityPub: KEY32,
  recoveryConfirmed: true,
  personalWrap: { vaultId: U1, wrappedVk: "AQEAAA" },
  genesis: "YXZzAg",
};
const session = { userId: U1, deviceId: D1, accessToken: "acc", refreshToken: "ref", accountKeys, role: "member", totpEnrolled: false, mustEnrollTotp: false };

interface Sent {
  path: string;
  method: string;
  text: string | undefined;
  headers: Record<string, string>;
}

function serve(answer: (s: Sent) => { status?: number; body: unknown }): Sent[] {
  const seen: Sent[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const s = { path: new URL(url).pathname, method: init?.method ?? "GET", text: init?.body as string | undefined, headers: { ...(init?.headers as Record<string, string>) } };
      seen.push(s);
      const a = answer(s);
      const status = a.status ?? 200;
      const text = typeof a.body === "string" ? a.body : JSON.stringify(a.body);
      return new Response(text, { status, headers: { "Content-Type": "application/json" } });
    }),
  );
  return seen;
}

const secretOf = async () => (await authSignKeypair(MK)).privateKey;
const pubOf = async () => (await authSignKeypair(MK)).publicKey;
const allZero = (b: Uint8Array) => b.every((x) => x === 0);

/** True when [s]'s proof header verifies, by the stored key, over M rebuilt from the exact bytes sent. */
async function verifies(s: Sent, purpose: string, subject: string): Promise<boolean> {
  const h = s.headers[PROOF_HEADER];
  if (h === undefined) return false;
  const [n, sig] = h.split(".");
  const m = proofMessage(purpose, ORIGIN, subject, fromB64(n!), utf8(s.text ?? ""));
  return signVerifyDetached(await pubOf(), fromB64(sig!), m);
}

describe("signed proofs on the wire", () => {
  beforeAll(async () => {
    await initSodium();
    expect(fromB64(NONCE)).toEqual(new Uint8Array(32).fill(7));
  });
  afterEach(() => vi.unstubAllGlobals());

  it("prelogin keeps the served nonce and its end, and names a purpose when asked", async () => {
    const seen = serve(() => ({ body: { kdfSalt: "c2FsdHNhbHRzYWx0c2FsdA", kdfParams: KDF, nonce: NONCE, expiresAt: 1765200120000 } }));
    const api = new WireApi(new ApiClient("http://server", null), new DeviceIdentity(memoryStorage()));
    const p = await api.prelogin("alice@example.com");
    expect(p.nonce).toBe(NONCE);
    expect(p.expiresAt).toBe(1765200120000);
    await api.prelogin("alice@example.com", "recovery-verify");
    expect(JSON.parse(seen[0]!.text!)).toEqual({ email: "alice@example.com" });
    expect(JSON.parse(seen[1]!.text!)).toEqual({ email: "alice@example.com", purpose: "recovery-verify" });
  });

  it("the signed login sends no authKey, carries the proof over the exact bytes sent, and zeroes the secret", async () => {
    const seen = serve(() => ({ body: session }));
    const api = new WireApi(new ApiClient("http://server", null), new DeviceIdentity(memoryStorage()));
    const secret = await secretOf();
    await api.signedLogin("Alice@Example.com", NONCE, secret, ORIGIN, "Firefox", "123456");
    expect(seen).toHaveLength(1);
    const s = seen[0]!;
    expect(s.path).toBe("/api/v1/auth/login");
    expect(s.text).not.toContain("authKey");
    const body = JSON.parse(s.text!) as Record<string, unknown>;
    expect(Object.keys(body).sort()).toEqual(["device", "email", "totp"]);
    expect(s.headers[PROOF_HEADER]!.split(".")[0]).toBe(NONCE);
    expect(s.headers["Authorization"]).toBeUndefined();
    expect(await verifies(s, "login", "alice@example.com")).toBe(true);
    expect(fromB64(s.headers[PROOF_HEADER]!.split(".")[1]!)).toHaveLength(64);
    expect(allZero(secret)).toBe(true);
  });

  it("a † call asks the challenge for its purpose, then sends the body it signed beside the bearer; a bodiless one sends {}", async () => {
    const seen = serve((s) => (s.path.endsWith("/account/challenge") ? { body: { nonce: NONCE, expiresAt: 1765200120000 } } : { body: "ok" }));
    const api = new WireApi(new ApiClient("http://server", { accessToken: "a", refreshToken: "r" }), new DeviceIdentity(memoryStorage()));
    const secret = await secretOf();
    await api.provedReauth("POST", "/account/devices/{deviceId}/revoke", { deviceId: D1 }, {}, secret, U1, ORIGIN);
    expect(seen.map((s) => `${s.method} ${s.path}`)).toEqual(["POST /api/v1/account/challenge", `POST /api/v1/account/devices/${D1}/revoke`]);
    const purpose = `reauth|POST|/api/v1/account/devices/${D1}/revoke`;
    expect(JSON.parse(seen[0]!.text!)).toEqual({ purpose });
    expect(seen[0]!.headers[PROOF_HEADER]).toBeUndefined();
    expect(seen[1]!.text).toBe("{}");
    expect(seen[1]!.headers["Authorization"]).toBe("Bearer a");
    expect(await verifies(seen[1]!, purpose, U1)).toBe(true);
    expect(allZero(secret)).toBe(true);
  });

  it("a served nonce that is not 32 bytes stops before signing: nothing more is sent and the secret is zeroed", async () => {
    for (const nonce of [toB64(new Uint8Array(31)), toB64(new Uint8Array(33)), "not+b64"]) {
      const seen = serve((s) => (s.path.endsWith("/account/challenge") ? { body: { nonce, expiresAt: 1765200120000 } } : { body: "ok" }));
      const api = new WireApi(new ApiClient("http://server", { accessToken: "a", refreshToken: "r" }), new DeviceIdentity(memoryStorage()));
      const secret = await secretOf();
      const e = await api.provedReauth("PUT", "/account/require-link", {}, { enabled: true }, secret, U1, ORIGIN).catch((x: unknown) => x);
      expect(e, nonce).toBeInstanceOf(ApiError);
      expect((e as ApiError).code === BAD_NONCE || (e as ApiError).code === "bad_response", nonce).toBe(true);
      expect(seen.map((s) => s.path), nonce).toEqual(["/api/v1/account/challenge"]);
      expect(allZero(secret), nonce).toBe(true);
      vi.unstubAllGlobals();
    }
    const api = new WireApi(new ApiClient("http://server", null), new DeviceIdentity(memoryStorage()));
    const seen = serve(() => ({ body: session }));
    const secret = await secretOf();
    const e = await api.signedLogin("alice@example.com", null, secret, ORIGIN, "Firefox").catch((x: unknown) => x);
    expect((e as ApiError).code).toBe(BAD_NONCE);
    expect(seen).toHaveLength(0);
    expect(allZero(secret)).toBe(true);
  });

  it("a stale token: the refresh, then the SAME proof and the same bytes once more", async () => {
    let tries = 0;
    const seen = serve((s) => {
      if (s.path.endsWith("/account/challenge")) return { body: { nonce: NONCE, expiresAt: 1765200120000 } };
      if (s.path.endsWith("/auth/refresh")) return { body: { accessToken: "a2", refreshToken: "r2" } };
      tries++;
      return tries === 1 ? { status: 401, body: { error: "unauthorized" } } : { body: "ok" };
    });
    const api = new WireApi(new ApiClient("http://server", { accessToken: "a", refreshToken: "r" }), new DeviceIdentity(memoryStorage()));
    await api.provedReauth("PUT", "/account/require-link", {}, { enabled: true }, await secretOf(), U1, ORIGIN);
    const sends = seen.filter((s) => s.path.endsWith("/require-link"));
    expect(sends).toHaveLength(2);
    expect(sends[1]!.headers[PROOF_HEADER]).toBe(sends[0]!.headers[PROOF_HEADER]);
    expect(sends[1]!.text).toBe(sends[0]!.text);
    expect(sends[1]!.headers["Authorization"]).toBe("Bearer a2");
    expect(seen.filter((s) => s.path.endsWith("/account/challenge"))).toHaveLength(1);
  });

  it("a 403 reauth_failed is final: never sent again, and the secret is zeroed", async () => {
    const seen = serve((s) => (s.path.endsWith("/account/challenge") ? { body: { nonce: NONCE, expiresAt: 1765200120000 } } : { status: 403, body: { error: "reauth_failed" } }));
    const api = new WireApi(new ApiClient("http://server", { accessToken: "a", refreshToken: "r" }), new DeviceIdentity(memoryStorage()));
    const secret = await secretOf();
    await expect(api.provedReauth("PUT", "/account/require-link", {}, { enabled: true }, secret, U1, ORIGIN)).rejects.toMatchObject({ status: 403, code: "reauth_failed" });
    expect(seen.filter((s) => s.path.endsWith("/require-link"))).toHaveLength(1);
    expect(allZero(secret)).toBe(true);
  });

  it("a refused challenge signs nothing and zeroes the secret", async () => {
    const seen = serve(() => ({ status: 429, body: { error: "rate_limited" } }));
    const api = new WireApi(new ApiClient("http://server", { accessToken: "a", refreshToken: "r" }), new DeviceIdentity(memoryStorage()));
    const secret = await secretOf();
    await expect(api.provedReauth("PUT", "/account/require-link", {}, { enabled: true }, secret, U1, ORIGIN)).rejects.toMatchObject({ status: 429 });
    expect(seen.map((s) => s.path)).toEqual(["/api/v1/account/challenge"]);
    expect(allZero(secret)).toBe(true);
  });

  it("an origin that is not canonical signs nothing and sends nothing", async () => {
    for (const origin of ["https://vault.example.org/", "https://Vault.example.org", "https://vault.example.org:443", "http://vault.example.org"]) {
      const seen = serve(() => ({ body: session }));
      const api = new WireApi(new ApiClient("http://server", { accessToken: "a", refreshToken: "r" }), new DeviceIdentity(memoryStorage()));
      const s1 = await secretOf();
      await expect(api.signedLogin("alice@example.com", NONCE, s1, origin, "Firefox"), origin).rejects.toThrow();
      const s2 = await secretOf();
      await expect(api.provedReauth("PUT", "/account/require-link", {}, { enabled: true }, s2, U1, origin), origin).rejects.toThrow();
      expect(seen, origin).toHaveLength(0);
      expect(allZero(s1) && allZero(s2), origin).toBe(true);
      vi.unstubAllGlobals();
    }
  });

  it("a pre-session proof on a held nonce (the kit's) signs for its purpose and subject, without the bearer", async () => {
    const seen = serve(() => ({ body: "ok" }));
    const api = new WireApi(new ApiClient("http://server", { accessToken: "a", refreshToken: "r" }), new DeviceIdentity(memoryStorage()));
    const secret = await secretOf();
    const text = await api.provedWithNonce("POST", "/recovery/self/verify", "recovery-verify", "alice@example.com", NONCE, { email: "alice@example.com" }, secret, ORIGIN, (b) => b);
    expect(text).toBe("ok");
    expect(seen).toHaveLength(1);
    expect(seen[0]!.headers["Authorization"]).toBeUndefined();
    expect(seen[0]!.text).toBe('{"email":"alice@example.com"}');
    expect(await verifies(seen[0]!, "recovery-verify", "alice@example.com")).toBe(true);
    expect(allZero(secret)).toBe(true);
  });

  it("the kit check: a prelogin for recovery-verify, then only the address, on the kit's proof over that nonce", async () => {
    const verify = { recoveryTicket: NONCE, userId: U1, recoveryWrappedUvk: "AQEAAA", encryptedIdentitySeed: "AQEAAA", identityPub: KEY32 };
    const seen = serve((s) => (s.path.endsWith("/auth/prelogin") ? { body: { kdfSalt: "c2FsdHNhbHRzYWx0c2FsdA", kdfParams: KDF, nonce: NONCE, expiresAt: 1765200120000 } } : { body: verify }));
    const api = new WireApi(new ApiClient("http://server", null), new DeviceIdentity(memoryStorage()));
    const secret = await secretOf();
    const r = await api.recoverySelfVerify("Alice@Example.com", secret, ORIGIN);
    expect(r.userId).toBe(U1);
    expect(seen.map((s) => `${s.method} ${s.path}`)).toEqual(["POST /api/v1/auth/prelogin", "POST /api/v1/recovery/self/verify"]);
    expect(JSON.parse(seen[0]!.text!)).toEqual({ email: "Alice@Example.com", purpose: "recovery-verify" });
    expect(seen[1]!.text).toBe('{"email":"Alice@Example.com"}');
    expect(seen[1]!.headers[PROOF_HEADER]!.split(".")[0]).toBe(NONCE);
    expect(await verifies(seen[1]!, "recovery-verify", "alice@example.com")).toBe(true);
    expect(allZero(secret)).toBe(true);
  });

  it("the kit commit: the new public keys only, on the old kit's proof over the ticket's 32 bytes; a ticket of another length sends nothing", async () => {
    const req = {
      recoveryTicket: NONCE, newAuthPub: KEY32, newKdfSalt: "c2FsdHNhbHRzYWx0c2FsdA", newKdfParams: KDF, newWrappedUvk: "AQEAAA",
      newMemberRecovery: { recoveryWrappedUvk: "AQEAAA", recoverySignPub: KEY32 }, device: { platform: "web" as const, name: "x", deviceSecret: "A".repeat(43) },
    };
    const seen = serve(() => ({ body: { ...session, recoveryPieceId: "p" } }));
    const api = new WireApi(new ApiClient("http://server", null), new DeviceIdentity(memoryStorage()));
    const secret = await secretOf();
    await api.recoverySelfCommit("Alice@Example.com", req, secret, ORIGIN);
    expect(seen).toHaveLength(1);
    expect(seen[0]!.path).toBe("/api/v1/recovery/self/commit");
    expect(seen[0]!.text).toBe(JSON.stringify(req));
    expect(seen[0]!.text).not.toMatch(/AuthKey/);
    expect(seen[0]!.headers["Authorization"]).toBeUndefined();
    expect(seen[0]!.headers[PROOF_HEADER]!.split(".")[0]).toBe(NONCE);
    expect(await verifies(seen[0]!, "recovery-commit", "alice@example.com")).toBe(true);
    expect(allZero(secret)).toBe(true);
    const short = serve(() => ({ body: session }));
    const s2 = await secretOf();
    await expect(api.recoverySelfCommit("alice@example.com", { ...req, recoveryTicket: toB64(new Uint8Array(31)) }, s2, ORIGIN)).rejects.toMatchObject({ code: BAD_NONCE });
    expect(short).toHaveLength(0);
    expect(allZero(s2)).toBe(true);
  });
});
