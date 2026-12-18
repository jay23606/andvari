// The answer to the ask before showing or copying, for tests that call the store's gated roads themselves (openItem,
// openItemVersion, deletedItemDoc, importProjections, downloadAttachment): one shared step, so such a test adds one
// call before its read instead of its own copy of the answer. Tests of the gate's own road never use it.
import { vi } from "vitest";
import { Account } from "./account";
import { webAskGateOf } from "./askgate";
import type { VaultStore } from "./store";

/** The one password the test check below proves. */
export const ASK_ANSWER_PW = "pw-ask1";

/**
 * The test check put in place of the account's own for one answer: proven for {@link ASK_ANSWER_PW} only, and a wrong
 * password for anything else, so a rig cannot pass on a wrong answer. It lives in test kits only; the store's gate
 * itself calls the account's own check.
 */
export async function askAnswerCheck(given: string): Promise<"proven" | "wrong_password"> {
  return given === ASK_ANSWER_PW ? "proven" : "wrong_password";
}

/**
 * Opens [store]'s 30-second grace through its real gate, so the store's next gated read hands out: the gate is asked to
 * show a field of no item (so nothing is handed out by the ask itself) and answered with {@link ASK_ANSWER_PW}, with the
 * account's check replaced by {@link askAnswerCheck} for this one answer (a rig's account keeps no wrap at the client's
 * cost, so its own check could not prove). Nothing of the store is touched but its gate's own ask.
 *
 * When the gate already opens now (the setting is off, or a grace is open) nothing is asked and an open grace keeps its
 * own end. It throws when the store has no real gate, when the gate refuses (the store closed or the account's ask
 * locked), or when the answer opened no grace, so a test never reads on past a closed gate by mistake.
 */
export async function openAskGrace(store: VaultStore): Promise<void> {
  const gate = webAskGateOf(store);
  if (gate === null) throw new Error("openAskGrace: the store has no real ask gate");
  if (gate.refusing) throw new Error("openAskGrace: the gate refuses (the store closed or the account's ask locked)");
  if (gate.opensNow()) return;
  const spy = vi.spyOn(Account.prototype, "checkPassword").mockImplementation(askAnswerCheck);
  try {
    const handed = gate.requestSecret("", "password", "show");
    const answer = await gate.answerAsk(ASK_ANSWER_PW);
    await handed;
    if (answer !== "ok") throw new Error(`openAskGrace: the gate answered "${answer}", not "ok"`);
    if (spy.mock.calls.length !== 1) throw new Error("openAskGrace: the answer did not reach the account's check once");
  } finally {
    spy.mockRestore();
  }
  if (!gate.opensNow()) throw new Error("openAskGrace: the answer opened no grace");
}
