-- The Expo app's debug background upload test screen and its upload route are
-- gone, and account deletion no longer reads this table. Queue every remaining
-- file for UploadThing deletion and empty the table, but keep it: the API that
-- is live while this runs still selects from it during account deletion.
-- A later migration drops it once a deployment without that read is live.
INSERT OR IGNORE INTO `file_deletion` (`fileKey`, `createdAt`) SELECT `fileKey`, unixepoch() FROM `background_upload_test_file`;--> statement-breakpoint
DELETE FROM `background_upload_test_file`;
