import { TRPCError, type TRPCRouterRecord } from "@trpc/server";
import { z } from "zod/v4";

import { and, eq, inArray, isNull, ne, or, sql } from "@acme/db";
import {
  FriendRequest,
  FriendTotals,
  Friendship,
  MlsDevice,
  user as User,
} from "@acme/db/schema";

import { FRIEND_REQUEST_STATUS } from "../constants";
import { Blocking } from "../services/blocking";
import { ContentAccess } from "../services/content-access";
import {
  friendHistory,
  historyInput,
  receiptEnvelopes,
} from "../services/friend-history";
import { FriendRequests } from "../services/friend-requests";
import { getFriendsWithDiscordIds } from "../services/member";
import {
  getLastReceivedMessages,
  getLastSentMessages,
} from "../services/message-status";
import { MlsReadability } from "../services/mls-readability";
import { protectedProcedure, sharingProcedure } from "../trpc";
import {
  notifyFriendAccept,
  notifyFriendRequest,
} from "../utils/send-notification";
import { deriveDisplayedStreakState } from "../utils/streak-state";

export const friendsRouter = {
  history: protectedProcedure
    .input(historyInput)
    .query(({ ctx, input }) =>
      friendHistory(ctx.db, ctx.session.user.id, input),
    ),

  // Fetch only misses. Repeat the active-device and friendship checks at read time.
  receiptMarkers: protectedProcedure
    .input(
      z.object({
        deviceId: z.uuid(),
        deliveries: z.array(z.uuid()).min(1).max(50),
      }),
    )
    .query(({ ctx, input }) =>
      receiptEnvelopes(
        ctx.db,
        ctx.session.user.id,
        input.deviceId,
        { deliveries: input.deliveries },
        new Date(),
      ),
    ),

  searchUsers: protectedProcedure
    .input(z.object({ query: z.string().trim().min(1).max(64) }))
    .query(async ({ ctx, input }) => {
      const me = ctx.session.user.id;
      // Discord display names can differ from usernames and are not unique.
      const users = await ctx.db
        .select()
        .from(User)
        .where(
          and(
            sql`lower(${User.discordUsername}) = lower(${input.query})`,
            ne(User.id, me),
            Blocking.allowed(me, User.id),
            ContentAccess.notSuspended(User.id),
          ),
        );

      const userIds = users.map((u) => u.id);
      if (userIds.length === 0)
        return [] as {
          id: string;
          name: string;
          image: string | null;
          isFriend: boolean;
          hasPendingRequest: boolean;
        }[];

      const [friendships, requests] = await Promise.all([
        ctx.db
          .select()
          .from(Friendship)
          .where(
            or(
              and(
                eq(Friendship.userIdA, me),
                inArray(Friendship.userIdB, userIds),
              ),
              and(
                eq(Friendship.userIdB, me),
                inArray(Friendship.userIdA, userIds),
              ),
            ),
          ),

        ctx.db
          .select()
          .from(FriendRequest)
          .where(
            or(
              and(
                eq(FriendRequest.fromUserId, me),
                inArray(FriendRequest.toUserId, userIds),
              ),
              and(
                eq(FriendRequest.toUserId, me),
                inArray(FriendRequest.fromUserId, userIds),
              ),
            ),
          ),
      ]);

      return users.map((u) => {
        const isFriend = friendships.some(
          (f) =>
            (f.userIdA === me && f.userIdB === u.id) ||
            (f.userIdB === me && f.userIdA === u.id),
        );
        const hasPendingRequest = requests.some(
          (r) =>
            (r.fromUserId === me &&
              r.toUserId === u.id &&
              r.status === FRIEND_REQUEST_STATUS.PENDING) ||
            (r.toUserId === me &&
              r.fromUserId === u.id &&
              r.status === FRIEND_REQUEST_STATUS.PENDING),
        );
        return {
          id: u.id,
          name: u.name,
          image: u.image ?? null,
          isFriend,
          hasPendingRequest,
        };
      });
    }),

  // `deviceId` (native clients) leaves out a friend's last whisp that device
  // cannot open yet, as `messages.inbox` does.
  list: protectedProcedure
    .input(
      z
        .object({ deviceId: z.uuid(), referencesOnly: z.boolean().optional() })
        .optional(),
    )
    .query(async ({ ctx, input }) => {
      const me = ctx.session.user.id;
      const rows = await ctx.db
        .select({ friendship: Friendship, totals: FriendTotals })
        .from(Friendship)
        .leftJoin(FriendTotals, eq(FriendTotals.friendshipId, Friendship.id))
        .where(
          and(
            or(eq(Friendship.userIdA, me), eq(Friendship.userIdB, me)),
            Blocking.allowed(Friendship.userIdA, Friendship.userIdB),
          ),
        );

      const friendIds = rows.map(({ friendship: r }) =>
        r.userIdA === me ? r.userIdB : r.userIdA,
      );

      if (friendIds.length === 0) return [];

      const now = new Date();

      const friendshipMap = new Map(
        rows.map(({ friendship: r, totals }) => {
          const isUserA = r.userIdA === me;
          const friendId = isUserA ? r.userIdB : r.userIdA;
          const myLastActivity = isUserA
            ? r.lastActivityTimestampA
            : r.lastActivityTimestampB;
          const partnerLastActivity = isUserA
            ? r.lastActivityTimestampB
            : r.lastActivityTimestampA;
          const streakState = deriveDisplayedStreakState({
            currentStreak: r.currentStreak,
            streakUpdatedAt: r.streakUpdatedAt,
            myLastActivity,
            partnerLastActivity,
            now,
          });

          return [
            friendId,
            {
              friendshipId: r.id,
              friendsSince: r.createdAt,
              sent: (isUserA ? totals?.sentA : totals?.sentB) ?? 0,
              received: (isUserA ? totals?.sentB : totals?.sentA) ?? 0,
              bestStreak: totals?.bestStreak ?? 0,
              streak: streakState.streak,
              shouldShowStreak: streakState.shouldShowStreak,
              bothSentToday: streakState.bothSentToday,
              isStreakAtRisk: streakState.isStreakAtRisk,
              streakDayEndsAt: streakState.streakDayEndsAt,
              myLastActivity,
              partnerLastActivity,
            },
          ];
        }),
      );

      const friendIdsWhereSentLast = friendIds.filter((fid) => {
        const info = friendshipMap.get(fid);
        if (!info?.myLastActivity) return false;
        return (
          !info.partnerLastActivity ||
          info.myLastActivity > info.partnerLastActivity
        );
      });

      const friendIdsWhereReceivedLast = friendIds.filter(
        (fid) => !friendIdsWhereSentLast.includes(fid),
      );

      const [
        friends,
        lastSentMessageMap,
        lastReceivedMessageMap,
        encryptionDevices,
        receipts,
      ] = await Promise.all([
        getFriendsWithDiscordIds(ctx.db, friendIds),
        getLastSentMessages(ctx.db, me, friendIdsWhereSentLast),
        getLastReceivedMessages(ctx.db, me, friendIdsWhereReceivedLast),
        ctx.db
          .selectDistinct({ userId: MlsDevice.userId })
          .from(MlsDevice)
          .where(
            and(
              inArray(MlsDevice.userId, friendIds),
              isNull(MlsDevice.revokedAt),
            ),
          ),
        input?.deviceId
          ? receiptEnvelopes(
              ctx.db,
              me,
              input.deviceId,
              { friendships: rows.map((row) => row.friendship.id) },
              now,
              input.referencesOnly,
            )
          : [],
      ]);
      const latestByFriendship = new Map(
        receipts.map(({ friendshipId, ...receipt }) => [friendshipId, receipt]),
      );
      // Independent reads, so they overlap.
      const [sentDelivery, hidden] = await Promise.all([
        // The last whisp I sent each friend, when none of their devices can
        // open it yet (native clients show it as still sending, or not
        // delivered).
        MlsReadability.sent(
          ctx.db,
          me,
          new Map(
            friendIdsWhereSentLast.flatMap((friendId) => {
              const last = lastSentMessageMap.get(friendId);
              return last?.messageId && !last.opened
                ? [[friendId, last.messageId] as const]
                : [];
            }),
          ),
        ),
        input?.deviceId
          ? MlsReadability.hiddenReceived(
              ctx.db,
              me,
              input.deviceId,
              new Map(
                [...lastReceivedMessageMap].map(
                  ([friendId, last]) => [friendId, last.messageId] as const,
                ),
              ),
            )
          : new Set<string>(),
      ]);
      // Friends on app versions without encryption have no active device, so
      // they cannot receive whisps until they update. The picker labels them.
      const encryptionReady = new Set(encryptionDevices.map((d) => d.userId));

      return friends.map((u) => {
        const streakInfo = friendshipMap.get(u.id);
        const latest =
          streakInfo && !hidden.has(u.id)
            ? latestByFriendship.get(streakInfo.friendshipId)
            : undefined;
        const lastSent = lastSentMessageMap.get(u.id);
        const lastReceived = hidden.has(u.id)
          ? undefined
          : lastReceivedMessageMap.get(u.id);
        const lastMessage = friendIdsWhereSentLast.includes(u.id)
          ? lastSent
          : (lastReceived ?? null);

        return {
          id: u.id,
          name: u.name,
          image: u.image ?? null,
          discordId: u.discordId ?? null,
          discordProfile: u.discordProfile,
          friendsSince: streakInfo?.friendsSince,
          sent: streakInfo?.sent ?? 0,
          received: streakInfo?.received ?? 0,
          bestStreak: streakInfo?.bestStreak ?? 0,
          streak: streakInfo?.streak ?? 0,
          shouldShowStreak: streakInfo?.shouldShowStreak ?? false,
          bothSentToday: streakInfo?.bothSentToday ?? false,
          isStreakAtRisk: streakInfo?.isStreakAtRisk ?? false,
          streakDayEndsAt: streakInfo?.streakDayEndsAt ?? null,
          lastActivityTimestamp: streakInfo?.myLastActivity ?? null,
          partnerLastActivityTimestamp: hidden.has(u.id)
            ? null
            : (streakInfo?.partnerLastActivity ?? null),
          lastSentOpened: lastSent?.opened ?? null,
          lastSentReplayed: lastSent?.replayed ?? null,
          lastReceivedReplayed: lastReceived?.replayed ?? null,
          lastSentDelivery: sentDelivery.get(u.id) ?? null,
          ...(latest &&
          latest.sentByMe === friendIdsWhereSentLast.includes(u.id)
            ? { lastReceipt: latest }
            : {}),
          lastMimeType: lastMessage?.mimeType ?? null,
          lastMessageId: lastMessage?.messageId ?? null,
          encryptionReady: encryptionReady.has(u.id),
        };
      });
    }),

  incomingRequests: protectedProcedure.query(async ({ ctx }) => {
    const me = ctx.session.user.id;
    return ctx.db
      .select({
        requestId: FriendRequest.id,
        fromUser: { id: User.id, name: User.name },
      })
      .from(FriendRequest)
      .innerJoin(User, eq(User.id, FriendRequest.fromUserId))
      .where(
        and(
          eq(FriendRequest.toUserId, me),
          eq(FriendRequest.status, FRIEND_REQUEST_STATUS.PENDING),
          Blocking.allowed(me, FriendRequest.fromUserId),
        ),
      );
  }),

  sendRequest: sharingProcedure
    .input(z.object({ toUserId: z.string().min(1) }))
    .mutation(async ({ ctx, input }) => {
      const result = await ctx.db.transaction((tx) =>
        FriendRequests.send(tx, ctx.session.user.id, input.toUserId),
      );
      if (result.status === "unavailable")
        throw new TRPCError({
          code: "FORBIDDEN",
          message: "This account is unavailable for friend requests.",
        });
      if (result.status === "requested") {
        // Keep notification delivery alive after the serverless response ends.
        const notify = async () => {
          await notifyFriendRequest(
            ctx.db,
            input.toUserId,
            ctx.session.user.name,
            result.requestId,
          );
        };
        if (ctx.afterResponse) ctx.afterResponse(notify);
        else await notify();
      }
      return { ok: true };
    }),

  acceptRequest: sharingProcedure
    .input(z.object({ requestId: z.string().min(1) }))
    .mutation(async ({ ctx, input }) => {
      const result = await ctx.db.transaction((tx) =>
        FriendRequests.accept(tx, ctx.session.user.id, input.requestId),
      );
      if (result.status === "unavailable")
        throw new TRPCError({
          code: "FORBIDDEN",
          message: "This friend request is no longer available.",
        });
      // Keep notification delivery alive after the serverless response ends.
      const notify = async () => {
        await notifyFriendAccept(
          ctx.db,
          result.senderId,
          ctx.session.user.name,
          ctx.session.user.id,
        );
      };
      if (ctx.afterResponse) ctx.afterResponse(notify);
      else await notify();
      return { ok: true };
    }),

  declineRequest: protectedProcedure
    .input(z.object({ requestId: z.string().min(1) }))
    .mutation(async ({ ctx, input }) => {
      const me = ctx.session.user.id;
      const request = (
        await ctx.db
          .select()
          .from(FriendRequest)
          .where(eq(FriendRequest.id, input.requestId))
      )[0];
      if (
        request?.toUserId !== me ||
        request.status !== FRIEND_REQUEST_STATUS.PENDING
      )
        return { ok: false };

      await ctx.db
        .delete(FriendRequest)
        .where(eq(FriendRequest.id, input.requestId));

      return { ok: true };
    }),

  removeFriend: protectedProcedure
    .input(z.object({ friendId: z.string().min(1) }))
    .mutation(async ({ ctx, input }) => {
      const me = ctx.session.user.id;
      if (me === input.friendId) return { ok: false };

      // Delete the friendship (handles both userIdA and userIdB cases)
      // A request left over from before the friendship could restore it.
      await ctx.db.batch([
        ctx.db
          .delete(Friendship)
          .where(
            or(
              and(
                eq(Friendship.userIdA, me),
                eq(Friendship.userIdB, input.friendId),
              ),
              and(
                eq(Friendship.userIdB, me),
                eq(Friendship.userIdA, input.friendId),
              ),
            ),
          ),
        ctx.db
          .delete(FriendRequest)
          .where(FriendRequests.between(me, input.friendId)),
      ]);

      return { ok: true };
    }),
} satisfies TRPCRouterRecord;
