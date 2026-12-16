/**
 * The ask before a secret is shown, copied or filled into another site: one panel a page draws in place of the screen
 * that asked. It knows nothing of the worker. Its inputs are the state to draw and the clock; its outputs are Confirm,
 * with what was typed, and Cancel. The typed password lives only in its field, and the field is emptied before the
 * password is handed over, after every answer and at Cancel.
 *
 * Two states:
 * - an ask: the title for its use, the 30-second line (none when the setting is turned off), the master-password field
 *   under its label, the wrong-password line or the wait's line under the field, then Cancel and Confirm. Confirm can't
 *   act while the field is empty, while an answer is checked, or during the wait: it is dimmed with aria-disabled and
 *   stays focusable.
 * - refused: the one line it is given, nothing shown, copied or filled, and OK as the way back (nothing is left to
 *   cancel).
 *
 * The focus goes to the field when an ask opens. When refused it goes to the line, which names the panel and is read
 * first, with the panel's top brought into view, so the line reads from its first word however large the text; Tab then
 * reaches OK. The panel is not modal, so Tab goes on to the rest of the page; Enter in the field is Confirm, and Escape
 * anywhere in the panel is Cancel (OK when refused). One panel at a time: its parts carry fixed ids. DOM only, so any
 * page can draw it.
 */
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";

/** What an ask is for: a show, a copy, a fill into a site outside the login's own, or turning the ask off. */
export type AskPanelUse = "show" | "copy" | "fill" | "setting-off";

/** What the panel draws: an ask (with its wrong-password line, and the wait until [waitUntil], unix ms), or a refusal. */
export type AskPanelState =
  | { kind: "ask"; use: AskPanelUse; wrong: boolean; waitUntil: number | null }
  | { kind: "refused"; line: string };

/** The panel's outputs. */
export interface AskPanelOutputs {
  /** Confirm, with what was typed. The field is already empty when this is called. */
  confirm(password: string): void;
  /** Cancel: the ask's no; or OK, the way back from a refusal. The field is already empty. */
  cancel(): void;
}

export interface AskPanel {
  /** The panel's root, for the page to place. */
  readonly root: HTMLElement;
  /** Draws [state]. A redraw of an ask keeps what is typed; a refusal empties the field. */
  draw(state: AskPanelState): void;
  /** While an answer is checked, Confirm can't act. */
  setBusy(busy: boolean): void;
  /** Empties the field. */
  clear(): void;
  /** Puts the focus where the state wants it: the field, or the line when refused, with the panel's top in view. */
  focus(): void;
  /**
   * After an answer the ask stands on: the line that now stands under the field is said once to a screen reader. When
   * the focus is elsewhere (a press on Confirm), it goes to the field, whose description is that line; when it is
   * already in the field (Enter), the live region says it.
   */
  answered(): void;
  /** Stops the wait's timer and empties the field. The page removes the root. */
  dispose(): void;
}

/** The title for [use]. */
export function askTitle(use: AskPanelUse): string {
  switch (use) {
    case "copy":
      return T.ASK_TITLE_COPY;
    case "fill":
      return T.ASK_TITLE_FILL;
    case "setting-off":
      return T.ASK_TITLE_SETTING_OFF;
    default:
      return T.ASK_TITLE_SHOW;
  }
}

/** Whole seconds left of a wait ending at [until] at [now], rounded up. */
export function askWaitSeconds(until: number, now: number): number {
  return Math.max(1, Math.ceil((until - now) / 1000));
}

/** The wait's line, [seconds] left. */
export function askWaitLine(seconds: number): string {
  return seconds === 1 ? T.ASK_WAIT_ONE : fillApproved(T.ASK_WAIT, String(seconds));
}

/** What a request the app's handler refused draws, on the Safari road. */
export type SafariRefusal = { draw: "refused"; line: string } | { draw: "nothing" } | { draw: "today" };

/** What the popup asked the app's handler for: a show, a copy, a fill into one of the login's own sites ("fill"), or a
 *  fill the person confirmed into a site outside them ("other-site-fill"). */
export type SafariAct = "show" | "copy" | "fill" | "other-site-fill";

/**
 * The Safari road: the popup's show and copy, and a confirmed fill into a site outside the login's own, go to the
 * andvari app's handler, which asks with the system's Face ID. "master_password_only" (the ask takes the master
 * password only, which Safari can't ask for, so nothing is released): the refused state, with the line for a show or a
 * copy, or the fill's own line for that fill. "not_confirmed" on a show or a copy (Face ID failed, was cancelled or is
 * locked out): nothing, since Face ID's own sheet has spoken. Any other code, and every fill into one of the login's own
 * sites (which is not asked), keeps the popup's handling of today.
 */
