CREATE TABLE `friend_receipt_copy` (
	`deliveryId` text NOT NULL,
	`deviceId` text NOT NULL,
	`senderDeviceId` text NOT NULL,
	`ciphertext` text NOT NULL,
	FOREIGN KEY (`deliveryId`) REFERENCES `friend_receipt`(`deliveryId`) ON UPDATE no action ON DELETE cascade,
	FOREIGN KEY (`deviceId`) REFERENCES `mls_device`(`id`) ON UPDATE no action ON DELETE cascade
);
--> statement-breakpoint
CREATE UNIQUE INDEX `friend_receipt_copy_device_delivery` ON `friend_receipt_copy` (`deviceId`,`deliveryId`);--> statement-breakpoint
CREATE INDEX `friend_receipt_copy_delivery` ON `friend_receipt_copy` (`deliveryId`);--> statement-breakpoint
ALTER TABLE `mls_device` ADD `receiptKey` text;--> statement-breakpoint
ALTER TABLE `mls_draft` ADD `receiptIds` text;--> statement-breakpoint
ALTER TABLE `mls_draft_conversation` ADD `receiptCopies` text;