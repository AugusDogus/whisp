import { eq } from "@acme/db";
import type { db } from "@acme/db/client";
import {
  Message,
  MessageDelivery,
  MlsDraft,
  MlsDraftConversation,
  FriendReceiptCopy,
} from "@acme/db/schema";

import { reportFailure } from "../diagnostics";
import {
  notifyNewMessage,
  notifyUpdateRequired,
  settlePushes,
} from "../utils/send-notification";
import { updateStreaks } from "../utils/update-streak";
import { validateDraft, type MlsDatabase } from "./mls";

type Draft = typeof MlsDraft.$inferSelect;
type Delivery = typeof MessageDelivery.$inferInsert & {
  id: string;
  recipientId: string;
};

function deliveriesFor(draft: Draft, recipients: string[]): Delivery[] {
  return recipients.map((recipientId) => ({
    id:
      draft.receiptIds?.[draft.recipients.indexOf(recipientId)] ??
      crypto.randomUUID(),
    messageId: draft.id,
    recipientId,
    groupId: draft.groupId,
  }));
}

/**
 * One encrypted upload per whisp. Direct recipients whose conversation was not
 * sealed before the upload (for example, friends who had not upgraded) do not
 * receive it; the sender reports them as failed.
 */
export const MlsDelivery = {
  /** Caller holds a transaction and has rejected duplicate upload callbacks. */
  async complete(
    tx: MlsDatabase,
    senderId: string,
    draftId: string,
    file: { url: string; key: string },
  ) {
    const draft = await validateDraft(tx, senderId, draftId);
    await tx.insert(Message).values({
      id: draft.id,
      senderId: draft.senderId,
      groupId: draft.groupId,
      fileUrl: file.url,
      fileKey: file.key,
      // Explicit protocol marker. Media kind and previews stay inside MLS.
      mimeType: "application/vnd.whisp.mls.v1",
    });
    const deliveries = deliveriesFor(draft, draft.sealedRecipients);
    // The message exists before its deliveries. These independent writes
    // share one LibSQL pipeline and remain inside the same transaction.
    await Promise.all([
      tx.insert(MessageDelivery).values(deliveries),
      tx
        .update(MlsDraft)
        .set({ completedAt: new Date(), receiptIds: null })
        .where(eq(MlsDraft.id, draft.id)),
    ]);
    // Delivery insertion creates the parent receipt. Move the staged copies
    // into its lifetime in this same transaction, including partial sends.
    const copies = deliveries.flatMap((d) =>
      (draft.copies.get(d.recipientId) ?? []).map((c) => ({
        ...c,
        deliveryId: d.id,
        senderDeviceId: draft.senderDeviceId,
      })),
    );
    if (copies.length) {
      for (let i = 0; i < copies.length; i += 100)
        await tx.insert(FriendReceiptCopy).values(copies.slice(i, i + 100));
      await tx
        .update(MlsDraftConversation)
        .set({ receiptCopies: null })
        .where(eq(MlsDraftConversation.draftId, draft.id));
    }
    return { draft, deliveries, skipped: draft.pendingRecipients };
  },

  /**
   * Streaks and notifications follow the committed deliveries. Skipped
   * friends are asked to update so they can receive whisps. Resolves once the
   * pushes finish: work left running is lost when the serverless response ends.
   */
  async announce(
    database: typeof db,
    draft: Draft,
    deliveries: Delivery[],
    skipped: string[] = [],
  ) {
    if (!deliveries.length && !skipped.length) return;
    const [sender] = await Promise.all([
      database.query.user.findFirst({
        where: (u, { eq: columnEq }) => columnEq(u.id, draft.senderId),
        columns: { name: true },
      }),
      draft.groupId
        ? undefined
        : updateStreaks(
            database,
            draft.senderId,
            deliveries.map((delivery) => delivery.recipientId),
          ).catch((error: unknown) => reportFailure("upload", error)),
    ]);
    if (!sender) return;
    await settlePushes([
      ...deliveries.map((delivery) =>
        notifyNewMessage(
          database,
          delivery.recipientId,
          draft.senderId,
          sender.name,
          draft.id,
          draft.groupId
            ? { groupId: draft.groupId, groupName: "your group" }
            : undefined,
        ),
      ),
      ...skipped.map((recipientId) =>
        notifyUpdateRequired(
          database,
          recipientId,
          draft.senderId,
          sender.name,
        ),
      ),
    ]);
  },
} as const;
