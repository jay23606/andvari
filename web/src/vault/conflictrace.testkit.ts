// Two browsers of one account racing on a conflict copy of an item with files, over the real VaultStore
// (store.conflict-copy-race.test.ts). RaceServer is ConflictFilesServer (conflictfiles.testkit.ts: the real server's rules
// for files and conflicts) with what a second device of the same account needs, as the real server keeps it:
// - each browser's calls carry its device. The server's journal of answered rows (spec 03 §5) is kept per device: a row a
//   device sends again under a mutation id it was answered `applied` or `conflict` for gets that first answer and applies
//   nothing (trail `replayed:<op>:<itemId>:<status>`); the same mutation id from two devices is two rows;
// - the item's history is kept (keepsTrash) and served at every read, newest first.
// Switches, each off by default. For one device: a download answered with a fault (faultyOn) or served with one byte
// changed so that it does not open (garbledOn), a put row refused (refuseRowOn), a push applied and its answer lost
// (loseAnswerOf), no answer to anything (offlineDevices). For every device: an item whose history is no longer kept
// (historyNotKept: its read answers no versions), a read of the history answered with a fault (historyFault: its status,
// 404 with `not_found`, 403 with `no_grant`, any other with `unavailable`) or with nothing (historyUnreachable).
// Beside the trail of ConflictFilesServer it records `garbled-download:<id>`, `refused-download:<id>:<status>`,
// `refused-upload:<id>:<itemId>:<code>`, `versions:<itemId>`, `refused-versions:<itemId>:<status>`, `answer-lost` and
// `offline:<device>`, and each entry again under the device whose call added it (trailOf). onCall runs a test's step once
// a device's call is handled and before its answer goes back to that device.
import { expect } from "vitest";
import { ApiError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AttachmentRef, ItemVersion, Mutation, MutationResult, PushResponse, SyncResponse, WireItem } from "../api/types";
import { toHexLower, utf8 } from "../crypto/bytes";
import { sha256Sync } from "../crypto/provider";
import {
  BASE_DOC,
  carriesLosingText,
  carriesWinningText,
  ConflictFilesServer,
  type ConflictFile,
  liveRows,
  LOSING_DOC,
  openRow,
  PASSPORT,
  plainOnServer,
  RECEIPT,
  refFor,
  WINNING_DOC,
} from "./conflictfiles.testkit";
import { ALICE, BOB, browser, type Browser, contact, freshDb, listed, noticesOf, person } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import type { PendingUpload } from "./store";

/** The device of the browser whose save wins (Bob's first browser, its copy at rest), and the account's second device. */
export const THIS_DEVICE = "this-device";
export const OTHER_DEVICE = "other-device";

/** One row of a device's push as the server decided it; replayed: answered from that device's journal, nothing applied. */
export interface PushedRow {
  device: string;
  m: Mutation;
  status: string;
  replayed: boolean;
}

export class RaceServer extends ConflictFilesServer {
  /** The device the next browser made on this server is; while null, Bob's browsers are THIS_DEVICE and Alice's her own id. */
  nextDevice: string | null = null;
  /** Each device's journal: mutation id to the first answer the server gave it. */
  readonly journals = new Map<string, Map<string, MutationResult>>();
  /** Every row of every push, in order, with the device that sent it. */
  readonly pushedRows: PushedRow[] = [];
  /** Each conflicting put the server applied, in order: the item, and the revision it was stored and marked at. */
  readonly conflicts: [string, number][] = [];
  /** The trail entries each device's calls added, by device. */
  readonly trailBy = new Map<string, string[]>();
  readonly historyNotKept = new Set<string>();
  historyFault: number | null = null;
  historyUnreachable = false;
  /** `<device>|<file id>` to the status that device's download of that file is answered with. */
  readonly faultyOn = new Map<string, number>();
  /** `<device>|<file id>`: that device's download of that file is served with its last byte changed. */
  readonly garbledOn = new Set<string>();
  refuseRowOn: ((device: string, m: Mutation) => string | null) | null = null;
  loseAnswerOf: ((device: string, ms: Mutation[]) => boolean) | null = null;
  readonly offlineDevices = new Set<string>();
  onCall: ((device: string, entry: string) => Promise<void>) | null = null;

  constructor() {
    super();
    this.keepsTrash = true;
  }

  trailOf(device: string): string[] {
    return [...(this.trailBy.get(device) ?? [])];
  }

  /** The revision the server stored [itemId] at, marked, the first time a put over it conflicted. */
  markedRevOf(itemId: string): number | undefined {
    return this.conflicts.find(([id]) => id === itemId)?.[1];
  }

