import { initTRPC } from "@trpc/server";
import {
  afterAll,
  beforeEach,
  expect,
  mock,
  setSystemTime,
  test,
} from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { MessageRetention } from "../services/message-retention";
import { createSafetyTestDatabase } from "../services/safety-test-fixture";
import { updateStreaks } from "../utils/update-streak";

// Uses the full migrated schema, seeded with alice, bob and carol. Alice is a
// friend of both.
const db = await createSafetyTestDatabase();
const t = initTRPC
  .context<{ db: typeof db; session: { user: { id: string; name: string } } }>()
  .create();
mock.module("../trpc", () => ({
  protectedProcedure: t.procedure,
  sharingProcedure: t.procedure,
}));
const { friendsRouter } = await import("./friends");
const { groupsRouter } = await import("./groups");
const { messagesRouter } = await import("./messages");
const { safetyRouter } = await import("./safety");
const router = t.router({
  friends: friendsRouter,
  groups: groupsRouter,
  messages: messagesRouter,
  safety: safetyRouter,
});
const as = (id: string) =>
  router.createCaller({ db, session: { user: { id, name: id } } });

afterAll(() => {
  setSystemTime();
  mock.restore();
});

const people = ["alice", "bob", "carol"];
const versions = () =>
  Promise.all(people.map((id) => as(id).messages.listVersion()));

/** Runs `write` and returns whose version it moved. */
async function moved(write: () => Promise<unknown>) {
  const before = await versions();
  expect(before).not.toContain(null);
  await write();
  const after = await versions();
  return people.filter((_, index) => before[index] !== after[index]);
}

/** One upload callback: the message and its deliveries commit together. */
const send = (
  id: string,
  senderId: string,
  recipients: string[],
  groupId?: string,
) =>
  db.transaction(async (tx) => {
    await tx
      .insert(schema.Message)
      .values({ id, senderId, groupId, fileUrl: "https://files.test/f/key" });
    await tx.insert(schema.MessageDelivery).values(
      recipients.map((recipientId) => ({
        id: `${id}-${recipientId}`,
        messageId: id,
        recipientId,
        groupId,
      })),
    );
  });

const groupOf = async (...members: string[]) => {
  const [first = "alice", ...rest] = members;
  await db
    .insert(schema.Group)
    .values({ id: "g", name: "g", createdById: first });
  await db
    .insert(schema.GroupMember)
    .values([first, ...rest].map((userId) => ({ groupId: "g", userId })));
};

beforeEach(() => {
  setSystemTime();
});

test("reads and unchanged polls never move a version", async () => {
  await send("m", "bob", ["alice"]);
  expect(
    await moved(async () => {
      await as("alice").messages.inbox();
      await as("alice").friends.list();
      await as("alice").friends.incomingRequests();
      await as("alice").groups.list();
    }),
  ).toEqual([]);
});

test("a whisp moves its sender and recipients, once per sender", async () => {
  expect(await moved(() => send("one", "bob", ["alice"]))).toEqual([
    "alice",
    "bob",
  ]);
  const count = async () =>
    (
      await db
        .select()
        .from(schema.ListVersion)
        .where(eq(schema.ListVersion.userId, "alice"))
    )[0]?.version ?? -1;
  const before = await count();
  expect(await moved(() => send("two", "alice", ["bob", "carol"]))).toEqual(
    people,
  );
  expect((await count()) - before).toBe(1);
});

test("opening a whisp moves both sides, and repeating the read moves nobody", async () => {
  await send("m", "bob", ["alice"]);
  const open = () => as("alice").messages.markRead({ deliveryId: "m-alice" });
  expect(await moved(open)).toEqual(["alice", "bob"]);
  expect(await moved(open)).toEqual([]);
});

// The sender's rows can change too (its last whisp is gone). Those wait for
// the clients' periodic refresh.
test("a whisp removed by retention moves its recipient", async () => {
  await send("m", "bob", ["alice"]);
  const later = new Date(Date.now() + 91 * 86400_000);
  expect(await moved(() => MessageRetention.purge(db, later))).toEqual([
    "alice",
  ]);
});

test("a streak or activity update after the delivery moves both friends", async () => {
  expect(await moved(() => updateStreaks(db, "bob", ["alice"]))).toEqual([
    "alice",
    "bob",
  ]);
});

