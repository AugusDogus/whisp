import type {
  DiscordProfileDetails,
  DiscordProfileDetailsResult,
} from "./discord-user-api";

import { DiscordProfile as DiscordProfileData } from "@acme/auth/discord-profile";
import { and, eq, isNull, lte, or } from "@acme/db";
import type { db } from "@acme/db/client";
import { account, user as User } from "@acme/db/schema";

import { DISCORD_PROVIDER_ID } from "../constants";
import { reportFailure } from "../diagnostics";
import { checkIsFriend } from "./friendship";

const publicBadges = [
  { flag: 1 << 0, label: "Discord Staff" },
  { flag: 1 << 1, label: "Partnered Server Owner" },
  { flag: 1 << 2, label: "HypeSquad Events" },
  { flag: 1 << 3, label: "Bug Hunter Level 1" },
  { flag: 1 << 6, label: "HypeSquad Bravery" },
  { flag: 1 << 7, label: "HypeSquad Brilliance" },
  { flag: 1 << 8, label: "HypeSquad Balance" },
  { flag: 1 << 9, label: "Early Nitro Supporter" },
  { flag: 1 << 14, label: "Bug Hunter Level 2" },
  { flag: 1 << 16, label: "Verified Bot" },
  { flag: 1 << 17, label: "Early Verified Bot Developer" },
  { flag: 1 << 18, label: "Moderator Programs Alumni" },
  { flag: 1 << 22, label: "Active Developer" },
];

type ProfileResult =
  | { success: true; profile: SavedProfile; needsRefresh: boolean }
  | {
      success: false;
      code: "FORBIDDEN" | "NOT_FOUND" | "BAD_GATEWAY";
      error: string;
    };

const storedProfileColumns = {
  name: User.name,
  discordUsername: User.discordUsername,
  image: User.image,
  discordBannerUrl: User.discordBannerUrl,
  discordAccentColor: User.discordAccentColor,
  discordAvatarDecorationUrl: User.discordAvatarDecorationUrl,
  discordGuildTag: User.discordGuildTag,
  discordGuildBadgeUrl: User.discordGuildBadgeUrl,
  discordNameplateUrl: User.discordNameplateUrl,
  discordPublicFlags: User.discordPublicFlags,
  discordProfileSyncedAt: User.discordProfileSyncedAt,
  discordBadges: User.discordBadges,
  discordConnectedAccounts: User.discordConnectedAccounts,
  discordPronouns: User.discordPronouns,
  discordThemePrimaryColor: User.discordThemePrimaryColor,
  discordThemeAccentColor: User.discordThemeAccentColor,
  discordDetailsCheckedAt: User.discordDetailsCheckedAt,
};

type StoredProfile = Pick<
  typeof User.$inferSelect,
  keyof typeof storedProfileColumns
>;
type SavedProfile = ReturnType<typeof toSavedProfile>;

const hexColor = (value: number) => `#${value.toString(16).padStart(6, "0")}`;

function toSavedProfile(row: StoredProfile) {
  const publicLabels = publicBadges
    .filter(({ flag }) => ((row.discordPublicFlags ?? 0) & flag) !== 0)
    .map(({ label }) => label);
  return {
    name: row.name,
    username: row.discordUsername,
    avatarUrl: row.image,
    cosmetics:
      row.discordProfileSyncedAt === null
        ? null
        : {
            bannerUrl: row.discordBannerUrl,
            accentColor:
              row.discordAccentColor === null
                ? null
                : hexColor(row.discordAccentColor),
            decorationUrl: row.discordAvatarDecorationUrl,
            guildTag:
              row.discordGuildTag === null
                ? null
                : {
                    tag: row.discordGuildTag,
                    badgeUrl: row.discordGuildBadgeUrl,
                  },
            nameplateUrl: row.discordNameplateUrl,
            // Released apps draw these labels with bundled artwork.
            badges: publicLabels,
            // The full list, or the public badges until it has been read.
            profileBadges:
              row.discordBadges?.map(({ label, icon }) => ({
                label,
                iconUrl: `https://cdn.discordapp.com/badge-icons/${icon}.png`,
              })) ?? publicLabels.map((label) => ({ label, iconUrl: null })),
            connectedAccounts: row.discordConnectedAccounts ?? [],
            pronouns: row.discordPronouns,
            themeColors:
              row.discordThemePrimaryColor === null ||
              row.discordThemeAccentColor === null
                ? null
                : {
                    primary: hexColor(row.discordThemePrimaryColor),
                    accent: hexColor(row.discordThemeAccentColor),
                  },
            lastSyncedAt: row.discordProfileSyncedAt.getTime(),
          },
  };
}

const REFRESH_INTERVAL_MS = 24 * 60 * 60 * 1000;
// Apps also force a refresh by themselves when an avatar fails to load. Space
// out the user account's requests so those cannot get it rate limited.
const FORCED_DETAILS_INTERVAL_MS = 10 * 60 * 1000;

const olderThan = (time: Date | null, interval: number) =>
  time === null || Date.now() - time.getTime() >= interval;

function fromStored(row: StoredProfile) {
  return {
    profile: toSavedProfile(row),
    // Signing in syncs the cosmetics but not the details.
    needsRefresh:
      olderThan(row.discordProfileSyncedAt, REFRESH_INTERVAL_MS) ||
      olderThan(row.discordDetailsCheckedAt, REFRESH_INTERVAL_MS),
  };
}

