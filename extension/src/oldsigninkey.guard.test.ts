// node --test. No old sign-in key can reach the wire from the extension: outside crypto.ts (which still derives the old
// key, graded by kdf.json) no main source names a field of the old key's family in its code (a name, a property, an
// object key or a string), and crypto.ts names it only where it derives it. The sources are read by the TypeScript
// parser, so comments never count; test files and test kits are not main sources.
import { strict as assert } from "node:assert";
import { readdirSync, readFileSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import ts from "typescript";

const FAMILY = new Set(["authKey", "newAuthKey", "recoveryAuthKey", "currentAuthKey"]);
const SRC = new URL("./", import.meta.url);

/** The main sources: every .ts file under src/ but tests, test kits, test servers and the testing folder. */
function mainSources(): string[] {
  const out: string[] = [];
  for (const e of readdirSync(SRC, { recursive: true, withFileTypes: true })) {
    if (!e.isFile() || !e.name.endsWith(".ts")) continue;
    const rel = relative(fileURLToPath(SRC), join(e.parentPath, e.name)).split(sep).join("/");
    if (rel.startsWith("testing/") || /\.(test|testkit|testserver)\.ts$/.test(e.name)) continue;
    out.push(rel);
  }
  return out.sort();
}

/** Each place in [file] whose code names a family field, as `line: text of the line`. */
function namings(file: string): string[] {
  return namingsIn(file, readFileSync(new URL(file, SRC), "utf8"));
}

/** Each place in the source [text] (named [file]) whose code names a family field, as `line: text of the line`. */
function namingsIn(file: string, text: string): string[] {
  const sf = ts.createSourceFile(file, text, ts.ScriptTarget.Latest, true);
  const hits: string[] = [];
  const visit = (node: ts.Node): void => {
    const named =
      ts.isIdentifier(node) || ts.isPrivateIdentifier(node)
        ? node.text
        : ts.isStringLiteralLike(node)
          ? node.text
          : ts.isTemplateExpression(node)
            ? [node.head.text, ...node.templateSpans.map((s) => s.literal.text)].join(" ")
            : null;
    if (named !== null && [...FAMILY].some((f) => named === f || new RegExp(`\\b${f}\\b`).test(named))) {
      const line = sf.getLineAndCharacterOfPosition(node.getStart(sf)).line;
      hits.push(`${line + 1}: ${text.split("\n")[line]!.trim()}`);
    }
    ts.forEachChild(node, visit);
  };
  visit(sf);
  return [...new Set(hits)];
}

test("the guard reads the extension's main sources, the sign-in road among them", () => {
  const files = mainSources();
  for (const f of ["api.ts", "background.ts", "crypto.ts", "popup.ts", "messages.ts"]) assert.ok(files.includes(f), f);
  assert.ok(!files.some((f) => f.endsWith(".test.ts") || f.startsWith("testing/")));
});

test("the guard sees a family name in code and not in a comment", () => {
  // The guard's own scanner (namingsIn, the one every main source goes through), on sample sources.
  const sf = (src: string) => namingsIn("x.ts", src);
  assert.deepEqual(sf(`// authKey\nconst a = 1;`), []);
  assert.deepEqual(sf(`/* newAuthKey */ const a = 1;`), []);
  assert.deepEqual(sf(`const b = { authKey: k };`), ["1: const b = { authKey: k };"]);
  assert.deepEqual(sf(`const b = { "currentAuthKey": k };`), ['1: const b = { "currentAuthKey": k };']);
  assert.deepEqual(sf(`const a = 1;\nreq.recoveryAuthKey = k;`), ["2: req.recoveryAuthKey = k;"]);
  assert.deepEqual(sf("const t = `the ${x} newAuthKey field`;"), ["1: const t = `the ${x} newAuthKey field`;"]);
  assert.deepEqual(sf(`const s = "send authKey now";`), ['1: const s = "send authKey now";']);
});

test("no main source but crypto.ts names an old sign-in key field in its code", () => {
  const named: string[] = [];
  for (const f of mainSources()) {
    if (f === "crypto.ts") continue;
    for (const h of namings(f)) named.push(`${f}:${h}`);
  }
  assert.deepEqual(named, [], "an old sign-in key field in a main source can reach a request body");
});

test("crypto.ts names the old sign-in key only where it derives it", () => {
  const lines = namings("crypto.ts").map((h) => h.slice(h.indexOf(": ") + 2));
  assert.deepEqual(lines, ["export const authKey = (mk: Uint8Array): Uint8Array => hkdfSha256(mk, EMPTY, INFO_AUTH, KEY_BYTES);"]);
});
