import { beforeAll, describe, expect, it } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { NONE } from "../crypto/trust/grammar";
import { type AccountDocument, type ContactRecord, DEFAULT_LIMITS, removeContact, withAccepted, withVaultHead } from "./accountdoc";
import { AccountStateStore } from "./accountdocstore";
import { docText, EMPTY_MAPS, HEX, openText, recoveryKeys, SHAPES, sealText, StateServer, U, withAt } from "./o1unreadable.testkit";
import { readMirror, recordRecoveryChoice, recordRecoveryChoiceWhereNone } from "./recoverymirror";

/**
 * Every write of the account state this browser makes (spec 03 §3) keeps a recovery record it cannot read: a write made
 * for another reason, the write-back after a read, and every write that fills a missing record (it finds one there). Only
 * the person's explicit choice replaces it. A write the size rule cannot fit without dropping it is refused. Twin of
 * core's O1UnreadableRecoveryStoreTest.
 */
const V = "22222222-2222-4222-8222-222222222222";
const W = "33333333-3333-4333-8333-333333333333";
const FRIEND = "44444444-4444-4444-8444-444444444444";
const OTHER = "55555555-5555-4555-8555-555555555555";
const DEV = "66666666-6666-4666-8666-666666666666";
const GA = "c".repeat(64);
const HC = "d".repeat(64);
const HE = "e".repeat(64);
const KEY = "A".repeat(43);
const contactJson = (id: string): string => `{"userId":"${id}","identityPub":"${KEY}","label":"QWxpY2U","method":"link","verifiedAt":5,"compared":true,"madeOn":"${DEV}"}`;
const MAPS =
  `"contacts":{"${FRIEND}":${contactJson(FRIEND)}},"contactTombstones":{},` +
  `"vaults":{"${V}":{"genesisHash":"${GA}","seq":4,"hash":"${HC}"}},` +
  `"accepted":{"${V}":{"owner":"${U}","addSeq":1,"at":7,"decision":"accept"}}`;
const other: ContactRecord = { userId: OTHER, identityPub: KEY, label: "QWxpY2U", method: "link", verifiedAt: 9, compared: false, madeOn: DEV, extra: new Map() };

const REASONS: readonly (readonly [string, (d: AccountDocument) => AccountDocument])[] = [
  ["a contact added", (d) => ({ ...d, contacts: new Map([...d.contacts, [OTHER, other]]) })],
  ["a contact removed", (d) => removeContact(d, FRIEND, 100)],
  ["a vault entry changed", (d) => withVaultHead(d, V, GA, 6, HE)],
  ["a vault entry added", (d) => withVaultHead(d, W, GA, 0, GA)],
  ["an accepted decision", (d) => withAccepted(d, { vaultId: W, owner: U, addSeq: 1, at: 9, decision: "decline" })],
];

