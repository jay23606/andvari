import nacl from "tweetnacl";
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2, ClientPolicyV2, NewDevice, RegisterRequestV2, SessionResponseV2, SignupStartRequest } from "../api/wire";
import * as Seam from "../crypto/accountf3seam.testkit";
import { Statement, identityPubOfSeed, q } from "../crypto/accountf3rig.testkit";
import { adIdkey, adUvk } from "../crypto/ad";
import { fromB64 } from "../crypto/bytes";
import { open as openEnvelope, openKey } from "../crypto/envelope";
import { purposeOf, signerOf, statementOf } from "../crypto/genesisv3rig.testkit";
import { masterKey, wrapKey } from "../crypto/keys";
import { Oracle, concat, toHex } from "../crypto/pqrows.testkit";
import { accountKemFromIdentitySeed } from "../crypto/pqseam.testkit";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { wipeOpened } from "./accountopen";
import { completeSignup, type OnboardWire } from "./onboardflow";
import { PinStore } from "./pinstore";

/**
 * The web's registration signs a version-3 genesis and nothing else (spec 01 §5.4; spec 03 §14.3: "`genesis` is the
 * version-3 genesis"), seen from the server's side of the wire, mirroring core's `GenesisV3RegisterSignsTest`: the
 * genesis in the register body a real `completeSignup` sent is, byte for byte, the version-3 template with the new
 * account's `userId`, its seed-derived X25519 key, `kemKey` = `hexLower(SHA-256(ek))` of the ML-KEM key of the SAME
 * seed, `pqSig` `"none"`, the pinned instance and the personal vault, signed by that seed's Ed25519 key. The seed is
 * opened from what the server received, with the password; the ek, the Ed25519 key and the signature check are made
 * here (the shared derivation graded on f3.json, tweetnacl), not by the registration. The web's own unlock check takes it
 * with the seed's ek hash, and the sign-up's own open of the server's answer opens it.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const PASSWORD = "correct horse";
const EMAIL = "alice@example.com";
const ORIGIN = "https://vault.example.org";
const NOW = 1763164800000;
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const cards = vector("instancecard.json");
const base: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const policy = { kdfParams: KDF, signup: { mode: "open", full: false, ageConfirmRequired: true, powBits: 0 } } as unknown as ClientPolicyV2;

beforeAll(async () => {
  await initSodium();
});

/** A sign-up server that keeps what it was sent and answers with it. */
class SignupServer implements OnboardWire {
  reg: RegisterRequestV2 | null = null;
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
    return {
      kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub,
      recoveryConfirmed: false, personalWrap: r.personalWrap, genesis: r.genesis,
    };
  }
  async register(req: RegisterRequestV2): Promise<SessionResponseV2> {
    this.reg = req;
    return { userId: req.userId, deviceId: "d0000000-0000-4000-8000-000000000001", accessToken: "a", refreshToken: "r", accountKeys: this.keys(), role: "member", totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId: "kit-1" };
  }
}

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

describe("GenesisV3RegisterSignsTest", () => {
  it("theRegistrationSendsTheVersion3GenesisOfItsOwnSeed", async () => {
    const pins = new PinStore(memoryStorage(), async () => ({ cards: base.slice(0, 2), rotations: [] }), null);
    const g = await pins.begin(ORIGIN);
    if (g.kind !== "needs_trust_gate") throw new Error("test: gate");
    pins.confirmTrustGate(g.ticket);
    const pin = pins.pinFor(ORIGIN)!;
    const server = new SignupServer();
    const up = await completeSignup({
      wire: server, pins, origin: ORIGIN, pin, policy, email: EMAIL, displayName: "Alice", password: PASSWORD, signupTicket: "ticket",
      ageConfirmed: true, deviceName: "Firefox", nowMs: NOW,
    });
    const sent = server.reg;
    expect(sent, "the registration reached the server").not.toBeNull();
    if (sent === null) return;
    expect(up.kind, "the sign-up's own open of the server's answer takes the version-3 genesis").toBe("registered");
    if (up.kind === "registered") wipeOpened(up.opened);

    // The new account's keys, made here from the seed the server received.
    const seed = await seedOfRegistration(sent, PASSWORD);
    const kem = await accountKemFromIdentitySeed(seed.slice());
    kem.dk.fill(0);
    const ekSha256 = Oracle.sha256(kem.ek);
    const sign = nacl.sign.keyPair.fromSeed(seed);
    const identityPub = fromB64(sent.identityPub);
    expect(toHex(identityPub), "the identity key sent is the seed's").toBe(toHex(identityPubOfSeed(seed)));

    const f = fromB64(sent.genesis);
    expect(purposeOf(f), "an account genesis (0x05)").toBe(0x05);
    expect(toHex(signerOf(f)), "signed by the new seed's Ed25519 key").toBe(toHex(sign.publicKey));
    const statement = statementOf(f);
    const createdAt = /"createdAt":(\d+)\}$/.exec(statement ?? "")?.[1];
    expect(createdAt, `${statement}`).toBe(String(NOW));
    const expected = Statement.v3(sent.userId, sent.identityPub, toHex(ekSha256))
      .with("instanceId", q(pin.instanceId))
      .with("personalVaultId", q(sent.personalWrap!.vaultId))
      .with("createdAt", String(NOW))
      .render();
    expect(statement, "the version-3 template, byte for byte, naming the new seed's ML-KEM key").toBe(expected);
    // The signature over M = "andvari/v2|signed-statement" ‖ 0x00 ‖ magic ‖ purpose ‖ signer ‖ statement (spec 01 §5.1).
    const message = concat(new TextEncoder().encode("andvari/v2|signed-statement"), new Uint8Array([0]), f.subarray(0, 5), f.subarray(5, 37), f.subarray(101));
    expect(nacl.sign.detached.verify(message, f.subarray(37, 101), sign.publicKey), "a valid Ed25519 signature by the seed's key").toBe(true);

    // The web's unlock check takes it with the seed's ek hash.
    const v = Seam.verifyAtUnlock(f, sign.publicKey, identityPub, ekSha256, sent.userId, pin.instanceId, sent.personalWrap!.vaultId);
    expect(v.ok).toBe(true);
    if (v.ok) expect(Seam.kemKeyOfFields(v.value.fields)).toBe(toHex(ekSha256));
    seed.fill(0);
  }, 120_000);
});
