import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { HybridSpec } from "./pqrows.testkit";
import { Sealed } from "./sealed";

/**
 * Source guards for the web's post-quantum primitives (spec 01 §6.7, §6.8):
 *
 * 1. Only the one ML-KEM module names libsodium's ML-KEM functions, and it names only the ML-KEM-768 key generation
 *    from a seed, the encapsulation with a message it draws itself, and the decapsulation: never X-Wing, never the
 *    generic KEM, never a key pair from libsodium's own randomness. Every other caller goes through the checked
 *    functions, with their input checks and their one refusal.
 * 2. No product file that names a hybrid purpose calls the X25519-only sealed box (`Sealed.seal`/`open`,
 *    `crypto_box_seal` through `sealTo`/`sealOpen`): these purposes are sealed only as 0x02, opened only as 0x02.
 * 3. The X25519-only sealed box gains no caller: its callers are a closed list, which only shrinks.
 * 4. No shipped interface takes the ephemeral secret or the ML-KEM message (spec 01 §6.8, "Why the nonce is
 *    derived"): no exported function of the ML-KEM, hybrid or F3 module takes such a parameter or is named as a fixed or
 *    deterministic variant. Tests fix those values through the random source instead.
 * 5. The hybrid sealer has no way to write 0x01: it calls no X25519-only sealed box, its sealer and opener take the
 *    closed purpose type (never a string), no exported function takes an algorithm id, and the 0x01 form names no
 *    hybrid purpose and keeps its one signature.
 * 6. The web uses libsodium's ML-KEM alone: no product file imports @noble/post-quantum.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner first runs on planted
 * files, so a scanner that finds nothing because it is broken goes red.
 *
 * The lists and patterns pin required boundaries; change one only with a written security review.
 */

const repo = fileURLToPath(new URL("../../../", import.meta.url));

/** A test or test support file: `*.test.ts(x)`, `*.testkit.ts(x)`, or anything under a `__tests__` folder. */
const isTestPath = (rel: string): boolean => /\.test\.tsx?$|\.testkit\.tsx?$|(^|\/)__tests__\//.test(rel);

/** Every product TypeScript file of the web, by its path relative to the repository. */
function productSources(): Map<string, string> {
  const out = new Map<string, string>();
  const walk = (dir: string): void => {
    for (const name of readdirSync(dir)) {
      if (name === "node_modules" || name === "dist" || name.startsWith(".")) continue;
      const full = join(dir, name);
      if (statSync(full).isDirectory()) walk(full);
      else if (/\.tsx?$/.test(name)) {
        const rel = relative(repo, full).split(sep).join("/");
        if (!isTestPath(rel)) out.set(rel, readFileSync(full, "utf-8"));
      }
    }
  };
  walk(join(repo, "web", "src"));
  expect(out.size, `the walk found the product sources (${out.size} files)`).toBeGreaterThan(100);
  expect(out.has("web/src/crypto/sealed.ts"), "the walk reached the web's crypto folder").toBe(true);
  return out;
}

/**
 * `text` without comments: a name in a comment is not a call. Strings stay. A small scanner for quotes, template
 * text and the two comment forms; a slash after a backslash never starts a comment.
 */
function code(text: string): string {
  let out = "";
  let i = 0;
  let quote: string | null = null;
  while (i < text.length) {
    const ch = text[i]!;
    const next = text[i + 1];
    if (quote !== null) {
      out += ch;
      if (ch === "\\" && i + 1 < text.length) {
        out += next;
        i += 2;
        continue;
      }
      if (ch === quote || (ch === "\n" && quote !== "`")) quote = null;
      i++;
      continue;
    }
    if (ch === "/" && next === "/" && text[i - 1] !== "\\") {
      while (i < text.length && text[i] !== "\n") i++;
      continue;
    }
    if (ch === "/" && next === "*" && text[i - 1] !== "\\") {
      const end = text.indexOf("*/", i + 2);
      i = end < 0 ? text.length : end + 2;
      out += " ";
      continue;
    }
    if (ch === '"' || ch === "'" || ch === "`") quote = ch;
    out += ch;
    i++;
  }
  return out;
}

const escapeRegExp = (s: string): string => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

// ------------------------------------------------------------------ 1. libsodium's ML-KEM functions

/** The only libsodium ML-KEM names the ML-KEM module may use. */
const ALLOWED_KEM_NAMES = new Set([
  "crypto_kem_mlkem768_seed_keypair",
  "crypto_kem_mlkem768_enc_deterministic",
  "crypto_kem_mlkem768_dec",
  "crypto_kem_mlkem768_PUBLICKEYBYTES",
  "crypto_kem_mlkem768_SECRETKEYBYTES",
  "crypto_kem_mlkem768_CIPHERTEXTBYTES",
  "crypto_kem_mlkem768_SHAREDSECRETBYTES",
  "crypto_kem_mlkem768_SEEDBYTES",
]);