describe("an unreadable recovery record through the store's writes", () => {
  beforeAll(async () => {
    await initSodium();
  });

  function rig(raw: string | null, limits = DEFAULT_LIMITS) {
    const uvk = randomBytes(32);
    const server = new StateServer();
    if (raw !== null) {
      server.sealedState = sealText(uvk, docText(raw, 1, MAPS));
      server.seq = 1;
    }
    const storage = memoryStorage();
    const store = new AccountStateStore(U, uvk, server, storage, limits);
    return { uvk, server, storage, store, onServer: () => openText(uvk, server.sealedState) };
  }
  const keeps = (text: string, raw: string) => ({ kept: text.includes(`"recovery":${raw}`), keys: recoveryKeys(text) });

  // ---- rule 1 ----

  for (const [why, change] of REASONS) {
    it.each(SHAPES)(`%s: ${why} keeps it`, async (_name, raw) => {
      const t = rig(raw);
      const w = await t.store.update(change);
      expect({ kind: w.kind, ...keeps(t.onServer(), raw) }).toEqual({ kind: "written", kept: true, keys: 1 });
    });
  }

  it.each(SHAPES)("%s: a write merged with a served copy that holds it keeps it", async (_name, raw) => {
    const t = rig(null);
    expect((await t.store.update(REASONS[0]![1])).kind).toBe("written");
    // Another device's copy holds the record now.
    t.server.sealedState = sealText(t.uvk, docText(raw, 5, MAPS));
    t.server.seq++;
    const w = await t.store.update(REASONS[3]![1]);
    expect({ kind: w.kind, ...keeps(t.onServer(), raw) }).toEqual({ kind: "written", kept: true, keys: 1 });
  });

  it.each(SHAPES)("%s: the write-back after a read keeps it", async (_name, raw) => {
    const t = rig(raw);
    const first = t.server.sealedState;
    const marked = await t.store.update((d) => ({ ...d, vaults: new Map([...d.vaults, [V, { ...d.vaults.get(V)!, parted: 2 }]]) }));
    expect(marked.kind).toBe("written");
    // The server serves the first copy again: the read gains the mark and writes the merged document back once.
    t.server.sealedState = first;
    t.server.puts = 0;
    const r = await t.store.read();
    expect({ read: r.kind, puts: t.server.puts, ...keeps(t.onServer(), raw) }).toEqual({ read: "ok", puts: 1, kept: true, keys: 1 });
  });

  // ---- rule 3: a write that fills a missing record finds this one there (regression of the where-none guard) ----

  it.each(SHAPES)("%s: the where-none write (sign-up, record step, stash) leaves it and sends nothing", async (_name, raw) => {
    for (const choice of [{ posture: "private", fp: NONE }, { posture: "operator", fp: HEX }] as const) {
      const t = rig(raw);
      const before = t.server.sealedState;
      const w = await recordRecoveryChoiceWhereNone(t.store, t.storage, U, choice, 1_000);
      expect({ kind: w.kind, puts: t.server.puts, same: t.server.sealedState === before, mirror: readMirror(t.storage, U) }).toEqual({ kind: "unchanged", puts: 0, same: true, mirror: null });
    }
  });

  it.each(SHAPES)("%s: after a write made for another reason, the where-none write still finds it", async (_name, raw) => {
    const t = rig(raw);
    expect((await t.store.update(REASONS[0]![1])).kind).toBe("written");
    t.server.puts = 0;
    const w = await recordRecoveryChoiceWhereNone(t.store, t.storage, U, { posture: "private", fp: NONE }, 1_000);
    expect({ kind: w.kind, puts: t.server.puts, ...keeps(t.onServer(), raw), mirror: readMirror(t.storage, U) }).toEqual({ kind: "unchanged", puts: 0, kept: true, keys: 1, mirror: null });
  });

  // ---- rule 4: the person's choice (the write Settings' Save makes, setRecoveryPosture's recordRecoveryChoice) ----

  it.each(SHAPES)("%s: the person's choice replaces it, and the mirror follows", async (_name, raw) => {
    for (const choice of [{ posture: "private", fp: NONE }, { posture: "operator", fp: HEX }] as const) {
      const t = rig(raw);
      const w = await recordRecoveryChoice(t.store, t.storage, U, choice, 1_000);
      const text = t.onServer();
      expect({
        kind: w.kind, kept: text.includes(`"recovery":${raw}`), keys: recoveryKeys(text),
        chosen: text.includes(`"recovery":{"posture":"${choice.posture}","fp":"${choice.fp}",`), mirror: readMirror(t.storage, U)?.posture,
      }).toEqual({ kind: "written", kept: false, keys: 1, chosen: true, mirror: choice.posture });
    }
  });

  it.each(withAt(9_000))("%s: the choice stays in force when the server serves the copy that still holds the record", async (_name, raw) => {
    const t = rig(raw);
    const old = t.server.sealedState;
    expect((await recordRecoveryChoice(t.store, t.storage, U, { posture: "private", fp: NONE }, 1_000)).kind).toBe("written");
    // A rolled-back server serves the copy from before the choice again.
    t.server.sealedState = old;
    const r = await t.store.read();
    expect({ read: r.kind, posture: r.kind === "ok" ? r.document.recovery?.posture : null, local: t.store.local().recovery?.posture }).toEqual({
      read: "ok", posture: "private", local: "private",
    });
    // The next write made for another reason writes the choice, never the record it replaced.
    expect((await t.store.update(REASONS[0]![1])).kind).toBe("written");
    const text = t.onServer();
    expect({ kept: text.includes(`"recovery":${raw}`), keys: recoveryKeys(text), chosen: text.includes(`"recovery":{"posture":"private","fp":"none",`) }).toEqual({ kept: false, keys: 1, chosen: true });
  });

  // ---- rule 6 ----

  it("a write that fits only without the record is refused, nothing is sent, and the served copy keeps it", async () => {
    const big = `{"posture":"org","fp":"none","at":5,"pad":"${"x".repeat(20_000)}"}`;
    const t = rig(big, { ...DEFAULT_LIMITS, sealedChars: 8_000 });
    const before = t.server.sealedState;
    const w = await t.store.update(REASONS[0]![1]);
    expect({ w, puts: t.server.puts, same: t.server.sealedState === before }).toEqual({ w: { kind: "refused", code: "account_state_full" }, puts: 0, same: true });
  });

  it("control: a document with no recovery record at all still takes the where-none write", async () => {
    const t = rig(null);
    t.server.sealedState = sealText(t.uvk, docText(null, 1, EMPTY_MAPS));
    t.server.seq = 1;
    // (rig(null) serves nothing; this serves a document without the key.)
    const w = await recordRecoveryChoiceWhereNone(t.store, t.storage, U, { posture: "private", fp: NONE }, 1_000);
    expect({ kind: w.kind, posture: t.store.local().recovery?.posture }).toEqual({ kind: "written", posture: "private" });
  });
});
