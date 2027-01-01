import { createClient } from "@libsql/client";
import { afterAll, expect, test } from "bun:test";
import { drizzle } from "drizzle-orm/libsql";

import * as schema from "@acme/db/schema";

import { getLastReceivedMessages, getLastSentMessages } from "./message-status";

const client = createClient({ url: ":memory:" });
let queries = 0;
const database = drizzle({
  client,
  schema,
  logger: { logQuery: () => queries++ },
});
await client.executeMultiple(`
  CREATE TABLE friendship (id TEXT PRIMARY KEY, userIdA TEXT, userIdB TEXT, createdAt INTEGER);
  CREATE TABLE message (id TEXT PRIMARY KEY, senderId TEXT, mimeType TEXT, createdAt INTEGER DEFAULT (unixepoch()), groupId TEXT);
  CREATE TABLE message_delivery (id TEXT PRIMARY KEY, messageId TEXT, recipientId TEXT, groupId TEXT, createdAt INTEGER, readAt INTEGER);
  INSERT INTO friendship VALUES
    ('f', 'me', 'friend', 0), ('o', 'me', 'other', 0), ('m', 'many', 'me', 0),
    ('r', 'me', 'read-only', 0), ('g', 'me', 'group-only', 0),
    ('s', 'me', 'foreign-only', 0), ('x', 'me', 'orphan-only', 0);
`);
await client.executeMultiple(
  await Bun.file(
    new URL("../../../db/drizzle/0017_friend_history.sql", import.meta.url),
  ).text(),
);
await client.execute("ALTER TABLE friend_receipt ADD replayedAt integer;");
await client.executeMultiple(`
  INSERT INTO message (id, senderId, mimeType) VALUES
    ('old-photo', 'me', 'image/jpeg'),
    ('sent-encrypted', 'me', 'application/vnd.whisp.mls.v1'),
    ('received-encrypted', 'friend', 'application/vnd.whisp.mls.v1'),
    ('group-video', 'me', 'video/mp4'),
    ('other-recipient', 'me', 'image/jpeg');
  UPDATE message SET createdAt = createdAt - 1 WHERE id = 'received-encrypted';
  INSERT INTO message_delivery VALUES
    ('a', 'old-photo', 'friend', NULL, 1, NULL),
    ('b', 'sent-encrypted', 'friend', NULL, 2, NULL),
    ('c', 'received-encrypted', 'me', NULL, 3, NULL),
    ('d', 'group-video', 'friend', 'group', 4, NULL),
    ('e', 'other-recipient', 'other', NULL, 5, NULL);
`);
afterAll(() => client.close());

test("sent status batches reads and excludes groups, orphans and other senders", async () => {
  await client.executeMultiple(`
    INSERT INTO message (id, senderId, mimeType) VALUES ('read', 'me', 'image/jpeg'), ('foreign', 'stranger', 'image/jpeg');
    INSERT INTO message_delivery VALUES
      ('read-delivery', 'read', 'read-only', NULL, 6, 7),
      ('foreign-delivery', 'foreign', 'foreign-only', NULL, 6, NULL),
      ('group-only', 'group-video', 'group-only', 'group', 6, NULL),
      ('orphan', 'missing', 'orphan-only', NULL, 6, NULL);
  `);
  queries = 0;
  expect(
    await getLastSentMessages(database, "me", [
      "friend",
      "read-only",
      "foreign-only",
      "group-only",
      "orphan-only",
    ]),
  ).toEqual(
    new Map([
      [
        "friend",
        {
          messageId: "sent-encrypted",
          mimeType: "application/vnd.whisp.mls.v1",
          opened: false,
          replayed: false,
        },
      ],
      [
        "read-only",
        {
          messageId: "read",
          mimeType: "image/jpeg",
          opened: true,
          replayed: false,
        },
      ],
    ]),
  );
  expect(queries).toBe(1);
  queries = 0;
  expect(await getLastSentMessages(database, "me", [])).toEqual(new Map());
  expect(queries).toBe(0);
});

test("latest sent and received lookups pick the newest delivery per friend regardless of insertion order", async () => {
  await client.executeMultiple(`
    INSERT INTO message (id, senderId, mimeType) VALUES
      ('many-1', 'me', 'image/jpeg'), ('many-2', 'me', 'video/mp4'),
      ('many-3', 'me', 'image/jpeg'), ('from-many-1', 'many', 'image/jpeg'),
      ('from-many-2', 'many', 'video/mp4');
    UPDATE message SET createdAt = createdAt - 1 WHERE senderId = 'many' OR id = 'many-1';
    INSERT INTO message_delivery VALUES
      ('m1', 'many-1', 'many', NULL, 10, NULL),
      ('m3', 'many-3', 'many', NULL, 12, 13),
      ('m2', 'many-2', 'many', NULL, 11, NULL),
      ('r1', 'from-many-2', 'me', NULL, 21, NULL),
      ('r2', 'from-many-1', 'me', NULL, 20, NULL);
  `);
  queries = 0;
  expect(await getLastSentMessages(database, "me", ["many", "friend"])).toEqual(
    new Map([
      [
        "many",
        {
          messageId: "many-3",
          mimeType: "image/jpeg",
          opened: true,
          replayed: false,
        },
      ],
      [
        "friend",
        {
          messageId: "sent-encrypted",
          opened: false,
          replayed: false,
          mimeType: "application/vnd.whisp.mls.v1",
        },
      ],
    ]),
  );
  expect(await getLastReceivedMessages(database, "me", ["many"])).toEqual(
    new Map([
      [
        "many",
        { messageId: "from-many-2", mimeType: "video/mp4", replayed: false },
      ],
    ]),
  );
  expect(queries).toBe(2);

  await client.execute(
    "UPDATE friend_receipt SET replayedAt = 30 WHERE deliveryId IN ('m3', 'r1')",
  );
  expect(
    (await getLastSentMessages(database, "me", ["many"])).get("many"),
  ).toEqual({
    messageId: "many-3",
    mimeType: "image/jpeg",
    opened: true,
    replayed: true,
  });
  expect(
    (await getLastReceivedMessages(database, "me", ["many"])).get("many"),
  ).toEqual({
    messageId: "from-many-2",
    mimeType: "video/mp4",
    replayed: true,
  });
});
