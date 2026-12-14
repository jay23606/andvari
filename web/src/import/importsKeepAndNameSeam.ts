import { importDoneStep } from "../ui/importDone";
import type { ImportPlan } from "./csv";

/**
 * The names the web import keep-and-name tests use for product code. Names are aligned here and only here: each entry
 * says what it MEANS. A body that ends in the line comment "placeholder" or "today mirror" (upper case, see the guard
 * in csv.keep-and-name.test.ts and in core's jvmTest) stands in for code that does not exist yet: replace it with a
 * one-line call into product code (a mapping of the product's own values to the words below is allowed) and drop the
 * comment. A seam entry never filters, sorts, repairs or works anything out itself.
 */

/**
 * One data row of the file that is not imported as an item of its own: `line` is the 1-based physical line of the
 * row's first character (as RowError.line); `reason` is one of REASONS.
 */
export interface Skip {
  line: number;
  reason: string;
}

/** As core ImportsKeepAndNameSeam.REASONS, spelled as the vector file spells them. */
export const REASONS = ["empty", "archived", "unknown_type", "unreadable", "already_in_vault", "duplicate_in_file"];

/**
 * Every data row of the file that `plan` does not import as an item of its own, by line and reason, as the RESULT
 * carries it (on plan.report or beside it). Where the result keeps row errors in their own list (report.errors), the
 * entry may join that list to the skipped list: that join is the only work allowed here. PLACEHOLDER: null, the
 * result names no row by line today (skippedEmpty is a count).
 */
export function skipped(plan: ImportPlan): Skip[] | null {
  return plan.report.skipped;
}

/**
 * What the import panel's finished step shows for `plan` when the server took every planned row except those named in
 * `refusedNames`: whether it advises deleting the file (`advisesDelete`), and the skipped rows it lists by line and
 * reason (`shown`, the complete list it holds). A one-line call into the function the panel itself draws from
 * (exported from ui/Vault.tsx or a module beside it), never a copy of its rule. Today the finished step always advises
 * deletion ("Now delete ... and empty your trash", or the refused rows' "then delete the file") and lists no row by
 * line (empty rows are a count tile, Vault.tsx "Skipped (empty)").
 */
// eslint-disable-next-line @typescript-eslint/no-unused-vars
export function doneStep(plan: ImportPlan, refusedNames: string[]): { advisesDelete: boolean; shown: Skip[] } {
  return importDoneStep(plan);
}
