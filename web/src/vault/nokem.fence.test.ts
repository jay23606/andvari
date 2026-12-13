import { beforeAll, describe, expect, it } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import { type SodiumSpy, withSpy } from "../crypto/pqspy.testkit";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import type { ContactRecord } from "./accountdoc";
import * as S from "./pqmirror.seam.testkit";
import { A, B, NOW, PV_A, PV_B, Server, b64, label, person, withContacts } from "./pqmirror.rig.testkit";
import { SharedLogSession } from "./sharedlogs";

/**
 * A session whose account holds no ML-KEM pair neither seals nor opens a grant. It fails closed: no key is used,
 * nothing throws, and nothing is sent or stored. Driven through the real shared-vault layer and its log store.
 */

const encapsOf = (spy: SodiumSpy): number => spy.engineCallNames.filter((n) => /_enc(_deterministic)?$/.test(n)).length;
const decapsOf = (spy: SodiumSpy): number => spy.engineCallNames.filter((n) => /_dec$/.test(n)).length;

let a: S.Person;
let b: S.Person;

beforeAll(async () => {
  await initSodium();
  a = await person(A);
  b = await person(B);
});

const pub = (p: S.Person): string => b64(p.identity.publicKey);
const ek = (p: S.Person): string => b64(p.kem.ek);

/** [p]'s session as an unlock builds it, but with no ML-KEM pair on its parts. */
function sessionWithoutKem(p: S.Person, server: Server, userId: string, ring: Parameters<typeof S.newSession>[3]): SharedLogSession {
  const parts = { ...S.partsOf(p) } as ReturnType<typeof S.partsOf> & { kem?: unknown };
  delete parts.kem;
  return new SharedLogSession(parts, server.wireFor(userId), memoryStorage(), ring, NOW);
}

const bKeyed = (): ContactRecord => S.keyedRecord(b, pub(b), label("Bob"), ek(b), S.PQ_SIG_UNUSED);
const aKeyed = (): ContactRecord => S.keyedRecord(a, pub(a), label("Alice"), ek(a), S.PQ_SIG_UNUSED);

describe("a session with no ML-KEM pair", () => {
  it("does not share a vault: the add seals nothing, sends nothing and holds nothing", async () => {
    const server = new Server();
    server.seedState(A, a.uvk, withContacts(bKeyed()));
    const acct = await S.accountOf(a, PV_A, randomBytes(32));
    const side = sessionWithoutKem(a, server, A, acct.logKeyRing());
    await side.refreshState();
    expect(S.markWithKem(side.currency, B, pub(b), ek(b)), "B is a current contact here").toBe(true);
    const created = await side.logs.append(null, { kind: "create", name: "Family" });
    if (created.kind !== "appended") throw new Error(`test: create: ${created.kind}`);
    const posted = server.posted.length;
    await withSpy("real", async (spy) => {
      let added: Awaited<ReturnType<typeof side.logs.append>> | null = null;
      let thrown: unknown = null;
      try {
        added = await side.logs.append(created.vaultId, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false });
      } catch (e) {
        thrown = e;
      }
      expect(thrown, "no crash").toBeNull();
      expect(added === null ? null : S.appended(added), `the add: ${JSON.stringify(added)}`).toBe(false);
      expect(encapsOf(spy), "nothing encapsulated").toBe(0);
      expect(spy.sealOpens, "no X25519-only box").toBe(0);
    });
    expect(server.posted.length, "nothing sent").toBe(posted);
    expect(server.grantOf(created.vaultId, B), "no grant stored").toBeNull();
    expect(side.logs.pendingVaults(), "nothing held").not.toContain(created.vaultId);
  });

  it("opens no grant on either adoption path: no key used, nobody asked, nothing posted", async () => {
    // A's browser (with its pair) shares "Family" with B, a current contact there.
    const server = new Server();
    server.seedState(A, a.uvk, withContacts(bKeyed()));
    const ownerAcct = await S.accountOf(a, PV_A, randomBytes(32));
    const owner = S.newSession(a, server.wireFor(A), memoryStorage(), ownerAcct.logKeyRing(), NOW);
    await owner.refreshState();
    expect(S.markWithKem(owner.currency, B, pub(b), ek(b))).toBe(true);
    const created = await owner.logs.append(null, { kind: "create", name: "Family" });
    if (created.kind !== "appended") throw new Error(`test: create: ${created.kind}`);
    const added = await owner.logs.append(created.vaultId, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false });
    expect(S.appended(added), `the control add: ${added.kind}`).toBe(true);
    const v = created.vaultId;

    // B's browser, with no pair, A current there.
    server.seedState(B, b.uvk, withContacts(aKeyed()));
    const acct = await S.accountOf(b, PV_B, randomBytes(32));
    const side = sessionWithoutKem(b, server, B, acct.logKeyRing());
    acct.attachLogRoles((id) => side.logs.roleOf(id));
    await side.refreshState();
    expect(S.markWithKem(side.currency, A, pub(a), ek(a))).toBe(true);
    side.noteGrantRow(v, { wrappedVk: "", signedGrant: server.grantOf(v, B) });
    side.noteVaultMeta(v, server.metas.get(v)!);
    const posted = server.posted.length;
    const wraps = server.selfWraps.length;
    await withSpy("real", async (spy) => {
      let thrown: unknown = null;
      try {
        const online = await side.onSharedVault(v, null);
        expect(online?.kind, `the row as served: ${JSON.stringify(online)}`).not.toBe("ask");
        expect(online?.kind).not.toBe("adopted");
        const cached = await side.onCachedVault(v);
        expect(cached?.kind ?? null, `the row as kept: ${JSON.stringify(cached)}`).not.toBe("adopted");
        expect(cached?.kind ?? null).not.toBe("ask");
      } catch (e) {
        thrown = e;
      }
      expect(thrown, "no crash").toBeNull();
      expect(decapsOf(spy), "nothing decapsulated").toBe(0);
      expect(spy.sealOpens, "no X25519-only box opened").toBe(0);
    });
    expect(acct.hasVault(v), "no key").toBe(false);
    expect(side.pendingAsks(), "nobody is asked").toEqual([]);
    expect(server.posted.length, "nothing sent").toBe(posted);
    expect(server.selfWraps.length, "nothing posted").toBe(wraps);
  });
});
