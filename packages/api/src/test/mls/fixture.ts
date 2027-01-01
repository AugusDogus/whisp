import { createClient } from "@libsql/client";
import { initTRPC } from "@trpc/server";
import { afterAll, beforeEach, mock } from "bun:test";
import { drizzle } from "drizzle-orm/libsql";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import * as schema from "@acme/db/schema";
import { CONTENT_POLICY_VERSION } from "@acme/validators";

const directory = await mkdtemp(join(tmpdir(), "whisp-mls-test-"));
const url = `file:${join(directory, "test.db")}`;
const client = createClient({ url });
// libSQL can keep EXPLAIN DELETE statements active until the connection
// closes, which would block the next transaction on the fixture client.
export async function explainQueryPlan(query: string) {
  const reader = createClient({ url });
  try {
    const plan = await reader.execute({
      sql: `EXPLAIN QUERY PLAN ${query}`,
      args: Array.from(query.matchAll(/\?/g), () => null),
    });
    return plan.rows.map((row) => String(row.detail)).join("\n");
  } finally {
    reader.close();
  }
}

const metrics = { queryCount: 0, keyCleanup: "" };
const db = drizzle({
  client,
  schema,
  logger: {
    logQuery: (query) => {
      metrics.queryCount++;
      if (
        query.startsWith("delete from") &&
        query.includes("mls_key_package") &&
        query.includes("mls_operation")
      )
        metrics.keyCleanup = query;
    },
  },
});
const t = initTRPC
  .context<{
    db: typeof db;
    session: { user: { id: string } };
    afterResponse?: (task: () => Promise<void>) => void;
  }>()
  .create();
