import { createContext, useContext, useState } from "react";
import { restoreStopped } from "../vault/restorestop";
import { copiesOwedAtRest, givenUpTakenWithHolds } from "../vault/store";
import { givenUpLine, operatorUnsentLine, owedCopiesLine, RESTORED_KEEP_SAVES, unsentLine } from "./copy";
import { Announcer, Msg } from "./Msg";
import { confirmAtCopyLock, heldCopiesKeptApart, offlineCopyStamp, offlineCopyStopped, unsentChangeCount } from "./session";

/**
 * H135: the sign-out confirm, in the house's INLINE two-step idiom.
 *
 * Signing out of the web app is destructive in a way its label ("Sign out / use a different
 * account") does not look: it clears the session, revokes the device server-side, and
 * deleteDatabase's this account's offline copy — so on a device that is offline, or whose server
 * is down, the member cannot open their vault again at all until connectivity returns, and any
 * queued offline edits are gone with it. F07 gated that behind `window.confirm`. Every other
 * destructive path in this app — delete item, delete forever, restore-over, discard changes, leave
 * vault, remove member, delete vault, disable user, merge duplicates — arms an inline confirm
 * instead, and the Editor's own comment states the rule: "house style — no native dialogs". The
 * extension popup already converted its sign-out to exactly this idiom (popup.ts, ux-parity--1).
 *
 * Why the idiom is better here and not merely prettier: `window.confirm` is the only unthemed,
 * un-styleable, tab-blocking surface left in the product, it cannot reach the persistent
 * Announcer a screen-reader user is listening to (BL-1), and on a phone the OS sheet lands on
 * top of the treasury look at precisely the "you will lose unsynced changes" moment.
 *
 * The gate: the count and the durable-copy probe are read at CLICK time (never a mount-time
 * snapshot — another tab may have queued edits since), and a device with neither queued work nor
 * a durable copy still signs out on one click, because there is nothing to lose. Design §4.4:
 * the confirmation says how many changes made here were not sent, or
 * that this browser cannot tell (a count that failed is never said as none), and how to try
 * sending them first; the second click counts again, and a count that moved since the first
 * arms the confirmation again with the new number instead of signing out.
 */

/** The natives' verbatim sentence (desktop Ui.kt / Android MainActivity) — all three clients say
 *  the same thing about the same wipe. The line about unsent changes follows it when there are any. */
export const SIGN_OUT_QUESTION =
  "Sign out of this device? This removes the vault copy and any unsynced changes from this device. You'll need your master password — and a connection to your server — to sign back in.";
/**
 * Approved wording: in place of SIGN_OUT_QUESTION on each card of the account this browser's stored card names as the
 * operator ({@link OperatorCard}): the same question without its last sentence, since no browser can sign in to that
 * account again.
 */
export const SIGN_OUT_QUESTION_OPERATOR = "Sign out of this device? This removes the vault copy and any unsynced changes from this device.";

/**
 * True on a card of the account this browser's stored card names as the operator (Welcome's card after that account's
 * end, the same card after a reload, the card of its stopped copy): its sign-out asks in that account's own words
 * ({@link SIGN_OUT_QUESTION_OPERATOR}, the count from operatorUnsentLine), with neither a stopped copy's backup line nor
 * a way to send the changes first, since no browser opens that account.
 */
export const OperatorCard = createContext(false);

/** What an armed confirmation says, and the count it was armed on (null: this browser cannot tell). */
export type UnsentAsk = { readonly text: string; readonly unsent: number | null };

/**
 * One click of a two-step act guarded by unsent changes: [armed] is what the first click showed (null: not armed),
 * [next] what holds now (null: nothing is at stake, so the act needs no confirmation). The act happens only when
 * nothing is at stake, or on a second click over the same count.
 */
export function unsentArmStep(armed: UnsentAsk | null, next: UnsentAsk | null): { act: boolean; armed: UnsentAsk | null } {
  if (next === null) return { act: true, armed: null };
  if (armed !== null && armed.unsent === next.unsent && armed.text === next.text) return { act: true, armed: null };
  return { act: false, armed: next };
}

