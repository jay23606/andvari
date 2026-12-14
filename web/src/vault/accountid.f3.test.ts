import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2, ClientPolicyV2, NewDevice, RecoveryCommitRequestV2, RegisterRequestV2, SessionResponseV2, SignupStartRequest } from "../api/wire";
import { UnreadableAnswerError } from "../api/wireclient";
import * as Seam from "../crypto/accountf3seam.testkit";
import { accountIdOfSeed, f3Accounts, identityPubOfSeed, INSTANCE, oldForm, type RigAccount, servedKeys, USER } from "../crypto/accountf3rig.testkit";
import { adIdkey, adUvk } from "../crypto/ad";
import { fromB64, toB64 } from "../crypto/bytes";
import { open as openEnvelope, openKey } from "../crypto/envelope";
import { masterKey, wrapKey } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { kitDisplayForm } from "../crypto/trust/recoverykit";
import { vector } from "../crypto/trust/vectors";
import { IDENTITY_PUB_MISMATCH, wipeOpened } from "./accountopen";
import { commitKitRecovery, type KitRecoveryWire, parseKitInput, verifyKit } from "./kitflow";
import { completeSignup, type OnboardWire } from "./onboardflow";
import { PinStore } from "./pinstore";
import { buildRegistration, type Registration } from "./registration";

/**
 * The account ID is the short form of F3 (spec 01 §5: "Identity fingerprint = lowercase-hex F3 ... Short form = first 32
 * hex chars"; §5.6: F3 replaces the old form for "the account ID on the recovery kit and in every notice"), computed over
 * the SEED-derived keys, never over what the server serves.
 *
 * 1. For each seed row of f3.json, the opened account's ID is the row's `shortForm`; the old form (`SHA-256(identityPub)`
 *    cut to 32 hex) is never what the web shows.
 * 2. The ID is public: after the account's keys are wiped it is still the short form of F3.
 * 3. The ID does not follow a served key: an account opened with a served `identityPub` that is not the seed's is the
 *    identity fault, never an ID.
 * 4. The export names the same ID as the kit.
 * 5. Every kit the web shows names it: a registration's (opened, stored but refused by this browser's check, or with an
 *    outcome that cannot be told) and a kit recovery's (recovered, stored but refused, cannot be told), each the short
 *    form of F3 of the account's own seed, never the old form.
 *
 * The expected IDs are made outside the account-ID code: f3.json's values, or for a fresh seed, the identity key from the
 * seed (tweetnacl), the ML-KEM key from the shared derivation (graded on f3.json by its own test), and F3 by Node's
 * SHA-256. The sites that show an opened account's ID are held to the one call by the source guard
 * (`accountid.sourceguard.test.ts`).
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const PASSWORD = "correct horse";
const NEW_PASSWORD = "new horse battery";
const EMAIL = "alice@example.com";
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const cards = vector("instancecard.json");
const base: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const policy = { kdfParams: KDF, signup: { mode: "open", full: false, ageConfirmRequired: true, powBits: 0 } } as unknown as ClientPolicyV2;

let accounts: RigAccount[];

beforeAll(async () => {
  await initSodium();
  accounts = f3Accounts();
});

async function pinned(): Promise<PinStore> {
  const pins = new PinStore(memoryStorage(), async () => ({ cards: base.slice(0, 2), rotations: [] }), null);
  const g = await pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error("test: gate");
  pins.confirmTrustGate(g.ticket);
  return pins;
}

/** The old form of the account whose seed is [seed]: what no kit may show. */
const oldIdOf = (seed: Uint8Array): string => oldForm(identityPubOfSeed(seed)).slice(0, 32);

/** The identity seed a registration sealed, opened from what the server received with the account's password. */
async function seedOfRegistration(req: RegisterRequestV2, password: string): Promise<Uint8Array> {
  const mk = masterKey(password, fromB64(req.kdfSalt), req.kdfParams);
  const wk = await wrapKey(mk);
  mk.fill(0);
  const uvk = openEnvelope(wk, fromB64(req.wrappedUvk), adUvk(req.userId));
  wk.fill(0);
  try {
    return openKey(uvk, fromB64(req.encryptedIdentitySeed), adIdkey(req.userId), "the identity seed");
  } finally {
    uvk.fill(0);
  }
}

