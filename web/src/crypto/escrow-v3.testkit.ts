import { fromB64 } from "./bytes";
import { boxKeypairFromSeed, type KeyPairBytes } from "./provider";
import { HybridSeal } from "./hybridseal";
import { Sealed } from "./sealed";
import { parseFrame, parseStatement } from "./signedstatement";

/**
 * Tests only: the statement version and the address a sealed recovery copy names, opened with [recovery] (spec 04 §3).
 * The signature is not checked here; the escrow opener's own tests do that.
 */
export function copyOf(sealedB64: string, recovery: KeyPairBytes): { v: number; email: string | null } {
  // A copy names its algorithm in its first byte (spec 01 §6.7): only id 0x01 opens.
  const frame = Sealed.open(recovery.publicKey, recovery.privateKey, fromB64(sealedB64));
  const f = parseFrame(frame);
  const st = parseStatement(f.purposeCode, f.statement) as unknown as { email: string | null };
  const text = new TextDecoder().decode(f.statement);
  return { v: Number(/^\{"v":(\d+)/.exec(text)![1]), email: st.email };
}

/** [copyOf] with whichever of the vector recovery keys (seeds as base64url) opens the copy. */
export function copyOfAny(sealedB64: string, seedsB64: readonly string[]): { v: number; email: string | null } {
  for (const s of seedsB64) {
    try {
      return copyOf(sealedB64, boxKeypairFromSeed(fromB64(s)));
    } catch {
      /* not this key */
    }
  }
  throw new Error("no recovery key opens this copy");
}

/**
 * Tests only: [copyOf] for a copy of today's form (id 0x02, the hybrid seal, purpose `recovery-copy`), opened with the
 * recovery X25519 pair [recovery] and its ML-KEM pair [kem] (from the same seed, RecoveryKeys.kemFromSeed).
 */
export async function copyOfHybrid(sealedB64: string, recovery: KeyPairBytes, kem: KeyPairBytes): Promise<{ v: number; email: string | null }> {
  const frame = await HybridSeal.open("recovery-copy", recovery.privateKey, recovery.publicKey, kem.privateKey, kem.publicKey, fromB64(sealedB64));
  const f = parseFrame(frame);
  const st = parseStatement(f.purposeCode, f.statement) as unknown as { email: string | null };
  const text = new TextDecoder().decode(f.statement);
  return { v: Number(/^\{"v":(\d+)/.exec(text)![1]), email: st.email };
}
