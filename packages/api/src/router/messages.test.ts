import { initTRPC } from "@trpc/server";
import { afterAll, expect, mock, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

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
