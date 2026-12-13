// node --test. A passport number typed on a booking page must never replace the stored password. The capture engine
// sends what it reads as the password to the service worker, which offers an Update of the stored login for the same
// site and user name (saveTargetFor) and applies it once the vault is open (resolveSaveAction). So no password may be
// captured from such a field: on a form with no password field nothing is sent as a password (the form is a user-name
// step at most), and on a form that also has a real password field the capture reads that field. Controls: a real
// password change is still offered as an Update with the new password.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { captureField, resolveAction, saveTarget, stubInput, type HtmlRow } from "./testing/passwordsseam.ts";

interface FormCase {
  case: string;
  fields: { key: string; platform: string; html?: HtmlRow; value: string | null }[];
  stored: { username: string; password: string };
}

const file = fileURLToPath(new URL("../../spec/test-vectors/next/password-fields.json", import.meta.url));
const forms = (JSON.parse(readFileSync(file, "utf-8")) as { forms: FormCase[] }).forms;

/** One submit on the page, as the capture engine and the service worker see it. */
function submit(name: string) {
  const f = forms.find((x) => x.case === name);
  assert.ok(f, name);
  const els = f.fields.map((x) => stubInput(x.html!, x.value ?? ""));
  const email = f.fields.findIndex((x) => x.key === "email");
  const username = email < 0 ? "" : els[email]!.value;
  const stored = { itemId: "stored", doc: { login: { username: f.stored.username, password: f.stored.password } } };
  const field = captureField(els);
  const password = field?.value ?? "";
  // The worker's two decisions for a captured password; a capture with no password is no save at all.
  const update = password === "" ? undefined : saveTarget([stored], username, password);
  const action = password === "" ? null : resolveAction([stored], username, password);
  return { f, password, update, action, stored };
}

test("a booking page with a passport field captures no password, so no Update of the stored login", () => {
  const r = submit("booking page");
  assert.equal(r.password, "", "the passport number is not read as the password");
  assert.equal(r.update, undefined);
  assert.equal(r.action, null);
});

test("a passport field beside the real password is never what is captured", () => {
  for (const name of ["passport above the password", "password with passport and passenger below"]) {
    const r = submit(name);
    assert.notEqual(r.password, "998877", name);
    assert.equal(r.password, "new-pw", name);
  }
});

test("control: a real password change is still offered as an Update with the new password", () => {
  for (const name of ["change password", "plain sign-in", "shown password with its hint"]) {
    const r = submit(name);
    assert.equal(r.password, "new-pw", name);
    assert.equal(r.update, r.stored, `${name}: the Update names the stored login`);
    assert.deepEqual(r.action, { kind: "update", target: r.stored }, name);
  }
});

test("control: the rig's worker decisions do offer an Update for any captured value (the reason the capture matters)", () => {
  const stored = { itemId: "stored", doc: { login: { username: "traveller@example.com", password: "old-pw" } } };
  assert.equal(saveTarget([stored], "traveller@example.com", "998877"), stored);
  assert.deepEqual(resolveAction([stored], "traveller@example.com", "998877"), { kind: "update", target: stored });
});
