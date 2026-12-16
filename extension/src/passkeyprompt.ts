// The passkey prompt: andvari's own window for one site's passkey request, drawn in an extension window the worker
// opens (windows.create, type "popup"), never in the page and never popup.html. One window at a time: the worker hands
// it one call, and after an unlock in place the same window gets the request's own call. This module draws the states
// and gives the answer; passkeypromptwindow.ts is the window's entry, which carries calls and answers to and from the
// worker.
//
// Rules it keeps:
// - The consent presses ("Create passkey", "Sign in", and the EXCLUDED state's OK) answer only from a press that began
//   FORGET_SECOND_STEP_AFTER_MS after the question stood (unsavedarm.ts pressTooSoon), never from a key repeat; a
//   click that came with no press counts from the click. The clock starts again with every new question. While it
//   runs the press is dimmed with aria-disabled and stays focusable (never the disabled attribute), so the start of
//   every press is seen. An early click does nothing and draws nothing.
// - "Other options" (deny: the request goes on to the browser), "Unlock" and closing the window are not guarded.
// - Focus never lands on the yes press: locked, or asked again after a wrong master password, on the master-password
//   field; otherwise on the question's first line (tabindex -1), which draws no focus ring (passkey-prompt.html).
// - The account name a site gives is untrusted: drawn as one safe line, shownName(raw.normalize("NFKC")), in its own
//   element after its label, never styled as andvari's words.
// - Escape does what closing the window does (timeout: the site is refused), never the hand-on.
// - A two-step code step, once started, is cancelled in the worker on every way out of it: Escape, "Other options",
//   the window closing, a new call and a last state. Only a code that unlocks ends it without a cancel.
// - While a question waits, the window tells the worker it is still there every PROMPT_STILL_HERE_MS, so the worker
//   is not stopped for being idle while the person reads or types; it stops at the answer, a new call or a last state.
// - A typed master password or code is emptied on every way out of a question, and after a wrong or refused unlock.
// - The window never closes itself when its link to the worker drops: every field is emptied and takes no more
//   typing, and a last state says what happened, until the person closes the window (OK, Escape or its close box).
import * as T from "./copy.ts";
import { fillApproved, unlockErrorCopy, unlockErrorMessage } from "./errors.ts";
import { shownName } from "./itemtext.ts";
import { setLiveMsgBlocks } from "./livemsg.ts";
import { MASTER_PASSWORD_FOR_ON } from "./trustgate.ts";
import { FORGET_SECOND_STEP_AFTER_MS, pressTooSoon } from "./unsavedarm.ts";

/** The one prompt call, as the worker makes it (testing/pkxseam.ts PromptCall, field for field). */
export type PasskeyPromptCall = {
  site: string;
  rpId: string;
  kind: "create" | "signIn";
  accountName: string | null;
  candidates: { ref: unknown; accountName: string }[];
  excluded: boolean;
  verify: boolean;
  locked: boolean;
};

/** The prompt's answer (testing/pkxseam.ts PromptAnswer, field for field). */
export type PasskeyPromptAnswer =
  | { kind: "allow"; choice: unknown; masterPassword?: string }
  | { kind: "unlocked" }
  | { kind: "deny" }
  | { kind: "timeout" };

/** The andvari account the window names (in the vault lines, and in the master-password field's label). */
export type PromptAccount = { email: string; serverName: string | null; serverOrigin: string };

/** The window's last state: after a create's allow, saved or replaced, or not kept; saved or replaced, but the site
 *  stopped waiting while the passkey was being saved, so it never got it; the answer to the save was lost, so andvari
 *  can't tell whether it saved (the site is refused); the site stopped waiting; the fifth wrong master password
 *  locked andvari (the site is refused); or andvari locked or signed out while the question stood (the site is
 *  refused). */
export type PromptEnd = "saved" | "replaced" | "notSaved" | "savedSiteGone" | "replacedSiteGone" | "cannotTell" | "siteGone" | "lockedAfterWrong" | "locked";

