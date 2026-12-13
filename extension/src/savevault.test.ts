// node --test. Where a new login is saved (savevault.ts): the vault rows the toolbar popup and the options page list,
// each standing read by one function in one fixed order, and the save banner's words for a vault the gate refuses.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { type GateStanding, sharedWriteHead } from "./writegate.ts";
import { type RowFacts, rowLines, shownVaultName, vaultRowReason } from "./savevault.ts";
import { saveOfferCopy } from "./saveoffer.ts";

const ME = "00000000-0000-4000-8000-0000000000a1";
const OWNER = "00000000-0000-4000-8000-0000000000b2";
const HEAD = { seq: 4, hash: "ab".repeat(32) };

function state(role: string, opts: { deleteId?: string | null; member?: boolean } = {}): NonNullable<GateStanding["state"]> {
  const members: Record<string, { key: string; role: string; addSeq: number | null }> = { [OWNER]: { key: "k0", role: "owner", addSeq: null } };
  if (opts.member !== false) members[ME] = { key: "k1", role, addSeq: 1 };
  return { head: HEAD, members, deleteId: opts.deleteId ?? null } as unknown as NonNullable<GateStanding["state"]>;
}

function facts(over: Partial<RowFacts> = {}): RowFacts {
  return { me: ME, standing: { kind: "verified", state: state("writer") }, keyHeld: true, keyAdd: 1, readOnly: undefined, forkBlock: false, serverEnded: false, partRead: false, checkOpen: true, ...over };
}

const st = (kind: string, s: GateStanding["state"] = state("writer")): GateStanding => ({ kind, state: s });

test("each standing reads as its row, in the one fixed order", () => {
  const rows: [string, Partial<RowFacts>, string | null][] = [
    ["purged", { standing: st("purged") }, null],
    ["removed", { standing: st("removed") }, null],
    ["not a member", { standing: st("verified", state("writer", { member: false })) }, null],
    ["delete waiting", { standing: st("verified", state("writer", { deleteId: "d1" })) }, "deleted"],
    ["delete waiting on a frozen log", { standing: st("frozen", state("writer", { deleteId: "d1" })) }, "deleted"],
    ["frozen", { standing: st("frozen") }, "frozen"],
    ["frozen with no state", { standing: st("frozen", null) }, "frozen"],
    ["failed", { standing: st("failed") }, "failed"],
    ["unavailable", { standing: { kind: "unavailable" } }, "failed"],
    ["unreadable", { standing: { kind: "unreadable" } }, "failed"],
    ["too_long", { standing: { kind: "too_long" } }, "failed"],
    ["refused", { standing: { kind: "refused" } }, "failed"],
    ["unreachable", { standing: { kind: "unreachable" } }, "failed"],
    ["withheld, part read", { standing: st("withheld"), partRead: true }, "checking"],
    ["unknown", { standing: { kind: "unknown" } }, "checking"],
    ["no standing yet", { standing: undefined }, "checking"],
    ["key not held", { keyHeld: false }, "checking"],
    ["key under another add", { keyAdd: 7 }, "checking"],
    ["read-only key, ahead", { readOnly: "ahead" }, "checking"],
    ["read-only key, fork", { readOnly: "fork" }, "checking"],
    ["withheld", { standing: st("withheld") }, "withheld"],
    ["reader", { standing: st("verified", state("reader")) }, "reader"],
    ["unknown role", { standing: st("verified", state("admin")) }, null],
    ["writer", {}, "writer"],
    ["owner", { standing: st("verified", state("owner")) }, "owner"],
  ];
  for (const [name, over, want] of rows) assert.equal(vaultRowReason(facts(over)), want, name);
});

test("a fork block or a session the server ended lists no vault row", () => {
  assert.equal(vaultRowReason(facts({ forkBlock: true })), null);
  assert.equal(vaultRowReason(facts({ serverEnded: true })), null);
});

test("still checking ends: once no check can still end, a key never adopted or a log never read shows no row", () => {
  for (const over of [{ keyHeld: false }, { keyAdd: 7 }, { readOnly: "ahead" as const }, { standing: { kind: "unknown" } }, { standing: st("withheld"), partRead: true }, { standing: undefined }]) {
    assert.equal(vaultRowReason(facts({ ...over, checkOpen: false })), null, JSON.stringify(over));
  }
});

test("a row is choosable exactly where the write gate lets a write through", () => {
  const cases: Partial<RowFacts>[] = [{}, { standing: st("verified", state("owner")) }, { standing: st("verified", state("reader")) }, { standing: st("frozen") }, { keyHeld: false }, { standing: st("withheld") }];
  for (const over of cases) {
    const f = facts(over);
    const r = vaultRowReason(f);
    assert.equal(r === "owner" || r === "writer", sharedWriteHead(f) !== null, JSON.stringify(over));
  }
});

