import { type FormEvent, type KeyboardEvent, type ReactNode, useEffect, useId, useReducer, useRef, useState } from "react";
import { type AskAnswer, type AskGate, AskGateStub, type AskState, type SecretField, type SecretUse, type VaultStore } from "../vault/store";
import { WebAskGate } from "../vault/askgate";
import {
  ASK_CANCEL,
  ASK_CONFIRM,
  ASK_LINE,
  ASK_PASSWORD_FIELD,
  ASK_SETTING_LINE_PASSWORD,
  ASK_SETTING_ROW,
  ASK_TITLE_COPY,
  ASK_TITLE_DOWNLOAD,
  ASK_TITLE_SETTING_OFF,
  ASK_TITLE_SHOW,
  ASK_UNCHECKED,
  ASK_UNCHECKED_SETTING_OFF,
  ASK_WAIT,
  ASK_WAIT_ONE,
  ASK_WRONG_PASSWORD,
  fill,
  HIDE_FIELD_NAMED,
  SHOW_FIELD_NAMED,
} from "./copy";

/**
 * The ask before a secret is shown or copied, as the web vault draws it: a dialog over the page that takes the master
 * password, and the switch in Settings. The screens only draw the gate's ask and pass the answer on; the gate decides.
 * A store whose gate is the unwired stub (or that has none) counts as having no gate, and then nothing here is drawn
 * and show and copy work as they always have.
 */

/** The store's gate when one is wired; null for the unwired stub or a store without one. */
export function liveAskGate(store: Pick<VaultStore, "askGate"> | null | undefined): AskGate | null {
  const gate = (store as { askGate?: AskGate } | null | undefined)?.askGate;
  return gate === undefined || gate instanceof AskGateStub ? null : gate;
}

/** The dialog's title for what the ask is for. */
export function askTitle(use: NonNullable<AskState>["use"]): string {
  return use === "show" ? ASK_TITLE_SHOW : use === "copy" ? ASK_TITLE_COPY : ASK_TITLE_SETTING_OFF;
}

/** The whole seconds left of a wait ending at [until] (unix milliseconds), at [now]. */
export function askWaitSeconds(until: number, now: number): number {
  return Math.max(0, Math.ceil((until - now) / 1000));
}

/** The wait's line for [seconds] left. */
export function askWaitLine(seconds: number): string {
  return seconds === 1 ? ASK_WAIT_ONE : fill(ASK_WAIT, String(seconds));
}

export type AskHost = {
  /** The wired gate, or null. */
  gate: AskGate | null;
  /** The value of [field] of [itemId] for [use], through the gate; null when there is no gate or no yes. */
  request(itemId: string, field: SecretField, use: SecretUse): Promise<string | null>;
  /** The password of version [rev] of [itemId] in [vaultId] for [use], through the gate; null when it has none or no yes. */
  requestVersion(itemId: string, vaultId: string, rev: number, use: SecretUse): Promise<string | null>;
  /** Whether a whole file of [itemId] may be taken now, through the gate's ask; false when it has none or no yes. */
  requestOpen(itemId: string, use: SecretUse): Promise<boolean>;
  /**
   * Whether a value the store makes from [itemId] (its current one-time code) may be shown now, through the gate's ask
   * with the show title; false when it has none or no yes. The store's own gated road then answers, and checks again.
   */
  requestShow(itemId: string): Promise<boolean>;
  /** The setting: on at once, off through the ask. */
  setOn(on: boolean): Promise<void>;
  /** The dialog, while the gate has an ask on show. */
  dialog: ReactNode;
};

/** One request a host made: a fresh object per request, so it is equal only to itself. [file]: a whole file is asked for. */
type Started = { use: NonNullable<AskState>["use"]; itemId: string | null; file?: boolean };

/** The latest request started on each gate, by any host. The gate shows one ask at a time: the latest request's. */
const latest = new WeakMap<AskGate, Started>();

/**
 * A screen's hold on the gate: its calls redraw the screen around them, and the dialog is drawn while an ask this host
 * started is on show. The gate gives an ask no id of its own, so the host keeps the request it is still waiting on and
 * draws the gate's ask only while that very request is the gate's latest one and the ask is for its use and item; an
 * ask another screen started, for the same item or not, is not drawn here. When the screen goes away, its ask is
 * cancelled only while it is still the gate's latest, and a yes that still arrives afterwards hands nothing over.
 */
