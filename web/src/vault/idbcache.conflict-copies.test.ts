// Version 2 of the account's copy: the conflict copies of items with files that wait for the server, and their file
// bodies. A version 1 copy is upgraded in place (every row it holds stays, its owner is still judged), the reads of a
// copy as it is take it before and after, a copy is counted as a change not sent by its row alone, and a copy's job
// and bodies go together. A browser without its copy keeps them in memory.
import "fake-indexeddb/auto";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { beforeEach, describe, expect, it } from "vitest";
import type { Mutation } from "../api/types";
import { DB_VERSION, IdbVaultCache, NullCache, openVaultCache, readWaiting, vaultDbName } from "./idbcache";

const g = globalThis as { indexedDB?: IDBFactory };

beforeEach(() => {
  g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
});

const mut = (id: string): Mutation => ({ mutationId: id, op: "delete", itemId: `item-${id}`, vaultId: "v", baseItemRev: 1 });

function done(tx: IDBTransaction): Promise<void> {
  return new Promise((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onabort = () => reject(tx.error ?? new Error("aborted"));
  });
}

/** A copy as a build of version 1 made it: every store of version 1, owned by [owner], with one queued change. */
async function versionOneCopy(userId: string, owner: string): Promise<void> {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const r = g.indexedDB!.open(vaultDbName(userId), 1);
    r.onupgradeneeded = () => {
      const d = r.result;
      d.createObjectStore("kv", { keyPath: "key" });
      d.createObjectStore("items", { keyPath: "itemId" }).createIndex("vaultId", "vaultId", { unique: false });
      d.createObjectStore("grants", { keyPath: "vaultId" });
      d.createObjectStore("vaults", { keyPath: "vaultId" });
      const q = d.createObjectStore("queue", { keyPath: "seq", autoIncrement: true });
      q.createIndex("mutationId", "mutationId", { unique: true });
      q.createIndex("vaultId", "vaultId", { unique: false });
      d.createObjectStore("held", { keyPath: "vaultId" });
      d.createObjectStore("consumedDeleteIds", { keyPath: "deleteId" });
      d.createObjectStore("transferSeq", { keyPath: "vaultId" });
    };
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error ?? new Error("open failed"));
  });
  const tx = db.transaction(["kv", "queue"], "readwrite");
  tx.objectStore("kv").put({ key: "userId", value: owner });
  tx.objectStore("queue").put({ mutationId: "q1", vaultId: "v", staged: 0, mutation: mut("q1") });
  await done(tx);
  db.close();
}

/** The version and the store names of [userId]'s copy, read as it is. */
async function shapeOf(userId: string): Promise<{ version: number; stores: string[] }> {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const r = g.indexedDB!.open(vaultDbName(userId));
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error ?? new Error("open failed"));
  });
  const out = { version: db.version, stores: [...db.objectStoreNames] };
  db.close();
  return out;
}

const bytes = (n: number, seed: number): Uint8Array => Uint8Array.from({ length: n }, (_, i) => (i * 31 + seed) & 0xff);
const COPY_A = "aaaaaaaa-0000-4000-8000-000000000001";
const COPY_B = "aaaaaaaa-0000-4000-8000-000000000002";

describe("the upgrade of a version 1 copy", () => {
  it("is read as it is before the upgrade, keeps every row, adds the two stores, and counts a waiting copy after it", async () => {
    expect(DB_VERSION).toBe(2);
    await versionOneCopy("u", "u");
    const before = await readWaiting("u");
    expect(before).toMatchObject({ kind: "read", conflictCopies: 0 });
    expect(before.kind === "read" ? before.pending.map((m) => m.mutationId) : null).toEqual(["q1"]);

    const c = await openVaultCache("u");
    expect(c).toBeInstanceOf(IdbVaultCache);
    expect((await c.pending()).map((m) => m.mutationId), "the queued change survived the upgrade").toEqual(["q1"]);
    expect(await c.conflictCopyJobs()).toEqual([]);
    expect(await c.putConflictCopyJob(COPY_A, bytes(40, 1), "u")).toBe(true);
    c.close();

    const shape = await shapeOf("u");
    expect(shape.version).toBe(2);
    expect(shape.stores).toEqual(expect.arrayContaining(["conflictCopies", "conflictCopyBodies", "queue", "kv"]));
    expect(await readWaiting("u"), "a waiting copy is counted by its row, without any key").toMatchObject({ kind: "read", conflictCopies: 1 });
  });

  it("stamps no owner: a version 1 copy of another account is still cleared at the open, its queue included", async () => {
    await versionOneCopy("u", "someone-else");
    const c = await openVaultCache("u");
    expect(c).toBeInstanceOf(IdbVaultCache);
    expect(await c.pending(), "the other owner's queue was cleared, as before the upgrade").toEqual([]);
    c.close();
  });
});

describe("a waiting conflict copy kept at rest", () => {
  it("keeps its job and bodies as sealed, and they go together, leaving every other copy's", async () => {
    const c = await openVaultCache("u");
    await c.putConflictCopyJob(COPY_A, bytes(50, 2));
    await c.putConflictCopyJob(COPY_B, bytes(50, 3));
    expect(await c.putConflictCopyBodies(COPY_A, [{ newId: "n1", sealed: bytes(70, 4) }, { newId: "n2", sealed: bytes(10, 5) }])).toBe(true);
    await c.putConflictCopyBodies(COPY_B, [{ newId: "n3", sealed: bytes(20, 6) }]);
    expect((await c.conflictCopyBodies(COPY_A)).map((b) => b.newId).sort()).toEqual(["n1", "n2"]);
    expect((await c.conflictCopyBodies(COPY_A)).find((b) => b.newId === "n1")?.sealed).toEqual(bytes(70, 4));

    await c.dropConflictCopy(COPY_A);
    expect((await c.conflictCopyJobs()).map((j) => j.copyId)).toEqual([COPY_B]);
    expect(await c.conflictCopyBodies(COPY_A)).toEqual([]);
    expect((await c.conflictCopyBodies(COPY_B)).map((b) => b.newId)).toEqual(["n3"]);
    c.close();
  });

  it("survives the full list's clear, and goes with the copy's wipe", async () => {
    const c = await openVaultCache("u");
    await c.putConflictCopyJob(COPY_A, bytes(50, 2));
    await c.clear();
    expect((await c.conflictCopyJobs()).map((j) => j.copyId)).toEqual([COPY_A]);
    await c.wipe();
    expect(await readWaiting("u")).toEqual({ kind: "none" });
  });

  it("in a browser without its copy, is kept in memory and goes with the session", async () => {
    const c = new NullCache();
    await c.putConflictCopyJob(COPY_A, bytes(50, 2));
    await c.putConflictCopyBodies(COPY_A, [{ newId: "n1", sealed: bytes(70, 4) }]);
    expect((await c.conflictCopyJobs()).map((j) => j.copyId)).toEqual([COPY_A]);
    expect((await c.conflictCopyBodies(COPY_A)).map((b) => b.sealed)).toEqual([bytes(70, 4)]);
    await c.dropConflictCopy(COPY_A);
    expect(await c.conflictCopyJobs()).toEqual([]);
    expect(await c.conflictCopyBodies(COPY_A)).toEqual([]);
    expect(await new NullCache().conflictCopyJobs(), "another session holds none").toEqual([]);
  });
});
