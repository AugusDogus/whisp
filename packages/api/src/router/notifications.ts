import type { TRPCRouterRecord } from "@trpc/server";

import { TRPCError } from "@trpc/server";
import { z } from "zod/v4";

import { and, eq, ne } from "@acme/db";
import { PushToken, user } from "@acme/db/schema";

import { AppVersion } from "../services/app-version";
import { protectedProcedure } from "../trpc";

export const notificationsRouter = {
  registerPushToken: protectedProcedure
    .input(
      z.object({
        token: z.string(),
        platform: z.enum(["ios", "android", "web"]),
        // Native installs name their encryption device, so whisp pushes reach
        // only devices that can open them.
        deviceId: z.uuid().optional(),
        appVersion: z.string().trim().min(1).max(64).optional(),
        appBuild: z.number().int().nonnegative().max(2_100_000_000).optional(),
      }),
    )
    .mutation(async ({ ctx, input }) => {
      const userId = ctx.session.user.id;
      const sessionId = ctx.session.session.id;
      const fromHeaders = AppVersion.fromHeaders(
        "headers" in ctx ? ctx.headers : undefined,
      );
      const appVersion = input.appVersion ?? fromHeaders.appVersion ?? null;
      const appBuild =
        input.appBuild ??
        AppVersion.parseBuild(input.appVersion) ??
        fromHeaders.appBuild ??
        null;

      // Replace the session's old address and transfer token ownership atomically.
      // The session foreign key prevents revoked sessions from registering again.
      const [, [registered]] = await ctx.db.batch([
        ctx.db
          .delete(PushToken)
          .where(
            and(
              eq(PushToken.sessionId, sessionId),
              ne(PushToken.token, input.token),
            ),
          ),
        ctx.db
          .insert(PushToken)
          .values({
            userId,
            sessionId,
            token: input.token,
            platform: input.platform,
            deviceId: input.deviceId ?? null,
            appVersion,
            appBuild,
          })
          .onConflictDoUpdate({
            target: PushToken.token,
            set: {
              userId,
              sessionId,
              platform: input.platform,
              deviceId: input.deviceId ?? null,
              appVersion,
              appBuild,
              updatedAt: new Date(),
            },
          })
          .returning(),
      ]);

      if (!registered) {
        throw new TRPCError({
          code: "INTERNAL_SERVER_ERROR",
          message:
            "Could not register this device for notifications. Please try again.",
        });
      }
      return { success: true, tokenId: registered.id };
    }),

  // Remove a push token (when user logs out or disables notifications)
  removePushToken: protectedProcedure
    .input(z.object({ token: z.string() }))
    .mutation(async ({ ctx, input }) => {
      await ctx.db
        .delete(PushToken)
        .where(
          and(
            eq(PushToken.token, input.token),
            eq(PushToken.userId, ctx.session.user.id),
            eq(PushToken.sessionId, ctx.session.session.id),
          ),
        );

      return { success: true };
    }),

  getPreferences: protectedProcedure.query(async ({ ctx }) => {
    const userData = await ctx.db.query.user.findFirst({
      where: (users, { eq: colEq }) => colEq(users.id, ctx.session.user.id),
      columns: {
        notifyOnMessages: true,
        notifyOnFriendActivity: true,
        allowReplays: true,
      },
    });

    return {
      notifyOnMessages: userData?.notifyOnMessages ?? true,
      notifyOnFriendActivity: userData?.notifyOnFriendActivity ?? true,
      allowReplays: userData?.allowReplays ?? true,
    };
  }),

  updatePreferences: protectedProcedure
    .input(
      z.object({
        notifyOnMessages: z.boolean().optional(),
        notifyOnFriendActivity: z.boolean().optional(),
        allowReplays: z.boolean().optional(),
      }),
    )
    .mutation(async ({ ctx, input }) => {
      const updates: Record<string, boolean> = {};

      if (input.notifyOnMessages !== undefined) {
        updates.notifyOnMessages = input.notifyOnMessages;
      }
      if (input.notifyOnFriendActivity !== undefined) {
        updates.notifyOnFriendActivity = input.notifyOnFriendActivity;
      }
      if (input.allowReplays !== undefined) {
        updates.allowReplays = input.allowReplays;
      }

      if (Object.keys(updates).length > 0) {
        await ctx.db
          .update(user)
          .set(updates)
          .where(eq(user.id, ctx.session.user.id));
      }

      return { success: true };
    }),
} satisfies TRPCRouterRecord;
