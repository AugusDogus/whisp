import { createClient } from "@libsql/client";
import { expect, test } from "bun:test";

test("record migration counts mutual UTC days, keeps longer saved streaks and leaves counts intact", async () => {
  const client = createClient({ url: ":memory:" });
  try {
    await client.executeMultiple(`
      CREATE TABLE friendship (id TEXT PRIMARY KEY, currentStreak INTEGER);
      CREATE TABLE friend_totals (friendshipId TEXT PRIMARY KEY, sentA INTEGER, sentB INTEGER);
      CREATE TABLE friend_receipt (friendshipId TEXT, fromA INTEGER, sentAt INTEGER);
      INSERT INTO friendship VALUES ('a', 1), ('b', 12), ('c', 2);
      INSERT INTO friend_totals VALUES ('a', 48, 27);
      INSERT INTO friend_receipt VALUES
        ('a', 0, 1), ('a', 1, 86399), ('a', 1, 150),
        ('a', 0, 86400), ('a', 1, 90000),
        ('a', 0, 172800), ('a', 1, 172801),
        ('a', 0, 259200), ('a', 0, 259201),
        ('a', 0, 345600), ('a', 1, 345601);
    `);
    await client.executeMultiple(
      await Bun.file(
        new URL(
          "../../../db/drizzle/0019_friendship_record.sql",
          import.meta.url,
        ),
      ).text(),
    );
    const result = await client.execute(
      "SELECT * FROM friend_totals ORDER BY friendshipId",
    );
    expect(
      result.rows.map(({ friendshipId, sentA, sentB, bestStreak }) => ({
        friendshipId,
        sentA,
        sentB,
        bestStreak,
      })),
    ).toEqual([
      { friendshipId: "a", sentA: 48, sentB: 27, bestStreak: 3 },
      { friendshipId: "b", sentA: 0, sentB: 0, bestStreak: 12 },
    ]);
  } finally {
    client.close();
  }
});
