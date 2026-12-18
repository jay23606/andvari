// Test support for the conflict-copy-with-files tests (copywithfiles.harness.test.ts). Not a test file, not bundled,
// not type-checked (tsconfig excludes src/testing). This is rig, NOT a seam: names are aligned only in
// copyfilesseam.ts.
//
// The world is the harness's own (testing/bgharness.ts): the REAL background.ts against fake storage, a fake browser
// and the harness's fake server, which this rig gives the real server's rules for files and conflicts (spec 03
// sections 5 and 9, spec 02 section 6):
// - a put whose base is older than the row is applied and the row is marked `conflict`; the displaced row comes back
//   as `serverItem`; a put at the row's own revision takes the mark off;
// - an upload (POST /api/v1/attachments/{id}?vaultId=&itemId=) is bound to the item it was sent for; an id another
//   item holds is refused 400 `attachment_id_taken`; a put naming a file the server does not hold, or holds for
//   another vault, is `rejected` `unknown_attachment`, one naming a file bound to ANOTHER item `rejected`
//   `attachment_mismatch`;
// - a download (GET /api/v1/attachments/{id}) of a file the server does not hold for this caller (gone, or
//   `withheld`) is answered 403 `no_grant`, never 404, as the real server hides it.
// The harness's own fetch carries no binary bodies, so the file routes are answered here, at the rig's origin only;
// everything else goes on to the harness.
//
// Refusal switches, each off by default: `withheld` (403 `no_grant` for a file's download), `faulty` (a status of the
// test's choosing for a file's download, such as 500), `unreachable` (no answer at all for a file's download),
// `refuseRow` (a row `rejected` for a reason), `refusePush` (a whole push answered with an HTTP refusal, nothing in
// it applied), `refuseUpload` (an upload answered with an HTTP refusal of the test's choosing, nothing stored),
// `loseAnswer` (a push the server applies whole, whose answer never reaches the worker: no answer at all) and `dropPush`
// (a push that never reaches the server: nothing applied, nothing in `sent`, no answer at all). `lift()` turns every one
// off.
//
// The journal, off by default: with `journal` on, a mutation id the server already applied (or applied over a newer row,
// `conflict`) is answered again from its journal and applied no more, as the real server answers a replayed mutation id.
//
// Earlier versions, always kept: a row that a put or another device's write replaces, or that a delete marks, is kept
// among its item's earlier versions (the newest ten, oldest first, each with the files it named), as the real server
// keeps a version at every write over a row. A put answered from the journal replaces nothing, so it keeps none.
//
// The versions route, as the real server answers it (spec 03 section 4): GET /api/v1/items/{id}/versions serves the
// earlier versions kept of an item the server holds, newest rev first, each as { rev, blob, formatVersion, archivedAt }
// (the time it was kept), all in one answer: the route has no pages. An item the server does not hold, or one of a vault
// this account holds no grant on, is answered 403 `no_grant`, as the real server answers both; a request with no session
// is answered 401 by the harness. `refuseVersions` (off by default; `lift()` turns it off) fails the read instead: a
// status and code of the test's choosing, or "offline" for no answer at all. The route leaves nothing in the trail.
//
// Holds, for a race: `hold(match)` keeps the first request of the file routes that `match` accepts unanswered until the
// test releases it, so a run of the worker's copy stands still at that download or upload while another device writes.
// A hold is not a refusal: `lift()` leaves it, and once released the request is answered as the switches say. A hold
// never released is a worker that stopped while it waited (see `restartWorker`).
//
// The trail, in order: `download:<id>`, `refused-download:<id>:<status or offline>`, `upload:<id>:<itemId>`,
// `refused-upload:<id>:<code>`, `held:<download or upload, as written here>`, `push-dropped`, `push-refused:<status>`,
// `<op>:<itemId>:<status>` per row (`replayed:<itemId>:<status>` for one answered from the journal), `answer-lost`,
// `unmarked:<itemId>`.
// `sent` holds every mutation that reached the server, refused or not.
//
// This file runs under Node's type stripping: no enums, no parameter properties, no namespaces.
import { strict as assert } from "node:assert";
import { reached, settle, signedInWorld, utf8 } from "./bgharness.ts";
import { adItem, fromB64, open, seal, toB64 } from "../crypto.ts";
import { openFile, sealFile } from "./copyfilebodies.ts";

