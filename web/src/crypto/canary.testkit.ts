import { ctEquals, fromB64, fromUtf8, toB64 } from "./bytes";
import type { EscrowPayload } from "./escrow";
import { type KeyPairBytes, sha256 } from "./provider";
import { Sealed } from "./sealed";
import { CryptoError } from "./sodium";

/**
 * The canary (spec 04 §4): the fixed blob that proves a recovery sheet opens what is sealed to its key. It keeps its own
 * older form, the X25519 sealed box to the X25519 part alone: it belongs to no member and holds no account's key. It is
 * kept apart from the recovery copy, which is sealed to both parts with the hybrid seal; mirrors core Canary.kt.
 *
 * Test code: the offline recovery tool opens canaries, the web vault never does. The web's tests use this opener to
 * grade the canary vector and its nesting cases.
 */
export const KEY_TYPE_CANARY = "canary";
export const CANARY_USER_ID = "00000000-0000-0000-0000-000000000000";
export const CANARY_KEY: Uint8Array = new Uint8Array(32).fill(0x5a);

/** Open the fixed canary blob (spec 04 §4): a canary belongs to no member, so it has its own opener. */
export async function openCanary(recoveryKeypair: KeyPairBytes, sealed: Uint8Array): Promise<void> {
  const raw = fromUtf8(Sealed.open(recoveryKeypair.publicKey, recoveryKeypair.privateKey, sealed));
  let payload: EscrowPayload;
  try {
    payload = JSON.parse(raw) as EscrowPayload;
  } catch (e) {
    throw new CryptoError("canary payload is not JSON", { cause: e });
  }
  if (payload.v !== 1 || payload.keyType !== KEY_TYPE_CANARY || payload.userId !== CANARY_USER_ID) throw new CryptoError("not the canary blob");
  const key = fromB64(payload.key);
  if (!ctEquals(key, CANARY_KEY) || toB64(await sha256(key)) !== payload.sha256) throw new CryptoError("canary payload mismatch");
}
