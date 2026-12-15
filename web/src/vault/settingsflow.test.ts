import { createElement } from "react";
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountDeletePreviewV2, AccountKeysV2, AccountRecoveryPut, AccountStateResponseV2, EscrowSelfPut, PasswordChangeRequestV2 } from "../api/wire";
import { adUvk } from "../crypto/ad";
import { ctEquals, fromB64, toB64 } from "../crypto/bytes";
import { open } from "../crypto/envelope";
import { authSignKeypair, masterKey, wrapKey } from "../crypto/keys";
import { allZero } from "../crypto/keyfloor";
import { namesOldKey, signPubFor, signsFor } from "../api/fakeproofs.testkit";
import { BAD_NONCE, BAD_ORIGIN, type Prover, UnreadableAnswerError } from "../api/wireclient";
import { randomBytes } from "../crypto/provider";
import { copyOfHybrid } from "../crypto/escrow-v3.testkit";
import { copyOfAnyHybrid, twoKeyRecovery, type TwoKeyRecovery } from "../testing/operatorcard.testkit";
import { initSodium } from "../crypto/sodium";
import { fromB64Canonical, NONE } from "../crypto/trust/grammar";
import { verifyCardChain } from "../crypto/trust/instancecard";
import { verifyVeto } from "../crypto/trust/recovery";
import { parseLogEntry, signLogEntryChecked, type VaultState, vkCommit } from "../crypto/trust/vaultlog";
import { openAccount, type OpenedAccount } from "./accountopen";
import { AccountStateStore } from "./accountdocstore";
import { PinStore } from "./pinstore";
import { readMirror, writeMirror } from "./recoverymirror";
import { buildRegistration, type Registration } from "./registration";
import { recordRecoveryChoice } from "./recoverymirror";
import { SessionWrap } from "./sessionwrap";
import {
  buildLeaves, changePassword, DELETE_TRIES, deleteAccount, escrowAtUnlock, FUTURE_LIMIT_MS, operatorOffer, PROOF_REFUSED, readEscrowSeen, reauth, refusalOf, type SettingsSession, type SettingsWire,
  readOwedRecord, setRecoveryPosture, vetoRecoveryRequest, writeEscrowSeen, writeOwedRecord,
} from "./settingsflow";
import type { SharedLogSession } from "./sharedlogs";
import {
  ESCROW_TURN_OFF, PASSWORD_CHANGE_UNKNOWN, POSTURE_SAVED, RECOVERY_FAMILY_OPTION_DETAIL, RECOVERY_FAMILY_UNDERSTAND, RECOVERY_ONLY_ME, RECOVERY_ONLY_ME_DETAIL, RECOVERY_ONLY_ME_DETAIL_HAS_KIT,
  RECOVERY_QUESTION,
} from "../ui/copy";
import { RecoveryPostureCard } from "../ui/RecoveryPostureCard";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "../ui/dom.testkit";
import { EscrowPrompt } from "../ui/EscrowPrompt";

/**
 * Settings on the post-cut-over routes (design §13): the one re-authentication path, the password change, the
 * recovery posture with its first consent, the veto, and the deletion's leaves. The journeys run the same flows
 * against the real server; these tests pin what must hold whatever a server answers.
 */
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const EMAIL = "alice@example.com";
/** recovery.json's operator instance with two-key recovery keys: its chains over the fingerprints of both keys, its version-3 rotations (testing/operatorcard.testkit). */
let two: TwoKeyRecovery;
const PASSWORD = "correct horse battery";
const NOW = 1_763_164_800_000;
const framesOf = (chain: string): string[] => two.cardChains[chain]!;
/** The origin the vector's cards name; read from card 0 once sodium is up. */
let ORIGIN = "";

class FakeWire implements SettingsWire {
  calls: string[] = [];
  keys!: AccountKeysV2;
  cards: string[] = framesOf("rotated-once");
  rotations: string[] = [two.rotationFrames["A-to-B"]];
  pubkey: string = two.keys.recoveryB.keyText;
  password: PasswordChangeRequestV2 | null = null;
  recovery: AccountRecoveryPut | null = null;
  preview: AccountDeletePreviewV2 = { blockers: [], deletedVaults: [], leftVaults: [], memberships: [], totpRequired: false };
  deleteAnswer: () => number = () => 5;
  deleted: { leaves: string[]; confirmEmail: string; totp?: string } | null = null;
  veto: { requestId: string; statement: string } | null = null;
  stateSeq = 0;
  sealedState: string | null = null;
  fail: Partial<Record<string, ApiError>> = {};
  /** The public sign-in key the account holds; set by the setup, moved by a password change. */
  pub: Uint8Array | null = null;
  /** Each proof key as handed over, and the base64 of its secret at that moment. */
  provers: Prover[] = [];
  proofKeys: string[] = [];
  private hit(name: string): void {
    this.calls.push(name);
    const e = this.fail[name];
    if (e) throw e;
  }
  /** A proved route, checked as the server checks it: no old key named anywhere, and a key that signs for the account. */
  private proved(name: string, body: unknown, p: Prover): void {
    this.provers.push(p);
    this.proofKeys.push(toB64(p.signSecret));
    this.hit(name);
    if (namesOldKey(body)) throw new ApiError(403, "reauth_failed", "old key");
    if (this.pub !== null && !signsFor(p.signSecret, this.pub)) throw new ApiError(403, "reauth_failed", "refused");
  }
  async accountKeys() {
    this.hit("accountKeys");
    return this.keys;
  }
  async changePassword(req: PasswordChangeRequestV2, p: Prover) {
    this.proved("changePassword", req, p);
    this.password = req;
    this.pub = fromB64(req.newAuthPub);
  }
  async devices() {
    return [];
  }
  async revokeDevice(_id: string, p: Prover) {
    this.proved("revokeDevice", {}, p);
  }
  async setRequireLink(enabled: boolean, p: Prover) {
    this.proved("setRequireLink", { enabled }, p);
  }
  async totpDisable(code: string, p: Prover) {
    this.proved("totpDisable", { code }, p);
  }
  async totpSetup(p: Prover): Promise<never> {
    this.proved("totpSetup", {}, p);
    throw new Error("not in these tests");
  }
  async instance() {
    this.hit("instance");
    return { cards: this.cards, rotations: this.rotations };
  }
  async recoveryPubkey() {
    this.hit("recoveryPubkey");
    return this.pubkey;
  }
  async putRecovery(req: AccountRecoveryPut, p: Prover): Promise<AccountStateResponseV2> {
    this.proved("putRecovery", req, p);
    this.recovery = req;
    this.sealedState = req.accountState.sealedState;
    return { sealedState: this.sealedState, seq: ++this.stateSeq };
  }
  async recoveryRequests() {
    return { rows: [], unreadable: 0 };
  }
  async vetoRecoveryRequest(requestId: string, statement: string) {
    this.hit("veto");
    this.veto = { requestId, statement };
  }
  async deletePreview() {
    this.hit("deletePreview");
    return this.preview;
  }
  /** A failure of the deletion's row-94 challenge or its signing: thrown before the delete request goes out. */
  failBeforeSend: unknown = null;
  async deleteAccountWithLeaves(req: { leaves: string[]; confirmEmail: string; totp?: string }, p: Prover, sending?: () => void) {
    if (this.failBeforeSend !== null) {
      this.calls.push("challenge");
      throw this.failBeforeSend;
    }
    sending?.();
    this.proved("deleteAccountWithLeaves", req, p);
    this.deleted = req;
    return this.deleteAnswer();
  }
  async recoverySelfSetup(req: unknown, p: Prover) {
    this.proved("recoverySelfSetup", req, p);
    return "piece";
  }
  async recoverySelfConfirm() {}
  escrowSelf: EscrowSelfPut | null = null;
  async putEscrowSelf(req: EscrowSelfPut) {
    this.hit("putEscrowSelf");
    this.escrowSelf = req;
  }
  async accountState(): Promise<AccountStateResponseV2> {
    return { sealedState: this.sealedState, seq: this.stateSeq };
  }
  async putAccountState(sealedState: string): Promise<AccountStateResponseV2> {
    this.sealedState = sealedState;
    return { sealedState, seq: ++this.stateSeq };
  }
}

