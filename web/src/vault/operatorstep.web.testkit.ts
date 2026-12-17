import { createHash } from "node:crypto";
import type { Json } from "../api/decode";
import { memoryStorage } from "../api/devicesecret";
import { type AccountKeysV2, decodeAccountKeys, decodeSession, type NewDevice, type PreloginResponseV2, type SessionResponseV2 } from "../api/wire";
import { type RigAccount, INSTANCE, PERSONAL_VAULT, USER, b64, frame, honestGenesisB64, q } from "../crypto/accountf3rig.testkit";
import { adIdkey, adUvk, adVkPersonal } from "../crypto/ad";
import { toB64 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { DEFAULT_KDF_PARAMS, masterKey, wrapKey } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import type { WebContext } from "../ui/opensession";
import type { OnboardWire } from "./onboardflow";
import { PinStore } from "./pinstore";

/*
 * Support for the web vault's tests of the operator account once the identity step exists. It names no API of the change:
 * every name here exists today, and the step reaches the web as a server serves it (the field `identityStep`, the
 * specification's name, beside the account keys), through the web's own decoders.
 *
 * - The accounts are f3.json's two seed rows (`f3Accounts`); genesis frames, steps and instance cards are written byte
 *   for byte here and signed with tweetnacl from the accounts' own seeds, never by the product's signers.
 * - The fake wire answers a sign-in with the role it is given and the keys it is given, decoded by the product's
 *   `decodeSession` and `decodeAccountKeys` exactly as the web decodes a server's answer.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

export const ORIGIN = "https://vault.example.org";
export const EMAIL = "alice@example.com";
export const PASSWORD = "correct horse battery staple";

const CARD_PURPOSE = 0x04;
/** The identity step's purpose code (spec 01 section 5.1, the purpose table). */
const STEP_PURPOSE = 0x0b;
const STEP_ISSUED_AT = 1763165000000;
const CARD_ISSUED_AT = 1763164800000;

/** The genesis forms the operator account can have once the step exists. */
export type Form = "version 2, no step" | "version 2 with its step" | "version 3";
export const FORMS: readonly Form[] = ["version 2, no step", "version 2 with its step", "version 3"];

const sha256Hex = (b: Uint8Array): string => createHash("sha256").update(b).digest("hex");
const utf8 = (s: string): Uint8Array => new TextEncoder().encode(s);

/** [a]'s honest identity step over the genesis [genesisB64] (the version-3 template of spec 01 section 5.1), signed by its own key. */
export function stepB64(a: RigAccount, genesisB64: string, userId = USER): string {
  const genesisHash = sha256Hex(new Uint8Array(Buffer.from(genesisB64, "base64url")));
  const st =
    `{"v":3,"purpose":"identity-step","userId":${q(userId)},"identityKey":${q(a.identityB64)},"kemKey":${q(a.kemKey)},` +
    `"pqSig":"none","genesisHash":${q(genesisHash)},"issuedAt":${STEP_ISSUED_AT}}`;
  return b64(frame(a, st, STEP_PURPOSE));
}

/** The genesis [a]'s account is served with in [form], and its step beside it when [form] has one. */
export function servedForm(a: RigAccount, form: Form): { readonly genesis: string; readonly identityStep: string | null } {
  if (form === "version 3") return { genesis: honestGenesisB64(a, 3), identityStep: null };
  const genesis = honestGenesisB64(a, 2);
  return { genesis, identityStep: form === "version 2 with its step" ? stepB64(a, genesis) : null };
}

/** The wrap key of [PASSWORD] at [salt], by the product's own derivation (made once per file: it is slow). */
export async function wrapKeyOf(salt: Uint8Array): Promise<Uint8Array> {
  const mk = masterKey(PASSWORD, salt, DEFAULT_KDF_PARAMS);
  try {
    return await wrapKey(mk);
  } finally {
    mk.fill(0);
  }
}

/**
 * [a]'s account keys (account [USER]) as a server serves them once the step exists, as JSON: the UVK [uvk] wrapped under
 * [wk] (the password's wrap key at [salt]), the identity seed sealed under the UVK, a personal wrap, and the genesis in
 * [form] with the step beside it when [form] has one. [uvk] stays the caller's.
 */
export function keysJson(a: RigAccount, form: Form, salt: Uint8Array, wk: Uint8Array, uvk: Uint8Array = randomBytes(32)): { [k: string]: Json } {
  const vk = randomBytes(32);
  try {
    const { genesis, identityStep } = servedForm(a, form);
    const keys: { [k: string]: Json } = {
      kdfSalt: toB64(salt),
      kdfParams: { ...DEFAULT_KDF_PARAMS },
      wrappedUvk: toB64(seal(wk, uvk, adUvk(USER))),
      encryptedIdentitySeed: toB64(seal(uvk, a.seed.slice(), adIdkey(USER))),
      identityPub: a.identityB64,
      recoveryConfirmed: true,
      personalWrap: { vaultId: PERSONAL_VAULT, wrappedVk: toB64(seal(uvk, vk, adVkPersonal(PERSONAL_VAULT, USER))) },
      genesis,
    };
    if (identityStep !== null) keys.identityStep = identityStep;
    return keys;
  } finally {
    vk.fill(0);
  }
}

/** Instance card [seq] at [ORIGIN] (instance [INSTANCE]) naming [operatorId] with [operator]'s Ed25519 key, signed by [signer]. */
export function card(signer: RigAccount, seq: number, prev: Uint8Array | null, operator: RigAccount, operatorId: string): Uint8Array {
  const st =
    `{"v":2,"purpose":"instance-card","instanceId":${q(INSTANCE)},"seq":${seq},"prev":${q(prev === null ? "0".repeat(64) : sha256Hex(prev))},` +
    `"origin":${q(ORIGIN)},"name":${q(b64(utf8("Home Vault")))},"kind":"private","operator":${q(operatorId)},` +
    `"operatorSignKey":${q(b64(operator.signPub))},"recoveryFp":"none","issuedAt":${CARD_ISSUED_AT + seq * 1000}}`;
  return frame(signer, st, CARD_PURPOSE);
}

/**
 * A pin store whose server serves [cards] (the test may push more: the next refresh reads the list as it is then), pinned
 * through the Trust Gate at the cards served now.
 */
export async function pinnedTo(cards: Uint8Array[]): Promise<PinStore> {
  const pins = new PinStore(memoryStorage(), async () => ({ cards: cards.map(b64), rotations: [] }), null);
  const g = await pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(`test: the Trust Gate, not ${g.kind}`);
  pins.confirmTrustGate(g.ticket);
  return pins;
}

/**
 * A server answering account [USER]'s sign-in with [role] and the keys [keys] gives (the same keys for every answer), and
 * serving the same keys at `GET /account/keys`. Every answer goes through the web's own decoder. [sent] names each call.
 */
export class OperatorWire implements OnboardWire {
  readonly sent: string[] = [];

  constructor(
    private readonly keys: { [k: string]: Json },
    private readonly role: "operator" | "member",
  ) {}

  newDevice(name: string): NewDevice {
    return { platform: "web", name, deviceSecret: "A".repeat(43) };
  }

  async prelogin(): Promise<PreloginResponseV2> {
    this.sent.push("prelogin");
    return { kdfSalt: this.keys.kdfSalt as string, kdfParams: { ...DEFAULT_KDF_PARAMS }, nonce: toB64(randomBytes(32)), expiresAt: 4_102_444_800_000 } as PreloginResponseV2;
  }

  async signedLogin(): Promise<SessionResponseV2> {
    this.sent.push("login");
    return decodeSession("auth/login", {
      userId: USER, deviceId: "d0000000-0000-4000-8000-000000000001", accessToken: toB64(randomBytes(32)), refreshToken: toB64(randomBytes(32)),
      accountKeys: this.keys, role: this.role, totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId: null,
    });
  }

  async accountKeys(): Promise<AccountKeysV2> {
    this.sent.push("account/keys");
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

/**
 * A web context for the vault's entry in which nothing past the operator check may be reached: any use of its client,
 * wire or storage throws, so an entry that returns or throws anything but the operator refusal kept or sent something.
 */
export function trapContext(pins: PinStore): WebContext {
  const trap = new Proxy({}, {
    get: () => {
      throw new Error("reached past the operator check");
    },
  });
  return { client: trap, wire: trap, storage: trap, origin: ORIGIN, pins } as unknown as WebContext;
}
