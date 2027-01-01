import { createClient } from "@libsql/client";
import { initTRPC } from "@trpc/server";
import { afterAll, beforeEach, expect, mock, spyOn, test } from "bun:test";
import { drizzle } from "drizzle-orm/libsql";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { sendNotificationToUser } from "../utils/send-notification";

const client = createClient({ url: "file::memory:" });
const db = drizzle({ client, schema });
const t = initTRPC
  .context<{
    db: typeof db;
    session: { user: { id: string }; session: { id: string } };
  }>()
  .create();
mock.module("../trpc", () => ({
  protectedProcedure: t.procedure,
  sharingProcedure: t.procedure,
}));
const { notificationsRouter } = await import("./notifications");
const router = t.router(notificationsRouter);
const account = (id: string, sessionId = id) =>
  router.createCaller({
    db,
    session: { user: { id }, session: { id: sessionId } },
  });

for (const migration of ["0000_baseline", "0001_discord_cosmetics"]) {
  await client.executeMultiple(
    await Bun.file(
      new URL(`../../../db/drizzle/${migration}.sql`, import.meta.url),
    ).text(),
  );
}
// Legacy tokens are kept but cannot be trusted until an authenticated registration.
await client.execute(
  "INSERT INTO push_token (id, userId, token, platform, createdAt) VALUES ('legacy', 'legacy', 'legacy-token', 'ios', 0)",
);
await client.executeMultiple(
  await Bun.file(
    new URL(
      "../../../db/drizzle/0002_push_token_sessions.sql",
      import.meta.url,
    ),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL("../../../db/drizzle/0013_push_token_device.sql", import.meta.url),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL(
      "../../../db/drizzle/0023_push_token_app_version.sql",
      import.meta.url,
    ),
  ).text(),
);
await client.execute(
  "ALTER TABLE `user` ADD `allowReplays` integer DEFAULT true NOT NULL;",
);
const legacy = await db.query.PushToken.findFirst();

beforeEach(async () => {
  await db.delete(schema.PushToken);
  await db.delete(schema.session);
  await db.delete(schema.user);
  for (const id of ["old", "new", "me"]) {
    await db.insert(schema.user).values({
      id,
      name: id,
      email: `${id}@example.com`,
      emailVerified: true,
      createdAt: new Date(),
      updatedAt: new Date(),
    });
    for (const sessionId of [id, `${id}-other`]) {
      await db.insert(schema.session).values({
        id: sessionId,
        userId: id,
        token: sessionId,
        expiresAt: new Date(Date.now() + 86400000),
        createdAt: new Date(),
        updatedAt: new Date(),
      });
    }
  }
});
afterAll(() => {
  mock.restore();
  client.close();
});

const device = { token: "ExponentPushToken[device]", platform: "ios" as const };

test("switching accounts transfers the device token and preserves other devices", async () => {
  const first = await account("old").registerPushToken(device);
  await account("old", "old-other").registerPushToken({
    ...device,
    token: "other-device",
  });
  const second = await account("new").registerPushToken(device);
  expect(second.tokenId).toBe(first.tokenId);
  expect(
    await db.query.PushToken.findMany({
      columns: { token: true, userId: true },
    }),
  ).toEqual(
    expect.arrayContaining([
      { token: device.token, userId: "new" },
      { token: "other-device", userId: "old" },
    ]),
  );
});

test("repeated and concurrent registration leaves one token with current metadata", async () => {
  await Promise.all([
    account("me").registerPushToken(device),
    account("me").registerPushToken(device),
  ]);
  await account("me").registerPushToken({ ...device, platform: "android" });
  expect(await db.query.PushToken.findMany()).toMatchObject([
    { userId: "me", token: device.token, platform: "android" },
  ]);
});

