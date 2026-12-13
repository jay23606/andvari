import { createHash, createHmac } from "node:crypto";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { readVector } from "./pqrows.testkit";
import { initSodium } from "./sodium";
import {
  DEVICE_LINK_FILE,
  DEVICE_LINK_VECTOR_FILE,
  DL_CLAIM_KEM,
  DL_KEM_HASH,
  DL_NEW_DEVICE_KEM,
  DL_NEW_DEVICE_KEM_SEED,
  b64u,
} from "./devicelinkvectors.testkit";

/**
 * The device link's claim MAC and comparison code rows of `devicelink.json`, on the web, from Node's own primitives. With
 * the hybrid seal the claim carries nKem, and the claim MAC and the code cover nKemHash = hexLower(SHA-256(raw nKem)) right
 * after nPub (spec 03 section 16.1); the file's rows are written again with it, one truth per form, and core grades the
 * same rows. The web runs no device link (design section 13): it recomputes the MACs and the codes only.
 *
 * - The web and core read the same files under the same names: the hybrid file core's seam names, `devicelink.json` that
 *   core's verifiers grade, and the members the regenerated rows gain.
 * - The new device's nKem is what its seed gives on the web's checked ML-KEM key generation.
 * - Every claim MAC row and every code row names an nKem the file holds, and its input text is the exact construction; the
 *   MAC, the digest and the six digits follow from it.
 * - Every claim row the file says is ok has the MAC over its own fields with nKem; every bad_mac row with a sound key does not.
 * - Another nKem gives another code, and a claim with only nKem swapped is bad_mac.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

type Obj = Record<string, unknown>;

const repo = (path: string): string => readFileSync(fileURLToPath(new URL(`../../../${path}`, import.meta.url)), "utf-8");

const obj = (x: unknown, what: string): Obj => {
  if (x === null || typeof x !== "object" || Array.isArray(x)) throw new Error(`${what} is not an object`);
  return x as Obj;
};
const rows = (x: unknown, what: string): Obj[] => {
  if (!Array.isArray(x)) throw new Error(`${what} is not a list`);
  return x.map((r, i) => obj(r, `${what}[${i}]`));
};
const str = (o: Obj, k: string): string => {
  const v = o[k];
  if (typeof v !== "string") throw new Error(`${k} is not a text`);
  return v;
};
const strOrNull = (o: Obj, k: string): string | null => (typeof o[k] === "string" ? (o[k] as string) : null);

const f = obj(readVector(DEVICE_LINK_FILE), DEVICE_LINK_FILE);
const link = obj(f.link, "link");
const newDevice = obj(f.newDevice, "newDevice");
const macKey = b64u(str(link, "macKeyB64"));
const linkId = str(link, "linkId");

const sha256Hex = (b: Uint8Array | string): string => createHash("sha256").update(b).digest("hex");
const hmac = (key: Uint8Array, text: string): string => createHmac("sha256", key).update(Buffer.from(text, "utf8")).digest("base64url");
const sixDigits = (d: Buffer): string => String(d.readUInt32BE(0) % 1000000).padStart(6, "0");

const claimInput = (nPub: string, kemHash: string, name: string, platform: string, commitN: string, id = linkId): string =>
  ["andvari/v2|device-link|claim", id, nPub, kemHash, name, platform, commitN].join("|");

/** nKem as a claim names it, when its text is canonical base64url of 1,184 bytes; else null. */
function kemOf(text: string | null): Uint8Array | null {
  if (text === null) return null;
  try {
    const b = b64u(text);
    return b.length === 1184 ? b : null;
  } catch {
    return null;
  }
}

/** Every nKem the file holds as a key (the new device's and each claim's), by its nKemHash. */
function kemHashes(): Set<string> {
  const out = new Set<string>();
  for (const text of [
    str(newDevice, DL_NEW_DEVICE_KEM),
    ...rows(f.claim, "claim").map((r) => strOrNull(obj(r.claim, "claim"), DL_CLAIM_KEM)),
    ...rows(f.claimChanged, "claimChanged").flatMap((r) => [strOrNull(obj(r.fixed, "fixed"), DL_CLAIM_KEM), strOrNull(obj(r.later, "later"), DL_CLAIM_KEM)]),
  ]) {
    const k = kemOf(text);
    if (k !== null) out.add(sha256Hex(k));
  }
  return out;
}

beforeAll(async () => {
  await initSodium();
});

