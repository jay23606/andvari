import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2, AccountStateResponseV2, EscrowSelfPut } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import { fromB64Canonical } from "../crypto/trust/grammar";
import { verifyCardChain } from "../crypto/trust/instancecard";
import { twoKeyRecovery, type TwoKeyRecovery } from "../testing/operatorcard.testkit";
import { AccountStateStore } from "./accountdocstore";
import { openAccount, type OpenedAccount } from "./accountopen";
import { PinStore } from "./pinstore";
import { readMirror, recordRecoveryChoice } from "./recoverymirror";
import { buildRegistration } from "./registration";
import { SessionWrap } from "./sessionwrap";
import { type EscrowAtUnlock, escrowAtUnlock, readEscrowSeen, readOwedRecord, type SettingsSession, type SettingsWire, writeEscrowSeen } from "./settingsflow";

/**
 * The re-seal at unlock after a signed rotation (design §4.5): the new copy goes to the server with PUT /escrow/self,
 * and only once the server has taken it does this browser note the new escrow and move the consent record and its own
 * mirror to the new key. A PUT that fails, refused or unanswered, leaves all of it as it was and the unlock says
 * unavailable with the error's code, so the next unlock asks again; while the PUT is on its way nothing has moved yet.
 *
 * The world is the one the settings tests serve: recovery.json's operator instance with two-key recovery keys, the
 * pinned card naming key B, the rotation from A to B served, and an account whose consent names key A.
 */

const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const EMAIL = "alice@example.com";
const PASSWORD = "correct horse battery";
const NOW = 1_763_164_800_000;
const CHAIN = "rotated-once";
let two: TwoKeyRecovery;
/** The origin the vector's cards name, and the fingerprints of recovery keys A and B; read once sodium is up. */
let ORIGIN = "";
let A = "";
let B = "";

const unused = (route: string): never => {
  throw new Error(`not a route these tests use: ${route}`);
};

/** The server as escrowAtUnlock meets it: the card chain and rotation, recovery key B, the account state and PUT /escrow/self. */
class FakeWire implements SettingsWire {
  calls: string[] = [];
  cards: string[] = two.cardChains[CHAIN]!;
  rotations: string[] = [two.rotationFrames["A-to-B"]];
  pubkey: string = two.keys.recoveryB.keyText;
  stateSeq = 0;
  sealedState: string | null = null;
  /** Every PUT /escrow/self as it arrived, kept before the server answers it. */
  sent: EscrowSelfPut[] = [];
  /** The server's answer to a PUT /escrow/self: taken at once, unless a test says otherwise. */
  answer: () => Promise<void> = async () => {};
  async instance() {
    this.calls.push("instance");
    return { cards: this.cards, rotations: this.rotations };
  }
  async recoveryPubkey() {
    this.calls.push("recoveryPubkey");
    return this.pubkey;
  }
  async putEscrowSelf(req: EscrowSelfPut) {
    this.calls.push("putEscrowSelf");
    this.sent.push(req);
    await this.answer();
  }
  async accountState(): Promise<AccountStateResponseV2> {
    return { sealedState: this.sealedState, seq: this.stateSeq };
  }
  async putAccountState(sealedState: string): Promise<AccountStateResponseV2> {
    this.calls.push("putAccountState");
    this.sealedState = sealedState;
    return { sealedState, seq: ++this.stateSeq };
  }
  async changePassword(): Promise<never> { return unused("changePassword"); }
  async accountKeys(): Promise<never> { return unused("accountKeys"); }
  async devices(): Promise<never> { return unused("devices"); }
  async revokeDevice(): Promise<never> { return unused("revokeDevice"); }
  async setRequireLink(): Promise<never> { return unused("setRequireLink"); }
  async totpDisable(): Promise<never> { return unused("totpDisable"); }
  async totpSetup(): Promise<never> { return unused("totpSetup"); }
  async putRecovery(): Promise<never> { return unused("putRecovery"); }
  async recoveryRequests(): Promise<never> { return unused("recoveryRequests"); }
  async vetoRecoveryRequest(): Promise<never> { return unused("vetoRecoveryRequest"); }
  async deletePreview(): Promise<never> { return unused("deletePreview"); }
  async deleteAccountWithLeaves(): Promise<never> { return unused("deleteAccountWithLeaves"); }
  async recoverySelfSetup(): Promise<never> { return unused("recoverySelfSetup"); }
  async recoverySelfConfirm(): Promise<never> { return unused("recoverySelfConfirm"); }
}

interface Consented {
  readonly wire: FakeWire;
  readonly storage: ReturnType<typeof memoryStorage>;
  readonly s: SettingsSession;
  readonly state: AccountStateStore;
  readonly opened: OpenedAccount;
}

/**
 * A signed-up account whose consent names key A, with this browser's own mirror of it and A's escrow seen here, while
 * the pinned card names key B and the served rotation links A to B: the next unlock re-seals unasked.
 */
async function consentedToA(): Promise<Consented> {
  const wire = new FakeWire();
  const storage = memoryStorage();
  const pins = new PinStore(storage, async () => ({ cards: wire.cards, rotations: wire.rotations }), null);
  const g = await pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  pins.confirmTrustGate(g.ticket);
  const pin = pins.pinFor(ORIGIN)!;
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: NOW,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  const o = await openAccount(reg.userId, reg.uvk.slice(), keys, pin.instanceId, null, () => false);
  if (o.kind !== "opened") throw new Error(o.reason);
  const opened = o.account;
  const s: SettingsSession = { wire, pins, origin: ORIGIN, account: EMAIL, opened, wrap: new SessionWrap({ kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk }) };
  const state = new AccountStateStore(opened.userId, opened.uvk, wire, storage);
  expect((await recordRecoveryChoice(state, storage, opened.userId, { posture: "operator", fp: A }, NOW)).kind).toBe("written");
  writeEscrowSeen(storage, opened.userId, A);
  wire.calls = [];
  return { wire, storage, s, state, opened };
}

