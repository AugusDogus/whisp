-- Triggers run once per row, so counting every member from 0020's triggers made
-- creating, extending or deleting a large group quadratic.
DROP TRIGGER IF EXISTS list_version_member_added;
--> statement-breakpoint
-- `groups.addMembers` counts the members who were already there, once.
CREATE TRIGGER list_version_member_added AFTER INSERT ON group_member
BEGIN
  UPDATE list_version SET version = version + 1 WHERE userId = NEW.userId;
END;
--> statement-breakpoint
DROP TRIGGER IF EXISTS list_version_member_removed;
--> statement-breakpoint
-- The remaining members' rows show the member count and avatars. Deleting a
-- group cascades after its row is gone, so then each member counts only once.
CREATE TRIGGER list_version_member_removed AFTER DELETE ON group_member
BEGIN
  UPDATE list_version SET version = version + 1
  WHERE userId IN (
    SELECT OLD.userId
    UNION
    SELECT m.userId FROM `group` g JOIN group_member m ON m.groupId = g.id WHERE g.id = OLD.groupId
  );
END;
