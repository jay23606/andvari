import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { BACKUP_FILES_NOT_ATTACHED, BACKUP_UNOPENED, BACKUP_UNOPENED_ONE, fill } from "./copy";
import { backupDoneAnnouncement, overCapLine } from "./ExportPanel";
import { humanSize } from "./format";

/**
 * The backup's done page: a screen reader is told, in the one polite region, the saved line and then the lines that say
 * some attached files are not in the file (over the size cap, or not attached), with the same words the page draws.
 */
const files = (...names: string[]) => names.map((name, i) => ({ itemId: `i${i}`, name }));
/** A name between curly double quotes, as the page's lines name files. */
const q = (name: string): string => String.fromCharCode(0x201c) + name + String.fromCharCode(0x201d);
const none = { overCap: [], notAttached: [] };

describe("what the backup's done page announces", () => {
  it("a backup with every file in it: only the saved line", () => {
    expect(backupDoneAnnouncement("backup", { filename: "vault.andvari", ...none })).toBe("Backup saved as vault.andvari.");
  });

  it("files over the cap and files not attached: the saved line, then both lines, in the page's order", () => {
    const said = backupDoneAnnouncement("backup", { filename: "vault.andvari", overCap: files("big.mov"), notAttached: files("plan.pdf", "map.png") });
    const capLine = `Skipped (over the ${humanSize(64 * 1024 * 1024)} attachment cap): big.mov.`;
    const notLine = fill(BACKUP_FILES_NOT_ATTACHED, `${q("plan.pdf")}, ${q("map.png")}`);
    expect(said).toBe(`Backup saved as vault.andvari. ${capLine} ${notLine}`);
    expect(overCapLine(["big.mov"])).toBe(capLine);
  });

  it("only files not attached: the saved line, then that line", () => {
    const said = backupDoneAnnouncement("backup", { filename: "b.andvari", overCap: [], notAttached: files("plan.pdf") });
    expect(said).toBe(`Backup saved as b.andvari. ${fill(BACKUP_FILES_NOT_ATTACHED, q("plan.pdf"))}`);
  });

  it("items this browser can't open: the saved line, then that line, then the file lines, in the page's order", () => {
    const said = backupDoneAnnouncement("backup", { filename: "vault.andvari", overCap: files("big.mov"), notAttached: files("plan.pdf"), unopened: 2 });
    const capLine = `Skipped (over the ${humanSize(64 * 1024 * 1024)} attachment cap): big.mov.`;
    expect(said).toBe(`Backup saved as vault.andvari. ${fill(BACKUP_UNOPENED, "2")} ${capLine} ${fill(BACKUP_FILES_NOT_ATTACHED, q("plan.pdf"))}`);
  });

  it("one item this browser can't open: the saved line, then its one-item line, once", () => {
    const said = backupDoneAnnouncement("backup", { filename: "b.andvari", ...none, unopened: 1 });
    expect(said).toBe(`Backup saved as b.andvari. ${BACKUP_UNOPENED_ONE}`);
    expect(said.split(BACKUP_UNOPENED_ONE)).toHaveLength(2);
  });

  it("the page draws the can't-open line with the same words the region says", () => {
    const panel = readFileSync(fileURLToPath(new URL("./ExportPanel.tsx", import.meta.url)), "utf8");
    expect(panel).toContain("{done.unopened === 1 ? BACKUP_UNOPENED_ONE : fill(BACKUP_UNOPENED, String(done.unopened))}");
  });

  it("a plain export: its own line, as before", () => {
    expect(backupDoneAnnouncement("csv", { filename: "logins.csv", ...none })).toBe("Exported logins.csv.");
  });

  it("the panel's one polite region says it, and the page draws the cap line with the same words", () => {
    const panel = readFileSync(fileURLToPath(new URL("./ExportPanel.tsx", import.meta.url)), "utf8");
    expect(panel).toContain("<Announcer text={announced} />");
    expect(panel).toContain("{overCapLine(stillNamed(done.overCap))}");
    expect(panel.match(/<Announcer /g)).toHaveLength(1);
  });
});
