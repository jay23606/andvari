import { beforeAll, describe, expect, it } from "vitest";
import { fromB64, toB64, toHexLower, utf8 } from "../bytes";
import { boxKeypairFromSeed, sha256Sync, signKeypairFromSeed } from "../provider";
import { RecoveryKeys, recoveryFingerprint } from "../recoverykeys";
import { CryptoError, initSodium } from "../sodium";
import { signTestRotationV3 } from "./cardsign.testkit";
import { NONE } from "./grammar";
import { verifyCardChain } from "./instancecard";
import {
  groupedRequestCode, requestCode, rotationChain, rotationsLink, signVeto, unsignedChanges, verifyRotation, verifyRotationChain, verifyVeto,
} from "./recovery";
import { expectSections, gradeEvery, vector } from "./vectors";

/**
 * The recovery statements of design 2026-11-15 §4.5 and §9.3, graded off the SAME `recovery.json`
 * core's `RecoveryVectorTest` consumes: rotations (0x08) one by one and as the escrow chain of
 * `PUT /escrow/self`, the first-consent walk from card 0, the request code, assisted recovery (0x09)
 * and the veto (0x0A), each with the verdicts and order of §2.4.
 */
const v = vector("recovery.json");
const rotationFrame = (name: string): Uint8Array => fromB64(v.rotationFrames[name]);
/** A request ML-KEM key for today's request code: the file names none, so it comes from a fixed seed (core RecoveryVectorTest twin). */
let rKem: Uint8Array;

beforeAll(async () => {
  await initSodium();
  rKem = (await RecoveryKeys.kemFromSeed(new Uint8Array(32).fill(0x52))).publicKey;
});