/** A sign-up server that keeps what it was sent (the shape of the onboarding tests' server). */
class SignupServer implements OnboardWire {
  reg: RegisterRequestV2 | null = null;
  tamper: ((k: AccountKeysV2) => AccountKeysV2) | null = null;
  after: unknown = null;
  newDevice(name: string): NewDevice {
    return { platform: "web", name, deviceSecret: "A".repeat(43) };
  }
  async prelogin() {
    return { kdfSalt: this.reg!.kdfSalt, kdfParams: this.reg!.kdfParams };
  }
  async signedLogin(): Promise<SessionResponseV2> {
    throw new ApiError(401, "invalid_credentials", "x");
  }
  async signupStart(req: SignupStartRequest) {
    void req;
  }
  async signupVerify() {
    return { signupTicket: "ticket", expiresAt: 1 };
  }
  async accountKeys(): Promise<AccountKeysV2> {
    return this.keys();
  }
  private keys(): AccountKeysV2 {
    const r = this.reg!;
    const k: AccountKeysV2 = {
      kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub,
      recoveryConfirmed: false, personalWrap: r.personalWrap, genesis: r.genesis,
    };
    return this.tamper ? this.tamper(k) : k;
  }
  async register(req: RegisterRequestV2): Promise<SessionResponseV2> {
    this.reg = req;
    if (this.after !== null) throw this.after;
    return { userId: req.userId, deviceId: "d0000000-0000-4000-8000-000000000001", accessToken: "a", refreshToken: "r", accountKeys: this.keys(), role: "member", totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId: "kit-1" };
  }
}

async function signUp(server: SignupServer) {
  const pins = await pinned();
  return completeSignup({
    wire: server, pins, origin: ORIGIN, pin: pins.pinFor(ORIGIN)!, policy, email: EMAIL, displayName: "Alice", password: PASSWORD, signupTicket: "ticket",
    ageConfirmed: true, deviceName: "Firefox", nowMs: 1763164800000,
  });
}

/** A kit-recovery server over a registration (the shape of the kit tests' server). */
class KitServer implements KitRecoveryWire {
  kitPart: { recoveryWrappedUvk: string; recoverySignPub: string };
  throwAfterStore: unknown = null;
  constructor(readonly reg: Registration) {
    this.kitPart = reg.request.memberRecovery;
  }
  newDevice(name: string): NewDevice {
    return { platform: "web", name, deviceSecret: "A".repeat(43) };
  }
  async recoverySelfVerify(email: string, kitSignSecret: Uint8Array) {
    const r = this.reg.request;
    // The kit key's public half (the last 32 bytes of the sign secret) must be the stored one; the secret is zeroed, as the wire does.
    const by = toB64(kitSignSecret.slice(32));
    kitSignSecret.fill(0);
    if (email !== EMAIL || by !== this.kitPart.recoverySignPub) throw new ApiError(401, "invalid_credentials", "x");
    return { recoveryTicket: "ticket", userId: r.userId, recoveryWrappedUvk: this.kitPart.recoveryWrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub };
  }
  async recoverySelfCommit(_email: string, req: RecoveryCommitRequestV2): Promise<SessionResponseV2> {
    this.kitPart = req.newMemberRecovery;
    if (this.throwAfterStore !== null) throw this.throwAfterStore;
    const r = this.reg.request;
    const accountKeys: AccountKeysV2 = {
      kdfSalt: req.newKdfSalt, kdfParams: req.newKdfParams, wrappedUvk: req.newWrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed,
      identityPub: r.identityPub, recoveryConfirmed: false, personalWrap: r.personalWrap, genesis: r.genesis,
    };
    return { userId: r.userId, deviceId: "d0000000-0000-4000-8000-000000000001", accessToken: "a", refreshToken: "r", accountKeys, role: "member", totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId: "kit-2" };
  }
}

/** A registration, its kit server, and the account's identity seed (opened from the request with the UVK it sealed). */
async function kitAccount(): Promise<{ pins: PinStore; reg: Registration; server: KitServer; seed: Uint8Array }> {
  const pins = await pinned();
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1763164800000,
  });
  const seed = openKey(reg.uvk.slice(), fromB64(reg.request.encryptedIdentitySeed), adIdkey(reg.userId), "the identity seed");
  return { pins, reg, server: new KitServer(reg), seed };
}

async function recoverWithKit(k: { pins: PinStore; reg: Registration; server: KitServer }) {
  const input = parseKitInput(kitDisplayForm(k.reg.recoverySecret), EMAIL);
  if (input.kind !== "typed") throw new Error("test: the kit does not parse");
  const v = await verifyKit({ wire: k.server, pins: k.pins, origin: ORIGIN, input, knownIdentityPub: () => null });
  if (v.kind !== "verified") throw new Error(`test: the kit did not verify: ${v.kind}`);
  return commitKitRecovery({ wire: k.server, pins: k.pins, origin: ORIGIN, verified: v.verified, newPassword: NEW_PASSWORD, kdfParams: KDF, deviceName: "x" });
}

