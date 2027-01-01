import { sql } from "drizzle-orm";
import { index, uniqueIndex, sqliteTable } from "drizzle-orm/sqlite-core";
import { createInsertSchema } from "drizzle-zod";
import { z } from "zod/v4";

import { session, user } from "./auth-schema";

export * from "./auth-schema";
export * from "./safety-schema";

export const PreviewPushTokenReset = sqliteTable(
  "preview_push_token_reset",
  (t) => ({
    scope: t.text().primaryKey(),
  }),
);

// Only preview deployments use these tables. Production clones have no ownership
// entries, so previews cannot delete files inherited from the source database.
export const PreviewUploadControl = sqliteTable(
  "preview_upload_control",
  (t) => ({
    scope: t.text().primaryKey(),
    state: t.text({ enum: ["open", "closed"] }).notNull(),
  }),
);

export const PreviewUpload = sqliteTable("preview_upload", (t) => ({
  fileKey: t.text().primaryKey(),
  customId: t.text().notNull(),
}));

// Friend relationships and messaging (ephemeral media)

// Push notification tokens for multiple devices
export const PushToken = sqliteTable(
  "push_token",
  (t) => ({
    id: t
      .text()
      .notNull()
      .primaryKey()
      .$defaultFn(() => crypto.randomUUID()),
    userId: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    // Null only for legacy registrations, which cannot receive notifications.
    sessionId: t.text().references(() => session.id, { onDelete: "cascade" }),
    token: t.text().notNull().unique(),
    // platform: 'ios' | 'android' | 'web'
    platform: t.text().notNull(),
    // The native install's encryption device (mls_device.id). New-whisp
    // pushes skip devices that cannot open the whisp yet; null (Expo and
    // older clients) is notified for every whisp.
    deviceId: t.text(),
    // Marketing version + build reported by this install (e.g. "0.4.29 (1038)").
    // Null for Expo and pre-version-tracking clients.
    appVersion: t.text(),
    // Numeric build / versionCode used to detect outdated installs for push swaps.
    appBuild: t.integer(),
    createdAt: t
      .integer({ mode: "timestamp" })
      .$defaultFn(() => new Date())
      .notNull(),
    updatedAt: t.integer({ mode: "timestamp" }).$onUpdateFn(() => new Date()),
  }),
  (table) => [
    index("push_token_userId_idx").on(table.userId),
    index("push_token_sessionId_idx").on(table.sessionId),
  ],
);

export const FriendRequest = sqliteTable(
  "friend_request",
  (t) => ({
    id: t
      .text()
      .notNull()
      .primaryKey()
      .$defaultFn(() => crypto.randomUUID()),
    fromUserId: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    toUserId: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    // status: 'pending' | 'accepted' | 'declined' | 'cancelled'
    status: t.text().notNull(),
    createdAt: t
      .integer({ mode: "timestamp" })
      .$defaultFn(() => new Date())
      .notNull(),
    updatedAt: t.integer({ mode: "timestamp" }).$onUpdateFn(() => new Date()),
  }),
  (table) => [
    index("friend_request_fromUserId_toUserId_idx").on(
      table.fromUserId,
      table.toUserId,
    ),
    index("friend_request_toUserId_status_idx").on(
      table.toUserId,
      table.status,
    ),
  ],
);

export const Friendship = sqliteTable(
  "friendship",
  (t) => ({
    id: t
      .text()
      .notNull()
      .primaryKey()
      .$defaultFn(() => crypto.randomUUID()),
    // Store a normalized pair (lexicographically sorted in app code)
    userIdA: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    userIdB: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    createdAt: t
      .integer({ mode: "timestamp" })
      .$defaultFn(() => new Date())
      .notNull(),
    // Streak tracking - counts consecutive UTC days where both users send
    currentStreak: t.integer().notNull().default(0),
    lastActivityTimestampA: t.integer({ mode: "timestamp" }), // Full timestamp for userA's last activity
    lastActivityTimestampB: t.integer({ mode: "timestamp" }), // Full timestamp for userB's last activity
    streakUpdatedAt: t.integer({ mode: "timestamp" }),
  }),
  (table) => [
    index("friendship_userIdA_userIdB_idx").on(table.userIdA, table.userIdB),
    // Friend lists match either side of the pair (userIdA = ? OR userIdB = ?).
    index("friendship_userIdB_idx").on(table.userIdB),
  ],
);

