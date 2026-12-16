// node --test. A save in the extension that clashes with a change made elsewhere, over a login that has files, through
// the real background.ts (testing/bgharness.ts), against a server that keeps the real server's rules for files and
// conflicts (spec 03 §5 and §9):
// - a put whose base is older than the row is applied and the row is marked `conflict`; the displaced row comes back as
//   `serverItem`; a put at the row's own revision takes the mark off;
// - an upload is bound to the item it was sent for; a put naming a file the server does not hold is `rejected`
//   `unknown_attachment`, one naming a file bound to ANOTHER item `rejected` `attachment_mismatch`.
// The other version, the one displaced, is never dropped and never replaced by the one saved here: either its copy lands
// as a new item whose files are fresh uploads bound to the copy, byte for byte the other version's, or the worker keeps
// it (conflictCopyFilesSeam.versionsKept), says so (toldCopyWaits), and the item stays marked. No put of a copy is ever
// sent that the server must refuse for its files.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld, utf8 } from "./testing/bgharness.ts";
import { adItem, fromB64, open, seal, toB64 } from "./crypto.ts";
import { fileCodec, type KeptDoc, toldCopyWaits, versionsKept, type Worker } from "./conflictCopyFilesSeam.ts";

const SITE = "https://shop.example";
const PASSPORT = Uint8Array.from({ length: 70_000 }, (_, i) => (i * 7 + 3) & 0xff);
const RECEIPT = Uint8Array.from({ length: 1_234 }, (_, i) => (i * 31 + 17) & 0xff);