describe("AccountIdF3Test", () => {
  it("theOpenedAccountsIdIsTheVectorsShortFormOfF3", async () => {
    for (const a of accounts) {
      const uvk = randomBytes(32);
      const r = await Seam.openWith(USER, uvk, servedKeys(a, uvk), INSTANCE);
      expect(r.kind, `${a.name}: the account opens`).toBe("opened");
      if (r.kind !== "opened") continue;
      const id = await Seam.accountIdOfOpened(r.account);
      expect(id, `${a.name}: f3.json's short form`).toBe(a.shortForm);
      expect(id.length).toBe(32);
      expect(id, `${a.name}: never the old form`).not.toBe(a.old.slice(0, 32));
      expect(id, `${a.name}: the same as made outside the account-ID code from the seed`).toBe(await accountIdOfSeed(a.seed));
      wipeOpened(r.account);
    }
  });

  it("theAccountIdIsTheShortFormOfF3BeforeAndAfterTheWipe", async () => {
    for (const a of accounts) {
      const uvk = randomBytes(32);
      const r = await Seam.openWith(USER, uvk, servedKeys(a, uvk), INSTANCE);
      if (r.kind !== "opened") throw new Error(`test: ${a.name} did not open`);
      expect(await Seam.accountIdOfOpened(r.account), `${a.name}: before the wipe`).toBe(a.shortForm);
      wipeOpened(r.account);
      expect(await Seam.accountIdOfOpened(r.account), `${a.name}: readable after the wipe`).toBe(a.shortForm);
    }
  });

  it("aServedIdentityKeyThatIsNotTheSeedsGivesNoId", async () => {
    const [alice, bob] = accounts as [RigAccount, RigAccount];
    const uvk = randomBytes(32);
    const r = await Seam.openWith(USER, uvk, servedKeys(alice, uvk, bob.identityB64), INSTANCE);
    expect(r).toEqual({ kind: "identity_fault", reason: IDENTITY_PUB_MISMATCH });
  });

  it("theExportNamesTheKitsAccountId", async () => {
    for (const a of accounts) {
      const uvk = randomBytes(32);
      const r = await Seam.openWith(USER, uvk, servedKeys(a, uvk), INSTANCE);
      if (r.kind !== "opened") throw new Error(`test: ${a.name} did not open`);
      expect(await Seam.exportAccountId(r.account, null), `${a.name}: the export's identityFingerprint`).toBe(a.shortForm);
    }
  });

  it("aRegistrationsKitNamesTheShortFormOfF3OfTheNewSeed", async () => {
    const server = new SignupServer();
    const up = await signUp(server);
    expect(up.kind).toBe("registered");
    if (up.kind !== "registered") return;
    const seed = openKey(up.opened.uvk.slice(), fromB64(server.reg!.encryptedIdentitySeed), adIdkey(up.opened.userId), "the identity seed");
    const expected = await accountIdOfSeed(seed);
    const id = await Seam.accountIdOfOpened(up.opened);
    expect(id, "the kit of a new account names the short form of F3 of its seed").toBe(expected);
    expect(id, "never the old form").not.toBe(oldIdOf(seed));
  }, 120_000);

  it("aRegistrationStoredButRefusedHereOrUntoldHandsOnTheF3Id", async () => {
    const cases: Array<[string, (s: SignupServer) => void, string]> = [
      ["the answer's keys are not the ones sent", (s) => (s.tamper = (k) => ({ ...k, kdfSalt: "CQkJCQkJCQkJCQkJCQkJCQ" })), "stored_unchecked"],
      ["no answer", (s) => (s.after = new TypeError("Failed to fetch")), "unknown"],
    ];
    for (const [what, arrange, kind] of cases) {
      const server = new SignupServer();
      arrange(server);
      const r = await signUp(server);
      expect(r.kind, what).toBe(kind);
      if (r.kind !== "stored_unchecked" && r.kind !== "unknown") continue;
      const seed = await seedOfRegistration(server.reg!, PASSWORD);
      const id = await Seam.storedKitAccountId(r);
      expect(id, `${what}: the kit handed on names the short form of F3 of the account's seed`).toBe(await accountIdOfSeed(seed));
      expect(id, `${what}: never the old form`).not.toBe(oldIdOf(seed));
    }
  }, 240_000);

  it("aKitRecoverysNewKitNamesTheShortFormOfF3", async () => {
    const recovered = await kitAccount();
    const c = await recoverWithKit(recovered);
    expect(c.kind).toBe("recovered");
    if (c.kind === "recovered") {
      expect(await Seam.accountIdOfOpened(c.opened), "recovered: the new kit's account ID").toBe(await accountIdOfSeed(recovered.seed));
      expect(await Seam.accountIdOfOpened(c.opened), "recovered: never the old form").not.toBe(oldIdOf(recovered.seed));
    }
    const cases: Array<[string, (k: { reg: Registration; server: KitServer }) => void, string]> = [
      ["the server's own answer that cannot be read, naming the account", (k) => (k.server.throwAfterStore = new UnreadableAnswerError("x", true, { userId: k.reg.userId })), "stored_unchecked"],
      ["an answer that names no account", (k) => (k.server.throwAfterStore = new UnreadableAnswerError("x", true, {})), "unknown"],
    ];
    for (const [what, arrange, kind] of cases) {
      const k = await kitAccount();
      arrange(k);
      const r = await recoverWithKit(k);
      expect(r.kind, what).toBe(kind);
      if (r.kind !== "stored_unchecked" && r.kind !== "unknown") continue;
      const id = await Seam.storedKitAccountId(r);
      expect(id, `${what}: the kit handed on names the short form of F3 of the account's seed`).toBe(await accountIdOfSeed(k.seed));
      expect(id, `${what}: never the old form`).not.toBe(oldIdOf(k.seed));
    }
  }, 360_000);
});