// Kept separately from message storage so neither media nor MLS records live
// longer for history. Both tables are scoped to the current friendship.
export const FriendTotals = sqliteTable("friend_totals", (t) => ({
  friendshipId: t
    .text()
    .primaryKey()
    .references(() => Friendship.id, { onDelete: "cascade" }),
  sentA: t.integer().notNull(),
  sentB: t.integer().notNull(),
  bestStreak: t.integer().notNull().default(0),
}));

export const FriendReceipt = sqliteTable(
  "friend_receipt",
  (t) => ({
    deliveryId: t.text().primaryKey(),
    friendshipId: t
      .text()
      .notNull()
      .references(() => Friendship.id, { onDelete: "cascade" }),
    fromA: t.integer({ mode: "boolean" }).notNull(),
    sentAt: t.integer({ mode: "timestamp" }).notNull(),
    openedAt: t.integer({ mode: "timestamp" }),
    replayedAt: t.integer({ mode: "timestamp" }),
  }),
  (table) => [
    index("friend_receipt_page_idx").on(
      table.friendshipId,
      table.sentAt,
      table.deliveryId,
    ),
    index("friend_receipt_expiry_idx").on(table.sentAt),
  ],
);

export const Group = sqliteTable("group", (t) => ({
  id: t
    .text()
    .notNull()
    .primaryKey()
    .$defaultFn(() => crypto.randomUUID()),
  name: t.text().notNull(),
  createdById: t
    .text()
    .notNull()
    .references(() => user.id, { onDelete: "cascade" }),
  createdAt: t
    .integer({ mode: "timestamp" })
    .$defaultFn(() => new Date())
    .notNull(),
}));

export const GroupMember = sqliteTable(
  "group_member",
  (t) => ({
    id: t
      .text()
      .notNull()
      .primaryKey()
      .$defaultFn(() => crypto.randomUUID()),
    groupId: t
      .text()
      .notNull()
      .references(() => Group.id, { onDelete: "cascade" }),
    userId: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    joinedAt: t
      .integer({ mode: "timestamp" })
      .$defaultFn(() => new Date())
      .notNull(),
  }),
  (table) => [
    index("group_member_groupId_userId_idx").on(table.groupId, table.userId),
    index("group_member_userId_idx").on(table.userId),
  ],
);

export const Message = sqliteTable(
  "message",
  (t) => ({
    id: t
      .text()
      .notNull()
      .primaryKey()
      .$defaultFn(() => crypto.randomUUID()),
    senderId: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    groupId: t.text().references(() => Group.id, { onDelete: "cascade" }),
    fileUrl: t.text().notNull(),
    // Store UploadThing file key for deletion when all recipients have read
    fileKey: t.text(),
    mimeType: t.text(),
    // Store base64-encoded thumbhash for image/video preview
    thumbhash: t.text(),
    createdAt: t
      .integer({ mode: "timestamp" })
      .$defaultFn(() => new Date())
      .notNull(),
    deletedAt: t.integer({ mode: "timestamp" }),
  }),
  (table) => [
    index("message_senderId_idx").on(table.senderId),
    index("message_groupId_deletedAt_createdAt_idx").on(
      table.groupId,
      table.deletedAt,
      table.createdAt,
    ),
  ],
);

export const MessageDelivery = sqliteTable(
  "message_delivery",
  (t) => ({
    id: t
      .text()
      .notNull()
      .primaryKey()
      .$defaultFn(() => crypto.randomUUID()),
    messageId: t
      .text()
      .notNull()
      .references(() => Message.id, { onDelete: "cascade" }),
    recipientId: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    groupId: t.text().references(() => Group.id, { onDelete: "cascade" }),
    createdAt: t
      .integer({ mode: "timestamp" })
      .$defaultFn(() => new Date())
      .notNull(),
    readAt: t.integer({ mode: "timestamp" }),
    // Only the winning device's in-flight display request can retry a lost response.
    viewClaim: t.text(),
  }),
  (table) => [
    index("message_delivery_recipientId_readAt_idx").on(
      table.recipientId,
      table.readAt,
    ),
    index("message_delivery_messageId_readAt_idx").on(
      table.messageId,
      table.readAt,
    ),
    // One recipient's delivery of a message (MLS retention, view claims),
    // covering its read state.
    index("message_delivery_messageId_recipientId_readAt_idx").on(
      table.messageId,
      table.recipientId,
      table.readAt,
    ),
    index("message_delivery_recipientId_groupId_readAt_idx").on(
      table.recipientId,
      table.groupId,
      table.readAt,
    ),
  ],
);

