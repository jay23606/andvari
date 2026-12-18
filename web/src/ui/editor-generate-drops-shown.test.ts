import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

/**
 * Generate in the editor drops a stored password a Show opened before it puts the new one in the field: the opened
 * value is held only while the field shows it, and the generated password takes the field's place. Nothing on the page
 * shows the held value after Generate, so this reads the editor's own Generate.
 */
const vaultTsx = readFileSync(fileURLToPath(new URL("./Vault.tsx", import.meta.url)), "utf8");

describe("the editor's Generate", () => {
  it("drops the password a Show opened before it sets the new one", () => {
    const start = vaultTsx.indexOf("const gen = () => {");
    expect(start, "the editor's Generate").toBeGreaterThan(0);
    const body = vaultTsx.slice(start, vaultTsx.indexOf("\n  };", start));
    const dropAt = body.indexOf('drop("password");');
    expect(dropAt, "Generate drops the opened password").toBeGreaterThan(0);
    expect(dropAt, "before the new password is set").toBeLessThan(body.indexOf("generatePassword()"));
  });
});
