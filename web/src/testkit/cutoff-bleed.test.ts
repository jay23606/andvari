// A test cut off by its time limit keeps running after it: vitest moves on while the body is still at work. Here the
// file's own afterEach holds the next test: the kit (vitest-owned.testkit.ts) makes it wait for that body before its
// reset runs, so the late body never lands in the next test's storage or globals. (The setup file's wait before each
// test, cutoff-wait-setup.testkit.ts, then finds the body settled; a file with no hook relies on that wait alone, which
// cutoff-kit-runs.test.ts proves.) The first test here is that late body; the second checks what it shares.
import { setTimeout as realDelay } from "node:timers/promises";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { freshDb } from "../vault/fakesyncserver.testkit";

const LIMIT_MS = 200;
// The first body writes this long after it started: well past its own limit, inside the second test's run.
const LATE_WRITE_MS = 600;
// The second test looks at what it shares only after the first body's late write would have landed.
const LOOK_AFTER_MS = 1_200;

const STORE = "marks";

/** Opens the database named "bleed" in whatever IndexedDB is current, with one object store. */
function openMarks(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = globalThis.indexedDB.open("bleed", 1);
    req.onupgradeneeded = () => req.result.createObjectStore(STORE);
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function putMark(): Promise<void> {
  const db = await openMarks();
  await new Promise<void>((resolve, reject) => {
    const tx = db.transaction(STORE, "readwrite");
    tx.objectStore(STORE).put("late", "mark");
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
  db.close();
}

async function marks(): Promise<number> {
  const db = await openMarks();
  const n = await new Promise<number>((resolve, reject) => {
    const req = db.transaction(STORE, "readonly").objectStore(STORE).count();
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
  db.close();
  return n;
}

/** A plain storage held in memory, standing in for the browser's. */
function memoryStorage(): Storage {
  const m = new Map<string, string>();
  return {
    get length() {
      return m.size;
    },
    clear: () => m.clear(),
    getItem: (k) => m.get(k) ?? null,
    key: (i) => [...m.keys()][i] ?? null,
    removeItem: (k) => void m.delete(k),
    setItem: (k, v) => void m.set(k, String(v)),
  };
}

describe("a test cut off by its limit, and the test after it", () => {
  beforeEach(() => {
    freshDb();
    vi.stubGlobal("localStorage", memoryStorage());
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  // Marked as failing because it is meant to be cut off: if it ever ends inside its limit, this mark turns it red,
  // and the test after it would no longer prove anything.
  it.fails("its body runs past its limit and then writes to the storage and globals it shares", { timeout: LIMIT_MS }, async () => {
    await realDelay(LATE_WRITE_MS);
    globalThis.localStorage.setItem("mark", "late");
    await putMark();
  });

  it("the next test starts on a clean storage and clean globals, untouched by that late body", async () => {
    await realDelay(LOOK_AFTER_MS);
    expect({ stored: await marks(), kept: globalThis.localStorage.getItem("mark") }).toEqual({ stored: 0, kept: null });
  });
});
