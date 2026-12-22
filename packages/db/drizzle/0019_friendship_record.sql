ALTER TABLE `friend_totals` ADD `bestStreak` integer DEFAULT 0 NOT NULL;
--> statement-breakpoint
-- Both sides must send on the same UTC day. Consecutive days have the
-- same difference between day number and row number. Only retained direct
-- receipts can reconstruct a run that ended before records were tracked.
WITH mutual AS (
  SELECT friendshipId, sentAt / 86400 AS day
  FROM friend_receipt
  GROUP BY friendshipId, sentAt / 86400
  HAVING min(fromA) <> max(fromA)
), runs AS (
  SELECT friendshipId, day - row_number() OVER (PARTITION BY friendshipId ORDER BY day) AS run
  FROM mutual
), lengths AS (
  SELECT friendshipId, count(*) AS days FROM runs GROUP BY friendshipId, run
  UNION ALL
  SELECT id, currentStreak FROM friendship
)
INSERT INTO friend_totals (friendshipId, sentA, sentB, bestStreak)
SELECT friendshipId, 0, 0, max(days) FROM lengths GROUP BY friendshipId HAVING max(days) >= 3
ON CONFLICT(friendshipId) DO UPDATE SET bestStreak = excluded.bestStreak;
--> statement-breakpoint
-- Credit only visible streaks. Keep the record even when a later day resets
-- currentStreak or a previous API deployment writes during rollout.
CREATE TRIGGER friend_streak_record AFTER UPDATE OF currentStreak ON friendship
WHEN NEW.currentStreak >= 3 AND NEW.currentStreak > OLD.currentStreak
BEGIN
  INSERT INTO friend_totals (friendshipId, sentA, sentB, bestStreak)
  VALUES (NEW.id, 0, 0, NEW.currentStreak)
  ON CONFLICT(friendshipId) DO UPDATE SET bestStreak = excluded.bestStreak
  WHERE excluded.bestStreak > friend_totals.bestStreak;
END;
