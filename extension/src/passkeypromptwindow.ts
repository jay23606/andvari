// The passkey prompt window's entry (passkey-prompt.html): the extension's own window, which the worker opens with
// windows.create (type "popup") for one request at a time, never the page's DOM and never popup.html. It is built only
// with passkeys switched on (build.mjs). The window opens a port to the worker named PROMPT_PORT and takes, on it, the
// one prompt call ({ type: "passkeyPromptCall", call, account }) and the
// last state ({ type: "passkeyPromptEnd", end, site }); it answers each call once ({ type: "passkeyPromptAnswer",
// answer }). While a question waits it posts { type: "stillHere" } every PROMPT_STILL_HERE_MS (passkeyprompt.ts), which
// keeps the worker from being stopped as idle. A closed window closes the port, which the worker reads as timeout.
// Unlocking in place uses the popup's own `unlock` message, and a two-step account's code the popup's own `unlockTotp`
// and `cancelTotp`.
import { send } from "./messages.ts";
import { passkeyPrompt, type PasskeyPromptAnswer, type PasskeyPromptCall, type PromptAccount, type PromptEnd } from "./passkeyprompt.ts";

/** The name of the port the window opens to the worker. */
export const PROMPT_PORT = "andvari-passkey-prompt";

type FromWorker = { type: "passkeyPromptCall"; call: PasskeyPromptCall; account: PromptAccount } | { type: "passkeyPromptEnd"; end: PromptEnd; site: string };

const root = document.getElementById("pk-root");
if (root !== null) {
  const port = chrome.runtime.connect({ name: PROMPT_PORT });
  const prompt = passkeyPrompt({
    doc: document,
    root,
    now: () => performance.now(),
    later: (fn, ms) => void window.setTimeout(fn, ms),
    unlock: async (email, password) => {
      try {
        return await send({ type: "unlock", email, password });
      } catch {
        return undefined;
      }
    },
    unlockCode: async (code) => {
      try {
        return await send({ type: "unlockTotp", code });
      } catch {
        return undefined;
      }
    },
    cancelCode: async () => {
      try {
        await send({ type: "cancelTotp" });
      } catch {
        // Nothing to end: the worker's code step is gone with it.
      }
    },
    close: () => window.close(),
    stillHere: () => {
      try {
        port.postMessage({ type: "stillHere" });
      } catch {
        // The worker went away: the drop is handled where the port says so.
      }
    },
  });
  port.onMessage.addListener((m: FromWorker) => {
    if (m?.type === "passkeyPromptCall") {
      void prompt.ask(m.call, m.account).then((answer: PasskeyPromptAnswer) => {
        try {
          port.postMessage({ type: "passkeyPromptAnswer", answer });
        } catch {
          // The worker went away: the window has nothing left to answer.
        }
      });
    } else if (m?.type === "passkeyPromptEnd") {
      prompt.end(m.end, m.site);
    }
  });
  // The port dropping never closes the window: a field being typed in is emptied and disabled, and a last state says
  // the link was lost, until the person closes the window. The worker closes a window it is done with itself.
  port.onDisconnect.addListener(() => prompt.linkLost());
  // However the window closes (its close box, Escape, OK, or the worker closing it), a started two-step code step
  // is cancelled in the worker.
  window.addEventListener("pagehide", () => prompt.windowClosing());
}
