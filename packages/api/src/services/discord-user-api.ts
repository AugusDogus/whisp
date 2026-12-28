/**
 * Discord's user API, called with a whisp-owned user account's token.
 *
 * Bots cannot read the full badge list, connected accounts, pronouns or
 * profile colors. Discord
 * does not document this route or support automating user accounts, so every
 * caller must keep working when it fails or the token is missing.
 */
import type { Redis } from "@upstash/redis";

import { Ratelimit } from "@upstash/ratelimit";
import { createHash } from "node:crypto";
import { z } from "zod/v4";

const DISCORD_API = "https://discord.com/api/v9";
const TIMEOUT_MS = 5_000;

// Unknown User and Missing Access. Other refusals are about our own account,
// such as Discord asking it to verify a phone number.
const notVisible = z.object({
  code: z.union([z.literal(10013), z.literal(50001)]),
});

const color = z.number().int().min(0).max(0xffffff);

// Discord leaves these out for private profiles.
const profileResponse = z.object({
  user: z.object({ id: z.string() }),
  badges: z
    .array(
      z.object({
        id: z.string().min(1),
        description: z.string().min(1),
        icon: z.string().regex(/^(a_)?[a-f0-9]{32}$/),
      }),
    )
    .nullish(),
  // Only the accounts the person shows on their profile.
  connected_accounts: z
    .array(
      z.object({
        type: z.string().min(1),
        id: z.string().min(1),
        name: z.string(),
        verified: z.boolean(),
      }),
    )
    .nullish(),
  user_profile: z
    .object({
      pronouns: z.string().nullish(),
      theme_colors: z.tuple([color, color]).nullish(),
    })
    .nullish(),
});

export type DiscordProfileDetails = {
  badges: { id: string; label: string; icon: string }[] | null;
  connectedAccounts:
    | { type: string; id: string; name: string; verified: boolean }[]
    | null;
  pronouns: string | null;
  themeColors: { primary: number; accent: number } | null;
};

export type DiscordUserApiError =
  /** The account shares no server or friendship with this person. */
  | { tag: "NotVisible" }
  | { tag: "HttpError"; status: number; retryAfterSeconds?: number }
  /** Not asked: the account is paused or at its request limit. */
  | { tag: "Skipped" }
  | { tag: "UnexpectedResponse" }
  | { tag: "RequestFailed"; cause: unknown };

export type DiscordProfileDetailsResult =
  | { ok: true; value: DiscordProfileDetails }
  | { ok: false; error: DiscordUserApiError };

async function getProfile(
  token: string,
  discordId: string,
): Promise<DiscordProfileDetailsResult> {
  let json: unknown;
  try {
    const response = await fetch(
      `${DISCORD_API}/users/${encodeURIComponent(discordId)}/profile?with_mutual_guilds=false`,
      {
        headers: { accept: "application/json", authorization: token },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      },
    );
    if (!response.ok) {
      const body: unknown = await response.json().catch(() => null);
      if (notVisible.safeParse(body).success) {
        return { ok: false, error: { tag: "NotVisible" } };
      }
      const retryAfter = Number(response.headers.get("retry-after"));
      return {
        ok: false,
        error: {
          tag: "HttpError",
          status: response.status,
          ...(retryAfter > 0
            ? { retryAfterSeconds: Math.ceil(retryAfter) }
            : {}),
        },
      };
    }
    json = await response.json();
  } catch (cause) {
    return { ok: false, error: { tag: "RequestFailed", cause } };
  }

  const parsed = profileResponse.safeParse(json);
  if (!parsed.success || parsed.data.user.id !== discordId) {
    return { ok: false, error: { tag: "UnexpectedResponse" } };
  }
  const { badges, user_profile: profile } = parsed.data;
  const theme = profile?.theme_colors;
  return {
    ok: true,
    value: {
      badges:
        badges?.map(({ id, description, icon }) => ({
          id,
          label: description,
          icon,
        })) ?? null,
      connectedAccounts: parsed.data.connected_accounts ?? null,
      pronouns: profile?.pronouns?.trim() || null,
      themeColors: theme ? { primary: theme[0], accent: theme[1] } : null,
    },
  };
}

/** Shared by every server, because they all use the one account. */
export type DiscordAccountGate = {
  /** Whether a request may be sent now. */
  enter: () => Promise<boolean>;
  pause: (seconds: number) => Promise<void>;
};

const HOUR = 60 * 60;

/** How long to leave the account alone. Refused credentials need a person. */
function pauseSeconds(error: DiscordUserApiError) {
  if (error.tag !== "HttpError") return null;
  if (error.status === 429) return error.retryAfterSeconds ?? HOUR;
  return error.status === 401 || error.status === 403 ? 24 * HOUR : null;
}

function redisGate(redis: Redis, token: string): DiscordAccountGate {
  // Replacing the token lifts the pause.
  const account = createHash("sha256").update(token).digest("hex").slice(0, 16);
  const pausedKey = `discord-user-api:paused:${account}`;
  const limiter = new Ratelimit({
    redis,
    limiter: Ratelimit.slidingWindow(20, "60 s"),
    prefix: "ratelimit:discord-user-api",
  });
  return {
    enter: async () =>
      (await redis.exists(pausedKey)) === 0 &&
      (await limiter.limit(account)).success,
    pause: async (seconds) => {
      await redis.set(pausedKey, 1, { ex: seconds });
    },
  };
}

/** `getProfile`, limited across all servers and paused when Discord objects. */
function limited(token: string, gate: DiscordAccountGate) {
  return async (discordId: string): Promise<DiscordProfileDetailsResult> => {
    try {
      if (!(await gate.enter())) {
        return { ok: false, error: { tag: "Skipped" } };
      }
      const result = await getProfile(token, discordId);
      const seconds = result.ok ? null : pauseSeconds(result.error);
      if (seconds !== null) await gate.pause(seconds);
      return result;
    } catch (cause) {
      return { ok: false, error: { tag: "RequestFailed", cause } };
    }
  };
}

export const DiscordUserApi = { getProfile, limited, redisGate } as const;
