import { beforeAll, describe, expect, it } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import { decodeSync } from "../api/wire";
import { readVector } from "../crypto/pqrows.testkit";
import { type SodiumSpy, withSpy } from "../crypto/pqspy.testkit";
import { randomBytes } from "../crypto/provider";
import { initSodium, sodium } from "../crypto/sodium";
import { fromB64Canonical } from "../crypto/trust/grammar";
import type { ContactRecord } from "./accountdoc";
import * as S from "./pqmirror.seam.testkit";
import { A, B, NOW, PV_A, PV_B, Server, b64, label, person, withContacts } from "./pqmirror.rig.testkit";

/**
 * A member's browser and the grant on its row (the same cases as core's grant engine test, on the web):
 *
 * - a grant sealed with the hybrid seal from a current contact is opened with this account's two key pairs: the
 *   person is asked, accepts, and the vault's key reaches the session (control);
 * - a WORKING grant in the X25519-only form (one the earlier reader would have taken) is refused as `old_seal`: no
 *   sealed box is opened, nothing is decapsulated, no key is taken and nothing is posted;
 * - the client's one cap of a grant's text is 3,551 characters (spec 01 section 6.9 and the sizes file): a served row of
 *   exactly that many characters is decoded and reaches the opener, one more is refused before any key is used;
 * - a share from a contact to link again on this browser waits with no prompt, no key and the vault's name not
 *   decrypted, until the person connects again; then it asks to be accepted (never adopted by itself).
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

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

interface Shared {
  readonly server: Server;
  readonly v: string;
  readonly ownerRing: ReturnType<Awaited<ReturnType<typeof S.accountOf>>["logKeyRing"]>;
}

/** A's browser shares a new vault "Family" with B, a current contact there (keyed and marked with its ML-KEM key). */
async function aShares(): Promise<Shared> {
  const server = new Server();
  server.seedState(A, a.uvk, withContacts(S.keyedRecord(b, pub(b), label("Bob"), ek(b), S.PQ_SIG_UNUSED)));
  const acct = await S.accountOf(a, PV_A, randomBytes(32));
  const side = S.newSession(a, server.wireFor(A), memoryStorage(), acct.logKeyRing(), NOW);
  await side.refreshState();
  expect(S.markWithKem(side.currency, B, pub(b), ek(b))).toBe(true);
  const created = await side.logs.append(null, { kind: "create", name: "Family" });
  if (created.kind !== "appended") throw new Error(`test: create: ${created.kind}`);
  const added = await side.logs.append(created.vaultId, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false });
  expect(S.appended(added), `the add: ${added.kind}`).toBe(true);
  return { server, v: created.vaultId, ownerRing: acct.logKeyRing() };
}

/** B's browser with [record] as its contact for A, [mark] applied, the row and meta of [v] noted from the last sync. */
async function memberSide(sh: Shared, record: ContactRecord, mark: (side: ReturnType<typeof S.newSession>) => void, row?: string) {
  sh.server.seedState(B, b.uvk, withContacts(record));
  const acct = await S.accountOf(b, PV_B, randomBytes(32));
  const side = S.newSession(b, sh.server.wireFor(B), memoryStorage(), acct.logKeyRing(), NOW);
  acct.attachLogRoles((id) => side.logs.roleOf(id));
  await side.refreshState();
  mark(side);
  side.noteGrantRow(sh.v, { wrappedVk: "", signedGrant: row ?? sh.server.grantOf(sh.v, B) });
  side.noteVaultMeta(sh.v, sh.server.metas.get(sh.v)!);
  return { side, acct };
}

const aKeyed = (): ContactRecord => S.keyedRecord(a, pub(a), label("Alice"), ek(a), S.PQ_SIG_UNUSED);
const markA = (side: ReturnType<typeof S.newSession>): void => {
  expect(S.markWithKem(side.currency, A, pub(a), ek(a))).toBe(true);
};