/** The words of the last state [end] for [site]. */
function endWords(end: PromptEnd, site: string): string {
  switch (end) {
    case "saved":
      return fillApproved(T.PASSKEY_PROMPT_SAVED, site);
    case "replaced":
      return fillApproved(T.PASSKEY_PROMPT_SAVED_REPLACED, site);
    case "notSaved":
      return fillApproved(T.PASSKEY_PROMPT_NOT_SAVED, site);
    case "savedSiteGone":
      return fillApproved(T.PASSKEY_PROMPT_SAVED_SITE_GONE, site);
    case "replacedSiteGone":
      return fillApproved(T.PASSKEY_PROMPT_REPLACED_SITE_GONE, site);
    case "cannotTell":
      return fillApproved(T.PASSKEY_PROMPT_CANNOT_TELL, site);
    case "siteGone":
      return fillApproved(T.PASSKEY_PROMPT_SITE_GONE, site);
    case "lockedAfterWrong":
      return T.PASSKEY_PROMPT_LOCKED_WRONG;
    case "locked":
      return fillApproved(T.PASSKEY_PROMPT_LOCKED_END, site);
  }
}

/** How often the window says it is still there while a question waits: well under the worker's idle stop. */
export const PROMPT_STILL_HERE_MS = 20_000;

/** What the worker answers the window's unlock (the popup's own `unlock` message). */
export type PromptUnlockReply = { ok?: boolean; code?: string } | undefined | null;

/** What the window runs on: its document and root, a clock, the worker's unlock, and closing the window. */
export interface PromptHost {
  doc: Document;
  root: HTMLElement;
  /** The time a press is measured in (performance.now in the window). */
  now(): number;
  /** Runs [fn] after [ms] (setTimeout in the window). */
  later(fn: () => void, ms: number): void;
  /** The popup's own unlock with the master password, sent to the worker. */
  unlock(email: string, password: string): Promise<PromptUnlockReply>;
  /** The popup's own two-step code step (`unlockTotp`), after an unlock answered totp_required. */
  unlockCode(code: string): Promise<PromptUnlockReply>;
  /** The popup's own end of the code step (`cancelTotp`). */
  cancelCode(): Promise<void>;
  /** Closes the window (the worker reads a closed window as timeout where no answer was given). */
  close(): void;
  /** Tells the worker the window is still there ({ type: "stillHere" } on the port). */
  stillHere(): void;
}

export interface PasskeyPrompt {
  /** Draws [call] as the window's question and resolves with the person's answer. */
  ask(call: PasskeyPromptCall, account: PromptAccount): Promise<PasskeyPromptAnswer>;
  /** Draws the window's last state, [end], for [site], with OK to close the window. */
  end(end: PromptEnd, site: string): void;
  /** Whether a last state is on show (the window then stays until the person closes it). */
  readonly ended: boolean;
  /** The window is closing (pagehide): a started code step is cancelled, and a waiting question answers timeout. */
  windowClosing(): void;
  /** The link to the worker dropped: unless a last state is on show, every field is emptied and disabled and a last
   *  state says the link was lost (after a create's allow, that andvari can't tell whether it saved), with OK. */
  linkLost(): void;
}

/** The account name a site gave (or a stored passkey's user name), as one safe line. */
export function siteAccountLine(raw: string): string {
  return shownName(raw.normalize("NFKC"));
}

/** The andvari account as the extension names it elsewhere: its email on its server, the server as the password label
 *  names it (trustgate.ts masterPasswordLabel). */
function accountShown(a: PromptAccount): string {
  return fillApproved(T.PASSKEY_PROMPT_ACCOUNT_ON, a.email, serverShown(a));
}
function serverShown(a: PromptAccount): string {
  return a.serverName === null || a.serverName === "" ? a.serverOrigin : `${a.serverName} (${a.serverOrigin})`;
}

