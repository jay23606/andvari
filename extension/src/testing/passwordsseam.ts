// THE seam for the password-field tests: the only place they name product code. A fix may rename or move what an
// entry calls; the entry keeps its meaning. Each entry says what it means and what it calls today.
import { chooseEnteredCapture, fieldSignalOf, isPasswordInput, passwordSlots } from "../detect.ts";
import { resolveSaveAction, saveTargetFor, type LoginLike, type ResolveAction } from "../savetarget.ts";

/** One html field as the vector file gives it (null = attribute absent). */
export interface HtmlRow {
  type: string | null;
  name: string | null;
  id: string | null;
  autocomplete: string | null;
  ariaLabel: string | null;
  placeholder: string | null;
}

/** A stand-in for an <input>: what detect.ts reads off one (type, name, id, value, getAttribute). The DOM's `type`
 *  is lower case and "text" when the attribute is absent. */
export interface StubInput {
  type: string;
  name: string;
  id: string;
  value: string;
  placeholder: string;
  getAttribute(name: string): string | null;
}

export function stubInput(h: HtmlRow, value = ""): StubInput {
  const attrs: Record<string, string | null> = {
    type: h.type,
    name: h.name,
    id: h.id,
    autocomplete: h.autocomplete,
    "aria-label": h.ariaLabel,
    placeholder: h.placeholder,
  };
  return {
    type: (h.type ?? "text").toLowerCase(),
    name: h.name ?? "",
    id: h.id ?? "",
    value,
    placeholder: h.placeholder ?? "",
    getAttribute: (n: string) => attrs[n] ?? null,
  };
}

/**
 * MEANING: the field joins its form's password fields (the fields a fill writes the stored password into and a save
 * reads). NOW: detect.ts isPasswordInput, collect()'s admission. WAS: a fillable type, then classify(fieldSignalOf(el)) == "password".
 * MUST BECOME: whatever decides membership of LoginForm.passwords after the fix (export it from detect.ts and call it
 * here, if the gate moves out of classify).
 */
export function isPasswordField(el: StubInput): boolean {
  return isPasswordInput(el as never);
}

/** MEANING: the field is the site's new-password box. TODAY: fieldSignalOf(el).isNewPassword. */
export function isNewPassword(el: StubInput): boolean {
  return fieldSignalOf(el as never).isNewPassword;
}

/** The form's password slots as buildLoginForm sets them (detect.ts passwordSlots over the admitted fields). */
function slots(form: readonly StubInput[]): { passwords: StubInput[]; newPasswords: StubInput[]; primary: StubInput } | null {
  const passwords = form.filter(isPasswordField);
  const s = passwordSlots(passwords, isNewPassword);
  return s === null ? null : { passwords, newPasswords: s.newPasswords, primary: s.primary };
}

/**
 * MEANING: the field a picked login writes the stored password into (null: none, the form is a user-name step or
 * nothing). TODAY: buildLoginForm's `password` (its primary). MUST BECOME: a pure form function exported from detect.ts.
 */
export function fillTarget(form: readonly StubInput[]): StubInput | null {
  return slots(form)?.primary ?? null;
}

/**
 * MEANING: the field whose value a save reads as the password at submit (null: no password is captured, so no save
 * or update is offered). TODAY: content.ts captureField: chooseEnteredCapture over buildLoginForm's slots, a field
 * with a value counting as entered. MUST BECOME: that exported form function feeding the same choice.
 */
export function captureField(form: readonly StubInput[]): StubInput | null {
  const s = slots(form);
  if (s === null) return null;
  return chooseEnteredCapture(s.passwords, s.newPasswords, s.primary, (el) => el.value !== "");
}

/** MEANING: the capture-time save target (an Update banner) for a captured login. TODAY: savetarget.ts saveTargetFor. */
export function saveTarget<T extends LoginLike>(matches: readonly T[], username: string, password: string): T | undefined {
  return saveTargetFor(matches, username, password);
}

/** MEANING: what the save does once the vault is open. TODAY: savetarget.ts resolveSaveAction with no frozen target. */
export function resolveAction<T extends LoginLike>(matches: readonly T[], username: string, password: string): ResolveAction<T> {
  return resolveSaveAction(undefined, matches, username, password);
}
