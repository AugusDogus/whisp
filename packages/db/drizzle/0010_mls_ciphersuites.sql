-- Existing rows are classical, which is what they are. Additive only: older
-- deployed servers keep inserting rows that default to classical, and the
-- mls_event_epoch trigger (0005) reads none of these columns.
ALTER TABLE `mls_conversation` ADD `ciphersuite` integer DEFAULT 1 NOT NULL;--> statement-breakpoint
ALTER TABLE `mls_conversation` ADD `replacesId` text;--> statement-breakpoint
ALTER TABLE `mls_conversation` ADD `downgrade` text;--> statement-breakpoint
ALTER TABLE `mls_device` ADD `ciphersuites` text DEFAULT '[1]' NOT NULL;--> statement-breakpoint
ALTER TABLE `mls_key_package` ADD `ciphersuite` integer DEFAULT 1 NOT NULL;