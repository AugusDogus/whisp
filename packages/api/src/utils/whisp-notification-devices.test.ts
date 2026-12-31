/* eslint-disable unicorn/no-array-sort -- This package targets ES2022; the sorted array is local. */
import { expect, spyOn, test } from "bun:test";
import { z } from "zod/v4";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { MlsDelivery } from "../services/mls-delivery";
import { MlsResharing } from "../services/mls-reshare";
import { createSafetyTestDatabase } from "../services/safety-test-fixture";
import { notifyFriendRequest, notifyNewMessage } from "./send-notification";
import * as streak from "./update-streak";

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
        priority: "high",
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
  await database.delete(schema.MlsConversation);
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

test("announcing a whisp or a reshare waits for its pushes, even when streaks fail", async () => {
  await fixture();
  const [draft] = await database.select().from(schema.MlsDraft);
  if (!draft) throw new Error("Missing test draft");
  const delivery = { id: "delivery", messageId: draft.id, recipientId: "bob" };
  const announcements = [
    () => MlsDelivery.announce(database, draft, [delivery], []),
    () =>
      MlsResharing.announce(database, draft.id, [
        "00000000-0000-4000-8000-0000000000b2",
      ]),
  ];
  const streaks = spyOn(streak, "updateStreaks").mockRejectedValue(
    new Error("streaks unavailable"),
  );
  try {
    for (const announce of announcements) {
      const started = Promise.withResolvers<void>();
      const reply = Promise.withResolvers<void>();
      const fetchMock = spyOn(globalThis, "fetch").mockImplementation(
        Object.assign(
          async () => {
            started.resolve();
            await reply.promise;
            return Response.json({ data: [{ status: "ok" }] });
          },
          { preconnect: globalThis.fetch.preconnect },
        ),
      );
      try {
        let settled = false;
        const announced = announce().then(() => {
          settled = true;
        });
        await started.promise;
        await Bun.sleep(20);
        expect(settled).toBe(false);
        reply.resolve();
        await announced;
      } finally {
        reply.resolve();
        fetchMock.mockRestore();
      }
    }
  } finally {
    streaks.mockRestore();
  }
});

test("friend activity names its Android channel only for apps that have it", async () => {
  await fixture();
  await database.insert(schema.FriendRequest).values({
    id: "request",
    fromUserId: "alice",
    toUserId: "bob",
    status: "pending",
  });
  const channels = new Map<string, string | undefined>();
  const fetchMock = spyOn(globalThis, "fetch").mockImplementation(
    Object.assign(
      async (_input: Parameters<typeof fetch>[0], init?: RequestInit) => {
        const push = z
          .object({ to: z.string(), channelId: z.string().optional() })
          .parse(JSON.parse(String(init?.body)));
        channels.set(push.to, push.channelId);
        return Response.json({ data: [{ status: "ok" }] });
      },
      { preconnect: globalThis.fetch.preconnect },
    ),
  );
  try {
    await notifyFriendRequest(database, "bob", "Alice", "request");
  } finally {
    fetchMock.mockRestore();
  }
  expect(Object.fromEntries(channels)).toEqual({
    "ExponentPushToken[old]": "whisp-friends",
    "ExponentPushToken[new]": "whisp-friends",
    "ExponentPushToken[expo]": undefined,
  });
});
