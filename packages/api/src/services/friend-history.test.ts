import { expect, test } from "bun:test";

import { eq } from "@acme/db";
import {
  FriendReceipt,
  Friendship,
  FriendTotals,
  Message,
  MessageDelivery,
  Group,
} from "@acme/db/schema";

import { Blocking } from "./blocking";
import { friendHistory, historyWindowMs } from "./friend-history";
import { MessageRetention } from "./message-retention";
import { createSafetyTestDatabase } from "./safety-test-fixture";

const db = await createSafetyTestDatabase();
const now = new Date(Math.floor(Date.now() / 1000) * 1000);
function history(me = "alice", friendId = "bob", cursor?: string | null) {
  return friendHistory(db, me, { friendId, cursor }, now);
}

async function send(
  id: string,
  senderId: string,
  recipientId: string,
  createdAt = now,
  groupId?: string,
) {
  await db
    .insert(Message)
    .values({ id, senderId, createdAt, groupId, fileUrl: "private" });
  await db
    .insert(MessageDelivery)
    .values({ id, messageId: id, recipientId, createdAt, groupId });
}

test("direct receipts reverse direction, exclude groups, and survive media cleanup", async () => {
  await send("one", "alice", "bob");
  await send("two", "bob", "alice");
  await send("three", "bob", "alice");
  await send("other", "alice", "carol");
  await db
    .insert(Group)
    .values({ id: "group", name: "group", createdById: "alice" });
  await send("group", "alice", "bob", now, "group");
  const opened = new Date(now.getTime() + 5000);
  await db
    .update(MessageDelivery)
    .set({ readAt: opened })
    .where(eq(MessageDelivery.id, "one"));
  await db
    .update(Message)
    .set({ deletedAt: opened })
    .where(eq(Message.id, "one"));
  await MessageRetention.purge(db, new Date(now.getTime() + 32 * 86400_000));
  const a = await history();
  expect(a).toMatchObject({ sent: 1, received: 2, nextCursor: null });
  expect(a.entries).toHaveLength(3);
  expect(a.entries.find((e) => e.id === "one")).toEqual({
    id: "one",
    sentAt: now.getTime(),
    sentByMe: true,
    openedAt: opened.getTime(),
    replayedAt: null,
  });
  const b = await history("bob", "alice");
  expect(b).toMatchObject({ sent: 2, received: 1 });
  expect(b.entries.find((e) => e.id === "one")?.sentByMe).toBe(false);
  expect(b.entries.find((e) => e.id === "two")?.openedAt).toBeNull();
});

test("90-day expiry hides and purges old receipts without losing counts", async () => {
  await send(
    "expired",
    "alice",
    "bob",
    new Date(now.getTime() - historyWindowMs - 1000),
  );
  await send("edge", "alice", "bob", new Date(now.getTime() - historyWindowMs));
  expect((await history()).entries.map((e) => e.id)).toEqual(["edge"]);
  await MessageRetention.purge(db, now);
  expect(await db.select().from(FriendReceipt)).toHaveLength(1);
  expect((await history()).sent).toBe(2);
});

test("history requires current friendship and a block erases both sides", async () => {
  await send("abc", "alice", "bob");
  await expect(history("carol", "bob")).rejects.toMatchObject({
    code: "NOT_FOUND",
  });
  await Blocking.block(db, "bob", "alice");
  await expect(history()).rejects.toMatchObject({ code: "NOT_FOUND" });
  expect(await db.select().from(FriendReceipt)).toHaveLength(0);
  expect(await db.select().from(FriendTotals)).toHaveLength(0);
});

test("a new friendship starts without the previous receipts or totals", async () => {
  await send("before", "alice", "bob");
  await db.delete(Friendship).where(eq(Friendship.userIdB, "bob"));
  await db.insert(Friendship).values({ userIdA: "bob", userIdB: "alice" });
  expect(await history()).toEqual({
    sent: 0,
    received: 0,
    entries: [],
    nextCursor: null,
  });
  await send("after", "alice", "bob");
  expect(await history()).toMatchObject({ sent: 1, received: 0 });
});

test("equal timestamps page without gaps or repeats", async () => {
  for (let i = 0; i < 53; i++) await send(String(i), "alice", "bob");
  const first = await history();
  const second = await history("alice", "bob", first.nextCursor);
  expect(first.entries).toHaveLength(50);
  expect(second.entries).toHaveLength(3);
  expect(second.nextCursor).toBeNull();
  expect(
    new Set([...first.entries, ...second.entries].map((e) => e.id)).size,
  ).toBe(53);
});

test("direction filters apply before paging and keep both friendship totals", async () => {
  await send("old", "bob", "alice", new Date(now.getTime() - 60000));
  for (let i = 0; i < 51; i++) await send(String(i), "alice", "bob");
  const incoming = await friendHistory(
    db,
    "alice",
    { friendId: "bob", filter: "received" },
    now,
  );
  expect(incoming).toMatchObject({ sent: 51, received: 1, nextCursor: null });
  expect(incoming.entries.map((e) => e.id)).toEqual(["old"]);
  const sent = await friendHistory(
    db,
    "bob",
    { friendId: "alice", filter: "sent" },
    now,
  );
  expect(sent.entries.map((e) => e.id)).toEqual(["old"]);
  const first = await friendHistory(
    db,
    "alice",
    { friendId: "bob", filter: "sent" },
    now,
  );
  const next = await friendHistory(
    db,
    "alice",
    { friendId: "bob", filter: "sent", cursor: first.nextCursor },
    now,
  );
  expect(first.entries).toHaveLength(50);
  expect(next.entries).toHaveLength(1);
  expect(next.entries[0]?.sentByMe).toBe(true);
  expect(next.nextCursor).toBeNull();
});

test("a live refresh sees claims beyond the newest page including the boundary second", async () => {
  await send("old", "bob", "alice", new Date(now.getTime() - 60000));
  for (let i = 0; i < 51; i++) await send(String(i), "alice", "bob");
  await db
    .update(MessageDelivery)
    .set({ readAt: now })
    .where(eq(MessageDelivery.id, "old"));
  const live = await friendHistory(
    db,
    "alice",
    {
      friendId: "bob",
      referencesOnly: true,
      openedSince: now.getTime() + 200,
    },
    now,
  );
  expect(live.entries.some((row) => row.id === "old")).toBe(false);
  expect(live.changes).toEqual([{ id: "old", openedAt: now.getTime() }]);

  const replayed = new Date(now.getTime() + 10_000);
  await db
    .update(FriendReceipt)
    .set({ replayedAt: replayed })
    .where(eq(FriendReceipt.deliveryId, "old"));
  const replayLive = await friendHistory(
    db,
    "alice",
    {
      friendId: "bob",
      referencesOnly: true,
      openedSince: now.getTime() + 5_000,
    },
    replayed,
  );
  expect(replayLive.changes).toEqual([
    {
      id: "old",
      openedAt: now.getTime(),
      replayedAt: replayed.getTime(),
    },
  ]);
});
