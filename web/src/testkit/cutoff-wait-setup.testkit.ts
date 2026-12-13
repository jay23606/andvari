// Run before every web test file. A test cut off by its time limit keeps running; before the next test of the file
// starts, its body is awaited, so it cannot land in the next test's storage, globals or page. The cut-off test stays
// failed as vitest reported it; nothing here changes a result, it only decides when the next test may start.
// The hooks come from vitest itself, not from vitest-owned.testkit.ts: these two must not wait before they run.
import { afterEach, beforeEach } from "../../node_modules/vitest/dist/index.js";
import { heldBodies, SETTLE_LIMIT_MS, settledInTime, settleLimit } from "./cutoff-wait.testkit";

const notRun = (name: string): string =>
  `Not run: the earlier test "${name}" of this file ran out of time and was still running ${settleLimit()} ms ` +
  "later, on storage and globals this test shares.";

// Registered before any hook of the test file, so under vitest's default hook order ("stack": afterEach hooks run in
// reverse order of registration, the innermost suite's first) it runs after every afterEach of the file.
afterEach(({ task }) => {
  const held = heldBodies();
  const body = held.running;
  held.running = null;
  if (body !== null && !body.settled) held.late = { body, name: task.name };
});

// beforeEach hooks run in order of registration, the outermost suite's first: this one runs before any of the file's.
beforeEach(async ({ task }) => {
  const held = heldBodies();
  const late = held.late;
  held.late = null;
  if (held.stuck === null && late !== null && !late.body.settled && !(await settledInTime(late.body))) {
    held.stuck = late.name;
  }
  if (held.stuck !== null) {
    // A test marked as failing would count this refusal as its expected failure and pass: it is not run either.
    (task as { fails?: boolean }).fails = false;
    throw new Error(notRun(held.stuck));
  }
}, SETTLE_LIMIT_MS + 5_000);
