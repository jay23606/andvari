import type { ImportPlan, SkippedRow } from "../import/csv";

/** The title over the rows skipped because every field was empty; each is named by where it is in the file. */
export const IMPORT_EMPTY_SKIPPED = "Empty in the file, skipped";

/** The file is not UTF-8 text: refused whole, nothing imported. */
export const IMPORT_NOT_UTF8 =
  "This file isn't saved as UTF-8 text, so andvari can't read its accented and other special characters correctly, in passwords too. Nothing was imported. Export it again from your password manager, or if you saved it from a spreadsheet, choose “CSV UTF-8” when you save it.";

/** The title over the rows that could not be read, on the finished step; each reads "Row N (line M of the file): ...". */
export const IMPORT_UNREADABLE_SKIPPED = "Couldn't be read, not imported";

/** The finished step's last line when a row that may hold something was not imported (voice's words). */
export const IMPORT_NOT_IMPORTED_CLOSING =
  "Some rows weren't imported, as shown above. Check them in the file and add any you need by hand, then delete the file: it holds your passwords in plain text.";

/** How many rows each group of rows not imported names before "…and N more" (as core ImportCopy.NAMES_SHOWN). */
export const IMPORT_ROWS_SHOWN = 20;

/**
 * What the import panel's finished step draws for `plan`: the rows of the file not imported, by line and reason
 * (`shown`, the complete list the step lists from), and whether it tells the person to delete the file
 * (`advisesDelete`): only when every such row was empty. Otherwise the step ends with IMPORT_NOT_IMPORTED_CLOSING.
 */
export function importDoneStep(plan: ImportPlan): { advisesDelete: boolean; shown: SkippedRow[] } {
  const shown = plan.report.skipped;
  return { advisesDelete: shown.every((r) => r.reason === "empty"), shown };
}

/**
 * What the import panel's announcer says at the finished step: [said], what it says of the import, then the closing
 * line where the step ends with it (`step` does not advise deleting the file), so a screen reader hears it once,
 * politely, as the step draws it last. With no step, or one that advises deleting the file, [said] alone.
 */
export function importFinishedSaid(said: string, step: { advisesDelete: boolean } | null): string {
  return step !== null && !step.advisesDelete ? `${said} ${IMPORT_NOT_IMPORTED_CLOSING}` : said;
}

/** Where a row is in the file, as the person reads it: "Row 7 (line 9 of the file)". */
export function importRowWhere(line: number, rowNoByLine: Map<number, number>): string {
  const row = rowNoByLine.get(line);
  return row !== undefined ? `Row ${row} (line ${line} of the file)` : `Line ${line} of the file`;
}
