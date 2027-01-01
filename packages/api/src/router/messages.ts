import type { TRPCRouterRecord } from "@trpc/server";

import { TRPCError } from "@trpc/server";
import { UTApi } from "uploadthing/server";
import { z } from "zod/v4";

import { and, eq, inArray, isNotNull, isNull, or, sql } from "@acme/db";
import {
  FriendReceipt,
  Friendship,
  ListVersion,
  Message,
  MessageDelivery,
  user as User,
} from "@acme/db/schema";

import { reportFailure } from "../diagnostics";
import { Blocking } from "../services/blocking";
import { ContentAccess } from "../services/content-access";
import { FileDeletions } from "../services/file-deletions";
import { getMessageInbox } from "../services/message-inbox";
import { protectedProcedure } from "../trpc";
import { PreviewScope } from "../uploadthing/preview-scope";
import { notifyReplayed, settlePushes } from "../utils/send-notification";

// Clients enforce 2 minutes locally; allow a 30s grace window on the server
// for clock skew and request latency.
const REPLAY_WINDOW_GRACE_MS = 150_000;

export const messagesRouter = {
  // `deviceId` (native clients) leaves out whisps that device cannot open yet.
  inbox: protectedProcedure
    .input(z.object({ deviceId: z.uuid() }).optional())
    .query(({ ctx, input }) =>
      getMessageInbox(ctx.db, ctx.session.user.id, input?.deviceId),
    ),

  // Foreground clients poll this instead of the inbox, friends, requests and
  // groups lists, and refresh those only when it changes. Opaque to clients.
  // Migrations 0020 and 0021 list the writes that move it; clients still refresh every
  // minute for the rest. Null (no row) means the caller cannot rely on it.
  listVersion: protectedProcedure.query(async ({ ctx }) => {
    const [row] = await ctx.db
      .select({ version: ListVersion.version })
      .from(ListVersion)
      .where(eq(ListVersion.userId, ctx.session.user.id));
    // Displayed streaks change at UTC midnight without a write.
    return row
      ? `${row.version}:${new Date().toISOString().slice(0, 10)}`
      : null;
  }),

  outbox: protectedProcedure.query(async ({ ctx }) => {
    const me = ctx.session.user.id;
    const messages = await ctx.db
      .select()
      .from(Message)
      .where(eq(Message.senderId, me));
    return messages;
  }),

  markRead: protectedProcedure
    .input(z.object({ deliveryId: z.string().min(1) }))
    .mutation(async ({ ctx, input }) => {
      const me = ctx.session.user.id;
      // Close the claim retry window. Older clients first mark read here.
      await ctx.db
        .update(MessageDelivery)
        .set({
          readAt: sql`coalesce(${MessageDelivery.readAt}, unixepoch())`,
          viewClaim: null,
        })
        .where(
          and(
            eq(MessageDelivery.id, input.deliveryId),
            eq(MessageDelivery.recipientId, me),
            or(
              isNull(MessageDelivery.readAt),
              isNotNull(MessageDelivery.viewClaim),
            ),
          ),
        );

      // Check if all deliveries for the message are read
      const delivery = (
        await ctx.db
          .select()
          .from(MessageDelivery)
          .where(
            and(
              eq(MessageDelivery.id, input.deliveryId),
              eq(MessageDelivery.recipientId, me),
            ),
          )
      )[0];
      if (!delivery) return { ok: true };

      const unread = await ctx.db
        .select()
        .from(MessageDelivery)
        .where(
          and(
            eq(MessageDelivery.messageId, delivery.messageId),
            isNull(MessageDelivery.readAt),
          ),
        );
      if (unread.length > 0) return { ok: true };

      // All read -> soft-delete the message record, but DO NOT delete the file here.
      //
      // Deleting the remote file in the same mutation that marks the delivery as
      // read can race the client: on slow networks the viewer will open and then
      // the media URL is removed before it finishes loading, leaving only the
      // blurred placeholder.
      //
      // Actual file deletion is handled by `cleanupIfAllRead` (called when the
      // viewer closes).
      // deletedAt is write-once: keep the first time the whisp was finished.
      await ctx.db
        .update(Message)
        .set({ deletedAt: new Date() })
        .where(
          and(eq(Message.id, delivery.messageId), isNull(Message.deletedAt)),
        );
      return { ok: true };
    }),

  cleanupIfAllRead: protectedProcedure
    .input(
      z.object({
        messageId: z.string().min(1),
      }),
    )
    .mutation(async ({ ctx, input }) => {
      const [owned] = await ctx.db
        .select()
        .from(MessageDelivery)
        .where(
          and(
            eq(MessageDelivery.messageId, input.messageId),
            eq(MessageDelivery.recipientId, ctx.session.user.id),
          ),
        )
        .limit(1);
      if (!owned)
        throw new TRPCError({
          code: "FORBIDDEN",
          message: "Only a recipient can clean up this whisp.",
        });
      const unread = await ctx.db
        .select()
        .from(MessageDelivery)
        .where(
          and(
            eq(MessageDelivery.messageId, input.messageId),
            isNull(MessageDelivery.readAt),
          ),
        )
        .limit(1);
      if (unread.length > 0) return { ok: false, reason: "unread" } as const;

      // Delete the underlying UploadThing file (best-effort), then soft-delete
      // the message record.
      const message = (
        await ctx.db
          .select()
          .from(Message)
          .where(eq(Message.id, input.messageId))
          .limit(1)
      )[0];

      const derivedKey = message ? FileDeletions.keyOf(message) : undefined;

      // Never use the client's fileKey for deletion. Failed deletes enqueue in
      // FileDeletion so SafetyCleanup retries them instead of orphaning media.
      if (derivedKey) {
        const outcome = await FileDeletions.deleteOrQueue(
          ctx.db,
          PreviewScope.fromEnvironment(process.env),
          derivedKey,
          (key) => new UTApi().deleteFiles(key),
        );
        if (outcome.status === "queued") {
          reportFailure("message.delete", outcome.error);
        }
      }

      // deletedAt is write-once: markRead or an earlier cleanup may have set it.
      await ctx.db
        .update(Message)
        .set({ deletedAt: new Date() })
        .where(and(eq(Message.id, input.messageId), isNull(Message.deletedAt)));
      return { ok: true } as const;
    }),

  // Authorizes a single replay within 2 minutes of opening, records replayedAt
  // on the friendship receipts, and notifies the sender once for the batch.
  replay: protectedProcedure
    .input(
      z.object({
        deliveryIds: z.array(z.string().min(1)).min(1).max(20),
      }),
    )
    .mutation(async ({ ctx, input }) => {
      const me = ctx.session.user.id;
      const ids = [...new Set(input.deliveryIds)];
      const now = new Date();

      const rows = await ctx.db
        .select({
          deliveryId: FriendReceipt.deliveryId,
          friendshipId: FriendReceipt.friendshipId,
          fromA: FriendReceipt.fromA,
          openedAt: FriendReceipt.openedAt,
          replayedAt: FriendReceipt.replayedAt,
          userIdA: Friendship.userIdA,
          userIdB: Friendship.userIdB,
        })
        .from(FriendReceipt)
        .innerJoin(Friendship, eq(Friendship.id, FriendReceipt.friendshipId))
        .where(
          and(
            inArray(FriendReceipt.deliveryId, ids),
            or(eq(Friendship.userIdA, me), eq(Friendship.userIdB, me)),
          ),
        );

      if (rows.length !== ids.length) {
        throw new TRPCError({
          code: "NOT_FOUND",
          message: "One or more whisps can no longer be replayed.",
        });
      }

      const first = rows[0];
      if (!first) {
        throw new TRPCError({
          code: "NOT_FOUND",
          message: "No replayable whisps found.",
        });
      }
      const friendshipId = first.friendshipId;
      const senderId = first.userIdA === me ? first.userIdB : first.userIdA;

      for (const row of rows) {
        if (row.friendshipId !== friendshipId) {
          throw new TRPCError({
            code: "BAD_REQUEST",
            message: "Replay batches must belong to one friend.",
          });
        }
        const iAmA = row.userIdA === me;
        const sentToMe = row.fromA !== iAmA;
        if (!sentToMe) {
          throw new TRPCError({
            code: "FORBIDDEN",
            message: "Only received whisps can be replayed.",
          });
        }
        if (!row.openedAt) {
          throw new TRPCError({
            code: "PRECONDITION_FAILED",
            message: "Open this whisp before replaying it.",
          });
        }
        if (row.replayedAt) {
          throw new TRPCError({
            code: "CONFLICT",
            message: "This whisp has already been replayed.",
          });
        }
        const elapsedMs = now.getTime() - row.openedAt.getTime();
        if (elapsedMs > REPLAY_WINDOW_GRACE_MS) {
          throw new TRPCError({
            code: "PRECONDITION_FAILED",
            message: "The 2-minute replay window has expired.",
          });
        }
      }

      const [canContact, users] = await Promise.all([
        Blocking.canContact(ctx.db, me, senderId),
        ctx.db
          .select({
            id: User.id,
            name: User.name,
            allowReplays: User.allowReplays,
          })
          .from(User)
          .where(
            and(
              inArray(User.id, [me, senderId]),
              ContentAccess.notSuspended(User.id),
            ),
          ),
      ]);
      const sender = users.find((u) => u.id === senderId);
      const replayer = users.find((u) => u.id === me);
      if (!canContact || !sender || !replayer) {
        throw new TRPCError({
          code: "FORBIDDEN",
          message: "Replay is unavailable for this conversation.",
        });
      }
      if (!sender.allowReplays) {
        throw new TRPCError({
          code: "FORBIDDEN",
          message: "This friend has replays turned off.",
        });
      }

      await ctx.db.transaction(async (tx) => {
        const updated = await tx
          .update(FriendReceipt)
          .set({ replayedAt: now })
          .where(
            and(
              eq(FriendReceipt.friendshipId, friendshipId),
              inArray(FriendReceipt.deliveryId, ids),
              isNull(FriendReceipt.replayedAt),
            ),
          );
        if (updated.rowsAffected !== ids.length) {
          throw new TRPCError({
            code: "CONFLICT",
            message: "This whisp has already been replayed.",
          });
        }
      });

      await settlePushes([notifyReplayed(ctx.db, senderId, me, replayer.name)]);
      return { ok: true, replayedAt: now.getTime(), senderId } as const;
    }),
} satisfies TRPCRouterRecord;