const kemName = /\bcrypto_kem_\w*/g;

function kemHits(files: Map<string, string>): string[] {
  return [...files].filter(([rel, t]) => rel !== S.ML_KEM_SOURCE && /\bcrypto_kem_/.test(code(t))).map(([rel]) => rel);
}

function disallowedKemNames(moduleText: string): string[] {
  return [...new Set(code(moduleText).match(kemName) ?? [])].filter((n) => !ALLOWED_KEM_NAMES.has(n));
}

// ------------------------------------------------------------------ 2, 3. the X25519-only sealed box

/** `Sealed.seal(` / `Sealed.open(`, `sealTo(` / `sealOpen(`, and libsodium's `crypto_box_seal` / `crypto_box_seal_open`. */
const oldSealer = /\bSealed\s*\.\s*(seal|open)\s*\(|\bsealTo\s*\(|\bsealOpen\s*\(|\bcrypto_box_seal(_open)?\b/;

/** A file names a hybrid purpose: the closed type, or one of the purposes' distinctive texts ("grant" alone is too common). */
function namesAHybridPurpose(c: string): boolean {
  if (new RegExp(`\\b${escapeRegExp(S.PURPOSE_TYPE_NAME)}\\b`).test(c)) return true;
  return HybridSpec.PURPOSES.filter((p) => p !== "grant").some((p) => [`"${p}"`, `'${p}'`, `\`${p}\``].some((q) => c.includes(q)));
}

function mixHits(files: Map<string, string>): string[] {
  return [...files].filter(([, t]) => {
    const c = code(t);
    return namesAHybridPurpose(c) && oldSealer.test(c);
  }).map(([rel]) => rel);
}

/** The primitive and the 0x01 form itself: not covered by spec 01 §6.7; they stay. */
const notCovered = new Set(["web/src/crypto/provider.ts", "web/src/crypto/sealed.ts"]);

/** Hybrid purposes still on the X25519-only form: each leaves with the change that moves it, and none joins. */
const hybridStillOnTheOldForm = new Set([
  "web/src/crypto/escrow.ts", // recovery copy
  "web/src/crypto/trust/recovery.ts", // recovery answer
]);

// ------------------------------------------------------------------ 4, 5. exported functions, read at run time

/** Any function, as `Function.prototype.toString` takes it. */
type AnyFunction = Function;

/** The parameter names of `fn`, read from its source text (types are gone at run time; defaults and rest are cut). */
function paramNames(fn: AnyFunction): string[] {
  const src = Function.prototype.toString.call(fn).trim();
  if (/^class\b/.test(src)) return [];
  const single = src.match(/^(?:async\s+)?([A-Za-z_$][\w$]*)\s*=>/);
  if (single) return [single[1]!];
  const open = src.indexOf("(");
  if (open < 0) return [];
  let depth = 0;
  let close = open;
  for (let i = open; i < src.length; i++) {
    if (src[i] === "(" || src[i] === "[" || src[i] === "{") depth++;
    if (src[i] === ")" || src[i] === "]" || src[i] === "}") depth--;
    if (depth === 0) {
      close = i;
      break;
    }
  }
  const inner = src.slice(open + 1, close);
  const parts: string[] = [];
  depth = 0;
  let cur = "";
  for (const ch of inner) {
    if (ch === "(" || ch === "[" || ch === "{") depth++;
    if (ch === ")" || ch === "]" || ch === "}") depth--;
    if (ch === "," && depth === 0) {
      parts.push(cur);
      cur = "";
    } else cur += ch;
  }
  if (cur.trim() !== "") parts.push(cur);
  return parts.map((p) => p.trim().replace(/^\.\.\./, "").split("=")[0]!.trim());
}

/** Every exported function of `mod`, and every function one level inside an exported object, as [name, function]. */
function exportedFunctions(mod: Record<string, unknown>): Array<[string, AnyFunction]> {
  const out: Array<[string, AnyFunction]> = [];
  for (const [name, val] of Object.entries(mod)) {
    if (typeof val === "function") out.push([name, val]);
    else if (val !== null && typeof val === "object") {
      for (const [inner, f] of Object.entries(val as Record<string, unknown>)) if (typeof f === "function") out.push([`${name}.${inner}`, f]);
    }
  }
  return out;
}

/** A parameter that would let a caller fix the ML-KEM message or the ephemeral secret, or hand in randomness. */
const callerRandomness = /^(m|msg|message|kemMessage|mlkemMessage|coins|rng|prng|entropy|eph\w*|ephemeral\w*|random\w*|draw\w*|fixed\w*)$/i;

/** A name that announces a fixed or deterministic variant. */
const deterministicName = /determin|fixed|withMessage|withEph|insecure|unsafe|forTest|testOnly|vector/i;

/** A parameter that names an algorithm id. */
const algorithmId = /^(id|alg|algorithm|algorithmId|sealId|form|version)$/i;

/** The parameter text of each declaration of `name` in `c`: `function name(`, `const name = (async) (`, or `name(` as a method. */
function declarations(c: string, name: string): string[] {
  const n = escapeRegExp(name);
  const starts = [
    ...c.matchAll(new RegExp(`\\bfunction\\s*\\*?\\s*${n}\\s*(?:<[^>]*>)?\\s*\\(`, "g")),
    ...c.matchAll(new RegExp(`\\b(?:const|let|var)\\s+${n}\\s*(?::[^=]+)?=\\s*(?:async\\s*)?(?:function\\s*)?\\(`, "g")),
    ...c.matchAll(new RegExp(`^\\s*(?:async\\s+)?${n}\\s*\\(`, "gm")),
  ];
  return starts.map((m) => {
    const open = m.index! + m[0].length - 1;
    let depth = 0;
    for (let i = open; i < c.length; i++) {
      if (c[i] === "(") depth++;
      if (c[i] === ")") depth--;
      if (depth === 0) return c.slice(open + 1, i);
    }
    return c.slice(open + 1);
  });
}

describe("PostQuantumSourceGuardTest", () => {
  it("theKemScannerFindsAPlantedReference", () => {
    const planted = new Map([
      ["web/src/vault/Planted.ts", "const r = sodium().crypto_kem_mlkem768_dec(ct, dk);\n"],
      ["web/src/crypto/trust/Planted.ts", "const { crypto_kem_enc } = sodium();\n"],
      ["web/src/crypto/Bracket.ts", "const f = s[\"crypto_kem_mlkem768_seed_keypair\"];\n"],
      ["web/src/crypto/Comment.ts", "// never call crypto_kem_mlkem768_dec here\n/* nor crypto_kem_enc */\n"],
      [S.ML_KEM_SOURCE, "sodium().crypto_kem_mlkem768_dec(ct, dk);\n"],
    ]);
    expect(kemHits(planted)).toEqual(["web/src/vault/Planted.ts", "web/src/crypto/trust/Planted.ts", "web/src/crypto/Bracket.ts"]);
    expect(disallowedKemNames("s.crypto_kem_mlkem768_dec(a, b); s.crypto_kem_xwing_enc(pk); s.crypto_kem_enc(pk); s.crypto_kem_mlkem768_keypair(); s.crypto_kem_mlkem768_enc(pk);"))
      .toEqual(["crypto_kem_xwing_enc", "crypto_kem_enc", "crypto_kem_mlkem768_keypair", "crypto_kem_mlkem768_enc"]);
  });

  it("onlyTheMlKemModuleNamesLibsodiumsKemFunctionsAndOnlyTheCheckedOnes", () => {
    const files = productSources();
    expect(kemHits(files), "names a libsodium ML-KEM function outside the one ML-KEM module").toEqual([]);
    const mod = files.get(S.ML_KEM_SOURCE);
    expect(mod, `${S.ML_KEM_SOURCE} exists`).toBeDefined();
    expect(disallowedKemNames(mod!), "the ML-KEM module names only the seeded key generation, the encapsulation with its own message and the decapsulation").toEqual([]);
    for (const required of ["crypto_kem_mlkem768_seed_keypair", "crypto_kem_mlkem768_enc_deterministic", "crypto_kem_mlkem768_dec"]) {
      expect(code(mod!).includes(required), `${S.ML_KEM_SOURCE} uses ${required}`).toBe(true);
    }
  });

  it("theMixScannerFindsAPlantedMix", () => {
    const p = S.PURPOSE_TYPE_NAME;
    const planted = new Map([
      ["a.ts", `const b = Sealed.seal(pk, frame); // for ${p}\nconst x: ${p} = "grant";\n`],
      ["b.ts", "const s = \"recovery-copy\";\nconst b = sealTo(pk, x);\n"],
      ["c.ts", "const s = 'device-link-outer';\nconst b = Sealed.open(pk, sk, x);\n"],
      ["d.ts", "const s = `recovery-answer`;\nconst b = sodium().crypto_box_seal(x, pk);\n"],
      ["e.ts", "const b = Sealed.seal(pk, frame);\n"], // no purpose: not this check's
      ["f.ts", `const x: ${p} = "grant";\nconst b = await HybridSeal.seal(x, pkX, ek, a, frame);\n`], // the right sealer
      ["g.ts", "// \"recovery-copy\" used to be sealed with Sealed.seal(\nconst b = 1;\n"], // comments only
    ]);
    expect(mixHits(planted)).toEqual(["a.ts", "b.ts", "c.ts", "d.ts"]);
  });

  it("noFileThatNamesAHybridPurposeCallsTheX25519OnlySealedBox", () => {
    const files = productSources();
    expect([...files.values()].some((t) => namesAHybridPurpose(code(t))), "the purpose type exists and is named somewhere").toBe(true);
    expect(mixHits(files), "a file names a hybrid purpose and calls the X25519-only sealed box").toEqual([]);
  });

  it("theX25519OnlySealedBoxGainsNoCaller", () => {
    const files = productSources();
    const callers = [...files].filter(([, t]) => oldSealer.test(code(t))).map(([rel]) => rel);
    const added = callers.filter((rel) => !notCovered.has(rel) && !hybridStillOnTheOldForm.has(rel));
    expect(added, "a new caller of the X25519-only sealed box").toEqual([]);
    expect(callers.includes(S.HYBRID_SOURCE), "the hybrid sealer never calls the X25519-only sealed box").toBe(false);
    expect(callers.includes(S.ML_KEM_SOURCE)).toBe(false);
  });

  it("theParameterReaderReadsEveryForm", () => {
    expect(paramNames(function seal(purpose: string, ephPriv: Uint8Array) { return [purpose, ephPriv]; })).toEqual(["purpose", "ephPriv"]);
    expect(paramNames(async (ek: Uint8Array, m = new Uint8Array(32)) => [ek, m])).toEqual(["ek", "m"]);
    expect(paramNames((x: unknown) => x)).toEqual(["x"]);
    expect(paramNames(function f({ a }: { a: number }, ...rest: number[]) { return [a, rest]; })).toEqual(["{ a }", "rest"]);
    expect(exportedFunctions({ A: { f(eph: number) { return eph; } }, g: (m: number) => m, n: 3 }).map(([n, fn]) => [n, paramNames(fn)]))
      .toEqual([["A.f", ["eph"]], ["g", ["m"]]]);
  });

  it("noShippedInterfaceTakesTheEphemeralSecretOrTheMlKemMessage", () => {
    for (const [source, mod] of S.PRODUCT_MODULES) {
      const fns = exportedFunctions(mod);
      expect(fns.length, `${source} exports functions`).toBeGreaterThan(0);
      for (const [name, fn] of fns) {
        expect(deterministicName.test(name), `${source}: ${name} is a fixed or deterministic variant`).toBe(false);
        for (const p of paramNames(fn)) {
          expect(callerRandomness.test(p), `${source}: ${name} takes ${p}, which would let a caller fix the message or the ephemeral secret`).toBe(false);
        }
      }
    }
  });

  it("theHybridSealerHasNoWayToWrite01", () => {
    const files = productSources();
    const sealer = files.get(S.HYBRID_SOURCE);
    expect(sealer, `${S.HYBRID_SOURCE} exists`).toBeDefined();
    const c = code(sealer!);
    expect(oldSealer.test(c), "the hybrid sealer calls no X25519-only sealed box").toBe(false);
    // The sealer and opener take the closed purpose type, never a string.
    for (const name of [S.SEAL_FUNCTION_NAME, S.OPEN_FUNCTION_NAME]) {
      const decls = declarations(c, name);
      expect(decls.length, `${name} is declared in ${S.HYBRID_SOURCE}`).toBeGreaterThan(0);
      for (const params of decls) {
        expect(new RegExp(`:\\s*${escapeRegExp(S.PURPOSE_TYPE_NAME)}\\b`).test(params), `${name} takes a ${S.PURPOSE_TYPE_NAME}: ${params}`).toBe(true);
        expect(/\bpurpose\s*\??\s*:\s*string\b/.test(params), `${name} takes no purpose string: ${params}`).toBe(false);
      }
    }
    // No exported function of the sealer takes an algorithm id.
    const hybrid = S.PRODUCT_MODULES.find(([s]) => s === S.HYBRID_SOURCE)![1];
    for (const [name, fn] of exportedFunctions(hybrid)) {
      for (const p of paramNames(fn)) expect(algorithmId.test(p), `${name} takes ${p}: an algorithm id`).toBe(false);
    }
    // The 0x01 form knows nothing of the hybrid purposes and keeps its one form: no purpose and no id.
    const old = files.get("web/src/crypto/sealed.ts");
    expect(old).toBeDefined();
    expect(namesAHybridPurpose(code(old!)), "sealed.ts names no hybrid purpose").toBe(false);
    expect(paramNames(Sealed.seal)).toEqual(["recipientPublicKey", "plaintext"]);
  });

  it("theWebImportsNoPostQuantumLibraryButLibsodium", () => {
    const files = productSources();
    const hits = [...files].filter(([, t]) => /@noble\/post-quantum/.test(code(t))).map(([rel]) => rel);
    expect(hits, "a web product file names @noble/post-quantum").toEqual([]);
  });
});
