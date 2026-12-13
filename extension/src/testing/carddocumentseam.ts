// THE seam for the card and document-field tests: the only place they name product code. A fix may rename or move
// what an entry calls; the entry keeps its meaning. Each entry says what it means and what it calls today.
import { digitsOnly, luhnValid, padMonth, yearTo4 } from "../card.ts";
import { deriveCardWrite, parseExpiryParts, splitPan, type CardFillValues, type CardTargetMeta } from "../cardfill.ts";
import { classifyCardField, classifyCardSelect, demoteCsc, fieldSignalOf, labelSourcesOf, loginKindOf, postalIsAmbiguous, type CardFieldKind } from "../detect.ts";
import { classify } from "../urimatch.ts";

/** One html control as the vector file gives it (null = attribute absent). */
export interface HtmlDecl {
  tag: string;
  type: string | null;
  name: string | null;
  id: string | null;
  label: string | null;
  ariaLabel: string | null;
  placeholder: string | null;
  autocomplete: string | null;
  maxlength: number | null;
  inputmode: string | null;
  options: string[] | null;
}

/** A stand-in for an <input> or <select>: what detect.ts and the fill read off one. */
export interface StubControl {
  tagName: string;
  type: string;
  name: string;
  id: string;
  value: string;
  placeholder: string;
  maxLength: number;
  options: { value: string; text: string }[];
  labels: { textContent: string }[];
  getAttribute(name: string): string | null;
  getRootNode(): { getElementById(id: string): null };
}

// detect.ts tells inputs from selects with `instanceof HTMLInputElement` / `HTMLSelectElement`. Node has neither, so
// the seam installs empty stand-ins when they are missing and gives every stub the matching prototype.
class StubHtmlInput {}
class StubHtmlSelect {}
const g = globalThis as unknown as Record<string, unknown>;
if (typeof g.HTMLInputElement !== "function") g.HTMLInputElement = StubHtmlInput;
if (typeof g.HTMLSelectElement !== "function") g.HTMLSelectElement = StubHtmlSelect;
const protoOf = (name: string): object => (g[name] as { prototype: object }).prototype;

/** A stub control for one declared field holding [value]. The DOM's `type` is lower case, "text" when the attribute is
 *  absent, and "select-one" for a select; maxLength is -1 when undeclared; a select's options carry value = text. */
export function stubControl(h: HtmlDecl, value = ""): StubControl {
  const isList = h.tag === "select";
  const attrs: Record<string, string | null> = {
    type: h.type,
    name: h.name,
    id: h.id,
    autocomplete: h.autocomplete,
    "aria-label": h.ariaLabel,
    placeholder: isList ? null : h.placeholder,
    maxlength: h.maxlength === null ? null : String(h.maxlength),
    inputmode: h.inputmode,
  };
  const el: StubControl = {
    tagName: isList ? "SELECT" : "INPUT",
    type: isList ? "select-one" : (h.type ?? "text").toLowerCase(),
    name: h.name ?? "",
    id: h.id ?? "",
    value,
    placeholder: isList ? "" : (h.placeholder ?? ""),
    maxLength: h.maxlength ?? -1,
    options: (h.options ?? []).map((o) => ({ value: o, text: o })),
    labels: h.label === null ? [] : [{ textContent: h.label }],
    getAttribute: (n: string) => attrs[n] ?? null,
    getRootNode: () => ({ getElementById: () => null }),
  };
  return Object.setPrototypeOf(el, protoOf(isList ? "HTMLSelectElement" : "HTMLInputElement")) as StubControl;
}

/** MEANING: the vector spelling of a card kind ("none" for no card kind). */
export function cardName(kind: CardFieldKind | null): string {
  switch (kind) {
    case "cardnumber":
      return "cc-number";
    case "cardexpiry":
      return "cc-exp";
    case "cardexpmonth":
      return "cc-exp-month";
    case "cardexpyear":
      return "cc-exp-year";
    case "cardcvv":
      return "cc-csc";
    case "cardname":
      return "cc-name";
    case "cardtype":
      return "cc-type";
    case "cardpostal":
      return "cc-postal";
    default:
      return "none";
  }
}

/**
 * MEANING: one control's card verdict as the page scan collects it, before the form is built.
 * NOW: collect()'s card lines (detect.ts, not exported): a select through classifyCardSelect over its name, id,
 * autocomplete and label sources; an input through classifyCardField over fieldSignalOf, its id and, only while
 * classify() calls it none, its label sources.
 * MUST BECOME: the exported per-control verdict collect() uses, if the fix moves the decision into collect().
 */
export function cardKindOf(el: StubControl): CardFieldKind | null {
  const sig = fieldSignalOf(el as never);
  if (el.tagName === "SELECT") return classifyCardSelect(sig.htmlNameOrId ?? null, el.id, sig.hints ?? [], labelSourcesOf(el as never));
  return classifyCardField(sig, el.id, classify(sig) === "none" ? labelSourcesOf(el as never) : undefined);
}

