import { initTRPC } from "@trpc/server";
import { afterAll, expect, mock, spyOn, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { Blocking } from "../services/blocking";
import { createSafetyTestDatabase } from "../services/safety-test-fixture";

// Uses the full migrated schema, seeded with alice, bob, and carol.
const database = await createSafetyTestDatabase();
const t = initTRPC
  .context<{ db: typeof database; session: { user: { id: string } } }>()
  .create();
// Bun keeps the first mock's export names when other router suites load.
mock.module("../trpc", () => ({
  protectedProcedure: t.procedure,
  sharingProcedure: t.procedure,
}));
const { messagesRouter } = await import("./messages");
afterAll(() => mock.restore());

const caller = (userId: string) =>
  t
    .router(messagesRouter)
    .createCaller({ db: database, session: { user: { id: userId } } });

const firstDeletedAt = new Date("2026-01-01T00:00:00Z");

async function readMessageDeletedBy(recipients: string[]) {
  await database.insert(schema.Message).values({
    id: "whisp",
    senderId: "alice",
    // No UploadThing key, so cleanup has no remote file to delete.
    fileUrl: "encrypted",
    deletedAt: firstDeletedAt,
  });
  await database.insert(schema.MessageDelivery).values(
    recipients.map((recipientId) => ({
      id: `to-${recipientId}`,
      messageId: "whisp",
      recipientId,
      readAt: new Date("2025-12-31T00:00:00Z"),
    })),
  );
}

async function deletedAt() {
  const [message] = await database
    .select({ deletedAt: schema.Message.deletedAt })
    .from(schema.Message)
    .where(eq(schema.Message.id, "whisp"));
  return message?.deletedAt;
}

test("cleanup keeps the first deletion time when a whisp is cleaned up again", async () => {
  await readMessageDeletedBy(["bob", "carol"]);

  expect(await caller("bob").cleanupIfAllRead({ messageId: "whisp" })).toEqual({
    ok: true,
  });
  expect(
    await caller("carol").cleanupIfAllRead({ messageId: "whisp" }),
  ).toEqual({ ok: true });

  expect(await deletedAt()).toEqual(firstDeletedAt);
});

test("marking an already deleted whisp read keeps its deletion time", async () => {
  await readMessageDeletedBy(["bob"]);

  await caller("bob").markRead({ deliveryId: "to-bob" });

  expect(await deletedAt()).toEqual(firstDeletedAt);
});

test("cleanup sets the deletion time once every recipient has read", async () => {
  await database
    .insert(schema.Message)
    .values({ id: "whisp", senderId: "alice", fileUrl: "encrypted" });
  await database.insert(schema.MessageDelivery).values({
    id: "to-bob",
    messageId: "whisp",
    recipientId: "bob",
    readAt: new Date(),
  });

  await caller("bob").cleanupIfAllRead({ messageId: "whisp" });

  expect(await deletedAt()).toBeInstanceOf(Date);
});

test("acknowledgment closes the claim retry window and keeps the original time", async () => {
  await readMessageDeletedBy(["bob"]);
  await database
    .update(schema.MessageDelivery)
    .set({ viewClaim: "phone:attempt" })
    .where(eq(schema.MessageDelivery.id, "to-bob"));
  const readClaim = async () =>
    (
      await database
        .select()
        .from(schema.MessageDelivery)
        .where(eq(schema.MessageDelivery.id, "to-bob"))
    )[0];

  await caller("carol").markRead({ deliveryId: "to-bob" });
  expect((await readClaim())?.viewClaim).toBe("phone:attempt");
  await caller("bob").markRead({ deliveryId: "to-bob" });
  expect(await readClaim()).toMatchObject({
    readAt: new Date("2025-12-31T00:00:00Z"),
    viewClaim: null,
  });
});

test("marking a whisp read again keeps the time it was first read", async () => {
  await database
    .insert(schema.Message)
    .values({ id: "whisp", senderId: "alice", fileUrl: "encrypted" });
  await database.insert(schema.MessageDelivery).values([
    { id: "to-bob", messageId: "whisp", recipientId: "bob" },
    { id: "to-carol", messageId: "whisp", recipientId: "carol" },
  ]);
  const readAt = async () =>
    (
      await database
        .select({ readAt: schema.MessageDelivery.readAt })
        .from(schema.MessageDelivery)
        .where(eq(schema.MessageDelivery.id, "to-bob"))
    )[0]?.readAt;

  await caller("bob").markRead({ deliveryId: "to-bob" });
  const first = await readAt();
  expect(first).toBeInstanceOf(Date);
  await new Promise((resolve) => setTimeout(resolve, 1100));
  // A client retrying an acknowledgment whose response it lost.
  expect(await caller("bob").markRead({ deliveryId: "to-bob" })).toEqual({
    ok: true,
  });

  expect(await readAt()).toEqual(first);
  expect(await deletedAt()).toBeNull();
});

async function seedDirectOpened(
  id: string,
  senderId: string,
  recipientId: string,
  openedAt: Date | null,
) {
  await database.insert(schema.Message).values({
    id,
    senderId,
    fileUrl: "encrypted",
    mimeType: "image/jpeg",
  });
  await database.insert(schema.MessageDelivery).values({
    id,
    messageId: id,
    recipientId,
    readAt: openedAt,
  });
}

test("replay authorizes a batch once, notifies sender once, and blocks second replay", async () => {
  const now = new Date();
  await seedDirectOpened("r1", "alice", "bob", now);
  await seedDirectOpened("r2", "alice", "bob", now);
  const expiresAt = new Date(Date.now() + 86_400_000);
  await database.insert(schema.session).values([
    {
      id: "sess-alice",
      userId: "alice",
      token: "tok-alice",
      expiresAt,
      createdAt: now,
      updatedAt: now,
    },
    {
      id: "sess-bob",
      userId: "bob",
      token: "tok-bob",
      expiresAt,
      createdAt: now,
      updatedAt: now,
    },
  ]);
  await database.insert(schema.PushToken).values([
    {
      userId: "alice",
      sessionId: "sess-alice",
      token: "ExponentPushToken[alice]",
      platform: "ios",
    },
    {
      userId: "bob",
      sessionId: "sess-bob",
      token: "ExponentPushToken[bob]",
      platform: "android",
    },
  ]);

  const pushes: Record<string, unknown>[] = [];
  const fetchMock = spyOn(globalThis, "fetch").mockImplementation(
    Object.assign(
      async (_input: Parameters<typeof fetch>[0], init?: RequestInit) => {
        pushes.push(JSON.parse(String(init?.body)) as Record<string, unknown>);
        return Response.json({ data: [{ status: "ok" }] });
      },
      { preconnect: globalThis.fetch.preconnect },
    ),
  );
  try {
    const res = await caller("bob").replay({ deliveryIds: ["r1", "r2"] });
    expect(res.ok).toBe(true);
    expect(typeof res.replayedAt).toBe("number");
    expect(pushes).toHaveLength(1);
    expect(pushes[0]).toMatchObject({
      to: "ExponentPushToken[alice]",
      title: "Replayed",
      data: { type: "replay", senderId: "bob" },
    });

    const receipts = await database.select().from(schema.FriendReceipt);
    expect(
      receipts
        .filter((r) => r.deliveryId === "r1" || r.deliveryId === "r2")
        .every((r) => r.replayedAt !== null),
    ).toBe(true);

    await expect(
      caller("bob").replay({ deliveryIds: ["r1"] }),
    ).rejects.toMatchObject({ code: "CONFLICT" });
  } finally {
    fetchMock.mockRestore();
  }
});

test("replay rejects unopened, expired, disabled, wrong-sender, and blocked whisps", async () => {
  const now = new Date();
  const expired = new Date(now.getTime() - 151_000);
  await seedDirectOpened("unopened", "alice", "bob", null);
  await seedDirectOpened("expired", "alice", "bob", expired);
  await seedDirectOpened("fresh-bob", "alice", "bob", now);
  await seedDirectOpened("fresh-carol", "alice", "carol", now);

  await expect(
    caller("bob").replay({ deliveryIds: ["unopened"] }),
  ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
  await expect(
    caller("bob").replay({ deliveryIds: ["expired"] }),
  ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
  await expect(
    caller("alice").replay({ deliveryIds: ["fresh-bob"] }),
  ).rejects.toMatchObject({ code: "FORBIDDEN" });
  await expect(
    caller("carol").replay({ deliveryIds: ["fresh-bob"] }),
  ).rejects.toMatchObject({ code: "NOT_FOUND" });

  // Sender disables replays
  await database
    .update(schema.user)
    .set({ allowReplays: false })
    .where(eq(schema.user.id, "alice"));
  await expect(
    caller("bob").replay({ deliveryIds: ["fresh-bob"] }),
  ).rejects.toMatchObject({ code: "FORBIDDEN" });

  // Re-enable, then block
  await database
    .update(schema.user)
    .set({ allowReplays: true })
    .where(eq(schema.user.id, "alice"));
  await Blocking.block(database, "alice", "bob");
  await expect(
    caller("bob").replay({ deliveryIds: ["fresh-bob"] }),
  ).rejects.toMatchObject({ code: "NOT_FOUND" });
  expect(
    await caller("carol").replay({ deliveryIds: ["fresh-carol"] }),
  ).toMatchObject({ ok: true });
});
