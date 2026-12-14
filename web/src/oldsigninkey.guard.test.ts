// No old sign-in key can reach the wire from the web vault: outside the two places that still derive the old keys
// (crypto/keys.ts and crypto/member-recovery.ts, graded by kdf.json and member-recovery.json), no main source names a
// field of the old key's family in its code (a name, a property, an object key or a string), and those two name it
// only where they derive it. The sources are read by the TypeScript parser, so comments never count; tests, test kits
// and the journey and end-to-end folders are not main sources.
import { readdirSync, readFileSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";
import ts from "typescript";
import { describe, expect, it } from "vitest";

const FAMILY = ["authKey", "newAuthKey", "recoveryAuthKey", "currentAuthKey", "deriveAuthKey", "reauthAuthKey"];
const SRC = fileURLToPath(new URL("./", import.meta.url));

/** The places that derive an old key, each with the exact lines allowed to name it. */
const DERIVERS: Record<string, string[]> = {
  "crypto/keys.ts": ["export const authKey = (mk: Uint8Array) => hkdfSha256(mk, new Uint8Array(0), INFO_AUTH, KEY_BYTES);"],
  "crypto/member-recovery.ts": ["export const recoveryAuthKey = (recoverySecret: Uint8Array): Promise<Uint8Array> =>"],
};

/** The old roads that fail closed (they refuse before any derivation): each names the family only at its own declaration. */
const CLOSED: Record<string, string[]> = {
  "vault/account.ts": [
    "static async deriveAuthKey(_password: string, _kdfSalt: string, _params: KdfParams): Promise<string> {",
    "async reauthAuthKey(_password: string): Promise<string> {",
  ],
};

/** The main sources: every .ts and .tsx file under src/ but tests, test kits, journeys and end-to-end tests. */
function mainSources(): string[] {
  const out: string[] = [];
  for (const e of readdirSync(SRC, { recursive: true, withFileTypes: true })) {
    if (!e.isFile() || !/\.tsx?$/.test(e.name)) continue;
    const rel = relative(SRC, join(e.parentPath, e.name)).split(sep).join("/");
    if (rel.startsWith("journeys/") || rel.startsWith("e2e/") || /\.(test|testkit)\.tsx?$/.test(e.name)) continue;
    out.push(rel);
  }
  return out.sort();
}

/** Any family field as a whole word, built once: the walk below asks it of every name and string in every main source. */
const FAMILY_WORD = new RegExp(`\\b(?:${FAMILY.join("|")})\\b`);

function names(named: string): boolean {
  return FAMILY_WORD.test(named);
}

/** Each place in [text] whose code names a family field, as `line: text of the line`. */
function namingsIn(file: string, text: string): string[] {
  // No parent links: the walk goes down from the file, and a hit's line is read from the file alone. No JSDoc parsed: a
  // doc comment is a comment, never walked (the case above holds with JSDoc parsed and without).
  const sf = ts.createSourceFile(file, text, { languageVersion: ts.ScriptTarget.Latest, jsDocParsingMode: ts.JSDocParsingMode.ParseNone }, false, file.endsWith(".tsx") ? ts.ScriptKind.TSX : ts.ScriptKind.TS);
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
    if (named !== null && names(named)) {
      const line = sf.getLineAndCharacterOfPosition(node.getStart(sf)).line;
      hits.push(`${line + 1}: ${text.split("\n")[line]!.trim()}`);
    }
    ts.forEachChild(node, visit);
  };
  visit(sf);
  return [...new Set(hits)];
}

/**
 * Whether [text] can name a family field at all, read before the parse: every family name holds "uthKey", and a name or
 * string can spell it without those letters only through an escape (a backslash) or, in a .tsx file, a character
 * entity. A file with none of the three is not parsed: its parse could find nothing.
 */
function couldName(file: string, text: string): boolean {
  return text.includes("uthKey") || text.includes("\\") || (file.endsWith(".tsx") && text.includes("&#"));
}

const namings = (file: string): string[] => {
  const text = readFileSync(join(SRC, file), "utf8");
  return couldName(file, text) ? namingsIn(file, text) : [];
};