mock.module("../../trpc", () => ({
  protectedProcedure: t.procedure,
  sharingProcedure: t.procedure,
}));
const { mlsRouter } = await import("../../router/mls");
const { groupsRouter } = await import("../../router/groups");
const router = t.router(mlsRouter);
type Caller = ReturnType<typeof router.createCaller>;
const groups = t.router(groupsRouter);
type GroupsCaller = ReturnType<typeof groups.createCaller>;
const sender: Caller = router.createCaller({
  db,
  session: { user: { id: "alice" } },
});
/** The sender on a host that keeps work alive after the response. */
function senderWithAfterResponse(
  afterResponse: (task: () => Promise<void>) => void,
): Caller {
  return router.createCaller({
    db,
    session: { user: { id: "alice" } },
    afterResponse,
  });
}
const receiver: Caller = router.createCaller({
  db,
  session: { user: { id: "bob" } },
});
const outsider: Caller = router.createCaller({
  db,
  session: { user: { id: "mallory" } },
});
/** bob's calls to the groups router. */
const receiverGroups: GroupsCaller = groups.createCaller({
  db,
  session: { user: { id: "bob" } },
});
const senderDevice = crypto.randomUUID();
const recipientDevice = crypto.randomUUID();
const signatureKey = Buffer.alloc(32, 1).toString("base64");
const pqSignatureKey = Buffer.alloc(2592, 2).toString("base64");
// The server reads only fixed MLS header fields; clients validate the rest.
function mlsMessage(header: number[], body: string) {
  const bytes = Buffer.alloc(header.length * 2);
  header.forEach((word, index) => bytes.writeUInt16BE(word, index * 2));
  return Buffer.concat([bytes, Buffer.from(body)]).toString("base64");
}
/** Commit, application and classical Welcome bytes. */
const wire = mlsMessage([1, 3, 1], "native-validated-wire");
/** MLSMessage(KeyPackage) with the given suite, unique per call. */
function keyPackage(ciphersuite: schema.MlsCiphersuiteCode = 1) {
  return mlsMessage([1, 5, 1, ciphersuite], crypto.randomUUID());
}
function welcome(ciphersuite: schema.MlsCiphersuiteCode) {
  return mlsMessage([1, 3, ciphersuite], "native-validated-welcome");
}
await client.executeMultiple(`
PRAGMA foreign_keys = ON;
CREATE TABLE user (id TEXT PRIMARY KEY, name TEXT, notifyOnMessages INTEGER);
CREATE TABLE message (id TEXT PRIMARY KEY, senderId TEXT, groupId TEXT, fileUrl TEXT NOT NULL, fileKey TEXT, mimeType TEXT, thumbhash TEXT, createdAt INTEGER, deletedAt INTEGER);
CREATE TABLE friendship (id TEXT PRIMARY KEY, userIdA TEXT, userIdB TEXT, createdAt INTEGER, currentStreak INTEGER, lastActivityTimestampA INTEGER, lastActivityTimestampB INTEGER, streakUpdatedAt INTEGER);
CREATE TABLE group_member (id TEXT PRIMARY KEY, groupId TEXT, userId TEXT, joinedAt INTEGER);
CREATE TABLE message_delivery (id TEXT PRIMARY KEY, messageId TEXT, recipientId TEXT, groupId TEXT, createdAt INTEGER, readAt INTEGER);
`);
await client.executeMultiple(
  await Bun.file(
    new URL("../../../../db/drizzle/0003_mls.sql", import.meta.url),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL(
      "../../../../db/drizzle/0004_mls_device_names.sql",
      import.meta.url,
    ),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL(
      "../../../../db/drizzle/0005_mls_application_epochs.sql",
      import.meta.url,
    ),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL(
      "../../../../db/drizzle/0009_mls_last_resort_keys.sql",
      import.meta.url,
    ),
  ).text(),
);
// Sending requires current terms acceptance and checks blocks and suspensions.
await client.executeMultiple(
  await Bun.file(
    new URL("../../../../db/drizzle/0006_account_safety.sql", import.meta.url),
  ).text(),
);
// Suspension expiry from the account lifecycle migration, which also rebuilds
// tables this minimal schema does not model.
await client.executeMultiple(
  "ALTER TABLE account_suspension ADD expiresAt INTEGER; ALTER TABLE account_suspension ADD enforcementId TEXT;",
);
await client.executeMultiple(
  await Bun.file(
    new URL(
      "../../../../db/drizzle/0010_mls_ciphersuites.sql",
      import.meta.url,
    ),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL(
      "../../../../db/drizzle/0011_mls_operation_created_at.sql",
      import.meta.url,
    ),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL("../../../../db/drizzle/0014_view_claim.sql", import.meta.url),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL("../../../../db/drizzle/0017_friend_history.sql", import.meta.url),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL(
      "../../../../db/drizzle/0018_encrypted_receipts.sql",
      import.meta.url,
    ),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL(
      "../../../../db/drizzle/0022_mls_pq_signature_key.sql",
      import.meta.url,
    ),
  ).text(),
);
await client.executeMultiple(
  await Bun.file(
    new URL(
      "../../../../db/drizzle/0025_mls_event_created_at.sql",
      import.meta.url,
    ),
  ).text(),
);
await client.execute(
  "ALTER TABLE `user` ADD `allowReplays` integer DEFAULT true NOT NULL;",
);
await client.execute("ALTER TABLE friend_receipt ADD replayedAt integer;");
beforeEach(async () => {
  metrics.keyCleanup = "";
  await client.executeMultiple(
    "DELETE FROM message_delivery; DELETE FROM message; DELETE FROM mls_draft; DELETE FROM mls_conversation; DELETE FROM mls_key_package; DELETE FROM mls_device; DELETE FROM friendship; DELETE FROM group_member; DELETE FROM message_delivery; DELETE FROM user; INSERT INTO user (id) VALUES ('alice'), ('bob'), ('mallory');",
  );
  await db.insert(schema.ContentPolicyAcceptance).values(
    ["alice", "bob", "mallory"].map((userId) => ({
      userId,
      version: CONTENT_POLICY_VERSION,
    })),
  );
  await db
    .insert(schema.Friendship)
    .values({ userIdA: "alice", userIdB: "bob" });
  await sender.register({ deviceId: senderDevice, signatureKey });
  await receiver.register({ deviceId: recipientDevice, signatureKey });
  await receiver.publish({
    deviceId: recipientDevice,
    packages: Array.from({ length: 4 }, () => ({
      id: crypto.randomUUID(),
      data: keyPackage(),
    })),
  });
});
afterAll(async () => {
  mock.restore();
  client.close();
  await rm(directory, { recursive: true });
});

async function prepare(groupId?: string) {
  const draft = await sender.prepare({
    deviceId: senderDevice,
    ...(groupId ? { groupId } : { recipients: ["bob"] }),
  });
  const conversation = draft.conversations[0];
  if (!conversation) throw new Error("Missing test conversation");
  return { ...draft, conversationId: conversation.id };
}

async function begin(conversationId: string, revision = 0) {
  const operation = await sender.begin({
    deviceId: senderDevice,
    conversationId,
    revision,
  });
  return {
    operation,
    request: {
      operationId: operation.operationId,
      deviceId: senderDevice,
      commits: [
        {
          data: wire,
          members: operation.members,
          welcome: welcome(operation.ciphersuite),
        },
      ],
      welcomes: operation.packages.map((p) => ({
        keyPackageId: p.keyPackageId,
        commitIndex: 0,
      })),
      ciphertext: wire,
    },
  };
}

export {
  db,
  sender,
  senderWithAfterResponse,
  receiver,
  outsider,
  receiverGroups,
  senderDevice,
  recipientDevice,
  signatureKey,
  pqSignatureKey,
  wire,
  keyPackage,
  welcome,
  prepare,
  begin,
  metrics,
};
