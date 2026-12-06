-- Key claim quotas count operations by creation time, which cancellation never
-- rewrites. Additive only: rows from older deployed servers default to 0 (not
-- counted). Live rows were created OPERATION_TTL_MS (600 s) before expiry;
-- already cancelled rows (expiresAt 0) stay 0.
ALTER TABLE `mls_operation` ADD `createdAt` integer DEFAULT 0 NOT NULL;--> statement-breakpoint
UPDATE `mls_operation` SET `createdAt` = `expiresAt` - 600 WHERE `expiresAt` > 600;
