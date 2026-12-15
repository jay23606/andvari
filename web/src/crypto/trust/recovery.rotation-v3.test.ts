import { beforeAll, describe, expect, it } from "vitest";
import { fromUtf8, toHexLower, utf8 } from "../bytes";
import { boxKeypairFromSeed, type KeyPairBytes, randomBytes, sha256Sync, signKeypairFromSeed } from "../provider";
import { RecoveryKeys, recoveryFingerprint } from "../recoverykeys";
import { initSodium } from "../sodium";
import { encodeStatement } from "./codec";
import { frameHash, purposeOfCode, signatureValid, signFrame, splitFrame } from "./frame";
import type { VerifiedCard } from "./instancecard";
import { rotationChain, rotationsLink, unsignedChanges, verifyRotation, verifyRotationChain } from "./recovery";

/**
 * Rotations of the recovery key in their version-3 form (spec 04 section 5; spec 01 section 5.1): the statement names the
 * outgoing ML-KEM key's hash as `fromKem` and `fromPqSig` `none`, so a verifier can recompute the fingerprint over both
 * keys from the signer. One rotation is checked in order (the parse, `fromFp`, `fromPqSig`, the signer with `fromKem`, the
 * signature, the instance); a chain links them oldest first; the served rotations, in any order, decide whether a card's
 * change of fingerprint is covered (the first-consent walk).
 *
 * Twin of the core suite's version-3 rotation test: same cases, same verdicts. Every wrong input is a harmless value made
 * from genuine parts; nothing in the product is changed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const SIGNER_AT = 5;
const SIGNATURE_AT = 37;
const STATEMENT_AT = 101;

interface Sheet {
  readonly signer: KeyPairBytes;
  readonly ekSha256: Uint8Array;
  /** The fingerprint over both keys. */
  readonly fp: string;
  /** The one-key form: SHA-256 of the X25519 key alone. */
  readonly oldFp: string;
}

async function newSheet(): Promise<Sheet> {
  const seed = randomBytes(32);
  const signer = signKeypairFromSeed(seed);
  const box = boxKeypairFromSeed(seed);
  const kem = await RecoveryKeys.kemFromSeed(seed);
  return { signer, ekSha256: sha256Sync(kem.publicKey), fp: recoveryFingerprint(box.publicKey, kem.publicKey), oldFp: toHexLower(sha256Sync(box.publicKey)) };
}

const instanceId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";
const otherInstanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const issuedAt = 1_794_000_000_000;

const kemHex = (s: Sheet): string => toHexLower(s.ekSha256);
const statementText = (frame: Uint8Array): string => fromUtf8(frame.subarray(STATEMENT_AT));
const flip = (frame: Uint8Array, at: number): Uint8Array => {
  const out = frame.slice();
  out[at] = out[at]! ^ 0x01;
  return out;
};
const signRaw = (signer: KeyPairBytes, code: number, text: string): Uint8Array => signFrame(signer, purposeOfCode(code)!, utf8(text));
/** `frame`'s statement, edited as text, signed again by `signer` under `code` (the frame's own by default). */
const resigned = (signer: KeyPairBytes, frame: Uint8Array, edit: (s: string) => string = (s) => s, code: number = frame[4]!): Uint8Array =>
  signRaw(signer, code, edit(statementText(frame)));

/** The rotation from `from` to `to`, signed by `from`, its statement made by the product's encoder. */
const rotation = (from: Sheet, to: Sheet, instance: string = instanceId): Uint8Array =>
  signFrame(
    from.signer,
    "recovery-rotation",
    encodeStatement("recovery-rotation", { instanceId: instance, fromFp: from.fp, toFp: to.fp, fromKem: kemHex(from), fromPqSig: "none", issuedAt: String(issuedAt) }, {}, 3),
  );

/** The version-2 rotation of spec 01 section 5.1 (no `fromKem`), signed by `from`. */
const v2Rotation = (from: Sheet, to: Sheet): Uint8Array =>
  signRaw(from.signer, 0x08, `{"v":2,"purpose":"recovery-rotation","instanceId":"${instanceId}","fromFp":"${from.fp}","toFp":"${to.fp}","issuedAt":${issuedAt}}`);

const verdict = (frame: Uint8Array, current: string, instance: string = instanceId): string | null => {
  const r = verifyRotation(frame, instance, current);
  return r.ok ? null : r.verdict;
};
const chainVerdict = (frames: Uint8Array[], from: string, to: string): string | null => verifyRotationChain(frames, instanceId, from, to).verdict;

/** A verified card as the first-consent walk reads it: seq, instanceId, recoveryFp. The walk reads nothing else. */
const card = (seq: number, recoveryFp: string | null): VerifiedCard => ({ fields: { seq, instanceId, recoveryFp } }) as unknown as VerifiedCard;
const cardsOf = (fps: (string | null)[]): VerifiedCard[] => fps.map((fp, i) => card(i, fp));
const changes = (fps: (string | null)[], rotations: Uint8Array[]) => unsignedChanges(cardsOf(fps), rotations).map((c) => [c.seq, c.fromFp, c.toFp]);

