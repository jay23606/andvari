import type { KeyValue } from "../api/devicesecret";
import type { AccountRecoveryPut, AccountStateResponseV2, EscrowSelfPut } from "../api/wire";
import { adAccountState } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { fromB64Canonical } from "../crypto/trust/grammar";
import { verifyCardChain } from "../crypto/trust/instancecard";
import { vector } from "../crypto/trust/vectors";
import { twoKeyRecovery } from "../testing/operatorcard.testkit";
import { openAccountBlob } from "./accountdocstore";
import { PinStore } from "./pinstore";
import type { SettingsSession } from "./settingsflow";

/**
 * Recovery values this build cannot read, and the small rig the unreadable-recovery tests share: a document's text with
 * a given recovery value, a server that keeps the sealed account state, and a signed-in session pinned to the
 * recovery.json card chain (enough for the unlock's escrow step and the Settings posture card; no password road).
 */

export const U = "11111111-1111-4111-8111-111111111111";
export const EMAIL = "alice@example.com";
export const HEX = "ab".repeat(32);

/** Every shape: name and the whole `recovery` value as raw compact JSON, ASCII only. */
export const SHAPES: [string, string][] = [
  ["a posture of a newer build", `{"posture":"org","fp":"${HEX}","at":5}`],
  ["operator without fp", `{"posture":"operator","at":5}`],
  ["operator with an fp of 63 hex", `{"posture":"operator","fp":"${"a".repeat(63)}","at":5}`],
  ["operator with an fp that is not hex", `{"posture":"operator","fp":"xyz","at":5}`],
  ["private without at", `{"posture":"private","fp":"none"}`],
  ["private with at as text", `{"posture":"private","fp":"none","at":"5"}`],
  ["a text", `"org"`],
  ["an array", `[1,2]`],
  ["a number", `7`],
  ["a newer posture with extra fields", `{"posture":"org","fp":"none","at":5,"org":{"id":"x","n":1.50},"note":true}`],
];

/** The object shapes that carry an int `at`, with that `at`. */
export const withAt = (at: number): [string, string][] => [
  ["a posture of a newer build", `{"posture":"org","fp":"${HEX}","at":${at}}`],
  ["operator without fp", `{"posture":"operator","at":${at}}`],
  ["operator with an fp that is not hex", `{"posture":"operator","fp":"xyz","at":${at}}`],
  ["a newer posture with extra fields", `{"posture":"org","fp":"none","at":${at},"org":{"id":"x","n":1.50},"note":true}`],
];

export const EMPTY_MAPS = `"contacts":{},"contactTombstones":{},"vaults":{},"accepted":{}`;

/** A v2 document of [U] as text: all four maps, then the recovery value [raw] as given (none when null), then [tail]. */
export function docText(raw: string | null, seq = 1, maps = EMPTY_MAPS, tail = ""): string {
  return `{"v":2,"userId":"${U}","seq":${seq},${maps}` + (raw === null ? "" : `,"recovery":${raw}`) + tail + "}";
}

/** How many `"recovery":` keys [text] holds. No shape above holds that substring inside itself. */
export const recoveryKeys = (text: string): number => text.split(`"recovery":`).length - 1;

/** The sealed length of a document whose compact text is [text] (ASCII), as accountdoc's sealedChars counts it. */
export const sealedCharsOf = (text: string): number => Math.floor(((text.length + 42) * 4 + 2) / 3);

export const sealText = (uvk: Uint8Array, text: string): string => toB64(seal(uvk, utf8(text), adAccountState(U)));
export const openText = (uvk: Uint8Array, sealed: string | null): string => (sealed === null ? "" : openAccountBlob(uvk, U, sealed) ?? "");

/** A server that keeps the sealed account state, with compare-and-set, and counts its writes. */
export class StateServer {
  sealedState: string | null = null;
  seq = 0;
  puts = 0;
  async accountState(): Promise<AccountStateResponseV2> {
    return { sealedState: this.sealedState, seq: this.seq };
  }
  async putAccountState(sealedState: string, baseSeq: number): Promise<AccountStateResponseV2> {
    this.puts++;
    if (baseSeq !== this.seq) throw new Error("stale");
    this.sealedState = sealedState;
    this.seq++;
    return { sealedState, seq: this.seq };
  }
}

const rec = vector("recovery.json");

/**
 * The wire of a signed-in session over [StateServer]: the card chain `rotated-once` with its A-to-B rotation and key B
 * served, every call logged. The password roads are not served: these tests never take one.
 */
export class SessionWire extends StateServer {
  calls: string[] = [];
  cards: string[] = rec.cardChains["rotated-once"].frames as string[];
  rotations: string[] = [rec.rotationFrames["A-to-B"] as string];
  /** Null: key B's two-key text (`<x25519>.<mlkem>`), as the server serves it; a test may set another. */
  pubkey: string | null = null;
  override async accountState(): Promise<AccountStateResponseV2> {
    this.calls.push("accountState");
    return super.accountState();
  }
  override async putAccountState(sealedState: string, baseSeq: number): Promise<AccountStateResponseV2> {
    this.calls.push("putAccountState");
    return super.putAccountState(sealedState, baseSeq);
  }
  async instance() {
    this.calls.push("instance");
    return { cards: this.cards, rotations: this.rotations };
  }
  async recoveryPubkey() {
    this.calls.push("recoveryPubkey");
    return this.pubkey ?? (await twoKeyRecovery(["rotated-once"])).keys.recoveryB.keyText;
  }
  async putRecovery(_req: AccountRecoveryPut): Promise<AccountStateResponseV2> {
    this.calls.push("putRecovery");
    throw new Error("not in these tests");
  }
  async putEscrowSelf(_req: EscrowSelfPut): Promise<void> {
    this.calls.push("putEscrowSelf");
  }
  async recoveryRequests() {
    return { rows: [], unreadable: 0 };
  }
}

/** The origin the vector's cards name (sodium must be up). */
export const vectorOrigin = (wire: SessionWire): string => verifyCardChain(wire.cards.map((f) => fromB64Canonical(f)!)).cards[0]!.fields.origin;

/** A session for [U] whose browser [storage] pinned the vector's card chain through its Trust Gate. */
export async function pinnedSession(wire: SessionWire, storage: KeyValue): Promise<{ s: SettingsSession; origin: string }> {
  const origin = vectorOrigin(wire);
  const pins = new PinStore(storage, async () => ({ cards: wire.cards, rotations: wire.rotations }), null);
  const g = await pins.begin(origin);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  pins.confirmTrustGate(g.ticket);
  const s = { wire, pins, origin, account: EMAIL, opened: { userId: U } } as unknown as SettingsSession;
  return { s, origin };
}
