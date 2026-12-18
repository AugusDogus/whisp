CREATE TABLE `friend_receipt` (
	`deliveryId` text PRIMARY KEY NOT NULL,
	`friendshipId` text NOT NULL,
	`fromA` integer NOT NULL,
	`sentAt` integer NOT NULL,
	`openedAt` integer,
	FOREIGN KEY (`friendshipId`) REFERENCES `friendship`(`id`) ON UPDATE no action ON DELETE cascade
);
--> statement-breakpoint
CREATE INDEX `friend_receipt_page_idx` ON `friend_receipt` (`friendshipId`,`sentAt`,`deliveryId`);--> statement-breakpoint
CREATE INDEX `friend_receipt_expiry_idx` ON `friend_receipt` (`sentAt`);--> statement-breakpoint
CREATE TABLE `friend_totals` (
	`friendshipId` text PRIMARY KEY NOT NULL,
	`sentA` integer NOT NULL,
	`sentB` integer NOT NULL,
	FOREIGN KEY (`friendshipId`) REFERENCES `friendship`(`id`) ON UPDATE no action ON DELETE cascade
);

--> statement-breakpoint
-- Count committed deliveries once, even across multiple devices, reshares and
-- claim retries. Expiring a receipt does not decrement the friendship totals.
CREATE TRIGGER friend_receipt_count AFTER INSERT ON friend_receipt
BEGIN
  INSERT INTO friend_totals (friendshipId, sentA, sentB)
  VALUES (NEW.friendshipId, NEW.fromA, 1 - NEW.fromA)
  ON CONFLICT(friendshipId) DO UPDATE SET
    sentA = sentA + excluded.sentA, sentB = sentB + excluded.sentB;
END;
--> statement-breakpoint
-- A release can straddle two versions of the API. Capture the same metadata
-- for both writers without retaining a reference to the file or its keys.
CREATE TRIGGER friend_receipt_sent AFTER INSERT ON message_delivery
WHEN NEW.groupId IS NULL
BEGIN
  INSERT INTO friend_receipt (deliveryId, friendshipId, fromA, sentAt, openedAt)
  SELECT NEW.id, f.id, m.senderId = f.userIdA, m.createdAt, NEW.readAt
  FROM message m JOIN friendship f ON
    (f.userIdA = m.senderId AND f.userIdB = NEW.recipientId) OR
    (f.userIdB = m.senderId AND f.userIdA = NEW.recipientId)
  WHERE m.id = NEW.messageId AND m.groupId IS NULL
  ORDER BY f.createdAt DESC, f.id DESC LIMIT 1;
END;
--> statement-breakpoint
CREATE TRIGGER friend_receipt_opened AFTER UPDATE OF readAt ON message_delivery
WHEN OLD.readAt IS NULL AND NEW.readAt IS NOT NULL
BEGIN
  UPDATE friend_receipt SET openedAt = NEW.readAt WHERE deliveryId = NEW.id;
END;
--> statement-breakpoint
-- Only recoverable deliveries during this friendship can be backfilled.
INSERT OR IGNORE INTO friend_receipt (deliveryId, friendshipId, fromA, sentAt, openedAt)
SELECT d.id, f.id, m.senderId = f.userIdA, m.createdAt, d.readAt
FROM message_delivery d JOIN message m ON m.id = d.messageId
JOIN friendship f ON
  (f.userIdA = m.senderId AND f.userIdB = d.recipientId) OR
  (f.userIdB = m.senderId AND f.userIdA = d.recipientId)
WHERE m.groupId IS NULL AND d.groupId IS NULL AND m.createdAt >= f.createdAt
ORDER BY f.createdAt DESC, f.id DESC;
--> statement-breakpoint
DELETE FROM friend_receipt WHERE sentAt < unixepoch() - 90 * 86400;
