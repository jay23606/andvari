// The answer to the ask drawn before an export, for drawn tests that build an export file: one shared step, so a test
// that presses Create or Download adds one call after the press instead of its own copy of the answer.
import { act } from "react";
import { vi } from "vitest";
import { Account } from "../vault/account";
import { ASK_CONFIRM } from "./copy";
import { buttonNamed, drawnWhen, settle, SETTLE_BOUND_MS, SETTLE_TOTAL_MS, type } from "./dom.testkit";

/** The one password the test check below proves. */
export const EXPORT_ASK_TEST_PW = "pw-ok1";

/**
 * The test check put in place of the account's own for one answer: proven for {@link EXPORT_ASK_TEST_PW} only, and a
 * wrong password for anything else, so a rig cannot pass on a wrong answer. It lives in this kit only; the panel itself
 * calls the account's own check.
 */
export async function testCheck(given: string): Promise<"proven" | "wrong_password"> {
  return given === EXPORT_ASK_TEST_PW ? "proven" : "wrong_password";
}

/**
 * Answers the ask drawn before an export on [page]: types {@link EXPORT_ASK_TEST_PW} and presses Confirm, with the
 * account's check replaced by {@link testCheck} for this one answer (a rig's account keeps no wrap at the client's cost,
 * so its own check could not prove). A test of the account's own check types and confirms on its own, never through this.
 * [opts.totalMs]: how long the settle after the press may take in all (as a click's settle), or null for no settle, for a
 * caller that draws as the run goes.
 */
export async function answerExportAsk(page: ParentNode, opts: { totalMs?: number | null } = {}): Promise<void> {
  await drawnWhen(() => page.querySelector('[role="dialog"]') !== null, "the ask before the export");
  const dialog = page.querySelector('[role="dialog"]')!;
  const field = dialog.querySelector("input") as HTMLInputElement;
  const spy = vi.spyOn(Account.prototype, "checkPassword").mockImplementation(testCheck);
  try {
    await type(field, EXPORT_ASK_TEST_PW);
    // The press stays one act until the answer is checked and one more turn has passed: a yes starts the build right
    // after the check, and a test's own stand-in that runs at the start of the build (one that takes the screen down in
    // its own act) then runs inside this act. Were it to start after this act and end before the next one, the two acts
    // would overlap, and React would count an act as still open for the rest of the file and draw nothing more.
    await act(async () => {
      buttonNamed(dialog, ASK_CONFIRM).click();
      const end = performance.now() + SETTLE_BOUND_MS;
      while (spy.mock.settledResults.length === 0 || spy.mock.settledResults.every((r) => r.type === "incomplete")) {
        if (performance.now() > end) throw new Error(`not reached within ${SETTLE_BOUND_MS} ms: the check of the export ask's answer`);
        await new Promise((r) => setTimeout(r, 5));
      }
      await new Promise((r) => setTimeout(r, 0));
    });
    await drawnWhen(() => spy.mock.calls.length > 0, "the check of the export ask's answer");
  } finally {
    spy.mockRestore();
  }
  if (opts.totalMs !== null) await settle(3, opts.totalMs ?? SETTLE_TOTAL_MS);
}