describe("version-3 rotations of the recovery key", () => {
  let a: Sheet, b: Sheet, c: Sheet, ab: Uint8Array, bc: Uint8Array;

  beforeAll(async () => {
    await initSodium();
    a = await newSheet();
    b = await newSheet();
    c = await newSheet();
    ab = rotation(a, b);
    bc = rotation(b, c);
  });

  it("the version-3 statement is the spec's template in its key order", () => {
    const expected =
      `{"v":3,"purpose":"recovery-rotation","instanceId":"${instanceId}","fromFp":"${a.fp}","fromKem":"${kemHex(a)}",` +
      `"fromPqSig":"none","toFp":"${b.fp}","issuedAt":${issuedAt}}`;
    expect(statementText(ab), "the rotation statement, key for key").toBe(expected);
    expect(ab[4], "purpose code 0x08").toBe(0x08);
    expect(Array.from(ab.subarray(SIGNER_AT, SIGNATURE_AT)), "signed by the outgoing seed's signing key").toEqual(Array.from(a.signer.publicKey));
    const parts = splitFrame(ab);
    expect(parts.ok && signatureValid(parts.value), "the signature verifies over spec 01 section 5.1's M").toBe(true);
    // The same text signed by hand gives the same frame (the product's encoder writes exactly the template).
    expect(Array.from(signRaw(a.signer, 0x08, expected))).toEqual(Array.from(ab));
  });

  it("an honest version-3 rotation verifies (control)", () => {
    const r = verifyRotation(ab, instanceId, a.fp);
    expect(r.ok, "an honest rotation verifies").toBe(true);
    if (!r.ok) return;
    expect(r.value.fields.toFp, "consent moves to toFp").toBe(b.fp);
    expect(r.value.fields.fromKem, "fromKem is the outgoing ML-KEM key's hash").toBe(kemHex(a));
    expect(r.value.hash, "the rotation's hash is the frame's").toBe(frameHash(ab));
  });

  it("each failure has its verdict", () => {
    expect(verdict(ab, a.fp), "control").toBeNull();
    expect(verdict(ab, c.fp), "the verifier stands at another fingerprint").toBe("fp_mismatch");
    expect(verdict(ab, "none"), "a card that names none: no rotation turns operator recovery on").toBe("fp_mismatch");
    expect(verdict(ab, a.oldFp), "the one-key form of the outgoing fingerprint").toBe("fp_mismatch");
    expect(verdict(resigned(a.signer, ab, (s) => s.replace(kemHex(a), kemHex(b))), a.fp), "fromKem names another ML-KEM key").toBe("signer_not_pinned_key");
    expect(verdict(resigned(b.signer, ab), a.fp), "signed by another sheet").toBe("signer_not_pinned_key");
    expect(verdict(flip(ab, SIGNATURE_AT), a.fp), "a changed signature").toBe("bad_signature");
    expect(verdict(flip(ab, STATEMENT_AT - 1), a.fp), "the signature's last byte changed").toBe("bad_signature");
    expect(verdict(ab, a.fp, otherInstanceId), "verified for another instance").toBe("instance_mismatch");
    expect(verdict(rotation(a, b, otherInstanceId), a.fp), "signed by the outgoing seed for another instance").toBe("instance_mismatch");
    expect(verdict(resigned(a.signer, ab, (s) => s.replace('"v":3,', '"v": 3,')), a.fp), "white space").toBe("non_canonical");
    expect(verdict(resigned(a.signer, ab, (s) => s.replace(kemHex(a), kemHex(a).toUpperCase())), a.fp), "fromKem in upper case").toBe("non_canonical");
    expect(verdict(v2Rotation(a, b), a.fp), "a version-2 rotation, which names no fromKem").toBe("bad_statement");
    expect(verdict(resigned(a.signer, ab, (s) => s.replace('"v":3,', '"v":2,')), a.fp), "the version-3 key set marked 2").toBe("bad_statement");
    expect(verdict(resigned(a.signer, ab, undefined, 0x09), a.fp), "under the answer's code").toBe("bad_frame");
    expect(verdict(resigned(a.signer, ab, (s) => s.replace('"fromPqSig":"none"', '"fromPqSig":"ml-dsa-65:AAAA"')), a.fp), "a filled fromPqSig").toBe("needs_newer_andvari");
  });

  it("two faults at once: the earlier check decides", () => {
    expect(verdict(ab, a.fp), "control").toBeNull();
    expect(verdict(v2Rotation(b, c), a.fp), "a version-2 rotation from another key: the parse first").toBe("bad_statement");
    expect(verdict(resigned(b.signer, ab), c.fp), "another fingerprint and another signer: fromFp decides which key must sign").toBe("fp_mismatch");
    expect(
      verdict(resigned(a.signer, ab, (s) => s.replace('"fromPqSig":"none"', '"fromPqSig":"ml-dsa-65:AAAA"')), c.fp),
      "another fingerprint and a filled fromPqSig",
    ).toBe("fp_mismatch");
    expect(verdict(flip(resigned(b.signer, ab), SIGNATURE_AT), a.fp), "another signer and a changed signature").toBe("signer_not_pinned_key");
    expect(verdict(flip(ab, SIGNATURE_AT), a.fp, otherInstanceId), "a changed signature and another instance").toBe("bad_signature");
  });

  it("verifyRotationChain: a chain of one and of two links holds, and a broken link is the first failure", () => {
    expect(chainVerdict([ab], a.fp, b.fp), "a chain of one link").toBeNull();
    expect(chainVerdict([ab, bc], a.fp, c.fp), "a chain of two links, oldest first").toBeNull();
    expect(chainVerdict([], a.fp, a.fp), "no link: already at the fingerprint").toBeNull();
    expect(chainVerdict([], a.fp, b.fp), "no link to another fingerprint").toBe("fp_mismatch");
    expect(chainVerdict([ab], a.fp, c.fp), "the chain ends at another fingerprint").toBe("fp_mismatch");
    expect(chainVerdict([bc, ab], a.fp, c.fp), "the links out of order").toBe("fp_mismatch");
    const bcByA = resigned(a.signer, bc);
    expect(chainVerdict([ab, bcByA], a.fp, c.fp), "the second link signed by the first key").toBe("signer_not_pinned_key");
    const broken = verifyRotationChain([ab, flip(bc, SIGNATURE_AT), Uint8Array.of(1, 2, 3)], instanceId, a.fp, c.fp);
    expect(broken.verdict, "the first failing link decides; nothing after it is read").toBe("bad_signature");
    expect(broken.failedAt, "the failing link's index").toBe(1);
    expect(broken.reached, "the fingerprint the verified links reached").toBe(b.fp);
    expect(chainVerdict([ab, v2Rotation(b, c)], a.fp, c.fp), "a version-2 second link").toBe("bad_statement");
    expect(chainVerdict([ab, rotation(b, c, otherInstanceId)], a.fp, c.fp), "a second link for another instance").toBe("instance_mismatch");
    expect(chainVerdict([v2Rotation(a, b)], a.fp, b.fp), "a one-link chain of the old form").toBe("bad_statement");
  });

  it("rotationsLink takes the served rotations in any order, and only verified ones; rotationChain gives the chain oldest first", () => {
    expect(rotationsLink([bc, ab], instanceId, a.fp, c.fp), "two links served newest first").toBe(true);
    expect(rotationsLink([Uint8Array.of(1, 2, 3), ab, bc], instanceId, a.fp, c.fp), "a frame that does not parse is passed over").toBe(true);
    expect(rotationsLink([], instanceId, a.fp, a.fp), "the same fingerprint").toBe(true);
    expect(rotationsLink([ab], instanceId, a.fp, c.fp), "a link is missing").toBe(false);
    expect(rotationsLink([ab, resigned(a.signer, bc)], instanceId, a.fp, c.fp), "the second link is not signed by its fromFp's key").toBe(false);
    expect(rotationsLink([ab, bc], instanceId, c.fp, a.fp), "no way back").toBe(false);
    expect(rotationsLink([ab], otherInstanceId, a.fp, b.fp), "rotations of this instance for another").toBe(false);
    expect(rotationsLink([v2Rotation(a, b)], instanceId, a.fp, b.fp), "a version-2 rotation covers nothing").toBe(false);
    const chain = rotationChain([bc, Uint8Array.of(9), ab], instanceId, a.fp, c.fp);
    expect(chain, "the chain a re-seal carries").not.toBeNull();
    expect(chain!.length).toBe(2);
    expect(Array.from(chain![0]!), "oldest first").toEqual(Array.from(ab));
    expect(Array.from(chain![1]!)).toEqual(Array.from(bc));
    expect(chainVerdict(chain!, a.fp, c.fp), "and the chain verifies").toBeNull();
  });

  it("first consent: a version-3 rotation covers a card's change of fingerprint", () => {
    const fps = [a.fp, b.fp, c.fp];
    expect(changes(fps, [ab, bc]), "both changes covered").toEqual([]);
    expect(changes(fps, [ab]), "the second change uncovered").toEqual([[2, b.fp, c.fp]]);
    expect(changes(fps, []), "no rotation").toEqual([[1, a.fp, b.fp], [2, b.fp, c.fp]]);
    expect(changes([a.fp, c.fp], [bc, ab]), "two rotations between two cards").toEqual([]);
    expect(changes([a.fp, b.fp], [v2Rotation(a, b)]), "a version-2 rotation covers nothing").toEqual([[1, a.fp, b.fp]]);
    expect(changes([a.fp, b.fp], [resigned(b.signer, ab)]), "a rotation not signed by the outgoing key covers nothing").toEqual([[1, a.fp, b.fp]]);
    expect(changes([a.fp, b.fp], [rotation(a, b, otherInstanceId)]), "a rotation for another instance covers nothing").toEqual([[1, a.fp, b.fp]]);
    expect(changes([a.fp, null, b.fp], [ab]), "a change from or to none cannot be covered").toEqual([[1, a.fp, null], [2, null, b.fp]]);
  });
});
