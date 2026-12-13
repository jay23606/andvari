import { readVector } from "./pqrows.testkit";

/*
 * THE WEB SEAM of the hybrid device-link vectors: the one web file that names the vector file before it exists, and its
 * loader. The file is the one core's device-link tests read. The web client runs and approves no device link (design
 * section 13), so it grades the file's rows only at the level of the hybrid seal under purpose `device-link-outer`, through
 * the web's own seal test seam (`pqseam.testkit.ts`), and the MAC and code rows from Node's own primitives. Whoever builds
 * the change aligns the RIGHT-HAND SIDE of the placeholder with core's seam and changes nothing else.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

/** PLACEHOLDER (the vector file): the path under spec/test-vectors/, the same one core's seam names. */
export const DEVICE_LINK_VECTOR_FILE = "next/devicelink-hybrid.json";

/** spec 01 section 6.8: the purpose a device link's outer is sealed under. */
export const OUTER_PURPOSE = "device-link-outer";

/** Unpadded base64url, canonical only (it must encode back to itself); anything else is a broken vector. */
export function b64u(s: string): Uint8Array {
  if (!/^[A-Za-z0-9_-]*$/.test(s)) throw new Error(`not base64url: ${s.slice(0, 40)}`);
  const out = new Uint8Array(Buffer.from(s, "base64url"));
  if (Buffer.from(out).toString("base64url") !== s) throw new Error(`not canonical base64url: ${s.slice(0, 40)}`);
  return out;
}

export interface LinkDevice {
  nSecB64: string;
  nPubB64: string;
  kemSeedB64: string;
  nKemB64: string;
  nKemHashHex: string;
}

export interface OuterSealSpec {
  purpose: string;
  x25519: string;
  mlkem: string;
  ephPrivB64: string;
  mB64: string;
  plaintextB64: string;
}

export interface OuterChange {
  from: string;
  how: "flip" | "truncate" | "append" | "set-id" | "empty";
  at?: number;
  bit?: number;
  length?: number;
  bytesB64?: string;
  id?: number;
}

export interface OuterRow {
  name: string;
  why: string;
  form: "hybrid" | "old" | "other";
  kind: string;
  outerB64: string;
  outerChars: number;
  approveMac: string;
  approveMacBy: "link" | "earlier-link" | "valid-row";
  pinnedOrigin: string;
  seal?: OuterSealSpec;
  changed?: OuterChange;
  sealOpens: boolean;
  opensAsOld?: boolean;
  plaintextUtf8?: string;
  keyUsed: boolean;
  expect: { verdict: string; outer?: { origin: string; userId: string; email: string } };
}

export interface ClaimMacRow {
  why: string;
  macKeyB64: string;
  linkId: string;
  nPub: string;
  nKemHashHex: string;
  name: string;
  platform: string;
  commitN: string;
  inputUtf8: string;
  mac: string;
}

export interface CodeRow {
  why: string;
  linkId: string;
  nPubB64: string;
  nKemHashHex: string;
  nonceNB64: string;
  nonceEB64: string;
  inputUtf8: string;
  digestHex: string;
  code: string;
  oldFormInputUtf8?: string;
  oldFormCode?: string;
}

export interface SealRefusalRow {
  name: string;
  why: string;
  nPubB64: string;
  nKemB64: string;
  anchorEkSha256Hex: string;
  expect: "ek_not_anchored" | "ek_input" | "recipient_key";
}

export interface DeviceLinkFile {
  devices: Record<string, LinkDevice>;
  link: { secretB64: string; linkId: string; macKeyB64: string };
  earlierLink: { secretB64: string; linkId: string; macKeyB64: string };
  sizes: { overhead: number; outerPlaintextMaxBytes: number; outerMaxBytes: number; outerMaxChars: number; onePastChars: number };
  macs: { claim: ClaimMacRow[]; approve: { macKeyB64: string; linkId: string; outerB64: string; outerSha256Hex: string; approveMac: string }[] };
  code: CodeRow[];
  outer: OuterRow[];
  sealRefusals: SealRefusalRow[];
  [section: string]: unknown;
}

export const deviceLinkFile = (): DeviceLinkFile => readVector(DEVICE_LINK_VECTOR_FILE) as DeviceLinkFile;

/*
 * ADDENDUM (appended; nothing above changed): the names the web reads in `devicelink.json`, whose claim, MAC and code rows
 * are written again with nKem. Each mirrors the core seam's entry of the same meaning (HybridLinkTestSeam.kt, its addendum
 * object), and a test reads both to see that they agree. Each says what it must MEAN, what it holds NOW (at the base the
 * change starts from), and what it MUST BECOME.
 */

/** The file core's shared verifiers and engine grade for the device link's claim, MACs and code (core reads it by this name). */
export const DEVICE_LINK_FILE = "devicelink.json";

/** spec 03 section 16.4: the claim's member that holds the new device's ML-KEM key (the spec's name, as core's CLAIM_KEM_FIELD). */
export const DL_CLAIM_KEM = "nKem";

/**
 * PLACEHOLDER (as core's KEM_HASH). MEANING: the member of every `macs.claim` and `code` row of `devicelink.json` that holds
 * nKemHash, the lowercase hex SHA-256 of the raw nKem the row's MAC or code covers. NOW: no such member. MUST BECOME: its name
 * in the regenerated file, the same as core's.
 */
export const DL_KEM_HASH = "nKemHashHex";

/**
 * PLACEHOLDER (as core's NEW_DEVICE_KEM). MEANING: the member of `newDevice` holding nKem as unpadded base64url. NOW: no such
 * member. MUST BECOME: its name in the regenerated file, the same as core's.
 */
export const DL_NEW_DEVICE_KEM = "nKemB64";

/**
 * PLACEHOLDER (as core's NEW_DEVICE_KEM_SEED). MEANING: the member of `newDevice` holding the 64-byte ML-KEM seed as unpadded
 * base64url. NOW: no such member. MUST BECOME: its name in the regenerated file, the same as core's.
 */
export const DL_NEW_DEVICE_KEM_SEED = "kemSeedB64";