describe("recovery.json", () => {
  it("the file has the sections this suite grades, and no other", () => {
    expectSections(v, [
      "_about", "instanceId", "keys", "requestKey", "rotation", "rotationFrames", "escrowRotations", "cardChains", "firstConsent", "requestCode",
      "assisted", "veto",
    ]);
  });

  it("keys: one seed gives the recovery key, its signing key, its ML-KEM key and its fingerprint over both keys", async () => {
    for (const name of ["recoveryA", "recoveryB", "recoveryC"]) {
      const k = v.keys[name];
      const seed = fromB64(k.seedB64);
      const box = boxKeypairFromSeed(seed);
      const kem = await RecoveryKeys.kemFromSeed(seed);
      expect(toB64(box.publicKey), name).toBe(k.publicKeyB64);
      expect(toB64(signKeypairFromSeed(seed).publicKey), name).toBe(k.signPubB64);
      expect(toHexLower(sha256Sync(kem.publicKey)), name).toBe(k.kemSha256Hex);
      expect(recoveryFingerprint(box.publicKey, kem.publicKey), name).toBe(k.fingerprint);
      // The one-key form of before is not the fingerprint.
      expect(toHexLower(sha256Sync(box.publicKey)), name).not.toBe(k.fingerprint);
    }
  });

  it("rotation: every row gets its exact verdict", () => {
    const seen = new Set<string>();
    gradeEvery("recovery.rotation", v.rotation, (r: any) => {
      // The row hands the X25519 key currentFp names: the fingerprint over both keys of a file key, or (a refused row)
      // its one-key form of before.
      const key = Object.values(v.keys).find((k: any) => k.publicKeyB64 === r.recoveryPubB64) as any;
      expect(key, r.name).toBeDefined();
      expect([key.fingerprint, toHexLower(sha256Sync(fromB64(r.recoveryPubB64)))], r.name).toContain(r.currentFp);
      const result = verifyRotation(fromB64(r.frameB64), r.instanceId, r.currentFp);
      expect(result.ok ? "ok" : result.verdict, `${r.name}: ${r.why}`).toBe(r.expect.verdict);
      seen.add(r.expect.verdict);
      if (result.ok) {
        const f = result.value.fields;
        expect(f.toFp, r.name).toBe(r.expect.toFp);
        expect([f.fromFp, f.instanceId, f.fromKem], r.name).toEqual([r.currentFp, r.instanceId, key.kemSha256Hex]);
        // The typed fields are the statement: the outgoing seed signs them to the same bytes.
        const signer = signKeypairFromSeed(fromB64(v.keys[r.signer].seedB64));
        expect(toB64(signTestRotationV3(signer, { ...f, fromPqSig: NONE })), `${r.name}: re-sign`).toBe(r.frameB64);
        // A verified rotation cannot be changed after the fact: the value and its fields are frozen.
        expect(Object.isFrozen(result.value) && Object.isFrozen(result.value.fields), r.name).toBe(true);
        expect(() => { (result.value.fields as { toFp: string }).toFp = "0".repeat(64); }, r.name).toThrow(TypeError);
      }
    });
    for (const verdict of ["ok", "bad_frame", "non_canonical", "bad_statement", "fp_mismatch", "needs_newer_andvari", "signer_not_pinned_key", "bad_signature", "instance_mismatch"]) {
      expect(seen.has(verdict), `a row for ${verdict}`).toBe(true);
    }
  });

  it("rotationFrames: each named frame is a rotation statement; the chains' frames verify at their own fromFp", () => {
    expect(Object.keys(v.rotationFrames).length).toBeGreaterThanOrEqual(6);
    const [a, b, c] = ["recoveryA", "recoveryB", "recoveryC"].map((k) => v.keys[k].fingerprint as string);
    for (const [name, at, to] of [["A-to-B", a, b], ["B-to-C", b, c], ["A-to-C", a, c]] as const) {
      const result = verifyRotation(rotationFrame(name), v.instanceId, at!);
      expect(result.ok ? result.value.fields.toFp : result.verdict, name).toBe(to);
    }
  });

  it("escrowRotations: the chain of PUT /escrow/self", () => {
    gradeEvery("recovery.escrowRotations", v.escrowRotations, (r: any) => {
      const result = verifyRotationChain(r.rotations.map(rotationFrame), r.instanceId, r.currentEscrowFp, r.fingerprint);
      expect(result.verdict === null, `${r.name}: ${r.why}`).toBe(r.expect.accepted);
      if (r.expect.failedAt !== undefined) {
        expect([result.failedAt, result.verdict], r.name).toEqual([r.expect.failedAt, r.expect.linkVerdict]);
      } else if (!r.expect.accepted) {
        expect([result.failedAt, result.verdict], `${r.name}: every link verifies, the end does not match`).toEqual([null, "fp_mismatch"]);
      }
    });
  });

  it("rotationChain finds, in any served order, a chain PUT /escrow/self accepts, and only such a chain", () => {
    gradeEvery("recovery.escrowRotations (search)", v.escrowRotations, (r: any) => {
      const served = [...r.rotations].reverse().map(rotationFrame);
      const found = rotationChain(served, r.instanceId, r.currentEscrowFp, r.fingerprint);
      if (r.expect.accepted) expect(found, `${r.name}: a chain exists`).not.toBeNull();
      if (found !== null) expect(verifyRotationChain(found, r.instanceId, r.currentEscrowFp, r.fingerprint).verdict, r.name).toBeNull();
    });
    expect(rotationChain([], v.instanceId, "a".repeat(64), "a".repeat(64))).toEqual([]);
    expect(rotationChain([rotationFrame("B-to-C"), rotationFrame("A-to-B")], v.instanceId, v.keys.recoveryA.fingerprint, v.keys.recoveryC.fingerprint)!.map(toB64)).toEqual(
      [rotationFrame("A-to-B"), rotationFrame("B-to-C")].map(toB64),
    );
  });

  it("firstConsent: the walk from card 0 names every uncovered change", () => {
    gradeEvery("recovery.firstConsent", v.firstConsent, (r: any) => {
      const served = v.cardChains[r.cards];
      expect(served, `${r.name}: cardChains.${r.cards}`).toBeDefined();
      const chain = verifyCardChain(served.frames.map(fromB64));
      expect(chain.verdict, r.name).toBeNull();
      expect(chain.cards.map((c) => c.fields.recoveryFp ?? NONE), r.name).toEqual(served.recoveryFps);
      const uncovered = unsignedChanges(chain.cards, r.rotations.map(rotationFrame));
      expect(uncovered.map((c) => ({ seq: c.seq, from: c.fromFp ?? NONE, to: c.toFp ?? NONE })), `${r.name}: ${r.why}`).toEqual(r.expect.uncovered);
      expect(uncovered.length > 0, r.name).toBe(r.expect.warning);
    });
  });

  it("consent follows a chain of rotations served in any order, and nothing else", () => {
    const [a, b, c] = ["recoveryA", "recoveryB", "recoveryC"].map((k) => v.keys[k].fingerprint as string);
    const all = Object.keys(v.rotationFrames).map(rotationFrame);
    expect(rotationsLink([rotationFrame("B-to-C"), rotationFrame("A-to-B")], v.instanceId, a!, c!)).toBe(true);
    expect(rotationsLink([], v.instanceId, a!, a!)).toBe(true);
    expect(rotationsLink(all, v.instanceId, c!, a!)).toBe(false);
    expect(rotationsLink([rotationFrame("A-to-B-signed-by-B"), rotationFrame("A-to-B-for-another-instance")], v.instanceId, a!, b!)).toBe(false);
  });

  it("requestCode: 96 bits over both request keys, six groups of four; the file's one-key codes are history", () => {
    gradeEvery("recovery.requestCode", v.requestCode, (r: any) => {
      // History: the file's input string still hashes to its code, and its grouping is the display form.
      expect(r.inputUtf8, r.why).toBe(`andvari/v2|recovery-request|code|${r.rPubB64}`);
      expect(toHexLower(sha256Sync(utf8(r.inputUtf8))).slice(0, 24), r.why).toBe(r.code);
      expect(groupedRequestCode(r.code), r.why).toBe(r.grouped);
      // Today's code covers the request's ML-KEM key too (spec 04 section 7), so it is not the file's.
      const pub = fromB64(r.rPubB64);
      const code = requestCode(pub, rKem);
      expect(code, r.why).toBe(toHexLower(sha256Sync(utf8(`andvari/v2|recovery-request|code|${r.rPubB64}|${toHexLower(sha256Sync(rKem))}`))).slice(0, 24));
      expect(code, r.why).not.toBe(r.code);
      expect(groupedRequestCode(code).split(" ").map((g) => g.length), r.why).toEqual([4, 4, 4, 4, 4, 4]);
      expect(() => requestCode(pub, rKem.subarray(0, 1183)), `${r.why}: a 1,183-byte rKem`).toThrow(CryptoError);
    });
  });

  // The file's `assisted` rows (openAssistedRecovery, v2, on 0x01 answers) are history: that opener is gone from web
  // main, as in core; the device's version-4 opener is graded off recovery-hybrid.json by
  // recoverycopy.vectors.test.ts.

  it("veto: every row gets its exact verdict", () => {
    gradeEvery("recovery.veto", v.veto, (r: any) => {
      const result = verifyVeto(fromB64(r.frameB64), fromB64(r.storedIdentityPubB64), r.sessionUserId, r.requestId);
      expect(result.ok ? "ok" : result.verdict, `${r.name}: ${r.why}`).toBe(r.expect.verdict);
    });
  });

  it("a veto this client signs verifies against the account's key", () => {
    const alice = v.keys.alice;
    const veto = { requestId: "kevsyZmgCVPO8TTl-1oqKQ", userId: alice.userId as string, issuedAt: 1_763_164_800_000 };
    const frame = signVeto(signKeypairFromSeed(fromB64(alice.seedB64)), veto);
    const back = verifyVeto(frame, fromB64(alice.identityPubB64), alice.userId, veto.requestId);
    expect(back.ok && back.value).toEqual(veto);
    expect(() => signVeto(signKeypairFromSeed(fromB64(alice.seedB64)), { ...veto, requestId: "not-a-request-id" })).toThrow();
  });
});
