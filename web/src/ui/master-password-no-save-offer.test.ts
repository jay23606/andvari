import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

/**
 * MPW-SAVE, the web half: a master-password field invites the browser to keep the password only where something is
 * signed into. autocomplete="current-password" stays on the sign-in form (Welcome.tsx SignIn, beside its email as the
 * username); no other field in the web's product source carries it: not the two unlocks, not the re-entry fields (ask
 * again, two-step off, the master password change and its check, account deletion, a new kit, the recovery posture
 * card, the escrow prompt, a device's removal).
 */
const SRC = fileURLToPath(new URL("..", import.meta.url));

/** Every product source file under web/src: .ts and .tsx, no test, no test kit, no testkit folder. */
function productFiles(dir: string): string[] {
  const out: string[] = [];
  for (const name of readdirSync(dir).sort()) {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) {
      if (name === "testkit" || name === "testing" || name === "node_modules") continue;
      out.push(...productFiles(path));
      continue;
    }
    if (!/\.(ts|tsx)$/.test(name)) continue;
    if (/\.test\.tsx?$/.test(name) || /\.testkit\.tsx?$/.test(name)) continue;
    out.push(path);
  }
  return out;
}

type Place = { file: string; fn: string; line: number };

/** Each line of [file] that holds [needle], with the top-level function it sits in (the nearest one above it). */
function placesOf(file: string, needle: string): Place[] {
  const lines = readFileSync(file, "utf8").split("\n");
  const rel = relative(SRC, file).split("\\").join("/");
  const found: Place[] = [];
  let fn = "(top level)";
  lines.forEach((text, i) => {
    const m = /^(?:export )?(?:default )?(?:async )?function\s+(\w+)/.exec(text);
    if (m) fn = m[1]!;
    if (text.includes(needle)) found.push({ file: rel, fn, line: i + 1 });
  });
  return found;
}

const files = productFiles(SRC);
const said = (p: Place) => `${p.file} ${p.fn} :${p.line}`;

describe("MPW-SAVE: only the sign-in form invites the browser to keep the master password", () => {
  it("the scan reads the web's product source (it covers the files that draw a master password)", () => {
    const rel = files.map((f) => relative(SRC, f).split("\\").join("/"));
    expect(rel.length).toBeGreaterThan(40);
    for (const f of ["ui/Welcome.tsx", "ui/AskAgain.tsx", "ui/Settings.tsx", "ui/DeleteAccount.tsx", "ui/KitCard.tsx", "ui/RecoveryPostureCard.tsx", "ui/EscrowPrompt.tsx", "ui/AccountDevices.tsx"]) {
      expect(rel).toContain(f);
    }
    expect(rel.some((f) => /\.test\.tsx?$|\.testkit\.tsx?$/.test(f))).toBe(false);
  });

  it("no field outside the sign-in form carries autocomplete current-password", () => {
    const all = files.flatMap((f) => placesOf(f, "current-password"));
    const outside = all.filter((p) => !(p.file === "ui/Welcome.tsx" && p.fn === "SignIn")).map(said);
    expect(outside).toEqual([]);
  });

  it("the sign-in form keeps it: one password field with current-password, its email the username", () => {
    const signIn = placesOf(join(SRC, "ui/Welcome.tsx"), "current-password").filter((p) => p.fn === "SignIn");
    expect(signIn.length).toBe(1);
    const lines = readFileSync(join(SRC, "ui/Welcome.tsx"), "utf8").split("\n");
    expect(lines[signIn[0]!.line - 1]).toContain('type="password"');
    const user = placesOf(join(SRC, "ui/Welcome.tsx"), 'autoComplete="username"').filter((p) => p.fn === "SignIn");
    expect(user.length).toBe(1);
    expect(lines[user[0]!.line - 1]).toContain('type="email"');
  });
});