  /** The rows of [device] that put a new item [itemId] (base revision 0) and that the server applied, as `applied` or `conflict`. */
  newItemPutsTaken(device: string, itemId: string): PushedRow[] {
    return this.pushedRows.filter((p) => p.device === device && !p.replayed && p.m.op === "put" && p.m.itemId === itemId && p.m.baseItemRev === 0 && (p.status === "applied" || p.status === "conflict"));
  }

  override wireFor(userId: string) {
    const base = super.wireFor(userId);
    const device = this.nextDevice ?? (userId === BOB ? THIS_DEVICE : userId);
    this.nextDevice = null;
    const s = this;
    const journal = s.journals.get(device) ?? new Map<string, MutationResult>();
    s.journals.set(device, journal);
    // One call of this device: what it added to the trail is this device's; the test's step runs before the answer.
    const call = async <T>(body: () => Promise<T>): Promise<T> => {
      const mark = s.trail.length;
      let failure: { e: unknown } | null = null;
      let value: T | undefined;
      try {
        if (s.offlineDevices.has(device)) {
          s.trail.push(`offline:${device}`);
          throw new TypeError("Failed to fetch");
        }
        value = await body();
      } catch (e) {
        failure = { e };
      }
      const added = s.trail.slice(mark);
      s.trailBy.set(device, [...(s.trailBy.get(device) ?? []), ...added]);
      for (const entry of added) await s.onCall?.(device, entry);
      if (failure !== null) throw failure.e;
      return value as T;
    };
    return {
      ...base,
      sync: (since: number): Promise<SyncResponse> => call(() => base.sync(since)),
      itemVersions: (itemId: string): Promise<{ itemId: string; versions: ItemVersion[] }> =>
        call(async () => {
          if (s.historyUnreachable) {
            s.trail.push(`refused-versions:${itemId}:offline`);
            throw new TypeError("Failed to fetch");
          }
          if (s.historyFault !== null) {
            s.trail.push(`refused-versions:${itemId}:${s.historyFault}`);
            const code = s.historyFault === 404 ? "not_found" : s.historyFault === 403 ? "no_grant" : "unavailable";
            throw new ApiError(s.historyFault, code, code);
          }
          s.trail.push(`versions:${itemId}`);
          if (s.historyNotKept.has(itemId)) return { itemId, versions: [] };
          return base.itemVersions(itemId);
        }),
      pushMutations: (mutations: Mutation[]): Promise<PushResponse> =>
        call(async () => {
          const again = new Set(mutations.filter((m) => journal.has(m.mutationId)).map((m) => m.mutationId));
          const shared = s.pushed;
          const refuse = s.refuseRowOn;
          s.pushed = journal;
          s.refuseRowFor = refuse === null ? null : (m: Mutation) => refuse(device, m);
          let resp: PushResponse;
          try {
            resp = await base.pushMutations(mutations);
          } finally {
            s.pushed = shared;
            s.refuseRowFor = null;
          }
          for (const m of mutations) {
            const r = resp.results.find((x) => x.mutationId === m.mutationId);
            if (r === undefined) continue;
            const replayed = again.has(m.mutationId);
            if (replayed) s.trail.push(`replayed:${m.op}:${m.itemId}:${r.status}`);
            s.pushedRows.push({ device, m, status: r.status, replayed });
            if (!replayed && m.op === "put" && r.status === "conflict" && r.newItemRev != null) s.conflicts.push([m.itemId, r.newItemRev]);
          }
          if (s.loseAnswerOf?.(device, mutations) === true) {
            s.trail.push("answer-lost");
            throw new TypeError("Failed to fetch");
          }
          return resp;
        }),
      uploadAttachment: (id: string, itemId: string, vaultId: string, body: Uint8Array) =>
        call(async () => {
          try {
            return await base.uploadAttachment(id, itemId, vaultId, body);
          } catch (e) {
            if (e instanceof ApiError) s.trail.push(`refused-upload:${id}:${itemId}:${e.code}`);
            throw e;
          }
        }),
      downloadAttachment: (id: string): Promise<Uint8Array> =>
        call(async () => {
          const fault = s.faultyOn.get(`${device}|${id}`);
          if (fault !== undefined) {
            s.trail.push(`refused-download:${id}:${fault}`);
            throw new ApiError(fault, "unavailable", "unavailable");
          }
          const bytes = await base.downloadAttachment(id);
          if (!s.garbledOn.has(`${device}|${id}`)) return bytes;
          s.trail.push(`garbled-download:${id}`);
          const out = bytes.slice();
          out[out.length - 1] = out[out.length - 1]! ^ 0x5a;
          return out;
        }),
    };
  }
}

