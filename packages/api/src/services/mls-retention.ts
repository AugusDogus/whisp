import type { MlsDatabase } from "./mls";

import { and, eq, gt, isNotNull, isNull, like, lt, or, sql } from "@acme/db";
import type { db } from "@acme/db/client";
import {
  MessageDelivery,
  MlsApplicationAttempt,
  MlsConversation,
  MlsDraft,
  MlsDraftConversation,
  MlsEvent,
  MlsKeyPackage,
  MlsOperation,
  MlsWelcome,
} from "@acme/db/schema";

/**
 * Offline retention window for MLS protocol history (acknowledged Welcomes,
 * settled operations, retired sessions, and old event-log entries). Matches
 * the 90-day unread message expiry window. Devices offline longer than 90 days
 * recover cleanly through single-conversation replacement.
 */
export const MLS_RETENTION_WINDOW_MS = 90 * 86_400_000;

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

export const MlsStorageRetention = {
  /**
   * Prunes expired and historical MLS rows outside the 90-day retention window
   * while preserving active conversations, unread drafts, unacknowledged
   * Welcomes, and the latest revision of every active conversation.
   */
  async purge(database: Pick<typeof db, "delete">, now: Date) {
    const cutoff = new Date(now.getTime() - MLS_RETENTION_WINDOW_MS);

    const abandonedDrafts = await database
      .delete(MlsDraft)
      .where(and(isNull(MlsDraft.completedAt), lt(MlsDraft.expiresAt, now)));

    const expiredKeyPackages = await database
      .delete(MlsKeyPackage)
      .where(
        and(
          isNull(MlsKeyPackage.operationId),
          lt(MlsKeyPackage.expiresAt, now),
        ),
      );

    const acknowledgedWelcomes = await database
      .delete(MlsWelcome)
      .where(
        and(
          isNotNull(MlsWelcome.acknowledgedAt),
          lt(MlsWelcome.acknowledgedAt, cutoff),
        ),
      );

    // Deleting an old operation cascades away its consumed KeyPackages and any
    // remaining acknowledged Welcomes, while never touching an operation that
    // still has an unacknowledged Welcome.
    const oldOperations = await database.delete(MlsOperation).where(
      and(
        lt(MlsOperation.expiresAt, cutoff),
        sql`not exists (
          select 1 from mls_key_package kp
          inner join mls_welcome w on w.keyPackageId = kp.id
          where kp.operationId = ${MlsOperation.id} and w.acknowledgedAt is null
        )`,
      ),
    );

    // Retired sessions whose deliveries, operations, and pending Welcomes are
    // all gone cascade away their event log and application attempts.
    const retiredConversations = await database
      .delete(MlsConversation)
      .where(
        and(
          like(MlsConversation.scope, '["retired",%'),
          sql`not exists (select 1 from mls_draft_conversation dc where dc.conversationId = ${MlsConversation.id})`,
          sql`not exists (select 1 from mls_operation op where op.conversationId = ${MlsConversation.id})`,
          sql`not exists (select 1 from mls_welcome w where w.conversationId = ${MlsConversation.id} and w.acknowledgedAt is null)`,
        ),
      );

    // Bound event-log growth on long-lived active conversations while always
    // keeping the current revision and every event needed by an unacknowledged
    // Welcome.
    const oldEvents = await database.delete(MlsEvent).where(
      and(
        isNotNull(MlsEvent.createdAt),
        lt(MlsEvent.createdAt, cutoff),
        sql`${MlsEvent.sequence} < (select revision from mls_conversation c where c.id = ${MlsEvent.conversationId})`,
        sql`not exists (
          select 1 from mls_welcome w
          where w.conversationId = ${MlsEvent.conversationId}
            and w.acknowledgedAt is null
            and w.sequence <= ${MlsEvent.sequence}
        )`,
      ),
    );

    // Published application receipts strictly below the oldest retained event
    // of their conversation can never be re-synced. Cancellation tombstones
    // (`revision is null`) stay until their conversation is retired and purged.
    const prunedAttempts = await database
      .delete(MlsApplicationAttempt)
      .where(
        and(
          isNotNull(MlsApplicationAttempt.revision),
          sql`${MlsApplicationAttempt.revision} < coalesce((select min(sequence) from mls_event e where e.conversationId = ${MlsApplicationAttempt.conversationId}), 0)`,
        ),
      );

    return {
      deletedAbandonedDrafts: abandonedDrafts.rowsAffected,
      deletedExpiredKeyPackages: expiredKeyPackages.rowsAffected,
      deletedAcknowledgedWelcomes: acknowledgedWelcomes.rowsAffected,
      deletedOldOperations: oldOperations.rowsAffected,
      deletedRetiredConversations: retiredConversations.rowsAffected,
      deletedOldEvents: oldEvents.rowsAffected,
      deletedPrunedApplicationAttempts: prunedAttempts.rowsAffected,
    };
  },
} as const;
