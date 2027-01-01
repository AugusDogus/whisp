import { TRPCError } from "@trpc/server";
import { z } from "zod/v4";

import { and, desc, eq, or, sql, inArray, isNull } from "@acme/db";
import type { db } from "@acme/db/client";
import {
  FriendReceipt,
  Friendship,
  FriendTotals,
  FriendReceiptCopy,
  MlsDevice,
} from "@acme/db/schema";

import { Blocking } from "./blocking";
import { ContentAccess } from "./content-access";

const pageSize = 50;
export const historyWindowMs = 90 * 86400_000;

export const historyInput = z.object({
  deviceId: z.uuid().optional(),
  referencesOnly: z.boolean().optional(),
  // Only a screen with multiple pages needs changes below the first page.
  openedSince: z.number().int().nonnegative().optional(),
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
  {
    friendId,
    cursor,
    deviceId,
    referencesOnly,
    openedSince,
    filter = "all",
  }: z.infer<typeof historyInput>,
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
  const visible = rows.slice(0, pageSize);
  const copies =
    deviceId && visible.length
      ? await receiptEnvelopes(
          database,
          me,
          deviceId,
          { deliveries: visible.map((r) => r.deliveryId) },
          now,
          referencesOnly,
        )
      : [];
  const envelopes = new Map(copies.map((row) => [row.id, row.envelope]));
  const entries = visible.map((row) => ({
    ...(referencesOnly && envelopes.has(row.deliveryId)
      ? { hasMarker: true }
      : {}),
    ...(!referencesOnly && envelopes.has(row.deliveryId)
      ? { envelope: envelopes.get(row.deliveryId) }
      : {}),
    id: row.deliveryId,
    sentByMe: row.fromA === isA,
    sentAt: row.sentAt.getTime(),
    openedAt: row.openedAt?.getTime() ?? null,
    replayedAt: row.replayedAt?.getTime() ?? null,
  }));
  const last = entries.at(-1);
  // Include the boundary second. Clocks on clients need not match the server.
  const changes =
    openedSince !== undefined && !before && rows.length > pageSize
      ? await database
          .select({
            id: FriendReceipt.deliveryId,
            openedAt: FriendReceipt.openedAt,
            replayedAt: FriendReceipt.replayedAt,
          })
          .from(FriendReceipt)
          .where(
            and(
              eq(FriendReceipt.friendshipId, pair.id),
              sql`${FriendReceipt.sentAt} >= ${Math.ceil((now.getTime() - historyWindowMs) / 1000)}`,
              or(
                sql`${FriendReceipt.openedAt} >= ${Math.floor(openedSince / 1000)}`,
                sql`${FriendReceipt.replayedAt} >= ${Math.floor(openedSince / 1000)}`,
              ),
            ),
          )
          .limit(501)
      : [];
  return {
    ...(referencesOnly
      ? {
          observedAt: now.getTime(),
          changes: changes.map(({ id, openedAt, replayedAt }) => ({
            id,
            openedAt: openedAt?.getTime(),
            ...(replayedAt ? { replayedAt: replayedAt.getTime() } : {}),
          })),
        }
      : {}),
    sent: (isA ? pair.sentA : pair.sentB) ?? 0,
    received: (isA ? pair.sentB : pair.sentA) ?? 0,
    entries,
    nextCursor:
      rows.length > pageSize && last
        ? `${last.sentAt / 1000}:${last.id}`
        : null,
  };
}

// Friends reads just the latest receipt per friendship via friend_receipt_page_idx.
export const latestReceiptId = sql<string>`(select r.deliveryId from friend_receipt r where r.friendshipId = ${Friendship.id} order by r.sentAt desc, r.deliveryId desc limit 1)`;

// Select the latest *before* joining copies so a missing marker never borrows
// the previous whisp's type. Only the requesting account's active device can read.
export async function receiptEnvelopes(
  database: typeof db,
  me: string,
  deviceId: string,
  scope: { deliveries: string[] } | { friendships: string[] },
  now: Date,
  referencesOnly = false,
) {
  const active = database
    .select({ id: MlsDevice.id })
    .from(MlsDevice)
    .where(
      and(
        eq(MlsDevice.userId, me),
        eq(MlsDevice.id, deviceId),
        isNull(MlsDevice.revokedAt),
      ),
    );
  const ids =
    "deliveries" in scope
      ? scope.deliveries
      : database
          .select({
            id: latestReceiptId,
          })
          .from(Friendship)
          .where(inArray(Friendship.id, scope.friendships));
  const rows = await database
    .select({
      id: FriendReceipt.deliveryId,
      friendshipId: FriendReceipt.friendshipId,
      fromA: FriendReceipt.fromA,
      a: Friendship.userIdA,
      ...(referencesOnly
        ? {}
        : {
            envelope: {
              senderDeviceId: FriendReceiptCopy.senderDeviceId,
              signatureKey: MlsDevice.signatureKey,
              ciphertext: FriendReceiptCopy.ciphertext,
            },
          }),
    })
    .from(FriendReceiptCopy)
    .innerJoin(
      FriendReceipt,
      eq(FriendReceipt.deliveryId, FriendReceiptCopy.deliveryId),
    )
    .innerJoin(Friendship, eq(Friendship.id, FriendReceipt.friendshipId))
    .innerJoin(MlsDevice, eq(MlsDevice.id, FriendReceiptCopy.senderDeviceId))
    .where(
      and(
        inArray(FriendReceiptCopy.deviceId, active),
        inArray(FriendReceiptCopy.deliveryId, ids),
        or(eq(Friendship.userIdA, me), eq(Friendship.userIdB, me)),
        Blocking.allowed(Friendship.userIdA, Friendship.userIdB),
        ContentAccess.notSuspended(Friendship.userIdA),
        ContentAccess.notSuspended(Friendship.userIdB),
        sql`${FriendReceipt.sentAt} >= ${Math.ceil((now.getTime() - historyWindowMs) / 1000)}`,
      ),
    );
  return rows.map(({ a, fromA, ...row }) => ({
    ...row,
    sentByMe: fromA === (a === me),
  }));
}
