import { RESTORED_ASK_OPERATOR, RESTORED_KEEP_SAVES, RESTORED_KEEP_SAVES_OPERATOR, RESTORED_STOPPED } from "./copy";

/**
 * What a browser whose copy stopped after a jump of the server's counter says (vault/restorestop.ts): why it stopped, how to keep what only this device may hold, and whom to ask when nobody spoke of a
 * restore. One block, in the fork warning's form, above the vault and on the unlock card. [operator]: the copy of the
 * account this browser's stored card names as the operator, which no browser opens, so no backup file is made from it
 * here: its second line says so in that account's own words.
 */
export function RestoredStopLines({ operator = false }: { operator?: boolean } = {}) {
  return (
    <div className="msg err" style={{ display: "block" }} role="alert">
      <p>{RESTORED_STOPPED}</p>
      <p>{operator ? RESTORED_KEEP_SAVES_OPERATOR : RESTORED_KEEP_SAVES}</p>
      <p>{RESTORED_ASK_OPERATOR}</p>
    </div>
  );
}
