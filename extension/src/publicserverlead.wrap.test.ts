// node --test. The server choice's lead line (#confirm-server-lead, the public server's line under "Choose your server")
// is one line at the popup's own size. At a raised minimum font size it wraps, and left to itself it can leave "13+"
// alone on the second line or split "the" from "US". With text-wrap: balance its lines come out even; at the sizes
// measured it then breaks between two of its parts, never inside one. Only the lead is balanced: the text under the
// address shares the lead's class (.confirm-server-body), and balancing that class would also redraw its two lines at
// the popup's own size. Browsers without text-wrap ignore the rule and wrap as before. Read from the stylesheet the
// popup's markup links, as popup.rendered.test.ts reads it.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";

const read = (p: string) => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf-8");
const html = read("../popup.html");
/** The stylesheets the popup's markup links, each with its text. */
const sheets = [...html.matchAll(/<link rel="stylesheet" href="([^"]+)"/g)].map((m) => ({ name: m[1]!, text: read(`../${m[1]!}`) }));

/** A selector list cut at its top-level commas, each selector with its white space made single. */
const splitList = (list: string): string[] => {
  const out: string[] = [];
  let depth = 0;
  let at = 0;
  for (let i = 0; i < list.length; i++) {
    if (list[i] === "(") depth++;
    else if (list[i] === ")") depth--;
    else if (list[i] === "," && depth === 0) {
      out.push(list.slice(at, i));
      at = i + 1;
    }
  }
  out.push(list.slice(at));
  return out.map((s) => s.replace(/\s+/g, " ").trim()).filter((s) => s !== "");
};
/** Every rule of the linked sheets (comments left out), one entry per selector of its list. */
const rules = sheets.flatMap((s) =>
  [...s.text.replace(/\/\*[\s\S]*?\*\//g, "").matchAll(/([^{}]+)\{([^{}]*)\}/g)].flatMap((m) =>
    splitList(m[1]!).map((sel) => ({ sheet: s.name, sel, body: m[2]! })),
  ),
);
/** The value a declaration block gives the named property, or undefined when it gives none. */
const valueOf = (body: string, prop: string) => new RegExp(`(?:^|[;\\s])${prop}:\\s*([^;]+?)\\s*(?:;|$)`).exec(body)?.[1];
/** A block that balances its lines, by the shorthand or by its longhand. */
const balances = (body: string) =>
  /(?:^|\s)balance(?:\s|$)/.test(valueOf(body, "text-wrap") ?? "") || valueOf(body, "text-wrap-style") === "balance";

test("the server choice's lead line balances its lines when it wraps", () => {
  assert.ok(sheets.length > 0, "the popup links a stylesheet");
  assert.ok(html.includes('id="confirm-server-lead"'), "the popup draws the lead line under its own id");
  const lead = rules.filter((r) => r.sel === "#confirm-server-lead");
  assert.ok(
    lead.some((r) => valueOf(r.body, "text-wrap") === "balance"),
    `a rule on #confirm-server-lead sets text-wrap: balance (rules on it: ${JSON.stringify(lead)})`,
  );
});

test("the text under the address keeps its own wrap: no rule on .confirm-server-body balances its lines", () => {
  // By the class the lead shares, or by the body's own id.
  const body = rules.filter((r) => /[.#]confirm-server-body(?![\w-])/.test(r.sel));
  assert.ok(body.length > 0, "the body text's own rule is found");
  for (const r of body) assert.ok(!balances(r.body), `${r.sheet}: ${r.sel} balances the body text's lines`);
});
