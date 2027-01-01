import { createClient } from "@libsql/client";
import { initTRPC } from "@trpc/server";
import { afterAll, beforeEach, describe, expect, mock, test } from "bun:test";
import { drizzle } from "drizzle-orm/libsql";

import { eq, sql } from "@acme/db";
import * as schema from "@acme/db/schema";

import { createSafetyTestDatabase } from "../services/safety-test-fixture";

const client = createClient({ url: "file::memory:" });
let queries = 0;
const db = drizzle({ client, schema, logger: { logQuery: () => queries++ } });
const t = initTRPC
  .context<{ db: typeof db; session: { user: { id: string } } }>()
  .create();

mock.module("../trpc", () => ({
  protectedProcedure: t.procedure,
  sharingProcedure: t.procedure,
}));
const { friendsRouter } = await import("./friends");
const caller = t.router(friendsRouter).createCaller({
  db,
  session: { user: { id: "me" } },
});

await db.run(sql`CREATE TABLE user (
  id TEXT PRIMARY KEY, name TEXT NOT NULL, discordUsername TEXT, email TEXT,
  emailVerified INTEGER, image TEXT, createdAt INTEGER, updatedAt INTEGER,
  notifyOnMessages INTEGER, notifyOnFriendActivity INTEGER,
  allowReplays INTEGER NOT NULL DEFAULT 1
)`);
await client.executeMultiple(
  await Bun.file(
    new URL("../../../db/drizzle/0001_discord_cosmetics.sql", import.meta.url),
  ).text(),
);
await db.run(sql`CREATE TABLE friendship (
  id TEXT, userIdA TEXT, userIdB TEXT, createdAt INTEGER, currentStreak INTEGER,
  lastActivityTimestampA INTEGER, lastActivityTimestampB INTEGER, streakUpdatedAt INTEGER
)`);
await db.run(sql`CREATE TABLE friend_request (
  id TEXT, fromUserId TEXT, toUserId TEXT, status TEXT, createdAt INTEGER, updatedAt INTEGER
)`);
await client.executeMultiple(`
  CREATE TABLE friend_totals (friendshipId TEXT PRIMARY KEY, sentA INTEGER, sentB INTEGER, bestStreak INTEGER);
  CREATE TABLE friend_receipt (deliveryId TEXT PRIMARY KEY, friendshipId TEXT, fromA INTEGER, sentAt INTEGER, openedAt INTEGER, replayedAt INTEGER);
  CREATE TABLE account (id TEXT, userId TEXT, providerId TEXT, accountId TEXT);
  CREATE TABLE message (id TEXT, senderId TEXT, mimeType TEXT);
  CREATE TABLE mls_device (
    id TEXT, name TEXT, userId TEXT, signatureKey TEXT, createdAt INTEGER, revokedAt INTEGER
  );
  CREATE TABLE message_delivery (
    id TEXT, messageId TEXT, recipientId TEXT, groupId TEXT, readAt INTEGER, createdAt INTEGER
  );
`);

await client.executeMultiple(
  await Bun.file(
    new URL("../../../db/drizzle/0006_account_safety.sql", import.meta.url),
  ).text(),
);
await client.executeMultiple(
  "ALTER TABLE account_suspension ADD expiresAt INTEGER; ALTER TABLE account_suspension ADD enforcementId TEXT;",
);

beforeEach(async () => {
  await db.delete(schema.FriendRequest);
  await db.delete(schema.Friendship);
  await db.delete(schema.MlsDevice);
  await db.delete(schema.user);
  await db.run(sql`INSERT INTO user (id, name, discordUsername, image) VALUES
    ('me', 'Self Display', 'fixture_self', NULL),
    ('friend', 'Friend Display', 'fixture_friend', 'https://example.com/avatar.png'),
    ('unrelated', 'fixture_friend', 'another_username', NULL),
    ('legacy', 'legacy', NULL, NULL)`);
});

afterAll(() => {
  mock.restore();
  client.close();
});

