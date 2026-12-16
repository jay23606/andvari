// THE EXTENSION'S SEAM FOR THE SECOND SET: the only file of these tests that whoever builds the change may edit, and
// only to align a name with the real code. Every entry says what it must MEAN; a real API that cannot keep that
// meaning is a question for a written security review, not an edit. Nothing here may decide an outcome a test asserts.
//
// Test support (under src/testing, so neither type-checked nor bundled, as bgharness.ts). Read at
// the code the tests were written against (with items closed in memory).
import { senderGate } from "../sendergate.ts";

/** What `runtime.onMessage` hands the worker about who sent a message (the fields the browser sets). */
export type AskSender = { id?: string; url?: string; origin?: string; tab?: { id: number; url?: string }; frameId?: number };

/**
 * MEANING: the worker's verdict on a message of the ask ([type]: one of askagain.ts ASK_REQ_TYPES) from [sender]: true
 * only when the sender is one of THIS extension's own pages (the popup, the options page), judged by `sender.origin`
 * being exactly this extension's own origin where the browser sets one (Firefox sets none: then the origin of
 * `sender.url`), AND by `sender.url` being a page of this extension. `sender.id` alone never decides: a content script
 * carries this extension's id. [extensionBase] is `runtime.getURL("")`; [runtimeId] is `runtime.id`.
 *
 * Today: the worker's one sender gate (sendergate.ts), which judges `sender.url` and, where the browser sets one,
 * `sender.origin`.
 */
export function askSenderAccepted(type: string, sender: AskSender | undefined, extensionBase: string, runtimeId: string): boolean {
  void runtimeId;
  return !senderGate(type, sender, extensionBase).refused;
}
