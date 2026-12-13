import { beforeAll, describe, expect, it } from "vitest";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import type { ContactRecord } from "./accountdoc";
import * as S from "./pqmirror.seam.testkit";
import { A, B, NOW, PV_A, Server, b64, label, person, recordingStorage, withContacts } from "./pqmirror.rig.testkit";

/**
 * A held addition is sent again only while its contact is still compared here, as core's: one signed for a contact
 * whose codes were not compared, at the person's word after the warning, carries that on its held record and needs
 * only the same contact and keys. A held record written before it carried that (it has no such field) reads as one
 * signed for a compared contact: it is sent again only while the contact is compared.
 */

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
const bRecord = (compared: boolean): ContactRecord => S.keyedRecord(b, bPub(), label("Bob"), b64(b.kem.ek), S.PQ_SIG_UNUSED, compared);

/** A's browser with B as its only contact ([compared] or not), marked with B's ML-KEM key, and a vault it owns. */
async function owner(compared: boolean): Promise<Owner> {
  const server = new Server();
  server.seedState(A, a.uvk, withContacts(bRecord(compared)));
  const acct = await S.accountOf(a, PV_A, randomBytes(32));
  const storage = recordingStorage();
  const side = S.newSession(a, server.wireFor(A), storage, acct.logKeyRing(), NOW);
  await side.refreshState();
  expect(S.markWithKem(side.currency, B, bPub(), b64(b.kem.ek)), "the mark is written").toBe(true);
  const created = await side.logs.append(null, { kind: "create", name: "Family" });
  if (created.kind !== "appended") throw new Error(`test: create: ${created.kind}`);
  return { server, side, storage, v: created.vaultId };
}

/** Holds an add of B: its first post is lost before the server stores anything. Returns the grant it carried. */
async function heldAdd(o: Owner, releaseUncompared: boolean): Promise<string> {
  o.server.failNext = Server.lost();
  const out = await o.side.logs.append(o.v, { kind: "add", contactUserId: B, role: "writer", releaseUncompared });
  expect(out.kind, "the answer did not come: the addition is held").toBe("pending");
  expect(o.side.logs.heldChange(o.v)?.kind, "held as an addition").toBe("add");
  const grant = o.server.posted[o.server.posted.length - 1]?.grant;
  expect(grant, "the first post carried the grant").toBeDefined();
  return grant!;
}

async function setCompared(o: Owner, compared: boolean): Promise<void> {
  const w = await o.side.accountState.update((d) => ({ ...d, contacts: new Map([[B, bRecord(compared)]]) }));
  expect(w.kind, "the account state took the record").toBe("written");
  expect(S.standingOf(o.side.contacts, B), "still a current contact, same keys").toBe("current");
}

/** The re-send lets the held addition go as a changed contact: nothing posted, nothing held, the person told. */
async function letGo(o: Owner, why: string): Promise<void> {
  const posted = o.server.posted.length;
  const out = await o.side.logs.retryPending();
  expect(out.length, `${why}: one held change was dealt with`).toBe(1);
  expect(S.isLetGoForContact(out[0]!), `${why}: let go: ${JSON.stringify(out[0])}`).toBe(true);
  expect(o.server.posted.length, `${why}: never sent again`).toBe(posted);
  expect(o.server.grantOf(o.v, B), `${why}: no grant row`).toBeNull();
  expect(o.side.logs.heldChange(o.v), `${why}: nothing held any more`).toBeNull();
}

describe("a held addition and the comparison of its contact", () => {
  it("aHeldAdditionSignedForAComparedContact_isLetGo_whenTheContactIsNoLongerCompared", async () => {
    const o = await owner(true);
    await heldAdd(o, false);
    await setCompared(o, false);
    await letGo(o, "the comparison was taken away");
  });

  it("aHeldAdditionReleasedUncompared_isSentAgain_whileTheContactStaysTheSameAndUncompared_control", async () => {
    const o = await owner(false);
    await heldAdd(o, true);
    const out = await o.side.logs.retryPending();
    expect(out.map((x) => x.kind), "sent again and made").toEqual(["appended"]);
    expect(o.side.logs.heldChange(o.v), "nothing held any more").toBeNull();
  });

  it("aHeldRecordFromBeforeTheMark_readsAsSignedForAComparedContact", async () => {
    const o = await owner(false);
    const grant = await heldAdd(o, true);
    // The record as a build without the mark kept it: the same addition, with no field for it.
    const at = [...o.storage.map.entries()].filter(([, t]) => t.includes(grant));
    expect(at.length, "the held record is in one place").toBe(1);
    const rec = JSON.parse(at[0]![1]) as Record<string, unknown>;
    delete rec.uncompared;
    o.storage.set(at[0]![0], JSON.stringify(rec));
    expect(o.side.logs.heldChange(o.v)?.kind, "still held as an addition").toBe("add");
    await letGo(o, "a record from before the mark, its contact not compared");
  });
});