/** The UUID-shaped sha256 of [label]: the first 16 bytes, version nibble 4, variant 10. */
function uuidOfLabel(label: string): string {
  const h = sha256Sync(utf8(label)).slice(0, 16);
  h[6] = (h[6]! & 0x0f) | 0x40;
  h[8] = (h[8]! & 0x3f) | 0x80;
  const hex = toHexLower(h);
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/** The conflict copy's id for [itemId] marked at [rev]: the UUID-shaped sha256 of "conflict|itemId|rev" (spec 03 §5). */
export function copyIdOf(itemId: string, rev: number): string {
  return uuidOfLabel(`conflict|${itemId}|${rev}`);
}

/**
 * The id the device that pushed the change derives for the file [srcId] of its copy [copyId]: the UUID-shaped sha256 of
 * "conflict-file|copyId|srcId". A copy another device makes of the same version uploads under ids of its own, never
 * these.
 */
export function derivedFileIdOf(copyId: string, srcId: string): string {
  return uuidOfLabel(`conflict-file|${copyId}|${srcId}`);
}

const uploadOf = (ref: AttachmentRef, f: ConflictFile): PendingUpload => ({ id: ref.id, data: f.bytes() });

/**
 * Alice owns "Family"; Bob is a writer of it who accepted, in a browser that keeps a copy at rest (THIS_DEVICE). Then Bob
 * signs in on a second device (OTHER_DEVICE): the same account, a browser profile and storage of its own, no copy at
 * rest. A fresh IndexedDB.
 */
export async function raceFamily() {
  freshDb();
  const server = new RaceServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache: await openVaultCache(BOB) });
  const vaultId = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(vaultId, BOB, "writer");
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, vaultId)).toBe(true);
  server.nextDevice = OTHER_DEVICE;
  const other = await browser(server, b, [contact(a, "Alice")], { again: { storage: memoryStorage(), personalVaultId: bob.profile.personalVaultId, personalVk: bob.profile.personalVk.slice() } });
  for (const ask of other.shared.pendingAsks()) await other.shared.answer(ask, true);
  await other.store.sync();
  expect(listed(other.store, vaultId), "rig: Bob's second device lists the shared vault").toBe(true);
  return { server, alice, bob, other, vaultId };
}
export type RaceFamily = Awaited<ReturnType<typeof raceFamily>>;

export interface Race extends RaceFamily {
  itemId: string;
  /** The item's first file (both versions keep it) and the file only the losing version added. */
  passport: AttachmentRef;
  receipt: AttachmentRef;
  /** The notice kinds each of Bob's devices held for the vault before the conflict. */
  bobNoticesBefore: string[];
  otherNoticesBefore: string[];
  /** What Bob's save threw, or null: not what the tests judge. */
  saved: unknown;
}

/**
 * Alice creates the item with "passport-scan.pdf" and both of Bob's devices pull it; Alice saves her version (new text,
 * "receipt.png" added: it lands first and loses); [arm] sets the server's switches and steps; Bob saves his version on
 * THIS_DEVICE from the revision he holds (new password, the passport only), and wins. His copy of Alice's version starts
 * in that save.
 */
export async function playRace(arm: (f: RaceFamily, itemId: string, passport: AttachmentRef, receipt: AttachmentRef) => void = () => undefined): Promise<Race> {
  const f = await raceFamily();
  const { alice, bob, other, vaultId } = f;
  const passport = refFor(PASSPORT);
  await alice.store.save(null, { ...BASE_DOC, attachments: [passport] }, [uploadOf(passport, PASSPORT)], undefined, vaultId);
  const itemId = alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
  await bob.store.sync();
  await other.store.sync();
  expect(bob.store.get(itemId), "rig: Bob holds the item before the conflict").toBeDefined();
  expect(other.store.get(itemId), "rig: Bob's second device holds the item before the conflict").toBeDefined();
  const bobNoticesBefore = noticesOf(bob, vaultId);
  const otherNoticesBefore = noticesOf(other, vaultId);
  const receipt = refFor(RECEIPT);
  await alice.store.save(itemId, { ...LOSING_DOC, attachments: [passport, receipt] }, [uploadOf(receipt, RECEIPT)], undefined, vaultId);
  arm(f, itemId, passport, receipt);
  const saved = await bob.store.save(itemId, { ...WINNING_DOC, attachments: [passport] }, [], undefined, vaultId).then(
    () => null,
    (e: unknown) => e,
  );
  return { ...f, itemId, passport, receipt, bobNoticesBefore, otherNoticesBefore, saved };
}

/** The copy id of [r]'s item, once the server has marked it. */
export function copyIdOfRace(r: { server: RaceServer; itemId: string }): string {
  const rev = r.server.markedRevOf(r.itemId);
  expect(rev, "rig: the server marked the item").toBeDefined();
  return copyIdOf(r.itemId, rev!);
}

