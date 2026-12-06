import { expect, spyOn, test } from "bun:test";

import * as schema from "@acme/db/schema";

import { Blocking } from "../services/blocking";
import { createSafetyTestDatabase } from "../services/safety-test-fixture";
import { notifyUpdateRequired } from "./send-notification";

const database = await createSafetyTestDatabase();

async function pushes(send: () => Promise<unknown>) {
  const requests: unknown[] = [];
  const fetchMock = spyOn(globalThis, "fetch").mockImplementation(
    Object.assign(
      async (_input: Parameters<typeof fetch>[0], init?: RequestInit) => {
        requests.push(JSON.parse(String(init?.body)));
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
  return requests;
}

test("a friend who cannot receive a whisp is asked to update, unless blocked", async () => {
  await database.insert(schema.session).values({
    id: "bob-session",
    userId: "bob",
    token: "bob-session",
    expiresAt: new Date(Date.now() + 86400_000),
    createdAt: new Date(),
    updatedAt: new Date(),
  });
  await database.insert(schema.PushToken).values({
    userId: "bob",
    sessionId: "bob-session",
    token: "ExponentPushToken[bob]",
    platform: "ios",
  });
  expect(
    await pushes(() => notifyUpdateRequired(database, "bob", "alice", "Alice")),
  ).toEqual([
    expect.objectContaining({
      to: "ExponentPushToken[bob]",
      body: "Alice tried to send you a whisp. Update whisp to receive it.",
      data: { type: "update_required", senderId: "alice" },
    }),
  ]);
  await database.transaction((tx) => Blocking.block(tx, "bob", "alice"));
  expect(
    await pushes(() => notifyUpdateRequired(database, "bob", "alice", "Alice")),
  ).toEqual([]);
});