// No longer read or written: the Expo debug upload screen and its route are
// gone, and 0012 queued every remaining file for deletion. Kept because the API
// deployed before 0012 still reads it during account deletion. Drop it in a
// later migration, merged once a deployment without that read is live.
export const BackgroundUploadTestFile = sqliteTable(
  "background_upload_test_file",
  (t) => ({
    id: t
      .text()
      .notNull()
      .primaryKey()
      .$defaultFn(() => crypto.randomUUID()),
    userId: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    fileKey: t.text().notNull().unique(),
    fileUrl: t.text().notNull(),
    originalFileName: t.text().notNull(),
    mimeType: t.text(),
    createdAt: t
      .integer({ mode: "timestamp" })
      .$defaultFn(() => new Date())
      .notNull(),
  }),
  (table) => [
    index("background_upload_test_file_userId_createdAt_idx").on(
      table.userId,
      table.createdAt,
    ),
  ],
);

export const CreateFriendRequestSchema = createInsertSchema(FriendRequest, {
  status: z
    .enum(["pending", "accepted", "declined", "cancelled"])
    .default("pending"),
}).omit({ id: true, createdAt: true, updatedAt: true });

export const CreateMessageSchema = createInsertSchema(Message).omit({
  id: true,
  createdAt: true,
  deletedAt: true,
});

// Waitlist for landing page
export const Waitlist = sqliteTable("waitlist", (t) => ({
  id: t
    .text()
    .notNull()
    .primaryKey()
    .$defaultFn(() => crypto.randomUUID()),
  userId: t
    .text()
    .notNull()
    .unique()
    .references(() => user.id, { onDelete: "cascade" }),
  createdAt: t
    .integer({ mode: "timestamp" })
    .$defaultFn(() => new Date())
    .notNull(),
}));

// Counts the changes to one user's polled lists (`messages.listVersion`). The
// list_version_* triggers of migrations 0020 and 0021 write it, so cascades and servers
// of other versions move it too; only `groups.addMembers` adds to them.
// Rebuilding a table drops its triggers: a migration that does must create
// them again.
export const ListVersion = sqliteTable("list_version", (t) => ({
  userId: t
    .text()
    .primaryKey()
    .references(() => user.id, { onDelete: "cascade" }),
  version: t.integer().notNull().default(0),
}));

// MLS device keys are immutable. Reinstalls register a new device; revoked
// devices cannot receive future whisps. The server never stores private keys.
export type ReceiptPublicKey = { publicKey: string; signature: string };
export type ReceiptCopy = { deviceId: string; ciphertext: string };

export const MlsDevice = sqliteTable(
  "mls_device",
  (t) => ({
    id: t.text().primaryKey(),
    name: t.text(),
    userId: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    signatureKey: t.text().notNull(),
    // ML-DSA-87 public signing key for CNSA 2.0 (`0x0906`) conversations.
    // Null for Expo and pre-CNSA native devices; immutable once set.
    pqSignatureKey: t.text(),
    receiptKey: t.text({ mode: "json" }).$type<ReceiptPublicKey>(),
    createdAt: t.integer({ mode: "timestamp" }).notNull(),
    revokedAt: t.integer({ mode: "timestamp" }),
    // Union of the MLS suites this device has published KeyPackages for. Only
    // grows: a device identity never loses a capability (docs/native/pq-mls.md).
    ciphersuites: t
      .text({ mode: "json" })
      .$type<MlsCiphersuiteCode[]>()
      .notNull()
      .default([1]),
  }),
  (t) => [
    // Every roster, readiness and friend-list read filters a user's live devices.
    index("mls_device_userId_revokedAt_idx").on(t.userId, t.revokedAt),
  ],
);

/**
 * MLS codepoints:
 * - `0x0001`: classical X25519 + Ed25519
 * - `0x004F`: hybrid X-Wing + Ed25519 (draft)
 * - `0x0906`: NSA CNSA 2.0 ML-KEM-1024 + AES-256-GCM + SHA-512 + ML-DSA-87 (draft)
 */
export type MlsCiphersuiteCode = 0x0001 | 0x004f | 0x0906;
/** A post-quantum scope legitimately replaced by a classical conversation. */
export type MlsDowngrade = {
  previousConversationId: string;
  previousCiphersuite: MlsCiphersuiteCode;
  classicalDeviceIds: string[];
};

export type MlsMember = {
  deviceId: string;
  userId: string;
  signatureKey: string;
};
export type MlsLogEntry =
  | { kind: "commit"; data: string; members: MlsMember[] }
  | {
      kind: "application";
      data: string;
      messageId: string;
      senderId: string;
      senderDeviceId: string;
      groupId: string | null;
    };