export function useAskHost(gate: AskGate | null): AskHost {
  const [, redraw] = useReducer((n: number) => n + 1, 0);
  const mine = useRef<Started | null>(null);
  const live = useRef(true);
  const isMine = (a: AskState): a is NonNullable<AskState> => {
    const m = mine.current;
    return a !== null && m !== null && gate !== null && latest.get(gate) === m && a.use === m.use && a.itemId === m.itemId;
  };
  useEffect(() => {
    live.current = true;
    return () => {
      live.current = false;
      if (gate && isMine(gate.ask)) gate.cancelAsk();
      mine.current = null;
    };
  }, [gate]);
  const around = async <T,>(started: Started, call: () => Promise<T>, gone: T): Promise<T> => {
    mine.current = started;
    if (gate) latest.set(gate, started);
    try {
      const p = call();
      redraw();
      const v = await p;
      return live.current ? v : gone;
    } finally {
      if (mine.current === started) mine.current = null;
      if (live.current) redraw();
    }
  };
  const ask = gate?.ask ?? null;
  return {
    gate,
    request: (itemId, field, use) => (gate ? around({ use, itemId }, () => gate.requestSecret(itemId, field, use), null) : Promise.resolve(null)),
    // Only the web vault's own gate reads an earlier version; any other gate hands no version out.
    requestVersion: (itemId, vaultId, rev, use) =>
      gate instanceof WebAskGate ? around({ use, itemId }, () => gate.requestVersionPassword(itemId, vaultId, rev, use), null) : Promise.resolve(null),
    requestOpen: (itemId, use) => (gate instanceof WebAskGate ? around({ use, itemId, file: true }, () => gate.requestOpen(itemId, use), false) : Promise.resolve(false)),
    requestShow: (itemId) => (gate instanceof WebAskGate ? around({ use: "show", itemId }, () => gate.requestOpen(itemId, "show"), false) : Promise.resolve(false)),
    setOn: (on) => (gate ? around({ use: "setting-off", itemId: null }, () => gate.setAskAgain(on), undefined) : Promise.resolve()),
    dialog:
      gate && isMine(ask) ? (
        <AskDialog
          key={`${ask.use}:${ask.itemId ?? ""}`}
          title={mine.current?.file === true ? ASK_TITLE_DOWNLOAD : askTitle(ask.use)}
          line={ask.use === "setting-off" ? null : ASK_LINE}
          waitUntil={ask.waitUntil}
          answer={(given) => gate.answerAsk(given)}
          uncheckedLine={ask.use === "setting-off" ? ASK_UNCHECKED_SETTING_OFF : ASK_UNCHECKED}
          waitAfter={() => gate.ask?.waitUntil ?? null}
          cancel={() => gate.cancelAsk()}
          onAnswered={redraw}
        />
      ) : null,
  };
}

/** What one ask dialog draws and whom it hands the answer to. */
export type AskDialogProps = {
  /** The title. */
  title: string;
  /** The line under the title, or null for none. */
  line: string | null;
  /** When the next answer may be given (unix milliseconds), or null. */
  waitUntil: number | null;
  /**
   * Checks the typed password; a throw means the check itself failed, and the dialog stays with no line. "unchecked":
   * the password could not be checked here; the dialog stays and says [uncheckedLine] where a wrong answer's line goes.
   */
  answer(password: string): Promise<AskAnswer | "unchecked">;
  /** The line for an "unchecked" answer (an ask that never gives one has none). */
  uncheckedLine?: string;
  /** The wait after an answer, read once the answer is in, or null. */
  waitAfter(): number | null;
  /** The person turned the ask away. */
  cancel(): void;
  onAnswered: () => void;
};

