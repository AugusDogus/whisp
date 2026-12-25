import type { Sqld } from "../test/sqld";

// A send to several friends begins one MLS operation per conversation at once.
// Each needs a one-time KeyPackage from the sender's other device, so the
// reservations race for the same rows. Over sqld's HTTP transactions (as in
// production), every transaction starts with BEGIN IMMEDIATE and holds the
// single write lock until COMMIT, so the reservations run one after another
// and each sees the keys the previous ones claimed. Skipped without sqld.
import { initTRPC } from "@trpc/server";
import { afterAll, beforeAll, describe, expect, mock, test } from "bun:test";

import { connect } from "@acme/db/connect";
import * as schema from "@acme/db/schema";
import { CONTENT_POLICY_VERSION } from "@acme/validators";

import { sqldBinary, startSqld } from "../test/sqld";

type Database = ReturnType<typeof connect>;
const t = initTRPC
  .context<{ db: Database; session: { user: { id: string } } }>()
  .create();
mock.module("../trpc", () => ({
  protectedProcedure: t.procedure,
  sharingProcedure: t.procedure,
}));
const { mlsRouter } = await import("./mls");
const router = t.router(mlsRouter);

const signatureKey = Buffer.alloc(32, 1).toString("base64");
function keyPackage() {
  const header = Buffer.alloc(8);
  [1, 5, 1, 1].forEach((word, index) => header.writeUInt16BE(word, index * 2));
  return Buffer.concat([header, Buffer.from(crypto.randomUUID())]).toString(
    "base64",
  );
}
const keys = (count: number) =>
  Array.from({ length: count }, () => ({
    id: crypto.randomUUID(),
    data: keyPackage(),
  }));

const friends = ["bob", "carol", "dave", "erin", "frank", "grace"];

describe.skipIf(!sqldBinary)("parallel fan-out over sqld", () => {
  let sqld: Sqld;
  let db: Database;

  // Longer than the 10 s startSqld waits for the server.
  beforeAll(async () => {
    sqld = await startSqld(sqldBinary ?? "sqld");
    db = connect(sqld.client);
    // The schema of `test/mls/fixture.ts`.
    await sqld.client.executeMultiple(`
CREATE TABLE user (id TEXT PRIMARY KEY, name TEXT, notifyOnMessages INTEGER);
CREATE TABLE message (id TEXT PRIMARY KEY, senderId TEXT, groupId TEXT, fileUrl TEXT NOT NULL, fileKey TEXT, mimeType TEXT, thumbhash TEXT, createdAt INTEGER, deletedAt INTEGER);
CREATE TABLE friendship (id TEXT PRIMARY KEY, userIdA TEXT, userIdB TEXT, createdAt INTEGER, currentStreak INTEGER, lastActivityTimestampA INTEGER, lastActivityTimestampB INTEGER, streakUpdatedAt INTEGER);
CREATE TABLE group_member (id TEXT PRIMARY KEY, groupId TEXT, userId TEXT, joinedAt INTEGER);
CREATE TABLE message_delivery (id TEXT PRIMARY KEY, messageId TEXT, recipientId TEXT, groupId TEXT, createdAt INTEGER, readAt INTEGER);
`);
    for (const migration of [
      "0003_mls.sql",
      "0004_mls_device_names.sql",
      "0005_mls_application_epochs.sql",
      "0009_mls_last_resort_keys.sql",
      "0006_account_safety.sql",
    ])
      await sqld.client.executeMultiple(
        await Bun.file(
          new URL(`../../../db/drizzle/${migration}`, import.meta.url),
        ).text(),
      );
    await sqld.client.executeMultiple(
      "ALTER TABLE account_suspension ADD expiresAt INTEGER; ALTER TABLE account_suspension ADD enforcementId TEXT;",
    );
    for (const migration of [
      "0010_mls_ciphersuites.sql",
      "0011_mls_operation_created_at.sql",
      "0014_view_claim.sql",
      "0018_encrypted_receipts.sql",
      "0022_mls_pq_signature_key.sql",
    ])
      await sqld.client.executeMultiple(
        await Bun.file(
          new URL(`../../../db/drizzle/${migration}`, import.meta.url),
        ).text(),
      );
    const users = ["alice", ...friends];
    await sqld.client.execute(
      `INSERT INTO user (id) VALUES ${users.map((id) => `('${id}')`).join(", ")}`,
    );
    await db
      .insert(schema.ContentPolicyAcceptance)
      .values(
        users.map((userId) => ({ userId, version: CONTENT_POLICY_VERSION })),
      );
    await db
      .insert(schema.Friendship)
      .values(friends.map((userIdB) => ({ userIdA: "alice", userIdB })));
  }, 30_000);

  afterAll(async () => {
    mock.restore();
    await sqld?.stop();
  });

  test("each conversation reserves its own key of the sender's other device", async () => {
    const caller = (id: string) =>
      router.createCaller({ db, session: { user: { id } } });
    const alice = caller("alice");
    const phone = crypto.randomUUID();
    const tablet = crypto.randomUUID();
    await alice.register({ deviceId: phone, signatureKey });
    await alice.register({ deviceId: tablet, signatureKey });
    // Exactly one one-time key per conversation, and no last-resort key: a
    // reservation that missed another's claim would fail the send.
    const tabletKeys = keys(friends.length);
    await alice.publish({ deviceId: tablet, packages: tabletKeys });
    for (const friend of friends) {
      const device = crypto.randomUUID();
      await caller(friend).register({ deviceId: device, signatureKey });
      await caller(friend).publish({ deviceId: device, packages: keys(2) });
    }
    const draft = await alice.prepare({ deviceId: phone, recipients: friends });
    expect(draft.conversations).toHaveLength(friends.length);

    const operations = await Promise.all(
      draft.conversations.map((conversation) =>
        alice.begin({
          deviceId: phone,
          conversationId: conversation.id,
          revision: 0,
        }),
      ),
    );
    const tabletClaims = operations.map((operation) => {
      const claim = operation.packages.filter((p) => p.deviceId === tablet);
      expect(claim).toHaveLength(1);
      return claim[0]?.keyPackageId;
    });
    expect(new Set(tabletClaims)).toEqual(new Set(tabletKeys.map((k) => k.id)));
    expect(await alice.inventory({ deviceId: tablet })).toEqual([]);
  });
});