/**
 * What this browser and the server hold of the choice: the escrow this browser knows of, the consent record as the
 * server keeps it (read by a store with nothing of its own), this browser's mirror, any record owed from a sign-up, and
 * how many writes the account state has taken since the setup.
 */
async function known(t: Consented) {
  const record = (await new AccountStateStore(t.opened.userId, t.opened.uvk, t.wire, memoryStorage()).read()).document.recovery ?? null;
  return {
    escrowSeen: readEscrowSeen(t.storage, t.opened.userId),
    record: record && { posture: record.posture, fp: record.fp, at: record.at },
    mirror: readMirror(t.storage, t.opened.userId),
    owed: readOwedRecord(t.storage, t.opened.userId),
    stateWrites: t.wire.calls.filter((c) => c === "putAccountState").length,
  };
}

/** The escrow known, the consent record and the mirror all name [fp], and nothing is owed. */
const naming = (fp: string) => ({ escrowSeen: fp, record: { posture: "operator", fp }, mirror: { posture: "operator", fp }, owed: null });
/** As the setup leaves it: everything names key A and the account state has taken no write since. */
const asSetUp = () => ({ ...naming(A), stateWrites: 0 });

function gate(): { wait: Promise<void>; open: () => void } {
  let open = () => {};
  const wait = new Promise<void>((r) => (open = r));
  return { wait, open };
}

/** The control: the same account with a PUT the server takes is re-sealed, and the escrow known, the consent and the mirror all move to key B. */
async function resealsWhenTheServerTakesIt(): Promise<void> {
  const t = await consentedToA();
  expect(await known(t), "the setup names key A").toMatchObject(asSetUp());
  expect(await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10)).toEqual({ kind: "settled", resealed: true });
  expect(t.wire.sent).toMatchObject([{ fingerprint: B, rotations: [two.rotationFrames["A-to-B"]] }]);
  expect(await known(t), "a taken PUT moves every record to key B").toMatchObject(naming(B));
}

beforeAll(async () => {
  await initSodium();
  two = await twoKeyRecovery([CHAIN]);
  ORIGIN = verifyCardChain(two.cardChains[CHAIN]!.map((f) => fromB64Canonical(f)!)).cards[0]!.fields.origin;
  A = two.keys.recoveryA.fingerprint;
  B = two.keys.recoveryB.fingerprint;
});

describe("the re-seal at unlock keeps everything until the server has taken the new copy", () => {
  it("§4.5 at unlock: a re-seal whose PUT /escrow/self fails, refused or unanswered, keeps the escrow known here, the consent record and its mirror, and says unavailable with the error's code", async () => {
    await resealsWhenTheServerTakesIt();
    const failures: ReadonlyArray<readonly [string, unknown, string]> = [
      ["refused by the server", new ApiError(429, "rate_limited", "later"), "rate_limited"],
      ["the answer lost on the way", new ApiError(0, "network", "offline"), "network"],
      ["a throw that is not the client's error", new TypeError("Failed to fetch"), "unreachable"],
    ];
    for (const [what, error, code] of failures) {
      const t = await consentedToA();
      t.wire.answer = async () => {
        throw error;
      };
      const before = await known(t);
      expect(before, `${what}: the setup names key A`).toMatchObject(asSetUp());
      expect(await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10), what).toEqual({ kind: "unavailable", reason: code });
      // The failure is the PUT's own: the copy under key B was sent.
      expect(t.wire.sent.map((p) => p.fingerprint), `${what}: the re-seal was sent`).toEqual([B]);
      expect(await known(t), `${what}: everything is kept`).toEqual(before);
    }
  }, 240_000);

  it("§4.5 at unlock: a re-seal counts as made only once the server has answered: while the PUT is on its way nothing has moved, and once it is taken the escrow known here and the consent name the new key", async () => {
    await resealsWhenTheServerTakesIt();
    const t = await consentedToA();
    const held = gate();
    t.wire.answer = () => held.wait;
    const before = await known(t);
    expect(before, "the setup names key A").toMatchObject(asSetUp());
    let outcome: EscrowAtUnlock | null = null;
    const unlocking = escrowAtUnlock(t.s, t.state, t.storage, NOW + 10).then((o) => (outcome = o));
    for (let i = 0; i < 3000 && t.wire.sent.length === 0; i++) await new Promise((r) => setTimeout(r, 5));
    expect(t.wire.sent.map((p) => p.fingerprint), "the copy under key B is on its way").toEqual([B]);
    // Every step that could run before the answer has had its turn.
    for (let i = 0; i < 50; i++) await new Promise((r) => setTimeout(r, 0));
    expect(outcome, "no outcome before the server answers").toBeNull();
    expect(await known(t), "nothing has moved while the PUT is on its way").toEqual(before);
    held.open();
    await unlocking;
    expect(outcome).toEqual({ kind: "settled", resealed: true });
    expect(await known(t), "once taken, every record names key B").toMatchObject(naming(B));
  }, 240_000);
});
