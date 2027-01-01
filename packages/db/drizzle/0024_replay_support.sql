ALTER TABLE `friend_receipt` ADD `replayedAt` integer;--> statement-breakpoint
ALTER TABLE `user` ADD `allowReplays` integer DEFAULT true NOT NULL;--> statement-breakpoint
CREATE TRIGGER list_version_receipt_replayed AFTER UPDATE OF replayedAt ON friend_receipt
WHEN OLD.replayedAt IS NULL AND NEW.replayedAt IS NOT NULL
BEGIN
  UPDATE list_version SET version = version + 1
  WHERE userId IN (
    SELECT userIdA FROM friendship WHERE id = NEW.friendshipId
    UNION
    SELECT userIdB FROM friendship WHERE id = NEW.friendshipId
  );
END;
