import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import {
  messageParts,
  PROOF_LABEL,
  proofMessage,
  purposeOf,
  selfCheck,
  signingVerifier,
  signProof,
} from "./authproof";
import { concat, fromB64, toB64, utf8 } from "./bytes";
import { authKey, authSignKeypair, authSignSeed, type KdfParams, masterKey } from "./keys";
import { checkedSignPubB64, recoveryAuthKey, recoverySignKeypair, recoverySignSeed } from "./member-recovery";
import { ed25519PkToCurve25519, sha256Sync, signDetached, signKeypairFromSeed, type KeyPairBytes } from "./provider";
import { initSodium } from "./sodium";

/**
 * The signing sign-in graded off the SAME spec/test-vectors/auth-proof.json the Kotlin engine and the server read:
 * the anchor, every key row, every proof row, the canonical purposes and origins, and the refuse rows every client
 * grades (the message side: M and the signature rebuilt from the row's inputs, never a client verify).
 */
const vectorsDir = fileURLToPath(new URL("../../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "auth-proof.json", "utf-8"));

const hex = (h: string): Uint8Array => Uint8Array.from(h.match(/../g) ?? [], (b) => parseInt(b, 16));
const b64 = (s: string): Uint8Array => (s === "" ? new Uint8Array(0) : fromB64(s));

interface ProofRow {
  name: string;
  key: string;
  purpose: string;
  origin: string;
  subject: string;
  nonceB64: string;
  bodyB64: string;
  bodySha256B64: string;
  messageB64: string;
  signatureB64: string;
}

interface RefuseRow {
  name: string;
  base: string;
  publicKeyB64: string;
  messageB64: string;
  signatureB64: string;
  graders: string;
  bodyB64?: string;
  signedMessageB64?: string;
  signedBy?: string;
}

const proofs = v.proofs as ProofRow[];
const baseOf = (name: string): ProofRow => proofs.find((p) => p.name === name)!;

/** The keypair a row names: keys.chain, a keys.mk row, the kit or the identity joint key. */
async function keypairOf(name: string): Promise<KeyPairBytes> {
  if (name === "chain") return authSignKeypair(fromB64(v.keys.chain.mkB64));
  if (name === "kit") return recoverySignKeypair(fromB64(v.keys.kit.recoverySecretB64));
  if (name === "identity") return signKeypairFromSeed(fromB64(v.keys.identity.identitySeedB64));
  const row = (v.keys.mk as { name: string; mkB64: string }[]).find((r) => r.name === name)!;
  return authSignKeypair(fromB64(row.mkB64));
}

describe("auth-proof.json", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("anchor: RFC 8032 TEST 1 through the same primitives", () => {
    const kp = signKeypairFromSeed(hex(v.anchor.seedHex));
    expect(toB64(kp.publicKey)).toBe(toB64(hex(v.anchor.publicKeyHex)));
    expect(toB64(signDetached(kp.privateKey, hex(v.anchor.messageHex)))).toBe(toB64(hex(v.anchor.signatureHex)));
  });

  it("keys.chain: password to master key under the production cost, to the sign seed and its public key; authKey unchanged", async () => {
    const c = v.keys.chain;
    const mk = masterKey(c.passwordUtf8, fromB64(c.saltB64), c.kdfParams as KdfParams);
    expect(toB64(mk)).toBe(c.mkB64);
    expect(toB64(await authSignSeed(mk))).toBe(c.authSignSeedB64);
    expect(toB64((await authSignKeypair(mk)).publicKey)).toBe(c.authSignPubB64);
    expect(toB64(await authKey(mk))).toBe(c.authKeyB64);
  }, 60_000);

  it("keys.mk: every row", async () => {
    const rows = v.keys.mk as { name: string; mkB64: string; authSignSeedB64: string; authSignPubB64: string; authKeyB64: string }[];
    expect(rows.map((r) => r.name)).toEqual(["mk-a", "mk-b"]);
    for (const r of rows) {
      const mk = fromB64(r.mkB64);
      expect(toB64(await authSignSeed(mk))).toBe(r.authSignSeedB64);
      expect(toB64((await authSignKeypair(mk)).publicKey)).toBe(r.authSignPubB64);
      expect(toB64(await authKey(mk))).toBe(r.authKeyB64);
    }
  });

  it("keys.kit: the kit's sign seed, its public key (checked) and the old kit key unchanged", async () => {
    const k = v.keys.kit;
    const secret = fromB64(k.recoverySecretB64);
    expect(toB64(await recoverySignSeed(secret))).toBe(k.recoverySignSeedB64);
    expect(toB64((await recoverySignKeypair(secret)).publicKey)).toBe(k.recoverySignPubB64);
    expect(await checkedSignPubB64(secret)).toBe(k.recoverySignPubB64);
    expect(toB64(await recoveryAuthKey(secret))).toBe(k.recoveryAuthKeyB64);
    expect(toB64(secret)).toBe(k.recoverySecretB64);
  });

  it("keys.identity: the joint key and its X25519 image", () => {
    const i = v.keys.identity;
    const kp = signKeypairFromSeed(fromB64(i.identitySeedB64));
    expect(toB64(kp.publicKey)).toBe(i.signPubB64);
    expect(toB64(ed25519PkToCurve25519(kp.publicKey))).toBe(i.identityPubB64);
  });

  it("the stored form of a sign-in key is ed25519:v1: and its 43 characters (the verifierForm row named signing)", async () => {
    const row = (v.verifierForm.rows as { name: string; verifier: string }[]).find((r) => r.name === "signing")!;
    expect(signingVerifier((await keypairOf("chain")).publicKey)).toBe(row.verifier);
    expect(() => signingVerifier(new Uint8Array(31))).toThrow();
  });

  it("every proofs row: the body hash, M and the header byte for byte", async () => {
    expect(proofs.map((p) => p.name)).toEqual([
      "login",
      "device-link-pickup",
      "reauth-password",
      "reauth-admin-revoke-empty-body",
      "recovery-verify",
      "recovery-commit",
      "auth-key-upgrade",
    ]);
    for (const p of proofs) {
      const kp = await keypairOf(p.key);
      const body = b64(p.bodyB64);
      expect(toB64(sha256Sync(body)), p.name).toBe(p.bodySha256B64);
      const m = proofMessage(p.purpose, p.origin, p.subject, fromB64(p.nonceB64), body);
      expect(toB64(m), p.name).toBe(p.messageB64);
      const header = signProof(kp.privateKey, p.purpose, p.origin, p.subject, fromB64(p.nonceB64), body);
      expect(header, p.name).toBe(`${p.nonceB64}.${p.signatureB64}`);
      expect(header.length, p.name).toBe(43 + 1 + 86);
      expect(selfCheck(kp), p.name).toBe(true);
    }
  });

  it("canonical.purposes: the purpose from the route template and its canonical parameters", () => {
    const rows = v.canonical.purposes as { method: string; template: string; params: Record<string, string>; purpose: string }[];
    expect(rows).toHaveLength(3);
    for (const r of rows) expect(purposeOf(r.method, r.template, r.params)).toBe(r.purpose);
  });

  it("canonical.origins: only the canonical origin is signed for; the others build no message", async () => {
    const rows = v.canonical.origins as { origin: string; expect: string }[];
    expect(rows.map((r) => r.expect)).toEqual(["ok", "refused", "refused", "refused"]);
    const base = baseOf("login");
    const kp = await keypairOf("chain");
    for (const r of rows) {
      const sign = () => signProof(kp.privateKey, base.purpose, r.origin, base.subject, fromB64(base.nonceB64), b64(base.bodyB64));
      if (r.expect === "ok") expect(sign()).toBe(`${base.nonceB64}.${base.signatureB64}`);
      else expect(sign, r.origin).toThrow();
    }
  });

  it("a nonce that is not 32 bytes, or a part with a NUL, builds no message", () => {
    const base = baseOf("login");
    const body = b64(base.bodyB64);
    expect(() => proofMessage(base.purpose, base.origin, base.subject, new Uint8Array(31), body)).toThrow();
    expect(() => proofMessage(base.purpose, base.origin, base.subject, new Uint8Array(33), body)).toThrow();
    expect(() => proofMessage("log\u0000in", base.origin, base.subject, fromB64(base.nonceB64), body)).toThrow();
    expect(() => proofMessage(base.purpose, base.origin, "p\u00e9rson@example.org", fromB64(base.nonceB64), body)).toThrow();
  });

  describe("refuse rows every client grades", () => {
    const all = (v.refuse.rows as RefuseRow[]).filter((r) => r.graders === "all");
    const serverOnly = (v.refuse.rows as RefuseRow[]).filter((r) => r.graders === "server");

    it("the file holds the twelve rows for every client and the three for the server alone", () => {
      expect(all.map((r) => r.name)).toEqual([
        "other purpose",
        "other origin",
        "other subject",
        "other nonce",
        "one body byte changed",
        "empty body hashed as 32 zero bytes",
        "flipped signature bit",
        "public key of 31 bytes",
        "public key of 33 bytes",
        "signature of 63 bytes",
        "kit key signs the sign-in purpose",
        "identity joint key on login",
      ]);
      expect(serverOnly).toHaveLength(3);
    });

    it("a row that changes one part of M: M rebuilt from that part equals the row, differs from the base, and so does its signature", async () => {
      const chain = await keypairOf("chain");
      for (const r of all.slice(0, 5)) {
        const base = baseOf(r.base);
        const parts = messageParts(b64(r.messageB64));
        expect(parts, r.name).not.toBeNull();
        const body = b64(r.bodyB64 ?? base.bodyB64);
        const m = proofMessage(parts!.purpose, parts!.origin, parts!.subject, parts!.nonce, body);
        expect(toB64(m), r.name).toBe(r.messageB64);
        expect(toB64(m), r.name).not.toBe(base.messageB64);
        const header = signProof(chain.privateKey, parts!.purpose, parts!.origin, parts!.subject, parts!.nonce, body);
        expect(header.split(".")[1], r.name).not.toBe(base.signatureB64);
        expect(header.split(".")[1], r.name).not.toBe(r.signatureB64);
        expect(r.publicKeyB64, r.name).toBe(toB64(chain.publicKey));
      }
    });

    it("empty body hashed as 32 zero bytes: the empty body hashes as SHA-256 of nothing, never as zeros", async () => {
      const r = all.find((x) => x.name === "empty body hashed as 32 zero bytes")!;
      const base = baseOf(r.base);
      const chain = await keypairOf(r.signedBy!);
      const wrong = b64(r.signedMessageB64!);
      expect(toB64(signDetached(chain.privateKey, wrong))).toBe(r.signatureB64);
      const m = proofMessage(base.purpose, base.origin, base.subject, fromB64(base.nonceB64), new Uint8Array(0));
      expect(toB64(m)).toBe(r.messageB64);
      expect(toB64(m)).not.toBe(r.signedMessageB64);
      expect(toB64(m.slice(m.length - 32))).toBe(base.bodySha256B64);
      const header = signProof(chain.privateKey, base.purpose, base.origin, base.subject, fromB64(base.nonceB64), new Uint8Array(0));
      expect(header.split(".")[1]).toBe(base.signatureB64);
      expect(header.split(".")[1]).not.toBe(r.signatureB64);
    });

    it("flipped bit, wrong-size key or signature: what this engine signs and stores is never the row's", async () => {
      const chain = await keypairOf("chain");
      for (const name of ["flipped signature bit", "public key of 31 bytes", "public key of 33 bytes", "signature of 63 bytes"]) {
        const r = all.find((x) => x.name === name)!;
        const base = baseOf(r.base);
        const body = b64(base.bodyB64);
        expect(toB64(proofMessage(base.purpose, base.origin, base.subject, fromB64(base.nonceB64), body)), name).toBe(r.messageB64);
        const header = signProof(chain.privateKey, base.purpose, base.origin, base.subject, fromB64(base.nonceB64), body);
        const sig = header.split(".")[1]!;
        const pubChanged = r.publicKeyB64 !== toB64(chain.publicKey);
        expect(sig !== r.signatureB64 || pubChanged, name).toBe(true);
        expect(fromB64(sig)).toHaveLength(64);
        if (pubChanged) expect(() => signingVerifier(fromB64(r.publicKeyB64)), name).toThrow();
      }
    });

    it("another key signs the base M: the kit's and the joint key's signatures are the row's and never the sign-in key's", async () => {
      const chain = await keypairOf("chain");
      for (const name of ["kit key signs the sign-in purpose", "identity joint key on login"]) {
        const r = all.find((x) => x.name === name)!;
        const base = baseOf(r.base);
        const m = b64(r.messageB64);
        expect(r.messageB64).toBe(base.messageB64);
        const other = await keypairOf(r.signedBy!);
        expect(toB64(signDetached(other.privateKey, m)), name).toBe(r.signatureB64);
        expect(r.signatureB64, name).not.toBe(base.signatureB64);
        expect(toB64(signDetached(chain.privateKey, m)), name).toBe(base.signatureB64);
        expect(r.publicKeyB64, name).toBe(toB64(chain.publicKey));
      }
    });
  });

  it("M starts with the label and its NUL", () => {
    const base = baseOf("login");
    const m = proofMessage(base.purpose, base.origin, base.subject, fromB64(base.nonceB64), b64(base.bodyB64));
    expect(toB64(m.slice(0, PROOF_LABEL.length + 1))).toBe(toB64(concat(utf8(PROOF_LABEL), new Uint8Array([0]))));
  });
});