/** Syncs of [who] whose outcome is not judged (a refused copy may fail one); the server says what landed. */
export async function settleOne(who: Browser, times = 1): Promise<void> {
  for (let i = 0; i < times; i++) await who.store.sync().catch(() => undefined);
}

/** Both of Bob's devices sync in turn, until each has seen what the other did. */
export async function settleBoth(r: { bob: Browser; other: Browser }): Promise<void> {
  await settleOne(r.bob);
  await settleOne(r.other);
  await settleOne(r.bob);
  await settleOne(r.other);
  await settleOne(r.bob);
}

/** [row] holds the displaced (Alice's) version: its fields, and each of its files under an id of the copy's own, bound to the copy, opening to the same bytes. */
export function expectHoldsTheDisplacedVersion(r: Race, row: WireItem | undefined, why: string): void {
  expect(row, `a copy is on the server under the copy id (${why}): ${r.server.trail.join(" ")}`).toBeDefined();
  const doc = openRow(r, row!);
  expect(doc.name.startsWith(`${BASE_DOC.name} (conflict `), `the copy is named as a conflict copy: ${doc.name} (${why})`).toBe(true);
  expect(carriesLosingText(doc), `the copy holds the displaced version's fields, not the marked value's (${why}): ${JSON.stringify(doc.login)}, ${doc.notes}`).toBe(true);
  const refs = doc.attachments ?? [];
  expect(refs.map((x) => x.name).sort(), `the copy holds each file of the displaced version, and no other (${why})`).toEqual([PASSPORT.name, RECEIPT.name].sort());
  expect(row!.attachmentIds, `the copy's row names exactly the files its document names (${why})`).toEqual(refs.map((x) => x.id));
  for (const ref of refs) {
    expect(ref.id === r.passport.id || ref.id === r.receipt.id, `${ref.name}: an id of the copy's own, never the source's (${why})`).toBe(false);
    expect(r.server.bound.get(ref.id)?.itemId, `${ref.name}: bound to the copy (${why})`).toBe(row!.itemId);
    const plain = ref.name === RECEIPT.name ? RECEIPT.bytes() : PASSPORT.bytes();
    expect(plainOnServer(r, ref), `${ref.name}: opens to the displaced version's bytes (${why})`).toEqual(plain);
  }
}

/** The item holds Bob's winning version: his text, its own file only, still bound to it and opening as it did. */
export function expectWinnerStands(r: Race, why: string): void {
  const row = r.server.items.get(r.itemId);
  expect(row !== undefined && !row.deleted, `the item is there (${why})`).toBe(true);
  expect(carriesWinningText(openRow(r, row!)), `the item holds the winning text (${why})`).toBe(true);
  expect(row!.attachmentIds, `the item names its own file, and only it (${why})`).toEqual([r.passport.id]);
  expect(r.server.bound.get(r.passport.id)?.itemId, `its file is still bound to it (${why})`).toBe(r.itemId);
  expect(plainOnServer(r, r.passport), `its file opens to its bytes (${why})`).toEqual(PASSPORT.bytes());
}

/**
 * The end of a race: the vault holds the item and exactly one copy, under the copy id, holding the displaced version and
 * each of its files; the winner stands; nothing is left marked; and, unless [markOffAfterACopy] is false (a give-up of the
 * other device, whose mark is not judged), the item's mark came off only after a copy landed.
 */
export function expectOneCopyOfTheDisplacedVersion(r: Race, why: string, markOffAfterACopy = true): void {
  const copyId = copyIdOfRace(r);
  const live = liveRows(r);
  expect(new Set(live.map((x) => x.itemId)), `the vault holds the item and one copy, under the copy id (${why}): ${live.map((x) => openRow(r, x).name).join(", ")}; ${r.server.trail.join(" ")}`).toEqual(new Set([r.itemId, copyId]));
  expectHoldsTheDisplacedVersion(r, r.server.items.get(copyId), why);
  expectWinnerStands(r, why);
  expect(r.server.items.get(copyId)!.conflict, `the copy is not left marked (${why}): ${r.server.trail.join(" ")}`).toBe(false);
  expect(r.server.items.get(r.itemId)!.conflict, `the item's mark is cleared (${why}): ${r.server.trail.join(" ")}`).toBe(false);
  if (markOffAfterACopy) {
    const t = r.server.trail;
    const landed = t.indexOf(`put:${copyId}:applied`);
    expect(landed >= 0 && t.indexOf(`unmarked:${r.itemId}`) > landed, `the item's mark came off only after a copy landed (${why}): ${t.join(" ")}`).toBe(true);
  }
}
