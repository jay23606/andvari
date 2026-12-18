// The answer to the ask before showing or copying, for the journeys. A journey that reads an item, a version, a deleted
// item, an import's comparison, a file or a one-time code through the store's gated roads (openItem, openItemVersion,
// deletedItemDoc, importProjections, downloadAttachment, oneTimeCode) gets something only while the store's gate opens
// now. The answer goes through the gate's real road with the account's real master password, checked by the account's
// own check over its session wrap: nothing is replaced, so every answer costs what an answer in the app costs.
import { webAskGateOf } from "../vault/askgate";
import type { VaultStore } from "../vault/store";

/** The item id the ask names: no item has it, so the ask itself hands nothing out. */
const NO_ITEM = "";

/**
 * Opens [store]'s grace through its real gate, so the store's next gated reads hand out: the gate is asked to show the
 * password of no item and answered with [masterPassword]. Call it right before a gated read or a group of them, and
 * again before a later read that the grace (ASK_GRACE_MS) may not reach.
 *
 * When the gate already opens now (the setting is off, or a grace is open) nothing is asked and an open grace keeps its
 * own end. It throws when the store has no real gate, when the gate refuses (the store closed or the account's ask
 * locked), when the answer is not "ok", when the ask handed out a value, or when the answer opened no grace, so a
 * journey never reads on past a closed gate by mistake.
 */
export async function answerAskForReads(store: VaultStore, masterPassword: string): Promise<void> {
  const gate = webAskGateOf(store);
  if (gate === null) throw new Error("answerAskForReads: the store has no real ask gate");
  if (gate.refusing) throw new Error("answerAskForReads: the gate refuses (the store closed or the account's ask locked)");
  if (gate.opensNow()) return;
  const handed = gate.requestSecret(NO_ITEM, "password", "show");
  const answer = await gate.answerAsk(masterPassword);
  if (answer !== "ok") {
    // An answer that was not a yes leaves the ask on show: it is taken down, so nothing waits on it.
    gate.cancelAsk();
    throw new Error(`answerAskForReads: the gate answered "${answer}", not "ok"`);
  }
  if ((await handed) !== null) throw new Error("answerAskForReads: the ask handed out a value");
  if (!gate.opensNow()) throw new Error("answerAskForReads: the answer opened no grace");
}
