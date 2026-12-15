import type { KeyPairBytes } from "../provider";
import { encodeStatement } from "./codec";
import { signFrame } from "./frame";

/**
 * TEST-ONLY signers for the two statements a web test needs to stand up an operator's instance: an instance card (0x04,
 * version 2) and a version-3 recovery-key rotation (0x08, spec 04 section 5). The web client signs neither
 * (instancecard.ts: "the web client never signs an instance card"); these exist so a test can serve a card chain that
 * names a two-key recovery fingerprint. They live in crypto/trust because `signFrame` stays inside this directory
 * (trust-surface.test.ts); each builds one purpose's statement with the product encoder, so the statement always parses
 * back. Nothing in the product imports this file.
 */

/** One card's statement text, every field as the card names it (`name` is the base64url name text, `recoveryFp` hex64 or `none`). */
export interface TestCardStatement {
  readonly instanceId: string;
  readonly seq: number;
  readonly prev: string;
  readonly origin: string;
  readonly name: string;
  readonly kind: string;
  readonly operator: string;
  readonly operatorSignKey: string;
  readonly recoveryFp: string;
  readonly issuedAt: number;
}

/** The instance card `fields`, signed by `signer` (the operator key of the card before it; card 0: its own). */
export function signTestCard(signer: KeyPairBytes, f: TestCardStatement): Uint8Array {
  return signFrame(signer, "instance-card", encodeStatement("instance-card", {
    instanceId: f.instanceId, seq: String(f.seq), prev: f.prev, origin: f.origin, name: f.name, kind: f.kind,
    operator: f.operator, operatorSignKey: f.operatorSignKey, recoveryFp: f.recoveryFp, issuedAt: String(f.issuedAt),
  }));
}

/**
 * A version-3 rotation's statement, in the spec's field order: instanceId, fromFp, fromKem (hex SHA-256 of the outgoing
 * ML-KEM key), fromPqSig (`none`), toFp, issuedAt.
 */
export interface TestRotationV3 {
  readonly instanceId: string;
  readonly fromFp: string;
  readonly fromKem: string;
  readonly fromPqSig: string;
  readonly toFp: string;
  readonly issuedAt: number;
}

/** The version-3 rotation `r`, signed by the OUTGOING recovery key's Ed25519 key (`fromFp`'s seed). */
export function signTestRotationV3(signer: KeyPairBytes, r: TestRotationV3): Uint8Array {
  return signFrame(signer, "recovery-rotation", encodeStatement("recovery-rotation", {
    instanceId: r.instanceId, fromFp: r.fromFp, fromKem: r.fromKem, fromPqSig: r.fromPqSig, toFp: r.toFp, issuedAt: String(r.issuedAt),
  }, {}, 3));
}