test("a UTC day change moves every version without a write", async () => {
  setSystemTime(new Date("2026-03-10T23:59:58Z"));
  expect(
    await moved(() => {
      setSystemTime(new Date("2026-03-11T00:00:01Z"));
      return Promise.resolve();
    }),
  ).toEqual(people);
});

test("requests move the account that lists them, and accepting moves both", async () => {
  const request = async () => {
    await as("bob").friends.sendRequest({ toUserId: "carol" });
    const [row] = await as("carol").friends.incomingRequests();
    if (!row) throw new Error("Expected a pending request");
    return row.requestId;
  };
  expect(await moved(request)).toEqual(["carol"]);
  const [pending] = await as("carol").friends.incomingRequests();
  if (!pending) throw new Error("Expected a pending request");
  expect(
    await moved(() =>
      as("carol").friends.declineRequest({ requestId: pending.requestId }),
    ),
  ).toEqual(["carol"]);
  const requestId = await request();
  expect(
    await moved(() => as("carol").friends.acceptRequest({ requestId })),
  ).toEqual(["bob", "carol"]);
});

test("removing a friend moves both and not the other friend", async () => {
  expect(
    await moved(() => as("bob").friends.removeFriend({ friendId: "alice" })),
  ).toEqual(["alice", "bob"]);
});

test("removing a friend deletes a request left over from before the friendship", async () => {
  await db.insert(schema.FriendRequest).values([
    { fromUserId: "bob", toUserId: "alice", status: "pending" },
    { fromUserId: "bob", toUserId: "carol", status: "pending" },
  ]);
  await as("bob").friends.removeFriend({ friendId: "alice" });
  expect(await as("alice").friends.incomingRequests()).toEqual([]);
  expect(await as("carol").friends.incomingRequests()).toHaveLength(1);
});

test("blocking and unblocking move both, even without a friendship", async () => {
  expect(
    await moved(() => as("bob").safety.block({ userId: "carol" })),
  ).toEqual(["bob", "carol"]);
  expect(
    await moved(() => as("bob").safety.unblock({ userId: "carol" })),
  ).toEqual(["bob", "carol"]);
  expect(
    await moved(() => as("bob").safety.block({ userId: "alice" })),
  ).toEqual(["alice", "bob"]);
});

test("group membership and names move every member and nobody else", async () => {
  expect(
    await moved(() =>
      as("alice").groups.create({ name: "g", memberIds: ["bob"] }),
    ),
  ).toEqual(["alice", "bob"]);
  const [group] = await as("alice").groups.list();
  if (!group) throw new Error("Expected the new group");
  const groupId = group.id;
  expect(
    await moved(() => as("alice").groups.rename({ groupId, name: "h" })),
  ).toEqual(["alice", "bob"]);
  expect(
    await moved(() =>
      as("alice").groups.addMembers({ groupId, userIds: ["carol"] }),
    ),
  ).toEqual(people);
  expect(await moved(() => as("carol").groups.leave({ groupId }))).toEqual(
    people,
  );
  await as("bob").groups.leave({ groupId });
  expect(await moved(() => as("alice").groups.leave({ groupId }))).toEqual([
    "alice",
  ]);
});

test("the last member leaving a group queues its unopened files for deletion", async () => {
  await groupOf("alice", "bob");
  await db.insert(schema.Message).values([
    {
      id: "unopened",
      senderId: "alice",
      groupId: "g",
      fileKey: "group-file",
      fileUrl: "https://test.ufs.sh/f/group-file",
    },
    {
      id: "direct",
      senderId: "alice",
      fileKey: "direct-file",
      fileUrl: "https://test.ufs.sh/f/direct-file",
    },
  ]);

  await as("bob").groups.leave({ groupId: "g" });
  expect(await db.select().from(schema.FileDeletion)).toHaveLength(0);

  await as("alice").groups.leave({ groupId: "g" });
  expect(await db.select().from(schema.Group)).toHaveLength(0);
  expect(
    (await db.select().from(schema.Message)).map((message) => message.id),
  ).toEqual(["direct"]);
  expect(
    (await db.select().from(schema.FileDeletion)).map((file) => file.fileKey),
  ).toEqual(["group-file"]);
});