/**
 * The confirm this sign-out needs, or `null` when it needs none. Exported pure (with the probes injectable) so the gate
 * is unit-pinned without a DOM — the repo's node-env test posture. [sendFirst]: the line that says how to try sending
 * unsent changes first from where the person is (shown only when there are any, or this browser cannot tell, or when
 * owed conflict copies are said, which the same opening sends).
 */
/**
 * Whether the account's copy here stopped after a jump of the server's counter (vault/restorestop.ts): the localStorage
 * mark, or the copy's own. The sign-out's probe, and "Forget this server"'s (Welcome.tsx forgetServerAsk).
 */
export async function copyStoppedHere(userId: string): Promise<boolean> {
  return restoreStopped(userId) || (await offlineCopyStopped(userId));
}

export async function signOutAsk(
  userId: string | null,
  probes?: {
    unsent?: (userId: string) => Promise<number | null>;
    durable?: (userId: string) => Promise<boolean>;
    /** Whether the account's copy here stopped after a jump of the server's counter (vault/restorestop.ts). */
    stopped?: (userId: string) => Promise<boolean>;
    /**
     * The conflict copies owed here and not yet taken, which the sign-out removes. The ask is drawn where this tab has no
     * vault open (the unlock card), so no owed copy is held only in this page's memory: those the copy keeps are all.
     */
    owed?: (userId: string) => Promise<number>;
    /**
     * The newer versions whose conflict copies were given up that the copy and its held copies keep, which the sign-out
     * removes with them (it takes the held copies too); nothing sends them.
     */
    givenUp?: (userId: string) => Promise<number>;
  },
  sendFirst?: string,
  /** A card of the operator account ({@link OperatorCard}): its question and count in that account's words, with no backup line and no [sendFirst]. */
  operator = false,
): Promise<UnsentAsk | null> {
  if (!userId) return null; // no session to lose anything from
  const unsentProbe = probes?.unsent ?? unsentChangeCount;
  const owedProbe = probes?.owed ?? copiesOwedAtRest;
  const givenUpProbe = probes?.givenUp ?? givenUpTakenWithHolds;
  // A copy here: the account's copy, or the held copies a server's rule kept apart from it (the sign-out deletes those too),
  // the two read side by side, not one after the other.
  const durableProbe =
    probes?.durable ??
    (async (u: string) => {
      const [stamp, apart] = await Promise.all([offlineCopyStamp(u), heldCopiesKeptApart(u)]);
      return stamp !== null || apart;
    });
  const stoppedProbe = probes?.stopped ?? copyStoppedHere;
  let stopped = false;
  try {
    stopped = await stoppedProbe(userId);
  } catch {
    stopped = false; // a stop that cannot be read is not said: the ask is then the ordinary one
  }
  let unsent: number | null;
  try {
    unsent = await unsentProbe(userId);
  } catch {
    unsent = null; // unknown ⇒ ask, and say that this browser cannot tell
  }
  let durable = false;
  let durableFailed = false;
  try {
    durable = await durableProbe(userId);
  } catch {
    durableFailed = true;
  }
  // Counted apart from the changes: an owed copy is no change made in this browser (it may be another member's edit).
  let owed = 0;
  try {
    owed = await owedProbe(userId);
  } catch {
    owed = 0; // a count that cannot be read is not said
  }
  // Counted apart again: a given-up version waits for nothing, so it never asks for the way to send first.
  let givenUp = 0;
  try {
    givenUp = await givenUpProbe(userId);
  } catch {
    givenUp = 0; // a count that cannot be read is not said
  }
  if (unsent === 0 && owed === 0 && givenUp === 0 && !durable && !durableFailed) return null;
  const line = operator ? operatorUnsentLine(unsent) : unsentLine(unsent);
  const question = operator ? SIGN_OUT_QUESTION_OPERATOR : SIGN_OUT_QUESTION;
  const copies = owedCopiesLine(owed, "signOut");
  const gaveUp = givenUpLine(givenUp, "signOut");
  // A stopped copy asks about the backup file first, but the operator account's: a backup file needs the copy opened.
  const parts = stopped && !operator ? [RESTORED_KEEP_SAVES, question, line, copies, gaveUp] : [question, line, copies, gaveUp];
  // A stopped copy never sends its changes, so it is not told how to try sending them first; nor is the operator
  // account, which no browser opens to send them. The way to try first is said after the owed copies too, also where no
  // change waits: the next opening sends them (the copy keeps them for it).
  if (!stopped && !operator && (line !== undefined || copies !== undefined)) parts.push(sendFirst);
  const text = parts.filter(Boolean).join(" ");
  return { text, unsent };
}

