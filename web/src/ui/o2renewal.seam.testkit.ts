import type { Tokens } from "../api/client";
import { loadSession, makeClient, saveSession, type Session } from "./session";

/**
 * THE SEAM of the renewal-is-not-a-sign-in tests. Three entries; whoever fixes aligns ONLY these right-hand sides, and
 * each says what it MEANS, what it is today and what it must become. Everything else in this folder is test or rig.
 */

/**
 * 1. writeAsSignIn(session)
 * MEANS: the write of the session record that a sign-in (any entry of a session: sign-in, sign-up, kit recovery, unlock)
 * makes in its document: opensession.ts enterVault's one record write for an asked online or offline entry.
 * TODAY: saveSession (enterVault calls saveSession({ baseUrl, userId, personalVaultId, email, tokens })).
 * MUST BECOME: a reference (never a wrapper written here) to the one exported function that enterVault calls for that
 * write, the function that gives the record its new sign-in mark. A source test checks that this function is exported
 * by session.ts or opensession.ts and that enterVault's body calls it by this name.
 */
export const writeAsSignIn: (session: Session) => void = (await import("./opensession")).saveSignedInSession;

/**
 * 2. writeAsRenewal(userId, tokens)
 * MEANS: a routine renewal of the session the record names, in the document that holds it: the rotation hook of that
 * document's client (makeClient's persistence hook, run by ApiClient.setTokens, exactly as refreshSend runs it with the
 * server's new pair). Throws where the record does not name [userId] (no renewal of that account can write then).
 * TODAY: real; nothing to fill.
 * MUST STAY: the product's rotation hook. If the fix moves the hook, this follows it; never a hand-written record.
 */
export function writeAsRenewal(userId: string, tokens: Tokens): void {
  const held = loadSession();
  if (held === null || held.userId !== userId) throw new Error("the session record does not name this account");
  const client = makeClient(held, held.baseUrl);
  client.setTokens(tokens);
}

/**
 * 3. SIGN_IN_MARK_FIELD   PLACEHOLDER
 * MEANS: the name of the session record's field that names the sign-in which wrote the record: a value this browser
 * makes itself, new at every sign-in, carried unchanged by every renewal. Pick a name that appears nowhere in
 * api/client.ts (a source test reads that file for it).
 * TODAY: null (the record names no sign-in; every write of it looks like a sign-in to the other tabs).
 * MUST BECOME: the field's name as a string.
 */
export const SIGN_IN_MARK_FIELD: string | null = "signInMark";
