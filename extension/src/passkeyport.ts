/**
 * The passkey relay's logic. passkey-relay.ts runs it as a content script in the extension's own (isolated) world,
 * registered at document_start before the page script (passkey-page.ts), only when the build's passkey switch is on
 * (passkeyflag.ts), and only in a frame that is a secure context (passkey-relay.ts installs nothing elsewhere).
 *
 * It takes ONE port: the first cancelable PORT_EVENT that carries one, which at document_start can only be the page
 * script's (no page script has run yet). It cancels that event and stops it on the window, so no later listener sees
 * the port, and stops listening: a port the page offers later is never taken. It reads nothing from the window.
 *
 * Each ask on that port is page-said. It goes to the worker as { type: "passkeyRequest", kind, options, token } (the
 * worker takes the site from the browser-set sender, never from the page): first, with [link], a runtime port of its
 * own for this request (REQUEST_PORT_PREFIX + token, the token made here), on which the worker answers later and whose
 * close tells the worker the page stopped waiting; then the message, whose answer is the worker's first word:
 * "taken" (the request waits for andvari's prompt), a refusal, or "not mine". The answers go back on the page script's
 * port under the ask's own id. An error or a missing answer from the worker is "not mine" (the page script calls the
 * browser's own function); the request's port closing after "taken" with no answer refuses the request. An ask that is
 * not well formed gets no answer (the page script's own timer ends it). A cancel from the page script (its signal
 * aborted, or its own wait for the first answer ran out and it handed the request on) closes the request's port.
 */
import { PORT_EVENT, type PasskeyRefusal, type WireCreateOptions, type WireGetOptions } from "./passkeywire.ts";

export type WorkerAsk =
  | { type: "passkeyRequest"; kind: "create"; options: WireCreateOptions; token?: string }
  | { type: "passkeyRequest"; kind: "get"; options: WireGetOptions; token?: string };

/** The runtime port the relay opens for one request (chrome.runtime.Port's members that are used). */
export type RequestLink = {
  postMessage(m: unknown): void;
  disconnect(): void;
  onMessage: { addListener(f: (m: unknown) => void): void };
  onDisconnect: { addListener(f: () => void): void };
};

type Ask = { id: number; kind: "create" | "get"; options: Record<string, unknown> };
type Reply = { outcome: "taken" } | { outcome: "notMine" } | { outcome: "refused"; name: PasskeyRefusal } | { outcome: "credential"; credential: Record<string, unknown> };

function isAsk(d: unknown): d is Ask {
  if (d === null || typeof d !== "object") return false;
  const a = d as Record<string, unknown>;
  return typeof a.id === "number" && Number.isSafeInteger(a.id) && a.id > 0 && (a.kind === "create" || a.kind === "get") && a.options !== null && typeof a.options === "object";
}

function isCancel(d: unknown): d is { id: number; cancel: true } {
  if (d === null || typeof d !== "object") return false;
  const a = d as Record<string, unknown>;
  return typeof a.id === "number" && a.cancel === true;
}

/** The worker's word [m] as the page script reads it: anything not one of the four is "not mine". */
function replyOf(m: unknown): Reply {
  if (m === null || typeof m !== "object") return { outcome: "notMine" };
  const r = m as Record<string, unknown>;
  if (r.outcome === "taken") return { outcome: "taken" };
  if (r.outcome === "refused") return { outcome: "refused", name: r.name === "InvalidStateError" ? "InvalidStateError" : "NotAllowedError" };
  if (r.outcome === "credential" && r.credential !== null && typeof r.credential === "object") return { outcome: "credential", credential: r.credential as Record<string, unknown> };
  return { outcome: "notMine" };
}

/** A fresh token naming one request: 16 random bytes as hex. */
function newToken(): string {
  const b = crypto.getRandomValues(new Uint8Array(16));
  let s = "";
  for (const x of b) s += x.toString(16).padStart(2, "0");
  return s;
}

/**
 * Listen on [win] for the page script's port; [ask] reaches the worker, [link] (when given) opens the request's own
 * runtime port. port() is the port taken, or null.
 */
export function installPasskeyRelay(win: EventTarget, ask: (m: WorkerAsk) => Promise<unknown>, link?: (token: string) => RequestLink): { port(): MessagePort | null } {
  let taken: MessagePort | null = null;
  const open = new Map<number, RequestLink>();
  const onPort = (e: Event): void => {
    if (taken !== null) return;
    const port = (e as MessageEvent).ports?.[0];
    if (!port || !e.cancelable) return;
    taken = port;
    e.preventDefault();
    e.stopImmediatePropagation();
    win.removeEventListener(PORT_EVENT, onPort, true);
    port.onmessage = (m: MessageEvent) => void answer(port, m.data);
  };
  win.addEventListener(PORT_EVENT, onPort, true);
  return { port: () => taken };

  async function answer(port: MessagePort, data: unknown): Promise<void> {
    if (isCancel(data)) {
      const l = open.get(data.id);
      open.delete(data.id);
      try {
        l?.disconnect();
      } catch {
        /* already closed */
      }
      return;
    }
    if (!isAsk(data)) return;
    const id = data.id;
    let ended = false;
    let waiting = false;
    let l: RequestLink | null = null;
    const end = (): void => {
      if (open.get(id) === l) open.delete(id);
      try {
        l?.disconnect();
      } catch {
        /* already closed */
      }
    };
    const tell = (reply: Reply): void => {
      if (ended) return;
      if (reply.outcome === "taken") {
        if (waiting) return;
        waiting = true;
      } else {
        ended = true;
        end();
      }
      try {
        port.postMessage({ id, ...reply });
      } catch {
        /* the page script's port is closed */
      }
    };
    const token = newToken();
    if (link !== undefined) {
      try {
        l = link(token);
        const prev = open.get(id);
        open.set(id, l);
        try {
          prev?.disconnect();
        } catch {
          /* already closed */
        }
        l.onMessage.addListener((m) => {
          const r = replyOf(m);
          if (r.outcome !== "taken") tell(r);
        });
        l.onDisconnect.addListener(() => {
          if (waiting) tell({ outcome: "refused", name: "NotAllowedError" });
        });
      } catch {
        l = null;
      }
    }
    let first: unknown;
    try {
      first = await ask(data.kind === "create" ? { type: "passkeyRequest", kind: "create", options: data.options as WireCreateOptions, token } : { type: "passkeyRequest", kind: "get", options: data.options as WireGetOptions, token });
    } catch {
      first = undefined; // the worker is gone or refused: the page uses the browser's own call
    }
    const r = replyOf(first);
    // "taken" holds only while the request's own port is there to carry the end.
    if (r.outcome === "taken" && l === null) tell({ outcome: "notMine" });
    else tell(r);
  }
}
