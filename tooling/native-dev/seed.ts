import type { Client } from "@libsql/client";

import { and, eq } from "drizzle-orm";
import { drizzle } from "drizzle-orm/libsql";
// Creates local users with Better Auth sessions directly in the dev database,
// optionally makes pairs friends, and returns the signed session cookie values
// that `WhispCore.signInWithDevSession` accepts.
import { createHmac, randomBytes, randomUUID } from "node:crypto";

import {
  ContentPolicyAcceptance,
  Friendship,
  session,
  user,
} from "@acme/db/schema";
import { CONTENT_POLICY_VERSION } from "@acme/validators";

export type SeedPlan = {
  names: string[];
  /** Pairs of names from `names`. */
  friends: [string, string][];
  acceptPolicy: boolean;
};

export type SeededUser = {
  id: string;
  name: string;
  discordUsername: string;
  email: string;
  /** Signed Better Auth session cookie value: `<token>.<base64 HMAC-SHA256>`. */
  sessionToken: string;
};

const SESSION_LIFETIME_MS = 400 * 24 * 60 * 60 * 1000;
const TOKEN_ALPHABET =
  "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

/** Better Auth signs its session cookie as better-call's `signCookieValue` does. */
export const signSessionToken = (token: string, secret: string) =>
  `${token}.${createHmac("sha256", secret).update(token).digest("base64")}`;

const randomToken = () =>
  Array.from(
    randomBytes(32),
    (byte) => TOKEN_ALPHABET[byte % TOKEN_ALPHABET.length],
  ).join("");

export const slugOf = (name: string) => {
  const slug = name
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-|-$/g, "");
  if (!slug)
    throw new Error(
      `User name "${name}" has no letters or digits. Use names such as alice or bob-2.`,
    );
  return slug;
};

export function parsePlan(args: string[]): SeedPlan {
  const value = (flag: string) => {
    const index = args.indexOf(flag);
    if (index < 0) return undefined;
    const next = args[index + 1];
    if (next === undefined || next.startsWith("--"))
      throw new Error(
        `${flag} needs a value. See tooling/native-dev/README.md.`,
      );
    return next;
  };
  const known = new Set([
    "--users",
    "--count",
    "--friends",
    "--all-friends",
    "--no-friends",
    "--no-policy",
  ]);
  for (const [index, arg] of args.entries())
    if (arg.startsWith("--") && !known.has(arg))
      throw new Error(
        `Unknown seed option ${arg}. Known options: ${[...known].join(", ")}.`,
      );
    else if (!arg.startsWith("--") && !known.has(args[index - 1] ?? ""))
      throw new Error(`Unexpected seed argument ${arg}.`);

  const usersFlag = value("--users");
  const countFlag = value("--count");
  if (usersFlag !== undefined && countFlag !== undefined)
    throw new Error("Use either --users or --count, not both.");
  let names: string[];
  if (countFlag !== undefined) {
    const count = Number(countFlag);
    if (!Number.isInteger(count) || count < 1 || count > 100)
      throw new Error(`--count ${countFlag} must be an integer from 1 to 100.`);
    names = Array.from({ length: count }, (_, index) => `user${index + 1}`);
  } else {
    names = (usersFlag ?? "alice,bob")
      .split(",")
      .map((name) => name.trim())
      .filter(Boolean);
  }
  const slugs = names.map(slugOf);
  if (new Set(slugs).size !== slugs.length)
    throw new Error(
      `User names must be unique after lowercasing: ${names.join(", ")}.`,
    );

  const friendsFlag = value("--friends");
  const exclusive = [
    friendsFlag !== undefined,
    args.includes("--all-friends"),
    args.includes("--no-friends"),
  ];
  if (exclusive.filter(Boolean).length > 1)
    throw new Error(
      "Use only one of --friends, --all-friends, and --no-friends.",
    );
  let friends: [string, string][];
  if (friendsFlag !== undefined) {
    friends = friendsFlag
      .split(",")
      .filter(Boolean)
      .map((pair) => {
        const [a, b, ...rest] = pair.split(":");
        if (!a || !b || rest.length > 0 || a === b)
          throw new Error(
            `Friend pair "${pair}" must look like alice:bob with two different names.`,
          );
        for (const name of [a, b])
          if (!names.includes(name))
            throw new Error(
              `Friend pair "${pair}" names ${name}, which is not in --users (${names.join(", ")}).`,
            );
        return [a, b];
      });
  } else if (args.includes("--no-friends")) {
    friends = [];
  } else {
    // Default and --all-friends: everyone is friends with everyone.
    friends = names.flatMap((a, index) =>
      names.slice(index + 1).map((b): [string, string] => [a, b]),
    );
  }
  return { names, friends, acceptPolicy: !args.includes("--no-policy") };
}

/** Idempotent per user name: an existing `<slug>@native-dev.invalid` user is
 * reused and receives a new session. Friendships are created once. */
export async function seed(
  client: Client,
  plan: SeedPlan,
  authSecret: string,
): Promise<SeededUser[]> {
  const db = drizzle({ client });
  const now = new Date();
  const seeded: SeededUser[] = [];
  for (const name of plan.names) {
    const slug = slugOf(name);
    const email = `${slug}@native-dev.invalid`;
    const [existing] = await db
      .select({ id: user.id })
      .from(user)
      .where(eq(user.email, email));
    const id = existing?.id ?? randomUUID();
    if (!existing)
      await db.insert(user).values({
        id,
        name,
        discordUsername: slug,
        email,
        emailVerified: true,
        image: null,
        createdAt: now,
        updatedAt: now,
      });
    if (plan.acceptPolicy)
      await db
        .insert(ContentPolicyAcceptance)
        .values({
          userId: id,
          version: CONTENT_POLICY_VERSION,
          acceptedAt: now,
        })
        .onConflictDoUpdate({
          target: ContentPolicyAcceptance.userId,
          set: { version: CONTENT_POLICY_VERSION, acceptedAt: now },
        });
    const token = randomToken();
    await db.insert(session).values({
      id: randomUUID(),
      token,
      userId: id,
      expiresAt: new Date(now.getTime() + SESSION_LIFETIME_MS),
      createdAt: now,
      updatedAt: now,
      ipAddress: null,
      userAgent: "whisp native-dev seed",
    });
    seeded.push({
      id,
      name,
      discordUsername: slug,
      email,
      sessionToken: signSessionToken(token, authSecret),
    });
  }

  const idOf = new Map(seeded.map((entry) => [entry.name, entry.id]));
  for (const [a, b] of plan.friends) {
    const first = idOf.get(a);
    const second = idOf.get(b);
    if (first === undefined || second === undefined)
      throw new Error(
        `Friend pair ${a}:${b} refers to a user that was not seeded.`,
      );
    // Stored as a lexicographically sorted pair, as FriendRequests.accept does.
    const [userIdA, userIdB] =
      first < second ? [first, second] : [second, first];
    const [found] = await db
      .select({ id: Friendship.id })
      .from(Friendship)
      .where(
        and(eq(Friendship.userIdA, userIdA), eq(Friendship.userIdB, userIdB)),
      );
    if (!found) await db.insert(Friendship).values({ userIdA, userIdB });
  }
  return seeded;
}
