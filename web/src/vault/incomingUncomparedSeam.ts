// What the web's incoming-vault test needs that the code does not have yet. Today each answers "none", so the tests
// that need them are red by assertion and the controls run.
//
// BUILDER: replace the right-hand sides only, and keep what each comment says the entry MEANS.
import type { SharedAsk } from "./sharedlogs";

/**
 * Whether [ask] (one of `SharedLogSession.pendingAsks()`) says that its sender's comparison codes were not compared on
 * this account: a field the ask carries, set by the log store from this browser's contact book. It reads the ask only.
 */
export function askSaysUncompared(ask: SharedAsk): boolean {
  return ask.uncompared === true;
}

/**
 * A fragment of the markup `SharedPrompts` draws for an ask only where the ask says the sender is not compared: an
 * attribute it sets on the ask's element, or the new copy constant as the markup holds it (escaped). Never a fragment
 * every ask holds. Null while no such fragment is drawn.
 */
export const DRAWN_MARK: string | null = 'data-uncompared="true"';
