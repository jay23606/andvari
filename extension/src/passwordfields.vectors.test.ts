// node --test. Grades spec/test-vectors/next/password-fields.json in the extension: a stored password is filled into,
// and captured from, only a field that is a password by its type or its autocomplete hint. A plain text field named
// passport, passenger, compass, bypass or passage, or even password, is not one. Native (android) rows are not the
// extension's and are skipped. Every mismatch is listed, not only the first.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { captureField, fillTarget, isPasswordField, stubInput, type HtmlRow } from "./testing/passwordsseam.ts";

interface FieldCase {
  case: string;
  platform: string;
  html?: HtmlRow;
  fill: boolean;
  save: boolean;
  replaces?: string;
}
interface FormField {
  key: string;
  platform: string;
  html?: HtmlRow;
  value: string | null;
}
interface FormCase {
  case: string;
  fields: FormField[];
  fill: string[];
  capture: string | null;
}

const file = fileURLToPath(new URL("../../spec/test-vectors/next/password-fields.json", import.meta.url));
const v = JSON.parse(readFileSync(file, "utf-8")) as { fields: FieldCase[]; forms: FormCase[] };
const htmlFields = v.fields.filter((c) => c.platform === "html");
const htmlForms = v.forms.filter((f) => f.fields.every((x) => x.platform === "html"));

test("the vector file has what it promises for the extension", () => {
  assert.ok(htmlFields.length >= 55, `html rows: ${htmlFields.length}`);
  assert.ok(htmlFields.some((c) => c.fill) && htmlFields.some((c) => !c.fill));
  const flipped = htmlFields.filter((c) => c.replaces !== undefined);
  assert.ok(flipped.length >= 5, `flipped rows: ${flipped.length}`);
  for (const c of flipped) assert.ok(!c.fill && !c.save, c.case);
  assert.ok(flipped.some((c) => c.html?.name === "passport_expiry"));
  assert.ok(htmlForms.length >= 6);
});

test("fill: the stored password goes only into password fields", () => {
  const wrong: string[] = [];
  for (const c of htmlFields) {
    const el = stubInput(c.html!, "");
    const fills = fillTarget([el]) === el;
    if (fills !== c.fill) wrong.push(`${c.case}: fill wanted ${c.fill}, got ${fills}`);
    if (isPasswordField(el) !== c.fill) wrong.push(`${c.case}: password field wanted ${c.fill}, got ${isPasswordField(el)}`);
  }
  assert.deepEqual(wrong, []);
});

test("save: only a password field's value is captured as the password", () => {
  const wrong: string[] = [];
  for (const c of htmlFields) {
    const el = stubInput(c.html!, "typed");
    const captured = captureField([el]) === el;
    if (captured !== c.save) wrong.push(`${c.case}: capture wanted ${c.save}, got ${captured}`);
  }
  assert.deepEqual(wrong, []);
});

test("whole forms: the right field is filled and the right field is captured", () => {
  const wrong: string[] = [];
  for (const f of htmlForms) {
    const els = f.fields.map((x) => stubInput(x.html!, x.value ?? ""));
    const keyOf = (el: unknown): string | null => {
      const i = els.indexOf(el as never);
      return i < 0 ? null : f.fields[i]!.key;
    };
    const target = fillTarget(els);
    const fills = target === null ? [] : [keyOf(target)];
    if (JSON.stringify(fills) !== JSON.stringify(f.fill)) wrong.push(`${f.case}: fill wanted ${JSON.stringify(f.fill)}, got ${JSON.stringify(fills)}`);
    const captured = keyOf(captureField(els));
    if (captured !== f.capture) wrong.push(`${f.case}: capture wanted ${f.capture}, got ${captured}`);
  }
  assert.deepEqual(wrong, []);
});

test("control: a plain sign-in still fills and captures its password", () => {
  const f = v.forms.find((x) => x.case === "plain sign-in")!;
  const els = f.fields.map((x) => stubInput(x.html!, x.value ?? ""));
  assert.equal(fillTarget(els), els[1]);
  assert.equal(captureField(els)?.value, "new-pw");
});