describe("friend search by Discord username", () => {
  test("finds a username that differs from the display name", async () => {
    expect(await caller.searchUsers({ query: "fixture_friend" })).toEqual([
      {
        id: "friend",
        name: "Friend Display",
        image: "https://example.com/avatar.png",
        isFriend: false,
        hasPendingRequest: false,
      },
    ]);
  });

  test("ignores capitalization and surrounding whitespace", async () => {
    expect(
      (await caller.searchUsers({ query: "  FiXtUrE_FrIeNd  " })).map(
        (u) => u.id,
      ),
    ).toEqual(["friend"]);
  });

  test("does not match display names, partial names, or wildcards", async () => {
    for (const query of [
      "Friend Display",
      "fixture",
      "m",
      "%",
      "_",
      "fixture%",
      "*",
      "legacy",
    ])
      expect(await caller.searchUsers({ query })).toEqual([]);
  });

  test("rejects blank searches and excludes the signed-in user", async () => {
    for (const query of ["", " ", "\t\n"])
      await expect(caller.searchUsers({ query })).rejects.toMatchObject({
        code: "BAD_REQUEST",
      });
    expect(await caller.searchUsers({ query: "fixture_self" })).toEqual([]);
  });

  test("preserves friendship and pending-request status", async () => {
    await db.run(
      sql`INSERT INTO friendship (id, userIdA, userIdB) VALUES ('f', 'friend', 'me')`,
    );
    expect(await caller.searchUsers({ query: "fixture_friend" })).toMatchObject(
      [{ isFriend: true }],
    );
    await db.delete(schema.Friendship);
    await db.run(sql`INSERT INTO friend_request (id, fromUserId, toUserId, status)
      VALUES ('r', 'me', 'friend', 'pending')`);
    expect(await caller.searchUsers({ query: "fixture_friend" })).toMatchObject(
      [{ hasPendingRequest: true }],
    );
  });
});

test("the friend list includes saved cosmetics and freshness before opening a profile", async () => {
  await db.run(
    sql`INSERT INTO friendship (id, userIdA, userIdB) VALUES ('f', 'friend', 'me')`,
  );
  await db.run(sql`UPDATE user SET discordBannerUrl = 'https://example.com/banner.png',
    discordAccentColor = 16711680, discordProfileSyncedAt = ${Math.floor(Date.now() / 1000)}
    WHERE id = 'friend'`);
  const friends = await caller.list();
  expect(friends.map((friend) => friend.id)).toEqual(["friend"]);
  expect(friends[0]?.discordProfile).toMatchObject({
    needsRefresh: false,
    profile: {
      name: "Friend Display",
      username: "fixture_friend",
      avatarUrl: "https://example.com/avatar.png",
      cosmetics: {
        bannerUrl: "https://example.com/banner.png",
        accentColor: "#ff0000",
      },
    },
  });
  await db.run(
    sql`UPDATE user SET discordProfileSyncedAt = NULL WHERE id = 'friend'`,
  );
  expect((await caller.list())[0]?.discordProfile).toMatchObject({
    needsRefresh: true,
    profile: { cosmetics: null },
  });
});

test("the friend list marks only friends with an active encryption device as ready", async () => {
  await db.run(sql`INSERT INTO user (id, name) VALUES ('revoked', 'Revoked')`);
  await db.run(sql`INSERT INTO friendship (id, userIdA, userIdB) VALUES
    ('a', 'friend', 'me'), ('b', 'me', 'legacy'), ('c', 'me', 'revoked')`);
  await db.run(sql`INSERT INTO mls_device (id, userId, signatureKey, createdAt, revokedAt) VALUES
    ('d1', 'friend', 'key', 0, NULL), ('d2', 'revoked', 'key', 0, 1)`);
  const friends = await caller.list();
  expect(
    Object.fromEntries(friends.map((f) => [f.id, f.encryptionReady])),
  ).toEqual({ friend: true, legacy: false, revoked: false });
});

test("incoming requests include only pending senders for this account in one query", async () => {
  await db.run(sql`INSERT INTO friend_request (id, fromUserId, toUserId, status) VALUES
    ('incoming', 'friend', 'me', 'pending'),
    ('outgoing', 'me', 'friend', 'pending'),
    ('declined', 'unrelated', 'me', 'declined'),
    ('orphan', 'missing', 'me', 'pending')`);
  queries = 0;
  expect(await caller.incomingRequests()).toEqual([
    {
      requestId: "incoming",
      fromUser: { id: "friend", name: "Friend Display" },
    },
  ]);
  expect(queries).toBe(1);
});