async function setup(chain = "rotated-once") {
  const wire = new FakeWire();
  wire.cards = framesOf(chain);
  const storage = memoryStorage();
  const pins = new PinStore(storage, async () => ({ cards: wire.cards, rotations: wire.rotations }), null);
  const g = await pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  pins.confirmTrustGate(g.ticket);
  const pin = pins.pinFor(ORIGIN)!;
  const reg: Registration = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: NOW,
  });
  const r = reg.request;
  wire.keys = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  const o = await openAccount(reg.userId, reg.uvk.slice(), wire.keys, pin.instanceId, null, () => false);
  if (o.kind !== "opened") throw new Error(o.reason);
  const opened: OpenedAccount = o.account;
  // The wrap the session keeps: the one sign-up sealed (spec 01 §7).
  const s: SettingsSession = { wire, pins, origin: ORIGIN, account: EMAIL, opened, wrap: new SessionWrap({ kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk }) };
  wire.pub = await signPubFor(PASSWORD, r.kdfSalt, r.kdfParams);
  return { wire, storage, pins, pin, reg, opened, s };
}

/** The sign secret (base64) the account password derives under the salt and cost sign-up kept. */
async function honestSecret(reg: Registration): Promise<string> {
  return toB64((await authSignKeypair(masterKey(PASSWORD, fromB64(reg.request.kdfSalt), reg.request.kdfParams))).privateKey);
}

// Every FakeWire serves the two-key chains and key: built once, before either describe's own setup.
beforeAll(async () => {
  await initSodium();
  two = await twoKeyRecovery(["rotated-once", "turned-on-later"]);
});

