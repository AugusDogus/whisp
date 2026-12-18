/* eslint-disable unicorn/no-array-sort -- This package targets ES2022; the sorted array is local. */
import { expect, spyOn, test } from "bun:test";
import { z } from "zod/v4";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { createSafetyTestDatabase } from "../services/safety-test-fixture";
import { notifyNewMessage } from "./send-notification";

const database = await createSafetyTestDatabase();
const signatureKey = Buffer.alloc(32, 1).toString("base64");

async function pushedTo(send: () => Promise<unknown>) {
  const pushes: unknown[] = [];
  const fetchMock = spyOn(globalThis, "fetch").mockImplementation(
    Object.assign(
      async (_input: Parameters<typeof fetch>[0], init?: RequestInit) => {
        pushes.push(JSON.parse(String(init?.body)));
        return Response.json({ data: [{ status: "ok" }] });
      },
      { preconnect: globalThis.fetch.preconnect },
    ),
  );
  try {
    await send();
  } finally {
    fetchMock.mockRestore();
  }
  return pushes
    .map((push) => {
      const message = z.object({ to: z.string() }).parse(push);
      expect(push).toMatchObject({
        tag: "whisp.delivery:delivery",
        data: { type: "message", deliveryId: "delivery" },
      });
      return message.to;
    })
    .sort();
}

/** bob has an old phone (in the conversation), a new phone, and an Expo install. */
async function fixture() {
  const now = new Date();
  for (const [id, userId] of [
    ["00000000-0000-4000-8000-00000000000a", "alice"],
    ["00000000-0000-4000-8000-0000000000b1", "bob"],
    ["00000000-0000-4000-8000-0000000000b2", "bob"],
  ] as const)
    await database
      .insert(schema.MlsDevice)
      .values({ id, userId, signatureKey, createdAt: now });
  for (const [sessionId, token, deviceId] of [
    ["old", "ExponentPushToken[old]", "00000000-0000-4000-8000-0000000000b1"],
    ["new", "ExponentPushToken[new]", "00000000-0000-4000-8000-0000000000b2"],
    ["expo", "ExponentPushToken[expo]", null],
  ] as const) {
    await database.insert(schema.session).values({
      id: sessionId,
      userId: "bob",
      token: sessionId,
      expiresAt: new Date(Date.now() + 86400_000),
      createdAt: now,
      updatedAt: now,
    });
    await database.insert(schema.PushToken).values({
      userId: "bob",
      sessionId,
      token,
      platform: "android",
      deviceId,
    });
  }
  await database.insert(schema.Message).values({
    id: "00000000-0000-4000-8000-00000000000f",
    senderId: "alice",
    fileUrl: "https://files.test/whisp",
    mimeType: "application/vnd.whisp.mls.v1",
  });
  await database.insert(schema.MessageDelivery).values({
    id: "delivery",
    messageId: "00000000-0000-4000-8000-00000000000f",
    recipientId: "bob",
  });
  await database.insert(schema.MlsDraft).values({
    id: "00000000-0000-4000-8000-00000000000f",
    senderId: "alice",
    senderDeviceId: "00000000-0000-4000-8000-00000000000a",
    recipients: ["bob"],
    conversationIds: ["conversation"],
    expiresAt: now,
    completedAt: now,
  });
  const members = [
    "00000000-0000-4000-8000-00000000000a",
    "00000000-0000-4000-8000-0000000000b1",
  ].map((deviceId) => ({ deviceId, userId: "", signatureKey }));
  await database.insert(schema.MlsConversation).values({
    id: "conversation",
    scope: JSON.stringify(["direct", "alice", "bob"]),
    users: ["alice", "bob"],
    revision: 2,
    members,
  });
  await database.insert(schema.MlsDraftConversation).values({
    id: "00000000-0000-4000-8000-00000000000f:conversation",
    draftId: "00000000-0000-4000-8000-00000000000f",
    conversationId: "conversation",
    members,
  });
}

test("a new whisp notifies only devices that can open it, and a reshare notifies the devices it reached", async () => {
  await fixture();
  const notify = (reached?: ReadonlySet<string>) =>
    pushedTo(() =>
      notifyNewMessage(
        database,
        "bob",
        "alice",
        "Alice",
        "00000000-0000-4000-8000-00000000000f",
        undefined,
        reached,
      ),
    );
  // The new phone joined after the whisp was sent; Expo names no device.
  expect(await notify()).toEqual([
    "ExponentPushToken[expo]",
    "ExponentPushToken[old]",
  ]);
  expect(
    await notify(new Set(["00000000-0000-4000-8000-0000000000b2"])),
  ).toEqual(["ExponentPushToken[new]"]);

  await database
    .update(schema.MessageDelivery)
    .set({ readAt: new Date() })
    .where(eq(schema.MessageDelivery.id, "delivery"));
  expect(await notify()).toEqual([]);
});
