import type { AccountKeysV2, EscrowUpload, RegisterRequestV2, SessionResponseV2 } from "../api/wire";
import type { Replaces, SessionInstalled, WireApi } from "../api/wireclient";
import { adIdkey, adUvk, adVaultMeta, adVk, adVkPersonal } from "../crypto/ad";
import { selfCheck } from "../crypto/authproof";
import { fromB64, toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { sealUvkV3 } from "../crypto/escrow";
import { authSignKeypair, type KdfParams, masterKey, wrapKey as deriveWrapKey } from "../crypto/keys";
import { checkedSignPubB64, generate as generateMemberRecovery } from "../crypto/member-recovery";
import { boxKeypairFromSeed, randomBytes, signKeypairFromSeed } from "../crypto/provider";
import { RecoveryKeys, recoveryFingerprint } from "../crypto/recoverykeys";
import { initSodium } from "../crypto/sodium";
import { AccountKem } from "../crypto/identityf3";
import { kemKeyOf, signGenesis } from "../crypto/trust/genesis";
import { emailNorm } from "../crypto/trust/grammar";
import { Account } from "../vault/account";
import { openAccount } from "../vault/accountopen";

/**
 * A test account made the way the web registers one today: the body is built from the live registration pieces (a
 * public sign-in key and the kit's public sign key, never a key of the old sign-in form) at the cost the test names,
 * and the session opens through the
 * live account-open checks, as after a registration's answer. Nothing here is a product path.
 */

/** The instance every test account's genesis names, unless a test names its own. */
export const TEST_INSTANCE_ID = "00000000-0000-4000-8000-0000000000aa";

export interface SignedEnrolled {
  readonly request: RegisterRequestV2;
  readonly account: Account;
  /** The kit secret the registration made; the test owns it. */
  readonly recoverySecret: Uint8Array;
  /** The account keys a server answers for this registration. */
  readonly keys: AccountKeysV2;
}

/** A prelogin nonce of the 32 bytes a proof takes (32 bytes of 7), for a stand-in server that hands out none of its own. */
export const TEST_NONCE = "BwcH".repeat(10) + "Bwc";

/** The canonical origin a test sign-in is proved for. */
export const TEST_ORIGIN = "https://vault.example.org";

/**
 * Sign in on the live road (the signed login) through [wire], for a stand-in server that checks no proof: a fresh
 * sign-in key signs the body over [opts.nonce]. The options are the live call's own; the key is zeroed by the call.
 */
export async function signedLoginAs(
  wire: WireApi,
  email: string,
  deviceName: string,
  opts: { totp?: string; installed?: SessionInstalled; replaces?: Replaces | null; nonce?: string | null; origin?: string } = {},
): Promise<SessionResponseV2> {
  await initSodium();
  const signSecret = (await authSignKeypair(randomBytes(32))).privateKey;
  const nonce = opts.nonce === undefined ? TEST_NONCE : opts.nonce;
  return wire.signedLogin(email, nonce, signSecret, opts.origin ?? TEST_ORIGIN, deviceName, opts.totp, opts.installed, opts.replaces ?? null);
}

/** The keys a server answers for [request] at its registration. */
export function keysOf(request: RegisterRequestV2): AccountKeysV2 {
  return {
    kdfSalt: request.kdfSalt,
    kdfParams: request.kdfParams,
    wrappedUvk: request.wrappedUvk,
    encryptedIdentitySeed: request.encryptedIdentitySeed,
    identityPub: request.identityPub,
    recoveryConfirmed: false,
    personalWrap: request.personalWrap,
    genesis: request.genesis,
  };
}

/** The operator copy [request] carries; throws for a private registration. */
export function escrowOf(request: RegisterRequestV2): EscrowUpload {
  if (request.recovery.posture !== "operator") throw new Error("this registration carries no operator copy");
  return request.recovery.escrow;
}

/**
 * A test org recovery key: the X25519 key and the ML-KEM-768 key from one random seed, and the fingerprint over both
 * (spec 04 section 3), the three things {@link signedEnroll} needs for an operator copy. Test-only.
 */
export async function testOperatorKey(): Promise<{ readonly publicKey: Uint8Array; readonly ek: Uint8Array; readonly fp: string }> {
  const seed = randomBytes(32);
  const publicKey = boxKeypairFromSeed(seed).publicKey;
  const ek = (await RecoveryKeys.kemFromSeed(seed)).publicKey;
  return { publicKey, ek, fp: recoveryFingerprint(publicKey, ek) };
}

/**
 * Register a test account on the live road and open its session. [inviteToken] travels as the sign-up ticket; an org
 * recovery key with its fingerprint makes an operator copy, as the old enrolment sealed an escrow.
 */
export async function signedEnroll(params: {
  inviteToken?: string;
  email: string;
  displayName: string;
  password: string;
  kdfParams: KdfParams;
  recoveryPublicKey?: Uint8Array | null;
  recoveryFingerprint?: string | null;
  /** The org recovery ML-KEM key (1,184 bytes): an operator copy needs it with [recoveryPublicKey]; the fingerprint covers both. */
  recoveryEk?: Uint8Array | null;
  installId?: string;
  instanceId?: string;
}): Promise<SignedEnrolled> {
  const instanceId = params.instanceId ?? TEST_INSTANCE_ID;
  const pub = params.recoveryPublicKey ?? null;
  if (pub !== null && (params.recoveryFingerprint == null || params.recoveryEk == null)) throw new Error("an operator copy needs its fingerprint and its ML-KEM key");
  const reg = await testRegistration({
    email: params.email,
    displayName: params.displayName,
    password: params.password,
    kdfParams: params.kdfParams,
    signupTicket: params.inviteToken ?? "test-ticket",
    instanceId,
    deviceSecret: toB64(randomBytes(32)),
    nowMs: Date.now(),
    operatorEscrow: pub !== null ? { recoveryPub: pub, recoveryEk: params.recoveryEk!, fp: params.recoveryFingerprint! } : null,
  });
  const keys = keysOf(reg.request);
  const opened = await openAccount(reg.userId, reg.uvk, keys, instanceId, fromB64(reg.request.identityPub), () => false);
  if (opened.kind !== "opened") throw new Error(`the test account did not open: ${opened.kind}`);
  const account = Account.fromOpened(opened.account, { kdfSalt: keys.kdfSalt, kdfParams: keys.kdfParams, wrappedUvk: keys.wrappedUvk });
  return { request: reg.request, account, recoverySecret: reg.recoverySecret, keys };
}

/**
 * The registration body the live builder makes, from the same pieces in the same order (the master key split into
 * the sign-in key and the wrap key, the self-checks, the signed genesis, the kit and the operator copy), but derived
 * at the cost the test names: the live builder refuses a cost below the client fence, and tests derive at a small
 * cost so they stay quick. Test-only; no product code calls it. Exported for signedaccount.testkit.live.test.ts, which
 * holds it to the live builder's body at the floor cost.
 */
export async function testRegistration(params: {
  email: string;
  displayName: string;
  password: string;
  kdfParams: KdfParams;
  signupTicket: string;
  instanceId: string;
  deviceSecret: string;
  nowMs: number;
  operatorEscrow: { readonly recoveryPub: Uint8Array; readonly recoveryEk: Uint8Array; readonly fp: string } | null;
}): Promise<{ request: RegisterRequestV2; userId: string; uvk: Uint8Array; recoverySecret: Uint8Array }> {
  const norm = emailNorm(params.email);
  if (norm === null) throw new Error("invalid_email");
  const userId = uuidv4();
  const personalVaultId = uuidv4();
  const kdfSalt = randomBytes(16);
  const mk = masterKey(params.password, kdfSalt, params.kdfParams);
  let authPub: string;
  let wrapKey: Uint8Array;
  try {
    const sign = await authSignKeypair(mk);
    try {
      if (!selfCheck(sign)) throw new Error("the test sign-in key failed its self-check");
      authPub = toB64(sign.publicKey);
    } finally {
      sign.privateKey.fill(0);
    }
    wrapKey = await deriveWrapKey(mk);
  } finally {
    mk.fill(0);
  }
  const uvk = randomBytes(32);
  const seed = randomBytes(32);
  const vk = randomBytes(32);
  let signingSecret: Uint8Array | null = null;
  try {
    const identity = boxKeypairFromSeed(seed);
    const signing = signKeypairFromSeed(seed);
    signingSecret = signing.privateKey;
    identity.privateKey.fill(0);
    // Spec 01 §5.6: the account's ML-KEM key from its seed, named in the genesis, as the live builder does.
    const kem = await AccountKem.fromIdentitySeed(seed);
    kem.privateKey.fill(0);
    const genesis = signGenesis(signing, {
      userId,
      identityKey: toB64(identity.publicKey),
      kemKey: kemKeyOf(kem.publicKey),
      instanceId: params.instanceId,
      personalVaultId,
      createdAt: params.nowMs,
    });
    const recovery = await generateMemberRecovery(userId, uvk);
    const recoverySignPub = await checkedSignPubB64(recovery.recoverySecret);
    if (recoverySignPub === null) throw new Error("the test kit sign key failed its self-check");
    let escrow: EscrowUpload | null = null;
    if (params.operatorEscrow !== null) {
      const sealed = await sealUvkV3({
        recoveryPub: params.operatorEscrow.recoveryPub,
        recoveryEk: params.operatorEscrow.recoveryEk,
        verifiedRecoveryFp: params.operatorEscrow.fp,
        userId,
        emailNorm: norm,
        identityPub: identity.publicKey,
        signer: signing,
        uvk,
        issuedAt: params.nowMs,
      });
      escrow = { sealed: toB64(sealed), fingerprint: params.operatorEscrow.fp };
    }
    const request: RegisterRequestV2 = {
      auth: { signupTicket: params.signupTicket },
      email: params.email,
      displayName: params.displayName,
      userId,
      kdfSalt: toB64(kdfSalt),
      kdfParams: params.kdfParams,
      authPub,
      wrappedUvk: toB64(seal(wrapKey, uvk, adUvk(userId))),
      identityPub: toB64(identity.publicKey),
      encryptedIdentitySeed: toB64(seal(uvk, seed, adIdkey(userId))),
      genesis: toB64(genesis),
      personalVault: {
        vaultId: personalVaultId,
        wrappedVk: toB64(seal(uvk, vk, adVk(personalVaultId, userId))),
        metaBlob: toB64(seal(vk, utf8(JSON.stringify({ name: "Personal" })), adVaultMeta(personalVaultId))),
      },
      personalWrap: { vaultId: personalVaultId, wrappedVk: toB64(seal(uvk, vk, adVkPersonal(personalVaultId, userId))) },
      memberRecovery: { recoveryWrappedUvk: recovery.recoveryWrappedUvk, recoverySignPub },
      recovery: escrow ? { posture: "operator", escrow } : { posture: "private" },
      ageConfirmed: true,
      device: { platform: "web", name: "test browser", deviceSecret: params.deviceSecret },
    };
    return { request, userId, uvk, recoverySecret: recovery.recoverySecret };
  } finally {
    signingSecret?.fill(0);
    wrapKey.fill(0);
    seed.fill(0);
    vk.fill(0);
  }
}

function uuidv4(): string {
  const b = randomBytes(16);
  b[6] = (b[6]! & 0x0f) | 0x40;
  b[8] = (b[8]! & 0x3f) | 0x80;
  const h = [...b].map((x) => x.toString(16).padStart(2, "0")).join("");
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}
