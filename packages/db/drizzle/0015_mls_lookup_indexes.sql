CREATE INDEX `friendship_userIdB_idx` ON `friendship` (`userIdB`);--> statement-breakpoint
CREATE INDEX `mls_application_attempt_conversationId_idx` ON `mls_application_attempt` (`conversationId`);--> statement-breakpoint
CREATE INDEX `mls_device_userId_revokedAt_idx` ON `mls_device` (`userId`,`revokedAt`);--> statement-breakpoint
CREATE INDEX `mls_draft_senderDeviceId_senderId_idx` ON `mls_draft` (`senderDeviceId`,`senderId`);--> statement-breakpoint
CREATE INDEX `mls_draft_conversation_draftId_conversationId_idx` ON `mls_draft_conversation` (`draftId`,`conversationId`);--> statement-breakpoint
CREATE INDEX `mls_draft_conversation_conversationId_idx` ON `mls_draft_conversation` (`conversationId`);--> statement-breakpoint
CREATE INDEX `mls_key_package_operationId_idx` ON `mls_key_package` (`operationId`);--> statement-breakpoint
CREATE INDEX `mls_operation_deviceId_idx` ON `mls_operation` (`deviceId`);--> statement-breakpoint
CREATE INDEX `mls_operation_conversationId_idx` ON `mls_operation` (`conversationId`);--> statement-breakpoint
CREATE INDEX `mls_welcome_deviceId_conversationId_idx` ON `mls_welcome` (`deviceId`,`conversationId`);--> statement-breakpoint
CREATE INDEX `mls_welcome_conversationId_idx` ON `mls_welcome` (`conversationId`);