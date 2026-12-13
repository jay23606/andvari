// settle's bound (dom.testkit.ts) is a bound for a broken test, never a pace: it is the longest stretch with no counted
// job completing. A job that never answers fails within the bound; a long chain of jobs that keeps completing runs past
// it and passes. Only completions of counted jobs restart it, never turns or timers.
import { afterEach, describe, expect, it, vi } from "vitest";
import { SETTLE_BOUND_MS, SETTLE_TOTAL_MS, settle } from "./dom.testkit";

/** A stand-in for the crypto the page uses, whose `digest` answers when the test says so (or never). */
function fakeCrypto(): { subtle: { digest: (...a: unknown[]) => Promise<ArrayBuffer> } } {
  return { subtle: { digest: () => new Promise<ArrayBuffer>(() => {}) } };
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("settle's bound", () => {
  it("fails within the bound when a counted job never answers, with the stuck message", async () => {
    vi.stubGlobal("crypto", fakeCrypto());
    await settle(1); // wraps the stand-in's subtle, so the call below is counted
    void (globalThis.crypto as unknown as ReturnType<typeof fakeCrypto>).subtle.digest("SHA-256", new Uint8Array(1));
    const start = performance.now();
    await expect(settle()).rejects.toThrow(`settle: storage or crypto work still running after ${SETTLE_BOUND_MS} ms (1 in flight)`);
    const took = performance.now() - start;
    expect(took).toBeGreaterThanOrEqual(SETTLE_BOUND_MS);
    // Within the bound plus the time its turns take; a turn timer never restarts it.
    expect(took).toBeLessThan(SETTLE_BOUND_MS + 5_000);
  });

  it("passes a chain of counted jobs that keeps completing past the bound", async () => {
    const answers: (() => void)[] = [];
    const subtle = { digest: (..._a: unknown[]) => new Promise<ArrayBuffer>((r) => answers.push(() => r(new ArrayBuffer(32)))) };
    vi.stubGlobal("crypto", { subtle });
    await settle(1); // wraps the stand-in's subtle, so each call below is counted
    const counted = (globalThis.crypto as unknown as { subtle: typeof subtle }).subtle;
    const runFor = SETTLE_BOUND_MS + 2_000;
    const start = performance.now();
    let completed = 0;
    // Each job answers 250 ms after it starts, and the next starts as it answers, until the chain has run past the bound.
    const step = (): void => {
      if (performance.now() - start > runFor) return;
      void counted.digest("SHA-256", new Uint8Array(1)).then(() => {
        completed++;
        step();
      });
      setTimeout(() => answers.shift()?.(), 250);
    };
    step();
    await settle();
    const took = performance.now() - start;
    expect(took).toBeGreaterThan(SETTLE_BOUND_MS);
    expect(completed).toBeGreaterThan(SETTLE_BOUND_MS / 250 / 2);
  });

  it("fails in settle with its own message when a stuck job sits beside a chain of completions that never ends", async () => {
    expect(SETTLE_TOTAL_MS).toBeLessThan(30_000); // under the suite's limit for one test, so settle fails before the cut-off
    const answers: (() => void)[] = [];
    let stuck = true;
    const subtle = {
      digest: (..._a: unknown[]) =>
        new Promise<ArrayBuffer>((r) => {
          if (stuck) stuck = false; // the first call never answers
          else answers.push(() => r(new ArrayBuffer(32)));
        }),
    };
    vi.stubGlobal("crypto", { subtle });
    await settle(1); // wraps the stand-in's subtle, so each call below is counted
    const counted = (globalThis.crypto as unknown as { subtle: typeof subtle }).subtle;
    void counted.digest("SHA-256", new Uint8Array(1));
    // A code that recomputes every 250 ms, for as long as the test runs: it never stops completing jobs.
    let running = true;
    const tick = (): void => {
      if (!running) return;
      void counted.digest("SHA-256", new Uint8Array(1)).then(tick);
      setTimeout(() => answers.shift()?.(), 250);
    };
    tick();
    const start = performance.now();
    try {
      await expect(settle()).rejects.toThrow(`settle: storage or crypto work still running after ${SETTLE_TOTAL_MS} ms in all`);
    } finally {
      running = false;
    }
    const took = performance.now() - start;
    expect(took).toBeGreaterThanOrEqual(SETTLE_TOTAL_MS);
    expect(took).toBeLessThan(30_000);
  }, 45_000); // its own limit: it waits out the 25 s total on purpose, and its checks above bound how long that took
});
