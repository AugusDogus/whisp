import type { TransactionMode } from "@libsql/client";

import { createClient } from "@libsql/client";
import { afterAll, expect, test } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { connect } from "@acme/db/connect";

import { sqldBinary, startSqld } from "../test/sqld";
import { updateStreaks } from "./update-streak";

const createFriendship = `
  CREATE TABLE friendship (id TEXT PRIMARY KEY, userIdA TEXT, userIdB TEXT, createdAt INTEGER, currentStreak INTEGER, lastActivityTimestampA INTEGER, lastActivityTimestampB INTEGER, streakUpdatedAt INTEGER);
`;
// A file, because libSQL drops an in-memory database after a transaction.
const directory = mkdtempSync(join(tmpdir(), "whisp-streak-test-"));
const client = createClient({ url: `file:${join(directory, "test.db")}` });
const queries: string[] = [];
let transactions = 0;
const transaction = client.transaction.bind(client);
client.transaction = (mode?: TransactionMode) => {
  transactions++;
  return transaction(mode);
};
const database = connect(client, {
  logger: { logQuery: (query) => queries.push(query) },
});
await client.executeMultiple(createFriendship);
afterAll(() => {
  client.close();
  rmSync(directory, { recursive: true });
});

const day = (iso: string) => Math.floor(new Date(iso).getTime() / 1000);

test("one send updates every recipient's streak from its own side with one read in one transaction", async () => {
  // "m" sorts between the friends, so the sender is B for "a" and A for "z".
  await client.executeMultiple(`
    INSERT INTO friendship VALUES
      ('fa', 'a', 'm', 0, 2, ${day("2026-03-11T08:00:00Z")}, NULL, ${day("2026-03-11T09:00:00Z")}),
      ('fz', 'm', 'z', 0, 0, NULL, ${day("2026-03-12T06:00:00Z")}, NULL),
      ('fo', 'a', 'z', 0, 7, NULL, NULL, NULL);
  `);
  queries.length = 0;
  transactions = 0;

  await updateStreaks(
    database,
    "m",
    ["a", "z", "stranger", "a"],
    new Date("2026-03-12T19:00:00Z"),
  );

  expect(transactions).toBe(1);
  expect(queries.filter((query) => query.startsWith("select"))).toHaveLength(1);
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
  queries.length = 0;
  transactions = 0;
  await updateStreaks(database, "m", ["m"]);
  expect(queries.length + transactions).toBe(0);
});

test.skipIf(!sqldBinary)(
  "friends whose first sends of the day overlap still get the day credited",
  async () => {
    const sqld = await startSqld(sqldBinary ?? "sqld");
    let reads = 0;
    const bothRead = Promise.withResolvers<void>();
    // Holds each read's response until the other send has read too. A send
    // waiting for the write lock cannot read, so stop holding after a second.
    const overlapping = createClient({
      url: sqld.url,
      fetch: async (request: Request) => {
        const body = await request.clone().text();
        const response = await fetch(request);
        if (body.includes("select")) {
          if (++reads === 2) bothRead.resolve();
          await Promise.race([bothRead.promise, Bun.sleep(1000)]);
        }
        return response;
      },
    });
    try {
      await sqld.client.executeMultiple(`${createFriendship}
        INSERT INTO friendship VALUES
          ('f', 'a', 'b', 0, 10, ${day("2026-03-11T08:00:00Z")}, ${day("2026-03-11T09:00:00Z")}, ${day("2026-03-11T09:00:00Z")});
      `);
      const db = connect(overlapping);
      const now = new Date("2026-03-12T19:00:00Z");
      await Promise.all([
        updateStreaks(db, "a", ["b"], now),
        updateStreaks(db, "b", ["a"], now),
      ]);
      const { rows } = await sqld.client.execute(
        "SELECT currentStreak, streakUpdatedAt FROM friendship",
      );
      expect(rows[0]).toMatchObject({
        currentStreak: 11,
        streakUpdatedAt: day("2026-03-12T19:00:00Z"),
      });
    } finally {
      overlapping.close();
      await sqld.stop();
    }
  },
  30_000,
);