describe("old sign-in key source guard (web)", () => {
  it("reads the web main sources, the sign-in and kit roads among them, and no test", () => {
    const files = mainSources();
    for (const f of ["api/client.ts", "api/wire.ts", "api/wireclient.ts", "vault/account.ts", "vault/kitflow.ts", "vault/onboardflow.ts", "vault/settingsflow.ts", "ui/account-delete.ts", "crypto/keys.ts"]) {
      expect(files, f).toContain(f);
    }
    expect(files.some((f) => /\.(test|testkit)\.tsx?$/.test(f) || f.startsWith("journeys/") || f.startsWith("e2e/"))).toBe(false);
  });

  it("sees a family name in code, in a key, in a string and in a template, and not in a comment", () => {
    expect(namingsIn("x.ts", "// authKey\nconst a = 1;")).toEqual([]);
    expect(namingsIn("x.ts", "/** authKey {@link newAuthKey} @param recoveryAuthKey the {@link deriveAuthKey} */\nconst a = 1;")).toEqual([]);
    expect(namingsIn("x.ts", "const b = { authKey: k };")).toEqual(["1: const b = { authKey: k };"]);
    expect(namingsIn("x.ts", 'const b = { "currentAuthKey": k };')).toEqual(['1: const b = { "currentAuthKey": k };']);
    expect(namingsIn("x.ts", "f(newAuthKey);")).toEqual(["1: f(newAuthKey);"]);
    expect(namingsIn("x.ts", "const s = `${a} recoveryAuthKey ${b}`;")).toEqual(["1: const s = `${a} recoveryAuthKey ${b}`;"]);
    expect(namingsIn("x.ts", "const { authKey: k } = body;")).toEqual(["1: const { authKey: k } = body;"]);
    expect(namingsIn("x.tsx", "const v = <i>{body.authKey}</i>;")).toEqual(["1: const v = <i>{body.authKey}</i>;"]);
    expect(namingsIn("x.ts", "const deriveAuthKeyNow = authPub;")).toEqual([]);
    expect(namingsIn("x.ts", "const body = { email, proof: await deriveAuthKey(s) };")).toEqual(["1: const body = { email, proof: await deriveAuthKey(s) };"]);
    expect(namingsIn("x.ts", "const body = { email, proof: await account.reauthAuthKey(pw) };")).toEqual(["1: const body = { email, proof: await account.reauthAuthKey(pw) };"]);
  });

  it("reads past a file only where its text cannot name a family field: an escaped name is still parsed and seen", () => {
    const escaped = ['const s = "\\u0061uthKey";', "const \\u0061uthKey = 1;", 'const s = "aut\\hKey";'];
    for (const src of escaped) {
      expect(couldName("x.ts", src), src).toBe(true);
      expect(namingsIn("x.ts", src), src).toEqual([`1: ${src}`]);
    }
    expect(couldName("x.tsx", "const v = <i title=\"&#97;\" />;")).toBe(true);
    expect(couldName("x.ts", "const authPub = 1; // no family name, no escape")).toBe(false);
    expect(couldName("x.ts", "const authKey = 1;")).toBe(true);
  });

  it("no main source but the two derivers names an old sign-in key field in its code", () => {
    const named: string[] = [];
    for (const f of mainSources()) {
      if (f in DERIVERS || f in CLOSED) continue;
      for (const h of namings(f)) named.push(`${f}:${h}`);
    }
    expect(named, "an old sign-in key field in a main source can reach a request body").toEqual([]);
  });

  it("the derivers name the old sign-in key only where they derive it", () => {
    for (const [f, allowed] of Object.entries(DERIVERS)) {
      expect(namings(f).map((h) => h.slice(h.indexOf(": ") + 2)), f).toEqual(allowed);
    }
  });

  it("the closed old roads name it only at their own declaration", () => {
    for (const [f, allowed] of Object.entries(CLOSED)) {
      expect(namings(f).map((h) => h.slice(h.indexOf(": ") + 2)), f).toEqual(allowed);
    }
  });
});
