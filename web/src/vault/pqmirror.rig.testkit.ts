import { readdirSync, readFileSync } from "node:fs";
import { join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { ApiError } from "../api/client";
import { memoryStorage, type KeyValue } from "../api/devicesecret";
import type { AccountStateResponseV2, LogAppendRequest, LogPage } from "../api/wire";
import { adAccountState } from "../crypto/ad";
import { toB64, toHexLower, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { accountKemFromIdentitySeed } from "../crypto/pqseam.testkit";
import { boxKeypairFromSeed, randomBytes, sha256Sync, signKeypairFromSeed } from "../crypto/provider";
import { fromB64Canonical } from "../crypto/trust/grammar";
import { parseLogEntry } from "../crypto/trust/vaultlog";
import { type AccountDocument, type ContactRecord, EMPTY_DOCUMENT, encodeDocument } from "./accountdoc";
import type { Person } from "./pqmirror.seam.testkit";

/*
 * Support for the mirror tests, with no placeholder: the people, a fake server that keeps vault logs, grant rows, meta
 * blobs and one sealed account state per account (as the session's own tests keep them), a storage that records every
 * write, and the forms a secret could take in text. Every product API used here exists at the commit these tests were
 * written against; the ones that move live in the seam.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

export const A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
export const B = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
export const C = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
export const PV_A = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";
export const PV_B = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
export const NOW = (): number => 1_763_164_800_000;

/** An account with its seed's keys and its real ML-KEM pair (the product's derivation, through the hybrid-seal seam). */
export async function person(userId: string): Promise<Person> {
  const seed = randomBytes(32);
  const kem = await accountKemFromIdentitySeed(seed);
  return { userId, seed, identity: boxKeypairFromSeed(seed), signing: signKeypairFromSeed(seed), uvk: randomBytes(32), kem: { ek: kem.ek, dk: kem.dk } };
}

export const b64 = (b: Uint8Array): string => toB64(b);
export const label = (name: string): string => toB64(utf8(name));

/** An account document holding [records] as its contacts. */
export function withContacts(...records: ContactRecord[]): AccountDocument {
  return { ...EMPTY_DOCUMENT, contacts: new Map(records.map((r) => [r.userId, r] as const)) };
}

/** A storage that keeps what it holds in a map and records every write and removal, in order. */
export function recordingStorage(): KeyValue & { readonly map: Map<string, string>; readonly writes: Array<[string, string]> } {
  const inner = memoryStorage();
  const writes: Array<[string, string]> = [];
  return {
    map: inner.map,
    writes,
    get: (k) => inner.get(k),
    set: (k, v) => {
      writes.push([k, v]);
      inner.set(k, v);
    },
    remove: (k) => {
      writes.push([k, ""]);
      inner.remove(k);
    },
  };
}

/** A copy of everything [s] holds, to compare before and after a step that must store nothing. */
export const snapshot = (s: { readonly map: Map<string, string> }): string => JSON.stringify([...s.map.entries()].sort((x, y) => (x[0] < y[0] ? -1 : x[0] > y[0] ? 1 : 0)));

/**
 * The server: vault logs, each account's grant row per vault, meta blobs, one sealed account state per account. Every
 * append request is counted and kept (`posted`) BEFORE the server decides on it; [failNext] makes the next append
 * fail with that error before anything is stored (an answer lost, or a refusal for now).
 */
export class Server {
  logs = new Map<string, string[]>();
  grants = new Map<string, Map<string, { wrappedVk: string; signedGrant: string | null }>>();
  metas = new Map<string, string>();
  states = new Map<string, { sealed: string | null; seq: number }>();
  posted: LogAppendRequest[] = [];
  selfWraps: Array<[string, string, string]> = [];
  failNext: ApiError | null = null;

  /** An error the client reads as "the answer was lost": the request may have arrived. */
  static lost(): ApiError {
    return new ApiError(0, "network", "offline");
  }

  /** An error the client reads as the server's own "not stored, try later". */
  static later(): ApiError {
    return new ApiError(429, "rate_limited", "later");
  }

  wireFor(userId: string) {
    const s = this;
    return {
      async logPage(vaultId: string, after: number | null): Promise<LogPage> {
        const all = s.logs.get(vaultId) ?? [];
        const last = all[all.length - 1];
        const head = last ? { seq: all.length - 1, hash: toHexLower(sha256Sync(fromB64Canonical(last)!)), at: 1 } : { seq: -1, hash: "", at: 0 };
        return { entries: all.slice(after === null ? 0 : after + 1), head, purged: null, deleted: null };
      },
      async appendLog(vaultId: string, req: LogAppendRequest) {
        s.posted.push(req);
        const fail = s.failNext;
        if (fail !== null) {
          s.failNext = null;
          throw fail;
        }
        const log = s.logs.get(vaultId) ?? [];
        s.logs.set(vaultId, [...log, req.entry]);
        if (req.metaBlob) s.metas.set(vaultId, req.metaBlob);
        const parsed = parseLogEntry(fromB64Canonical(req.entry)!);
        if (parsed.ok) {
          const e = parsed.value.entry;
          const rows = s.grants.get(vaultId) ?? new Map();
          if (e.kind === "genesis") rows.set(e.actor, { wrappedVk: req.wrappedVk ?? "", signedGrant: null });
          if (e.kind === "add") rows.set(e.member, { wrappedVk: "", signedGrant: req.grant ?? null });
          s.grants.set(vaultId, rows);
        }
        const all = s.logs.get(vaultId)!;
        return { rev: 1, head: { seq: all.length - 1, hash: toHexLower(sha256Sync(fromB64Canonical(req.entry)!)), at: 1 }, deleted: null };
      },
      async putSelfWrap(vaultId: string, wrappedVk: string) {
        s.selfWraps.push([userId, vaultId, wrappedVk]);
        const row = s.grants.get(vaultId)?.get(userId);
        if (row) row.wrappedVk = wrappedVk;
        return 1;
      },
      async accountState(): Promise<AccountStateResponseV2> {
        const st = s.states.get(userId) ?? { sealed: null, seq: 0 };
        return { sealedState: st.sealed, seq: st.seq };
      },
      async putAccountState(sealedState: string, baseSeq: number): Promise<AccountStateResponseV2> {
        const st = s.states.get(userId) ?? { sealed: null, seq: 0 };
        if (baseSeq !== st.seq) throw new ApiError(409, "stale_state", "stale");
        s.states.set(userId, { sealed: sealedState, seq: st.seq + 1 });
        return { sealedState, seq: st.seq + 1 };
      },
    };
  }

  /** Seeds [userId]'s served account state with [doc], sealed under [uvk] (before that account's session reads it). */
  seedState(userId: string, uvk: Uint8Array, doc: AccountDocument): void {
    this.states.set(userId, { sealed: toB64(seal(uvk, utf8(encodeDocument(userId, doc)), adAccountState(userId))), seq: 1 });
  }

  /** The grant row the server holds for [member] in [vaultId], or null. */
  grantOf(vaultId: string, member: string): string | null {
    return this.grants.get(vaultId)?.get(member)?.signedGrant ?? null;
  }

  /** The `add` entry of [member] in [vaultId]'s log, as posted (its grant id and time), or null. */
  addEntryOf(vaultId: string, member: string): { readonly grantId: string; readonly at: number; readonly memberKey: string } | null {
    for (const frame of this.logs.get(vaultId) ?? []) {
      const p = parseLogEntry(fromB64Canonical(frame)!);
      if (p.ok && p.value.entry.kind === "add" && p.value.entry.member === member) {
        const e = p.value.entry;
        return { grantId: e.grantId, at: e.at, memberKey: e.memberKey };
      }
    }
    return null;
  }
}

// ------------------------------------------------------------------ the forms a secret could take in text

const hexOf = (b: Uint8Array): string => toHexLower(b);

/**
 * Text forms of [secret] that a write of it would contain, whatever the writer chose and wherever in a longer value
 * the secret sat: standard and url-safe base64 of 24-byte windows at each of the three alignments, lowercase and
 * uppercase hex of a 24-byte window, and the comma list of its first 16 byte values (a JSON array of numbers).
 */
export function textForms(secret: Uint8Array): string[] {
  if (secret.length < 27) throw new Error("test: a secret this check reads must be at least 27 bytes");
  const out: string[] = [];
  for (const k of [0, 1, 2]) {
    const w = Buffer.from(secret.subarray(k, k + 24));
    out.push(w.toString("base64"), w.toString("base64url"));
  }
  const h = hexOf(secret.subarray(0, 24));
  out.push(h, h.toUpperCase());
  out.push(Array.from(secret.subarray(0, 16)).join(","));
  return out;
}

/** The names of [secrets] whose text forms appear in [text]. */
export function secretsIn(text: string, secrets: ReadonlyArray<readonly [string, Uint8Array]>): string[] {
  return secrets.filter(([, s]) => textForms(s).some((f) => text.includes(f))).map(([n]) => n);
}

/** The raw bytes of [secret] (a 24-byte window) inside [bytes]. */
export function bytesHold(bytes: Uint8Array, secret: Uint8Array): boolean {
  const w = secret.subarray(0, 24);
  outer: for (let i = 0; i + w.length <= bytes.length; i++) {
    for (let j = 0; j < w.length; j++) if (bytes[i + j] !== w[j]) continue outer;
    return true;
  }
  return false;
}

// ------------------------------------------------------------------ the web's product sources, for the source guards

const repoRoot = fileURLToPath(new URL("../../../", import.meta.url));

/** Every product source of the web vault (no test, test kit, seam, declaration or test fixture), by repository path. */
export function webProductSources(): Map<string, string> {
  const out = new Map<string, string>();
  const walk = (dir: string): void => {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      const p = join(dir, e.name);
      if (e.isDirectory()) {
        if (e.name !== "node_modules" && e.name !== "testing") walk(p);
        continue;
      }
      if (!/\.(ts|tsx)$/.test(e.name)) continue;
      if (/\.test\.tsx?$/.test(e.name) || /\.testkit\.ts$/.test(e.name) || /Seam\.ts$/.test(e.name) || /\.d\.ts$/.test(e.name)) continue;
      out.set(relative(repoRoot, p).split("\\").join("/"), readFileSync(p, "utf-8"));
    }
  };
  walk(join(repoRoot, "web/src"));
  return out;
}

/** [text] without its comments (block comments, and line comments that do not follow a colon or sit in a string). */
export function withoutComments(text: string): string {
  return text.replace(/\/\*[\s\S]*?\*\//g, " ").replace(/(^|[^:"'`\\])\/\/[^\n]*/gm, "$1");
}