const noDetails: DiscordProfileDetails = {
  badges: null,
  connectedAccounts: null,
  pronouns: null,
  themeColors: null,
};

/** The details to save, or null to keep the saved ones after a failure. */
function detailsToSave(
  result: DiscordProfileDetailsResult,
): DiscordProfileDetails | null {
  if (result.ok) return result.value;
  const { error } = result;
  switch (error.tag) {
    // Stop showing what Discord no longer shows us.
    case "NotVisible":
      return noDetails;
    case "Skipped":
      break;
    case "HttpError":
      reportFailure("discord.details", undefined, { status: error.status });
      break;
    case "UnexpectedResponse":
      reportFailure("discord.details");
      break;
    case "RequestFailed":
      reportFailure("discord.details", error.cause);
      break;
  }
  return null;
}

/**
 * Update the details when they are due. Claiming the check first means several
 * viewers, or a client repeating itself, cause one request between them.
 */
async function refreshDetails(
  dbClient: typeof db,
  userId: string,
  discordId: string,
  interval: number,
  fetchDetails:
    | ((discordId: string) => Promise<DiscordProfileDetailsResult>)
    | undefined,
) {
  const [claimed] = await dbClient
    .update(User)
    .set({ discordDetailsCheckedAt: new Date() })
    .where(
      and(
        eq(User.id, userId),
        or(
          isNull(User.discordDetailsCheckedAt),
          lte(User.discordDetailsCheckedAt, new Date(Date.now() - interval)),
        ),
      ),
    )
    .returning({ id: User.id });
  if (!claimed) return;

  // Without an account, saved details could never be corrected again.
  const details = fetchDetails
    ? detailsToSave(await fetchDetails(discordId))
    : noDetails;
  if (!details) return;
  await dbClient
    .update(User)
    .set({
      discordBadges: details.badges,
      discordConnectedAccounts: details.connectedAccounts,
      discordPronouns: details.pronouns,
      discordThemePrimaryColor: details.themeColors?.primary ?? null,
      discordThemeAccentColor: details.themeColors?.accent ?? null,
    })
    .where(eq(User.id, userId));
}

async function read(
  dbClient: typeof db,
  viewerId: string,
  userId: string,
): Promise<ProfileResult> {
  if (
    viewerId !== userId &&
    !(await checkIsFriend(dbClient, viewerId, userId))
  ) {
    return {
      success: false,
      code: "FORBIDDEN",
      error: "You can only view Discord details for yourself and your friends.",
    };
  }

  const [row] = await dbClient
    .select(storedProfileColumns)
    .from(User)
    .where(eq(User.id, userId))
    .limit(1);

  if (!row) {
    return {
      success: false,
      code: "NOT_FOUND",
      error: "This whisp profile no longer exists.",
    };
  }

  return {
    success: true,
    ...fromStored(row),
  };
}

async function refresh(
  dbClient: typeof db,
  viewerId: string,
  userId: string,
  fetchUser: (discordId: string) => Promise<unknown>,
  mode: "force" | "if-stale" = "force",
  fetchDetails?: (discordId: string) => Promise<DiscordProfileDetailsResult>,
): Promise<ProfileResult> {
  const saved = await read(dbClient, viewerId, userId);
  if (!saved.success) return saved;
  if (mode === "if-stale" && !saved.needsRefresh) return saved;

  const [linkedAccount] = await dbClient
    .select({
      discordId: account.accountId,
      revision: User.discordProfileRevision,
    })
    .from(account)
    .innerJoin(User, eq(User.id, account.userId))
    .where(
      and(
        eq(account.userId, userId),
        eq(account.providerId, DISCORD_PROVIDER_ID),
      ),
    )
    .limit(1);

  if (!linkedAccount) {
    return {
      success: false,
      code: "NOT_FOUND",
      error: "This profile has no linked Discord account.",
    };
  }

  let response: unknown;
  try {
    response = await fetchUser(linkedAccount.discordId);
  } catch {
    return {
      success: false,
      code: "BAD_GATEWAY",
      error:
        "Discord profile details could not be loaded. Your whisp profile is unchanged. Try again shortly.",
    };
  }

  const parsed = DiscordProfileData.parse(response);
  if (!parsed.success || parsed.data.id !== linkedAccount.discordId) {
    return {
      success: false,
      code: "BAD_GATEWAY",
      error:
        "Discord returned unexpected profile data. Your whisp profile is unchanged. Try again later.",
    };
  }
  const profile = parsed.data;

  await refreshDetails(
    dbClient,
    userId,
    linkedAccount.discordId,
    mode === "force" ? FORCED_DETAILS_INTERVAL_MS : REFRESH_INTERVAL_MS,
    fetchDetails,
  );

  // One write keeps the avatar and cosmetics from the same successful fetch together.
  const [updated] = await dbClient
    .update(User)
    .set({
      ...DiscordProfileData.toUserFields(profile),
      updatedAt: new Date(),
    })
    .where(
      and(
        eq(User.id, userId),
        linkedAccount.revision === null
          ? isNull(User.discordProfileRevision)
          : eq(User.discordProfileRevision, linkedAccount.revision),
      ),
    )
    .returning(storedProfileColumns);

  if (!updated) {
    // A newer refresh or sign-in won the write. Return its saved profile.
    return read(dbClient, viewerId, userId);
  }

  return { success: true, ...fromStored(updated) };
}

export const DiscordProfile = {
  storedColumns: storedProfileColumns,
  fromStored,
  parse: DiscordProfileData.parse,
  read,
  refresh,
} as const;
