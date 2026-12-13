import { beforeAll, describe, expect, it } from "vitest";
import * as S from "../../vault/pqmirror.seam.testkit";
import { b64u, grantFile, type GrantCase } from "../grantvectors.testkit";
import * as H from "../pqseam.testkit";
import { type SodiumSpy, withSpy } from "../pqspy.testkit";
import { boxKeypairFromSeed } from "../provider";
import { initSodium, sodium } from "../sodium";
import { latestAddOf, NONE_HELD, replayLog } from "./vaultlog";

/**
 * The grant vectors' DECISION rows through the web's grant reader (the file core's grant tests read, written by the
 * independent oracle; its rows at the level of the hybrid seal are graded by the grant vector test beside the seam):
 *
 * - every row's log is replayed first; a log that does not verify decides alone, as it does on core;
 * - every other row gets exactly its verdict from the web's reader holding the account's two key pairs: the known
 *   answers open to their vault key, sender, grant id and time, bound to the account's latest `add`; every decision of
 *   the grant checks is reached under the hybrid seal;
 * - every row in the X25519-only form is `old_seal`, the working ones too (control: their seal opens), with no sealed
 *   box opened and no key used; another id and the empty blob need a newer andvari, with no key used;
 * - the reader needs both of the account's key pairs: either one of another account's in its place, and the row the
 *   right pair opens is unopenable.
 *
 * If the web and the file disagree, the work stops; nobody writes the file again from the web.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

type Row = GrantCase & { readonly rowVaultId: string; readonly log: string; readonly oldVerdict?: string; readonly expect: { verdict: string; vkB64?: string; from?: string; grantId?: string; issuedAt?: number } };

const f = grantFile();
const rows = f.cases as Row[];
const vaultId = f.vaultId as string;
const logs = f.logs as Record<string, { frames: string[] }>;

const DECISIONS = [
  "ok", "unopenable", "bad_frame", "unknown_format", "non_canonical", "bad_statement", "misaddressed", "vault_mismatch",
  "no_add_entry", "not_authorized", "bad_signature", "vk_commit_mismatch", "removed",
];

const readers = new Map<string, S.GrantReader>();
const replays = new Map<string, ReturnType<typeof replayLog>>();

beforeAll(async () => {
  await initSodium();
  for (const [name, acc] of Object.entries(f.accounts)) {
    const seed = b64u(acc.seedB64);
    const box = boxKeypairFromSeed(seed);
    const kem = await H.accountKemFromIdentitySeed(seed);
    readers.set(name, { userId: acc.userId, identityPub: box.publicKey, identityPriv: box.privateKey, ek: kem.ek, dk: kem.dk });
  }
  for (const [name, log] of Object.entries(logs)) replays.set(name, replayLog(vaultId, log.frames.map((t) => b64u(t)), null, NONE_HELD));
});

function readerOf(name: string): S.GrantReader {
  const r = readers.get(name);
  if (r === undefined) throw new Error(`test: no account ${name}`);
  return r;
}

function replayOf(c: Row): ReturnType<typeof replayLog> {
  const r = replays.get(c.log);
  if (r === undefined) throw new Error(`test: ${c.name}: no log ${c.log}`);
  return r;
}

const noKeyUsed = (spy: SodiumSpy): number => spy.sealOpens + spy.engineCalls + spy.x25519Calls + spy.aeadDecrypts;

describe("the grant vectors' decision rows on the web", () => {
  it("theReadersKeysAreTheOnesTheFileNames", () => {
    for (const [name, acc] of Object.entries(f.accounts)) {
      const r = readerOf(name);
      expect(Buffer.from(r.identityPub).toString("base64url"), name).toBe(acc.identityPubB64);
      expect(Buffer.from(sodium().crypto_hash_sha256(r.ek)).toString("hex"), name).toBe(acc.ekSha256Hex);
    }
  });

  it("everyRowGetsItsExactVerdictFromTheWebsReader", async () => {
    let graded = 0;
    for (const c of rows) {
      const replay = replayOf(c);
      if (replay.verdict !== null) {
        expect(replay.verdict, `${c.name}: ${c.why}`).toBe(c.expect.verdict);
        continue;
      }
      const me = readerOf(c.me);
      const got = await S.openGrant(me, c.rowVaultId, b64u(c.sealedB64), replay.state);
      expect(got.ok ? "ok" : got.verdict, `${c.name}: ${c.why}`).toBe(c.expect.verdict);
      if (got.ok) {
        expect(Buffer.from(got.value.vk).toString("base64url"), c.name).toBe(c.expect.vkB64);
        expect([got.value.from, got.value.grantId, got.value.issuedAt], c.name).toEqual([c.expect.from, c.expect.grantId, c.expect.issuedAt]);
        expect(got.value.add, `${c.name}: bound to the account's latest add`).toEqual(latestAddOf(replay.state!, me.userId));
        got.value.vk.fill(0);
      }
      graded++;
    }
    expect(graded, "rows graded through the reader").toBeGreaterThan(100);
  });

  it("everyDecisionOfTheGrantChecksIsReachedUnderTheHybridSeal", async () => {
    const reached = new Set<string>();
    for (const c of rows.filter((x) => x.form === "hybrid")) {
      const replay = replayOf(c);
      if (replay.verdict !== null) continue;
      const got = await S.openGrant(readerOf(c.me), c.rowVaultId, b64u(c.sealedB64), replay.state);
      reached.add(got.ok ? "ok" : got.verdict);
      if (got.ok) got.value.vk.fill(0);
    }
    for (const d of DECISIONS) expect(reached.has(d), `a hybrid row the web decides as ${d}`).toBe(true);
  });

  it("everyWorkingOldRow_isAGrantTheEarlierReaderTook_andTheWebRefusesItAsOldSeal_withNoKeyUsed", async () => {
    const working = rows.filter((c) => c.form === "old" && c.oldVerdict === "ok");
    expect(working.length, "the file keeps working old grants").toBeGreaterThan(0);
    for (const c of working) {
      const me = readerOf(c.me);
      const blob = b64u(c.sealedB64);
      expect(blob[0], c.name).toBe(0x01);
      // Control: the X25519-only seal behind the id opens with the account's identity keys.
      const frame = sodium().crypto_box_seal_open(blob.subarray(1), me.identityPub, me.identityPriv);
      expect(frame.length, `${c.name}: a working old seal`).toBeGreaterThan(0);
    }
    for (const c of rows.filter((x) => x.form === "old")) {
      const replay = replayOf(c);
      if (replay.verdict !== null) continue;
      await withSpy("real", async (spy) => {
        const got = await S.openGrant(readerOf(c.me), c.rowVaultId, b64u(c.sealedB64), replay.state);
        expect(got.ok ? "ok" : got.verdict, c.name).toBe(S.OLD_SEAL);
        expect(noKeyUsed(spy), `${c.name}: no sealed box opened, no key used`).toBe(0);
      });
    }
  });

  it("anotherIdAndTheEmptyBlobNeedANewerAndvari_withNoKeyUsed", async () => {
    const others = rows.filter((c) => c.form === "other");
    expect(others.length).toBeGreaterThan(0);
    for (const c of others) {
      await withSpy("real", async (spy) => {
        const got = await S.openGrant(readerOf(c.me), c.rowVaultId, b64u(c.sealedB64), replayOf(c).state);
        expect(got.ok ? "ok" : got.verdict, c.name).toBe("needs_newer_andvari");
        expect(noKeyUsed(spy), c.name).toBe(0);
      });
    }
  });

  it("theReaderNeedsBothOfTheAccountsKeyPairs", async () => {
    const valid = rows.find((c) => c.form === "hybrid" && c.expect.verdict === "ok")!;
    const state = replayOf(valid).state;
    const me = readerOf(valid.me);
    const other = readerOf([...readers.keys()].find((n) => n !== valid.me)!);
    const control = await S.openGrant(me, valid.rowVaultId, b64u(valid.sealedB64), state);
    expect(control.ok, "control: the right pairs open it").toBe(true);
    if (control.ok) control.value.vk.fill(0);
    const wrongKem = await S.openGrant({ ...me, ek: other.ek, dk: other.dk }, valid.rowVaultId, b64u(valid.sealedB64), state);
    expect(wrongKem.ok ? "ok" : wrongKem.verdict, "another account's ML-KEM pair").toBe("unopenable");
    const wrongBox = await S.openGrant({ ...me, identityPub: other.identityPub, identityPriv: other.identityPriv }, valid.rowVaultId, b64u(valid.sealedB64), state);
    expect(wrongBox.ok ? "ok" : wrongBox.verdict, "another account's X25519 pair").toBe("unopenable");
  });
});
