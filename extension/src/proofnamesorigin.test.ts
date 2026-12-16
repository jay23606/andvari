// node --test. Every request on a proof the extension sends names, in the origin header, the very origin its proof was
// signed for (spec 03 §2.1, "The named origin"), so that a server that has moved can answer it with its one moved answer,
// which counts nothing, instead of checking it as a wrong password. The routes are found by a walk over the extension's
// main sources, from the functions that sign a proof, so a route added later has to pass here too. The sources are read
// by the TypeScript parser, so comments never count; tests, test kits and the testing folder are not main sources.
//
// The names this file needs from the change are in testing/originseam.ts, and only there.
import { strict as assert } from "node:assert";
import { readdirSync, readFileSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { afterEach, test } from "node:test";
import { fileURLToPath } from "node:url";
import nacl from "tweetnacl";
import ts from "typescript";
import { AndvariApi } from "./api.ts";
import { authSignKeypair, LOGIN_PURPOSE, PROOF_HEADER, proofMessage } from "./crypto.ts";
import { declaredOrigin, MOVED_CODE, MOVED_STATUS, PROOF_SIGNERS } from "./testing/originseam.ts";

const ORIGIN = "https://vault.smith.example";
const PORTED = "https://vault.smith.example:8443";
const EMAIL = "alice@example.com";
const NONCE = "BwcH".repeat(10) + "Bwc";
const SEED = new Uint8Array(32).fill(5);
const DEVICE = { platform: "extension", name: "Browser", deviceSecret: "A".repeat(43) };
const KEYS = authSignKeypair(SEED);
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const U1 = "11111111-1111-4111-8111-111111111111";

const realFetch = globalThis.fetch;
afterEach(() => {
  globalThis.fetch = realFetch;
});

const b64 = (s: string) => Uint8Array.from(atob(s.replace(/-/g, "+").replace(/_/g, "/")), (c) => c.charCodeAt(0));
const utf8 = (s: string) => new TextEncoder().encode(s);

/** One request as it was handed to fetch. */
interface Sent {
  readonly origin: string;
  readonly path: string;
  readonly method: string;
  readonly raw: string;
  readonly headers: Record<string, string>;
}

const json = (status: number, b: unknown, headers: Record<string, string> = {}) => new Response(JSON.stringify(b), { status, headers: { "content-type": "application/json", ...headers } });

/** Plays fetch: records every request and answers it with [answer] (a session, unless it answers first). */
function serve(answer: (s: Sent) => Response | undefined = () => undefined): Sent[] {
  const seen: Sent[] = [];
  globalThis.fetch = (async (input: string | URL, init: RequestInit = {}) => {
    const u = new URL(String(input));
    const s: Sent = { origin: u.origin, path: u.pathname, method: init.method ?? "GET", raw: typeof init.body === "string" ? init.body : "", headers: { ...(init.headers as Record<string, string>) } };
    seen.push(s);
    return answer(s) ?? json(200, { userId: U1, deviceId: U1, accessToken: "at", refreshToken: "rt", accountKeys: { kdfSalt: "c2FsdA", kdfParams: KDF, wrappedUvk: "AQ", encryptedIdentitySeed: "AQ", identityPub: "AQ" }, role: "member" });
  }) as typeof fetch;
  return seen;
}

const proofOf = (s: Sent): string | undefined => Object.entries(s.headers).find(([k]) => k.toLowerCase() === PROOF_HEADER.toLowerCase())?.[1];
const proved = (seen: readonly Sent[]): Sent[] => seen.filter((s) => proofOf(s) !== undefined);

/** Whether [s]'s proof verifies, under the test's key, over M built with [origin], for one of spec 03 §2.1's purposes, over the exact bytes sent. */
function signedFor(s: Sent, origin: string): boolean {
  const m = /^([A-Za-z0-9_-]{43})\.([A-Za-z0-9_-]{86})$/.exec(proofOf(s) ?? "");
  if (!m) return false;
  const pickup = /\/device-links\/([A-Za-z0-9_-]+)\/pickup$/.exec(s.path);
  const purposes = [LOGIN_PURPOSE, "recovery-verify", "recovery-commit", "auth-key-upgrade", `reauth|${s.method}|${s.path}`, ...(pickup ? [`device-link-pickup|${pickup[1]}`] : [])];
  for (const purpose of purposes) {
    for (const subject of [EMAIL, U1]) {
      try {
        if (nacl.sign.detached.verify(proofMessage(purpose, origin, subject, b64(m[1]!), utf8(s.raw)), b64(m[2]!), KEYS.publicKey)) return true;
      } catch {
        /* not this purpose, subject or origin */
      }
    }
  }
  return false;
}

/**
 * The faults of [seen] for proofs signed for [signedOrigin]: each request that carries a proof must name, in the origin
 * header, exactly the origin it was signed for, and its proof must verify over M built with the very string it names.
 */
function namingFaults(seen: readonly Sent[], signedOrigin: string): string[] {
  const faults: string[] = [];
  for (const s of proved(seen)) {
    const at = `${s.method} ${s.path}`;
    if (!signedFor(s, signedOrigin)) {
      faults.push(`${at}: the rig is wrong, this proof was not signed for ${signedOrigin}`);
      continue;
    }
    const named = declaredOrigin(s.headers);
    if (named === null) faults.push(`${at}: names no origin`);
    else if (named !== signedOrigin) faults.push(`${at}: names ${named}, but its proof was signed for ${signedOrigin}`);
    else if (!signedFor(s, named)) faults.push(`${at}: its proof does not verify for the origin it names`);
  }
  return faults;
}

// ------------------------------------------------------------------ the walk: every route that reaches a signer

const SRC = new URL("./", import.meta.url);

/** The main sources: every .ts file under src/ but tests, test kits, test servers and the testing folder. */
function mainSources(): string[] {
  const out: string[] = [];
  for (const e of readdirSync(SRC, { recursive: true, withFileTypes: true })) {
    if (!e.isFile() || !e.name.endsWith(".ts")) continue;
    const rel = relative(fileURLToPath(SRC), join(e.parentPath, e.name)).split(sep).join("/");
    if (rel.startsWith("testing/") || /\.(test|testkit|testserver)\.ts$/.test(e.name)) continue;
    out.push(rel);
  }
  return out.sort();
}

/** A function of a source: its key (`Class.name`, or `file#name` outside a class), whether it is open to callers, and what it calls. */
interface Fn {
  readonly key: string;
  readonly cls: string | null;
  readonly name: string;
  readonly open: boolean;
  /** Bare calls by name (`f(...)`), calls on `this` (`this.f(...)`), and calls on any other object (`x.f(...)`). */
  readonly bare: Set<string>;
  readonly self: Set<string>;
  readonly other: Set<string>;
}

const hasModifier = (n: ts.Node, kind: ts.SyntaxKind): boolean => (ts.canHaveModifiers(n) ? (ts.getModifiers(n) ?? []).some((m) => m.kind === kind) : false);

/** Every function of the source [text] (named [file]), with the calls in its body. */
function functionsIn(file: string, text: string): Fn[] {
  const sf = ts.createSourceFile(file, text, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS);
  const out: Fn[] = [];
  const callsOf = (body: ts.Node) => {
    const bare = new Set<string>();
    const self = new Set<string>();
    const other = new Set<string>();
    const visit = (n: ts.Node): void => {
      if (ts.isCallExpression(n) || ts.isNewExpression(n)) {
        const c = n.expression;
        if (ts.isIdentifier(c)) bare.add(c.text);
        else if (ts.isPropertyAccessExpression(c)) (c.expression.kind === ts.SyntaxKind.ThisKeyword ? self : other).add(c.name.text);
      }
      ts.forEachChild(n, visit);
    };
    visit(body);
    return { bare, self, other };
  };
  const add = (cls: string | null, name: string, open: boolean, body: ts.Node | undefined) => {
    if (body === undefined) return;
    out.push({ key: cls === null ? `${file}#${name}` : `${cls}.${name}`, cls, name, open, ...callsOf(body) });
  };
  const visit = (n: ts.Node): void => {
    if (ts.isClassDeclaration(n) && n.name) {
      for (const m of n.members) {
        const name = m.name && (ts.isIdentifier(m.name) || ts.isPrivateIdentifier(m.name) || ts.isStringLiteral(m.name)) ? m.name.text : null;
        if (name === null) continue;
        const open = !ts.isPrivateIdentifier(m.name!) && !hasModifier(m, ts.SyntaxKind.PrivateKeyword) && !hasModifier(m, ts.SyntaxKind.ProtectedKeyword);
        if (ts.isMethodDeclaration(m) || ts.isGetAccessorDeclaration(m)) add(n.name.text, name, open, m.body);
        else if (ts.isPropertyDeclaration(m) && m.initializer && (ts.isArrowFunction(m.initializer) || ts.isFunctionExpression(m.initializer))) add(n.name.text, name, open, m.initializer.body);
      }
    } else if (ts.isFunctionDeclaration(n) && n.name && n.parent === sf) {
      add(null, n.name.text, hasModifier(n, ts.SyntaxKind.ExportKeyword), n.body);
    } else if (ts.isVariableStatement(n) && n.parent === sf) {
      for (const d of n.declarationList.declarations) {
        if (ts.isIdentifier(d.name) && d.initializer && (ts.isArrowFunction(d.initializer) || ts.isFunctionExpression(d.initializer))) add(null, d.name.text, hasModifier(n, ts.SyntaxKind.ExportKeyword), d.initializer.body);
      }
    }
    ts.forEachChild(n, visit);
  };
  visit(sf);
  return out;
}

/**
 * The proof routes of [fns]: the functions that call a signer ([signers], by name, bare or on an object), and every
 * function that reaches one of those through `this` in the same class or by name, followed to the end; of these, the ones
 * open to callers (a method that is not private, an exported function). The signers' own declarations are not routes.
 */
function proofRoutesOf(fns: readonly Fn[], signers: readonly string[]): string[] {
  const isSigner = (f: Fn) => f.cls === null && signers.includes(f.name);
  const inSet = new Set<Fn>(fns.filter((f) => !isSigner(f) && signers.some((s) => f.bare.has(s) || f.other.has(s))));
  for (let grew = true; grew; ) {
    grew = false;
    for (const f of fns) {
      if (inSet.has(f) || isSigner(f)) continue;
      const reaches = [...inSet].some((g) => (g.cls !== null && g.cls === f.cls && f.self.has(g.name)) || (g.cls === null && f.bare.has(g.name)));
      if (reaches) {
        inSet.add(f);
        grew = true;
      }
    }
  }
  return [...inSet].filter((f) => f.open).map((f) => f.key).sort();
}

const extensionFunctions = (): Fn[] => mainSources().flatMap((rel) => functionsIn(rel, readFileSync(new URL(rel, SRC), "utf8")));

// ------------------------------------------------------------------ the drivers: one call of each proof route

/**
 * One call of each proof route the walk finds, through a client of [base]; the origin its proof is signed for is the
 * one the route signs for, [base] here. Its answer does not matter; what it sent does. A route the walk finds with no
 * driver here fails the walk.
 */
const DRIVERS: Readonly<Record<string, (base: string) => Promise<unknown>>> = {
  "AndvariApi.signedLogin": (base) => new AndvariApi(base, "1.0.0").signedLogin(EMAIL, NONCE, KEYS.secretKey.slice(), DEVICE),
};

test("the walk finds every proof route of the extension: exactly the routes this file drives, so a route added later with no driver fails", () => {
  const found = proofRoutesOf(extensionFunctions(), PROOF_SIGNERS);
  assert.ok(found.length > 0, "the walk found the routes (the signers are named in the seam and called in the sources)");
  assert.deepEqual(found, Object.keys(DRIVERS).sort());
});

test("no main source builds a proof message outside a signer the seam names", () => {
  const outside = extensionFunctions()
    .filter((f) => !(f.cls === null && PROOF_SIGNERS.includes(f.name)) && (f.bare.has("proofMessage") || f.other.has("proofMessage")))
    .map((f) => f.key);
  assert.deepEqual(outside, []);
});

test("the walk's own reader, on sample sources: a signer reached through a private helper, a comment, an exported function", () => {
  const sample = [
    "import { signProof } from './crypto.ts';",
    "// signProof(a) in a comment is no call",
    "export class Api {",
    "  private signed(x: Uint8Array) { return signProof(x); }",
    "  async open(x: Uint8Array) { return this.signed(x); }",
    "  async later(x: Uint8Array) { return this.open(x); }",
    "  async plain() { return 1; }",
    "  private hidden(x: Uint8Array) { return this.signed(x); }",
    "}",
    "export function loose(x: Uint8Array) { return signProof(x); }",
    "function kept(x: Uint8Array) { return loose(x); }",
    "export const viaKept = (x: Uint8Array) => kept(x);",
  ].join("\n");
  assert.deepEqual(proofRoutesOf(functionsIn("sample.ts", sample), ["signProof"]), ["Api.later", "Api.open", "sample.ts#loose", "sample.ts#viaKept"]);
  assert.deepEqual(proofRoutesOf(functionsIn("none.ts", "// signProof(x)\nexport const a = () => 1;"), ["signProof"]), []);
});

test("the walk's own check, on planted requests: a proof that names no origin, or another, fails; the signed one passes", async () => {
  const seen = serve();
  await DRIVERS["AndvariApi.signedLogin"]!(ORIGIN).catch(() => undefined);
  const one = proved(seen)[0]!;
  assert.ok(one, "the driver sent its proof");
  const withHeader = (value: string | null): Sent => {
    const h = Object.fromEntries(Object.entries(one.headers).filter(([k]) => k.toLowerCase() !== "x-andvari-origin"));
    return { ...one, headers: value === null ? h : { ...h, "X-Andvari-Origin": value } };
  };
  assert.deepEqual(namingFaults([withHeader(null)], ORIGIN), ["POST /api/v1/auth/login: names no origin"]);
  assert.deepEqual(namingFaults([withHeader("chrome-extension://abc")], ORIGIN), [`POST /api/v1/auth/login: names chrome-extension://abc, but its proof was signed for ${ORIGIN}`]);
  assert.equal(namingFaults([withHeader(`${ORIGIN}/`)], ORIGIN).length, 1);
  assert.deepEqual(namingFaults([withHeader(ORIGIN)], ORIGIN), []);
  assert.deepEqual(namingFaults([withHeader(ORIGIN)], PORTED), [`POST /api/v1/auth/login: the rig is wrong, this proof was not signed for ${PORTED}`]);
});

for (const base of [ORIGIN, PORTED]) {
  test(`every proof route of a client of ${base} names exactly that origin, the one its proof was signed for`, async () => {
    const faults: string[] = [];
    for (const [route, drive] of Object.entries(DRIVERS)) {
      const seen = serve();
      await drive(base).catch(() => undefined);
      if (proved(seen).length === 0) faults.push(`${route}: sent no proof (the driver is wrong)`);
      for (const f of namingFaults(seen, base)) faults.push(`${route}: ${f}`);
    }
    assert.deepEqual(faults, []);
  });
}

test("the moved answer to a login is the server's refusal, with its status and code, and the login is not sent again (green today: a guard)", async () => {
  const seen = serve(() => json(MOVED_STATUS, { error: MOVED_CODE, message: "error" }, { "cache-control": "no-store" }));
  const e = await new AndvariApi(ORIGIN, "1.0.0").signedLogin(EMAIL, NONCE, KEYS.secretKey.slice(), DEVICE).then(() => null, (x: unknown) => x as { status?: number; code?: string });
  assert.deepEqual([e?.status, e?.code], [MOVED_STATUS, MOVED_CODE]);
  assert.deepEqual(seen.map((s) => `${s.method} ${s.path}`), ["POST /api/v1/auth/login"]);
});
