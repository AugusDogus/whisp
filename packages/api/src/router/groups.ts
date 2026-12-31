import type { GroupMemberAvatar } from "../services/member";
import type { TRPCRouterRecord } from "@trpc/server";

import { TRPCError } from "@trpc/server";
import { z } from "zod/v4";

import { and, eq, inArray, isNull, sql } from "@acme/db";
import {
  FileDeletion,
  Group,
  GroupMember,
  ListVersion,
  Message,
  MessageDelivery,
} from "@acme/db/schema";

import { Blocking } from "../services/blocking";
import { ContentAccess } from "../services/content-access";
import { FileDeletions } from "../services/file-deletions";
import { getFriendIds } from "../services/friendship";
import { GroupMetadata } from "../services/group-metadata";
import {
  getGroupMemberAvatars,
  getGroupMembersWithDiscordIds,
} from "../services/member";
import { MlsReadability } from "../services/mls-readability";
import { protectedProcedure, sharingProcedure } from "../trpc";

export const groupsRouter = {
  create: sharingProcedure
    .input(
      z.object({
        name: z.string().min(1).max(64),
        memberIds: z.array(z.string().min(1)),
      }),
    )
    .mutation(async ({ ctx, input }) =>
      ctx.db.transaction(async (tx) => {
        const me = ctx.session.user.id;
        if ((await ContentAccess.status(tx, me)).status !== "allowed")
          throw new TRPCError({
            code: "FORBIDDEN",
            message: "Sharing is unavailable for this account.",
          });

        const friendIds = await getFriendIds(tx, me);
        const friendSet = new Set(friendIds);

        for (const mid of input.memberIds) {
          if (mid === me) continue;
          if (!friendSet.has(mid)) {
            throw new TRPCError({
              code: "BAD_REQUEST",
              message: `User ${mid} is not a friend`,
            });
          }
        }

        const allMemberIds = [...new Set([me, ...input.memberIds])];

        const [group] = await tx
          .insert(Group)
          .values({
            name: input.name.trim(),
            createdById: me,
          })
          .returning();

        if (!group)
          throw new TRPCError({
            code: "INTERNAL_SERVER_ERROR",
            message: "Failed to create group",
          });

        await tx.insert(GroupMember).values(
          allMemberIds.map((userId) => ({
            groupId: group.id,
            userId,
          })),
        );

        return { groupId: group.id };
      }),
    ),

  // `deviceId` (native clients) leaves whisps that device cannot open yet
  // out of the unread counts, like `messages.inbox`.
  list: protectedProcedure
    .input(z.object({ deviceId: z.uuid() }).optional())
    .query(async ({ ctx, input }) => {
      const me = ctx.session.user.id;

      const memberships = await ctx.db
        .select()
        .from(GroupMember)
        .where(eq(GroupMember.userId, me));

      const groupIds = memberships.map((m) => m.groupId);
      if (groupIds.length === 0) {
        return [] as {
          id: string;
          name: string;
          memberCount: number;
          memberAvatars: GroupMemberAvatar[];
          lastMessageAt: Date | null;
          lastSentByMe: boolean;
          unreadCount: number;
        }[];
      }

      const latestGroupMessages = ctx.db
        .select({
          groupId: Message.groupId,
          senderId: Message.senderId,
          createdAt: Message.createdAt,
          rank: sql<number>`row_number() over (partition by ${Message.groupId} order by ${Message.createdAt} desc, ${Message.id} desc)`.as(
            "rank",
          ),
        })
        .from(Message)
        .where(
          and(
            inArray(Message.groupId, groupIds),
            isNull(Message.deletedAt),
            Blocking.allowed(me, Message.senderId),
            ContentAccess.notSuspended(Message.senderId),
          ),
        )
        .as("latest_group_message");
      const [groups, groupToMembers, unreadDeliveries, lastMessages] =
        await Promise.all([
          ctx.db.select().from(Group).where(inArray(Group.id, groupIds)),
          getGroupMemberAvatars(ctx.db, groupIds),
          ctx.db
            .select({
              groupId: MessageDelivery.groupId,
              messageId: MessageDelivery.messageId,
              senderId: Message.senderId,
            })
            .from(MessageDelivery)
            .innerJoin(Message, eq(Message.id, MessageDelivery.messageId))
            .where(
              and(
                eq(MessageDelivery.recipientId, me),
                isNull(MessageDelivery.readAt),
                inArray(MessageDelivery.groupId, groupIds),
                Blocking.allowed(me, Message.senderId),
                ContentAccess.notSuspended(Message.senderId),
              ),
            ),
          // Only the newest visible whisp per group leaves the database.
          ctx.db
            .select({
              groupId: latestGroupMessages.groupId,
              senderId: latestGroupMessages.senderId,
              createdAt: latestGroupMessages.createdAt,
            })
            .from(latestGroupMessages)
            .where(eq(latestGroupMessages.rank, 1)),
        ]);
      const hidden = input?.deviceId
        ? await MlsReadability.unreadable(
            ctx.db,
            me,
            input.deviceId,
            unreadDeliveries,
          )
        : new Set<string>();
      const groupToUnread = new Map<string, number>();
      for (const d of unreadDeliveries.filter(
        (u) => !hidden.has(u.messageId),
      )) {
        if (d.groupId) {
          groupToUnread.set(d.groupId, (groupToUnread.get(d.groupId) ?? 0) + 1);
        }
      }

      // The newest whisp per group: its time and whether it is mine, so the
      // row reads "Sent" or "Received" at that time.
      const groupToLast = new Map<string, { at: Date; sentByMe: boolean }>();
      for (const m of lastMessages) {
        if (m.groupId)
          groupToLast.set(m.groupId, {
            at: m.createdAt,
            sentByMe: m.senderId === me,
          });
      }

      return groups.map((g) => {
        const members = groupToMembers.get(g.id) ?? [];
        const memberAvatars = members.slice(0, 4);

        return {
          id: g.id,
          name: g.name,
          memberCount: members.length,
          memberAvatars,
          lastMessageAt: groupToLast.get(g.id)?.at ?? null,
          lastSentByMe: groupToLast.get(g.id)?.sentByMe ?? false,
          unreadCount: groupToUnread.get(g.id) ?? 0,
        };
      });
    }),

  get: protectedProcedure
    .input(z.object({ groupId: z.string().min(1) }))
    .query(async ({ ctx, input }) => {
      const me = ctx.session.user.id;

      const membership = (
        await ctx.db
          .select()
          .from(GroupMember)
          .where(
            and(
              eq(GroupMember.groupId, input.groupId),
              eq(GroupMember.userId, me),
            ),
          )
      )[0];

      if (!membership) return null;

      const group = (
        await ctx.db.select().from(Group).where(eq(Group.id, input.groupId))
      )[0];
      if (!group) return null;

      const members = await getGroupMembersWithDiscordIds(
        ctx.db,
        input.groupId,
      );

      return {
        id: group.id,
        name: group.name,
        createdById: group.createdById,
        members: members.map((m) => ({
          id: m.id,
          name: m.name,
          image: m.image ?? null,
          discordId: m.discordId ?? null,
        })),
      };
    }),

  addMembers: sharingProcedure
    .input(
      z.object({
        groupId: z.string().min(1),
        userIds: z.array(z.string().min(1)),
      }),
    )
    .mutation(async ({ ctx, input }) =>
      ctx.db.transaction(async (tx) => {
        const me = ctx.session.user.id;
        if ((await ContentAccess.status(tx, me)).status !== "allowed")
          throw new TRPCError({
            code: "FORBIDDEN",
            message: "Sharing is unavailable for this account.",
          });

        const membership = (
          await tx
            .select()
            .from(GroupMember)
            .where(
              and(
                eq(GroupMember.groupId, input.groupId),
                eq(GroupMember.userId, me),
              ),
            )
        )[0];
        if (!membership)
          throw new TRPCError({
            code: "FORBIDDEN",
            message: "Not a member of this group",
          });

        const friendIds = await getFriendIds(tx, me);
        const friendSet = new Set(friendIds);

        const existing = await tx
          .select({ userId: GroupMember.userId })
          .from(GroupMember)
          .where(eq(GroupMember.groupId, input.groupId));
        const existingSet = new Set(existing.map((e) => e.userId));

        const toAdd: string[] = [];
        for (const uid of input.userIds) {
          if (uid === me) continue;
          if (!friendSet.has(uid))
            throw new TRPCError({
              code: "BAD_REQUEST",
              message: `User ${uid} is not a friend`,
            });
          if (!existingSet.has(uid)) toAdd.push(uid);
        }

        if (toAdd.length > 0) {
          // The existing members' rows change too. Count that once here: the
          // insert's trigger runs per new member and covers only that member.
          await tx
            .update(ListVersion)
            .set({ version: sql`${ListVersion.version} + 1` })
            .where(
              inArray(
                ListVersion.userId,
                tx
                  .select({ userId: GroupMember.userId })
                  .from(GroupMember)
                  .where(eq(GroupMember.groupId, input.groupId)),
              ),
            );
          await tx.insert(GroupMember).values(
            toAdd.map((userId) => ({
              groupId: input.groupId,
              userId,
            })),
          );
        }

        return { ok: true };
      }),
    ),

  leave: protectedProcedure
    .input(z.object({ groupId: z.string().min(1) }))
    .mutation(async ({ ctx, input }) => {
      const me = ctx.session.user.id;

      await ctx.db.transaction(async (tx) => {
        await tx
          .delete(GroupMember)
          .where(
            and(
              eq(GroupMember.groupId, input.groupId),
              eq(GroupMember.userId, me),
            ),
          );

        // Drop unread deliveries for the leaving member so rejoining later
        // never leaves permanently unopenable pre-leave whisps, and so their
        // departure does not pin already-opened group media in storage.
        const droppedDeliveries = await tx
          .delete(MessageDelivery)
          .where(
            and(
              eq(MessageDelivery.groupId, input.groupId),
              eq(MessageDelivery.recipientId, me),
              isNull(MessageDelivery.readAt),
            ),
          )
          .returning({ messageId: MessageDelivery.messageId });

        const remaining = await tx
          .select()
          .from(GroupMember)
          .where(eq(GroupMember.groupId, input.groupId));
        if (remaining.length > 0) {
          const affectedIds = [
            ...new Set(droppedDeliveries.map((d) => d.messageId)),
          ];
          if (affectedIds.length > 0) {
            const stillUnread = await tx
              .select({ messageId: MessageDelivery.messageId })
              .from(MessageDelivery)
              .where(
                and(
                  inArray(MessageDelivery.messageId, affectedIds),
                  isNull(MessageDelivery.readAt),
                ),
              );
            const unreadSet = new Set(stillUnread.map((r) => r.messageId));
            const fullyReadIds = affectedIds.filter((id) => !unreadSet.has(id));
            if (fullyReadIds.length > 0) {
              const messages = await tx
                .select({
                  id: Message.id,
                  fileKey: Message.fileKey,
                  fileUrl: Message.fileUrl,
                })
                .from(Message)
                .where(
                  and(
                    inArray(Message.id, fullyReadIds),
                    isNull(Message.deletedAt),
                  ),
                );
              const keys = [
                ...new Set(
                  messages
                    .map(FileDeletions.keyOf)
                    .filter((key) => key !== undefined),
                ),
              ];
              if (keys.length > 0) {
                await tx
                  .insert(FileDeletion)
                  .values(keys.map((fileKey) => ({ fileKey })))
                  .onConflictDoNothing();
              }
              await tx
                .update(Message)
                .set({ deletedAt: new Date() })
                .where(
                  and(
                    inArray(Message.id, fullyReadIds),
                    isNull(Message.deletedAt),
                  ),
                );
            }
          }
          return;
        }

        // Deleting the group cascades to its messages. Queue each file before
        // deleting the row that holds its key.
        const files = await tx
          .select({ fileKey: Message.fileKey, fileUrl: Message.fileUrl })
          .from(Message)
          .where(eq(Message.groupId, input.groupId));
        const keys = [
          ...new Set(
            files.map(FileDeletions.keyOf).filter((key) => key !== undefined),
          ),
        ];
        if (keys.length > 0)
          await tx
            .insert(FileDeletion)
            .values(keys.map((fileKey) => ({ fileKey })))
            .onConflictDoNothing();
        await tx.delete(Group).where(eq(Group.id, input.groupId));
      });

      return { ok: true };
    }),

  rename: sharingProcedure
    .input(
      z.object({
        groupId: z.string().min(1),
        name: z.string().trim().min(1).max(64),
      }),
    )
    .mutation(async ({ ctx, input }) => {
      const result = await GroupMetadata.rename(
        ctx.db,
        ctx.session.user.id,
        input,
      );
      if (result.status !== "renamed")
        throw new TRPCError({
          code: "FORBIDDEN",
          message:
            "This group cannot be renamed with your current account permissions or contact settings. The existing name is unchanged.",
        });
      return { ok: true };
    }),

  // `deviceId` leaves out whisps that device cannot open yet, as in the inbox.
  inbox: protectedProcedure
    .input(
      z.object({
        groupId: z.string().min(1),
        deviceId: z.uuid().optional(),
      }),
    )
    .query(async ({ ctx, input }) => {
      const me = ctx.session.user.id;

      const membership = (
        await ctx.db
          .select()
          .from(GroupMember)
          .where(
            and(
              eq(GroupMember.groupId, input.groupId),
              eq(GroupMember.userId, me),
            ),
          )
      )[0];
      if (!membership)
        return [] as {
          deliveryId: string;
          messageId: string;
          senderId: string;
          fileUrl: string;
          mimeType?: string;
          thumbhash?: string;
          createdAt: Date;
        }[];

      const unread = await ctx.db
        .select({
          deliveryId: MessageDelivery.id,
          messageId: Message.id,
          senderId: Message.senderId,
          fileUrl: Message.fileUrl,
          mimeType: Message.mimeType,
          thumbhash: Message.thumbhash,
          createdAt: Message.createdAt,
        })
        .from(MessageDelivery)
        .innerJoin(Message, eq(Message.id, MessageDelivery.messageId))
        .where(
          and(
            eq(MessageDelivery.recipientId, me),
            eq(MessageDelivery.groupId, input.groupId),
            isNull(MessageDelivery.readAt),
            Blocking.allowed(me, Message.senderId),
            ContentAccess.notSuspended(Message.senderId),
          ),
        );

      const hidden = input.deviceId
        ? await MlsReadability.unreadable(
            ctx.db,
            me,
            input.deviceId,
            unread.map((d) => ({ ...d, groupId: input.groupId })),
          )
        : new Set<string>();
      const deliveries = unread.filter((d) => !hidden.has(d.messageId));
      return deliveries.map((delivery) => ({
        ...delivery,
        mimeType: delivery.mimeType ?? undefined,
        thumbhash: delivery.thumbhash ?? undefined,
      }));
    }),
} satisfies TRPCRouterRecord;
