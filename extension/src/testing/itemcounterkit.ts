// Test support (not a test file, not bundled; tsconfig excludes src/testing). What the extension's tests of the per-item
// counter and of a vault's meta counter add to testing/bgharness.ts:
// - rows sealed here with the counter a test chooses (the harness holds every vault key), served in the account's
//   snapshot under a new rev, as a server that keeps old versions can serve them; nothing here asks background.ts to seal;
// - a push that the fake server stores (the harness's own push answers `applied` and keeps nothing), so the next pull
//   serves what the worker wrote, as a real server would; optionally the next put answered `conflict` with a displaced row;
// - vault meta records sealed here with the `metaV` a test chooses, served in place of the harness's name-only ones;
// - the reads a test makes: what a page is filled with, what the popup shows, the counter a sealed envelope carries.
import { adItem, fromB64, open, seal, toB64 } from "../crypto.ts";
import { utf8 } from "./bgharness.ts";
import { K, marksRecordName } from "./itemcounterseam.ts";

export const SITE = "https://shop.example";
export const HOST = "shop.example";
export const TAB = 3;

/** The password of the version written at counter [n]. */
export const passwordAt = (n) => `password at ${n}`;

/** The login the tests write at counter [n], for SITE: its password names the version. */
export const loginAt = (n, name = "shop") => ({ type: "login", name, login: { username: "alice", password: passwordAt(n), uris: [SITE] } });

/** [doc] as a writer's plaintext, with the counter written as the raw JSON token [token] at the top level (null: none). */
export function plaintextWithCounter(doc, token) {
  const rest = { ...doc };
  delete rest[K];
  const body = JSON.stringify(rest);
  return token === null ? body : `{"${K}":${token},${body.slice(1)}`;
}

/** An item envelope sealed under [vk] for ([vaultId], [itemId], [fv]): [doc] with the counter token [token]. */
export const sealWithCounter = (vk, vaultId, itemId, doc, token, fv = 1) => toB64(seal(vk, utf8(plaintextWithCounter(doc, token)), adItem(vaultId, itemId, fv)));

/** The counter a sealed item envelope carries, opened here and read by the parse rule; null when it has no counter key. */
export function counterIn(vk, vaultId, itemId, fv, blob) {
  const tree = JSON.parse(new TextDecoder().decode(open(vk, fromB64(blob), adItem(vaultId, itemId, fv))));
  if (!Object.prototype.hasOwnProperty.call(tree, K)) return null;
  const v = tree[K];
  return typeof v === "number" && Number.isSafeInteger(v) && v >= 0 ? v : 0;
}

/** The document of a sealed item envelope, opened here. */
export const openedDoc = (vk, vaultId, itemId, fv, blob) => JSON.parse(new TextDecoder().decode(open(vk, fromB64(blob), adItem(vaultId, itemId, fv))));

/** A new item row in [acct]'s snapshot, in [vaultId], sealed at counter [k] (null: no counter). Answers its id. */
export const seedAt = (acct, vaultId, doc, k) => seedRaw(acct, vaultId, doc, k === null ? null : String(k));

/** As [seedAt], with the counter written as the raw JSON token [token]. */
export function seedRaw(acct, vaultId, doc, token) {
  const itemId = crypto.randomUUID();
  acct.items.push({ itemId, vaultId, rev: ++acct.rev, deleted: false, formatVersion: 1, blob: sealWithCounter(acct.vaultKeys.get(vaultId), vaultId, itemId, doc, token) });
  return itemId;
}

/** [itemId]'s row served live again under a new rev, sealed here at counter [k] (raw token [token] when given). Answers the row. */
export function serveAt(acct, itemId, doc, k, token = undefined) {
  const row = acct.items.find((r) => r.itemId === itemId);
  if (!row) throw new Error(`kit: no row ${itemId}`);
  row.blob = sealWithCounter(acct.vaultKeys.get(row.vaultId), row.vaultId, itemId, doc, token !== undefined ? token : k === null ? null : String(k));
  row.formatVersion = 1;
  row.deleted = false;
  row.rev = ++acct.rev;
  return row;
}

/** The last live envelope of each tombstoned row, kept beside the snapshot (never served in it). */
const lastBlobs = new Map();

/** [itemId]'s row served as a tombstone under a new rev; its last envelope is kept by the kit for [reviveLast]. */
export function tombstone(acct, itemId) {
  const row = acct.items.find((r) => r.itemId === itemId);
  lastBlobs.set(itemId, row.blob);
  row.blob = null;
  row.deleted = true;
  row.rev = ++acct.rev;
  return row;
}