/** The words of [template] before and after its slot [slot] ("{1}"): the label before a value drawn apart. */
function aroundSlot(template: string, slot: string): [string, string] {
  const at = template.indexOf(slot);
  return at < 0 ? [template, ""] : [template.slice(0, at), template.slice(at + slot.length)];
}

export function passkeyPrompt(host: PromptHost): PasskeyPrompt {
  const { doc, root } = host;
  /** The answer the question on screen waits for; null when none waits. */
  let settle: ((a: PasskeyPromptAnswer) => void) | null = null;
  /** The question on screen counts from here (each new question restarts it). */
  let stoodAt = 0;
  /** A number for the question on screen, so a guard timer of an earlier one does nothing. */
  let shown = 0;
  /** The last answer was an allow carrying a master password (a call that follows asks again after a wrong one). */
  let allowedWithPassword = false;
  /** A last state is on show. */
  let ended = false;
  /** A two-step code step was started (the unlock answered totp_required) and the worker still holds it open. */
  let codeOpen = false;
  /** A number for the question waiting, so the still-there beat of an earlier one stops. */
  let asked = 0;
  /** The fields of the question on screen that take typing (master password, code). */
  let fields: HTMLInputElement[] = [];
  /** The site of the last call, for a last state the window draws itself. */
  let lastSite: string | null = null;
  /** The last answer was an allow of a create (a save may have started) or of a sign-in, with no call or last state since. */
  let allowed: "create" | "signIn" | null = null;

  const emptyFields = (): void => {
    for (const f of fields) f.value = "";
  };

  /** Every way out of a started code step comes here: the worker is told to end it, once. */
  const leaveCode = (): void => {
    if (!codeOpen) return;
    codeOpen = false;
    void host.cancelCode();
  };

  const make = <K extends keyof HTMLElementTagNameMap>(tag: K, className: string, text?: string): HTMLElementTagNameMap[K] => {
    const e = doc.createElement(tag);
    e.className = className;
    if (text !== undefined) e.textContent = text;
    return e;
  };

  const answer = (a: PasskeyPromptAnswer): void => {
    const s = settle;
    settle = null;
    emptyFields();
    s?.(a);
  };

  /** Says the window is still there every PROMPT_STILL_HERE_MS while this question waits. */
  const beat = (): void => {
    const mine = ++asked;
    const tick = (): void => {
      if (mine !== asked || settle === null) return;
      host.stillHere();
      host.later(tick, PROMPT_STILL_HERE_MS);
    };
    host.later(tick, PROMPT_STILL_HERE_MS);
  };

  // Escape is the window's close: the refusal, never the hand-on.
  doc.addEventListener("keydown", (e: KeyboardEvent) => {
    if (e.key !== "Escape") return;
    e.preventDefault();
    leaveCode();
    if (settle !== null) answer({ kind: "timeout" });
    host.close();
  });

  /** The question's first line, which takes the focus where no field does. */
  const questionLine = (text: string, className = "pk-q"): HTMLHeadingElement => {
    const h = make("h1", className, text);
    h.id = "pk-q";
    h.tabIndex = -1;
    return h;
  };

  /** "Account on the site: {1}": the label as andvari's words, the name apart as the site's own text. */
  const siteAccount = (raw: string): HTMLParagraphElement => {
    const [before, after] = aroundSlot(T.PASSKEY_PROMPT_SITE_ACCOUNT, "{1}");
    const p = make("p", "pk-line");
    const name = make("span", "pk-site-words", siteAccountLine(raw));
    name.dir = "auto";
    p.append(make("span", "pk-label", before), name);
    if (after !== "") p.append(make("span", "pk-label", after));
    return p;
  };

  /** A guarded press: dimmed (aria-disabled) until the question has stood long enough and [ready] holds. */
  const guardedPress = (text: string, ready: () => boolean, onTaken: () => void): { button: HTMLButtonElement; refresh: () => void } => {
    const b = make("button", "", text);
    b.className = "primary pk-yes";
    b.type = "button";
    let began: number | "repeat" | null = null;
    const refresh = (): void => {
      const live = ready() && !pressTooSoon(host.now(), stoodAt);
      b.setAttribute("aria-disabled", live ? "false" : "true");
    };
    b.addEventListener("pointerdown", () => void (began = host.now()));
    b.addEventListener("keydown", (e: KeyboardEvent) => {
      if (e.key === "Enter" || e.key === " ") began = e.repeat ? "repeat" : host.now();
    });
    b.addEventListener("click", () => {
      const press = began ?? host.now();
      began = null;
      if (settle === null || !ready() || pressTooSoon(press, stoodAt)) return;
      onTaken();
    });
    // A new question always starts with its guard running.
    b.setAttribute("aria-disabled", "true");
    return { button: b, refresh };
  };

  /** "Other options": the hand-on, never guarded, never red. */
  const otherOptions = (): HTMLButtonElement => {
    const b = make("button", "", T.PASSKEY_PROMPT_OTHER_OPTIONS);
    b.className = "ghost pk-other";
    b.type = "button";
    b.addEventListener("click", () => {
      if (settle === null) return;
      leaveCode();
      answer({ kind: "deny" });
    });
    return b;
  };

  /** The master-password field, labelled "Master password for {email} on {server}". */
  const passwordField = (account: PromptAccount): { wrap: HTMLDivElement; input: HTMLInputElement } => {
    const wrap = make("div", "pk-field");
    const label = make("label", "pk-field-label", fillApproved(MASTER_PASSWORD_FOR_ON, account.email, serverShown(account)));
    label.htmlFor = "pk-pw";
    const input = make("input", "pk-pw");
    input.id = "pk-pw";
    input.type = "password";
    input.autocomplete = "current-password";
    fields.push(input);
    wrap.append(label, input);
    return { wrap, input };
  };

  /** Puts [parts] on screen as the new question: the guard's clock restarts, and [focus] takes the focus. */
  const stand = (parts: HTMLElement[], focus: HTMLElement, guarded: (() => void) | null): void => {
    shown++;
    const mine = shown;
    stoodAt = host.now();
    const main = make("main", "pk");
    main.append(...parts);
    root.replaceChildren(main);
    focus.focus();
    // The dimmed press goes live once the guard has passed (the press itself is checked by pressTooSoon at the click).
    if (guarded !== null) host.later(() => void (mine === shown && guarded()), FORGET_SECOND_STEP_AFTER_MS);
  };

  const presses = (...b: HTMLElement[]): HTMLDivElement => {
    const d = make("div", "pk-presses");
    d.append(...b);
    return d;
  };

  const msgLine = (): HTMLParagraphElement => {
    const p = make("p", "pk-msg");
    p.id = "pk-msg";
    p.hidden = true;
    return p;
  };

  function drawLocked(call: PasskeyPromptCall, account: PromptAccount): void {
    const q = questionLine(fillApproved(call.kind === "create" ? T.PASSKEY_PROMPT_UNLOCK_CREATE : T.PASSKEY_PROMPT_UNLOCK_SIGNIN, call.site));
    const { wrap, input } = passwordField(account);
    const msg = msgLine();
    const unlock = make("button", "", T.UNLOCK);
    unlock.className = "primary pk-unlock";
    unlock.type = "button";
    // The two-step code, where the account has one: the popup's own code step and words (TOTP_ENTER_CODE, its retry
    // lines), in the window. No quick unlock (PIN) is offered here.
    const codeWrap = make("div", "pk-field");
    codeWrap.hidden = true;
    const codeLabel = make("label", "pk-field-label", T.ONE_TIME_CODE_LABEL);
    codeLabel.htmlFor = "pk-code";
    const code = make("input", "pk-code");
    code.id = "pk-code";
    code.type = "text";
    code.inputMode = "numeric";
    code.autocomplete = "one-time-code";
    fields.push(code);
    codeWrap.append(codeLabel, code);
    const verify = make("button", "", T.VERIFY);
    verify.className = "primary pk-verify-code";
    verify.type = "button";
    verify.hidden = true;
    let busy = false;
    let badCodes = 0;
    const showErr = (code: string | undefined): void => {
      const m = unlockErrorMessage(code as Parameters<typeof unlockErrorMessage>[0], account.email);
      setLiveMsgBlocks(msg, "pk-msg err", "alert", m.title, m.body);
    };
    const toCode = (): void => {
      input.value = "";
      wrap.hidden = true;
      unlock.hidden = true;
      codeWrap.hidden = false;
      verify.hidden = false;
      code.value = "";
      badCodes = 0;
      codeOpen = true;
      setLiveMsgBlocks(msg, "pk-msg", "status", null, unlockErrorCopy("totp_required"));
      code.focus();
    };
    const toPassword = (): void => {
      codeWrap.hidden = true;
      verify.hidden = true;
      wrap.hidden = false;
      unlock.hidden = false;
      code.value = "";
      input.focus();
    };
    const go = async (): Promise<void> => {
      if (busy || settle === null || input.value === "") return;
      busy = true;
      unlock.setAttribute("aria-busy", "true");
      try {
        const r = await host.unlock(account.email, input.value);
        if (settle === null) {
          input.value = "";
          return;
        }
        if (r?.ok === true) {
          input.value = "";
          answer({ kind: "unlocked" });
        } else if (r?.code === "totp_required") {
          toCode();
        } else {
          input.value = "";
          if (r?.code !== "aborted") {
            showErr(r?.code);
            input.select();
          }
        }
      } finally {
        busy = false;
        unlock.removeAttribute("aria-busy");
      }
    };
    const goCode = async (): Promise<void> => {
      const digits = code.value.replace(/\D/g, "");
      if (busy || settle === null) return;
      if (digits.length < 6) {
        setLiveMsgBlocks(msg, "pk-msg", "status", null, T.ENTER_ALL_DIGITS);
        code.focus();
        return;
      }
      busy = true;
      verify.setAttribute("aria-busy", "true");
      try {
        const r = await host.unlockCode(digits);
        if (settle === null) {
          code.value = "";
          return;
        }
        if (r?.ok === true) {
          // The code unlocked andvari: the worker's code step is over, with nothing to cancel.
          codeOpen = false;
          code.value = "";
          answer({ kind: "unlocked" });
          return;
        }
        if (r?.code === "aborted") return;
        if (r?.code === "totp_bad_code" && ++badCodes < 3) {
          showErr(r.code);
          code.select();
          return;
        }
        // The popup's rule: the bad-code cap, expiry, rate limit or any other refusal ends the code step.
        const capped = badCodes >= 3;
        if (codeOpen) {
          codeOpen = false;
          await host.cancelCode();
        }
        toPassword();
        if (capped) setLiveMsgBlocks(msg, "pk-msg err", "alert", null, T.TOO_MANY_WRONG_CODES);
        else showErr(r?.code);
      } finally {
        busy = false;
        verify.removeAttribute("aria-busy");
      }
    };
    unlock.addEventListener("click", () => void go());
    verify.addEventListener("click", () => void goCode());
    input.addEventListener("keydown", (e: KeyboardEvent) => {
      if (e.key === "Enter" && !e.repeat) {
        e.preventDefault();
        void go();
      }
    });
    code.addEventListener("keydown", (e: KeyboardEvent) => {
      if (e.key === "Enter" && !e.repeat) {
        e.preventDefault();
        void goCode();
      }
    });
    stand([q, wrap, codeWrap, msg, presses(unlock, verify, otherOptions())], input, null);
  }

  // A passkey on the create's exclude list: told before any press, naming the site from the call. Its allow (OK,
  // guarded) gives the site InvalidStateError and carries no master password, even where the call's verify is true.
  function drawExcluded(call: PasskeyPromptCall): void {
    const q = questionLine(fillApproved(T.PASSKEY_PROMPT_ALREADY_HAS, call.site));
    const yes = guardedPress(T.OK, () => true, () => answer({ kind: "allow", choice: null }));
    stand([q, presses(yes.button, otherOptions())], q, yes.refresh);
  }

  // [wrongBefore]: this call asks again for the same request after the window's last allow carried a master password,
  // which the worker found wrong (the only road by which a call follows such an allow): the wrong-password line stands
  // under the field.
  function drawQuestion(call: PasskeyPromptCall, account: PromptAccount, wrongBefore: boolean): void {
    const create = call.kind === "create";
    const parts: HTMLElement[] = [];
    const q = questionLine(fillApproved(create ? T.PASSKEY_PROMPT_CREATE_TITLE : T.PASSKEY_PROMPT_SIGNIN_TITLE, call.site));
    parts.push(q);
    let chosen: unknown = undefined;
    let hasChoice = create;
    const rows: HTMLButtonElement[] = [];
    let refreshYes: () => void = () => undefined;
    if (create) {
      if (call.accountName !== null) parts.push(siteAccount(call.accountName));
    } else if (call.candidates.length === 1) {
      parts.push(siteAccount(call.candidates[0]!.accountName));
      chosen = call.candidates[0]!.ref;
      hasChoice = true;
    } else {
      // Several passkeys fit: the person chooses the account; "Sign in" is live once a row is chosen and the guard has
      // passed.
      const heading = make("p", "pk-choose", T.PASSKEY_PROMPT_CHOOSE);
      heading.id = "pk-choose";
      const list = make("div", "pk-rows");
      list.setAttribute("role", "radiogroup");
      list.setAttribute("aria-labelledby", "pk-choose");
      for (const c of call.candidates) {
        const row = make("button", "pk-row");
        row.type = "button";
        row.setAttribute("role", "radio");
        row.setAttribute("aria-checked", "false");
        const name = make("span", "pk-site-words", siteAccountLine(c.accountName));
        name.dir = "auto";
        row.append(name);
        row.addEventListener("click", () => {
          if (settle === null) return;
          chosen = c.ref;
          hasChoice = true;
          for (const r of rows) r.setAttribute("aria-checked", r === row ? "true" : "false");
          refreshYes();
        });
        rows.push(row);
        list.append(row);
      }
      parts.push(heading, list);
    }
    const [vaultBefore, vaultAfter] = aroundSlot(create ? T.PASSKEY_PROMPT_CREATE_VAULT : T.PASSKEY_PROMPT_SIGNIN_VAULT, "{2}");
    const vault = make("p", "", `${vaultBefore}${accountShown(account)}${vaultAfter}`);
    vault.className = "pk-line pk-vault";
    parts.push(vault);
    let field: HTMLInputElement | null = null;
    if (call.verify) {
      parts.push(make("p", "pk-verify", fillApproved(create ? T.PASSKEY_PROMPT_VERIFY_CREATE : T.PASSKEY_PROMPT_VERIFY_SIGNIN, call.site)));
      const f = passwordField(account);
      field = f.input;
      parts.push(f.wrap);
      if (wrongBefore) {
        // Drawn as the unlock in place draws a wrong password: the line under the field in red, the field outlined red
        // (aria-invalid), empty, and the focus back in it.
        const wrong = msgLine();
        setLiveMsgBlocks(wrong, "pk-msg err", "alert", null, T.PASSKEY_PROMPT_WRONG_PASSWORD);
        f.input.setAttribute("aria-invalid", "true");
        f.input.setAttribute("aria-describedby", wrong.id);
        f.input.value = "";
        parts.push(wrong);
      }
    }
    const ready = (): boolean => hasChoice && (field === null || field.value !== "");
    const yes = guardedPress(create ? T.PASSKEY_PROMPT_CREATE_PRESS : T.PASSKEY_PROMPT_SIGNIN_PRESS, ready, () => {
      const masterPassword = field?.value;
      if (field !== null) field.value = "";
      allowedWithPassword = masterPassword !== undefined;
      allowed = create ? "create" : "signIn";
      if (create) {
        // The window stays for the last state (saved, or not kept); the press stays dimmed while it waits.
        yes.button.setAttribute("aria-disabled", "true");
        answer(masterPassword === undefined ? { kind: "allow", choice: null } : { kind: "allow", choice: null, masterPassword });
      } else {
        answer(masterPassword === undefined ? { kind: "allow", choice: chosen } : { kind: "allow", choice: chosen, masterPassword });
      }
    });
    refreshYes = yes.refresh;
    if (field !== null) {
      const f = field;
      f.addEventListener("input", () => yes.refresh());
      // Enter in the field is a press on the yes press: a held Enter's repeat never answers, nor does one too soon.
      f.addEventListener("keydown", (e: KeyboardEvent) => {
        if (e.key !== "Enter") return;
        e.preventDefault();
        if (e.repeat || settle === null || !ready() || pressTooSoon(host.now(), stoodAt)) return;
        yes.button.click();
      });
    }
    parts.push(presses(yes.button, otherOptions()));
    stand(parts, wrongBefore && field !== null ? field : q, () => {
      // The guard has passed: the press goes live (if its other condition holds).
      if (settle !== null) yes.refresh();
    });
  }

  /** A last state: [words] where the question stood, red when [failed], with OK that closes the window. */
  const drawLast = (words: string, failed: boolean): void => {
    ended = true;
    const q = questionLine(words, failed ? "pk-q pk-failed" : "pk-q pk-done");
    const ok = make("button", "", T.OK);
    ok.className = "primary pk-ok";
    ok.type = "button";
    ok.addEventListener("click", () => host.close());
    stand([q, presses(ok)], q, null);
  };

  return {
    ask(call, account) {
      // A new question while one waits: the earlier one is over (the worker sends one call at a time).
      leaveCode();
      if (settle !== null) answer({ kind: "timeout" });
      emptyFields();
      fields = [];
      const wrongBefore = allowedWithPassword && !call.locked && call.verify;
      allowedWithPassword = false;
      allowed = null;
      ended = false;
      lastSite = call.site;
      return new Promise<PasskeyPromptAnswer>((resolve) => {
        settle = resolve;
        if (call.locked) drawLocked(call, account);
        else if (call.kind === "create" && call.excluded) drawExcluded(call);
        else drawQuestion(call, account, wrongBefore);
        beat();
      });
    },
    end(end, site) {
      leaveCode();
      if (settle !== null) answer({ kind: "timeout" });
      emptyFields();
      fields = [];
      allowedWithPassword = false;
      allowed = null;
      // Failed answers to the person's own press take red words where the question stood. A passkey saved after the
      // site stopped waiting is one: the site never got it. So is a save whose answer was lost: the site is refused.
      drawLast(endWords(end, site), end !== "saved" && end !== "replaced");
    },
    get ended() {
      return ended;
    },
    windowClosing() {
      leaveCode();
      if (settle !== null) answer({ kind: "timeout" });
    },
    linkLost() {
      if (ended) return;
      leaveCode();
      for (const f of fields) {
        f.value = "";
        f.disabled = true;
      }
      if (settle !== null) answer({ kind: "timeout" });
      fields = [];
      // No call came before the drop: there is no site to name and nothing was asked.
      if (lastSite === null) return;
      const words = allowed === "create" ? T.PASSKEY_PROMPT_CANNOT_TELL : allowed === "signIn" ? T.PASSKEY_PROMPT_LINK_LOST_SIGNIN : T.PASSKEY_PROMPT_LINK_LOST;
      allowed = null;
      drawLast(fillApproved(words, lastSite), true);
    },
  };
}
