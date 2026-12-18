import { TRPCError } from "@trpc/server";
import { z } from "zod/v4";

import { and, desc, eq, or, sql } from "@acme/db";
import type { db } from "@acme/db/client";
import { FriendReceipt, Friendship, FriendTotals } from "@acme/db/schema";

import { Blocking } from "./blocking";
import { ContentAccess } from "./content-access";

const pageSize = 50;
export const historyWindowMs = 90 * 86400_000;

export const historyInput = z.object({
  friendId: z.string().min(1).max(256),
  filter: z.enum(["all", "sent", "received"]).optional(),
  cursor: z
    .string()
    .max(256)
    .regex(/^\d{1,12}:[\w-]+$/)
    .nullish(),
});

export async function friendHistory(
  database: typeof db,
  me: string,
  { friendId, cursor, filter = "all" }: z.infer<typeof historyInput>,
  now = new Date(),
) {
  const [pair] = await database
    .select({
      id: Friendship.id,
      userIdA: Friendship.userIdA,
      sentA: FriendTotals.sentA,
      sentB: FriendTotals.sentB,
    })
    .from(Friendship)
    .leftJoin(FriendTotals, eq(FriendTotals.friendshipId, Friendship.id))
    .where(
      and(
        or(
          and(eq(Friendship.userIdA, me), eq(Friendship.userIdB, friendId)),
          and(eq(Friendship.userIdB, me), eq(Friendship.userIdA, friendId)),
        ),
        Blocking.allowed(me, friendId),
        ContentAccess.notSuspended(me),
        ContentAccess.notSuspended(friendId),
      ),
    )
    .orderBy(desc(Friendship.createdAt), desc(Friendship.id))
    .limit(1);
  if (!pair)
    throw new TRPCError({
      code: "NOT_FOUND",
      message: "History is unavailable for this friendship.",
    });

  const isA = pair.userIdA === me;
  const before = cursor?.split(":");
  const rows = await database
    .select()
    .from(FriendReceipt)
    .where(
      and(
        eq(FriendReceipt.friendshipId, pair.id),
        filter === "all"
          ? undefined
          : eq(FriendReceipt.fromA, filter === "sent" ? isA : !isA),
        sql`${FriendReceipt.sentAt} >= ${Math.ceil((now.getTime() - historyWindowMs) / 1000)}`,
        before
          ? sql`(${FriendReceipt.sentAt}, ${FriendReceipt.deliveryId}) < (${Number(before[0])}, ${before[1]})`
          : undefined,
      ),
    )
    .orderBy(desc(FriendReceipt.sentAt), desc(FriendReceipt.deliveryId))
    .limit(pageSize + 1);
  const entries = rows.slice(0, pageSize).map((row) => ({
    id: row.deliveryId,
    sentByMe: row.fromA === isA,
    sentAt: row.sentAt.getTime(),
    openedAt: row.openedAt?.getTime() ?? null,
  }));
  const last = entries.at(-1);
  return {
    sent: (isA ? pair.sentA : pair.sentB) ?? 0,
    received: (isA ? pair.sentB : pair.sentA) ?? 0,
    entries,
    nextCursor:
      rows.length > pageSize && last
        ? `${last.sentAt / 1000}:${last.id}`
        : null,
  };
}