test("a native install's registration names its encryption device", async () => {
  const deviceId = "00000000-0000-4000-8000-000000000001";
  await account("me").registerPushToken({ ...device, deviceId });
  expect(
    await db.query.PushToken.findFirst({ columns: { deviceId: true } }),
  ).toEqual({ deviceId });
  // Registering again without one (an older client) clears it.
  await account("me").registerPushToken(device);
  expect(
    await db.query.PushToken.findFirst({ columns: { deviceId: true } }),
  ).toEqual({ deviceId: null });
});

test("old-account cleanup cannot remove a token owned by the new account", async () => {
  await account("new").registerPushToken(device);
  await account("old").removePushToken({ token: device.token });
  expect(await db.query.PushToken.findMany()).toHaveLength(1);
  await account("new").removePushToken({ token: device.token });
  expect(await db.query.PushToken.findMany()).toHaveLength(0);
});

test("legacy tokens remain unbound after migration", () => {
  expect(legacy).toMatchObject({ token: "legacy-token", sessionId: null });
});

test("revoking a session removes only that session's registration", async () => {
  await account("me").registerPushToken(device);
  await account("me", "me-other").registerPushToken({
    ...device,
    token: "other-device",
  });
  await db.delete(schema.session).where(eq(schema.session.id, "me"));
  expect(await db.query.PushToken.findMany()).toMatchObject([
    { token: "other-device", sessionId: "me-other" },
  ]);
});

test("a request authenticated before revocation cannot recreate its registration", async () => {
  const staleCaller = account("me");
  await db.delete(schema.session).where(eq(schema.session.id, "me"));
  await account("new").registerPushToken(device);
  await expect(staleCaller.registerPushToken(device)).rejects.toThrow();
  expect(await db.query.PushToken.findMany()).toMatchObject([
    { token: device.token, userId: "new", sessionId: "new" },
  ]);
});

test("old-session logout and cleanup preserve a transferred registration", async () => {
  await account("me").registerPushToken(device);
  await account("me", "me-other").registerPushToken(device);
  await account("me").removePushToken({ token: device.token });
  await db.delete(schema.session).where(eq(schema.session.id, "me"));
  expect(await db.query.PushToken.findMany()).toMatchObject([
    { token: device.token, sessionId: "me-other" },
  ]);
});

test("token rotation replaces the old token for the session", async () => {
  await account("me").registerPushToken(device);
  await account("me").registerPushToken({ ...device, token: "rotated" });
  expect(await db.query.PushToken.findMany()).toMatchObject([
    { token: "rotated", sessionId: "me" },
  ]);
});

test("delivery excludes legacy and expired registrations", async () => {
  await account("me").registerPushToken(device);
  await account("me", "me-other").registerPushToken({
    ...device,
    token: "expired",
  });
  await db
    .update(schema.session)
    .set({ expiresAt: new Date(0) })
    .where(eq(schema.session.id, "me-other"));
  await db
    .insert(schema.PushToken)
    .values({ userId: "me", token: "unbound", platform: "ios" });
  const requests: string[] = [];
  const fetchMock = spyOn(globalThis, "fetch").mockImplementation(
    Object.assign(
      async (_input: Parameters<typeof fetch>[0], init?: RequestInit) => {
        requests.push(String(init?.body));
        return Response.json({ data: [{ status: "ok" }] });
      },
      { preconnect: globalThis.fetch.preconnect },
    ),
  );
  try {
    await sendNotificationToUser(db, "me", "Test", "Test");
    expect(requests).toHaveLength(1);
    expect(JSON.parse(requests[0] ?? "null")).toMatchObject({
      to: device.token,
    });
    await db.delete(schema.session).where(eq(schema.session.id, "me"));
    expect(await sendNotificationToUser(db, "me", "Test", "Test")).toEqual({
      success: false,
      reason: "no_tokens",
    });
    expect(requests).toHaveLength(1);
  } finally {
    fetchMock.mockRestore();
  }
});

