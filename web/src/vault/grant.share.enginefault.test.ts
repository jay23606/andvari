import { beforeAll, describe, expect, it } from "vitest";
import { type EngineMode, type SodiumSpy, withSpy } from "../crypto/pqspy.testkit";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { fromB64Canonical } from "../crypto/trust/grammar";
import type { ContactRecord } from "./accountdoc";
import * as S from "./pqmirror.seam.testkit";
import { A, B, NOW, PV_A, Server, b64, label, person, recordingStorage, snapshot, withContacts } from "./pqmirror.rig.testkit";

/**
 * Sharing a vault from the web when the ML-KEM engine fails at the seal, for a member whose keys are fine: a current,
 * compared contact whose ML-KEM key is the one marked here and passes every check the seal makes before the engine.
 *
 * - An engine that throws (an Error or a value that is not one), or that answers out of form, ends the add as the
 *   generic failure `seal_failed`, never `link_again`: the member's keys were fine, so nobody is asked to connect again.
 * - Nothing is signed into the log, sent, held or stored; the engine was reached once, for the one encapsulation.
 * - The same add, with the engine working again, is made.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const SEAL_FAILED = "seal_failed";

const encapsOf = (spy: SodiumSpy): number => spy.engineCallNames.filter((n) => /_enc(_deterministic)?$/.test(n)).length;

interface Owner {
  readonly server: Server;
  readonly side: ReturnType<typeof S.newSession>;
  readonly storage: ReturnType<typeof recordingStorage>;
  readonly v: string;
}

let a: S.Person;
let b: S.Person;

beforeAll(async () => {
  await initSodium();
  a = await person(A);
  b = await person(B);
});

const bPub = (): string => b64(b.identity.publicKey);

/** A's browser with B as its one contact, keyed with [ek] and marked here with [ek], and a vault "Family" A owns. */
async function owner(ek: string): Promise<Owner> {
  const record: ContactRecord = S.keyedRecord(b, bPub(), label("Bob"), ek, S.PQ_SIG_UNUSED);
  const server = new Server();
  server.seedState(A, a.uvk, withContacts(record));
  const acct = await S.accountOf(a, PV_A, randomBytes(32));
  const storage = recordingStorage();
  const side = S.newSession(a, server.wireFor(A), storage, acct.logKeyRing(), NOW);
  await side.refreshState();
  expect(S.markWithKem(side.currency, B, bPub(), ek), "the mark is written").toBe(true);
  const created = await side.logs.append(null, { kind: "create", name: "Family" });
  if (created.kind !== "appended") throw new Error(`test: create: ${created.kind}`);
  return { server, side, storage, v: created.vaultId };
}

/** An add of B to [o]'s vault under an engine in [mode]: refused as [reason], with [encaps] encapsulations and nothing done. */
async function refusedAdd(o: Owner, mode: EngineMode, reason: string, encaps: number, why: string): Promise<void> {
  expect(S.standingOf(o.side.contacts, B), `${why}: the contact is current here`).toBe("current");
  const posted = o.server.posted.length;
  const before = snapshot(o.storage);
  await withSpy(mode, async (spy) => {
    const out = await o.side.logs.append(o.v, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false });
    expect(out, why).toEqual({ kind: "not_allowed", reason });
    expect(encapsOf(spy), `${why}: encapsulations`).toBe(encaps);
    expect(spy.sealTos, `${why}: no X25519-only seal in its place`).toBe(0);
    expect(spy.aeadEncrypts, `${why}: nothing encrypted`).toBe(0);
  });
  expect(o.server.posted.length, `${why}: no request was sent`).toBe(posted);
  expect(o.server.logs.get(o.v)?.length, `${why}: the log holds the genesis only`).toBe(1);
  expect(o.server.grantOf(o.v, B), `${why}: no grant row`).toBeNull();
  expect(o.side.logs.heldChange(o.v), `${why}: nothing is held to be sent later`).toBeNull();
  expect(snapshot(o.storage), `${why}: nothing was stored`).toBe(before);
}

describe("sharing from the web when the ML-KEM engine fails at the seal", () => {
  it("anEngineFaultAtTheSealOfAGoodKeyIsSealFailed_neverLinkAgain_andNothingIsSignedSentOrHeld", async () => {
    const modes: EngineMode[] = ["throwing", "throwing-a-non-error", "wrong-sizes"];
    for (const mode of modes) {
      const o = await owner(b64(b.kem.ek));
      await refusedAdd(o, mode, SEAL_FAILED, 1, `an engine ${mode} at the encapsulation`);
      const again = await o.side.logs.append(o.v, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false });
      expect(S.appended(again), `${mode}: the same add, with the engine working, is made: ${again.kind}`).toBe(true);
      const row = o.server.grantOf(o.v, B);
      expect(row, `${mode}: a grant row`).not.toBeNull();
      expect(fromB64Canonical(row!)![0], `${mode}: sealed with the hybrid seal`).toBe(0x02);
    }
  });
});
