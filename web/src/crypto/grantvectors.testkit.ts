import { createHash } from "node:crypto";
import { readVector } from "./pqrows.testkit";

/*
 * THE WEB SEAM of the grant vectors: the one web file that names the grant vector file before it exists, and its
 * loader. The file is the one core's grant tests read; the web grades its rows at the level of the hybrid seal, through
 * the web's own seal test seam (`pqseam.testkit.ts`). Whoever builds the grants change aligns the RIGHT-HAND SIDE of
 * the placeholder with core's seam and changes nothing else.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

/** PLACEHOLDER (the grant vector file): the path under spec/test-vectors/, the same one core's seam names. */
export const GRANT_VECTOR_FILE = "next/sharedgrant-hybrid.json";

/** Unpadded base64url, canonical only (it must encode back to itself); anything else is a broken vector. */
export function b64u(s: string): Uint8Array {
  if (!/^[A-Za-z0-9_-]*$/.test(s)) throw new Error(`not base64url: ${s.slice(0, 40)}`);
  const out = new Uint8Array(Buffer.from(s, "base64url"));
  if (Buffer.from(out).toString("base64url") !== s) throw new Error(`not canonical base64url: ${s.slice(0, 40)}`);
  return out;
}

export interface GrantSeal {
  purpose: string;
  x25519: string;
  mlkem: string;
  ekB64?: string;
  ephPrivB64: string;
  mB64: string;
  plaintextB64: string;
}

export interface GrantChange {
  from: string;
  how: "flip" | "truncate" | "append" | "set-id" | "empty";
  at?: number;
  bit?: number;
  length?: number;
  bytesB64?: string;
  id?: number;
}

export interface GrantSealInput {
  memberKeyB64: string;
  ekSha256Hex: string;
  anchorEkSha256Hex: string;
  expect: string;
}

export interface GrantCase {
  name: string;
  why: string;
  me: string;
  form: "hybrid" | "old" | "other";
  kind: string;
  sealedB64: string;
  sealOpens?: boolean;
  seal?: GrantSeal;
  changed?: GrantChange;
  sealInput?: GrantSealInput;
  expect: { verdict: string };
}

export interface GrantAccount {
  userId: string;
  seedB64: string;
  identityPubB64: string;
  signPubB64: string;
  ekSha256Hex: string;
}

export interface GrantFile {
  accounts: Record<string, GrantAccount>;
  cases: GrantCase[];
  [section: string]: unknown;
}

export const grantFile = (): GrantFile => readVector(GRANT_VECTOR_FILE) as GrantFile;

/** libsodium's crypto_box_seed_keypair secret: the first 32 bytes of SHA-512(seed) (Node's own SHA-512). */
export function boxSecretFromSeed(seed: Uint8Array): Uint8Array {
  return new Uint8Array(createHash("sha512").update(seed).digest()).subarray(0, 32);
}