/** A grant row of [len] characters: the hybrid id, then random bytes (canonical base64url, a blob no key opens). Unpadded
 *  base64url of n bytes is ceil(4n/3) characters, so [len] characters hold floor(3 * len / 4) bytes; a length of 1 more than a
 *  multiple of 4 is no canonical text. One draw, so the row costs the same at any size. */
function rowOfChars(len: number): string {
  if (!Number.isInteger(len) || len < 2 || len % 4 === 1) throw new Error(`test: no canonical text of ${len} characters (is the cap imported?)`);
  const t = b64(Uint8Array.of(0x02, ...randomBytes(Math.floor((3 * len) / 4) - 1)));
  if (t.length !== len) throw new Error(`test: ${t.length} characters made for ${len}`);
  return t;
}

describe("a member's browser and the grant on its row", () => {
  it("aMembersBrowserOpensA02GrantFromACurrentContact_isAsked_andAdoptsOnAccept_control", async () => {
    const sh = await aShares();
    expect(fromB64Canonical(sh.server.grantOf(sh.v, B)!)![0], "a hybrid row").toBe(0x02);
    const { side, acct } = await memberSide(sh, aKeyed(), markA);
    await withSpy("real", async (spy) => {
      const asked = await side.onSharedVault(sh.v, null);
      expect(asked, "the person is asked").toMatchObject({ kind: "ask", vaultId: sh.v, owner: A, vaultName: "Family" });
      expect(decapsOf(spy), "opened with the account's ML-KEM key").toBe(1);
      expect(spy.sealOpens, "no X25519-only sealed box opened").toBe(0);
    });
    expect(acct.hasVault(sh.v), "no key before the answer").toBe(false);
    const answered = await side.answer(side.pendingAsks()[0]!, true);
    expect(answered.kind).toBe("adopted");
    expect(acct.hasVault(sh.v)).toBe(true);
  });

  it("aWorkingGrantInTheOldForm_isOldSeal_noKeyIsUsed_andNothingIsPosted", async () => {
    const sh = await aShares();
    const add = sh.server.addEntryOf(sh.v, B)!;
    const vk = sh.ownerRing.get(sh.v)!;
    const frame = S.signGrantFrame(a.signing, { from: A, to: B, toKey: pub(b), vaultId: sh.v, grantId: add.grantId, issuedAt: add.at, vk });
    const old = Uint8Array.of(0x01, ...sodium().crypto_box_seal(frame, b.identity.publicKey));
    // A working old grant: its seal opens to the signed frame with B's keys (the earlier reader took exactly this).
    const back = sodium().crypto_box_seal_open(old.subarray(1), b.identity.publicKey, b.identity.privateKey);
    expect(b64(back), "the old seal opens to the frame").toBe(b64(frame));
    const { side, acct } = await memberSide(sh, aKeyed(), markA, b64(old));
    const wraps = sh.server.selfWraps.length;
    await withSpy("real", async (spy) => {
      const o = await side.onSharedVault(sh.v, null);
      expect(S.refusalOf(o), `refused: ${JSON.stringify(o)}`).toBe(S.OLD_SEAL);
      expect(spy.sealOpens, "never opened").toBe(0);
      expect(decapsOf(spy), "nothing decapsulated").toBe(0);
    });
    expect(acct.hasVault(sh.v), "no key").toBe(false);
    expect(side.pendingAsks(), "nobody is asked").toEqual([]);
    expect(sh.server.selfWraps.length, "nothing posted").toBe(wraps);
  });

  it("theClientsGrantCapIs3551_bySpecDerivation_andTheSizesFile", () => {
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    const sizes = readVector("hybrid-sizes.json") as any;
    const grant = sizes.purposes.find((p: { purpose: string }) => p.purpose === "grant");
    expect(grant.maxBlobBytes, "the largest frame plus the seal's overhead").toBe(grant.maxPlaintextBytes + sizes.seal.overhead);
    expect(grant.maxChars, "unpadded base64url of the largest blob").toBe(Math.ceil((4 * grant.maxBlobBytes) / 3));
    expect(grant.maxChars).toBe(3551);
    expect(S.GRANT_SEALED_MAX_CHARS, "the client's one cap").toBe(grant.maxChars);
  });

  it("aServedGrantOfExactlyTheCapIsDecoded_andOneCharacterMoreRefusesTheAnswer", () => {
    const body = (signedGrant: string) =>
      ({ rev: 1, full: true, vaults: [], items: [], removedGrants: [], grants: [{ vaultId: PV_B, userId: B, role: "writer", wrappedVk: "", rev: 1, signedGrant }] }) as never;
    const at = rowOfChars(S.GRANT_SEALED_MAX_CHARS);
    const ok = decodeSync(body(at));
    expect(ok.value.grants[0]?.signedGrant, "kept byte for byte").toBe(at);
    expect(() => decodeSync(body(rowOfChars(S.GRANT_SEALED_MAX_CHARS + 1))), "one character over").toThrow();
  });

  it("aGrantOneCharacterOverTheCapNeverReachesAKey_whileOneAtTheCapReachesTheOpener", async () => {
    const sh = await aShares();
    const atCap = await memberSide(sh, aKeyed(), markA, rowOfChars(S.GRANT_SEALED_MAX_CHARS));
    await withSpy("real", async (spy) => {
      const o = await atCap.side.onSharedVault(sh.v, null);
      expect(o?.kind, "a blob no key opens is refused").toBe("refused");
      expect(decapsOf(spy), "at the cap it reached the opener").toBe(1);
    });
    const over = await memberSide(sh, aKeyed(), markA, rowOfChars(S.GRANT_SEALED_MAX_CHARS + 1));
    await withSpy("real", async (spy) => {
      const o = await over.side.onSharedVault(sh.v, null);
      expect(o?.kind, "refused").toBe("refused");
      expect(decapsOf(spy) + spy.sealOpens + spy.x25519Calls, "over the cap no key is used").toBe(0);
    });
    expect(over.acct.hasVault(sh.v)).toBe(false);
  });

  it("aShareFromAContactToLinkAgainHere_waitsWithNoPromptNoKeyAndNoName_untilConnectedAgain", async () => {
    const sh = await aShares();
    const { side, acct } = await memberSide(sh, S.keylessRecord(a, pub(a), label("Alice")), (s) => {
      expect(S.markIdentityOnly(s.currency, A, pub(a))).toBe(true);
    });
    expect(S.standingOf(side.contacts, A), "the sender is to link again here").toBe("link_again");
    const o = await side.onSharedVault(sh.v, null);
    expect(S.isLinkAgainWait(o), `waits as link again: ${JSON.stringify(o)}`).toBe(true);
    expect(JSON.stringify(o).includes("Family"), "the vault's name is not decrypted").toBe(false);
    expect(side.pendingAsks()).toEqual([]);
    expect(acct.hasVault(sh.v)).toBe(false);
    // Connected again: the record carries A's key and this browser marks it; the share asks, and adopts only on accept.
    const w = await side.accountState.update((d) => ({ ...d, contacts: new Map([[A, aKeyed()]]) }));
    expect(w.kind).toBe("written");
    markA(side);
    expect(S.standingOf(side.contacts, A)).toBe("current");
    const asked = await side.onSharedVault(sh.v, null);
    expect(asked?.kind, "asked, not adopted by itself").toBe("ask");
    expect(acct.hasVault(sh.v)).toBe(false);
  });

  it("aShareFromAContactNotCurrentHere_isConnectFirst_notTheLinkAgainWait", async () => {
    const sh = await aShares();
    const { side } = await memberSide(sh, aKeyed(), () => undefined);
    expect(S.standingOf(side.contacts, A)).toBe("not_current");
    const o = await side.onSharedVault(sh.v, null);
    expect(o?.kind).toBe("connect_first");
    expect(S.isLinkAgainWait(o)).toBe(false);
  });
});