describe("the device link's claim MAC and code rows cover nKem", () => {
  it("theWebAndCoreReadTheSameFiles_underTheSameNames", () => {
    const seam = repo("core/src/commonTest/kotlin/io/silencelen/andvari/core/client/devicelink/HybridLinkTestSeam.kt");
    const named = (name: string): string | undefined => new RegExp(`const val ${name} = "([^"]*)"`).exec(seam)?.[1];
    expect(named("VECTOR_FILE")).toBe(DEVICE_LINK_VECTOR_FILE);
    expect(named("CLAIM_KEM_FIELD")).toBe(DL_CLAIM_KEM);
    expect(named("KEM_HASH")).toBe(DL_KEM_HASH);
    expect(named("NEW_DEVICE_KEM")).toBe(DL_NEW_DEVICE_KEM);
    expect(named("NEW_DEVICE_KEM_SEED")).toBe(DL_NEW_DEVICE_KEM_SEED);
    const grader = repo("core/src/commonTest/kotlin/io/silencelen/andvari/core/trust/DeviceLinkVectorTest.kt");
    expect(/vector\("([^"]+)"\)/.exec(grader)?.[1]).toBe(DEVICE_LINK_FILE);
  });

  it("theNewDevicesNKemIsWhatItsSeedGives", async () => {
    const pair = await S.kemKeypairFromSeed(b64u(str(newDevice, DL_NEW_DEVICE_KEM_SEED)));
    if (!pair.ok) throw new Error("the web refused the key seed");
    expect(Buffer.from(pair.value.ek).toString("base64url")).toBe(str(newDevice, DL_NEW_DEVICE_KEM));
    expect(pair.value.ek.length).toBe(1184);
  });

  it("everyClaimMacRowIsTheExactConstruction_overAnNKemTheFileHolds", () => {
    const held = kemHashes();
    const macs = rows(obj(f.macs, "macs").claim, "macs.claim");
    expect(macs.length).toBeGreaterThan(0);
    for (const r of macs) {
      const why = str(r, "why");
      const kemHash = str(r, DL_KEM_HASH);
      expect(held.has(kemHash), `${why}: the row names an nKem the file holds`).toBe(true);
      const input = claimInput(str(r, "nPub"), kemHash, str(r, "name"), str(r, "platform"), str(r, "commitN"), str(r, "linkId"));
      expect(str(r, "inputUtf8"), why).toBe(input);
      expect(hmac(b64u(str(r, "macKeyB64")), input), why).toBe(str(r, "mac"));
    }
    expect(str(macs[0]!, DL_KEM_HASH)).toBe(sha256Hex(b64u(str(newDevice, DL_NEW_DEVICE_KEM))));
  });

  it("everyCodeRowIsTheExactConstruction_overAnNKemTheFileHolds", () => {
    const held = kemHashes();
    const codes = rows(f.code, "code");
    expect(codes.length).toBeGreaterThan(0);
    for (const r of codes) {
      const why = str(r, "why");
      const kemHash = str(r, DL_KEM_HASH);
      expect(held.has(kemHash), `${why}: the row names an nKem the file holds`).toBe(true);
      const input = ["andvari/v2|device-link|code", str(r, "linkId"), str(r, "nPubB64"), kemHash, str(r, "nonceNB64"), str(r, "nonceEB64")].join("|");
      expect(str(r, "inputUtf8"), why).toBe(input);
      const d = createHash("sha256").update(Buffer.from(input, "utf8")).digest();
      expect(d.toString("hex"), why).toBe(str(r, "digestHex"));
      expect(sixDigits(d), why).toBe(str(r, "code"));
    }
    const first = codes[0]!;
    expect(str(first, DL_KEM_HASH)).toBe(sha256Hex(b64u(str(newDevice, DL_NEW_DEVICE_KEM))));
    const fixed = ["linkId", "nPubB64", "nonceNB64", "nonceEB64"];
    const otherKem = codes.filter((r) => fixed.every((k) => str(r, k) === str(first, k)) && str(r, DL_KEM_HASH) !== str(first, DL_KEM_HASH));
    expect(otherKem.length, "a code row that differs from the first only in nKem").toBeGreaterThan(0);
    for (const r of otherKem) expect(str(r, "code"), str(r, "why")).not.toBe(str(first, "code"));
  });

  it("everyClaimRowsMacAgreesWithItsVerdict_overItsOwnNKem", () => {
    const claims = rows(f.claim, "claim");
    let ok = 0;
    for (const r of claims) {
      const name = str(r, "name");
      const c = obj(r.claim, `${name}: claim`);
      const verdict = str(obj(r.expect, `${name}: expect`), "verdict");
      const kem = kemOf(strOrNull(c, DL_CLAIM_KEM));
      if (kem === null) {
        // No nKem, or no sound key text: the claim is outside its type, refused before any MAC.
        expect(verdict, name).toBe("bad_claim");
        continue;
      }
      const mac = hmac(macKey, claimInput(str(c, "nPub"), sha256Hex(kem), str(c, "name"), str(c, "platform"), str(c, "commitN")));
      if (verdict === "ok") {
        expect(mac, name).toBe(str(c, "mac"));
        ok++;
      }
      if (verdict === "bad_mac") expect(mac, name).not.toBe(str(c, "mac"));
    }
    expect(ok, "a claim the file says is ok").toBeGreaterThan(0);
    const valid = obj(claims.find((r) => str(r, "name") === "valid")!.claim, "valid");
    const others = ["nPub", "name", "platform", "commitN", "mac"];
    const swapped = claims.filter((r) => {
      const c = obj(r.claim, "claim");
      const k = strOrNull(c, DL_CLAIM_KEM);
      return k !== null && k !== str(valid, DL_CLAIM_KEM) && kemOf(k) !== null && others.every((f2) => str(c, f2) === str(valid, f2));
    });
    expect(swapped.length, "a claim row with only nKem swapped and the MAC kept").toBeGreaterThan(0);
    for (const r of swapped) expect(str(obj(r.expect, "expect"), "verdict"), str(r, "name")).toBe("bad_mac");
  });
});
