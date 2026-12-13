// Run only by cutoff-kit-runs.test.ts, through vitest itself: the kit must leave vitest's own reading of a hook's or
// a test body's parameter list as it is. The suite's include pattern matches *.test.ts and *.spec.ts only, so this
// file is not part of the normal run.
import { afterAll, describe, expect, it, test } from "vitest";

// vitest refuses a suite hook whose first parameter is not destructured: this file must stay failed.
afterAll((suite) => {
  void suite;
});

describe("a body's parameter list", () => {
  it("a plain test may name its context without destructuring it", (context) => {
    expect(context.task.name).toBe("a plain test may name its context without destructuring it");
  });
});

describe("a fixture given by test.override", () => {
  test.override({ answer: 42 } as never);
  test("reads the fixture through destructuring", ({ answer }: { answer?: number }) => {
    expect(answer).toBe(42);
  });
  test("a body with no parameters still runs", async () => {
    await Promise.resolve();
  });
});
