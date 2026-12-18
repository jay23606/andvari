// Every request on a proof the web vault sends names, in the origin header, the very origin its proof was signed for
// (spec 03 §2.1, "The named origin"), whatever origin served the page and whatever base the transport dials: a server
// that has moved can then answer such a proof with its one moved answer, which counts nothing, instead of checking it
// as a wrong password. The routes are found by a walk over the web app's main sources, from the functions that sign a
// proof, so a route added later has to pass here too. And the moved answer is the server's refusal, sent once.
//
// The names this file needs from the change are in api/originweb.seam.testkit.ts, and only there.
import { readdirSync, readFileSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";
import ts from "typescript";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { LOGIN, PROOF_HEADER, proofMessage, RECOVERY_COMMIT, RECOVERY_VERIFY } from "../crypto/authproof";
import { fromB64, utf8 } from "../crypto/bytes";
import { authSignKeypair } from "../crypto/keys";
import { signVerifyDetached } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { emailNorm } from "../crypto/trust/grammar";
import { closePage, openPage } from "../ui/dom.testkit";
import { ApiClient, ApiError } from "./client";
import { DeviceIdentity, memoryStorage } from "./devicesecret";
import { declaredOrigin, MOVED_CODE, MOVED_STATUS, PROOF_SIGNERS } from "./originweb.seam.testkit";
import { type Prover, WireApi } from "./wireclient";

/** The server's origin: what every proof here is signed for. */
const ORIGIN = "https://vault.example.org";
/** A page served from another origin than the server's (the base the page dials is set apart from it). */
const PAGE = "https://page.example.net";
/** A transport base that is not the origin the proof was signed for. */
const ELSEWHERE = "http://server";

const U1 = "11111111-1111-4111-8111-111111111111";
const D1 = "d0000000-0000-4000-8000-000000000001";
const EMAIL = "alice@example.com";
const KEY32 = "dmn5TI1-jtERdRVMZoWG5QFr3LXPGreVJcHDayMnGio";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const SALT = "c2FsdHNhbHRzYWx0c2FsdA";
const NONCE = "BwcH".repeat(10) + "Bwc";
const MK = new Uint8Array(32).fill(3);
const accountKeys = { kdfSalt: SALT, kdfParams: KDF, wrappedUvk: "AQEAAA", encryptedIdentitySeed: "AQEAAA", identityPub: KEY32, recoveryConfirmed: true, personalWrap: { vaultId: U1, wrappedVk: "AQEAAA" }, genesis: "YXZzAg" };
const session = { userId: U1, deviceId: D1, accessToken: "acc", refreshToken: "ref", accountKeys, role: "member", totpEnrolled: false, mustEnrollTotp: false };

/** One request as it was handed to fetch. [origin] is null for a request sent to the page's own origin (a relative address). */
interface Sent {
  readonly url: string;
  readonly origin: string | null;
  readonly path: string;
  readonly method: string;
  readonly text: string;
  readonly init: RequestInit;
}

const json = (body: unknown, status = 200, headers: Record<string, string> = {}) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", ...headers } });

/** What a plain server answers on each route a driver below reaches. */
function plainAnswer(s: Sent): Response {
  if (s.path.endsWith("/account/challenge")) return json({ nonce: NONCE, expiresAt: 4_102_444_800_000 });
  if (s.path.endsWith("/auth/prelogin")) return json({ kdfSalt: SALT, kdfParams: KDF, nonce: NONCE, expiresAt: 4_102_444_800_000 });
  if (s.path.endsWith("/auth/login") || s.path.endsWith("/recovery/self/commit")) return json(session);
  if (s.path.endsWith("/recovery/self/verify")) return json({ recoveryTicket: NONCE, userId: U1, recoveryWrappedUvk: "AQEAAA", encryptedIdentitySeed: "AQEAAA", identityPub: KEY32 });
  return new Response("ok", { status: 200, headers: { "Content-Type": "text/plain" } });
}

/** Plays fetch: records every request, and answers it with [answer] (the plain server unless it answers first). */
function serve(answer: (s: Sent) => Response | undefined = () => undefined): Sent[] {
  const seen: Sent[] = [];
  vi.stubGlobal("fetch", async (input: string | URL | Request, init: RequestInit = {}) => {
    const raw = typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
    const absolute = /^[a-z][a-z0-9+.-]*:\/\//i.test(raw);
    const u = new URL(raw, "https://relative.invalid");
    const s: Sent = { url: raw, origin: absolute ? u.origin : null, path: u.pathname, method: init.method ?? "GET", text: typeof init.body === "string" ? init.body : "", init };
    seen.push(s);
    return answer(s) ?? plainAnswer(s);
  });
  return seen;
}

const headerOf = (init: RequestInit, name: string): string | undefined => {
  const h = init.headers;
  if (h === undefined) return undefined;
  if (h instanceof Headers) return h.get(name) ?? undefined;
  const pairs: [string, string][] = Array.isArray(h) ? (h as [string, string][]) : Object.entries(h as Record<string, string>);
  return pairs.find(([k]) => k.toLowerCase() === name.toLowerCase())?.[1];
};

const proved = (seen: readonly Sent[]): Sent[] => seen.filter((s) => headerOf(s.init, PROOF_HEADER) !== undefined);

/** The keys every proof here is signed with: one sign-in key, a fresh copy of its secret for each call (a call zeroes it). */
interface Keys {
  readonly pub: Uint8Array;
  secret(): Uint8Array;
}
let keys: Keys;

/**
 * Whether [s]'s proof verifies, under the test's key, over M built with [origin], for one of the purposes of spec 03 §2.1
 * (the closed list) and one of the two subjects (the address's emailNorm, the session's userId), over the exact bytes sent.
 */
function signedFor(s: Sent, origin: string): boolean {
  const h = headerOf(s.init, PROOF_HEADER);
  if (h === undefined) return false;
  const [n, sig] = h.split(".");
  const pickup = /\/device-links\/([A-Za-z0-9_-]+)\/pickup$/.exec(s.path);
  const purposes = [LOGIN, RECOVERY_VERIFY, RECOVERY_COMMIT, "auth-key-upgrade", `reauth|${s.method}|${s.path}`, ...(pickup ? [`device-link-pickup|${pickup[1]}`] : [])];
  for (const purpose of purposes) {
    for (const subject of [emailNorm(EMAIL)!, U1]) {
      try {
        if (signVerifyDetached(keys.pub, fromB64(sig!), proofMessage(purpose, origin, subject, fromB64(n!), utf8(s.text)))) return true;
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
 * A proof that does not verify for [signedOrigin] at all is the rig's fault, said as such.
 */
function namingFaults(seen: readonly Sent[], signedOrigin: string): string[] {
  const faults: string[] = [];
  for (const s of proved(seen)) {
    const at = `${s.method} ${s.path}`;
    if (!signedFor(s, signedOrigin)) {
      faults.push(`${at}: the rig is wrong, this proof was not signed for ${signedOrigin}`);
      continue;
    }
    const named = declaredOrigin(s.init);
    if (named === null) faults.push(`${at}: names no origin`);
    else if (named !== signedOrigin) faults.push(`${at}: names ${named}, but its proof was signed for ${signedOrigin}`);
    else if (!signedFor(s, named)) faults.push(`${at}: its proof does not verify for the origin it names`);
  }
  return faults;
}

// ------------------------------------------------------------------ the walk: every route that reaches a signer

const SRC = fileURLToPath(new URL("../", import.meta.url));

/** The main sources: every .ts and .tsx file under src/ but tests, test kits, journeys and end-to-end tests. */
function mainSources(): string[] {
  const out: string[] = [];
  for (const e of readdirSync(SRC, { recursive: true, withFileTypes: true })) {
    if (!e.isFile() || !/\.tsx?$/.test(e.name)) continue;
    const rel = relative(SRC, join(e.parentPath, e.name)).split(sep).join("/");
    if (rel.startsWith("journeys/") || rel.startsWith("e2e/") || /\.(test|testkit)\.tsx?$/.test(e.name)) continue;
    out.push(rel);
  }
  return out.sort();
}

/** A function of a source: its key (`Class.name`, or `file#name` outside a class), whether it is open to callers, and what it calls. */
interface Fn {
  readonly key: string;
  readonly file: string;
  readonly cls: string | null;
  readonly name: string;
  readonly open: boolean;
  /** Bare calls by name (`f(...)`), calls on `this` (`this.f(...)`), and calls on any other object (`x.f(...)`). */
  readonly bare: Set<string>;
  readonly self: Set<string>;
  readonly other: Set<string>;
}

const hasModifier = (n: ts.Node, kind: ts.SyntaxKind): boolean => (ts.canHaveModifiers(n) ? (ts.getModifiers(n) ?? []).some((m) => m.kind === kind) : false);

/** Every function of the source [text] (named [file]), with the calls in its body, read by the TypeScript parser (comments never count). */
function functionsIn(file: string, text: string): Fn[] {
  const sf = ts.createSourceFile(file, text, ts.ScriptTarget.Latest, true, file.endsWith(".tsx") ? ts.ScriptKind.TSX : ts.ScriptKind.TS);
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
    out.push({ key: cls === null ? `${file}#${name}` : `${cls}.${name}`, file, cls, name, open, ...callsOf(body) });
  };
  const visit = (n: ts.Node): void => {
    if (ts.isClassDeclaration(n) && n.name) {
      for (const m of n.members) {
        const name = m.name && (ts.isIdentifier(m.name) || ts.isPrivateIdentifier(m.name) || ts.isStringLiteral(m.name)) ? m.name.text : null;
        if (name === null) continue;
        const open = !ts.isPrivateIdentifier(m.name!) && !hasModifier(m, ts.SyntaxKind.PrivateKeyword) && !hasModifier(m, ts.SyntaxKind.ProtectedKeyword);
        if (ts.isMethodDeclaration(m) || ts.isGetAccessorDeclaration(m) || ts.isConstructorDeclaration(m)) add(n.name.text, name, open, m.body);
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

/**
 * Every main source's functions, read and parsed once and shared by the cases that walk them: the cases only read the
 * list, and the sources do not change during a run. The parse is synchronous and covers all of src/, so it is the slow
 * part of these cases.
 */
let walked: Fn[] | undefined;
const webFunctions = (): Fn[] => (walked ??= mainSources().flatMap((rel) => functionsIn(rel, readFileSync(join(SRC, rel), "utf8"))));

/**
 * The time limit of a case that walks every main source (webFunctions). The parse never yields; it takes a few seconds
 * alone, and in a whole web run on a busy machine 31 s and 23 s were seen, past the default 30 s. The limit is set well
 * above that, and it still ends a run that hangs.
 */
const SOURCE_WALK_LIMIT_MS = 300_000;

// ------------------------------------------------------------------ the drivers: one call of each proof route

const prover = (): Prover => ({ signSecret: keys.secret(), userId: U1, origin: ORIGIN });

/**
 * One call of each proof route the walk finds, signed for {@link ORIGIN}. Its answer does not matter (a driver may end
 * in a refusal of the plain server's answer); what it sent does. A route the walk finds with no driver here fails the walk.
 */
const DRIVERS: Readonly<Record<string, (api: WireApi) => Promise<unknown>>> = {
  "WireApi.signedLogin": (api) => api.signedLogin(EMAIL, NONCE, keys.secret(), ORIGIN, "Firefox"),
  "WireApi.provedReauth": (api) => api.provedReauth("PUT", "/account/require-link", {}, { enabled: true }, keys.secret(), U1, ORIGIN),
  "WireApi.provedWithNonce": (api) => api.provedWithNonce("POST", "/recovery/self/verify", RECOVERY_VERIFY, emailNorm(EMAIL)!, NONCE, { email: EMAIL }, keys.secret(), ORIGIN),
  "WireApi.changePassword": (api) => api.changePassword({ newKdfSalt: SALT } as never, prover()),
  "WireApi.putRecovery": (api) => api.putRecovery({ recoveryChoice: "private" } as never, prover()),
  "WireApi.revokeDevice": (api) => api.revokeDevice(D1, prover()),
  "WireApi.setRequireLink": (api) => api.setRequireLink(true, prover()),
  "WireApi.totpSetup": (api) => api.totpSetup(prover()),
  "WireApi.totpDisable": (api) => api.totpDisable("123456", prover()),
  "WireApi.deleteAccountWithLeaves": (api) => api.deleteAccountWithLeaves({ confirmEmail: EMAIL, leaves: [] } as never, prover()),
  "WireApi.recoverySelfVerify": (api) => api.recoverySelfVerify(EMAIL, keys.secret(), ORIGIN),
  "WireApi.recoverySelfCommit": (api) => api.recoverySelfCommit(EMAIL, { recoveryTicket: NONCE, newKdfSalt: SALT } as never, keys.secret(), ORIGIN),
  "WireApi.recoverySelfSetup": (api) => api.recoverySelfSetup({ recoverySignPub: KEY32 } as never, prover()),
};

/** Runs [drive] over a transport of [base] (a session held), against the plain server; the requests it sent. */
async function sentBy(drive: (api: WireApi) => Promise<unknown>, base: string): Promise<Sent[]> {
  const seen = serve();
  const api = new WireApi(new ApiClient(base, { accessToken: "a", refreshToken: "r" }), new DeviceIdentity(memoryStorage()));
  await drive(api).catch(() => undefined);
  vi.unstubAllGlobals();
  return seen;
}

beforeAll(async () => {
  await initSodium();
  const kp = await authSignKeypair(MK);
  keys = { pub: kp.publicKey, secret: () => kp.privateKey.slice() };
});
afterEach(() => {
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

describe("the walk finds every proof route of the web app from the functions that sign a proof", () => {
  it("the routes it finds are exactly the routes this file drives: a route added later, with no driver here, fails", () => {
    const found = proofRoutesOf(webFunctions(), PROOF_SIGNERS);
    expect(found.length, "the walk found the routes (the signers are named in the seam and called in the sources)").toBeGreaterThan(0);
    expect(found).toEqual(Object.keys(DRIVERS).sort());
  }, SOURCE_WALK_LIMIT_MS);

  it("no main source builds a proof message outside a signer the seam names", () => {
    const outside = webFunctions()
      .filter((f) => !(f.cls === null && PROOF_SIGNERS.includes(f.name)) && (f.bare.has("proofMessage") || f.other.has("proofMessage")))
      .map((f) => f.key);
    expect(outside).toEqual([]);
  }, SOURCE_WALK_LIMIT_MS);

  it("the walk's own reader, on sample sources: a signer reached through a private helper, a comment, an exported function", () => {
    const sample = [
      "import { signProof } from './authproof';",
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
    expect(proofRoutesOf(functionsIn("sample.ts", sample), ["signProof"])).toEqual(["Api.later", "Api.open", "sample.ts#loose", "sample.ts#viaKept"]);
    expect(proofRoutesOf(functionsIn("none.ts", "// signProof(x)\nexport const a = () => 1;"), ["signProof"])).toEqual([]);
  });

  it("the walk's own check, on planted requests: a proof that names no origin, or the page's, or another, fails; the signed one passes", async () => {
    const seen = serve();
    const api = new WireApi(new ApiClient(ORIGIN, { accessToken: "a", refreshToken: "r" }), new DeviceIdentity(memoryStorage()));
    await api.setRequireLink(true, prover()).catch(() => undefined);
    const one = proved(seen)[0]!;
    const withHeader = (value: string | null): Sent => {
      const h = { ...(one.init.headers as Record<string, string>) };
      for (const k of Object.keys(h)) if (k.toLowerCase() === "x-andvari-origin") delete h[k];
      return { ...one, init: { ...one.init, headers: value === null ? h : { ...h, "X-Andvari-Origin": value } } };
    };
    expect(namingFaults([withHeader(null)], ORIGIN)).toEqual([`PUT /api/v1/account/require-link: names no origin`]);
    expect(namingFaults([withHeader(PAGE)], ORIGIN)).toEqual([`PUT /api/v1/account/require-link: names ${PAGE}, but its proof was signed for ${ORIGIN}`]);
    expect(namingFaults([withHeader(`${ORIGIN}/`)], ORIGIN)).toHaveLength(1);
    expect(namingFaults([withHeader(ORIGIN)], ORIGIN)).toEqual([]);
    expect(namingFaults([withHeader(ORIGIN)], PAGE)).toEqual([`PUT /api/v1/account/require-link: the rig is wrong, this proof was not signed for ${PAGE}`]);
  });
});

describe("every proof route names the origin its proof was signed for", () => {
  it("a page served by the server itself (the transport dials the page's own origin): every route, each proof naming the server's origin", async () => {
    await closePage();
    openPage(`${ORIGIN}/`);
    const faults: string[] = [];
    for (const [route, drive] of Object.entries(DRIVERS)) {
      const seen = await sentBy(drive, "");
      if (proved(seen).length === 0) faults.push(`${route}: sent no proof (the driver is wrong)`);
      for (const f of namingFaults(seen, ORIGIN)) faults.push(`${route}: ${f}`);
    }
    expect(faults).toEqual([]);
  });

  it("a page whose own origin is not the server's: every route, each proof naming the server's origin, never the page's", async () => {
    await closePage();
    openPage(`${PAGE}/`);
    expect(location.origin).toBe(PAGE);
    const faults: string[] = [];
    for (const [route, drive] of Object.entries(DRIVERS)) {
      const seen = await sentBy(drive, ORIGIN);
      if (proved(seen).length === 0) faults.push(`${route}: sent no proof (the driver is wrong)`);
      for (const s of proved(seen)) if (declaredOrigin(s.init) === PAGE) faults.push(`${route}: ${s.method} ${s.path} names the page's own origin`);
      for (const f of namingFaults(seen, ORIGIN)) faults.push(`${route}: ${f}`);
    }
    expect(faults).toEqual([]);
  });

  it("a proof signed for one origin over a transport that dials another: nothing is sent, or what is sent names the origin it was signed for, never a guess", async () => {
    await closePage();
    openPage(`${PAGE}/`);
    const faults: string[] = [];
    for (const [route, drive] of Object.entries(DRIVERS)) {
      const seen = await sentBy(drive, ELSEWHERE);
      for (const s of proved(seen)) {
        const named = declaredOrigin(s.init);
        if (named === ELSEWHERE || named === PAGE) faults.push(`${route}: ${s.method} ${s.path} names ${named}, a guess`);
      }
      for (const f of namingFaults(seen, ORIGIN)) faults.push(`${route}: ${f}`);
    }
    expect(faults).toEqual([]);
  });
});

describe("the moved answer is the server's refusal, sent once (green today: a guard)", () => {
  const moved = () => json({ error: MOVED_CODE, message: "error" }, MOVED_STATUS, { "Cache-Control": "no-store" });

  it("a sign-in proof answered with the moved answer: the refusal comes back with its status and code, and the login is not sent again", async () => {
    const seen = serve((s) => (s.path.endsWith("/auth/login") ? moved() : undefined));
    const api = new WireApi(new ApiClient(ORIGIN, null), new DeviceIdentity(memoryStorage()));
    const e = await api.signedLogin(EMAIL, NONCE, keys.secret(), ORIGIN, "Firefox").then(() => null, (x: unknown) => x);
    expect(e).toBeInstanceOf(ApiError);
    expect([(e as ApiError).status, (e as ApiError).code]).toEqual([MOVED_STATUS, MOVED_CODE]);
    expect(seen.map((s) => `${s.method} ${s.path}`)).toEqual(["POST /api/v1/auth/login"]);
    expect(seen.every((s) => s.origin === ORIGIN)).toBe(true);
  });

  it("a session proof answered with the moved answer: one challenge, one proof, no second try, nothing elsewhere", async () => {
    const seen = serve((s) => (s.path.endsWith("/account/require-link") ? moved() : undefined));
    const api = new WireApi(new ApiClient(ORIGIN, { accessToken: "a", refreshToken: "r" }), new DeviceIdentity(memoryStorage()));
    const e = await api.setRequireLink(true, prover()).then(() => null, (x: unknown) => x);
    expect(e).toBeInstanceOf(ApiError);
    expect([(e as ApiError).status, (e as ApiError).code]).toEqual([MOVED_STATUS, MOVED_CODE]);
    expect(seen.map((s) => `${s.method} ${s.path}`)).toEqual(["POST /api/v1/account/challenge", "PUT /api/v1/account/require-link"]);
    expect(seen.every((s) => s.origin === ORIGIN)).toBe(true);
  });
});