test("each row's second line is its approved line, and the personal row is written by andvari, first line only", () => {
  const want: Record<string, string> = {
    owner: T.VAULT_ROW_OWNER,
    writer: T.VAULT_ROW_WRITER,
    reader: T.VAULT_ROW_READER,
    checking: T.VAULT_ROW_CHECKING,
    withheld: T.VAULT_ROW_WITHHELD,
    failed: T.VAULT_ROW_FAILED,
    frozen: T.VAULT_ROW_FROZEN,
    deleted: T.VAULT_ROW_DELETED,
  };
  for (const [reason, line] of Object.entries(want)) {
    assert.deepEqual(rowLines({ vaultId: "v", personal: false, name: "Team", reason: reason as never }), { first: "Team", second: line });
    assert.deepEqual(rowLines({ vaultId: "v", personal: false, name: null, reason: reason as never }), { first: T.VAULT_ROW_NAME_UNKNOWN, second: line });
  }
  assert.deepEqual(rowLines({ vaultId: "p", personal: true, name: "My stuff", reason: "owner" }), { first: T.VAULT_ROW_PERSONAL, second: "Yours" });
});

test("a shared vault NAMED Personal never reads as the personal one", () => {
  assert.equal(shownVaultName("Team", false), "Team");
  for (const decoy of [T.VAULT_ROW_PERSONAL, ` ${T.VAULT_ROW_PERSONAL} `, T.VAULT_ROW_PERSONAL.toUpperCase(), T.VAULT_ROW_PERSONAL.toLowerCase()]) assert.equal(shownVaultName(decoy, false), null, decoy);
  assert.equal(shownVaultName("anything", true), T.VAULT_ROW_PERSONAL, "the personal vault reads by the name andvari writes");
  assert.equal(shownVaultName(null, true), T.VAULT_ROW_PERSONAL);
  const row = rowLines({ vaultId: "v", personal: false, name: shownVaultName(T.VAULT_ROW_PERSONAL, false), reason: "writer" });
  assert.notEqual(row.first, T.VAULT_ROW_PERSONAL);
  assert.equal(row.second, T.VAULT_ROW_WRITER);
});

const NEW = { host: "shop.example", username: "a", updatesItemId: null, updatesItemName: null, updatesItemUsername: null };

test("a banner for a vault the gate refuses names it, has no primary Save into it, and offers only the personal vault", () => {
  const named = saveOfferCopy({ ...NEW, vaultName: "Team", vaultShared: true, vaultRefused: true });
  assert.equal(named.parts.map((p) => p.text).join(""), T.SAVE_LOGIN_VAULT_NOT_WRITABLE.replace("{0}", "shop.example").replace("{1}", "Team"));
  assert.equal(named.primary, T.SAVE_IN_PERSONAL);
  assert.equal(named.action, "savePersonal");
  const unnamed = saveOfferCopy({ ...NEW, vaultName: null, vaultShared: true, vaultRefused: true });
  assert.equal(unnamed.parts.map((p) => p.text).join(""), T.SAVE_LOGIN_VAULT_NOT_WRITABLE_UNNAMED.replace("{0}", "shop.example"));
  assert.equal(unnamed.primary, T.SAVE_IN_PERSONAL);
  assert.equal(unnamed.action, "savePersonal");
});

test("a writable shared vault's banner offers Save, naming the vault as a shared vault", () => {
  const c = saveOfferCopy({ ...NEW, vaultName: "Team", vaultShared: true, vaultRefused: false });
  assert.equal(c.parts.map((p) => p.text).join(""), String(T.SAVE_LOGIN_OFFER_IN_SHARED).replace("{0}", "shop.example").replace("{1}", "Team"));
  assert.equal(c.primary, T.SAVE);
  assert.equal(c.action, "save");
});

test("rows whose names read alike keep their numbers when the list comes in another order", () => {
  // No made time, so the rows are told apart by place: ordered by vault id, never by the order the rows arrived in.
  const a = { vaultId: "vault-a", personal: false, name: "Family", reason: "writer" as const };
  const b = { vaultId: "vault-b", personal: false, name: "Family\u200b", reason: "writer" as const };
  const c = { vaultId: "vault-c", personal: false, name: "Ｆamily", reason: "writer" as const };
  const nth = (place: number) => String(T.VAULT_ROW_SAME_NAME_NTH).replace("{0}", T.VAULT_ROW_WRITER).replace("{1}", String(place)).replace("{2}", "3");
  for (const order of [[a, b, c], [c, b, a], [b, c, a], [c, a, b]]) {
    assert.equal(rowLines(a, order).second, nth(1));
    assert.equal(rowLines(b, order).second, nth(2));
    assert.equal(rowLines(c, order).second, nth(3));
  }
});