/** The dialog for one ask. The typed password lives only in the field until Confirm, and is emptied when it is handed over. */
export function AskDialog({ title, line: underTitle, waitUntil, answer: check, uncheckedLine = "", waitAfter, cancel: turnAway, onAnswered }: AskDialogProps) {
  const [typed, setTyped] = useState("");
  const [visible, setVisible] = useState(false);
  const [wrong, setWrong] = useState(false);
  const [unchecked, setUnchecked] = useState(false);
  const [busy, setBusy] = useState(false);
  const [now, setNow] = useState(() => Date.now());
  const [heard, setHeard] = useState("");
  const panel = useRef<HTMLDivElement>(null);
  const field = useRef<HTMLInputElement>(null);
  const titleId = useId();
  const lineId = useId();
  const fieldId = useId();
  const errId = useId();

  useEffect(() => {
    const before = document.activeElement as HTMLElement | null;
    field.current?.focus();
    return () => {
      before?.focus?.();
    };
  }, []);

  const until = waitUntil;
  const waiting = until !== null && now < until;
  useEffect(() => {
    if (!waiting) return;
    const tick = setInterval(() => setNow(Date.now()), 250);
    return () => clearInterval(tick);
  }, [waiting]);

  const waitLine = waiting ? askWaitLine(askWaitSeconds(until!, now)) : "";
  const line = waitLine || (wrong ? ASK_WRONG_PASSWORD : unchecked ? uncheckedLine : "");

  const cancel = () => {
    setTyped("");
    turnAway();
    onAnswered();
  };

  const confirm = async (e?: FormEvent) => {
    e?.preventDefault();
    if (typed === "" || busy || waiting) return;
    const given = typed;
    setTyped("");
    setBusy(true);
    let answer: AskAnswer | "unchecked" | null;
    try {
      answer = await check(given);
    } catch {
      // The check itself failed: the dialog stays as it was, with no line, and the person may try again.
      answer = null;
    } finally {
      setBusy(false);
    }
    const at = Date.now();
    setNow(at);
    const left = waitAfter();
    if (answer === "wrong") {
      setWrong(true);
      setUnchecked(false);
      setHeard(left !== null && at < left ? askWaitLine(askWaitSeconds(left, at)) : ASK_WRONG_PASSWORD);
    } else if (answer === "unchecked") {
      setWrong(false);
      setUnchecked(true);
      setHeard(uncheckedLine);
    } else if (answer === "wait") {
      setHeard(left !== null && at < left ? askWaitLine(askWaitSeconds(left, at)) : "");
    }
    onAnswered();
    field.current?.focus();
  };

  const onKey = (e: Pick<KeyboardEvent<HTMLDivElement>, "key" | "shiftKey" | "preventDefault">) => {
    if (e.key === "Escape") {
      e.preventDefault();
      cancel();
      return;
    }
    if (e.key !== "Tab" || !panel.current) return;
    const stops = [...panel.current.querySelectorAll<HTMLElement>("input, button")].filter((el) => !(el as HTMLButtonElement).disabled);
    if (stops.length === 0) return;
    const first = stops[0]!;
    const last = stops[stops.length - 1]!;
    const at = document.activeElement;
    const inside = at !== null && panel.current.contains(at);
    if (e.shiftKey && (at === first || !inside)) {
      e.preventDefault();
      last.focus();
    } else if (!e.shiftKey && (at === last || !inside)) {
      e.preventDefault();
      first.focus();
    }
  };
  // A key pressed while the focus is outside the panel (after a click on the backdrop) is held by the dialog too.
  const keys = useRef(onKey);
  keys.current = onKey;
  useEffect(() => {
    const outside = (e: globalThis.KeyboardEvent) => {
      if (panel.current?.contains(e.target as Node)) return;
      if (e.key === "Escape" || e.key === "Tab") keys.current(e);
    };
    document.addEventListener("keydown", outside);
    return () => document.removeEventListener("keydown", outside);
  }, []);

  return (
    <div className="ask-backdrop">
      <div ref={panel} className="ask-panel" role="dialog" aria-modal="true" aria-labelledby={titleId} aria-describedby={underTitle === null ? undefined : lineId} onKeyDown={onKey}>
        <h2 id={titleId}>{title}</h2>
        {underTitle !== null && <p id={lineId} className="ask-line">{underTitle}</p>}
        <form onSubmit={(e) => void confirm(e)}>
          <label htmlFor={fieldId}>{ASK_PASSWORD_FIELD}</label>
          <div className="secret-row">
            <input
              ref={field}
              id={fieldId}
              aria-label={ASK_PASSWORD_FIELD}
              className="mono"
              type={visible ? "text" : "password"}
              autoComplete="off"
              value={typed}
              disabled={busy}
              aria-invalid={line !== "" ? true : undefined}
              aria-describedby={line !== "" ? errId : undefined}
              onChange={(e) => setTyped(e.target.value)}
            />
            <button type="button" className="ghost" aria-label={fill(visible ? HIDE_FIELD_NAMED : SHOW_FIELD_NAMED, ASK_PASSWORD_FIELD)} onClick={() => setVisible((v) => !v)}>
              {visible ? "Hide" : "Show"}
            </button>
          </div>
          {line !== "" && (
            <p id={errId} className="ask-err">
              {line}
            </p>
          )}
          <div className="visually-hidden" aria-live="assertive">
            {heard}
          </div>
          <div className="ask-actions">
            <button type="button" className="ghost" onClick={cancel}>
              {ASK_CANCEL}
            </button>
            <button type="submit" className="primary" disabled={typed === "" || busy || waiting}>
              {ASK_CONFIRM}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}

/** The switch in Settings: on by default; turning it off goes through the ask. Drawn only where a gate is wired. */
export function AskAgainSetting({ store }: { store: Pick<VaultStore, "askGate"> }) {
  const host = useAskHost(liveAskGate(store));
  const lineId = useId();
  if (!host.gate) return null;
  return (
    <div className="sheet">
      <label className="check ask-setting">
        <input type="checkbox" role="switch" checked={host.gate.askAgainOn} aria-describedby={lineId} onChange={(e) => void host.setOn(e.target.checked)} />
        <span>{ASK_SETTING_ROW}</span>
      </label>
      <p id={lineId} className="muted">
        {ASK_SETTING_LINE_PASSWORD}
      </p>
      {host.dialog}
    </div>
  );
}
