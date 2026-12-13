// Rig for the tests of what the browser keeps of the web vault. No placeholder lives here (the seam is webCacheSeam.ts);
// nothing in this file changes without a written security review.
import { createHash } from "node:crypto";

/** A storage area (localStorage, sessionStorage) held in memory, as the other web tests make it. */
export function memoryWebStorage(): Storage {
  const m = new Map<string, string>();
  return {
    get length() {
      return m.size;
    },
    clear: () => m.clear(),
    getItem: (k: string) => m.get(k) ?? null,
    key: (i: number) => [...m.keys()][i] ?? null,
    removeItem: (k: string) => void m.delete(k),
    setItem: (k: string, v: string) => void m.set(k, v),
  } as Storage;
}

type Stored = { readonly url: string; readonly method: string; readonly body: string; readonly status: number; readonly headers: [string, string][] };

const urlOf = (req: RequestInfo | URL): string => (typeof req === "string" ? req : req instanceof URL ? req.href : req.url);
const methodOf = (req: RequestInfo | URL): string => (typeof req === "string" || req instanceof URL ? "GET" : req.method);

/** One cache of [FakeCacheStorage]: requests by URL and method, each with the answer stored for it (its text). */
export class FakeCache {
  readonly entries = new Map<string, Stored>();

  private static key(url: string, method: string): string {
    return `${method} ${url}`;
  }

  async put(req: RequestInfo | URL, resp: Response): Promise<void> {
    const url = urlOf(req);
    const method = methodOf(req);
    const headers: [string, string][] = [];
    resp.headers.forEach((v, k) => headers.push([k, v]));
    this.entries.set(FakeCache.key(url, method), { url, method, body: await resp.text(), status: resp.status, headers });
  }

  async match(req: RequestInfo | URL): Promise<Response | undefined> {
    const e = this.entries.get(FakeCache.key(urlOf(req), methodOf(req)));
    return e === undefined ? undefined : new Response(e.body, { status: e.status, headers: e.headers });
  }

  async matchAll(req?: RequestInfo | URL): Promise<Response[]> {
    const all = [...this.entries.values()].filter((e) => req === undefined || e.url === urlOf(req));
    return all.map((e) => new Response(e.body, { status: e.status, headers: e.headers }));
  }

  async keys(): Promise<Request[]> {
    return [...this.entries.values()].map((e) => new Request(e.url, { method: e.method }));
  }

  async delete(req: RequestInfo | URL): Promise<boolean> {
    return this.entries.delete(FakeCache.key(urlOf(req), methodOf(req)));
  }

  async add(): Promise<void> {
    throw new Error("the rig's cache stores only what a test puts in it");
  }

  async addAll(): Promise<void> {
    throw new Error("the rig's cache stores only what a test puts in it");
  }
}

/**
 * The browser's Cache Storage for the vault's origin (the `caches` global), in memory: what a service worker or a page
 * script of this origin may have put there. Every method a page can call is here; [calls] records which were called.
 */
export class FakeCacheStorage {
  readonly byName = new Map<string, FakeCache>();
  readonly calls: string[] = [];

  async open(name: string): Promise<FakeCache> {
    this.calls.push(`open ${name}`);
    let c = this.byName.get(name);
    if (c === undefined) {
      c = new FakeCache();
      this.byName.set(name, c);
    }
    return c;
  }

  async has(name: string): Promise<boolean> {
    this.calls.push(`has ${name}`);
    return this.byName.has(name);
  }

  async delete(name: string): Promise<boolean> {
    this.calls.push(`delete ${name}`);
    return this.byName.delete(name);
  }

  async keys(): Promise<string[]> {
    this.calls.push("keys");
    return [...this.byName.keys()];
  }

  async match(req: RequestInfo | URL): Promise<Response | undefined> {
    for (const c of this.byName.values()) {
      const r = await c.match(req);
      if (r !== undefined) return r;
    }
    return undefined;
  }
}

/** Words that stand for the account's sealed data in the answers the rig stores. */
export const SEALED_MARKS = ["sealed-vault-mark", "wrapped-key-mark", "sealed-state-mark"] as const;

/**
 * Cache Storage as a browser may hold it for the vault's [origin] after the account was used there: one cache with
 * three API answers (the sync, the account's keys, its state), each carrying one of [SEALED_MARKS], and one cache
 * with an app file only.
 */
