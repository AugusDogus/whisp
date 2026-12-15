import { and, eq, inArray, isNull, sql } from "@acme/db";
import type { db } from "@acme/db/client";
import { Message, MessageDelivery } from "@acme/db/schema";

/**
 * For each friend where I sent the last message, check whether
 * they have unread deliveries of messages I sent.
 * Returns a Set of friend IDs that still have pending (unread) deliveries from me.
 */
export async function getPendingSentDeliveries(
  dbClient: typeof db,
  me: string,
  friendIds: string[],
): Promise<Set<string>> {
  const result = new Set<string>();
  if (friendIds.length === 0) return result;

  const unreadDeliveriesToFriends = await dbClient
    .selectDistinct({ recipientId: MessageDelivery.recipientId })
    .from(MessageDelivery)
    .innerJoin(Message, eq(Message.id, MessageDelivery.messageId))
    .where(
      and(
        inArray(MessageDelivery.recipientId, friendIds),
        isNull(MessageDelivery.groupId),
        isNull(MessageDelivery.readAt),
        eq(Message.senderId, me),
      ),
    );

  for (const delivery of unreadDeliveriesToFriends) {
    result.add(delivery.recipientId);
  }

  return result;
}

/**
 * For each friend where I sent the last message, find the mimeType of the
 * most recent message I sent to them.
 */
export async function getLastSentMessages(
  dbClient: typeof db,
  me: string,
  friendIds: string[],
): Promise<Map<string, { messageId: string; mimeType: string | null }>> {
  const mimeMap = new Map<
    string,
    { messageId: string; mimeType: string | null }
  >();
  if (friendIds.length === 0) return mimeMap;

  // Only each friend's newest delivery leaves the database.
  const ranked = dbClient
    .select({
      recipientId: MessageDelivery.recipientId,
      messageId: MessageDelivery.messageId,
      mimeType: Message.mimeType,
      rank: sql<number>`row_number() over (partition by ${MessageDelivery.recipientId} order by ${MessageDelivery.createdAt} desc, ${MessageDelivery.id} desc)`.as(
        "rank",
      ),
    })
    .from(MessageDelivery)
    .innerJoin(Message, eq(Message.id, MessageDelivery.messageId))
    .where(
      and(
        inArray(MessageDelivery.recipientId, friendIds),
        isNull(MessageDelivery.groupId),
        eq(Message.senderId, me),
      ),
    )
    .as("ranked");
  const latest = await dbClient
    .select({
      recipientId: ranked.recipientId,
      messageId: ranked.messageId,
      mimeType: ranked.mimeType,
    })
    .from(ranked)
    .where(eq(ranked.rank, 1));

  for (const delivery of latest) {
    mimeMap.set(delivery.recipientId, {
      messageId: delivery.messageId,
      mimeType: delivery.mimeType,
    });
  }

  return mimeMap;
}

/**
 * For each friend where they sent the last message to me, find the mimeType
 * of their most recent message.
 */
export async function getLastReceivedMessages(
  dbClient: typeof db,
  me: string,
  friendIds: string[],
): Promise<Map<string, { messageId: string; mimeType: string | null }>> {
  const mimeMap = new Map<
    string,
    { messageId: string; mimeType: string | null }
  >();
  if (friendIds.length === 0) return mimeMap;

  const ranked = dbClient
    .select({
      senderId: Message.senderId,
      messageId: Message.id,
      mimeType: Message.mimeType,
      rank: sql<number>`row_number() over (partition by ${Message.senderId} order by ${MessageDelivery.createdAt} desc, ${MessageDelivery.id} desc)`.as(
        "rank",
      ),
    })
    .from(MessageDelivery)
    .innerJoin(Message, eq(Message.id, MessageDelivery.messageId))
    .where(
      and(
        eq(MessageDelivery.recipientId, me),
        isNull(MessageDelivery.groupId),
        inArray(Message.senderId, friendIds),
      ),
    )
    .as("ranked");
  const latest = await dbClient
    .select({
      senderId: ranked.senderId,
      messageId: ranked.messageId,
      mimeType: ranked.mimeType,
    })
    .from(ranked)
    .where(eq(ranked.rank, 1));

  for (const d of latest) {
    mimeMap.set(d.senderId, { messageId: d.messageId, mimeType: d.mimeType });
  }

  return mimeMap;
}

/**
 * Derive the `lastSentOpened` status for a friend:
 *   false = I sent last and they haven't opened yet
 *   true  = I sent last and they opened it
 *   null  = they sent last, or no activity
 */
export function deriveLastSentOpened(
  friendId: string,
  sentLastFriendIds: string[],
  hasPendingSentTo: Set<string>,
): boolean | null {
  if (!sentLastFriendIds.includes(friendId)) return null;
  return !hasPendingSentTo.has(friendId);
}
