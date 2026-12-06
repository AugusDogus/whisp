import { and, eq, inArray } from "@acme/db";
import type { db } from "@acme/db/client";
import { account as Account, GroupMember, user as User } from "@acme/db/schema";

import { DISCORD_PROVIDER_ID } from "../constants";
import { DiscordProfile } from "./discord-profile";

export interface GroupMemberAvatar {
  userId: string;
  name: string;
  image: string | null;
}

/**
 * Fetch group members with their name and image (for avatars and initials in
 * group lists). Returns a map of groupId -> members.
 */
export async function getGroupMemberAvatars(
  dbClient: typeof db,
  groupIds: string[],
): Promise<Map<string, GroupMemberAvatar[]>> {
  const result = new Map<string, GroupMemberAvatar[]>();
  if (groupIds.length === 0) return result;

  const allMembers = await dbClient
    .select({
      groupId: GroupMember.groupId,
      userId: GroupMember.userId,
      name: User.name,
      image: User.image,
    })
    .from(GroupMember)
    .innerJoin(User, eq(User.id, GroupMember.userId))
    .where(inArray(GroupMember.groupId, groupIds));

  for (const m of allMembers) {
    const existing = result.get(m.groupId) ?? [];
    existing.push({ userId: m.userId, name: m.name, image: m.image });
    result.set(m.groupId, existing);
  }

  return result;
}

/**
 * Fetch saved profiles with the list so opening a friend does not need another read.
 */
export async function getFriendsWithDiscordIds(
  dbClient: typeof db,
  friendIds: string[],
) {
  if (friendIds.length === 0) return [];

  const rows = await dbClient
    .select({
      id: User.id,
      profile: DiscordProfile.storedColumns,
      discordId: Account.accountId,
    })
    .from(User)
    .leftJoin(
      Account,
      and(
        eq(Account.userId, User.id),
        eq(Account.providerId, DISCORD_PROVIDER_ID),
      ),
    )
    .where(inArray(User.id, friendIds));

  return rows.map((row) => ({
    id: row.id,
    name: row.profile.name,
    image: row.profile.image,
    discordId: row.discordId,
    discordProfile: DiscordProfile.fromStored(row.profile),
  }));
}

/**
 * Fetch group members with full details including Discord IDs.
 * Used by groups.get to display member list.
 */
export async function getGroupMembersWithDiscordIds(
  dbClient: typeof db,
  groupId: string,
): Promise<
  { id: string; name: string; image: string | null; discordId: string | null }[]
> {
  return dbClient
    .select({
      id: User.id,
      name: User.name,
      image: User.image,
      discordId: Account.accountId,
    })
    .from(GroupMember)
    .innerJoin(User, eq(User.id, GroupMember.userId))
    .leftJoin(
      Account,
      and(
        eq(Account.userId, User.id),
        eq(Account.providerId, DISCORD_PROVIDER_ID),
      ),
    )
    .where(eq(GroupMember.groupId, groupId));
}
