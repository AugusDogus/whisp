import { and, eq, inArray, isNull, or, sql } from "@acme/db";
import type { db } from "@acme/db/client";
import {
  FriendReceipt,
  Friendship,
  Message,
  MessageDelivery,
} from "@acme/db/schema";

import { latestReceiptId } from "./friend-history";

// Receipts outlive opened media. Only look up the message for the same
// delivery, otherwise an older unread whisp could supply its ID or type.
export async function getLastSentMessages(
  dbClient: typeof db,
  me: string,
  friendIds: string[],
) {
  const result = new Map<
    string,
    {
      messageId: string | null;
      mimeType: string | null;
      opened: boolean;
      replayed: boolean;
    }
  >();
  if (friendIds.length === 0) return result;

  const rows = await dbClient
    .select({
      userIdA: Friendship.userIdA,
      userIdB: Friendship.userIdB,
      openedAt: FriendReceipt.openedAt,
      replayedAt: FriendReceipt.replayedAt,
      messageId: Message.id,
      mimeType: Message.mimeType,
    })
    .from(Friendship)
    .innerJoin(FriendReceipt, eq(FriendReceipt.deliveryId, latestReceiptId))
    .leftJoin(MessageDelivery, eq(MessageDelivery.id, FriendReceipt.deliveryId))
    .leftJoin(Message, eq(Message.id, MessageDelivery.messageId))
    .where(
      or(
        and(
          eq(Friendship.userIdA, me),
          inArray(Friendship.userIdB, friendIds),
          eq(FriendReceipt.fromA, true),
        ),
        and(
          eq(Friendship.userIdB, me),
          inArray(Friendship.userIdA, friendIds),
          eq(FriendReceipt.fromA, false),
        ),
      ),
    );
  for (const row of rows) {
    result.set(row.userIdA === me ? row.userIdB : row.userIdA, {
      messageId: row.messageId,
      mimeType: row.mimeType,
      opened: row.openedAt !== null,
      replayed: row.replayedAt !== null,
    });
  }
  return result;
}

/**
 * For each friend where they sent the last message to me, find the mimeType
 * and replay status of their most recent message.
 */
export async function getLastReceivedMessages(
  dbClient: typeof db,
  me: string,
  friendIds: string[],
): Promise<
  Map<string, { messageId: string; mimeType: string | null; replayed: boolean }>
> {
  const mimeMap = new Map<
    string,
    { messageId: string; mimeType: string | null; replayed: boolean }
  >();
  if (friendIds.length === 0) return mimeMap;

  const ranked = dbClient
    .select({
      senderId: Message.senderId,
      messageId: Message.id,
      mimeType: Message.mimeType,
      replayedAt: FriendReceipt.replayedAt,
      rank: sql<number>`row_number() over (partition by ${Message.senderId} order by ${MessageDelivery.createdAt} desc, ${MessageDelivery.id} desc)`.as(
        "rank",
      ),
    })
    .from(MessageDelivery)
    .innerJoin(Message, eq(Message.id, MessageDelivery.messageId))
    .leftJoin(FriendReceipt, eq(FriendReceipt.deliveryId, MessageDelivery.id))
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
      replayedAt: ranked.replayedAt,
    })
    .from(ranked)
    .where(eq(ranked.rank, 1));

  for (const d of latest) {
    mimeMap.set(d.senderId, {
      messageId: d.messageId,
      mimeType: d.mimeType,
      replayed: d.replayedAt !== null,
    });
  }

  return mimeMap;
}