/** A tombstoned row served live again under a new rev with its last envelope, as a server that keeps it can. */
export function reviveLast(acct, itemId) {
  const row = acct.items.find((r) => r.itemId === itemId);
  row.blob = lastBlobs.get(itemId);
  row.deleted = false;
  row.rev = ++acct.rev;
  return row;
}

const json = (status, body) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

/**
 * Installs the kit's server on [server] for [acct]: every push is stored in [acct]'s snapshot (a put writes the row under
 * a new rev, a delete makes it a tombstone) and answered `applied`, or `conflict` with [conflictNext] as the displaced row
 * for the next put while it is set (the server still applied the put); the sync answer carries the meta records of
 * [metas] (vaultId -> metaBlob) in place of the harness's, once any is set. Answers the controller.
 */
export function counterServer(server, acct) {
  const c = { metas: new Map(), conflictNext: null };
  server.override = (method, path, body) => {
    if (method === "GET" && path.startsWith("/api/v1/sync") && c.metas.size > 0) {
      return json(200, {
        rev: acct.rev,
        vaults: [...acct.vaultKeys.keys()].map((vaultId) => ({ vaultId, type: "x", ...(c.metas.has(vaultId) ? { metaBlob: c.metas.get(vaultId) } : {}) })),
        grants: [{ vaultId: acct.personalVaultId, userId: acct.userId, role: "owner", wrappedVk: "" }, ...acct.grants],
        items: acct.items,
      });
    }
    if (method !== "POST" || path !== "/api/v1/sync/push") return null;
    server.pushes.push(body);
    const results = body.mutations.map((m) => {
      let row = acct.items.find((r) => r.itemId === m.itemId);
      const rev = ++acct.rev;
      if (m.op === "delete") {
        if (row) {
          lastBlobs.set(m.itemId, row.blob);
          Object.assign(row, { blob: null, deleted: true, rev });
        }
        return { mutationId: m.mutationId, status: "applied", newItemRev: rev };
      }
      if (!row) {
        row = { itemId: m.itemId, vaultId: m.vaultId, rev, deleted: false, formatVersion: m.item.formatVersion, blob: m.item.blob };
        acct.items.push(row);
      } else {
        Object.assign(row, { blob: m.item.blob, formatVersion: m.item.formatVersion, deleted: false, rev });
      }
      if (c.conflictNext) {
        // Spec 03 §5: the server applies the put, flags its row, and hands the displaced row back.
        const serverItem = c.conflictNext;
        c.conflictNext = null;
        row.conflict = true;
        return { mutationId: m.mutationId, status: "conflict", newItemRev: rev, serverItem };
      }
      row.conflict = false;
      return { mutationId: m.mutationId, status: "applied", newItemRev: rev };
    });
    return json(200, { rev: acct.rev, results });
  };
  return c;
}

/** Every mutation the worker sent, in order. */
export const sent = (server) => server.pushes.flatMap((b) => b.mutations);

/** A vault meta record sealed here under [vk] for [vaultId]: the JSON text [metaJson] as written (a raw token stays raw). */
export const sealMeta = (vk, vaultId, metaJson) => toB64(seal(vk, utf8(metaJson), utf8(`andvari/v1|vaultmeta|${vaultId}`)));

/** The password a page on SITE gets for the login named [name], as a fill takes it; undefined when none is offered. */
export async function filled(w, name = "shop") {
  const m = ((await w.page({ type: "matches", host: HOST }, TAB, SITE)).matches ?? []).find((x) => x.name === name);
  if (!m) return undefined;
  return (await w.page({ type: "reveal", itemId: m.itemId, host: HOST }, TAB, SITE)).secret?.password;
}

/** The names the popup lists. */
export const listedNames = async (w) => ((await w.popup({ type: "allItems" })).items ?? []).map((i) => i.name).sort();

/** The status answer the popup gets. */
export const statusOf = (w) => w.popup({ type: "status" });

/** The trusted store's key of [userId]'s record of item marks: the homes record's server namespace, the marks record's name. */
export function marksKey(world, userId) {
  const homes = [...world.trusted().keys()].find((k) => String(k).endsWith(`itemHomes:${userId}`));
  if (homes === undefined) throw new Error("kit: no homes record yet, so no namespace to name the marks record under");
  return homes.slice(0, homes.length - `itemHomes:${userId}`.length) + marksRecordName(userId);
}

/** A changed password caught on SITE for user "alice" and saved through the banner: the save's answer. */
export async function caughtAndSaved(w, password) {
  const caught = await w.page({ type: "capturedCredential", username: "alice", password }, TAB, SITE);
  const offerSeq = (await w.page({ type: "pendingSave" }, TAB, SITE)).pending?.offerSeq;
  return { caught, saved: await w.page({ type: "resolvePendingSave", action: "save", offerSeq }, TAB, SITE) };
}
