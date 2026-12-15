import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import { fromB64 } from "./bytes";
import { EscrowOpenError, fingerprint, openEscrow, UNANCHORED_ACK } from "./escrow";
import { boxKeypairFromSeed, type KeyPairBytes, sealOpen } from "./provider";
import { RecoveryKeys } from "./recoverykeys";
import { bareVerdict, withId01 } from "./sealforms.testkit";
import { initSodium } from "./sodium";

/**
 * Escrow v2 (security review 2026-10, root cause A §2; spec 04 §3–§4), graded off the SAME
 * spec/test-vectors/escrow-v2.json the Kotlin engine consumes (core EscrowV2VectorTest). The blobs come
 * from an independent oracle; every REJECTION row must fail closed with its exact verdict.
 */
const vectorsDir = fileURLToPath(new URL("../../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "escrow-v2.json", "utf-8"));

interface Row {
  name: string;
  sealedB64: string;
  expectedUserId: string;
  expectedIdentityFpPrefix: string | null;
  unanchoredAck?: string;
  identityCheck: { encryptedIdentitySeedB64: string; identityPubB64: string } | null;
  verdict?: string;
  expect?: { format: string; userId: string; uvkB64: string; identityKeyB64: string; anchored: boolean };
}

/** The verdicts step 0 or 1 decides, before the seal (spec 04 §4): a row refused with one of them keeps it. */
const BEFORE_THE_SEAL = new Set(["bad_user_id", "bad_anchor", "identity_check_required", "identity_fp_mismatch", "unanchored_not_acknowledged"]);

/** The verdict the row gets today: its own when step 0 or 1 decides it, `old_seal` otherwise (core EscrowV2VectorTest twin). */
function today(c: Row): string {
  if (!c.verdict) return "old_seal";
  if (BEFORE_THE_SEAL.has(c.verdict)) return c.verdict;
  // identity_check_failed is step 0 only for an identity key that is not 32 bytes; otherwise it was the last step.
  if (c.verdict === "identity_check_failed") {
    let pub: Uint8Array | null = null;
    try {
      pub = c.identityCheck === null ? null : fromB64(c.identityCheck.identityPubB64);
    } catch {
      pub = null;
    }
    if (pub === null || pub.length !== 32) return c.verdict;
  }
  return "old_seal";
}

describe("escrow-v2.json", () => {
  /** The sheet's ML-KEM-768 pair from the org seed (spec 04 section 1); the history file names none. */
  let orgKem: KeyPairBytes;
  beforeAll(async () => {
    await initSodium();
    orgKem = await RecoveryKeys.kemFromSeed(fromB64(v.org.seedB64));
  });
  const org = () => boxKeypairFromSeed(fromB64(v.org.seedB64));
  // The rows' blobs are bare seals, written before the algorithm id (spec 01 §6.7): each row is graded on its seal
  // with 0x01 in front, the form such a copy has. `bare` hands the reader the row's bytes as they are.
  const open = (c: Row, bare = false) =>
    openEscrow({
      recoveryKeypair: org(),
      recoveryKem: orgKem,
      sealed: bare ? fromB64(c.sealedB64) : withId01(fromB64(c.sealedB64)),
      expectedUserId: c.expectedUserId,
      expectedIdentityFpPrefix: c.expectedIdentityFpPrefix,
      identityCheck: c.identityCheck,
      unanchoredAcknowledgment: c.unanchoredAck ?? null,
    });

  it("fixed material matches the existing vectors", async () => {
    expect(UNANCHORED_ACK).toBe(v.unanchoredAck);
    expect(await fingerprint(org().publicKey)).toBe(v.org.fingerprint);
    expect(boxKeypairFromSeed(fromB64(v.member.identitySeedB64)).publicKey).toEqual(fromB64(v.member.identityPubB64));
    expect(await fingerprint(fromB64(v.member.identityPubB64))).toBe(v.member.identityFingerprint);
  });

  it("v2 layout (history): the file's bare seal opens to its pinned frame", () => {
    // The sealer of this form (sealUvkV2) is gone from web main, as in core: no client seals it.
    expect(sealOpen(org().publicKey, org().privateKey, fromB64(v.v2.sealedB64))).toEqual(fromB64(v.v2.frameB64));
  });

  it("open: every row is refused before the seal with its own verdict, else old_seal", async () => {
    const rows = v.open as Row[];
    expect(rows.filter((r) => r.verdict).length).toBeGreaterThanOrEqual(30);
    expect(rows.some((r) => !r.verdict), "rows that once opened").toBe(true);
    for (const c of rows) {
      let verdict: string | null = null;
      try {
        const got = await open(c);
        got.uvk.fill(0);
      } catch (e) {
        if (!(e instanceof EscrowOpenError)) throw e;
        verdict = e.verdict;
      }
      expect(verdict, c.name).toBe(today(c));
    }
  });

  it("open: every row that once opened is, as its bare bytes, a newer form or an old seal", async () => {
    // The rows that once opened pass every check before the seal, so the seal's first byte is what decides them here:
    // a bare seal that happens to start with 0x01 is read as that id, an old seal, never opened.
    const opening = (v.open as Row[]).filter((r) => !r.verdict);
    expect(opening.length).toBeGreaterThan(0);
    for (const c of opening) {
      let verdict: string | null = null;
      try {
        await open(c, true);
      } catch (e) {
        if (!(e instanceof EscrowOpenError)) throw e;
        verdict = e.verdict;
      }
      expect(verdict, c.name).toBe(bareVerdict(fromB64(c.sealedB64), "old_seal"));
    }
  });

  it("open: an empty copy and every id but 0x01 and 0x02 need a newer andvari, 0x01 is an old seal, before any key is used", async () => {
    const ok = (v.open as Row[]).find((r) => !r.verdict)!;
    const seal = fromB64(ok.sealedB64);
    // 0x02 is the hybrid seal's id (spec 01 §6.8): this old seal behind it is too short to be one, so unopenable.
    const want = (id: number): string => (id === 0x01 ? "old_seal" : id === 0x02 ? "unopenable" : "needs_newer_andvari");
    for (const id of [0x00, 0x01, 0x02, 0x03, 0x80, 0xff, -1]) {
      const blob = id < 0 ? new Uint8Array(0) : Uint8Array.of(id, ...seal);
      for (const [keys, kem] of [[org(), orgKem], [boxKeypairFromSeed(new Uint8Array(32).fill(9)), orgKem]] as const) {
        let verdict: string | null = null;
        try {
          await openEscrow({
            recoveryKeypair: keys, recoveryKem: kem, sealed: blob, expectedUserId: ok.expectedUserId, expectedIdentityFpPrefix: ok.expectedIdentityFpPrefix,
            identityCheck: ok.identityCheck, unanchoredAcknowledgment: ok.unanchoredAck ?? null,
          });
        } catch (e) {
          if (!(e instanceof EscrowOpenError)) throw e;
          verdict = e.verdict;
        }
        expect(verdict, `id ${id}`).toBe(want(id));
      }
    }
  });
});
