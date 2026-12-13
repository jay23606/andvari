import { beforeAll, describe, expect, it } from "vitest";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import type { ContactRecord } from "./accountdoc";
import type { AppendOutcome } from "./logstore";
import * as S from "./pqmirror.seam.testkit";
import { A, B, C, NOW, PV_A, Server, b64, label, person, recordingStorage, withContacts } from "./pqmirror.rig.testkit";

/**
 * A held addition of "Move everything" is sent again by the move itself (its own step, or the held change of a vault it
 * reads), not only by the re-send at unlock. On every such road it goes out again only to the contact it was signed for,
 * as this browser holds it now: one whose contact changed, became one to link again, is no longer compared, or is marked
 * under another ML-KEM key, is let go and never sent again; one whose grant is in the old form is let go under its own
 * outcome. An unchanged contact's held addition is sent.
 */

interface Owner {
  readonly server: Server;
  readonly side: ReturnType<typeof S.newSession>;
  readonly storage: ReturnType<typeof recordingStorage>;
  readonly v: string;
}

type Road = readonly [string, (o: Owner) => Promise<AppendOutcome | null>];

/** The move's two roads that send a held change again: its own step, and the held change of a vault it reads. */
const ROADS: readonly Road[] = [
  ["the move's own step", (o) => o.side.logs.retryMoveStep(o.v)],
  ["the held change of a vault the move reads", (o) => o.side.logs.retryHeld(o.v)],
];

let a: S.Person;
let b: S.Person;
let c: S.Person;

beforeAll(async () => {
  await initSodium();
  a = await person(A);
  b = await person(B);
  c = await person(C);
});

const bPub = (): string => b64(b.identity.publicKey);
const bRecord = (compared = true): ContactRecord => S.keyedRecord(b, bPub(), label("Bob"), b64(b.kem.ek), S.PQ_SIG_UNUSED, compared);

/** A's browser with B as its only compared contact, marked with B's ML-KEM key, and a vault it owns. */
async function owner(): Promise<Owner> {
  const server = new Server();
  server.seedState(A, a.uvk, withContacts(bRecord()));
  const acct = await S.accountOf(a, PV_A, randomBytes(32));
  const storage = recordingStorage();
  const side = S.newSession(a, server.wireFor(A), storage, acct.logKeyRing(), NOW);
  await side.refreshState();
  expect(S.markWithKem(side.currency, B, bPub(), b64(b.kem.ek)), "the mark is written").toBe(true);
  const created = await side.logs.append(null, { kind: "create", name: "Family" });
  if (created.kind !== "appended") throw new Error(`test: create: ${created.kind}`);
  return { server, side, storage, v: created.vaultId };
}

/** Holds the move's add of B: its first post is lost before the server stores anything. Returns the grant it carried. */
async function heldMoveAdd(o: Owner): Promise<string> {
  o.server.failNext = Server.lost();
  const out = await o.side.logs.append(o.v, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false }, { moveStep: true });
  expect(out.kind, "the answer did not come: the addition is held").toBe("pending");
  expect(o.side.logs.heldChange(o.v)?.kind, "held as an addition").toBe("add");
  const grant = o.server.posted[o.server.posted.length - 1]?.grant;
  expect(grant, "the first post carried the grant").toBeDefined();
  return grant!;
}

async function replaceRecord(o: Owner, record: ContactRecord): Promise<void> {
  const w = await o.side.accountState.update((d) => ({ ...d, contacts: new Map([[B, record]]) }));
  expect(w.kind, "the account state took the record").toBe("written");
}

