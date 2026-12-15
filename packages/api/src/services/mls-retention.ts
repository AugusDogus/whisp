import type { MlsDatabase } from "./mls";

import { and, eq, gt, isNotNull, isNull, or, sql } from "@acme/db";
import {
  MessageDelivery,
  MlsDraft,
  MlsDraftConversation,
} from "@acme/db/schema";

/**
 * Drafts of the conversation `userId` may still need to open: their delivery
 * to `userId` is unread, or, with no delivery yet, the draft is incomplete,
 * unexpired and lists `userId` as a recipient. Filtered in SQL, so only the
 * retained IDs leave the database however long the conversation's history.
 *
 * Caller has authorized the device and current conversation membership.
 */
export async function retainedMlsMessages(
  database: MlsDatabase,
  conversationId: string,
  userId: string,
) {
  const rows = await database
    .select({ id: MlsDraft.id })
    .from(MlsDraftConversation)
    .innerJoin(MlsDraft, eq(MlsDraft.id, MlsDraftConversation.draftId))
    .leftJoin(
      MessageDelivery,
      and(
        eq(MessageDelivery.messageId, MlsDraft.id),
        eq(MessageDelivery.recipientId, userId),
      ),
    )
    .where(
      and(
        eq(MlsDraftConversation.conversationId, conversationId),
        or(
          // `messageId` is never null in a matched row and lives in the
          // covering index, unlike `id`.
          and(
            isNotNull(MessageDelivery.messageId),
            isNull(MessageDelivery.readAt),
          ),
          and(
            isNull(MessageDelivery.messageId),
            isNull(MlsDraft.completedAt),
            gt(MlsDraft.expiresAt, new Date()),
            sql`exists (select 1 from json_each(${MlsDraft.recipients}) where json_each.value = ${userId})`,
          ),
        ),
      ),
    );
  return rows.map(({ id }) => id);
}
