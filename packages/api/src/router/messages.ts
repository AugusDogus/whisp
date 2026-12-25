import type { TRPCRouterRecord } from "@trpc/server";

import { TRPCError } from "@trpc/server";
import { UTApi } from "uploadthing/server";
import { z } from "zod/v4";

import { and, eq, isNotNull, isNull, or, sql } from "@acme/db";
import { ListVersion, Message, MessageDelivery } from "@acme/db/schema";

import { reportFailure } from "../diagnostics";
import { getMessageInbox } from "../services/message-inbox";
import { protectedProcedure } from "../trpc";
import { PreviewScope } from "../uploadthing/preview-scope";
import { PreviewUploads } from "../uploadthing/preview-uploads";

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
      // Verify all deliveries read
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

      const derivedKey =
        message?.fileKey ??
        (() => {
          const url = message?.fileUrl;
          if (!url) return undefined;
          const idx = url.indexOf("/f/");
          return idx >= 0 ? url.slice(idx + 3) : undefined;
        })();

      // Never use the client's fileKey for deletion. In previews, only files
      // registered by this PR's upload callback can be deleted.
      if (
        derivedKey &&
        (await PreviewUploads.canDelete(
          ctx.db,
          PreviewScope.fromEnvironment(process.env),
          derivedKey,
        ))
      ) {
        const utapi = new UTApi();
        try {
          const result = await utapi.deleteFiles(derivedKey);
          if (!result.success) reportFailure("message.delete");
        } catch (error) {
          reportFailure("message.delete", error);
        }
      }

      // deletedAt is write-once: markRead or an earlier cleanup may have set it.
      await ctx.db
        .update(Message)
        .set({ deletedAt: new Date() })
        .where(and(eq(Message.id, input.messageId), isNull(Message.deletedAt)));
      return { ok: true } as const;
    }),
} satisfies TRPCRouterRecord;
