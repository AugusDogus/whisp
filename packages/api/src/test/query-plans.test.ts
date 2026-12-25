import { createClient } from "@libsql/client";
import { afterAll, expect, test } from "bun:test";

// Applies every migration in journal order to a disposable in-memory database,
// then checks that the hot lookups use an index instead of scanning a table.
const client = createClient({ url: ":memory:" });
const journal = (await Bun.file(
  new URL("../../../db/drizzle/meta/_journal.json", import.meta.url),
).json()) as { entries: { tag: string }[] };
for (const { tag } of journal.entries)
  await client.executeMultiple(
    await Bun.file(
      new URL(`../../../db/drizzle/${tag}.sql`, import.meta.url),
    ).text(),
  );
afterAll(() => client.close());

async function plan(statement: string) {
  const rows = await client.execute(`EXPLAIN QUERY PLAN ${statement}`);
  return rows.rows.map((row) => String(row.detail)).join("\n");
}

const cases: [name: string, statement: string, index: string][] = [
  [
    "friend list, sender on either side",
    "SELECT * FROM friendship WHERE userIdA = 'u' OR userIdB = 'u'",
    "friendship_userIdB_idx",
  ],
  [
    "live devices of users",
    "SELECT * FROM mls_device WHERE userId IN ('a', 'b') AND revokedAt IS NULL",
    "mls_device_userId_revokedAt_idx",
  ],
  [
    "drafts of a sending device",
    "SELECT * FROM mls_draft WHERE senderId = 'u' AND senderDeviceId = 'd'",
    "mls_draft_senderDeviceId_senderId_idx",
  ],
  [
    "sealed receipts of a draft",
    "SELECT * FROM mls_draft_conversation WHERE draftId = 'd' AND conversationId = 'c'",
    "mls_draft_conversation_draftId_conversationId_idx",
  ],
  [
    "receipts of a conversation",
    "SELECT * FROM mls_draft_conversation WHERE conversationId = 'c'",
    "mls_draft_conversation_conversationId_idx",
  ],
  [
    "pending Welcomes of a device",
    "SELECT * FROM mls_welcome WHERE deviceId = 'd' AND conversationId = 'c'",
    "mls_welcome_deviceId_conversationId_idx",
  ],
  [
    "incomplete invitations",
    "SELECT * FROM mls_welcome WHERE conversationId IN ('a', 'b')",
    "mls_welcome_conversationId_idx",
  ],
  [
    "operation settle",
    "SELECT * FROM mls_operation WHERE deviceId = 'd'",
    "mls_operation_deviceId_idx",
  ],
  [
    "keys claimed by operations",
    "SELECT * FROM mls_key_package WHERE operationId IN (SELECT id FROM mls_operation WHERE revision IS NULL)",
    "mls_key_package_operationId_idx",
  ],
  [
    "one recipient's delivery of a message",
    "SELECT readAt FROM message_delivery WHERE messageId = 'm' AND recipientId = 'u'",
    "COVERING INDEX message_delivery_messageId_recipientId_readAt_idx",
  ],
  [
    "friend search by Discord username",
    "SELECT id FROM user WHERE lower(discordUsername) = lower('Name')",
    "user_discordUsername_lower_idx",
  ],
];

for (const [name, statement, index] of cases)
  test(`${name} uses ${index}`, async () => {
    expect(await plan(statement)).toContain(index);
  });

test("MLS retention reads only the conversation's drafts and each one's own delivery", async () => {
  const { retainedMlsMessages } = await import("../services/mls-retention");
  const { drizzle } = await import("drizzle-orm/libsql");
  const schema = await import("@acme/db/schema");
  let statement = "";
  const database = drizzle({
    client,
    schema,
    logger: { logQuery: (query) => (statement = query) },
  });
  await retainedMlsMessages(database, "c", "u");
  const detail = await plan(
    statement.replaceAll("?", "'x'").replace(/> 'x'/, "> 0"),
  );
  expect(detail).toContain("mls_draft_conversation_conversationId_idx");
  expect(detail).toContain(
    "COVERING INDEX message_delivery_messageId_recipientId_readAt_idx",
  );
  expect(detail).not.toMatch(/SCAN (mls_draft|message_delivery)\b/);
});

// SQLite's plan depends on how many values are listed, so use a send that
// reaches many devices. KeyPackages of every user share one table.
test("sending to many devices never reads every user's KeyPackages", async () => {
  const { reserveKeyPackages } = await import("../services/mls-operation");
  const { suiteDevices } = await import("../services/mls-preparation");
  const { drizzle } = await import("drizzle-orm/libsql");
  const schema = await import("@acme/db/schema");
  let statement = "";
  const database = drizzle({
    client,
    schema,
    logger: { logQuery: (query) => (statement = query) },
  });
  const many = Array.from({ length: 11 }, (_, index) => `id-${index}`);

  await reserveKeyPackages(database, many, "operation");
  expect(await plan(statement.replaceAll("?", "'x'"))).toContain(
    "SEARCH mls_key_package USING INDEX sqlite_autoindex_mls_key_package_1 (id=?)",
  );

  await suiteDevices(database, many, "device");
  const devices = await plan(statement.replaceAll("?", "'x'"));
  expect(devices).toContain("mls_key_package_device_idx (deviceId=?)");
  expect(devices).not.toMatch(/SCAN mls_(key_package|device)\b/);
});
