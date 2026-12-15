import { createClient } from "@libsql/client";
import { afterAll, expect, test } from "bun:test";
import { drizzle } from "drizzle-orm/libsql";

import * as schema from "@acme/db/schema";

import { updateStreaks } from "./update-streak";

const client = createClient({ url: ":memory:" });
let queries = 0;
// Drizzle's logger skips batched statements, so count batches at the client.
let batches = 0;
const batch = client.batch.bind(client);
client.batch = (...args) => {
  batches++;
  return batch(...args);
};
const database = drizzle({
  client,
  schema,
  logger: { logQuery: () => queries++ },
});
await client.executeMultiple(`
  CREATE TABLE friendship (id TEXT PRIMARY KEY, userIdA TEXT, userIdB TEXT, createdAt INTEGER, currentStreak INTEGER, lastActivityTimestampA INTEGER, lastActivityTimestampB INTEGER, streakUpdatedAt INTEGER);
`);
afterAll(() => client.close());

const day = (iso: string) => Math.floor(new Date(iso).getTime() / 1000);

test("one send updates every recipient's streak from its own side with one read and one batched write", async () => {
  // "m" sorts between the friends, so the sender is B for "a" and A for "z".
  await client.executeMultiple(`
    INSERT INTO friendship VALUES
      ('fa', 'a', 'm', 0, 2, ${day("2026-03-11T08:00:00Z")}, NULL, ${day("2026-03-11T09:00:00Z")}),
      ('fz', 'm', 'z', 0, 0, NULL, ${day("2026-03-12T06:00:00Z")}, NULL),
      ('fo', 'a', 'z', 0, 7, NULL, NULL, NULL);
  `);
  queries = 0;
  batches = 0;

  await updateStreaks(
    database,
    "m",
    ["a", "z", "stranger", "a"],
    new Date("2026-03-12T19:00:00Z"),
  );

  expect(queries).toBe(1);
  expect(batches).toBe(1);
  const rows = await client.execute(
    "SELECT id, currentStreak, lastActivityTimestampA AS a, lastActivityTimestampB AS b FROM friendship ORDER BY id",
  );
  expect(
    rows.rows.map(({ id, currentStreak, a, b }) => ({
      id,
      currentStreak,
      a,
      b,
    })),
  ).toEqual([
    // a sent on the 11th only, so m's send on the 12th does not complete a day.
    {
      id: "fa",
      currentStreak: 2,
      a: day("2026-03-11T08:00:00Z"),
      b: day("2026-03-12T19:00:00Z"),
    },
    // z sent earlier on the 12th, so m's send starts the streak.
    { id: "fo", currentStreak: 7, a: null, b: null },
    {
      id: "fz",
      currentStreak: 1,
      a: day("2026-03-12T19:00:00Z"),
      b: day("2026-03-12T06:00:00Z"),
    },
  ]);
});

test("a send with no friend recipients issues no queries", async () => {
  queries = 0;
  batches = 0;
  await updateStreaks(database, "m", ["m"]);
  expect(queries + batches).toBe(0);
});
