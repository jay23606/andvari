// A test cut off by its time limit keeps running after it, also through its own afterEach and afterAll. A file that
// resets what its tests share in those hooks (a fresh IndexedDB, a module-level hold cleared) would get the late write
// in the reset state that the next test starts on. The test kit makes every afterEach and afterAll a test file
// registers first wait for such a body (vitest-owned.testkit.ts), so the reset comes after the late write.
import { setTimeout as realDelay } from "node:timers/promises";
import { afterAll, afterEach, beforeAll, describe, expect, it } from "vitest";
import { freshDb } from "../vault/fakesyncserver.testkit";

const LIMIT_MS = 200;
// The cut-off body writes this long after it started: past its limit, after its hooks would have run without the wait.
const LATE_WRITE_MS = 600;
// The next test looks at what it shares only after the late write would have landed.
const LOOK_AFTER_MS = 1_200;

const STORE = "marks";

/** A hold kept at module level, as the product's own holds are, and cleared between tests. */
const holds = new Set<string>();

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

/** What the tests share, reset. */
function reset(): void {
  freshDb();
  holds.clear();
}

/** The cut-off body: it writes to what the tests share well after its limit. */
async function lateWrite(): Promise<void> {
  await realDelay(LATE_WRITE_MS);
  holds.add("late");
  await putMark();
}

/** What the next test should start on: what reset() left. */
async function shared(): Promise<{ stored: number; held: string[] }> {
  await realDelay(LOOK_AFTER_MS);
  return { stored: await marks(), held: [...holds] };
}

beforeAll(reset);

describe("a file that resets what its tests share in afterEach", () => {
  afterEach(reset);

  // Marked as failing because it is meant to be cut off: if it ever ends inside its limit, this mark turns it red.
  it.fails("its body runs past its limit and its own afterEach", { timeout: LIMIT_MS }, lateWrite);

  it("the next test starts on what afterEach reset, untouched by that late body", async () => {
    expect(await shared()).toEqual({ stored: 0, held: [] });
  });
});

describe("a file that resets what its tests share in afterAll", () => {
  describe("a group whose last test is cut off", () => {
    afterAll(reset);

    it.fails("its body runs past its limit and the group's afterAll", { timeout: LIMIT_MS }, lateWrite);
  });

  it("the first test after that group starts on what afterAll reset, untouched by that late body", async () => {
    expect(await shared()).toEqual({ stored: 0, held: [] });
  });
});