export const MlsConversation = sqliteTable("mls_conversation", (t) => ({
  id: t.text().primaryKey(),
  // Canonical direct user pair or application group ID, encoded as JSON.
  scope: t.text().notNull().unique(),
  groupId: t.text(),
  users: t.text({ mode: "json" }).$type<string[]>().notNull(),
  revision: t.integer().notNull().default(0),
  // Maintained by the mls_event_epoch trigger (migration 0005), including writes
  // from older servers. Distinct from the complete event-log cursor.
  epoch: t.integer().notNull().default(0),
  members: t.text({ mode: "json" }).$type<MlsMember[]>().notNull(),
  // Fixed for the group's lifetime; changing it requires a replacement.
  ciphersuite: t.integer().$type<MlsCiphersuiteCode>().notNull().default(1),
  replacesId: t.text(),
  downgrade: t.text({ mode: "json" }).$type<MlsDowngrade>(),
}));
export const MlsOperation = sqliteTable(
  "mls_operation",
  (t) => ({
    id: t.text().primaryKey(),
    conversationId: t
      .text()
      .notNull()
      .references(() => MlsConversation.id, { onDelete: "cascade" }),
    deviceId: t
      .text()
      .notNull()
      .references(() => MlsDevice.id, { onDelete: "cascade" }),
    baseRevision: t.integer().notNull(),
    revision: t.integer(),
    members: t.text({ mode: "json" }).$type<MlsMember[]>().notNull(),
    expiresAt: t.integer({ mode: "timestamp" }).notNull(),
    // Never rewritten (cancellation rewrites expiresAt), so per-day key claim
    // quotas count cancelled operations too. 0 for rows of older servers.
    createdAt: t
      .integer({ mode: "timestamp" })
      .notNull()
      .default(sql`0`),
  }),
  (t) => [
    // Settling by device, and cascades when a device or conversation is removed.
    index("mls_operation_deviceId_idx").on(t.deviceId),
    index("mls_operation_conversationId_idx").on(t.conversationId),
  ],
);
export const MlsKeyPackage = sqliteTable(
  "mls_key_package",
  (t) => ({
    id: t.text().primaryKey(),
    deviceId: t
      .text()
      .notNull()
      .references(() => MlsDevice.id, { onDelete: "cascade" }),
    data: t.text().notNull(),
    // Validated against the suite encoded in `data` when published.
    ciphersuite: t.integer().$type<MlsCiphersuiteCode>().notNull().default(1),
    expiresAt: t.integer({ mode: "timestamp" }).notNull(),
    operationId: t
      .text()
      .references(() => MlsOperation.id, { onDelete: "cascade" }),
    // Reusable when one-time keys run out, so idle devices stay reachable.
    lastResort: t.integer({ mode: "boolean" }).notNull().default(false),
    // A single-use claim of a last-resort key. The device's private key file
    // is named by this source ID, and is kept for later claims.
    sourceId: t.text(),
  }),
  (t) => [
    index("mls_key_package_device_idx").on(t.deviceId, t.operationId),
    // Claims of an operation, pruned last-resort copies and operation cascades.
    index("mls_key_package_operationId_idx").on(t.operationId),
  ],
);
export const MlsEvent = sqliteTable(
  "mls_event",
  (t) => ({
    id: t.text().primaryKey(),
    conversationId: t
      .text()
      .notNull()
      .references(() => MlsConversation.id, { onDelete: "cascade" }),
    sequence: t.integer().notNull(),
    entry: t.text({ mode: "json" }).$type<MlsLogEntry>().notNull(),
    // Null on legacy rows predating 90-day MLS event retention.
    createdAt: t.integer({ mode: "timestamp" }),
  }),
  (t) => [
    uniqueIndex("mls_event_sequence_idx").on(t.conversationId, t.sequence),
    index("mls_event_createdAt_idx").on(t.createdAt),
  ],
);
export const MlsWelcome = sqliteTable(
  "mls_welcome",
  (t) => ({
    keyPackageId: t
      .text()
      .primaryKey()
      .references(() => MlsKeyPackage.id, { onDelete: "cascade" }),
    conversationId: t
      .text()
      .notNull()
      .references(() => MlsConversation.id, { onDelete: "cascade" }),
    deviceId: t
      .text()
      .notNull()
      .references(() => MlsDevice.id, { onDelete: "cascade" }),
    sequence: t.integer().notNull(),
    data: t.text().notNull(),
    members: t.text({ mode: "json" }).$type<MlsMember[]>().notNull(),
    acknowledgedAt: t.integer({ mode: "timestamp" }),
  }),
  (t) => [
    // A device's pending Welcomes, and incomplete invitations per conversation.
    index("mls_welcome_deviceId_conversationId_idx").on(
      t.deviceId,
      t.conversationId,
    ),
    index("mls_welcome_conversationId_idx").on(t.conversationId),
  ],
);
// One independent ciphertext per reading device. A receipt owns the copies,
// so media cleanup cannot remove them and friendship removal erases them.
export const FriendReceiptCopy = sqliteTable(
  "friend_receipt_copy",
  (t) => ({
    deliveryId: t
      .text()
      .notNull()
      .references(() => FriendReceipt.deliveryId, { onDelete: "cascade" }),
    deviceId: t
      .text()
      .notNull()
      .references(() => MlsDevice.id, { onDelete: "cascade" }),
    senderDeviceId: t.text().notNull(),
    ciphertext: t.text().notNull(),
  }),
  (t) => [
    uniqueIndex("friend_receipt_copy_device_delivery").on(
      t.deviceId,
      t.deliveryId,
    ),
    index("friend_receipt_copy_delivery").on(t.deliveryId),
  ],
);

