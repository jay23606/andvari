// The answer to the ask drawn before showing or copying a value (a field's Show or Copy, a file's download, the
// history's Show of an earlier version), for drawn tests: one shared step, so a test that presses such a button adds
// one call after the press instead of its own copy of the answer. Tests of the gate's own road never use it.
import { act } from "react";
import { vi } from "vitest";
import { Account } from "../vault/account";
import { ASK_ANSWER_PW, askAnswerCheck } from "../vault/askanswer.testkit";
import { ASK_CONFIRM, ASK_TITLE_COPY, ASK_TITLE_DOWNLOAD, ASK_TITLE_SHOW } from "./copy";
import { buttonNamed, drawnWhen, settle, SETTLE_BOUND_MS, SETTLE_TOTAL_MS, type } from "./dom.testkit";

export { ASK_ANSWER_PW, askAnswerCheck };

/** The ask drawn on [page] before showing, copying or downloading (its title says which), or null when none is drawn. */
export function showOrCopyAsk(page: ParentNode): Element | null {
  for (const dialog of page.querySelectorAll('[role="dialog"]')) {
    const title = dialog.querySelector("h2")?.textContent ?? "";
    if (title === ASK_TITLE_SHOW || title === ASK_TITLE_COPY || title === ASK_TITLE_DOWNLOAD) return dialog;
  }
  return null;
}

/**
 * Answers the ask drawn on [page] before showing or copying: waits for it, types {@link ASK_ANSWER_PW} and presses
 * Confirm, with the account's check replaced by {@link askAnswerCheck} for this one answer (a rig's account keeps no wrap
 * at the client's cost, so its own check could not prove). The yes opens the tab's 30-second grace, as a person's would.
 * A test of the account's own check, or of the ask itself, types and confirms on its own, never through this.
 * [opts.totalMs]: how long the settle after the press may take in all (as a click's settle), or null for no settle, for
 * a caller that draws as the run goes.
 */
export async function answerShowAsk(page: ParentNode, opts: { totalMs?: number | null } = {}): Promise<void> {
  await drawnWhen(() => showOrCopyAsk(page) !== null, "the ask before showing or copying");
  const dialog = showOrCopyAsk(page)!;
  const field = dialog.querySelector("input") as HTMLInputElement;
  const spy = vi.spyOn(Account.prototype, "checkPassword").mockImplementation(askAnswerCheck);
  try {
    await type(field, ASK_ANSWER_PW);
    // The press stays one act until the answer is checked and one more turn has passed: the yes hands the value to the
    // screen right after the check, and the screen's own step then runs inside this act, so no two acts overlap.
    await act(async () => {
      buttonNamed(dialog, ASK_CONFIRM).click();
      // Bounded by turns, not by performance.now: a rig may hold that clock still.
      let turns = Math.ceil(SETTLE_BOUND_MS / 5);
      while (spy.mock.settledResults.length === 0 || spy.mock.settledResults.every((r) => r.type === "incomplete")) {
        if (turns-- <= 0) throw new Error(`not reached within about ${SETTLE_BOUND_MS} ms: the check of the ask's answer`);
        await new Promise((r) => setTimeout(r, 5));
      }
      await new Promise((r) => setTimeout(r, 0));
    });
    await drawnWhen(() => spy.mock.calls.length > 0, "the check of the ask's answer");
  } finally {
    spy.mockRestore();
  }
  if (opts.totalMs !== null) await settle(3, opts.totalMs ?? SETTLE_TOTAL_MS);
}
