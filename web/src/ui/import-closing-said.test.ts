// When an import leaves out a row that may hold something, the finished step ends with the closing line (check those
// rows in the file before deleting it). A screen reader is told the finished step by the panel's announcer, so the
// announcer says that line too, after what it says of the import, once, politely; a finished import that left out only
// empty rows (or nothing) says only what it did.
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import * as importDone from "./importDone";
import { IMPORT_NOT_IMPORTED_CLOSING } from "./importDone";

const said = "Import complete. Added 2 items to your personal vault.";

describe("the import's announcer at the finished step", () => {
  it("says the closing line after what it says of the import when a row that may hold something was not imported", () => {
    const finishedSaid = (importDone as Record<string, unknown>).importFinishedSaid as ((s: string, step: { advisesDelete: boolean } | null) => string) | undefined;
    expect(typeof finishedSaid).toBe("function");
    expect(finishedSaid!(said, { advisesDelete: false })).toBe(`${said} ${IMPORT_NOT_IMPORTED_CLOSING}`);
  });

  it("says only what it did when the step tells the person to delete the file, or there is no step", () => {
    const finishedSaid = (importDone as Record<string, unknown>).importFinishedSaid as ((s: string, step: { advisesDelete: boolean } | null) => string) | undefined;
    expect(typeof finishedSaid).toBe("function");
    expect(finishedSaid!(said, { advisesDelete: true })).toBe(said);
    expect(finishedSaid!(said, null)).toBe(said);
  });

  it("is what the import panel's announcer says at the finished step", () => {
    const vault = readFileSync(new URL("./Vault.tsx", import.meta.url), "utf8");
    const panel = vault.slice(vault.indexOf("function ImportPanel("));
    const announcer = panel.slice(panel.indexOf("<Announcer"), panel.indexOf("/>", panel.indexOf("<Announcer")));
    expect(announcer).toContain("importFinishedSaid(");
    expect(announcer).toContain("doneStep");
  });
});