test("failed token rotation preserves the previous registration", async () => {
  await account("me").registerPushToken(device);
  await client.execute(`CREATE TRIGGER fail_registration BEFORE INSERT ON push_token
    WHEN NEW.token = 'rejected' BEGIN SELECT RAISE(ABORT, 'test failure'); END`);
  try {
    await expect(
      account("me").registerPushToken({ ...device, token: "rejected" }),
    ).rejects.toThrow();
    expect(await db.query.PushToken.findMany()).toMatchObject([
      { token: device.token, sessionId: "me" },
    ]);
  } finally {
    await client.execute("DROP TRIGGER fail_registration");
  }
});

test("deleting the account cascades through sessions to device registrations", async () => {
  await account("me").registerPushToken(device);
  await account("me", "me-other").registerPushToken({
    ...device,
    token: "other-device",
  });
  await db.delete(schema.user).where(eq(schema.user.id, "me"));
  expect(await db.query.PushToken.findMany()).toHaveLength(0);
});

test("outdated devices receive an update-required push instead of normal content", async () => {
  await account("me").registerPushToken({
    token: "ExponentPushToken[old-ios]",
    platform: "ios",
    appVersion: "0.4.25 (1035)",
    appBuild: 1035,
  });
  await account("me", "me-other").registerPushToken({
    token: "ExponentPushToken[new-ios]",
    platform: "ios",
    appVersion: "0.4.29 (1040)",
    appBuild: 1040,
  });
  const stored = await db.query.PushToken.findMany({
    columns: { token: true, appVersion: true, appBuild: true },
  });
  expect(stored).toEqual(
    expect.arrayContaining([
      {
        token: "ExponentPushToken[old-ios]",
        appVersion: "0.4.25 (1035)",
        appBuild: 1035,
      },
      {
        token: "ExponentPushToken[new-ios]",
        appVersion: "0.4.29 (1040)",
        appBuild: 1040,
      },
    ]),
  );

  const prev = process.env.MIN_SUPPORTED_BUILD_IOS;
  process.env.MIN_SUPPORTED_BUILD_IOS = "1040";
  const sent: Record<string, unknown>[] = [];
  const fetchMock = spyOn(globalThis, "fetch").mockImplementation(
    Object.assign(
      async (_input: Parameters<typeof fetch>[0], init?: RequestInit) => {
        sent.push(JSON.parse(String(init?.body)) as Record<string, unknown>);
        return Response.json({ data: [{ status: "ok" }] });
      },
      { preconnect: globalThis.fetch.preconnect },
    ),
  );
  try {
    await sendNotificationToUser(
      db,
      "me",
      "New whisp",
      "Alice sent you a whisp",
      {
        type: "message",
        deliveryId: "d1",
      },
    );
    expect(sent).toHaveLength(2);
    const oldPush = sent.find((p) => p.to === "ExponentPushToken[old-ios]");
    const newPush = sent.find((p) => p.to === "ExponentPushToken[new-ios]");
    expect(oldPush).toMatchObject({
      title: "Update whisp",
      body: "You have a new whisp. Update whisp to open it.",
      data: { type: "update_required" },
    });
    expect(newPush).toMatchObject({
      title: "New whisp",
      body: "Alice sent you a whisp",
      data: { type: "message", deliveryId: "d1" },
    });
  } finally {
    fetchMock.mockRestore();
    if (prev === undefined) delete process.env.MIN_SUPPORTED_BUILD_IOS;
    else process.env.MIN_SUPPORTED_BUILD_IOS = prev;
  }
});

test("allowReplays defaults to true and updates independently of push preferences", async () => {
  expect(await account("me").getPreferences()).toEqual({
    notifyOnMessages: true,
    notifyOnFriendActivity: true,
    allowReplays: true,
  });

  await account("me").updatePreferences({ allowReplays: false });
  expect(await account("me").getPreferences()).toEqual({
    notifyOnMessages: true,
    notifyOnFriendActivity: true,
    allowReplays: false,
  });

  await account("me").updatePreferences({
    notifyOnMessages: false,
    allowReplays: true,
  });
  expect(await account("me").getPreferences()).toEqual({
    notifyOnMessages: false,
    notifyOnFriendActivity: true,
    allowReplays: true,
  });
});
