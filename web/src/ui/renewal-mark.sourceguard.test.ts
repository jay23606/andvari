import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { SIGN_IN_MARK_FIELD, writeAsSignIn } from "./o2renewal.seam.testkit";
import * as opensession from "./opensession";
import * as session from "./session";

/**
 * Source backstop for rule 4 (the behaviour itself is pinned in tabsession-renewal.test.ts): the sign-in mark is made by
 * the sign-in's write only, never on the renewal path (makeClient's rotation hook, ApiClient), and the seam's sign-in
 * write is the very function the entry calls. A form these checks miss is no excuse: the behaviour tests are the gate.
 */

const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));
const read = (p: string) => readFileSync(here(p), "utf8");

/** The text of the top-level function that starts at [head], up to its closing brace at the start of a line. */
function bodyOf(src: string, head: string): string {
  const at = src.indexOf(head);
  expect(at, `${head} is in the file`).toBeGreaterThanOrEqual(0);
  const end = src.indexOf("\n}\n", at);
  expect(end).toBeGreaterThan(at);
  return src.slice(at, end);
}

/** Any write or read of the mark's field by name: `name:`, `"name"`, `.name`, `[name]` spelled out. */
const namesField = (src: string, field: string) => new RegExp(`(\\b${field}\\s*:)|(["'\`]${field}["'\`])|(\\.${field}\\b)`).test(src);

describe("rule 4, source: the renewal path cannot make a new sign-in mark", () => {
  it("control: the seam's sign-in write is an exported function of session.ts or opensession.ts, and enterVault's record write calls it by name", () => {
    const exported = Object.values(session).includes(writeAsSignIn) || Object.values(opensession).includes(writeAsSignIn);
    expect(exported, "writeAsSignIn is a reference to an exported product function, not a wrapper").toBe(true);
    const enter = bodyOf(read("./opensession.ts"), "export async function enterVault(");
    expect(enter).toContain(`${writeAsSignIn.name}(`);
  });

  it("makeClient's rotation hook makes no fresh value and never calls the sign-in write", () => {
    const hook = bodyOf(read("./session.ts"), "export function makeClient(");
    expect(hook).not.toContain("randomUUID");
    expect(hook).not.toContain("getRandomValues");
    if (writeAsSignIn.name !== "saveSession") expect(hook).not.toContain(`${writeAsSignIn.name}(`);
    if (SIGN_IN_MARK_FIELD !== null) expect(namesField(hook, SIGN_IN_MARK_FIELD), "the hook carries the mark only inside the record it read").toBe(false);
  });

  it("the client (every refresh, adoption and mark write) never names the sign-in mark", () => {
    if (SIGN_IN_MARK_FIELD === null) return; // nothing to look for until the seam names the field (rule 4's behaviour tests are red meanwhile)
    expect(namesField(read("../api/client.ts"), SIGN_IN_MARK_FIELD)).toBe(false);
  });

  it("control: App's storage listener ends a capture on tabsession.anotherSignedInElsewhere, the function the decision tests drive", () => {
    expect(read("./App.tsx")).toMatch(/anotherSignedInElsewhere\(e, activeUserIdRef\.current, loadSession\(\)[^\n]*\)\)\s*endKitCaptures\("sign_out"\)/);
  });
});
