import { existsSync, readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

/**
 * The server sends the web app's page with `style-src 'self'` and no 'unsafe-inline', so the browser applies no
 * inline style on it: a style block or a style attribute in index.html would be dropped, and the boot shell would
 * paint unstyled until the bundle arrives. Its first-paint CSS is therefore public/boot-shell.css, a same-origin
 * file the build copies to the top of the build folder (adding the file's SHA-384 to the link, as it does for
 * theme-boot.js), and index.html links it by its path.
 */
const html = readFileSync(fileURLToPath(new URL("../../index.html", import.meta.url)), "utf8");
const cssFile = fileURLToPath(new URL("../../public/boot-shell.css", import.meta.url));
const css = existsSync(cssFile) ? readFileSync(cssFile, "utf8") : "";
// Comments may name the policy; only the markup counts.
const markup = html.replace(/<!--[\s\S]*?-->/g, "");

describe("the boot shell's first-paint styles under a strict style-src", () => {
  it("index.html carries no inline style: no style block, no style attribute", () => {
    expect(markup).not.toMatch(/<style\b/i);
    expect(markup).not.toMatch(/\sstyle\s*=/i);
  });

  it("index.html links public/boot-shell.css by its same-origin path, and no other stylesheet", () => {
    const sheets = markup.match(/<link\b[^>]*\brel=["']?stylesheet\b[^>]*>/gi) ?? [];
    expect(sheets).toEqual(['<link rel="stylesheet" href="/boot-shell.css" />']);
  });

  it("public/boot-shell.css holds the boot rules", () => {
    expect(existsSync(cssFile), "web/public/boot-shell.css must exist").toBe(true);
    expect(css).toMatch(/html\s*\{\s*background:\s*#14120e;\s*\}/);
    expect(css).toMatch(/\.boot\s*\{[^}]*display:\s*flex;[^}]*\}/);
    // The delayed reload line: CSS, not script, and hidden until it fires.
    expect(css).toMatch(/\.boot-stuck\s*\{[^}]*animation:[^}]*\}/);
    expect(css).toContain("@keyframes boot-stuck");
    expect(css).toMatch(/\.boot-stuck\s*\{[^}]*opacity:\s*0[^}]*\}/);
    expect(css).toMatch(
      /@media \(prefers-color-scheme: light\)\s*\{\s*html\s*\{\s*background:\s*#f4efe4;\s*\}\s*\.boot\s*\{\s*color:\s*#6b6047;\s*\}\s*\}/,
    );
  });
});