export async function seededCacheStorage(origin: string): Promise<FakeCacheStorage> {
  const cs = new FakeCacheStorage();
  const api = await cs.open("api-answers");
  const json = (mark: string) => new Response(JSON.stringify({ blob: mark }), { status: 200, headers: { "Content-Type": "application/json" } });
  await api.put(`${origin}/api/v1/sync?since=0`, json(SEALED_MARKS[0]));
  await api.put(`${origin}/api/v1/account/keys`, json(SEALED_MARKS[1]));
  await api.put(`${origin}/api/v1/account/state`, json(SEALED_MARKS[2]));
  const files = await cs.open("app-files");
  await files.put(`${origin}/assets/index.abcd.js`, new Response("console.log(1)", { status: 200 }));
  cs.calls.length = 0;
  return cs;
}

/** Every entry left in [cs] that is an answer of the API or carries one of [SEALED_MARKS], one line each. */
export function accountDataLeft(cs: FakeCacheStorage): string[] {
  const out: string[] = [];
  for (const [name, c] of cs.byName) {
    for (const e of c.entries.values()) {
      if (new URL(e.url).pathname.startsWith("/api/") || SEALED_MARKS.some((m) => e.body.includes(m))) out.push(`${name}: ${e.method} ${e.url}`);
    }
  }
  return out.sort();
}

/** The base64 SHA-384 of [bytes], as an integrity value names it. */
export function sha384(bytes: Uint8Array): string {
  return createHash("sha384").update(bytes).digest("base64");
}

/**
 * What a browser decides for a file whose tag carries [integrity] (the Subresource Integrity rules): the strongest
 * hash named (sha512 over sha384 over sha256) must equal one of the values given for it. A value with no hash the
 * browser knows checks nothing (true); a tag with no value checks nothing either, which the tests refuse on their own.
 */
export function browserAccepts(integrity: string, bytes: Uint8Array): boolean {
  const order = ["sha256", "sha384", "sha512"];
  const named = integrity
    .trim()
    .split(/\s+/)
    .map((t) => t.split("?")[0]!)
    .map((t) => ({ alg: t.slice(0, t.indexOf("-")), value: t.slice(t.indexOf("-") + 1) }))
    .filter((t) => order.includes(t.alg));
  if (named.length === 0) return true;
  const strongest = named.reduce((a, b) => (order.indexOf(b.alg) > order.indexOf(a.alg) ? b : a)).alg;
  const digest = createHash(strongest).update(bytes).digest("base64");
  return named.some((t) => t.alg === strongest && t.value === digest);
}

/** A tag of a built page that loads a file: what it is, the file's path in the build (no leading slash), its integrity. */
export interface LoadingTag {
  readonly tag: string;
  readonly kind: "script" | "modulepreload" | "stylesheet";
  readonly path: string;
  readonly integrity: string | null;
}

/** The value of attribute [name] in the opening tag [tag], or null. */
function attr(tag: string, name: string): string | null {
  const m = tag.match(new RegExp(`\\s${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)'|([^\\s>]+))`, "i"));
  return m === null ? null : (m[1] ?? m[2] ?? m[3] ?? "");
}

/** Every `<script src>` and every `<link rel="modulepreload" | "stylesheet">` of [page] that loads a same-origin file. */
export function loadingTags(page: string): LoadingTag[] {
  const out: LoadingTag[] = [];
  for (const m of page.matchAll(/<script\b[^>]*>/gi)) {
    const src = attr(m[0], "src");
    if (src !== null) out.push({ tag: m[0], kind: "script", path: src.replace(/^\.?\//, ""), integrity: attr(m[0], "integrity") });
  }
  for (const m of page.matchAll(/<link\b[^>]*>/gi)) {
    const rel = (attr(m[0], "rel") ?? "").toLowerCase();
    const href = attr(m[0], "href");
    if (href === null || (rel !== "modulepreload" && rel !== "stylesheet")) continue;
    out.push({ tag: m[0], kind: rel === "modulepreload" ? "modulepreload" : "stylesheet", path: href.replace(/^\.?\//, ""), integrity: attr(m[0], "integrity") });
  }
  return out;
}