export const TAB = 4;
export const SITE = "https://shop.example";
export const ITEM_NAME = "shop";
export const PASSPORT_NAME = "passport-scan.pdf";
export const RECEIPT_NAME = "receipt.png";
/** Two chunks (70 000 bytes) and one chunk: both chunk shapes of spec 02 section 6. */
export const PASSPORT = Uint8Array.from({ length: 70_000 }, (_, i) => (i * 7 + 3) & 0xff);
export const RECEIPT = Uint8Array.from({ length: 1_234 }, (_, i) => (i * 31 + 17) & 0xff);
/** The day the other version was written: its copy is named "shop (conflict 2026-11-30)". */
export const ELSEWHERE_AT = Date.UTC(2026, 10, 30, 12);
export const SAVED_HERE_PW = "shop-saved-here";
export const ELSEWHERE_PW = "shop-elsewhere";
export const ELSEWHERE_NOTES = "changed elsewhere";

export type Ref = { id: string; name: string; size: number; fileKey: string };
export type Doc = { type: string; name: string; notes?: string; login?: { username?: string; password?: string; uris?: string[] }; attachments?: Ref[] };
export type Row = {
  itemId: string;
  vaultId: string;
  rev: number;
  createdAt: number;
  updatedAt: number;
  deleted: boolean;
  conflict: boolean;
  formatVersion: number;
  attachmentIds: string[];
  blob: string;
};
export type Mutation = { mutationId: string; op: string; itemId: string; vaultId: string; baseItemRev: number; item?: { formatVersion: number; attachmentIds?: string[]; blob: string } };
type Held = { itemId: string; vaultId: string; body: Uint8Array };
type W = {
  popup: (m: { type: string; [k: string]: unknown }) => Promise<any>;
  page: (m: { type: string; [k: string]: unknown }, tab: number, origin: string) => Promise<any>;
  alarm: (name: string) => Promise<void>;
};

/** What a clash made: the login, its first file (both versions keep it) and the file only the other version added. */
export type Played = { itemId: string; passport: Ref; receipt: Ref };

/** A request of the file routes held unanswered (CopyRig.hold): [came] once it has come, [release] answers it. */
export type Hold = { came: boolean; release: () => void };

const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
const refuse = (status: number, code: string) => json(status, { error: code, message: code });
const same = (a: Uint8Array | null | undefined, b: Uint8Array) => a !== null && a !== undefined && a.length === b.length && a.every((v, i) => v === b[i]);
/** A copy's name as the clients write it: the item's name and the day of the version it holds. */
const copyName = (at: number): string => `${ITEM_NAME} (conflict ${new Date(at).toISOString().slice(0, 10)})`;

/** Worker lives this process started. The harness numbers them the same way, from 1, in World.start. */
let lives = 0;

/** The harness's own signed-in world, with no rig rules (its server applies every put); counted as a worker life. */
export async function plainSignedInWorld(): Promise<any> {
  const made = await signedInWorld();
  lives++;
  return made;
}

export class CopyRig {
  made: any = null;
  w: W = undefined as unknown as W;
  acct: any = null;
  vaultId = "";
  vk: Uint8Array = new Uint8Array(0);
  rows: Row[] = [];
  /** The worker life the rig drives now (the harness's number for it). */
  life = 0;
  /** The login every test clashes over, and its first file. */
  x = "";
  passport: Ref | undefined;
  readonly files = new Map<string, Held>();
  readonly withheld = new Set<string>();
  readonly faulty = new Map<string, number>();
  readonly unreachable = new Set<string>();
  refuseRow: ((m: Mutation) => string | null) | null = null;
  refusePush: ((ms: Mutation[]) => [number, string] | null) | null = null;
  /** An upload of the file [id] bound to [itemId] answered with this [status, code] instead, nothing stored. */
  refuseUpload: ((id: string, itemId: string) => [number, string] | null) | null = null;
  /** A push applied whole whose answer is then lost: the worker's request gets no answer at all. */
  loseAnswer: ((ms: Mutation[]) => boolean) | null = null;
  /** A push that never reaches the server: nothing applied, nothing in `sent`, and the worker's request gets no answer. */
  dropPush: ((ms: Mutation[]) => boolean) | null = null;
  /** A read of [itemId]'s versions answered with this [status, code] instead, or with no answer at all ("offline"). */
  refuseVersions: ((itemId: string) => [number, string] | "offline" | null) | null = null;
  /** The server's journal of applied mutation ids, kept only while this is on (see the header). */
  journal = false;
  private readonly journaled = new Map<string, Record<string, unknown>>();
  /** Each item's earlier versions, oldest first (see the header). */
  private readonly versions = new Map<string, Row[]>();
  /** When each earlier version was kept, by `<itemId>|<rev>`: its archive time on the versions route. */
  private readonly keptAt = new Map<string, number>();
  readonly trail: string[] = [];
  readonly sent: Mutation[] = [];
  /** The other device's version in the last clash startClash played (its text and the files it names). */
  otherVersion: Doc | undefined;
  private readonly holding: { match: (step: string) => boolean; hold: Hold; freed: Promise<void> }[] = [];
  private inner: typeof fetch | null = null;