describe("settings flows", () => {
  beforeAll(async () => {
    await initSodium();
    ORIGIN = verifyCardChain(framesOf("rotated-once").map((f) => fromB64Canonical(f)!)).cards[0]!.fields.origin;
  });

  it("re-authenticates only with a password that opens this session's own wrap to its UVK, and dials nothing for it", async () => {
    const { wire, reg, s, storage } = await setup();
    expect(await reauth(s, "not the password")).toEqual({ kind: "wrong_password" });
    expect(wire.calls).toEqual([]);
    const ok = await reauth(s, PASSWORD);
    expect(ok.kind === "key" && toB64(ok.prover.signSecret)).toBe(await honestSecret(reg));
    // A kept wrap that the password opens, but to another UVK: not this account as this session unlocked it.
    const other = await buildRegistration({ email: EMAIL, displayName: "A", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: s.pins.pinFor(ORIGIN)!, ageConfirmed: true, device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: NOW });
    const foreign = { ...s, wrap: new SessionWrap({ kdfSalt: other.request.kdfSalt, kdfParams: KDF, wrappedUvk: toB64(fromB64(other.request.wrappedUvk)) }) };
    expect((await reauth(foreign, PASSWORD)).kind).not.toBe("key");
    // A server that answers the account's keys with another account's salt and wrap changes nothing: they are not read.
    wire.keys = { ...wire.keys, kdfSalt: other.request.kdfSalt, wrappedUvk: other.request.wrappedUvk };
    const again = await reauth(s, PASSWORD);
    expect(again.kind === "key" && toB64(again.prover.signSecret)).toBe(await honestSecret(reg));
    expect(wire.calls).toEqual([]);
    // A blocked origin: the rule refuses before anything is fetched or derived.
    storage.set("andvari.pin2." + ORIGIN, "{not json");
    wire.calls = [];
    expect(await reauth(s, PASSWORD)).toEqual({ kind: "password_rule", decision: "refuse_entry" });
    expect(wire.calls).toEqual([]);
  }, 120_000);

  it("KDF parameters outside the client's fence are a typed refusal before anything derives under them or is sent", async () => {
    const { wire, s } = await setup();
    const weak = { ...KDF, memBytes: 8192 };
    // A kept cost under the floor: the re-authentication stops at the fence.
    const kept = s.wrap.current!;
    wire.calls = [];
    expect(await reauth({ ...s, wrap: new SessionWrap({ ...kept, kdfParams: weak }) }, PASSWORD)).toEqual({ kind: "refused", code: "kdf_below_floor" });
    expect(wire.calls).toEqual([]);
    // A weak policy for the NEW password is no upgrade: the new password keeps the account's present cost.
    const r = await changePassword(s, PASSWORD, "a brand new Password 1", weak);
    expect(r.kind).toBe("done");
    expect(wire.password!.newKdfParams).toEqual(KDF);
    expect(wire.calls).toEqual(["changePassword"]);
  }, 120_000);

  it("a password change sends the current proof and the same UVK under the new password's key", async () => {
    const { wire, reg, s, opened } = await setup();
    expect((await changePassword(s, "wrong", "a brand new Password 1", KDF)).kind).toBe("wrong_password");
    expect(wire.password).toBeNull();
    const r = await changePassword(s, PASSWORD, "a brand new Password 1", KDF);
    expect(r.kind).toBe("done");
    if (r.kind !== "done") return;
    // The proof is by the OLD key (the honest sign secret, zeroed once the change is over); the body names no old key
    // and carries the NEW password public key, which differs from the old one.
    expect(wire.proofKeys).toEqual([await honestSecret(reg)]);
    expect(wire.provers.every((p) => allZero(p.signSecret))).toBe(true);
    expect(namesOldKey(wire.password)).toBe(false);
    expect(wire.password!.newAuthPub).toBe(toB64(await signPubFor("a brand new Password 1", r.value.keys.kdfSalt, KDF)));
    expect(wire.password!.newAuthPub).not.toBe(toB64(await signPubFor(PASSWORD, reg.request.kdfSalt, KDF)));
    expect(wire.password!.newWrappedUvk).toBe(r.value.keys.wrappedUvk);
    const mk = masterKey("a brand new Password 1", fromB64(r.value.keys.kdfSalt), KDF);
    expect(ctEquals(open(await wrapKey(mk), fromB64(r.value.keys.wrappedUvk), adUvk(reg.userId)), opened.uvk)).toBe(true);
  }, 120_000);

  it("maps a refusal without guessing whether a change landed", () => {
    // A proof is made here first: the server's refusal of it is its own result, never a wrong password (spec 01 §7).
    expect(refusalOf(new ApiError(403, "reauth_failed", "x"))).toEqual({ kind: "refused", code: PROOF_REFUSED });
    expect(refusalOf(new ApiError(401, "credential_changed", "x"))).toEqual({ kind: "session_ended" });
    expect(refusalOf(new ApiError(400, "kdf_too_weak", "x"))).toEqual({ kind: "refused", code: "kdf_too_weak" });
    expect(refusalOf(new ApiError(503, "http_503", "x")).kind).toBe("unknown");
    expect(refusalOf(new ApiError(0, "bad_response", "x")).kind).toBe("unknown");
    expect(refusalOf(new TypeError("fetch failed")).kind).toBe("unknown");
  });

  it("offers operator recovery only from the pinned private card, with the first-consent walk and the served key at full length", async () => {
    const { wire, s } = await setup();
    const clean = await operatorOffer(s);
    expect(clean).toMatchObject({ kind: "offer", offer: { fp: two.keys.recoveryB.fingerprint, origin: ORIGIN, unsignedChanges: [] } });
    // The same chain without the rotation: the change at card 2 is unsigned, which the offer carries for the warning.
    wire.rotations = [];
    const warn = await operatorOffer(s);
    expect(warn.kind === "offer" && warn.offer.unsignedChanges).toEqual([{ seq: 2, fromFp: two.keys.recoveryA.fingerprint, toFp: two.keys.recoveryB.fingerprint }]);
    // A served key that does not hash to the card's recoveryFp is no offer.
    wire.pubkey = two.keys.recoveryA.keyText;
    expect(await operatorOffer(s)).toEqual({ kind: "unavailable", reason: "recovery_key_mismatch" });
    // A served chain that is not the pin's own (another chain's card 0) is no offer.
    wire.pubkey = two.keys.recoveryB.keyText;
    const pinned = wire.cards;
    const original = wire.instance.bind(wire);
    wire.instance = async () => ({ ...(await original()), cards: framesOf("turned-on-later") });
    expect(await operatorOffer(s)).toEqual({ kind: "unavailable", reason: "card_unverified" });
    wire.instance = original;
    wire.cards = pinned;
    expect((await operatorOffer(s)).kind).toBe("offer");
  }, 120_000);

  it("turns operator recovery on only after the box and an explicit answer to an unsigned change; the record and the mirror follow", async () => {
    const { wire, s, storage, opened } = await setup();
    wire.rotations = [];
    const o = await operatorOffer(s);
    if (o.kind !== "offer") throw new Error(o.reason);
    const state = new AccountStateStore(opened.userId, opened.uvk, wire, storage);
    wire.calls = [];
    expect(await setRecoveryPosture(s, state, storage, { posture: "operator", offer: o.offer, understood: false, keepDespiteUnsignedChange: true }, PASSWORD, NOW)).toEqual({ kind: "refused", code: "consent_required" });
    expect(await setRecoveryPosture(s, state, storage, { posture: "operator", offer: o.offer, understood: true, keepDespiteUnsignedChange: false }, PASSWORD, NOW)).toEqual({ kind: "refused", code: "unsigned_change" });
    expect(await setRecoveryPosture(s, state, storage, { posture: "operator", offer: { ...o.offer, pinHash: "0".repeat(64) }, understood: true, keepDespiteUnsignedChange: true }, PASSWORD, NOW)).toEqual({ kind: "refused", code: "stale_offer" });
    // None of those touched the network or the password.
    expect(wire.calls).toEqual([]);
    const on = await setRecoveryPosture(s, state, storage, { posture: "operator", offer: o.offer, understood: true, keepDespiteUnsignedChange: true }, PASSWORD, NOW);
    expect(on).toMatchObject({ kind: "done", value: { posture: "operator", fp: o.offer.fp, at: NOW } });
    expect(wire.recovery).toMatchObject({ posture: "operator", escrow: { fingerprint: o.offer.fp } });
    // Spec 04 §3: turning operator recovery on seals the version-3 copy, naming the session's address.
    expect(await copyOfAnyHybrid((wire.recovery as { escrow: { sealed: string } }).escrow.sealed, Object.values(two.keys))).toEqual({ v: 3, email: EMAIL });
    expect(wire.recovery!.accountState.baseSeq).toBe(0);
    expect(readMirror(storage, opened.userId)).toEqual({ posture: "operator", fp: o.offer.fp, at: NOW });
    // Off again, on a browser whose clock is behind: the record is stamped past the one it replaces, with no escrow.
    const off = await setRecoveryPosture(s, state, storage, { posture: "private" }, PASSWORD, NOW - 5000);
    expect(off).toMatchObject({ kind: "done", value: { posture: "private", fp: NONE, at: NOW + 1 } });
    expect(wire.recovery!.escrow).toBeUndefined();
    expect(state.local().recovery).toMatchObject({ posture: "private", at: NOW + 1 });
    // A wrong password is caught here and sends nothing.
    wire.calls = [];
    expect((await setRecoveryPosture(s, state, storage, { posture: "private" }, "wrong", NOW)).kind).toBe("wrong_password");
    expect(wire.calls).toEqual([]);
  }, 180_000);

  it("a public card never offers operator recovery, whatever it names (variant R)", async () => {
    const { s, storage, pin } = await setup();
    storage.set("andvari.pin2." + ORIGIN, JSON.stringify({ ...pin, kind: "public" }));
    expect(await operatorOffer(s)).toEqual({ kind: "unavailable", reason: "not_offered" });
  }, 120_000);

  it("the veto is a statement of this account for that request, signed with its key", async () => {
    const { wire, s, opened } = await setup();
    const requestId = toB64(randomBytes(16));
    expect(await vetoRecoveryRequest(s, requestId, NOW)).toEqual({ kind: "vetoed" });
    const v = verifyVeto(fromB64(wire.veto!.statement), opened.identity.publicKey, opened.userId, requestId);
    expect(v.ok && v.value).toMatchObject({ requestId, userId: opened.userId, issuedAt: NOW });
    expect(await vetoRecoveryRequest(s, "not an id", NOW)).toEqual({ kind: "refused", code: "bad_request_id" });
    wire.fail.veto = new ApiError(404, "request_unknown", "x");
    expect(await vetoRecoveryRequest(s, requestId, NOW)).toEqual({ kind: "refused", code: "request_unknown" });
  }, 120_000);

  it("places a leave from this browser's own verified head, and holds an unverified head to one day ahead", async () => {
    const { opened } = await setup();
    const vaultId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    const other = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
    const g = signLogEntryChecked(opened.signing, null, { kind: "genesis", vaultId, seq: 0, prev: "0".repeat(64), actor: opened.userId, at: NOW - 1000, ownerKey: toB64(opened.identity.publicKey), vkCommit: await vkCommit(randomBytes(32), vaultId) });
    if (!g.ok) throw new Error(g.verdict);
    const state: VaultState = g.value.step.state;
    const verified = (id: string) => (id === vaultId ? state : null);
    const far = NOW + 400 * 24 * 60 * 60 * 1000;
    // The served `at` beside a head this browser verified is never signed after: its own state places the leave.
    const leaves = buildLeaves(opened.userId, opened.signing, [{ vaultId, head: { seq: 0, hash: state.head.hash, at: far } }, { vaultId: other, head: { seq: 4, hash: "c".repeat(64), at: NOW + 5000 } }], verified, NOW);
    const [mine, theirs] = leaves!.map((f) => parseLogEntry(fromB64(f)));
    expect(mine!.ok && mine!.value.entry).toMatchObject({ kind: "leave", vaultId, seq: 1, prev: state.head.hash, actor: opened.userId, at: NOW });
    expect(theirs!.ok && theirs!.value.entry).toMatchObject({ kind: "leave", vaultId: other, seq: 5, prev: "c".repeat(64), at: NOW + 5000 });
    // An unverified head more than a day ahead: nothing is signed for any vault.
    expect(buildLeaves(opened.userId, opened.signing, [{ vaultId, head: { seq: 0, hash: state.head.hash, at: far } }, { vaultId: other, head: { seq: 4, hash: "c".repeat(64), at: NOW + FUTURE_LIMIT_MS + 1 } }], verified, NOW)).toBeNull();
    // The same vault at another served head is not this browser's verified head: the bound applies to it too.
    expect(buildLeaves(opened.userId, opened.signing, [{ vaultId, head: { seq: 1, hash: "d".repeat(64), at: far } }], verified, NOW)).toBeNull();
  }, 120_000);

  it("deletes only after every check that needs no secret, and never reports an unclear answer as an outcome", async () => {
    const { wire, s } = await setup();
    const none = () => null;
    expect(await deleteAccount(s, { typedEmail: "bob@example.com", password: PASSWORD, verifiedState: none, nowMs: NOW })).toEqual({ kind: "email_mismatch" });
    expect(wire.calls).toEqual([]);
    wire.preview = { ...wire.preview, blockers: [{ kind: "shared_vault", vaultId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", others: 2 }] };
    expect((await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).kind).toBe("blocked");
    wire.preview = { ...wire.preview, blockers: [], totpRequired: true };
    expect(await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).toEqual({ kind: "totp_needed" });
    wire.preview = { ...wire.preview, totpRequired: false, memberships: [{ vaultId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", head: { seq: 2, hash: "e".repeat(64), at: NOW + 2 * FUTURE_LIMIT_MS } }] };
    expect(await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).toEqual({ kind: "future_head" });
    // Nothing above reached the password or the delete route.
    expect(wire.calls.filter((c) => c !== "deletePreview")).toEqual([]);
    wire.preview = { ...wire.preview, memberships: [{ vaultId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", head: { seq: 2, hash: "e".repeat(64), at: NOW } }] };
    const stale = new ApiError(409, "account_delete_log_stale", "x");
    stale.extras = { kind: "account_delete_log_stale", vaultIds: ["bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"] };
    wire.fail.deleteAccountWithLeaves = stale;
    expect(await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).toEqual({ kind: "log_stale", vaultIds: ["bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"] });
    wire.fail.deleteAccountWithLeaves = new ApiError(502, "http_502", "x");
    expect((await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).kind).toBe("unknown");
    wire.fail.deleteAccountWithLeaves = new ApiError(400, "at_ahead", "x");
    expect(await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).toEqual({ kind: "clock_ahead" });
    delete wire.fail.deleteAccountWithLeaves;
    expect(await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).toEqual({ kind: "deleted", deletedAt: 5 });
    expect(wire.deleted!.leaves).toHaveLength(1);
    expect(wire.deleted!.confirmEmail).toBe(EMAIL);

    // The memberships' logs are refreshed before the leaves are placed (the verified state is read after it), and a
    // refresh that fails still lets the deletion go on from the served heads.
    const order: string[] = [];
    const refreshLogs = async (ms: readonly { vaultId: string }[]) => {
      order.push(`refresh:${ms.map((m) => m.vaultId).join(",")}`);
    };
    const traced = (id: string) => {
      order.push(`state:${id}`);
      return null;
    };
    expect((await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: traced, nowMs: NOW, refreshLogs })).kind).toBe("deleted");
    expect(order).toEqual(["refresh:bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "state:bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"]);
    const failing = async () => {
      throw new Error("offline");
    };
    expect((await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW, refreshLogs: failing })).kind).toBe("deleted");
  }, 240_000);

  it("a failure before the delete request goes out is unreachable, never unknown, and sends no delete", async () => {
    const { wire, s } = await setup();
    const none = () => null;
    const before: [string, unknown][] = [
      ["no answer", new TypeError("fetch failed")],
      ["5xx", new ApiError(502, "http_502", "x")],
      ["unreadable", new UnreadableAnswerError("x", true)],
      ["bad nonce", new ApiError(0, BAD_NONCE, "x")],
      ["bad origin", new ApiError(0, BAD_ORIGIN, "x")],
    ];
    for (const [name, e] of before) {
      wire.failBeforeSend = e;
      wire.calls = [];
      expect(await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW }), name).toEqual({ kind: "unreachable" });
      expect(wire.calls, name).toEqual(["deletePreview", "challenge"]);
      expect(wire.deleted, name).toBeNull();
    }
    // The challenge answered 401: the session ended before anything was sent; still never unknown.
    wire.failBeforeSend = new ApiError(401, "unauthorized", "x");
    expect(await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).toEqual({ kind: "session_ended" });
    // Once the request went out, an answer that never came stays unknown.
    wire.failBeforeSend = null;
    wire.fail.deleteAccountWithLeaves = new ApiError(502, "http_502", "x");
    expect((await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).kind).toBe("unknown");
  }, 240_000);

  it("a stale leave is answered by reading the heads again and retrying; the refusal is said only once every try met a vault that moved on", async () => {
    const { wire, s } = await setup();
    const none = () => null;
    const vaultId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
    const stale = () => {
      const e = new ApiError(409, "account_delete_log_stale", "x");
      e.extras = { kind: "account_delete_log_stale", vaultIds: [vaultId] };
      return e;
    };
    // The vault's log moves on once between the preview and the deletion: the second try reads the new head and goes through.
    let seq = 2;
    wire.deletePreview = async () => {
      wire.calls.push("deletePreview");
      return { ...wire.preview, memberships: [{ vaultId, head: { seq, hash: (seq === 2 ? "e" : "f").repeat(64), at: NOW } }] };
    };
    const sent: string[][] = [];
    wire.deleteAccountWithLeaves = async (req) => {
      wire.calls.push("deleteAccountWithLeaves");
      sent.push(req.leaves);
      if (sent.length === 1) {
        seq = 3;
        throw stale();
      }
      return 5;
    };
    wire.calls = [];
    expect(await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).toEqual({ kind: "deleted", deletedAt: 5 });
    expect(wire.calls).toEqual(["deletePreview", "deleteAccountWithLeaves", "deletePreview", "deleteAccountWithLeaves"]);
    const placed = sent.map((ls) => parseLogEntry(fromB64(ls[0]!)));
    expect(placed.map((p) => p.ok && p.value.entry.seq)).toEqual([3, 4]);
    expect(placed.map((p) => p.ok && p.value.entry.prev)).toEqual(["e".repeat(64), "f".repeat(64)]);

    // A vault that keeps moving: every try is refused, and only then is the refusal handed to the screen.
    wire.deleteAccountWithLeaves = async (req) => {
      wire.calls.push("deleteAccountWithLeaves");
      sent.push(req.leaves);
      throw stale();
    };
    wire.calls = [];
    expect(await deleteAccount(s, { typedEmail: EMAIL, password: PASSWORD, verifiedState: none, nowMs: NOW })).toEqual({ kind: "log_stale", vaultIds: [vaultId] });
    expect(wire.calls.filter((c) => c === "deleteAccountWithLeaves")).toHaveLength(DELETE_TRIES);
    expect(wire.calls.filter((c) => c === "deletePreview")).toHaveLength(DELETE_TRIES);
    expect(DELETE_TRIES).toBeGreaterThan(1);
  }, 240_000);

  /** An account whose consent names key A, while the pinned card (rotated-once) names key B. */
  async function consentedToA(opts: { mirror: boolean; seen: string | null }) {
    const t = await setup();
    const state = new AccountStateStore(t.opened.userId, t.opened.uvk, t.wire, t.storage);
    const A = two.keys.recoveryA.fingerprint;
    expect((await recordRecoveryChoice(state, t.storage, t.opened.userId, { posture: "operator", fp: A }, NOW)).kind).toBe("written");
    if (!opts.mirror) t.storage.remove(`andvari.recmirror.${t.opened.userId}`);
    writeEscrowSeen(t.storage, t.opened.userId, opts.seen);
    t.wire.calls = [];
    return { ...t, state, A, B: two.keys.recoveryB.fingerprint };
  }

  it("§4.5 at unlock: with its own mirror, a signed rotation re-seals unasked through PUT /escrow/self, and the consent follows", async () => {
    const { wire, s, state, storage, opened, A, B } = await consentedToA({ mirror: true, seen: two.keys.recoveryA.fingerprint });
    expect(await escrowAtUnlock(s, state, storage, NOW + 10)).toEqual({ kind: "settled", resealed: true });
    expect(wire.escrowSelf).toMatchObject({ fingerprint: B, rotations: [two.rotationFrames["A-to-B"]] });
    // The re-seal after a rotation is version 3 too (spec 04 §3), under key B.
    expect(await copyOfHybrid(wire.escrowSelf!.sealed, two.keys.recoveryB.box, two.keys.recoveryB.kem)).toEqual({ v: 3, email: EMAIL });
    expect(wire.calls).not.toContain("putRecovery");
    expect(readEscrowSeen(storage, opened.userId)).toBe(B);
    expect(readMirror(storage, opened.userId)).toMatchObject({ posture: "operator", fp: B });
    expect((await state.read()).document.recovery).toMatchObject({ posture: "operator", fp: B });
    expect(A).not.toBe(B);
    // The next unlock has nothing left to do.
    wire.escrowSelf = null;
    expect(await escrowAtUnlock(s, state, storage, NOW + 20)).toEqual({ kind: "settled", resealed: false });
    expect(wire.escrowSelf).toBeNull();
  }, 120_000);

  it("spec 04 §3: a session whose address is not already an emailNorm seals nothing, at the re-seal or when turning operator recovery on", async () => {
    const t = await consentedToA({ mirror: true, seen: two.keys.recoveryA.fingerprint });
    const odd = { ...t.s, account: "Alice@Example.com" };
    expect(await escrowAtUnlock(odd, t.state, t.storage, NOW + 10)).toEqual({ kind: "unavailable", reason: "operator_recovery_unavailable" });
    expect(t.wire.calls).not.toContain("putEscrowSelf");
    t.wire.rotations = [];
    const o = await operatorOffer(odd);
    if (o.kind !== "offer") throw new Error(o.reason);
    t.wire.calls = [];
    expect(await setRecoveryPosture(odd, t.state, t.storage, { posture: "operator", offer: o.offer, understood: true, keepDespiteUnsignedChange: true }, PASSWORD, NOW)).toEqual({ kind: "refused", code: "operator_recovery_unavailable" });
    expect(t.wire.calls).not.toContain("putRecovery");
  }, 120_000);

  it("§4.5 at unlock: without its own mirror, or without a seen escrow to chain from, it asks and seals nothing", async () => {
    for (const opts of [{ mirror: false, seen: two.keys.recoveryA.fingerprint }, { mirror: true, seen: null }]) {
      const { wire, s, state, storage } = await consentedToA(opts);
      const r = await escrowAtUnlock(s, state, storage, NOW + 10);
      expect(r).toMatchObject({ kind: "ask", decision: { kind: "ask", origin: ORIGIN } });
      expect(wire.calls).not.toContain("putEscrowSelf");
      expect(wire.calls).not.toContain("putRecovery");
    }
  }, 240_000);

  it("§4.5 at unlock: a key change no rotation covers is the unsigned-change warning, and a private record does nothing", async () => {
    const { wire, s, state, storage, opened, A, B } = await consentedToA({ mirror: true, seen: two.keys.recoveryA.fingerprint });
    wire.rotations = [];
    expect(await escrowAtUnlock(s, state, storage, NOW + 10)).toMatchObject({ kind: "ask", decision: { kind: "unsigned_change", fromFp: A, toFp: B } });
    expect(wire.calls).not.toContain("putEscrowSelf");
    await recordRecoveryChoice(state, storage, opened.userId, { posture: "private", fp: NONE }, NOW + 20);
    wire.calls = [];
    expect(await escrowAtUnlock(s, state, storage, NOW + 30)).toEqual({ kind: "settled", resealed: false });
    expect(wire.calls).toEqual([]);
  }, 120_000);

  /** From the moment the server has taken a write on [route], this browser's storage refuses every write. */
  function storageRefusesAfter(wire: FakeWire, storage: ReturnType<typeof memoryStorage>, route: "putRecovery" | "putAccountState"): void {
    const put = (wire[route] as (...a: unknown[]) => Promise<AccountStateResponseV2>).bind(wire);
    (wire as unknown as Record<string, unknown>)[route] = async (...a: unknown[]) => {
      const r = await put(...a);
      storage.set = () => {
        throw new Error("QuotaExceededError");
      };
      return r;
    };
  }

  it("the server takes the recovery choice's write and this browser's storage refuses to keep it: the choice's outcome is not known, and no mirror is set", async () => {
    const { wire, s, storage, opened } = await setup();
    const state = new AccountStateStore(opened.userId, opened.uvk, wire, storage);
    storageRefusesAfter(wire, storage, "putRecovery");
    const r = await setRecoveryPosture(s, state, storage, { posture: "private" }, PASSWORD, NOW);
    expect({ kind: r.kind, sent: wire.calls.includes("putRecovery"), mirror: readMirror(storage, opened.userId) }).toEqual({ kind: "unknown", sent: true, mirror: null });
  }, 120_000);

  it("§4.5 at unlock: the re-seal's consent is taken by the server and this browser's storage refuses to keep it: the unlock is settled, as when it is kept", async () => {
    const { wire, s, state, storage, B } = await consentedToA({ mirror: true, seen: two.keys.recoveryA.fingerprint });
    storageRefusesAfter(wire, storage, "putAccountState");
    expect(await escrowAtUnlock(s, state, storage, NOW + 10)).toEqual({ kind: "settled", resealed: true });
    expect(wire.escrowSelf).toMatchObject({ fingerprint: B });
    expect(wire.calls).toContain("putEscrowSelf");
  }, 120_000);

  it("§4.5 at unlock, drawn: the person turns operator recovery off, the server takes the write and this browser's storage refuses to keep it: the prompt says the outcome is not known", async () => {
    const { wire, s, state, storage } = await consentedToA({ mirror: false, seen: two.keys.recoveryA.fingerprint });
    openPage();
    let drawn: Drawn | null = null;
    try {
      drawn = await draw(createElement(EscrowPrompt, { settings: s, shared: { accountState: state } as unknown as SharedLogSession, storage }));
      const page = drawn.page;
      for (let i = 0; i < 200 && buttonsNamed(page, ESCROW_TURN_OFF).length === 0; i++) await settle(1);
      await type(page.querySelector("input[type=password]") as HTMLInputElement, PASSWORD);
      storageRefusesAfter(wire, storage, "putRecovery");
      await click(buttonNamed(page, ESCROW_TURN_OFF));
      for (let i = 0; i < 3000 && wire.recovery === null; i++) {
        await settle(1);
        await new Promise((r) => setTimeout(r, 20));
      }
      for (let i = 0; i < 10; i++) await settle(1);
      expect({ sent: wire.recovery !== null, unknown: (page.textContent ?? "").includes(PASSWORD_CHANGE_UNKNOWN) }).toEqual({ sent: true, unknown: true });
    } finally {
      await drawn?.unmount();
      await closePage();
    }
  }, 180_000);
});

/**
 * The account state holds no recovery record (a second browser, a sign-up whose record never landed, an older account):
 * every browser asks the recovery question through the posture flow, whatever the server serves about recovery, and the
 * posture card never says Only me until the one PUT /account/recovery that deletes the escrow and writes the record has
 * succeeded. A refused or unanswered PUT leaves the question up and the escrow as it was; a stale state is read again and
 * asked again, never sent again unasked.
 */
describe("the recovery record missing: every browser asks", () => {
  beforeAll(async () => {
    await initSodium();
    ORIGIN = verifyCardChain(framesOf("rotated-once").map((f) => fromB64Canonical(f)!)).cards[0]!.fields.origin;
  });

  /** A signed-in session with no record in the account state and no sign-up stash in this browser; every write and read is logged in order. */
  async function noRecord() {
    const t = await setup();
    const state = new AccountStateStore(t.opened.userId, t.opened.uvk, t.wire, t.storage);
    const order: string[] = [];
    const putState = t.wire.putAccountState.bind(t.wire);
    t.wire.putAccountState = async (sealed: string) => {
      order.push("putAccountState");
      return putState(sealed);
    };
    const getState = t.wire.accountState.bind(t.wire);
    t.wire.accountState = async () => {
      order.push("accountState");
      return getState();
    };
    t.wire.calls = [];
    return { ...t, state, order };
  }

  const radios = (page: HTMLElement) => [...page.querySelectorAll("input[type=radio]")] as HTMLInputElement[];
  const radioFor = (page: HTMLElement, words: string) => radios(page).find((r) => (r.closest("label")?.textContent ?? "").includes(words));
  /** What the card says: the question, which answer is chosen (none, Only me, the operator), and the saved line. */
  const card = (page: HTMLElement) => ({
    question: (page.textContent ?? "").includes(RECOVERY_QUESTION),
    chosen: radios(page).filter((r) => r.checked).map((r) => ((r.closest("label")?.textContent ?? "").includes(RECOVERY_ONLY_ME) ? "only me" : "operator")),
    saved: (page.textContent ?? "").includes(POSTURE_SAVED),
  });
  async function until(holds: () => boolean, tries = 3000): Promise<void> {
    for (let i = 0; i < tries && !holds(); i++) {
      await settle(1);
      await new Promise((r) => setTimeout(r, 10));
    }
  }
  const cardOf = (t: Awaited<ReturnType<typeof noRecord>>) =>
    createElement(RecoveryPostureCard, { settings: t.s, shared: { accountState: t.state } as unknown as SharedLogSession, storage: t.storage });

  it("(a, f) a second browser with no stash and no record is asked, and so is the sign-up's own browser after a sign-up whose record and stash never landed; nothing is sent for it", async () => {
    const t = await noRecord();
    // The sign-up's own browser on the stored_unchecked / unknown road: the registration may have sealed an escrow, no record, no stash.
    expect(await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10)).toEqual({ kind: "choose" });
    // A fresh sign-in elsewhere: its own storage, its own pin, the same account.
    const elsewhere = memoryStorage();
    const pins = new PinStore(elsewhere, async () => ({ cards: t.wire.cards, rotations: t.wire.rotations }), null);
    const g = await pins.begin(ORIGIN);
    if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
    pins.confirmTrustGate(g.ticket);
    const other = new AccountStateStore(t.opened.userId, t.opened.uvk, t.wire, elsewhere);
    expect(await escrowAtUnlock({ ...t.s, pins }, other, elsewhere, NOW + 20)).toEqual({ kind: "choose" });
    expect({ calls: t.wire.calls, writes: t.order.filter((o) => o !== "accountState") }).toEqual({ calls: [], writes: [] });
  }, 120_000);

  it("(e) a server that serves no recovery (the card names none, or no recovery key is served) does not settle it: the browser still asks", async () => {
    const t = await noRecord();
    t.wire.fail.recoveryPubkey = new ApiError(404, "not_found", "no key");
    expect(await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10)).toEqual({ kind: "choose" });
    t.storage.set("andvari.pin2." + ORIGIN, JSON.stringify({ ...t.pin, recoveryFp: NONE }));
    expect(await escrowAtUnlock(t.s, t.state, t.storage, NOW + 20)).toEqual({ kind: "choose" });
    expect(t.wire.calls.filter((c) => c.startsWith("put"))).toEqual([]);
  }, 120_000);

  it("(d) while the record is missing the card never shows Only me: with an offer, with none served, and with a mirror that says Only me", async () => {
    const t = await noRecord();
    writeMirror(t.storage, t.opened.userId, { posture: "private", fp: NONE, at: NOW - 1 });
    openPage();
    let drawn: Drawn | null = null;
    try {
      drawn = await draw(cardOf(t));
      await until(() => drawn!.page.querySelector("input[type=password]") !== null);
      const offered = card(drawn.page);
      await drawn.unmount();
      t.storage.set("andvari.pin2." + ORIGIN, JSON.stringify({ ...t.pin, recoveryFp: NONE }));
      drawn = await draw(cardOf(t));
      await until(() => drawn!.page.querySelector("input[type=password]") !== null, 600);
      expect({ offered, none: card(drawn.page) }).toEqual({
        offered: { question: true, chosen: [], saved: false },
        none: { question: true, chosen: [], saved: false },
      });
    } finally {
      await drawn?.unmount();
      await closePage();
    }
  }, 120_000);

  it("(b) Only me: the one PUT that deletes the escrow and writes the record goes out first, and the card says Only me only once it succeeded", async () => {
    const t = await noRecord();
    let release!: () => void;
    const held = new Promise<void>((r) => (release = r));
    const put = t.wire.putRecovery.bind(t.wire);
    t.wire.putRecovery = async (req: AccountRecoveryPut, p: Prover) => {
      t.order.push("putRecovery");
      await held;
      return put(req, p);
    };
    openPage();
    let drawn: Drawn | null = null;
    try {
      drawn = await draw(cardOf(t));
      const page = drawn.page;
      await until(() => page.querySelector("input[type=password]") !== null);
      const opened = card(page);
      t.order.length = 0;
      await click(radioFor(page, RECOVERY_ONLY_ME)!);
      await type(page.querySelector("input[type=password]") as HTMLInputElement, PASSWORD);
      await click(buttonNamed(page, "Save"));
      await until(() => t.order.includes("putRecovery"));
      for (let i = 0; i < 10; i++) await settle(1);
      const inFlight = { order: [...t.order], saved: card(page).saved, record: t.state.local().recovery ?? null };
      release();
      await until(() => card(page).saved);
      expect({ opened, inFlight, after: card(page), sent: t.wire.recovery, order: t.order }).toEqual({
        opened: { question: true, chosen: [], saved: false },
        inFlight: { order: ["accountState", "putRecovery"], saved: false, record: null },
        after: { question: true, chosen: ["only me"], saved: true },
        sent: expect.objectContaining({ posture: "private", accountState: expect.anything() }),
        order: ["accountState", "putRecovery"],
      });
      expect(t.wire.recovery!.escrow).toBeUndefined();
      expect((await t.state.read()).document.recovery).toMatchObject({ posture: "private", fp: NONE });
    } finally {
      await drawn?.unmount();
      await closePage();
    }
  }, 120_000);

  it("(b) a failed PUT, unanswered or 409 stale_state: the card still asks, the escrow is untouched, and a stale state is read again and asked again with no second PUT", async () => {
    for (const failure of [new ApiError(0, "network", "no answer"), new ApiError(409, "stale_state", "stale")]) {
      const t = await noRecord();
      writeEscrowSeen(t.storage, t.opened.userId, two.keys.recoveryB.fingerprint);
      t.wire.fail.putRecovery = failure;
      openPage();
      let drawn: Drawn | null = null;
      try {
        drawn = await draw(cardOf(t));
        const page = drawn.page;
        await until(() => page.querySelector("input[type=password]") !== null);
        await click(radioFor(page, RECOVERY_ONLY_ME)!);
        await type(page.querySelector("input[type=password]") as HTMLInputElement, PASSWORD);
        t.order.length = 0;
        await click(buttonNamed(page, "Save"));
        await until(() => t.wire.calls.includes("putRecovery") && page.querySelector(".msg.err") !== null);
        for (let i = 0; i < 20; i++) await settle(1);
        const puts = t.wire.calls.filter((c) => c === "putRecovery").length;
        const afterPut = t.order.slice(t.order.indexOf("accountState") + 1);
        expect({ code: failure.code, puts, readAgain: afterPut.includes("accountState"), writes: t.order.filter((o) => o === "putAccountState"), card: card(page), escrowCalls: t.wire.calls.filter((c) => c === "putEscrowSelf"), seen: readEscrowSeen(t.storage, t.opened.userId), record: (await t.state.read()).document.recovery ?? null }).toEqual({
          code: failure.code,
          puts: 1,
          readAgain: failure.code === "stale_state",
          writes: [],
          card: { question: true, chosen: [], saved: false },
          escrowCalls: [],
          seen: two.keys.recoveryB.fingerprint,
          record: null,
        });
      } finally {
        await drawn?.unmount();
        await closePage();
      }
    }
  }, 240_000);

  it("(c) at unlock the question is the posture flow's; the operator choice writes the record with the escrow in the one PUT", async () => {
    const t = await noRecord();
    openPage();
    let drawn: Drawn | null = null;
    try {
      drawn = await draw(createElement(EscrowPrompt, { settings: t.s, shared: { accountState: t.state } as unknown as SharedLogSession, storage: t.storage }));
      const page = drawn.page;
      await until(() => page.querySelector("input[type=password]") !== null && radios(page).length === 2);
      const asked = card(page);
      await click(radioFor(page, RECOVERY_FAMILY_OPTION_DETAIL)!);
      const box = [...page.querySelectorAll("input[type=checkbox]")].find((b) => (b.closest("label")?.textContent ?? "").includes(RECOVERY_FAMILY_UNDERSTAND)) as HTMLInputElement;
      await click(box);
      await type(page.querySelector("input[type=password]") as HTMLInputElement, PASSWORD);
      await click(buttonNamed(page, "Save"));
      await until(() => card(page).saved);
      expect({ asked, after: card(page), puts: t.wire.calls.filter((c) => c === "putRecovery").length, separate: t.order.filter((o) => o === "putAccountState") }).toEqual({
        asked: { question: true, chosen: [], saved: false },
        after: { question: true, chosen: ["operator"], saved: true },
        puts: 1,
        separate: [],
      });
      expect(t.wire.recovery).toMatchObject({ posture: "operator", escrow: { fingerprint: two.keys.recoveryB.fingerprint } });
      expect((await t.state.read()).document.recovery).toMatchObject({ posture: "operator", fp: two.keys.recoveryB.fingerprint });
    } finally {
      await drawn?.unmount();
      await closePage();
    }
  }, 120_000);

  it("the sign-up stash never replaces a record: one another browser wrote while the stash's write was on its way (409, read again) stays, and so does one there at the first read; the stash is dropped", async () => {
    const B = two.keys.recoveryB.fingerprint;
    const fpOf = (p: "private" | "operator") => (p === "operator" ? B : NONE);
    const seen: unknown[] = [];
    for (const [stash, theirs] of [["private", "operator"], ["operator", "private"]] as const) {
      for (const when of ["on_409", "at_first_read"] as const) {
        const t = await noRecord();
        writeOwedRecord(t.storage, t.opened.userId, { posture: stash, fp: fpOf(stash) });
        const elsewhere = memoryStorage();
        const other = new AccountStateStore(t.opened.userId, t.opened.uvk, t.wire, elsewhere);
        const writeTheirs = async () => (await recordRecoveryChoice(other, elsewhere, t.opened.userId, { posture: theirs, fp: fpOf(theirs) }, NOW + 5)).kind;
        let theirsWrite = "none";
        if (when === "at_first_read") theirsWrite = await writeTheirs();
        else {
          const put = t.wire.putAccountState.bind(t.wire);
          let raced = false;
          t.wire.putAccountState = async (sealed: string) => {
            if (raced) return put(sealed);
            raced = true;
            // The other browser's write lands first, so this browser's compare-and-set is refused as stale.
            theirsWrite = await writeTheirs();
            throw new ApiError(409, "stale_state", "stale");
          };
        }
        await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10);
        const held = (await new AccountStateStore(t.opened.userId, t.opened.uvk, t.wire, memoryStorage()).read()).document.recovery ?? null;
        seen.push({
          stash, when, theirsWrite, record: held && { posture: held.posture, fp: held.fp },
          owed: readOwedRecord(t.storage, t.opened.userId), escrowSeen: readEscrowSeen(t.storage, t.opened.userId), mirror: readMirror(t.storage, t.opened.userId),
        });
      }
    }
    const kept = (stash: "private" | "operator", when: string) => {
      const theirs = stash === "private" ? "operator" : "private";
      return { stash, when, theirsWrite: "written", record: { posture: theirs, fp: fpOf(theirs) }, owed: null, escrowSeen: null, mirror: null };
    };
    expect(seen).toEqual([kept("private", "on_409"), kept("private", "at_first_read"), kept("operator", "on_409"), kept("operator", "at_first_read")]);
  }, 240_000);

  /** The text of the Only me answer's detail as drawn: the line for an account that has its kit, the sign-up's, or neither. */
  const detail = (page: HTMLElement) => ({ hasKit: (page.textContent ?? "").includes(RECOVERY_ONLY_ME_DETAIL_HAS_KIT), signUp: (page.textContent ?? "").includes(RECOVERY_ONLY_ME_DETAIL) });
  const promptOf = (t: Awaited<ReturnType<typeof noRecord>>) =>
    createElement(EscrowPrompt, { settings: t.s, shared: { accountState: t.state } as unknown as SharedLogSession, storage: t.storage });

  it("the Only me detail in Settings and at unlock is the line for an account that already has its kit, not the sign-up's", async () => {
    const t = await noRecord();
    openPage();
    let drawn: Drawn | null = null;
    try {
      drawn = await draw(cardOf(t));
      await until(() => drawn!.page.querySelector("input[type=password]") !== null);
      const settings = detail(drawn.page);
      await drawn.unmount();
      drawn = await draw(promptOf(t));
      await until(() => drawn!.page.querySelector("input[type=password]") !== null && radios(drawn!.page).length === 2);
      expect({ settings, unlock: detail(drawn.page) }).toEqual({ settings: { hasKit: true, signUp: false }, unlock: { hasKit: true, signUp: false } });
    } finally {
      await drawn?.unmount();
      await closePage();
    }
  }, 120_000);

  it("a public pin with no record is asked at unlock too (a pinned card can change kind): no operator choice is offered, and the one answer is the private PUT", async () => {
    const t = await noRecord();
    t.storage.set("andvari.pin2." + ORIGIN, JSON.stringify({ ...t.pin, kind: "public" }));
    const decided = await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10);
    openPage();
    let drawn: Drawn | null = null;
    try {
      drawn = await draw(promptOf(t));
      const page = drawn.page;
      await until(() => page.querySelector("input[type=password]") !== null, 600);
      for (let i = 0; i < 10; i++) await settle(1);
      const asked = { card: card(page), radios: radios(page).length, operator: (page.textContent ?? "").includes(RECOVERY_FAMILY_OPTION_DETAIL), detail: detail(page) };
      const onlyMe = radioFor(page, RECOVERY_ONLY_ME);
      if (onlyMe !== undefined && radios(page).length === 1) {
        await click(onlyMe);
        await type(page.querySelector("input[type=password]") as HTMLInputElement, PASSWORD);
        await click(buttonNamed(page, "Save"));
        await until(() => t.wire.recovery !== null && card(page).saved);
      }
      // Once the record is written the card's own Save says so: the saved line stays, with Only me chosen (as in Settings).
      expect({ decided, asked, after: card(page), puts: t.wire.calls.filter((c) => c === "putRecovery").length, sent: { posture: t.wire.recovery?.posture, escrow: t.wire.recovery?.escrow } }).toEqual({
        decided: { kind: "choose" },
        asked: { card: { question: true, chosen: [], saved: false }, radios: 1, operator: false, detail: { hasKit: true, signUp: false } },
        after: { question: true, chosen: ["only me"], saved: true },
        puts: 1,
        sent: { posture: "private", escrow: undefined },
      });
      expect((await t.state.read()).document.recovery).toMatchObject({ posture: "private", fp: NONE });
    } finally {
      await drawn?.unmount();
      await closePage();
    }
  }, 120_000);

  it("Settings on a public card with no record: the question with Only me alone, no operator choice", async () => {
    const t = await noRecord();
    t.storage.set("andvari.pin2." + ORIGIN, JSON.stringify({ ...t.pin, kind: "public" }));
    openPage();
    let drawn: Drawn | null = null;
    try {
      drawn = await draw(cardOf(t));
      const page = drawn.page;
      await until(() => page.querySelector("input[type=password]") !== null, 600);
      expect({ card: card(page), radios: radios(page).length, operator: (page.textContent ?? "").includes(RECOVERY_FAMILY_OPTION_DETAIL) }).toEqual({
        card: { question: true, chosen: [], saved: false },
        radios: 1,
        operator: false,
      });
    } finally {
      await drawn?.unmount();
      await closePage();
    }
  }, 120_000);

  /** A public pin over a record written while the card was private: [posture]'s record, then the card pinned as public. */
  async function publicOver(posture: "private" | "operator") {
    const t = await noRecord();
    const fp = posture === "operator" ? two.keys.recoveryA.fingerprint : NONE;
    expect((await recordRecoveryChoice(t.state, t.storage, t.opened.userId, { posture, fp }, NOW)).kind).toBe("written");
    t.storage.set("andvari.pin2." + ORIGIN, JSON.stringify({ ...t.pin, kind: "public" }));
    t.wire.calls = [];
    return t;
  }

  /** Draws [el], answers Only me with the password and saves, where the card offers Only me alone; what it showed, then after. */
  async function onlyMeSaved(t: Awaited<ReturnType<typeof noRecord>>, el: ReturnType<typeof createElement>) {
    openPage();
    let drawn: Drawn | null = null;
    try {
      drawn = await draw(el);
      const page = drawn.page;
      await until(() => page.querySelector("input[type=password]") !== null, 600);
      for (let i = 0; i < 10; i++) await settle(1);
      const asked = { card: card(page), radios: radios(page).length, operator: (page.textContent ?? "").includes(RECOVERY_FAMILY_OPTION_DETAIL) };
      const onlyMe = radioFor(page, RECOVERY_ONLY_ME);
      if (onlyMe !== undefined && radios(page).length === 1) {
        await click(onlyMe);
        await type(page.querySelector("input[type=password]") as HTMLInputElement, PASSWORD);
        await click(buttonNamed(page, "Save"));
        await until(() => t.wire.recovery !== null && card(page).saved, 600);
      }
      return { asked, after: card(page) };
    } finally {
      await drawn?.unmount();
      await closePage();
    }
  }

  for (const where of ["Settings", "unlock"] as const) {
    it(`${where} on a public pin whose record says operator: the card is drawn with Only me alone, and a Save shows the saved line`, async () => {
      const t = await publicOver("operator");
      const decided = await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10);
      const seen = await onlyMeSaved(t, where === "Settings" ? cardOf(t) : promptOf(t));
      expect({ decided: where === "unlock" ? decided : { kind: "choose" }, ...seen, puts: t.wire.calls.filter((c) => c === "putRecovery").length, sent: t.wire.recovery?.posture }).toEqual({
        decided: { kind: "choose" },
        asked: { card: { question: true, chosen: [], saved: false }, radios: 1, operator: false },
        after: { question: true, chosen: ["only me"], saved: true },
        puts: 1,
        sent: "private",
      });
      expect((await t.state.read()).document.recovery).toMatchObject({ posture: "private", fp: NONE });
    }, 120_000);
  }

  it("a public pin whose record says Only me: nothing is asked at unlock and Settings draws no card, as before", async () => {
    const t = await publicOver("private");
    const decided = await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10);
    openPage();
    let drawn: Drawn | null = null;
    try {
      drawn = await draw(cardOf(t));
      await until(() => (drawn!.page.textContent ?? "") === "", 600);
      for (let i = 0; i < 10; i++) await settle(1);
      expect({ decided, drawn: (drawn.page.textContent ?? "").length, puts: t.wire.calls.filter((c) => c === "putRecovery").length }).toEqual({
        decided: { kind: "settled", resealed: false },
        drawn: 0,
        puts: 0,
      });
    } finally {
      await drawn?.unmount();
      await closePage();
    }
  }, 120_000);
});