export function safariRefusal(act: SafariAct, code: unknown): SafariRefusal {
  if (act === "fill") return { draw: "today" };
  if (act === "other-site-fill") return code === "master_password_only" ? { draw: "refused", line: T.ASK_SAFARI_FILL_MASTER_PASSWORD_ONLY } : { draw: "today" };
  if (code === "master_password_only") return { draw: "refused", line: T.ASK_SAFARI_MASTER_PASSWORD_ONLY };
  if (code === "not_confirmed") return { draw: "nothing" };
  return { draw: "today" };
}

/** Draws the panel with [doc]; its outputs go to [out]; [now] is the wall clock the wait is measured on. */
export function createAskPanel(doc: Document, out: AskPanelOutputs, now: () => number = () => Date.now()): AskPanel {
  const root = doc.createElement("div");
  root.className = "pop-panel ask-panel";
  // A dialog in the page, not over it: the rest of the page stays reachable, so it is not marked modal.
  root.setAttribute("role", "dialog");

  const title = doc.createElement("h2");
  title.id = "ask-title";
  title.className = "ask-title";
  const line = doc.createElement("p");
  line.id = "ask-line";
  line.className = "ask-line";
  line.textContent = T.ASK_LINE;
  const label = doc.createElement("label");
  label.htmlFor = "ask-field";
  label.className = "ask-label";
  label.textContent = T.ASK_PASSWORD_FIELD;
  const field = doc.createElement("input");
  field.id = "ask-field";
  field.type = "password";
  // As the popup's own master password field: the browser offers to fill or keep nothing here.
  field.autocomplete = "off";
  field.spellcheck = false;
  const err = doc.createElement("p");
  err.id = "ask-err";
  err.className = "msg err ask-err";
  err.hidden = true;
  const refused = doc.createElement("p");
  refused.id = "ask-refused";
  refused.className = "ask-refused";
  refused.hidden = true;
  // The refused state's focus starts here, set by the panel only: Tab never stops on it and goes on to OK.
  refused.tabIndex = -1;
  /** What a screen reader hears after an answer (the line under the field), said once. */
  const said = doc.createElement("div");
  said.className = "visually-hidden";
  said.setAttribute("aria-live", "assertive");
  const acts = doc.createElement("div");
  acts.className = "ask-acts";
  const cancel = doc.createElement("button");
  cancel.type = "button";
  cancel.className = "ghost";
  cancel.textContent = T.ASK_CANCEL;
  const confirm = doc.createElement("button");
  confirm.type = "button";
  confirm.className = "primary";
  confirm.textContent = T.ASK_CONFIRM;
  acts.append(cancel, confirm);
  root.append(title, line, label, field, err, refused, said, acts);

  let state: AskPanelState = { kind: "ask", use: "show", wrong: false, waitUntil: null };
  let busy = false;
  let waitTimer: ReturnType<typeof setTimeout> | undefined;
  let saidTimer: ReturnType<typeof setTimeout> | undefined;

  const waiting = (): boolean => state.kind === "ask" && state.waitUntil !== null && now() < state.waitUntil;
  const canConfirm = (): boolean => state.kind === "ask" && field.value !== "" && !busy && !waiting();
  /** The line under the field: the wait's while it lasts, else the wrong password's, else none. */
  const errLine = (): string => {
    if (state.kind !== "ask") return "";
    if (state.waitUntil !== null && waiting()) return askWaitLine(askWaitSeconds(state.waitUntil, now()));
    return state.wrong ? T.ASK_WRONG_PASSWORD : "";
  };
  /** Confirm's look follows whether it can act: dimmed with aria-disabled when not, and still focusable. */
  const paintConfirm = (): void => {
    if (canConfirm()) confirm.removeAttribute("aria-disabled");
    else confirm.setAttribute("aria-disabled", "true");
  };

  const paintErr = (): void => {
    const text = errLine();
    err.textContent = text;
    err.hidden = text === "";
    if (text === "") {
      field.removeAttribute("aria-invalid");
      field.removeAttribute("aria-describedby");
    } else {
      field.setAttribute("aria-invalid", "true");
      field.setAttribute("aria-describedby", "ask-err");
    }
  };

  /** The wait's line counts down, redrawn as each second passes, and Confirm acts again when it ends. */
  const schedule = (): void => {
    if (waitTimer !== undefined) clearTimeout(waitTimer);
    waitTimer = undefined;
    if (state.kind !== "ask" || state.waitUntil === null || !waiting()) return;
    const left = state.waitUntil - now();
    const next = left - (askWaitSeconds(state.waitUntil, now()) - 1) * 1000;
    waitTimer = setTimeout(() => {
      waitTimer = undefined;
      paintErr();
      paintConfirm();
      schedule();
    }, Math.max(20, next));
  };

  const clear = (): void => {
    field.value = "";
    paintConfirm();
  };

  const doConfirm = (): void => {
    if (!canConfirm()) return;
    const typed = field.value;
    clear();
    out.confirm(typed);
  };

  const doCancel = (): void => {
    clear();
    out.cancel();
  };

  const onKey =
    (at: HTMLElement) =>
    (e: KeyboardEvent): void => {
      if (e.key === "Escape") {
        // The panel's own Cancel: the page's Escape never sees it.
        e.preventDefault();
        e.stopPropagation();
        doCancel();
        return;
      }
      if (e.key === "Enter" && at === field) {
        e.preventDefault();
        doConfirm();
      }
      // Tab is not held: the panel is not modal, and the rest of the page stays live.
    };

  field.addEventListener("input", paintConfirm);
  field.addEventListener("keydown", onKey(field));
  cancel.addEventListener("keydown", onKey(cancel));
  confirm.addEventListener("keydown", onKey(confirm));
  cancel.addEventListener("click", doCancel);
  confirm.addEventListener("click", doConfirm);
  // Escape anywhere in the panel, also on the refused line, which has no key handler of its own.
  root.addEventListener("keydown", onKey(root));

  const draw = (next: AskPanelState): void => {
    state = next;
    const asking = next.kind === "ask";
    if (next.kind === "ask") {
      title.textContent = askTitle(next.use);
      // No 30-second line when the setting is turned off: with the ask off, nothing is asked again anyway.
      line.hidden = next.use === "setting-off";
      root.setAttribute("aria-labelledby", "ask-title");
      if (line.hidden) root.removeAttribute("aria-describedby");
      else root.setAttribute("aria-describedby", "ask-line");
      refused.textContent = "";
      cancel.textContent = T.ASK_CANCEL;
    } else {
      field.value = "";
      if (saidTimer !== undefined) clearTimeout(saidTimer);
      saidTimer = undefined;
      said.textContent = "";
      refused.textContent = next.line;
      // Once refused, nothing is left to cancel: the one press only goes back.
      cancel.textContent = T.OK;
      root.setAttribute("aria-labelledby", "ask-refused");
      root.removeAttribute("aria-describedby");
      line.hidden = true;
    }
    title.hidden = !asking;
    label.hidden = !asking;
    field.hidden = !asking;
    confirm.hidden = !asking;
    cancel.hidden = false; // the way back, in both states
    refused.hidden = asking;
    paintErr();
    paintConfirm();
    schedule();
  };

  draw(state);

  const focus = (): void => {
    if (state.kind !== "refused") return field.focus();
    // The line is the must-read: focused without a scroll of its own, then the panel's top is brought into view, so
    // the line is never cut under the header when the panel is taller than the popup's scroll region.
    refused.focus({ preventScroll: true });
    root.scrollIntoView({ block: "start" });
  };

  /** The line under the field, said by the live region: emptied first and set a moment later, so the same line after a
   *  second wrong answer is said again. */
  const heard = (): void => {
    const text = errLine();
    said.textContent = "";
    if (saidTimer !== undefined) clearTimeout(saidTimer);
    saidTimer = setTimeout(() => {
      saidTimer = undefined;
      said.textContent = text;
    }, 50);
  };

  return {
    root,
    draw,
    setBusy(on: boolean): void {
      busy = on;
      paintConfirm();
    },
    clear,
    focus,
    answered(): void {
      if (state.kind !== "ask") return focus();
      // The field's description is the line under it: moving the focus there says it. Said once, never twice.
      if (doc.activeElement === field) heard();
      else focus();
    },
    dispose(): void {
      if (waitTimer !== undefined) clearTimeout(waitTimer);
      if (saidTimer !== undefined) clearTimeout(saidTimer);
      waitTimer = undefined;
      saidTimer = undefined;
      field.value = "";
    },
  };
}
