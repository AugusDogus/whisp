import { TRPCError } from "@trpc/server";
import { expect, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { validateDraft } from "../../services/mls";
import { MlsFailure } from "../../services/mls-failure";
import { db, sender, senderDevice, begin, prepare } from "./fixture";

async function reason(operation: Promise<unknown>) {
  const error = await operation.then(
    () => null,
    (rejection: unknown) => rejection,
  );
  if (!(error instanceof TRPCError)) throw new Error("Expected a TRPCError");
  return MlsFailure.reasonOf(error);
}

export function registerFailureReasonTests() {
  test("a friend without encryption is reported as needing an update", async () => {
    await db
      .insert(schema.Friendship)
      .values({ userIdA: "alice", userIdB: "mallory" });
    const draft = await sender.prepare({
      deviceId: senderDevice,
      recipients: ["mallory"],
    });
    const conversation = draft.conversations[0];
    if (!conversation) throw new Error("Missing fixture conversation");
    expect(await reason(begin(conversation.id))).toBe(
      "recipient_update_required",
    );
  });

  test("someone who is no longer a friend is reported as a recipient change", async () => {
    expect(
      await reason(
        sender.prepare({ deviceId: senderDevice, recipients: ["mallory"] }),
      ),
    ).toBe("recipients_changed");
  });

  test("sharing restrictions, expired drafts, and unavailable devices carry reasons", async () => {
    const draft = await prepare();
    await db
      .update(schema.MlsDraft)
      .set({ expiresAt: new Date(0) })
      .where(eq(schema.MlsDraft.id, draft.draftId));
    expect(await reason(validateDraft(db, "alice", draft.draftId))).toBe(
      "expired",
    );
    await db
      .delete(schema.ContentPolicyAcceptance)
      .where(eq(schema.ContentPolicyAcceptance.userId, "alice"));
    expect(await reason(prepare())).toBe("sharing_restricted");
    expect(
      await reason(
        sender.prepare({
          deviceId: crypto.randomUUID(),
          recipients: ["bob"],
        }),
      ),
    ).toBe("device_unavailable");
  });
}