test("membership changes write once per member, however many change", async () => {
  const members = Array.from({ length: 97 }, (_, index) => `member-${index}`);
  await db.insert(schema.user).values(
    members.map((id) => ({
      id,
      name: id,
      email: `${id}@example.com`,
      emailVerified: false,
      createdAt: new Date(),
      updatedAt: new Date(),
    })),
  );
  await db
    .insert(schema.Friendship)
    .values(members.map((id) => ({ userIdA: "alice", userIdB: id })));
  const total = async () =>
    (await db.select().from(schema.ListVersion)).reduce(
      (sum, row) => sum + row.version,
      0,
    );
  const writes = async (change: () => Promise<unknown>) => {
    const before = await total();
    await change();
    return (await total()) - before;
  };
  let groupId = "";
  const add = () =>
    as("alice").groups.addMembers({ groupId, userIds: ["carol"] });
  const counts = {
    create: await writes(async () => {
      const group = await as("alice").groups.create({
        name: "g",
        memberIds: [...members, "bob"],
      });
      groupId = group.groupId;
    }),
    add: await writes(add),
    addAgain: await writes(add),
    leave: await writes(() => as("carol").groups.leave({ groupId })),
    remove: await writes(() =>
      db.delete(schema.Group).where(eq(schema.Group.id, groupId)),
    ),
  };
  expect(counts).toEqual({
    create: 99,
    add: 100,
    addAgain: 0,
    leave: 100,
    remove: 99,
  });
});

test("the last open of a group whisp moves every member", async () => {
  await groupOf("alice", "bob", "carol");
  expect(await moved(() => send("m", "alice", ["bob", "carol"], "g"))).toEqual(
    people,
  );
  const open = (id: string) =>
    as(id).messages.markRead({ deliveryId: `m-${id}` });
  expect(await moved(() => open("bob"))).toEqual(["alice", "bob"]);
  // The finished whisp leaves bob's group row too.
  expect(await moved(() => open("carol"))).toEqual(people);
});

test("sharing a sent whisp's key again moves its sender and unread recipients", async () => {
  await db.insert(schema.MlsDevice).values({
    id: "device",
    userId: "alice",
    signatureKey: "key",
    createdAt: new Date(),
  });
  await db.insert(schema.MlsConversation).values({
    id: "conversation",
    scope: "scope",
    users: ["alice", "bob"],
    members: [],
  });
  await db.insert(schema.MlsDraft).values({
    id: "m",
    senderId: "alice",
    senderDeviceId: "device",
    recipients: ["bob", "carol"],
    conversationIds: ["conversation"],
    expiresAt: new Date(),
  });
  const publish = (id: string) => () =>
    db.insert(schema.MlsDraftConversation).values({
      id,
      draftId: "m",
      conversationId: "conversation",
      members: [],
    });
  // Before the upload nobody can list the whisp.
  expect(await moved(publish("first"))).toEqual([]);
  await send("m", "alice", ["bob", "carol"]);
  await as("carol").messages.markRead({ deliveryId: "m-carol" });
  expect(await moved(publish("again"))).toEqual(["alice", "bob"]);
});

test("a device that joins a conversation moves its owner, whose whisps it can now list", async () => {
  await db.insert(schema.MlsDevice).values({
    id: "joining",
    userId: "bob",
    signatureKey: "key",
    createdAt: new Date(),
  });
  await db.insert(schema.MlsConversation).values({
    id: "joined",
    scope: "joined",
    users: ["alice", "bob"],
    members: [],
  });
  await db.insert(schema.MlsKeyPackage).values({
    id: "package",
    deviceId: "joining",
    data: "data",
    expiresAt: new Date(),
  });
  await db.insert(schema.MlsWelcome).values({
    keyPackageId: "package",
    conversationId: "joined",
    deviceId: "joining",
    sequence: 1,
    data: "data",
    members: [],
  });
  expect(
    await moved(() =>
      db.update(schema.MlsWelcome).set({ acknowledgedAt: new Date() }),
    ),
  ).toEqual(["bob"]);
});

test("replaying a whisp moves both friends and not a third friend", async () => {
  await send("m", "bob", ["alice"]);
  await as("alice").messages.markRead({ deliveryId: "m-alice" });
  expect(
    await moved(() =>
      as("alice").messages.replay({ deliveryIds: ["m-alice"] }),
    ),
  ).toEqual(["alice", "bob"]);
});

test("deleting an account moves the people who listed it and leaves no row", async () => {
  await groupOf("alice", "bob");
  await send("m", "bob", ["alice"]);
  const before = await versions();
  await db.delete(schema.user).where(eq(schema.user.id, "bob"));
  const after = await versions();
  expect(after[0]).not.toBe(before[0]);
  expect(after[1]).toBeNull();
  expect(after[2]).toBe(before[2]);
});