type Row = {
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
type Mutation = { mutationId: string; op: string; itemId: string; vaultId: string; baseItemRev: number; item?: { formatVersion: number; attachmentIds?: string[]; blob: string } };
type Ref = { id: string; name: string; size: number; fileKey: string };
type Doc = KeptDoc & { type: string; name: string; attachments?: Ref[] };
type Held = { itemId: string; vaultId: string; body: Uint8Array };

const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

/** A stand-in body when the worker has no file codec: the stored length of a sealed file, opaque bytes. */
function opaqueBody(size: number): Uint8Array {
  const chunks = Math.max(1, Math.ceil(size / 65_536));
  const out = new Uint8Array(24 + size + chunks * 17);
  // getRandomValues fills at most 65,536 bytes per call.
  for (let at = 0; at < out.length; at += 65_536) crypto.getRandomValues(out.subarray(at, Math.min(out.length, at + 65_536)));
  return out;
}

test("a clash over a login with files: the other version's copy lands with files of its own, or is kept and said; never dropped, never the winner", async () => {
  let x = "";
  let vaultId = "";
  let vk = new Uint8Array(0);
  let rows: Row[] = [];
  let acctRef: { rev: number } = { rev: 0 };
  const files = new Map<string, Held>();
  const plainOf = new Map<string, Uint8Array>();
  const trail: string[] = [];

  function file(itemId: string, name: string, plain: Uint8Array): Ref {
    const id = crypto.randomUUID();
    const key = crypto.getRandomValues(new Uint8Array(32));
    const body = fileCodec === null ? opaqueBody(plain.length) : fileCodec.seal(plain.slice(), key);
    files.set(id, { itemId, vaultId, body });
    plainOf.set(name, plain);
    return { id, name, size: plain.length, fileKey: toB64(key) };
  }
  function sealDoc(itemId: string, doc: Doc): string {
    return toB64(seal(vk, utf8(JSON.stringify(doc)), adItem(vaultId, itemId, 1)));
  }
  function openRow(row: Row): Doc {
    return JSON.parse(new TextDecoder().decode(open(vk, fromB64(row.blob), adItem(row.vaultId, row.itemId, row.formatVersion)))) as Doc;
  }
  function write(itemId: string, doc: Doc): void {
    const prev = rows.find((r) => r.itemId === itemId);
    const row: Row = { itemId, vaultId, rev: ++acctRef.rev, createdAt: prev?.createdAt ?? 1, updatedAt: Date.UTC(2026, 10, 30, 12), deleted: false, conflict: false, formatVersion: 1, attachmentIds: (doc.attachments ?? []).map((a) => a.id), blob: sealDoc(itemId, doc) };
    if (prev) rows.splice(rows.indexOf(prev), 1, row);
    else rows.push(row);
  }
  function refusal(m: Mutation): string | null {
    const ids = m.item?.attachmentIds ?? [];
    if (new Set(ids).size !== ids.length) return "duplicate_attachment";
    for (const id of ids) {
      const f = files.get(id);
      if (f === undefined || f.vaultId !== m.vaultId) return "unknown_attachment";
      if (f.itemId !== m.itemId) return "attachment_mismatch";
    }
    return null;
  }
  function push(mutations: Mutation[]): Response {
    const results = mutations.map((m) => {
      const prev = rows.find((r) => r.itemId === m.itemId);
      let result: Record<string, unknown>;
      if (m.op === "put" && m.item !== undefined) {
        const reason = refusal(m);
        if (reason !== null) {
          result = { mutationId: m.mutationId, status: "rejected", reason };
        } else {
          const rev = ++acctRef.rev;
          const conflict = prev !== undefined && !prev.deleted && m.baseItemRev < prev.rev;
          const row: Row = { itemId: m.itemId, vaultId: m.vaultId, rev, createdAt: prev?.createdAt ?? 1, updatedAt: Date.now(), deleted: false, conflict, formatVersion: m.item.formatVersion, attachmentIds: [...(m.item.attachmentIds ?? [])], blob: m.item.blob };
          if (prev) rows.splice(rows.indexOf(prev), 1, row);
          else rows.push(row);
          if (prev?.conflict === true && !conflict) trail.push(`unmarked:${m.itemId}`);
          result = conflict ? { mutationId: m.mutationId, status: "conflict", newItemRev: rev, serverItem: { ...prev, attachmentIds: [...prev!.attachmentIds] } } : { mutationId: m.mutationId, status: "applied", newItemRev: rev };
        }
      } else {
        if (prev) prev.deleted = true;
        result = { mutationId: m.mutationId, status: "applied", newItemRev: ++acctRef.rev };
      }
      trail.push(`${m.op}:${m.itemId}:${String(result.status)}`);
      return result;
    });
    return json(200, { rev: acctRef.rev, results });
  }

  let p: Ref | undefined;
  const made = await signedInWorld({
    setup: ({ acct }: any) => {
      acctRef = acct;
      vaultId = acct.personalVaultId;
      vk = acct.vaultKeys.get(vaultId);
      rows = acct.items;
      x = crypto.randomUUID();
      p = file(x, "passport-scan.pdf", PASSPORT);
      write(x, { type: "login", name: "shop", login: { username: "alice", password: "shop-o1", uris: [SITE] } as KeptDoc["login"], attachments: [p] });
    },
  });
  const w = made.w as unknown as Worker & { page: (m: { type: string; [k: string]: unknown }, tab: number, origin: string) => Promise<any>; alarm: (name: string) => Promise<void> };
  const server = made.server as unknown as { override: ((m: string, path: string, body: any) => Response | null) | null };
  server.override = (m, path, body) => (m === "POST" && path === "/api/v1/sync/push" ? push(body.mutations as Mutation[]) : null);

  // Files go up and down as raw bytes, which the harness's own fetch does not carry: they are answered here.
  const inner = globalThis.fetch;
  globalThis.fetch = (async (input: string | URL | Request, init: RequestInit = {}) => {
    const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.href : input.url);
    const route = /^\/api\/v1\/attachments\/([0-9a-f-]{36})$/.exec(url.pathname);
    if (route === null) return inner(input as string, init);
    const id = route[1]!;
    if ((init.method ?? "GET") === "POST") {
      const itemId = url.searchParams.get("itemId") ?? "";
      const vid = url.searchParams.get("vaultId") ?? "";
      const had = files.get(id);
      if (had !== undefined && had.itemId !== itemId) return json(400, { error: "attachment_id_taken", message: "taken" });
      const body = new Uint8Array(await new Response(init.body ?? null).arrayBuffer());
      // As the real server: a taken id is answered again only for the very same bytes (it compares their sha256).
      if (had !== undefined && !(had.body.length === body.length && had.body.every((b, i) => b === body[i]))) return json(400, { error: "attachment_id_taken", message: "taken" });
      if (had === undefined) files.set(id, { itemId, vaultId: vid, body });
      trail.push(`upload:${id}:${itemId}`);
      return json(200, { attachmentId: id, itemId, vaultId: vid, size: body.length, sha256: "", createdAt: 0 });
    }
    trail.push(`download:${id}`);
    const f = files.get(id);
    return f === undefined ? json(404, { error: "not_found", message: "no such file" }) : new Response(f.body.slice(), { status: 200, headers: { "content-type": "application/octet-stream" } });
  }) as typeof fetch;

  try {
    // Another device of this account changed the login meanwhile: a new file and new text. It lands first and loses.
    const r = file(x, "receipt.png", RECEIPT);
    write(x, { type: "login", name: "shop", login: { username: "alice", password: "shop-e2", uris: [SITE] } as KeptDoc["login"], notes: "changed elsewhere", attachments: [p!, r] });

    // The save here, from the revision the worker holds: the server applies it over the other one and hands that back.
    await w.page({ type: "capturedCredential", username: "alice", password: "shop-n3" }, 4, SITE);
    // The press answers the offer the worker made (its number), as the popup does.
    const offer = (await w.page({ type: "pendingSave" }, 4, SITE))?.pending;
    await w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, 4, SITE); // its answer is not what this test judges
    await settle(80);
    await w.alarm("resync");
    await settle(80);

    const item = rows.find((row) => row.itemId === x)!;
    const winner = openRow(item);
    assert.equal(winner.login?.password, "shop-n3", "the login holds the password saved here");
    assert.deepEqual(item.attachmentIds, [p!.id], "and names its own file, and only it");
    assert.equal(files.get(p!.id)?.itemId, x, "which is still bound to it");

    const refused = trail.filter((t) => t.startsWith("put:") && t.endsWith(":rejected"));
    assert.deepEqual(refused, [], `no put is sent that the server must refuse for its files: ${trail.join(" ")}`);
    for (const row of rows.filter((rw) => rw.itemId !== x && !rw.deleted)) {
      assert.notEqual(openRow(row).login?.password, "shop-n3", "the version saved here is never copied in the other one's place");
    }

    const copies = rows.filter((rw) => rw.itemId !== x && !rw.deleted && rw.vaultId === vaultId);
    if (copies.length > 0) {
      // The copy landed: the other version, with files of its own.
      assert.equal(copies.length, 1, "one copy");
      const copy = copies[0]!;
      const doc = openRow(copy);
      assert.ok(doc.name.startsWith("shop (conflict "), doc.name);
      assert.equal(doc.login?.password, "shop-e2", "the copy carries the other version");
      assert.equal(doc.notes, "changed elsewhere");
      const refs = doc.attachments ?? [];
      assert.deepEqual(refs.map((a) => a.name).sort(), ["passport-scan.pdf", "receipt.png"], "every file of the other version, and no other");
      assert.deepEqual(copy.attachmentIds, refs.map((a) => a.id), "the copy's row names exactly the files its document names");
      const put = trail.indexOf(`put:${copy.itemId}:applied`);
      for (const ref of refs) {
        assert.ok(ref.id !== p!.id && ref.id !== r.id, `${ref.name}: a fresh id`);
        assert.equal(files.get(ref.id)?.itemId, copy.itemId, `${ref.name}: bound to the copy itself`);
        const up = trail.indexOf(`upload:${ref.id}:${copy.itemId}`);
        assert.ok(up >= 0 && up < put, `${ref.name}: uploaded before the copy's put: ${trail.join(" ")}`);
        assert.ok(fileCodec !== null, "the copy landed with files, and the worker's file codec (conflictCopyFilesSeam.fileCodec) is needed to prove their bytes");
        assert.deepEqual(fileCodec.open(files.get(ref.id)!.body, fromB64(ref.fileKey)), plainOf.get(ref.name), `${ref.name}: byte for byte the other version's file`);
      }
      const unmarked = trail.indexOf(`unmarked:${x}`);
      assert.ok(unmarked === -1 || unmarked > put, `the mark came off only after the copy was applied: ${trail.join(" ")}`);
    } else {
      // The copy did not land: kept here, said, and the login stays marked.
      assert.equal(item.conflict, true, `the mark stays while the copy has not landed: ${trail.join(" ")}`);
      const kept = await versionsKept(w);
      assert.ok(kept.some((d) => d.login?.password === "shop-e2" && d.notes === "changed elsewhere"), "the other version is kept by the worker");
      assert.equal(await toldCopyWaits(w), true, "and the person is told the copy waits");
    }
    for (const id of [p!.id, r.id]) assert.ok(files.has(id), "the worker deleted no file");
    assert.ok(!trail.some((t) => t.startsWith("delete:")), `the worker deleted nothing: ${trail.join(" ")}`);
  } finally {
    globalThis.fetch = inner;
  }
});