/** [road] lets the held addition go as [isLetGo] says: nothing posted, nothing held, never sent again on any road. */
async function letGoOn(o: Owner, road: Road, why: string, isLetGo: (out: AppendOutcome) => boolean): Promise<void> {
  const [name, send] = road;
  const posted = o.server.posted.length;
  const out = await send(o);
  expect(out, `${why}, ${name}: an outcome`).not.toBeNull();
  expect(isLetGo(out!), `${why}, ${name}: let go: ${JSON.stringify(out)}`).toBe(true);
  expect(o.server.posted.length, `${why}, ${name}: not sent again`).toBe(posted);
  expect(o.server.grantOf(o.v, B), `${why}, ${name}: no grant row`).toBeNull();
  expect(o.side.logs.heldChange(o.v), `${why}, ${name}: nothing held any more`).toBeNull();
  for (const [other, again] of ROADS) expect(await again(o), `${why}, ${name}: ${other} has nothing to send`).toBeNull();
  expect(await o.side.logs.retryPending(), `${why}, ${name}: the re-send has nothing to send`).toEqual([]);
  expect(o.server.posted.length, `${why}, ${name}: never sent again`).toBe(posted);
}

/** Each change of B's standing after the move's add was held, made on [o]. */
const CHANGES: readonly (readonly [string, (o: Owner) => Promise<void>])[] = [
  ["the contact's identity key changed", (o) => replaceRecord(o, S.keyedRecord(b, b64(c.identity.publicKey), label("Bob"), b64(b.kem.ek), S.PQ_SIG_UNUSED))],
  [
    "the contact became one to link again",
    async (o) => {
      await replaceRecord(o, S.keylessRecord(b, bPub(), label("Bob")));
      expect(S.standingOf(o.side.contacts, B)).toBe("link_again");
    },
  ],
  [
    "the comparison was taken away, with no mark of a release",
    async (o) => {
      await replaceRecord(o, bRecord(false));
      expect(S.standingOf(o.side.contacts, B), "still current, same keys").toBe("current");
    },
  ],
  [
    "the contact is marked under another ML-KEM key",
    async (o) => {
      await replaceRecord(o, S.keyedRecord(b, bPub(), label("Bob"), b64(c.kem.ek), S.PQ_SIG_UNUSED));
      expect(S.markWithKem(o.side.currency, B, bPub(), b64(c.kem.ek)), "the new key is marked here").toBe(true);
      expect(S.standingOf(o.side.contacts, B), "current again, under another ML-KEM key").toBe("current");
    },
  ],
];

describe("a held addition of a move, sent again by the move", () => {
  it("aMovesHeldAddition_isSentAgain_whileItsContactStandsAsWhenItWasSigned_control", async () => {
    for (const road of ROADS) {
      const o = await owner();
      await heldMoveAdd(o);
      const out = await road[1](o);
      expect(out?.kind, `${road[0]}: sent again and made`).toBe("appended");
      expect(o.side.logs.heldChange(o.v), `${road[0]}: nothing held any more`).toBeNull();
      expect(o.server.grantOf(o.v, B), `${road[0]}: the grant row is there`).not.toBeNull();
    }
  });

  for (const [why, change] of CHANGES) {
    it(`aMovesHeldAddition_isLetGoAndNeverSentAgain_when: ${why}`, async () => {
      for (const road of ROADS) {
        const o = await owner();
        await heldMoveAdd(o);
        await change(o);
        await letGoOn(o, road, why, S.isLetGoForContact);
        expect(o.side.logs.settledChanges().filter((s) => s.change.kind === "add").length, `${why}, ${road[0]}: the person is told`).toBe(1);
      }
    });
  }

  it("aMovesHeldAdditionWhoseGrantIsInTheOldForm_isLetGoUnderItsOwnOutcome", async () => {
    for (const road of ROADS) {
      const o = await owner();
      const grant = await heldMoveAdd(o);
      // The record an earlier build held: the same addition, its grant in the X25519-only form.
      const old = b64(Uint8Array.of(0x01, ...randomBytes(400)));
      const at = [...o.storage.map.entries()].filter(([, t]) => t.includes(grant));
      expect(at.length, "the held record keeps the grant in one place").toBe(1);
      o.storage.set(at[0]![0], at[0]![1].replace(grant, old));
      expect(o.side.logs.heldChange(o.v)?.kind, "still held as an addition").toBe("add");
      await letGoOn(o, road, "the old form", (out) => S.oldFormLetGo(out) === "may_be_made");
      expect(o.side.logs.settledChanges().length, `old form, ${road[0]}: the person is told`).toBe(1);
    }
  });
});