  /** A signed-in worker whose personal vault holds the login "shop" for SITE with one file, PASSPORT. */
  static async make(): Promise<CopyRig> {
    const rig = new CopyRig();
    rig.made = await signedInWorld({
      setup: ({ acct }: any) => {
        rig.acct = acct;
        rig.vaultId = acct.personalVaultId;
        rig.vk = acct.vaultKeys.get(rig.vaultId);
        rig.rows = acct.items;
        rig.x = crypto.randomUUID();
        rig.passport = rig.file(rig.x, PASSPORT_NAME, PASSPORT);
        rig.write(rig.x, { type: "login", name: ITEM_NAME, login: { username: "alice", password: "shop-before", uris: [SITE] }, attachments: [rig.passport] }, 1);
      },
    });
    rig.life = ++lives;
    rig.w = rig.made.w as W;
    rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
      const versionsOf = m === "GET" ? /^\/api\/v1\/items\/([0-9a-f-]{36})\/versions$/.exec(path) : null;
      if (versionsOf !== null) {
        if (rig.made.server.account(headers?.authorization) === null) return null; // the harness answers 401
        return rig.versionsAnswer(versionsOf[1]!);
      }
      if (m !== "POST" || path !== "/api/v1/sync/push") return null;
      if (rig.made.server.account(headers?.authorization) === null) return null; // the harness answers 401
      return rig.push(body.mutations as Mutation[]);
    };
    rig.wrapFetch();
    await settle(40);
    return rig;
  }

  /** Every refusal switch off. */
  lift(): void {
    this.withheld.clear();
    this.faulty.clear();
    this.unreachable.clear();
    this.refuseRow = null;
    this.refusePush = null;
    this.refuseUpload = null;
    this.loseAnswer = null;
    this.dropPush = null;
    this.refuseVersions = null;
  }

  /**
   * The first request of the file routes whose step [match] accepts (`download:<id>`, or `upload:<id>:<itemId>`, as the
   * trail writes them) is held unanswered until the hold is released; it is then answered as the switches say.
   */
  hold(match: (step: string) => boolean): Hold {
    let free!: () => void;
    const freed = new Promise<void>((r) => (free = r));
    const hold: Hold = { came: false, release: () => free() };
    this.holding.push({ match, hold, freed });
    return hold;
  }

  /** Waits until [h] holds its request; fails the test with [what] if it has not come within the harness's bound. */
  async held(h: Hold, what: string): Promise<void> {
    await reached(() => h.came, what);
  }

  /** The answer of the next push that carries a put of a copy (a new item of the vault other than the login) is lost, once. */
  loseNextCopyPutAnswer(): void {
    let lost = false;
    this.loseAnswer = (ms) => {
      if (lost || !ms.some((m) => m.op === "put" && m.itemId !== this.x && m.baseItemRev === 0)) return false;
      lost = true;
      return true;
    };
  }

  /** A file of [itemId], sealed as spec 02 section 6 stores it under a fresh key, held by the server. */
  file(itemId: string, name: string, plain: Uint8Array): Ref {
    const id = crypto.randomUUID();
    const key = crypto.getRandomValues(new Uint8Array(32));
    this.files.set(id, { itemId, vaultId: this.vaultId, body: sealFile(plain.slice(), key) });
    return { id, name, size: plain.length, fileKey: toB64(key) };
  }

  /** Another device of this account writes [doc] as [itemId] straight onto the server. */
  write(itemId: string, doc: Doc, at = ELSEWHERE_AT): void {
    const prev = this.rows.find((r) => r.itemId === itemId);
    const row: Row = {
      itemId,
      vaultId: this.vaultId,
      rev: ++this.acct.rev,
      createdAt: prev?.createdAt ?? 1,
      updatedAt: at,
      deleted: false,
      conflict: false,
      formatVersion: 1,
      attachmentIds: (doc.attachments ?? []).map((a) => a.id),
      blob: toB64(seal(this.vk, utf8(JSON.stringify(doc)), adItem(this.vaultId, itemId, 1))),
    };
    if (prev) this.keepVersion(prev);
    if (prev) this.rows.splice(this.rows.indexOf(prev), 1, row);
    else this.rows.push(row);
  }

  /** The earlier versions the server keeps of [itemId], oldest first: copies, each with the files it named. */
  earlierVersions(itemId: string): Row[] {
    return structuredClone(this.versions.get(itemId) ?? []);
  }

  /** [row], about to be replaced or marked deleted, kept among its item's earlier versions (not a deletion mark). */
  private keepVersion(row: Row): void {
    if (row.deleted) return;
    const kept = [...(this.versions.get(row.itemId) ?? []), structuredClone(row)];
    this.versions.set(row.itemId, kept.slice(-10));
    this.keptAt.set(`${row.itemId}|${row.rev}`, Date.now());
  }

  /**
   * `GET /api/v1/items/{itemId}/versions`, answered as the header says: the earlier versions kept of [itemId], newest rev
   * first, in one answer; 403 `no_grant` for an item the server does not hold or one of a vault not granted to this
   * account; or as `refuseVersions` says.
   */
  private versionsAnswer(itemId: string): Response {
    const refused = this.refuseVersions?.(itemId) ?? null;
    if (refused === "offline") return Promise.reject(new TypeError("fetch failed")) as unknown as Response;
    if (refused !== null) return refuse(refused[0], refused[1]);
    const row = this.rows.find((r) => r.itemId === itemId);
    if (row === undefined || !this.granted(row.vaultId)) return refuse(403, "no_grant");
    const versions = [...(this.versions.get(itemId) ?? [])]
      .sort((a, b) => b.rev - a.rev)
      .map((v) => ({ rev: v.rev, blob: v.blob, formatVersion: v.formatVersion, archivedAt: this.keptAt.get(`${itemId}|${v.rev}`) ?? v.updatedAt }));
    return json(200, { itemId, versions });
  }

  openRow(row: Row): Doc {
    return JSON.parse(new TextDecoder().decode(open(this.vk, fromB64(row.blob), adItem(row.vaultId, row.itemId, row.formatVersion)))) as Doc;
  }

  /** The plaintext of [ref] as the server holds it, opened with the ref's own key; null when absent or it does not open. */
  plainOf(ref: Ref): Uint8Array | null {
    const body = this.files.get(ref.id)?.body;
    return body === undefined ? null : openFile(body, fromB64(ref.fileKey));
  }

  private bindingRefusal(m: Mutation): string | null {
    const ids = m.item?.attachmentIds ?? [];
    if (new Set(ids).size !== ids.length) return "duplicate_attachment";
    for (const id of ids) {
      const f = this.files.get(id);
      if (f === undefined || f.vaultId !== m.vaultId) return "unknown_attachment";
      if (f.itemId !== m.itemId) return "attachment_mismatch";
    }
    return null;
  }

  private push(mutations: Mutation[]): Response {
    // Never reaches the server: nothing applied, nothing in `sent`, and the worker's request gets no answer at all.
    if (this.dropPush?.(mutations) === true) {
      this.trail.push("push-dropped");
      return Promise.reject(new TypeError("fetch failed")) as unknown as Response;
    }
    this.sent.push(...structuredClone(mutations));
    const whole = this.refusePush?.(mutations) ?? null;
    if (whole !== null) {
      this.trail.push(`push-refused:${whole[0]}`);
      return refuse(whole[0], whole[1]);
    }
    const results = mutations.map((m) => {
      // With the journal on, a mutation id already applied is answered as it was the first time, and applied no more.
      const kept = this.journal ? this.journaled.get(m.mutationId) : undefined;
      if (kept !== undefined) {
        this.trail.push(`replayed:${m.itemId}:${String(kept.status)}`);
        return structuredClone(kept);
      }
      const prev = this.rows.find((r) => r.itemId === m.itemId);
      let result: Record<string, unknown>;
      if (m.op === "put" && m.item !== undefined) {
        const reason = this.refuseRow?.(m) ?? this.bindingRefusal(m);
        if (reason !== null) {
          result = { mutationId: m.mutationId, status: "rejected", reason };
        } else {
          const rev = ++this.acct.rev;
          const conflict = prev !== undefined && !prev.deleted && m.baseItemRev < prev.rev;
          const row: Row = { itemId: m.itemId, vaultId: m.vaultId, rev, createdAt: prev?.createdAt ?? Date.now(), updatedAt: Date.now(), deleted: false, conflict, formatVersion: m.item.formatVersion, attachmentIds: [...(m.item.attachmentIds ?? [])], blob: m.item.blob };
          if (prev) this.keepVersion(prev);
          if (prev) this.rows.splice(this.rows.indexOf(prev), 1, row);
          else this.rows.push(row);
          if (prev?.conflict === true && !conflict) this.trail.push(`unmarked:${m.itemId}`);
          result = conflict ? { mutationId: m.mutationId, status: "conflict", newItemRev: rev, serverItem: { ...prev, attachmentIds: [...prev!.attachmentIds] } } : { mutationId: m.mutationId, status: "applied", newItemRev: rev };
        }
      } else {
        if (prev) {
          this.keepVersion(prev);
          prev.deleted = true;
          prev.rev = ++this.acct.rev;
        }
        result = { mutationId: m.mutationId, status: "applied", newItemRev: this.acct.rev };
      }
      this.trail.push(`${m.op}:${m.itemId}:${String(result.status)}`);
      if (this.journal && (result.status === "applied" || result.status === "conflict")) this.journaled.set(m.mutationId, structuredClone(result));
      return result;
    });
    // Applied whole above; the answer is lost on its way back, so the worker's request gets no answer at all.
    if (this.loseAnswer?.(mutations) === true) {
      this.trail.push("answer-lost");
      return Promise.reject(new TypeError("fetch failed")) as unknown as Response;
    }
    return json(200, { rev: this.acct.rev, results });
  }

  /** The vaults this account holds a grant on: a file of any other vault is not held for it. */
  private granted(vaultId: string): boolean {
    return this.acct.vaultKeys.has(vaultId);
  }

  /** The file routes, at the rig's origin, answered with raw bytes; every other request goes on to the harness. */
  private wrapFetch(): void {
    const inner = globalThis.fetch;
    this.inner = inner;
    const origin = this.made.server.origin as string;
    globalThis.fetch = (async (input: string | URL | Request, init: RequestInit = {}) => {
      const req = input instanceof Request ? input : null;
      const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.href : input.url);
      const route = /^\/api\/v1\/attachments\/([0-9a-f-]{36})$/.exec(url.pathname);
      if (url.origin !== origin || route === null) return inner(input as string, init);
      const id = route[1]!;
      const method = (init.method ?? req?.method ?? "GET").toUpperCase();
      const auth = new Headers(init.headers ?? req?.headers ?? undefined).get("authorization");
      if (this.made.server.account(auth ?? undefined) === null) return refuse(401, "unauthorized");
      // A hold keeps this request unanswered until the test releases it; it is then answered as below.
      const step = method === "POST" ? `upload:${id}:${url.searchParams.get("itemId") ?? ""}` : `download:${id}`;
      const at = this.holding.findIndex((h) => h.match(step));
      if (at >= 0) {
        const h = this.holding.splice(at, 1)[0]!;
        this.trail.push(`held:${step}`);
        h.hold.came = true;
        await h.freed;
      }
      if (method === "POST") {
        const itemId = url.searchParams.get("itemId") ?? "";
        const vid = url.searchParams.get("vaultId") ?? "";
        const asked = this.refuseUpload?.(id, itemId) ?? null;
        if (asked !== null) {
          this.trail.push(`refused-upload:${id}:${asked[1]}`);
          return refuse(asked[0], asked[1]);
        }
        const had = this.files.get(id);
        const body = new Uint8Array(await new Response(init.body ?? (req ? await req.arrayBuffer() : null)).arrayBuffer());
        let code: string | null = null;
        if (!this.granted(vid)) code = "no_write_grant";
        else if (had !== undefined && had.vaultId !== vid) code = "no_grant";
        else if (had !== undefined && had.itemId !== itemId) code = "attachment_id_taken";
        // As the real server: a taken id is answered again only for the very same bytes (it compares their sha256).
        else if (had !== undefined && !(had.body.length === body.length && had.body.every((b, i) => b === body[i]))) code = "attachment_id_taken";
        if (code !== null) {
          this.trail.push(`refused-upload:${id}:${code}`);
          return refuse(code === "attachment_id_taken" ? 400 : 403, code);
        }
        if (had === undefined) this.files.set(id, { itemId, vaultId: vid, body });
        this.trail.push(`upload:${id}:${itemId}`);
        return json(200, { attachmentId: id, itemId, vaultId: vid, size: body.length, sha256: "", createdAt: Date.now() });
      }
      if (this.unreachable.has(id)) {
        this.trail.push(`refused-download:${id}:offline`);
        throw new TypeError("fetch failed");
      }
      const fault = this.faulty.get(id);
      if (fault !== undefined) {
        this.trail.push(`refused-download:${id}:${fault}`);
        return refuse(fault, "unavailable");
      }
      const f = this.files.get(id);
      if (f === undefined || this.withheld.has(id) || !this.granted(f.vaultId)) {
        this.trail.push(`refused-download:${id}:403`);
        return refuse(403, "no_grant");
      }
      this.trail.push(`download:${id}`);
      return new Response(f.body.slice(), { status: 200, headers: { "content-type": "application/octet-stream" } });
    }) as typeof fetch;
  }

  /** The fetch the harness installed, put back. */
  dispose(): void {
    if (this.inner !== null) globalThis.fetch = this.inner;
    this.inner = null;
  }

  /** A resync of the worker, [times] times, each one settled. */
  async sync(times = 1): Promise<void> {
    for (let i = 0; i < times; i++) {
      await this.w.alarm("resync");
      await settle(60);
    }
  }

  /** The browser stopped the worker and started it again: a new worker life over the same storage, file routes kept. */
  async restartWorker(): Promise<void> {
    this.dispose();
    this.w = (await this.made.world.start()) as W;
    this.life = ++lives;
    this.wrapFetch();
    await settle(60);
  }

  /** The module of the worker life the rig drives now (background.ts as the harness evaluated it for that life). */
  async bg(): Promise<any> {
    return import(`../background.ts?life=${this.life}`);
  }

  /**
   * The clash: another device of this account changes the login first (new text, and a second file RECEIPT beside
   * PASSPORT), then the worker saves a changed password captured on SITE from the revision it holds, so the server
   * applies the save and hands the other version back. [other] replaces the other device's version where given (its
   * files are then those it names). [arm] runs just before the save, to set the server's refusals. The save's own
   * answer is not judged. Then one resync.
   */
  async playClash(arm: (p: Played) => void = () => {}, other?: (p: Played) => Doc): Promise<Played> {
    const receipt = this.file(this.x, RECEIPT_NAME, RECEIPT);
    const played: Played = { itemId: this.x, passport: this.passport!, receipt };
    const doc: Doc = other?.(played) ?? { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [this.passport!, receipt] };
    this.write(this.x, doc);
    arm(played);
    await this.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW }, TAB, SITE);
    const offer = (await this.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
    await this.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, TAB, SITE);
    await settle(80);
    await this.sync();
    return played;
  }

  /**
   * The conflict road as the worker has it, used as the copy put path where the worker has no other: the clash above,
   * with the other device's version being [doc] (its text and exactly the files it names), so the worker puts a copy of
   * [doc] as that version names its files.
   */
  async copyThroughTheRoad(doc: Doc): Promise<void> {
    await this.playClash(() => {}, () => ({ ...doc, login: { ...doc.login, uris: [SITE] } }));
  }

  /**
   * The clash of playClash, with the save pressed and not awaited, and no resync after it: answers what was played and
   * the save's answer to come. The copy's first run goes on inside the save, so a test may hold it at a download or an
   * upload, or let it end, before it awaits that answer. [arm] and [other] as for playClash; the other device's version
   * is kept as `otherVersion`.
   */
  async startClash(arm: (p: Played) => void = () => {}, other?: (p: Played) => Doc): Promise<{ played: Played; saved: Promise<any> }> {
    const receipt = this.file(this.x, RECEIPT_NAME, RECEIPT);
    const played: Played = { itemId: this.x, passport: this.passport!, receipt };
    const doc: Doc = other?.(played) ?? { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [this.passport!, receipt] };
    this.otherVersion = structuredClone(doc);
    this.write(this.x, doc);
    arm(played);
    await this.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW }, TAB, SITE);
    const offer = (await this.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
    const saved = this.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, TAB, SITE);
    return { played, saved };
  }

  /** The live row of [itemId], if there is one. */
  rowOf(itemId: string): Row | undefined {
    return this.rows.find((r) => r.itemId === itemId && !r.deleted);
  }

  /**
   * Another device of this account writes its own copy under [copyId] straight onto the server: the login's live value
   * (the version saved here, which the server kept), its text only, named for today. It is the copy a device writes
   * that never had the other version.
   */
  writeWinnerCopy(copyId: string): Doc {
    const live = this.openRow(this.rowOf(this.x)!);
    const doc: Doc = { ...live, name: copyName(Date.now()), attachments: [] };
    this.write(copyId, doc, Date.now());
    return doc;
  }

  /**
   * Another device of this account writes under [copyId] a whole copy of the other version of the last clash
   * (`otherVersion`): its text and each of its files, every file uploaded again by that device under a fresh id of its
   * own (never one derived from the copy id), bound to the copy, under a fresh file key. It is the copy a device writes
   * from the item's history.
   */
  writeFullCopy(copyId: string): Doc {
    const other = this.otherVersion!;
    const refs = (other.attachments ?? []).map((a) => this.file(copyId, a.name, this.plainOf(a)!));
    const doc: Doc = { ...other, name: copyName(ELSEWHERE_AT), attachments: refs };
    this.write(copyId, doc, Date.now());
    return doc;
  }

  /** Live rows of the vault other than the login: a copy, or anything standing in its place. */
  others(): Row[] {
    return this.rows.filter((r) => r.itemId !== this.x && r.vaultId === this.vaultId && !r.deleted);
  }

  namesOf(rows: Row[]): string[] {
    return rows.map((r) => {
      try {
        return this.openRow(r).name;
      } catch {
        return "(does not open)";
      }
    });
  }

  marked(): boolean {
    return this.rows.find((r) => r.itemId === this.x)!.conflict;
  }

  /** Every put of an item other than the login that reached the server (refused or not), from index [sinceSent] of `sent`. */
  copyPuts(sinceSent = 0): Mutation[] {
    return this.sent.slice(sinceSent).filter((m) => m.op === "put" && m.itemId !== this.x);
  }

  /** The puts of a copy that named a file of the version it copies (one of [p]'s two files). */
  copyPutsNamingSourceFiles(p: Played): Mutation[] {
    return this.copyPuts().filter((m) => (m.item?.attachmentIds ?? []).some((id) => id === p.passport.id || id === p.receipt.id));
  }

  /** Anything of a copy that reached the server from [sinceTrail]/[sinceSent]: a put of another item, or an upload for one. */
  copyTraffic(sinceTrail: number, sinceSent: number): string[] {
    const ups = this.trail.slice(sinceTrail).filter((t) => t.startsWith("upload:") && !t.endsWith(`:${this.x}`));
    return [...ups, ...this.copyPuts(sinceSent).map((m) => `put:${m.itemId}:[${(m.item?.attachmentIds ?? []).join(",")}]`)];
  }

  carriesLosingText(doc: { notes?: string; login?: { password?: string } } | null | undefined): boolean {
    return doc?.login?.password === ELSEWHERE_PW && doc?.notes === ELSEWHERE_NOTES;
  }

  /** The login is the version saved here: its password, its own file only, still bound to it; no file was deleted. */
  assertWinnerKept(p: Played, why: string): void {
    this.assertLoginKept(p, why);
    for (const row2 of this.others()) assert.notEqual(this.openRow(row2).login?.password, SAVED_HERE_PW, `the version saved here is never copied in the other one's place (${why})`);
  }

  /** The login part of assertWinnerKept alone, for a race where another device's copy of the live value may stand. */
  assertLoginKept(p: Played, why: string): void {
    const row = this.rows.find((r) => r.itemId === p.itemId)!;
    assert.equal(this.openRow(row).login?.password, SAVED_HERE_PW, `the login holds the password saved here (${why})`);
    assert.deepEqual(row.attachmentIds, [p.passport.id], `and names its own file, and only it (${why})`);
    assert.equal(this.files.get(p.passport.id)?.itemId, p.itemId, `which is still bound to it (${why})`);
    for (const ref of [p.passport, p.receipt]) assert.ok(this.files.has(ref.id), `the worker deleted no file: ${ref.name} (${why})`);
  }

  /**
   * Exactly one copy landed: the other version's text, named "shop (conflict ...)", its row naming exactly the files its
   * document names, which are [expected] by name and no other; each a fresh id bound to the copy, opening under the
   * copy's own file key to the other version's bytes, read then uploaded before the copy's one applied put; and if the
   * mark came off, it came off only after that put.
   */
  assertCopyLanded(p: Played, expected: Map<string, Uint8Array>, why: string): { row: Row; doc: Doc } {
    const others = this.others();
    assert.equal(others.length, 1, `exactly one copy landed (${why}): ${JSON.stringify(this.namesOf(others))}; trail ${this.trail.join(" ")}`);
    const row = others[0]!;
    const doc = this.openRow(row);
    assert.ok(doc.name.startsWith(`${ITEM_NAME} (conflict `), `${doc.name} (${why})`);
    assert.ok(this.carriesLosingText(doc), `the copy carries the other version's text (${why})`);
    const refs = doc.attachments ?? [];
    assert.deepEqual(row.attachmentIds, refs.map((a) => a.id), `the copy's row names exactly the files its document names (${why})`);
    assert.deepEqual(refs.map((a) => a.name).sort(), [...expected.keys()].sort(), `the copy's files (${why})`);
    const t = this.trail;
    const put = t.indexOf(`put:${row.itemId}:applied`);
    assert.ok(put >= 0 && t.filter((e) => e === `put:${row.itemId}:applied`).length === 1, `the copy was applied once (${why}): ${t.join(" ")}`);
    for (const ref of refs) {
      const original = [p.passport, p.receipt].find((o) => o.name === ref.name)!;
      assert.ok(ref.id !== p.passport.id && ref.id !== p.receipt.id, `${ref.name}: a fresh id (${why})`);
      assert.equal(this.files.get(ref.id)?.itemId, row.itemId, `${ref.name}: bound to the copy itself (${why})`);
      assert.ok(same(this.plainOf(ref), expected.get(ref.name)!), `${ref.name}: opens under the copy's own file key, byte for byte the other version's file (${why})`);
      let up = -1;
      for (let i = 0; i < put; i++) if (t[i] === `upload:${ref.id}:${row.itemId}`) up = i;
      const read = t.indexOf(`download:${original.id}`);
      assert.ok(read >= 0 && read < up, `${ref.name}: read, then uploaded, then the copy put (${why}): ${t.join(" ")}`);
    }
    const unmarked = t.indexOf(`unmarked:${p.itemId}`);
    assert.ok(unmarked === -1 || unmarked > put, `the mark came off only after the copy was applied (${why}): ${t.join(" ")}`);
    return { row, doc };
  }

  /** Whether [doc] holds the other version's fields: its password, notes, user name and site. */
  carriesOtherFields(doc: Doc | null | undefined): boolean {
    return doc?.type === "login" && doc.login?.username === "alice" && doc.login?.password === ELSEWHERE_PW && doc.notes === ELSEWHERE_NOTES && JSON.stringify(doc.login?.uris ?? []) === JSON.stringify([SITE]);
  }

  /** What [doc] holds, in a few words, for a message. */
  whatItHolds(doc: Doc | null | undefined): string {
    if (doc === null || doc === undefined) return "nothing";
    const pw = doc.login?.password === SAVED_HERE_PW ? "the password saved here" : doc.login?.password === ELSEWHERE_PW ? "the other version's password" : "another password";
    return `${pw} and ${(doc.attachments ?? []).length} file(s), named ${JSON.stringify(doc.name)}`;
  }

  /**
   * The end of every race over the copy id, whoever wrote the copy: exactly one copy, under [copyId], holding the other
   * version's fields and each of its files named in [expected], and no other; its row naming exactly the files its
   * document names; each file under an id other than its source's, bound to the copy, opening under the file key the
   * copy names to the other version's bytes.
   */
  assertOneCopyOfTheOtherVersion(p: Played, copyId: string, expected: Map<string, Uint8Array>, why: string): { row: Row; doc: Doc } {
    const others = this.others();
    assert.deepEqual(others.map((r) => r.itemId), [copyId], `exactly one copy, under the copy id (${why}): ${JSON.stringify(this.namesOf(others))}; trail ${this.trail.join(" ")}`);
    const row = others[0]!;
    return { row, doc: this.assertHoldsTheOtherVersion(p, copyId, row, expected, why) };
  }

  /**
   * [row], the live row of the copy [copyId] or one of its earlier versions, holds the other version's fields and each
   * of its files named in [expected], and no other, as assertOneCopyOfTheOtherVersion says; answers its document.
   */
  assertHoldsTheOtherVersion(p: Played, copyId: string, row: Row, expected: Map<string, Uint8Array>, why: string): Doc {
    const doc = this.openRow(row);
    assert.ok(this.carriesOtherFields(doc), `the copy holds the other version's fields (${why}): it holds ${this.whatItHolds(doc)}; trail ${this.trail.join(" ")}`);
    assert.ok(doc.name.startsWith(`${ITEM_NAME} (conflict `), `${doc.name} (${why})`);
    const refs = doc.attachments ?? [];
    assert.deepEqual(row.attachmentIds, refs.map((a) => a.id), `the copy's row names exactly the files its document names (${why})`);
    assert.deepEqual(refs.map((a) => a.name).sort(), [...expected.keys()].sort(), `the copy's files (${why}): trail ${this.trail.join(" ")}`);
    for (const ref of refs) {
      assert.ok(ref.id !== p.passport.id && ref.id !== p.receipt.id, `${ref.name}: an id of the copy's own, not its source's (${why})`);
      assert.equal(this.files.get(ref.id)?.itemId, copyId, `${ref.name}: bound to the copy (${why})`);
      assert.ok(same(this.plainOf(ref), expected.get(ref.name)!), `${ref.name}: opens under the copy's file key, byte for byte the other version's file (${why})`);
    }
    return doc;
  }
}