export const MlsDraft = sqliteTable(
  "mls_draft",
  (t) => ({
    id: t.text().primaryKey(),
    senderId: t.text().notNull(),
    senderDeviceId: t
      .text()
      .notNull()
      .references(() => MlsDevice.id, { onDelete: "cascade" }),
    groupId: t.text(),
    recipients: t.text({ mode: "json" }).$type<string[]>().notNull(),
    conversationIds: t.text({ mode: "json" }).$type<string[]>().notNull(),
    receiptIds: t.text({ mode: "json" }).$type<string[]>(),
    expiresAt: t.integer({ mode: "timestamp" }).notNull(),
    completedAt: t.integer({ mode: "timestamp" }),
    failure: t.text(),
  }),
  (t) => [
    // Drafts of one sending device, and device cascades.
    index("mls_draft_senderDeviceId_senderId_idx").on(
      t.senderDeviceId,
      t.senderId,
    ),
  ],
);
export const MlsDraftConversation = sqliteTable(
  "mls_draft_conversation",
  (t) => ({
    id: t.text().primaryKey(),
    draftId: t
      .text()
      .notNull()
      .references(() => MlsDraft.id, { onDelete: "cascade" }),
    conversationId: t
      .text()
      .notNull()
      .references(() => MlsConversation.id, { onDelete: "cascade" }),
    members: t.text({ mode: "json" }).$type<MlsMember[]>().notNull(),
    receiptCopies: t.text({ mode: "json" }).$type<ReceiptCopy[]>(),
  }),
  (t) => [
    // Sealed receipts of a draft, retention by conversation, and cascades.
    index("mls_draft_conversation_draftId_conversationId_idx").on(
      t.draftId,
      t.conversationId,
    ),
    index("mls_draft_conversation_conversationId_idx").on(t.conversationId),
  ],
);

// Rows are immutable decisions: null revision means cancelled, otherwise the
// exact ciphertext was published at that event-log revision. Tombstones prevent
// delayed requests from resurrecting an envelope the sender has discarded.
export const MlsApplicationAttempt = sqliteTable(
  "mls_application_attempt",
  (t) => ({
    id: t.text().primaryKey(),
    // Receipt lifetime follows the conversation log, not expiring upload drafts.
    draftId: t.text().notNull(),
    conversationId: t
      .text()
      .notNull()
      .references(() => MlsConversation.id, { onDelete: "cascade" }),
    deviceId: t
      .text()
      .notNull()
      .references(() => MlsDevice.id, { onDelete: "cascade" }),
    epoch: t.integer().notNull(),
    ciphertextHash: t.text().notNull(),
    revision: t.integer(),
  }),
  // Conversation cascades otherwise scan every attempt.
  (t) => [
    index("mls_application_attempt_conversationId_idx").on(t.conversationId),
  ],
);

// Removed only after the storage provider confirms deletion. No account identity.
export const FileDeletion = sqliteTable(
  "file_deletion",
  (t) => ({
    fileKey: t.text().primaryKey(),
    createdAt: t
      .integer({ mode: "timestamp" })
      .notNull()
      .$defaultFn(() => new Date()),
    // Null means unattempted. Retain original queue age while retries rotate fairly.
    lastAttemptAt: t.integer({ mode: "timestamp" }),
  }),
  (t) => [
    index("file_deletion_attempt_order_idx").on(
      sql`coalesce(${t.lastAttemptAt}, ${t.createdAt})`,
      t.createdAt,
      t.fileKey,
    ),
  ],
);
