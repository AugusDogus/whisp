CREATE TABLE `list_version` (
	`userId` text PRIMARY KEY NOT NULL,
	`version` integer DEFAULT 0 NOT NULL,
	FOREIGN KEY (`userId`) REFERENCES `user`(`id`) ON UPDATE no action ON DELETE cascade
);
--> statement-breakpoint
-- Every user has a row, so the triggers below only update and can never
-- recreate the row of an account being deleted.
CREATE TRIGGER list_version_user AFTER INSERT ON user
BEGIN
  INSERT INTO list_version (userId) VALUES (NEW.id);
END;
--> statement-breakpoint
INSERT INTO `list_version` (`userId`) SELECT `id` FROM `user`;
--> statement-breakpoint
-- A message and its deliveries commit together, so the sender counts once
-- however many recipients there are.
CREATE TRIGGER list_version_message_sent AFTER INSERT ON message
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId = NEW.senderId;
END;
--> statement-breakpoint
-- A group row shows its latest whisp until everyone has opened it.
CREATE TRIGGER list_version_message_finished AFTER UPDATE OF deletedAt ON message
WHEN NEW.groupId IS NOT NULL AND OLD.deletedAt IS NOT NEW.deletedAt
BEGIN
  UPDATE list_version SET version = version + 1
  WHERE userId IN (SELECT userId FROM group_member WHERE groupId = NEW.groupId);
END;
--> statement-breakpoint
CREATE TRIGGER list_version_delivery_sent AFTER INSERT ON message_delivery
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId = NEW.recipientId;
END;
--> statement-breakpoint
CREATE TRIGGER list_version_delivery_opened AFTER UPDATE OF readAt ON message_delivery
WHEN OLD.readAt IS NOT NEW.readAt
BEGIN
  UPDATE list_version SET version = version + 1
  WHERE userId IN (NEW.recipientId, (SELECT senderId FROM message WHERE id = NEW.messageId));
END;
--> statement-breakpoint
CREATE TRIGGER list_version_delivery_removed AFTER DELETE ON message_delivery
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId = OLD.recipientId;
END;
--> statement-breakpoint
-- A sent whisp's key was shared again: devices that could not open it now
-- list it. The first publication precedes the message and matches nothing.
CREATE TRIGGER list_version_key_shared AFTER INSERT ON mls_draft_conversation
BEGIN
  UPDATE list_version SET version = version + 1
  WHERE userId IN (
    SELECT senderId FROM message WHERE id = NEW.draftId
    UNION
    SELECT recipientId FROM message_delivery WHERE messageId = NEW.draftId AND readAt IS NULL
  );
END;
--> statement-breakpoint
-- Whisps sent through an incomplete invitation stay unlisted until the device
-- acknowledges it.
CREATE TRIGGER list_version_device_joined AFTER UPDATE OF acknowledgedAt ON mls_welcome
WHEN OLD.acknowledgedAt IS NULL AND NEW.acknowledgedAt IS NOT NULL
BEGIN
  UPDATE list_version SET version = version + 1
  WHERE userId = (SELECT userId FROM mls_device WHERE id = NEW.deviceId);
END;
--> statement-breakpoint
-- Only the recipient lists a request.
CREATE TRIGGER list_version_request_sent AFTER INSERT ON friend_request
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId = NEW.toUserId;
END;
--> statement-breakpoint
CREATE TRIGGER list_version_request_removed AFTER DELETE ON friend_request
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId = OLD.toUserId;
END;
--> statement-breakpoint
CREATE TRIGGER list_version_friend_added AFTER INSERT ON friendship
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId IN (NEW.userIdA, NEW.userIdB);
END;
--> statement-breakpoint
-- Streaks and last activity, written after the delivery commits.
CREATE TRIGGER list_version_friend_changed AFTER UPDATE ON friendship
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId IN (NEW.userIdA, NEW.userIdB);
END;
--> statement-breakpoint
CREATE TRIGGER list_version_friend_removed AFTER DELETE ON friendship
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId IN (OLD.userIdA, OLD.userIdB);
END;
--> statement-breakpoint
CREATE TRIGGER list_version_blocked AFTER INSERT ON user_block
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId IN (NEW.blockerId, NEW.blockedId);
END;
--> statement-breakpoint
CREATE TRIGGER list_version_unblocked AFTER DELETE ON user_block
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId IN (OLD.blockerId, OLD.blockedId);
END;
--> statement-breakpoint
-- Every member's row shows the member count and avatars.
CREATE TRIGGER list_version_member_added AFTER INSERT ON group_member
BEGIN
  UPDATE list_version SET version = version + 1
  WHERE userId IN (SELECT userId FROM group_member WHERE groupId = NEW.groupId);
END;
--> statement-breakpoint
CREATE TRIGGER list_version_member_removed AFTER DELETE ON group_member
BEGIN
  UPDATE list_version SET version = version + 1
  WHERE userId IN (SELECT OLD.userId UNION SELECT userId FROM group_member WHERE groupId = OLD.groupId);
END;
--> statement-breakpoint
CREATE TRIGGER list_version_group_renamed AFTER UPDATE OF name ON `group`
BEGIN
  UPDATE list_version SET version = version + 1
  WHERE userId IN (SELECT userId FROM group_member WHERE groupId = NEW.id);
END;
