// The browser extension opens nothing sealed to an account: no grant, no recovery copy, no answer, no device link, in
// the X25519-only form or the hybrid one, and it holds no ML-KEM private key. It takes vault keys from the account's own
// wraps only and derives the account's ML-KEM PUBLIC key, never the private one past the key generation. These are
// source facts over every product file of the extension (the earlier fence read three files), and one run-time fact
// over its crypto module. Each scanner is first run on planted text.
//
// These tests pin required behaviour; change one only with a written security review.
import { strict as assert } from "node:assert";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import * as Crypto from "./crypto.ts";

const src = fileURLToPath(new URL("./", import.meta.url));
const PQ_SOURCE = "crypto.ts";

/** Every product source of the extension (no test, test kit, test server or file under testing/), by path under src/. */
function productSources(): Map<string, string> {
  const out = new Map<string, string>();
  const walk = (dir: string, rel: string): void => {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      const r = rel === "" ? e.name : `${rel}/${e.name}`;
      if (e.isDirectory()) {
        if (e.name !== "testing" && e.name !== "node_modules") walk(join(dir, e.name), r);
        continue;
      }
      if (!e.name.endsWith(".ts") || e.name.endsWith(".test.ts") || e.name.endsWith(".testkit.ts") || e.name.endsWith(".testserver.ts") || e.name.endsWith(".d.ts")) continue;
      out.set(r, readFileSync(join(dir, e.name), "utf-8"));
    }
  };
  walk(src, "");
  return out;
}

