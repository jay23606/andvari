// Run only by cutoff-kit-runs.test.ts, through vitest itself (the suite's include pattern does not match this name).
// No hook at all: only the setup file's wait before each test can hold the second test until the first, cut off by its
// limit, has made its late write.
import { setTimeout as realDelay } from "node:timers/promises";
import { expect, it } from "vitest";

const shared = globalThis as { setupWaitMark?: string };

it("is cut off by its limit and writes to a global later", { timeout: 150 }, async () => {
  await realDelay(500);
  shared.setupWaitMark = "late";
});

it("starts after that late write, so a reset at its start stays clean", async () => {
  delete shared.setupWaitMark;
  await realDelay(900);
  expect(shared.setupWaitMark).toBeUndefined();
});