/** The confirm sentence alone ({@link signOutAsk}'s text), or `null` when the sign-out needs none. */
export async function signOutQuestion(userId: string | null, probes?: Parameters<typeof signOutAsk>[1], sendFirst?: string): Promise<string | null> {
  return (await signOutAsk(userId, probes, sendFirst))?.text ?? null;
}

/** The armed label — the popup's wording, so the two browser surfaces read identically. */
export const SIGN_OUT_ARMED_LABEL = "Sign out? Click again to confirm";
export const SIGN_OUT_LABEL = "Sign out / use a different account";

/**
 * A two-step act guarded by unsent changes: [probe] says what is at stake at each click (null: nothing), [act] runs on
 * the click that {@link unsentArmStep} lets through. With [atLock] (the act ends that account's copy), the click that
 * lets it through reads [probe] again under the copy's lock (session.ts confirmAtCopyLock): a count that moved arms the
 * confirm again with the new one and nothing is done; otherwise the copy is sealed until the act's wipe is made (a
 * stopped copy, which nothing writes into, is not), so no change lands in it after the count the act was confirmed at.
 */
export function useUnsentArm(probe: () => Promise<UnsentAsk | null>, act: () => void, atLock?: { readonly userId: string; readonly keepHeld: boolean }) {
  const [armed, setArmed] = useState<UnsentAsk | null>(null);
  const [busy, setBusy] = useState(false);
  const click = async () => {
    setBusy(true);
    try {
      const now = await probe();
      const step = unsentArmStep(armed, now);
      setArmed(step.armed);
      if (!step.act) return;
      if (atLock !== undefined) {
        let moved: UnsentAsk | null = null;
        const go = await confirmAtCopyLock(atLock.userId, atLock.keepHeld, async () => {
          const again = await probe();
          const at = unsentArmStep(now, again);
          if (!at.act) {
            moved = at.armed;
            return "ask_again";
          }
          return (again as { readonly stopped?: boolean } | null)?.stopped === true ? "go" : "seal";
        });
        if (!go) {
          setArmed(moved);
          return;
        }
      }
      act();
    } finally {
      setBusy(false);
    }
  };
  return { armed, busy, click, cancel: () => setArmed(null) };
}

/**
 * The Unlock card's and the recovery-capture gate's escape hatch. `userId` is the account whose
 * queue and offline copy the wipe would take (null = nothing persisted yet, so no confirm).
 * `sendFirst`: how to try sending unsent changes first from this card.
 */
export function SignOutLink({ userId, onSignOut, sendFirst }: { userId: string | null; onSignOut: () => void; sendFirst?: string }) {
  // On a card of the operator account: that account's own question, and no way to send the changes first.
  const operator = useContext(OperatorCard);
  const { armed, busy, click, cancel } = useUnsentArm(() => signOutAsk(userId, undefined, sendFirst, operator), onSignOut, userId ? { userId, keepHeld: false } : undefined);
  const question = armed?.text ?? null;

  return (
    <div style={{ textAlign: "center", marginTop: 16 }}>
      {question && <Msg kind="info">{question}</Msg>}
      {/* BL-1: the consequence is async info landing in a conditionally-mounted box, which a
          polite region entering the tree already-populated never announces — so it rides this
          persistent Announcer, mounted empty from first paint. */}
      <Announcer text={question ?? ""} />
      {/* Signing out removes this browser's copy, so the armed press is in red words, as every press that gives
          something up is. */}
      <button type="button" className="link" style={question ? { color: "var(--danger)" } : undefined} disabled={busy} onClick={() => void click()}>
        {question ? SIGN_OUT_ARMED_LABEL : SIGN_OUT_LABEL}
      </button>
      {question && (
        <>
          {" "}
          <button type="button" className="link" onClick={cancel}>
            Stay signed in
          </button>
        </>
      )}
    </div>
  );
}
