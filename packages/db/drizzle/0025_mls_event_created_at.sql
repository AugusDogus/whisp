ALTER TABLE `mls_event` ADD `createdAt` integer;--> statement-breakpoint
CREATE INDEX `mls_event_createdAt_idx` ON `mls_event` (`createdAt`);