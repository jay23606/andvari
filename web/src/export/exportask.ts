import type { Account } from "../vault/account";

/**
 * The ask before an export file is built (encrypted backup or CSV). The master password is checked on this device by
 * the account's own check ({@link Account.checkPassword}), never by the server. A yes opens no grace: it lets exactly one
 * file be built, and the next export asks again. Wrong answers are counted per unlocked session (the session's store),
 * so closing and opening the export panel keeps the count; the fifth locks the vault.
 */

/** The wrong answers in one unlocked session that lock the vault. */
export const EXPORT_ASK_LOCK_AFTER = 5;

/** Why a lock was asked for, carried along the lock road so the lock screen can say it. Only the export ask gives one. */
export const EXPORT_ASK_LOCK_REASON = "export-ask-wrong-answers";
export type LockReason = typeof EXPORT_ASK_LOCK_REASON;

/** Wrong answers by unlocked session. A new unlock opens a new store, and so starts a count of its own. */
const wrongAnswers = new WeakMap<object, number>();

/** The wrong answers counted so far in [session]. */
export function exportAskWrongAnswers(session: object): number {
  return wrongAnswers.get(session) ?? 0;
}

const MINT = Symbol("export yes");

/** Leave for one export file, made only by a correct answer to the ask. It is spent by the first build that reads it. */
export class ExportYes {
  private spent = false;

  constructor(key: symbol) {
    if (key !== MINT) throw new Error("only the export ask gives leave to build a file");
  }

  /** True once, for the build that spends it; false for every later call. */
  spend(): boolean {
    if (this.spent) return false;
    this.spent = true;
    return true;
  }
}

export type ExportAskOutcome =
  /** The password is right: [yes] lets one file be built. */
  | { readonly kind: "yes"; readonly yes: ExportYes }
  /** The password is wrong; the count went up and the vault is still open. */
  | { readonly kind: "wrong" }
  /** The count reached the lock: [lock] was called and nothing is built. */
  | { readonly kind: "locked" }
  /** The session cannot check a password (no kept wrap, or its cost is outside this client's bounds): nothing is built. */
  | { readonly kind: "unchecked" };

/**
 * Answers the export ask with [password] for [session] (the unlocked session's store). Once the session has reached the
 * lock, [lock] is called again and the password is not checked. The password is used for the check only and kept nowhere.
 */
export async function answerExportAsk(account: Pick<Account, "checkPassword">, session: object, password: string, lock: () => void): Promise<ExportAskOutcome> {
  if (exportAskWrongAnswers(session) >= EXPORT_ASK_LOCK_AFTER) {
    lock();
    return { kind: "locked" };
  }
  const checked = await account.checkPassword(password);
  if (checked === "proven") return { kind: "yes", yes: new ExportYes(MINT) };
  if (checked === "unchecked") return { kind: "unchecked" };
  const wrong = exportAskWrongAnswers(session) + 1;
  wrongAnswers.set(session, wrong);
  if (wrong >= EXPORT_ASK_LOCK_AFTER) {
    lock();
    return { kind: "locked" };
  }
  return { kind: "wrong" };
}
