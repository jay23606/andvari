import { beforeAll, describe, expect, it } from "vitest";
import { LOGIN, RECOVERY_VERIFY, signProof } from "../crypto/authproof";
import { fromB64, toB64, utf8 } from "../crypto/bytes";
import { randomBytes, signKeypairFromSeed } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { FakeKitProofs, FakeLoginProofs } from "./fakeproofs.testkit";

/**
 * The fake servers' proof checks are no looser than the server's (SignInProof.kt): a prelogin nonce is bound to the
 * purpose it was asked for and is spent by the first check that takes it, whatever that check's purpose; the kit
 * commit's ticket is spent by its first commit.
 */
const ORIGIN = "https://vault.example.org";
const EMAIL = "dana@example.org";
const KDF = { kdfSalt: "c2FsdA", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } };

let keys: { publicKey: Uint8Array; privateKey: Uint8Array };

/** A request whose proof [keys] signs for [purpose] and [subject] over [nonceB64] and the exact bytes of [body]. */
function proved(purpose: string, subject: string, nonceB64: string, body: object): RequestInit {
  const text = JSON.stringify(body);
  return { method: "POST", body: text, headers: { "X-Andvari-Proof": signProof(keys.privateKey, purpose, ORIGIN, subject, fromB64(nonceB64), utf8(text)) } };
}

describe("fake proofs: nonces bound to their purpose, the ticket spent", () => {
  beforeAll(async () => {
    await initSodium();
    keys = signKeypairFromSeed(randomBytes(32));
  });

  it("a login nonce lets one login through", () => {
    const p = new FakeLoginProofs(ORIGIN);
    const { nonce } = p.prelogin(KDF);
    expect(p.checkLogin(proved(LOGIN, EMAIL, nonce, { email: EMAIL }), keys.publicKey)).toEqual({ ok: true });
    expect(p.checkLogin(proved(LOGIN, EMAIL, nonce, { email: EMAIL }), keys.publicKey)).toEqual({ ok: false, status: 401, error: "invalid_credentials" });
  });

  it("a nonce asked for the kit's check never lets a login through", () => {
    const p = new FakeLoginProofs(ORIGIN);
    const { nonce } = p.prelogin(KDF, RECOVERY_VERIFY);
    expect(p.checkLogin(proved(LOGIN, EMAIL, nonce, { email: EMAIL }), keys.publicKey)).toEqual({ ok: false, status: 401, error: "invalid_credentials" });
    expect(p.accepted).toEqual([]);
  });

  it("the kit's check takes only a nonce asked for it", () => {
    const k = new FakeKitProofs(ORIGIN);
    const forLogin = k.prelogin(KDF, LOGIN).nonce;
    expect(k.checkVerify(proved(RECOVERY_VERIFY, EMAIL, forLogin, { email: EMAIL }), keys.publicKey).ok).toBe(false);
    const forKit = k.prelogin(KDF).nonce;
    expect(k.checkVerify(proved(RECOVERY_VERIFY, EMAIL, forKit, { email: EMAIL }), keys.publicKey)).toEqual({ ok: true });
    expect(k.checkVerify(proved(RECOVERY_VERIFY, EMAIL, forKit, { email: EMAIL }), keys.publicKey).ok).toBe(false);
  });

  it("the commit spends its ticket: a second commit on the same ticket is refused", () => {
    const k = new FakeKitProofs(ORIGIN);
    const ticket = toB64(randomBytes(32));
    const body = { recoveryTicket: ticket, newAuthPub: "QQ" };
    expect(k.checkCommit(proved("recovery-commit", EMAIL, ticket, body), EMAIL, keys.publicKey)).toEqual({ ok: true });
    expect(k.checkCommit(proved("recovery-commit", EMAIL, ticket, body), EMAIL, keys.publicKey)).toEqual({ ok: false, status: 401, error: "invalid_ticket" });
    expect(k.accepted).toEqual(["recovery-commit"]);
  });
});
