import { describe, expect, it } from "vitest";
import { answerExportAsk, EXPORT_ASK_LOCK_AFTER, exportAskWrongAnswers } from "./exportask";

type Checked = "proven" | "wrong_password" | "unchecked";
const answering = (checked: Checked) => ({ checkPassword: async () => checked });

describe("the export ask's count of wrong answers", () => {
  it("an answer the session cannot check neither counts as wrong nor lets a file be built", async () => {
    const session = {};
    let locks = 0;
    for (let i = 0; i < EXPORT_ASK_LOCK_AFTER * 2; i++) {
      const out = await answerExportAsk(answering("unchecked"), session, "pw-a1", () => void locks++);
      expect(out.kind).toBe("unchecked");
    }
    expect(exportAskWrongAnswers(session)).toBe(0);
    expect(locks).toBe(0);
  });

  it("the fifth wrong answer locks, a right answer before it does not reset the count, and an answer after the lock is not checked", async () => {
    const session = {};
    const reasons: number[] = [];
    let checks = 0;
    const counting = (checked: Checked) => ({
      checkPassword: async () => {
        checks++;
        return checked;
      },
    });
    for (let i = 0; i < EXPORT_ASK_LOCK_AFTER - 1; i++) expect((await answerExportAsk(counting("wrong_password"), session, "pw-x9", () => void reasons.push(i))).kind).toBe("wrong");
    expect((await answerExportAsk(counting("proven"), session, "pw-a1", () => void reasons.push(-1))).kind).toBe("yes");
    expect(exportAskWrongAnswers(session)).toBe(EXPORT_ASK_LOCK_AFTER - 1);
    expect((await answerExportAsk(counting("wrong_password"), session, "pw-x9", () => void reasons.push(5))).kind).toBe("locked");
    expect(reasons).toEqual([5]);
    checks = 0;
    expect((await answerExportAsk(counting("proven"), session, "pw-a1", () => void reasons.push(6))).kind).toBe("locked");
    expect(checks).toBe(0);
    expect(reasons).toEqual([5, 6]);
  });
});
