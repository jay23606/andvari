import { createHash } from "node:crypto";
import type { Json } from "../api/decode";
import { memoryStorage } from "../api/devicesecret";
import { type AccountKeysV2, decodeAccountKeys, decodeSession, type NewDevice, type PreloginResponseV2, type SessionResponseV2 } from "../api/wire";
import { b64, frame, honestGenesisB64, INSTANCE, PERSONAL_VAULT, q, type RigAccount, USER } from "../crypto/accountf3rig.testkit";
import { adIdkey, adUvk, adVkPersonal } from "../crypto/ad";
import { toB64 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { DEFAULT_KDF_PARAMS, masterKey, wrapKey } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import type { OnboardWire } from "./onboardflow";
import { PinStore } from "./pinstore";

/*
 * Support for the web vault's tests of which refusal comes first for the operator account whose genesis is version 2
 * and that has taken no identity step. It names no API that does not exist today.
 *
 * - The accounts are f3.json's two seed rows (`f3Accounts`); genesis frames and instance cards are written byte for byte
 *   here and signed with tweetnacl from the accounts' own seeds, never by the product's signers.
 * - The fake wire answers a sign-in with the role it is given and the keys it is given, decoded by the product's
 *   `decodeSession` and `decodeAccountKeys` exactly as the web decodes a server's answer.
 *
 * These tests pin required behaviour; change one only with a written review.
 */

export const FIRST_ORIGIN = "https://vault.example.org";
export const FIRST_EMAIL = "alice@example.com";
export const FIRST_PASSWORD = "correct horse battery staple";

const CARD_PURPOSE = 0x04;
const CARD_ISSUED_AT = 1763164800000;

const sha256Hex = (b: Uint8Array): string => createHash("sha256").update(b).digest("hex");
const utf8 = (s: string): Uint8Array => new TextEncoder().encode(s);

/** The wrap key of [FIRST_PASSWORD] at [salt], by the product's own derivation (made once per file: it is slow). */
export async function firstWrapKey(salt: Uint8Array): Promise<Uint8Array> {
  const mk = masterKey(FIRST_PASSWORD, salt, DEFAULT_KDF_PARAMS);
  try {
    return await wrapKey(mk);
  } finally {
    mk.fill(0);
  }
}

/**
 * [a]'s account keys (account [USER]) as a server serves them, as JSON, with [a]'s honest version-2 genesis and no step:
 * a fresh UVK wrapped under [wk] (the password's wrap key at [salt]), the identity seed sealed under it, a personal wrap.
 */
export function v2KeysJson(a: RigAccount, salt: Uint8Array, wk: Uint8Array): { [k: string]: Json } {
  const uvk = randomBytes(32);
  const vk = randomBytes(32);
  try {
    return {
      kdfSalt: toB64(salt),
      kdfParams: { ...DEFAULT_KDF_PARAMS },
      wrappedUvk: toB64(seal(wk, uvk, adUvk(USER))),
      encryptedIdentitySeed: toB64(seal(uvk, a.seed.slice(), adIdkey(USER))),
      identityPub: a.identityB64,
      recoveryConfirmed: true,
      personalWrap: { vaultId: PERSONAL_VAULT, wrappedVk: toB64(seal(uvk, vk, adVkPersonal(PERSONAL_VAULT, USER))) },
      genesis: honestGenesisB64(a, 2),
    };
  } finally {
    uvk.fill(0);
    vk.fill(0);
  }
}

/** Instance card [seq] at [FIRST_ORIGIN] (instance [INSTANCE]) naming [operatorId] with [operator]'s Ed25519 key, signed by [signer]. */
export function firstCard(signer: RigAccount, seq: number, prev: Uint8Array | null, operator: RigAccount, operatorId: string): Uint8Array {
  const st =
    `{"v":2,"purpose":"instance-card","instanceId":${q(INSTANCE)},"seq":${seq},"prev":${q(prev === null ? "0".repeat(64) : sha256Hex(prev))},` +
    `"origin":${q(FIRST_ORIGIN)},"name":${q(b64(utf8("Home Vault")))},"kind":"private","operator":${q(operatorId)},` +
    `"operatorSignKey":${q(b64(operator.signPub))},"recoveryFp":"none","issuedAt":${CARD_ISSUED_AT + seq * 1000}}`;
  return frame(signer, st, CARD_PURPOSE);
}

/** A pin store whose server serves [cards] (as the list is at each read), pinned through the Trust Gate at the cards served now. */
export async function firstPinnedTo(cards: Uint8Array[]): Promise<PinStore> {
  const pins = new PinStore(memoryStorage(), async () => ({ cards: cards.map(b64), rotations: [] }), null);
  const g = await pins.begin(FIRST_ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
  pins.confirmTrustGate(g.ticket);
  return pins;
}

/** A server answering account [USER]'s sign-in with [role] and [keys], and serving the same keys; every answer through the web's own decoder. */
export class FirstWire implements OnboardWire {
  constructor(
    private readonly keys: { [k: string]: Json },
    private readonly role: "operator" | "member",
  ) {}

  newDevice(name: string): NewDevice {
    return { platform: "web", name, deviceSecret: "A".repeat(43) };
  }

  async prelogin(): Promise<PreloginResponseV2> {
    return { kdfSalt: this.keys.kdfSalt as string, kdfParams: { ...DEFAULT_KDF_PARAMS }, nonce: toB64(randomBytes(32)), expiresAt: 4_102_444_800_000 };
  }

  async signedLogin(): Promise<SessionResponseV2> {
    return decodeSession("auth/login", {
      userId: USER, deviceId: "d0000000-0000-4000-8000-000000000001", accessToken: toB64(randomBytes(32)), refreshToken: toB64(randomBytes(32)),
      accountKeys: this.keys, role: this.role, totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId: null,
    });
  }

  async accountKeys(): Promise<AccountKeysV2> {
    return decodeAccountKeys(this.keys);
  }

  async signupStart(): Promise<void> {
    throw new Error("test: no sign-up here");
  }

  async signupVerify(): Promise<never> {
    throw new Error("test: no sign-up here");
  }

  async register(): Promise<never> {
    throw new Error("test: no registration here");
  }
}