describe("outgoing friend status", async () => {
  const database = await createSafetyTestDatabase();
  const friends = t.router(friendsRouter).createCaller({
    db: database,
    session: { user: { id: "bob" } },
  });
  const sent = new Date(Math.floor(Date.now() / 1000) * 1000);
  const old = new Date(sent.getTime() - 14 * 86400_000);
  beforeEach(async () => {
    await database
      .update(schema.Friendship)
      .set({ lastActivityTimestampB: sent })
      .where(eq(schema.Friendship.userIdB, "bob"));
    for (const [id, createdAt] of [
      ["older", old],
      ["newer", sent],
    ] as const) {
      await database.insert(schema.Message).values({
        id,
        senderId: "bob",
        createdAt,
        fileUrl: "private",
        mimeType: "image/jpeg",
      });
      await database.insert(schema.MessageDelivery).values({
        id,
        messageId: id,
        recipientId: "alice",
        createdAt,
      });
    }
  });

  test("profile totals reverse with the viewer and keep the record across a reset", async () => {
    const since = new Date("2025-04-02T00:00:00Z");
    for (const currentStreak of [8, 1]) {
      await database
        .update(schema.Friendship)
        .set({ createdAt: since, currentStreak })
        .where(eq(schema.Friendship.userIdB, "bob"));
    }
    expect(await friends.list()).toMatchObject([
      { friendsSince: since, sent: 2, received: 0, bestStreak: 8 },
    ]);
    const alice = t.router(friendsRouter).createCaller({
      db: database,
      session: { user: { id: "alice" } },
    });
    const rows = await alice.list();
    expect(rows.find((row) => row.id === "bob")).toMatchObject({
      friendsSince: since,
      sent: 0,
      received: 2,
      bestStreak: 8,
    });
    expect(rows.find((row) => row.id === "carol")).toMatchObject({
      sent: 0,
      received: 0,
      bestStreak: 0,
    });
  });

  test("an older unopened whisp cannot mask a newer open, even after media cleanup", async () => {
    const opened = new Date(sent.getTime() + 60_000);
    await database
      .update(schema.MessageDelivery)
      .set({ readAt: opened })
      .where(eq(schema.MessageDelivery.id, "newer"));
    expect(
      (await friends.history({ friendId: "alice" })).entries,
    ).toMatchObject([
      { id: "newer", openedAt: opened.getTime() },
      { id: "older", openedAt: null },
    ]);
    expect(
      await friends.list({
        deviceId: crypto.randomUUID(),
        referencesOnly: true,
      }),
    ).toMatchObject([
      {
        lastSentOpened: true,
        lastActivityTimestamp: sent,
        lastMessageId: "newer",
      },
    ]);
    await database
      .delete(schema.MessageDelivery)
      .where(eq(schema.MessageDelivery.id, "newer"));
    expect(await friends.list()).toMatchObject([
      {
        lastSentOpened: true,
        lastActivityTimestamp: sent,
        lastMessageId: null,
        lastMimeType: null,
      },
    ]);
  });

  test("opening the older whisp leaves the latest send unopened", async () => {
    await database
      .update(schema.MessageDelivery)
      .set({ readAt: sent })
      .where(eq(schema.MessageDelivery.id, "older"));
    expect(await friends.list()).toMatchObject([
      {
        lastSentOpened: false,
        lastSentReplayed: false,
        lastReceivedReplayed: null,
        lastActivityTimestamp: sent,
        lastMessageId: "newer",
      },
    ]);
  });

  test("friends list surfaces lastSentReplayed and lastReceivedReplayed", async () => {
    const opened = new Date(sent.getTime() + 10_000);
    const replayed = new Date(sent.getTime() + 20_000);
    await database
      .update(schema.MessageDelivery)
      .set({ readAt: opened })
      .where(eq(schema.MessageDelivery.id, "newer"));
    await database
      .update(schema.FriendReceipt)
      .set({ replayedAt: replayed })
      .where(eq(schema.FriendReceipt.deliveryId, "newer"));

    expect(await friends.list()).toMatchObject([
      {
        id: "alice",
        lastSentOpened: true,
        lastSentReplayed: true,
        lastReceivedReplayed: null,
      },
    ]);
    const alice = t.router(friendsRouter).createCaller({
      db: database,
      session: { user: { id: "alice" } },
    });
    expect((await alice.list()).find((row) => row.id === "bob")).toMatchObject({
      id: "bob",
      lastSentReplayed: null,
      lastReceivedReplayed: true,
    });
  });
});