/** [text] without its comments (block comments, and line comments that do not follow a colon or sit in a string). */
function code(text: string): string {
  return text.replace(/\/\*[\s\S]*?\*\//g, " ").replace(/(^|[^:"'`\\])\/\/[^\n]*/gm, "$1");
}

/** Any opener of a sealed box or of anything sealed to an account. */
const opener = /\bbox\s*\.\s*open\s*(\(|\.\s*after\b)|\bsealOpen\s*\(|\bcrypto_box_seal_open\b|\bopen(SharedGrant|VaultGrant|Grant|Escrow|Copy|Answer|AssistedRecovery\w*)\s*\(/;

/** What any code of the hybrid seal must name: its key-derivation label, or a purpose an account's blobs are sealed under. */
const hybrid = /x25519mlkem768|"recovery-copy"|"recovery-answer"|"device-link-outer"|'recovery-copy'|'recovery-answer'|'device-link-outer'/;

/** A read of the ML-KEM key generation's private half, or a name for an ML-KEM private key. */
const kemPrivate = /\.secretKey\b|\bkemSecret\w*|\bkemPrivate\w*|\bdecapsulationKey\b/;

/** The span of `export function <name>(` in [text], to its closing brace. */
function functionSpan(text: string, name: string): [number, number] {
  const at = text.indexOf(`export function ${name}(`);
  assert.ok(at >= 0, `${name} is declared`);
  const open = text.indexOf("{", text.indexOf(")", at));
  let depth = 0;
  for (let i = open; i < text.length; i++) {
    if (text[i] === "{") depth++;
    if (text[i] === "}") depth--;
    if (depth === 0) return [at, i + 1];
  }
  throw new Error(`test: ${name} has no end`);
}

test("the scanners find what they look for, on planted text", () => {
  for (const hit of ["nacl.box.open(c, n, pk, sk)", "box.open.after(c, n, k)", "sealOpen(pk, sk, b)", "s.crypto_box_seal_open(b, p, k)", "openSharedGrant(row)", "openEscrow({})", "openAssistedRecoveryV4(r)"]) {
    assert.ok(opener.test(code(hit)), hit);
  }
  for (const miss of ["// nacl.box.open(c)", "/* sealOpen( */", "nacl.box(plaintext, nonce, pk, sk)", "open(key, envelope, ad)", "if (box.open) void show(body)"]) assert.ok(!opener.test(code(miss)), miss);
  for (const hit of ["const L = \"andvari/v2|seal|x25519mlkem768\";", "seal(\"recovery-copy\", a)", "p === 'device-link-outer'"]) assert.ok(hybrid.test(code(hit)), hit);
  assert.ok(!hybrid.test(code("// x25519mlkem768")), "a comment is not code");
  for (const hit of ["const dk = pair.secretKey;", "let kemSecretBytes", "this.kemPrivate = k"]) assert.ok(kemPrivate.test(code(hit)), hit);
  assert.ok(!kemPrivate.test(code("const pk = pair.publicKey;")));
  const planted = "export function a(x) { if (x) { return 1; } return 2; }\nexport function b() { return pair.secretKey; }";
  const [from, to] = functionSpan(planted, "a");
  assert.ok(!kemPrivate.test(planted.slice(from, to)) && kemPrivate.test(planted.slice(to)), "the span ends at the function's own brace");
});

test("the extension's product sources are read", () => {
  const files = productSources();
  for (const f of [PQ_SOURCE, "background.ts", "grantkeys.ts", "adoption.ts", "accountstate.ts", "api.ts"]) assert.ok(files.has(f), `${f} is read`);
  assert.ok(![...files.keys()].some((f) => f.endsWith(".test.ts")), "no test is read as product");
});

test("no product file of the extension opens a sealed box or anything sealed to an account", () => {
  const found = [...productSources()].filter(([, t]) => opener.test(code(t))).map(([f]) => f);
  assert.deepEqual(found, []);
});

test("no product file of the extension carries any part of the hybrid seal", () => {
  const found = [...productSources()].filter(([, t]) => hybrid.test(code(t))).map(([f]) => f);
  assert.deepEqual(found, []);
});

test("the ML-KEM private half is read only inside the key derivation, which wipes it, and nowhere else", () => {
  const files = productSources();
  const c = code(files.get(PQ_SOURCE)!);
  const [from, to] = functionSpan(c, "ekFromKemSeed");
  const inside = c.slice(from, to);
  assert.ok(kemPrivate.test(inside), "the derivation reads the generator's private half (positive signal)");
  assert.ok(/\.fill\(0\)/.test(inside), "and wipes it");
  const outside = c.slice(0, from) + c.slice(to);
  const lines = outside.split("\n").filter((l) => kemPrivate.test(l));
  // The generator's declared shape names the half it hands back; it reads nothing.
  assert.deepEqual(lines.filter((l) => !/^\s*keygen\(seed: Uint8Array\): \{ publicKey: Uint8Array; secretKey: Uint8Array \};\s*$/.test(l)), []);
  for (const [f, t] of files) {
    if (f === PQ_SOURCE) continue;
    const ct = code(t);
    assert.ok(!/\bml_kem768\b|\bMlKemKeyGenerator\b|\bkemSecret\w*|\bkemPrivate\w*|\bdecapsulationKey\b/.test(ct), `${f} names the ML-KEM engine or a private key`);
  }
});

test("the crypto module hands out the ML-KEM public key only", () => {
  const exported = Object.keys(Crypto);
  const privateNames = exported.filter((n) => /(^|[^a-z])(dk|decap\w*|kemSecret\w*|kemPrivate\w*|privateKem\w*|secretKem\w*)$/i.test(n) || /Dk[A-Z]|Decaps/.test(n));
  assert.deepEqual(privateNames, [], "no export names an ML-KEM private key or decapsulation");
  const seed = new Uint8Array(32).fill(7);
  const ek = Crypto.accountEkFromIdentitySeed(seed);
  assert.equal(ek.length, 1184, "the account's ML-KEM public key");
  assert.ok(seed.every((x) => x === 7), "the identity seed stays the caller's");
  const ek2 = Crypto.ekFromKemSeed(new Uint8Array(64).fill(9));
  assert.equal(ek2.length, 1184);
});
