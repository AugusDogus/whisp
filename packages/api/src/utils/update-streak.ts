import { and, eq, inArray, or } from "@acme/db";
import type { db as Database } from "@acme/db/client";
import { Friendship } from "@acme/db/schema";

import { calculateStreakUpdate } from "./streak-state";

/**
 * Streak System - Expected Behavior
 * ==================================
 *
 * The streak represents consecutive UTC days where BOTH friends have sent
 * at least one direct message.
 *
 * Rules:
 * 1. A UTC day counts only when both users send at least once that day.
 * 2. Each UTC day can increase the streak at most once.
 * 3. Repeated sends by the same user on the same day never double-count.
 * 4. Missing a UTC day breaks the streak; the next shared day restarts at 1.
 * 5. The streak is tracked internally from day 1, but the UI should only
 *    display it once it reaches 3.
 *
 * Example Timeline:
 * - 2026-03-10 09:00 UTC: Alice sends → streak stays 0 (waiting for Bob)
 * - 2026-03-10 15:00 UTC: Bob sends   → streak becomes 1
 * - 2026-03-10 20:00 UTC: Alice sends → streak stays 1 (day already counted)
 * - 2026-03-11 18:00 UTC: Bob sends   → streak stays 1 (waiting for Alice)
 * - 2026-03-11 22:00 UTC: Alice sends → streak becomes 2
 * - 2026-03-13 12:00 UTC: Bob sends   → streak still appears expired until
 *   Alice also sends on 2026-03-13, at which point it restarts at 1
 */

/**
 * Updates the friendship streaks when a user sends a direct message to
 * `recipientIds`, with one read and one pipeline of writes whatever the number
 * of recipients (sends allow at most 100, so the parameter list stays small).
 *
 * Expected behavior, per recipient with a friendship:
 * - Updates the sender's last activity timestamp
 * - Checks if both users have now sent on the current UTC day
 * - Credits the UTC day once, even if one user sends repeatedly
 * - Increments the streak only when the newly credited day follows the
 *   previous credited UTC day
 * - Restarts at 1 when the newly credited day follows a missed UTC day
 */
export async function updateStreaks(
  db: Pick<typeof Database, "transaction">,
  senderId: string,
  recipientIds: readonly string[],
  now = new Date(),
) {
  const recipients = [...new Set(recipientIds)].filter((id) => id !== senderId);
  if (recipients.length === 0) return;
  // The other friend's send may be updating the same row. The transaction holds
  // the write lock from its start, so the later send reads the earlier one's
  // activity and credits the day.
  await db.transaction(async (tx) => {
    // Pairs are stored lexicographically sorted, so the sender is A or B.
    const friendships = await tx
      .select()
      .from(Friendship)
      .where(
        or(
          and(
            eq(Friendship.userIdA, senderId),
            inArray(Friendship.userIdB, recipients),
          ),
          and(
            eq(Friendship.userIdB, senderId),
            inArray(Friendship.userIdA, recipients),
          ),
        ),
      );

    const updates = friendships.map((friendship) => {
      const isSenderA = friendship.userIdA === senderId;
      const streakUpdate = calculateStreakUpdate({
        currentStreak: friendship.currentStreak,
        streakUpdatedAt: friendship.streakUpdatedAt,
        otherLastTimestamp: isSenderA
          ? friendship.lastActivityTimestampB
          : friendship.lastActivityTimestampA,
        now,
      });
      return tx
        .update(Friendship)
        .set({
          ...(isSenderA
            ? { lastActivityTimestampA: now }
            : { lastActivityTimestampB: now }),
          currentStreak: streakUpdate.newStreak,
          streakUpdatedAt: streakUpdate.updatedAt,
        })
        .where(
          and(
            eq(Friendship.userIdA, friendship.userIdA),
            eq(Friendship.userIdB, friendship.userIdB),
          ),
        );
    });
    await Promise.all(updates);
  });
}
