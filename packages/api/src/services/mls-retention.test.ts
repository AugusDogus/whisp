import { createClient } from "@libsql/client";
import { afterAll, expect, test } from "bun:test";
import { drizzle } from "drizzle-orm/libsql";

import * as schema from "@acme/db/schema";

import { retainedMlsMessages } from "./mls-retention";

const client = createClient({ url: ":memory:" });
const database = drizzle({ client, schema });
afterAll(() => client.close());

await client.executeMultiple(`
  CREATE TABLE mls_draft (id TEXT PRIMARY KEY, recipients TEXT NOT NULL, expiresAt INTEGER NOT NULL, completedAt INTEGER);
  CREATE TABLE mls_draft_conversation (id TEXT PRIMARY KEY, draftId TEXT NOT NULL, conversationId TEXT NOT NULL);
  CREATE TABLE message_delivery (id TEXT PRIMARY KEY, messageId TEXT NOT NULL, recipientId TEXT NOT NULL, readAt INTEGER);
`);

type Delivery = "none" | "unread" | "read" | "read-and-unread" | "other-only";
interface Draft {
  id: string;
  conversation: string;
  delivery: Delivery;
  completed: boolean;
  expired: boolean;
  listed: boolean;
}

const nowSeconds = Math.floor(Date.now() / 1000);
const drafts: Draft[] = [];
for (const delivery of [
  "none",
  "unread",
  "read",
  "read-and-unread",
  "other-only",
] as const)
  for (const completed of [false, true])
    for (const expired of [false, true])
      for (const listed of [false, true])
        for (const conversation of ["c", "other"])
          drafts.push({
            id: crypto.randomUUID(),
            conversation,
            delivery,
            completed,
            expired,
            listed,
          });

for (const draft of drafts) {
  await client.execute({
    sql: "INSERT INTO mls_draft VALUES (?, ?, ?, ?)",
    args: [
      draft.id,
      JSON.stringify(draft.listed ? ["someone", "me"] : ["someone"]),
      draft.expired ? nowSeconds - 60 : nowSeconds + 3600,
      draft.completed ? nowSeconds - 30 : null,
    ],
  });
  await client.execute({
    sql: "INSERT INTO mls_draft_conversation VALUES (?, ?, ?)",
    args: [crypto.randomUUID(), draft.id, draft.conversation],
  });
  type Row = [recipient: string, readAt: number | null];
  const deliveries = (
    {
      none: [],
      unread: [["me", null]],
      read: [["me", nowSeconds]],
      "read-and-unread": [
        ["me", nowSeconds],
        ["me", null],
      ],
      "other-only": [["someone", null]],
    } satisfies Record<Delivery, Row[]>
  )[draft.delivery];
  for (const [recipient, readAt] of deliveries)
    await client.execute({
      sql: "INSERT INTO message_delivery VALUES (?, ?, ?, ?)",
      args: [crypto.randomUUID(), draft.id, recipient, readAt],
    });
}

/** The former in-memory filter, row by joined row. */
function expected(conversation: string, userId: string) {
  return drafts
    .filter((draft) => draft.conversation === conversation)
    .flatMap((draft) => {
      const rows: (number | null)[] = {
        none: [],
        unread: [null],
        read: [nowSeconds],
        "read-and-unread": [nowSeconds, null],
        "other-only": [],
      }[draft.delivery];
      if (rows.length > 0)
        return rows.filter((r) => r === null).map(() => draft.id);
      return !draft.completed &&
        !draft.expired &&
        draft.listed &&
        userId === "me"
        ? [draft.id]
        : [];
    });
}

test("retains unread deliveries and undelivered live drafts that list the user", async () => {
  const retained = await retainedMlsMessages(database, "c", "me");
  const expectedIds = expected("c", "me");
  expect(retained).toHaveLength(expectedIds.length);
  expect(new Set(retained)).toEqual(new Set(expectedIds));
  // Every combination is covered: some retained, some not.
  expect(retained.length).toBeGreaterThan(0);
  expect(retained.length).toBeLessThan(
    drafts.filter((d) => d.conversation === "c").length,
  );
});

test("other conversations and users see none of these drafts", async () => {
  expect(await retainedMlsMessages(database, "missing", "me")).toEqual([]);
  expect(await retainedMlsMessages(database, "c", "nobody")).toEqual([]);
});
