import { beforeAll, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import { AnsweredCostRefusedError, UnreadableAnswerError } from "../api/wireclient";
import type { AccountKeysV2, ClientPolicyV2, NewDevice, RegisterRequestV2, SessionResponseV2, SignupStartRequest } from "../api/wire";
import { KdfPolicyError } from "../crypto/keys";
import { recoverySignKeypair } from "../crypto/member-recovery";
import { fromB64, toB64 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { allZero } from "../crypto/keyfloor";
import { namesOldKey, signPubFor, signsFor } from "../api/fakeproofs.testkit";
import * as keys from "../crypto/keys";

/** Every 64-byte sign secret and wrap key derived from a password through crypto/keys, the arrays themselves. */
const derived = vi.hoisted(() => ({ signSecrets: [] as Uint8Array[], wrapKeys: [] as Uint8Array[] }));
vi.mock("../crypto/keys", async (orig) => {
  const real = await orig<typeof import("../crypto/keys")>();
  return {
    ...real,
    masterKey: vi.fn(real.masterKey),
    authSignKeypair: async (mk: Uint8Array) => {
      const kp = await real.authSignKeypair(mk);
      derived.signSecrets.push(kp.privateKey);
      return kp;
    },
    wrapKey: async (mk: Uint8Array) => {
      const w = await real.wrapKey(mk);
      derived.wrapKeys.push(w);
      return w;
    },
  };
});
/** The kit's public sign key as a registration carries it, for a handed-on kit secret. */
const kitPubOf = async (secret: Uint8Array) => toB64((await recoverySignKeypair(secret)).publicKey);
/** How many times a master key was derived from a password so far. */
const derivations = () => (keys.masterKey as unknown as { mock: { calls: unknown[] } }).mock.calls.length;
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { completeSignup, type OnboardWire, signIn, startSignup, unlockSession } from "./onboardflow";
import { PinStore } from "./pinstore";

/**
 * Sign-up and sign-in against a fake server (design §7.2, §7.3): the pin settles first, nothing derived from the
 * password leaves before the password rule says proceed, the genesis names the pinned instance, and the unlock
 * checks catch a server that substitutes the identity key or the genesis.
 */
const cards = vector("instancecard.json");
const base: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const COST_REFUSED = new KdfPolicyError("kdf_below_floor", { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 });
const policy = { kdfParams: KDF, signup: { mode: "open", full: false, ageConfirmRequired: true, powBits: 0 } } as unknown as ClientPolicyV2;

class FakeServer implements OnboardWire {
  reg: RegisterRequestV2 | null = null;
  sent: string[] = [];
  tamper: ((k: AccountKeysV2) => AccountKeysV2) | null = null;
  totp = false;
  role: "member" | "operator" = "member";
  async accountKeys(): Promise<AccountKeysV2> {
    this.sent.push("account/keys");
    return this.keys();
  }
  newDevice(name: string): NewDevice {
    return { platform: "web", name, deviceSecret: "A".repeat(43) };
  }
  /** Every prelogin nonce handed out, in order; a login spends its own. */
  nonces: string[] = [];
  private live = new Set<string>();
  /** Every sign secret a login was handed, and the nonce it was sent over. */
  logins: { secret: Uint8Array; nonce: string | null; totp: string | undefined; origin: string }[] = [];
  async prelogin(email: string) {
    this.sent.push("prelogin");
    void email;
    const nonce = toB64(randomBytes(32));
    this.nonces.push(nonce);
    this.live.add(nonce);
    return { kdfSalt: this.reg!.kdfSalt, kdfParams: this.reg!.kdfParams, nonce, expiresAt: 4_102_444_800_000 };
  }
  private keys(): AccountKeysV2 {
    const r = this.reg!;
    const k: AccountKeysV2 = {
      kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub,
      recoveryConfirmed: false, personalWrap: r.personalWrap, genesis: r.genesis,
    };
    return this.tamper ? this.tamper(k) : k;
  }
  /** An answer that names another account than the one registered. */
  userIdOverride: string | null = null;
  private session(): SessionResponseV2 {
    return { userId: this.userIdOverride ?? this.reg!.userId, deviceId: "d0000000-0000-4000-8000-000000000001", accessToken: "a", refreshToken: "r", accountKeys: this.keys(), role: this.role, totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId: "piece" };
  }
  async signedLogin(email: string, nonce: string | null, signSecret: Uint8Array, origin: string, _name: string, totp?: string) {
    this.sent.push("login");
    this.logins.push({ secret: signSecret, nonce, totp, origin });
    // The nonce is the last prelogin's and single use; the key signs for the account's public key.
    if (nonce === null || !this.live.delete(nonce)) throw new ApiError(401, "invalid_credentials", "x");
    if (email !== this.reg!.email || !signsFor(signSecret, fromB64(this.reg!.authPub))) throw new ApiError(401, "invalid_credentials", "x");
    if (this.totp && !totp) throw new ApiError(401, "totp_required", "x");
    return this.session();
  }
  async signupStart(req: SignupStartRequest) {
    this.sent.push("signup/start");
    void req;
  }
  async signupVerify() {
    return { signupTicket: "ticket", expiresAt: 1 };
  }
  /** Thrown instead of the answer: before anything is stored ([refuse]) or after the account is registered ([after]). */
  refuse: unknown = null;
  /** Or built from the registration as it arrived (an answer that names the account sent). */
  after: unknown = null;
  async register(req: RegisterRequestV2) {
    this.sent.push("register");
    if (this.refuse !== null) throw this.refuse;
    this.reg = req;
    if (this.after !== null) throw typeof this.after === "function" ? (this.after as (r: RegisterRequestV2) => unknown)(req) : this.after;
    return this.session();
  }
}

async function pinned(): Promise<PinStore> {
  const pins = new PinStore(memoryStorage(), async () => ({ cards: base.slice(0, 2), rotations: [] }), null);
  const g = await pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error("gate");
  pins.confirmTrustGate(g.ticket);
  return pins;
}

async function signedUp(server: FakeServer, pins: PinStore) {
  const pin = pins.pinFor(ORIGIN)!;
  return completeSignup({ wire: server, pins, origin: ORIGIN, pin, policy, email: "alice@example.com", displayName: "Alice", password: "correct horse", signupTicket: "ticket", ageConfirmed: true, deviceName: "Firefox", nowMs: 1763164800000 });
}

describe("onboarding flows", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("sign-in on an unpinned origin sends nothing and asks for the Trust Gate", async () => {
    const server = new FakeServer();
    const pins = new PinStore(memoryStorage(), async () => ({ cards: base.slice(0, 2), rotations: [] }), null);
    const r = await signIn({ wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "pw", deviceName: "x", session: null, knownIdentityPub: null });
    expect(r.kind).toBe("pin");
    if (r.kind === "pin") expect(r.first.first.kind).toBe("needs_trust_gate");
    expect(server.sent).toEqual([]);
  });

  it("sign-up then sign-in: the genesis names the pinned instance and the unlock checks pass", async () => {
    const server = new FakeServer();
    const pins = await pinned();
    const start = await startSignup({ wire: server, pins, origin: ORIGIN, email: "alice@example.com", ageConfirmed: true, powBits: 0, pow: async () => ({ date: "x", nonce: 0 }) });
    expect(start.kind).toBe("sent");
    const up = await signedUp(server, pins);
    expect(up.kind).toBe("registered");
    if (up.kind !== "registered") return;
    expect(up.opened.genesis.fields.instanceId).toBe(pins.pinFor(ORIGIN)!.instanceId);
    expect(up.opened.personalVaultId).toBe(server.reg!.personalVault.vaultId);
    expect(up.recoverySecret.length).toBe(32);
    expect(server.reg!.recovery).toEqual({ posture: "private" });
    expect(server.reg!.auth).toEqual({ signupTicket: "ticket" });

    const wrong = await signIn({ wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "wrong", deviceName: "x", session: null, knownIdentityPub: null });
    expect(wrong.kind).toBe("invalid_credentials");
    const ok = await signIn({ wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "correct horse", deviceName: "x", session: null, knownIdentityPub: up.opened.identity.publicKey });
    expect(ok.kind).toBe("opened");
    server.totp = true;
    const two = await signIn({ wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "correct horse", deviceName: "x", session: null, knownIdentityPub: null });
    expect(two.kind).toBe("totp_required");
    if (two.kind === "totp_required") two.twoStep.drop();
  }, 60_000);

  it("a sign-in signs the login over the prelogin's own nonce for this origin, and every sign secret is zeroed after", async () => {
    const server = new FakeServer();
    const pins = await pinned();
    await signedUp(server, pins);
    const ok = await signIn({ wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "correct horse", deviceName: "x", session: null, knownIdentityPub: null });
    expect(ok.kind).toBe("opened");
    expect(server.sent.slice(-2)).toEqual(["prelogin", "login"]);
    const last = server.logins.at(-1)!;
    expect(last.nonce).toBe(server.nonces.at(-1));
    expect(last.origin).toBe(ORIGIN);
    expect(server.logins.every((l) => allZero(l.secret))).toBe(true);
    const wrong = await signIn({ wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "wrong", deviceName: "x", session: null, knownIdentityPub: null });
    expect(wrong.kind).toBe("invalid_credentials");
    expect(server.logins.every((l) => allZero(l.secret))).toBe(true);
  }, 60_000);

  it("two-step: the code goes over a fresh prelogin's nonce with no second derivation, and the held keys are zeroed at every exit", async () => {
    const server = new FakeServer();
    const pins = await pinned();
    await signedUp(server, pins);
    server.totp = true;
    const base = { wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "correct horse", deviceName: "x", session: null, knownIdentityPub: null };
    const first = await signIn(base);
    expect(first.kind).toBe("totp_required");
    if (first.kind !== "totp_required") return;
    const before = derivations();
    const prelogins = server.sent.filter((s) => s === "prelogin").length;
    const r = await signIn({ ...base, totp: "123456", twoStep: first.twoStep });
    expect(r.kind).toBe("opened");
    expect(derivations()).toBe(before);
    expect(server.sent.filter((s) => s === "prelogin").length).toBe(prelogins + 1);
    const [a, b] = server.logins.slice(-2);
    expect(b!.nonce).toBe(server.nonces.at(-1));
    expect(b!.nonce).not.toBe(a!.nonce);
    expect(b!.totp).toBe("123456");
    expect(server.logins.every((l) => allZero(l.secret))).toBe(true);
    expect(first.twoStep.held).toBe(false);
    // Spent: a second retry with the same hold derives nothing and sends nothing.
    const sentBefore = server.sent.length;
    const again = await signIn({ ...base, totp: "123456", twoStep: first.twoStep });
    expect(again.kind).toBe("failed");
    expect(server.sent.length).toBe(sentBefore);

    // Abandoned: the hold is zeroed by drop.
    const third = await signIn(base);
    if (third.kind !== "totp_required") throw new Error(third.kind);
    third.twoStep.drop();
    expect(third.twoStep.held).toBe(false);
    // A wrong code: the retry's keys are zeroed too.
    server.totp = true;
    const fourth = await signIn(base);
    if (fourth.kind !== "totp_required") throw new Error(fourth.kind);
    server.reg = { ...server.reg!, authPub: toB64(randomBytes(32)) };
    const refused = await signIn({ ...base, totp: "000000", twoStep: fourth.twoStep });
    expect(refused.kind).toBe("invalid_credentials");
    expect(fourth.twoStep.held).toBe(false);
    expect(server.logins.every((l) => allZero(l.secret))).toBe(true);
  }, 120_000);

  it("signIn zeroes the sign secret and the wrap key it derived itself on every exit it owns; a totp_required hands them to its new hold instead", async () => {
    const server = new FakeServer();
    const pins = await pinned();
    const up = await signedUp(server, pins);
    if (up.kind !== "registered") throw new Error(up.kind);
    const base = { wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "correct horse", deviceName: "x", session: null, knownIdentityPub: null };
    // The arrays the one sign-in derived from the password, not the copies it handed to the login.
    type Result = Awaited<ReturnType<typeof signIn>>;
    const own = async (how: string, run: () => Promise<Result>, kind: Result["kind"]) => {
      derived.signSecrets.length = 0;
      derived.wrapKeys.length = 0;
      const r = await run();
      expect(r.kind, how).toBe(kind);
      expect(derived.signSecrets, how).toHaveLength(1);
      expect(derived.wrapKeys, how).toHaveLength(1);
      return { r, s: derived.signSecrets[0]!, w: derived.wrapKeys[0]! };
    };
    const zeroedAt = async (how: string, run: () => Promise<Result>, kind: Result["kind"]) => {
      const { s, w } = await own(how, run, kind);
      expect(s, how).toHaveLength(64);
      expect(allZero(s), `${how}: the sign secret`).toBe(true);
      expect(allZero(w), `${how}: the wrap key`).toBe(true);
    };

    await zeroedAt("opened (the session keeps only the salt, the cost and the wrapped key)", () => signIn(base), "opened");
    await zeroedAt("a wrong password", () => signIn({ ...base, password: "wrong" }), "invalid_credentials");
    await zeroedAt("another identity key known here", () => signIn({ ...base, knownIdentityPub: randomBytes(32) }), "identity_fault");
    server.role = "operator";
    await zeroedAt("the operator account answered", () => signIn(base), "operator");
    server.role = "member";
    server.tamper = (k) => ({ ...k, kdfSalt: toB64(randomBytes(16)) });
    await zeroedAt("another salt answered", () => signIn(base), "answer_refused");
    server.tamper = (k) => ({ ...k, wrappedUvk: "AAAA" });
    await zeroedAt("a wrap that does not open", () => signIn(base), "identity_fault");
    server.tamper = null;
    const login = server.signedLogin.bind(server);
    server.signedLogin = async () => {
      throw new ApiError(429, "rate_limited", "x");
    };
    await zeroedAt("a refused login", () => signIn(base), "refused");
    server.signedLogin = async () => {
      throw new AnsweredCostRefusedError(COST_REFUSED, true, {});
    };
    await zeroedAt("an answered cost refused", () => signIn(base), "answer_refused");
    server.signedLogin = async () => {
      throw new TypeError("Failed to fetch");
    };
    await zeroedAt("a login that failed", () => signIn(base), "failed");
    server.signedLogin = login;

    // The one hand-over: a totp_required gives both arrays to the new hold, live, and the hold zeroes them.
    server.totp = true;
    const { r, s, w } = await own("totp_required", () => signIn(base), "totp_required");
    expect(allZero(s) || allZero(w), "handed to the hold, not zeroed").toBe(false);
    if (r.kind !== "totp_required") throw new Error(r.kind);
    r.twoStep.drop();
    expect(allZero(s) && allZero(w), "the hold zeroes them at its end").toBe(true);
    // A retry derives nothing: the arrays it takes from a hold are zeroed when it ends, opened or refused.
    for (const [how, code, kind] of [["the retry opened", "123456", "opened"], ["the retry refused", "000000", "invalid_credentials"]] as const) {
      const held = await own(`${how}: the first sign-in`, () => signIn(base), "totp_required");
      if (held.r.kind !== "totp_required") throw new Error(held.r.kind);
      const twoStep = held.r.twoStep;
      const authPub = server.reg!.authPub;
      if (kind === "invalid_credentials") server.reg = { ...server.reg!, authPub: toB64(randomBytes(32)) };
      derived.signSecrets.length = 0;
      derived.wrapKeys.length = 0;
      const retry = await signIn({ ...base, totp: code, twoStep });
      server.reg = { ...server.reg!, authPub };
      expect(retry.kind, how).toBe(kind);
      expect(derived.signSecrets.length + derived.wrapKeys.length, `${how}: nothing derived`).toBe(0);
      expect(allZero(held.s), `${how}: the sign secret`).toBe(true);
      expect(allZero(held.w), `${how}: the wrap key`).toBe(true);
    }
  }, 120_000);

  it("the registration carries the sign-in public key and the kit's public sign key, each self-checked, and no old key anywhere", async () => {
    const server = new FakeServer();
    const pins = await pinned();
    const up = await signedUp(server, pins);
    expect(up.kind).toBe("registered");
    if (up.kind !== "registered") return;
    const req = server.reg!;
    expect(namesOldKey(req)).toBe(false);
    expect(fromB64(req.authPub)).toEqual(await signPubFor("correct horse", req.kdfSalt, req.kdfParams));
    expect(req.authPub).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(req.memberRecovery.recoverySignPub).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(fromB64(req.memberRecovery.recoverySignPub)).toEqual((await recoverySignKeypair(up.recoverySecret)).publicKey);
  }, 60_000);

  it("check W3: a registration the server stored and then answered with another salt, cost or wrapped key hands on the account's kit", async () => {
    const pins = await pinned();
    const otherSalt = "CQkJCQkJCQkJCQkJCQkJCQ";
    const lies: [string, (k: AccountKeysV2) => AccountKeysV2][] = [
      ["salt", (k) => ({ ...k, kdfSalt: otherSalt })],
      ["passes", (k) => ({ ...k, kdfParams: { ...k.kdfParams, ops: 4 } })],
      ["memory", (k) => ({ ...k, kdfParams: { ...k.kdfParams, memBytes: k.kdfParams.memBytes * 2 } })],
      ["wrapped key", (k) => ({ ...k, wrappedUvk: k.encryptedIdentitySeed })],
    ];
    for (const [what, lie] of lies) {
      const server = new FakeServer();
      server.tamper = lie;
      const r = await signedUp(server, pins);
      expect(r.kind, what).toBe("stored_unchecked");
      if (r.kind !== "stored_unchecked") return;
      expect(r.reason, what).toBe("bad_response");
      // No keys, no session, nothing to be written; only the kit the server registered, whole, to be shown.
      expect(Object.keys(r).sort(), what).toEqual(["accountId", "kind", "kit", "reason"]);
      expect(await kitPubOf(r.kit.secret), what).toBe(server.reg!.memberRecovery.recoverySignPub);
    }
    // The honest road: registered, the answer's keys the ones sent.
    const server = new FakeServer();
    const up = await signedUp(server, pins);
    expect(up.kind).toBe("registered");
  }, 120_000);

  it("a registration answered by a refusal made nothing; one answered in a shape that cannot be read was stored; one whose outcome cannot be told hands on the account's kit and says why", async () => {
    const pins = await pinned();
    const cases: [string, (s: FakeServer) => void, string, string | null][] = [
      ["a refusal", (s) => (s.refuse = new ApiError(409, "email_taken", "x")), "refused", null],
      ["the server's own JSON success in a shape that cannot be read, naming the account sent", (s) => (s.after = (r: RegisterRequestV2) => new UnreadableAnswerError("x", true, { userId: r.userId })), "stored_unchecked", null],
      ["JSON under the JSON type that names no account", (s) => (s.after = new UnreadableAnswerError("x", true, { error: "upstream_timeout" })), "unknown", "unreadable"],
      ["a success answer that is not the server's JSON", (s) => (s.after = new UnreadableAnswerError("x", false)), "unknown", "unreadable"],
      ["a served cost outside the fence, in an answer naming the account sent", (s) => (s.after = (r: RegisterRequestV2) => new AnsweredCostRefusedError(COST_REFUSED, true, { userId: r.userId })), "stored_unchecked", null],
      ["a served cost outside the fence, in an answer naming another account", (s) => (s.after = new AnsweredCostRefusedError(COST_REFUSED, true, { userId: "0b0b0b0b-0b0b-4b0b-8b0b-0b0b0b0b0b0b" })), "unknown", "unreadable"],
      ["a full session answer naming another account", (s) => (s.userIdOverride = "0b0b0b0b-0b0b-4b0b-8b0b-0b0b0b0b0b0b"), "unknown", "unreadable"],
      ["a server error", (s) => (s.after = new ApiError(502, "http_502", "x")), "unknown", "server_error"],
      ["no answer", (s) => (s.after = new TypeError("Failed to fetch")), "unknown", "no_answer"],
    ];
    for (const [what, arrange, kind, why] of cases) {
      const server = new FakeServer();
      arrange(server);
      const r = await signedUp(server, pins);
      expect(r.kind, what).toBe(kind);
      if (r.kind === "stored_unchecked" || r.kind === "unknown") expect(await kitPubOf(r.kit.secret), what).toBe(server.reg!.memberRecovery.recoverySignPub);
      else expect("kit" in r, what).toBe(false);
      if (r.kind === "unknown") expect(r.why, what).toBe(why);
    }
  }, 120_000);

  it("a server that substitutes the identity key or drops the genesis is the identity fault", async () => {
    const server = new FakeServer();
    const pins = await pinned();
    server.tamper = (k) => ({ ...k, genesis: null });
    // At a registration the server already stored the account: its kit is handed on with the refusal.
    const up = await signedUp(server, pins);
    expect(up.kind === "stored_unchecked" && up.reason).toBe("no_genesis");
    expect(up.kind === "stored_unchecked" && (await kitPubOf(up.kit.secret))).toBe(server.reg!.memberRecovery.recoverySignPub);
    server.tamper = (k) => ({ ...k, identityPub: "dmn5TI1-jtERdRVMZoWG5QFr3LXPGreVJcHDayMnGio" });
    const r = await signIn({ wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "correct horse", deviceName: "x", session: null, knownIdentityPub: null });
    expect(r).toEqual({ kind: "identity_fault", reason: "identity_pub_mismatch" });
  }, 60_000);

  it("the operator account is refused on the web, and the browser's own records of another account are an identity fault", async () => {
    const server = new FakeServer();
    const pins = await pinned();
    const up = await signedUp(server, pins);
    expect(up.kind).toBe("registered");
    server.role = "operator";
    const op = await signIn({ wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "correct horse", deviceName: "x", session: null, knownIdentityPub: null });
    expect(op.kind).toBe("operator");
    server.role = "member";
    const other = await signIn({
      wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "correct horse", deviceName: "x", session: null,
      knownIdentityPub: () => {
        throw new Error("bound to another account");
      },
    });
    expect(other).toEqual({ kind: "identity_fault", reason: "self_identity_mismatch", servedUserId: server.reg!.userId });
  }, 60_000);

  it("unlocking a held session opens the account here and sends nothing derived from the password", async () => {
    const server = new FakeServer();
    const pins = await pinned();
    const up = await signedUp(server, pins);
    if (up.kind !== "registered") throw new Error("register");
    server.sent = [];
    const wrong = await unlockSession({ wire: server, pins, origin: ORIGIN, userId: server.reg!.userId, password: "nope", knownIdentityPub: null });
    expect(wrong.kind).toBe("wrong_password");
    const ok = await unlockSession({ wire: server, pins, origin: ORIGIN, userId: server.reg!.userId, password: "correct horse", knownIdentityPub: up.opened.identity.publicKey });
    expect(ok.kind).toBe("opened");
    expect(server.sent).toEqual(["account/keys", "account/keys"]);
    server.tamper = (k) => ({ ...k, genesis: null });
    const bad = await unlockSession({ wire: server, pins, origin: ORIGIN, userId: server.reg!.userId, password: "correct horse", knownIdentityPub: null });
    expect(bad).toEqual({ kind: "identity_fault", reason: "no_genesis" });
  }, 60_000);

  it("a forked origin stops sign-in before anything is sent", async () => {
    const server = new FakeServer();
    let served = base.slice(0, 2);
    const pins = new PinStore(memoryStorage(), async () => ({ cards: served, rotations: [] }), null);
    const g = await pins.begin(ORIGIN);
    if (g.kind !== "needs_trust_gate") throw new Error("gate");
    pins.confirmTrustGate(g.ticket);
    served = cards.chains.find((c: { name: string }) => c.name === "public").cards.map((c: { frameB64: string }) => c.frameB64);
    const r = await signIn({ wire: server, pins, origin: ORIGIN, email: "alice@example.com", password: "pw", deviceName: "x", session: null, knownIdentityPub: null });
    expect(r.kind).toBe("pin");
    expect(server.sent).toEqual([]);
  });
});
