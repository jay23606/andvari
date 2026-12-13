// Run only by cutoff-kit-runs.test.ts, through vitest itself (the suite's include pattern does not match this name).
// A body that never settles: every later test of the file must fail as not run, an it.fails among them.
import { expect, it } from "vitest";
import { setSettleLimitForProof } from "../cutoff-wait.testkit";

setSettleLimitForProof(300);

it("is cut off by its limit and never settles", { timeout: 100 }, async () => {
  await new Promise<never>(() => undefined);
});

it("a later test", () => {
  expect(true).toBe(true);
});

it.fails("a later test marked as failing", () => {
  throw new Error("fails as marked");
});