/**
 * MEANING: each control's kind in the card form a fill writes and a save reads (null: not in it), index-aligned.
 * NOW: buildCardForm (detect.ts, not exported): no card number among the verdicts, no card form at all; else each
 * verdict through demoteCsc (a password-typed field named like a code becomes the code), and more than one postal
 * field drops them all (postalIsAmbiguous).
 * MUST BECOME: the exported form step, if the fix filters while building the card form.
 */
export function cardFormKinds(form: readonly StubControl[]): (CardFieldKind | null)[] {
  const verdicts = form.map(cardKindOf);
  if (!verdicts.includes("cardnumber")) return form.map(() => null);
  const kinds = form.map((el, i) => {
    const v = verdicts[i] ?? null;
    if (v !== null) return demoteCsc(v, el.type, el.name, el.id, el as never);
    // A field enters the scan's pool with no card verdict only as a password field; only such a field can be demoted.
    return loginKindOf(fieldSignalOf(el as never)) === "password" ? demoteCsc(null, el.type, el.name, el.id, el as never) : null;
  });
  return postalIsAmbiguous(kinds) ? kinds.map((k) => (k === "cardpostal" ? null : k)) : kinds;
}

/** The fill's view of one control (content.ts cardTargetOf, not exported). */
function targetOf(el: StubControl): CardTargetMeta {
  if (el.tagName === "SELECT") return { tag: "select", type: el.type, maxLength: null, placeholder: null, options: el.options };
  return { tag: "input", type: el.type, maxLength: el.maxLength === -1 ? null : el.maxLength, placeholder: el.placeholder === "" ? null : el.placeholder, options: null };
}

/**
 * MEANING: the indexes of the controls a picked card writes a value into.
 * NOW: content.ts applyCardFill's choice over the card form (not exported): more than one card-number input splits
 * the number across them (splitPan; when it cannot, the first box takes it whole), every other field takes
 * deriveCardWrite's one write, or none.
 * MUST BECOME: the same choice over the exported form step.
 */
export function cardWrites(form: readonly StubControl[], values: CardFillValues): number[] {
  const kinds = cardFormKinds(form);
  const written = new Set<number>();
  const panBoxes = form.flatMap((el, i) => (kinds[i] === "cardnumber" && el.tagName === "INPUT" ? [i] : []));
  if (panBoxes.length > 1) {
    const chunks = splitPan(values.number, panBoxes.map((i) => (form[i]!.maxLength === -1 ? null : form[i]!.maxLength)));
    if (chunks !== null) {
      for (let n = 0; n < panBoxes.length; n++) if (chunks[n] !== "") written.add(panBoxes[n]!);
    } else if (deriveCardWrite("cardnumber", targetOf(form[panBoxes[0]!]!), values) !== null) written.add(panBoxes[0]!);
  }
  form.forEach((el, i) => {
    const kind = kinds[i];
    if (kind === null || kind === undefined) return;
    if (panBoxes.length > 1 && kind === "cardnumber") return;
    if (deriveCardWrite(kind, targetOf(el), values) !== null) written.add(i);
  });
  return [...written].sort((a, b) => a - b);
}

/** What a save reads as the card (the extension never reads a card code). */
export interface CardCapture {
  number: string;
  expMonth: string;
  expYear: string;
}

/**
 * MEANING: what a save of the submitted form reads as the card (null: no card is captured).
 * NOW: content.ts readCardFormFields over the card form (not exported): the card-number fields' values joined and
 * Luhn-checked, the first month and the first year, else the first combined expiry parsed.
 * MUST BECOME: the same reading over the exported form step.
 */
export function capture(form: readonly StubControl[]): CardCapture | null {
  const kinds = cardFormKinds(form);
  const first = (k: CardFieldKind): StubControl | undefined => form.find((_, i) => kinds[i] === k);
  let numberRaw = "";
  form.forEach((el, i) => {
    if (kinds[i] === "cardnumber") numberRaw += el.value;
  });
  if (!luhnValid(numberRaw)) return null;
  const monthF = first("cardexpmonth");
  const yearF = first("cardexpyear");
  const expiryF = first("cardexpiry");
  let expMonth = monthF ? (padMonth(monthF.value) ?? "") : "";
  let expYear = yearF ? (yearTo4(yearF.value) ?? "") : "";
  if ((expMonth === "" || expYear === "") && expiryF) {
    const p = parseExpiryParts(expiryF.value);
    if (p) {
      if (expMonth === "") expMonth = p.expMonth;
      if (expYear === "") expYear = p.expYear;
    }
  }
  return { number: digitsOnly(numberRaw), expMonth, expYear };
}
