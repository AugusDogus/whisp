import { TRPCError } from "@trpc/server";

import { eq } from "@acme/db";
import type { db } from "@acme/db/client";
import { Message, MessageDelivery, MlsDraft } from "@acme/db/schema";

import { notifyNewMessage } from "../utils/send-notification";
import { updateStreak } from "../utils/update-streak";
import {
  mlsConflict,
  requireDevice,
  validateDraft,
  type MlsDatabase,
} from "./mls";

type Draft = typeof MlsDraft.$inferSelect;
type Delivery = typeof MessageDelivery.$inferInsert & { recipientId: string };

function deliveriesFor(draft: Draft, recipients: string[]): Delivery[] {
  return recipients.map((recipientId) => ({
    id: crypto.randomUUID(),
    messageId: draft.id,
    recipientId,
    groupId: draft.groupId,
  }));
}

/**
 * One encrypted upload per whisp. Direct recipients whose conversation was not
 * sealed before the upload (for example, friends who had not upgraded) are
 * delivered later from the same file, until the draft expires.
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
        .set({
          completedAt: new Date(),
          pendingRecipients: draft.groupId ? null : draft.pendingRecipients,
        })
        .where(eq(MlsDraft.id, draft.id)),
    ]);
    return { draft, deliveries };
  },

  /** Caller holds a transaction. Idempotent: delivered recipients are skipped. */
  async deliverPending(
    tx: MlsDatabase,
    senderId: string,
    input: { deviceId: string; draftId: string },
  ) {
    await requireDevice(tx, senderId, input.deviceId);
    const [row] = await tx
      .select({ draft: MlsDraft, message: Message })
      .from(MlsDraft)
      .leftJoin(Message, eq(Message.id, MlsDraft.id))
      .where(eq(MlsDraft.id, input.draftId));
    if (
      !row ||
      row.draft.senderId !== senderId ||
      row.draft.senderDeviceId !== input.deviceId
    )
      throw new TRPCError({
        code: "NOT_FOUND",
        message:
          "This queued whisp does not belong to this device. It was not delivered to anyone else.",
      });
    const { draft, message } = row;
    if (draft.groupId || !draft.completedAt || !message)
      mlsConflict(
        "Only an uploaded direct whisp can be delivered to more friends. Retry the original send.",
      );
    // Only recipients pending at upload may be delivered later. Everyone else
    // either has a delivery or lost it to a block, which must stay removed.
    const pending = draft.pendingRecipients ?? [];
    if (draft.failure || draft.expiresAt <= new Date() || message.deletedAt)
      return { status: "expired" as const, pending, draft, deliveries: [] };
    if (!pending.length)
      return { status: "complete" as const, pending, draft, deliveries: [] };
    const settled = new Set(
      draft.recipients.filter((r) => !pending.includes(r)),
    );
    const checked = await validateDraft(tx, senderId, draft.id, settled);
    const deliveries = deliveriesFor(draft, checked.sealedRecipients);
    if (deliveries.length) await tx.insert(MessageDelivery).values(deliveries);
    await tx
      .update(MlsDraft)
      .set({ pendingRecipients: checked.pendingRecipients })
      .where(eq(MlsDraft.id, draft.id));
    return {
      status: checked.pendingRecipients.length
        ? ("pending" as const)
        : ("complete" as const),
      pending: checked.pendingRecipients,
      draft,
      deliveries,
    };
  },

  /** True while a direct whisp still owes its file to a pending recipient. */
  async awaitingRecipients(
    database: MlsDatabase,
    messageId: string,
    now = new Date(),
  ) {
    const [draft] = await database
      .select()
      .from(MlsDraft)
      .where(eq(MlsDraft.id, messageId));
    if (
      !draft ||
      draft.groupId ||
      !draft.completedAt ||
      draft.failure ||
      draft.expiresAt <= now
    )
      return false;
    return Boolean(draft.pendingRecipients?.length);
  },

  /** Streaks and notifications follow the committed deliveries. */
  async announce(database: typeof db, draft: Draft, deliveries: Delivery[]) {
    if (!deliveries.length) return;
    const sender = await database.query.user.findFirst({
      where: (u, { eq: columnEq }) => columnEq(u.id, draft.senderId),
      columns: { name: true },
    });
    for (const delivery of deliveries) {
      if (!draft.groupId)
        await updateStreak(database, draft.senderId, delivery.recipientId);
      if (sender)
        void notifyNewMessage(
          database,
          delivery.recipientId,
          draft.senderId,
          sender.name,
          draft.id,
          undefined,
          undefined,
          delivery.id,
          undefined,
          draft.groupId
            ? { groupId: draft.groupId, groupName: "your group" }
            : undefined,
        );
    }
  },
} as const;
