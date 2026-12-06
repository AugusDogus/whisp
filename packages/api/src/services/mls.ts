/* eslint-disable unicorn/no-array-sort -- This package targets ES2022; every sorted array is newly allocated. */
import { TRPCError } from "@trpc/server";

import { and, eq, inArray, isNull, or, sql } from "@acme/db";
import type { db } from "@acme/db/client";
import {
  Friendship,
  GroupMember,
  MlsDevice,
  MlsDraft,
  MlsConversation,
  MlsDraftConversation,
} from "@acme/db/schema";

import { Blocking } from "./blocking";
import { ContentAccess } from "./content-access";
import { MlsFailure, type MlsFailureReason } from "./mls-failure";

export type MlsDatabase = Pick<
  typeof db,
  "select" | "insert" | "update" | "delete"
>;

export function mlsConflict(message: string, reason?: MlsFailureReason): never {
  if (reason) MlsFailure.throw("PRECONDITION_FAILED", reason, message);
  throw new TRPCError({ code: "PRECONDITION_FAILED", message });
}

export async function requireDevice(
  database: MlsDatabase,
  userId: string,
  deviceId: string,
) {
  const [device] = await database
    .select()
    .from(MlsDevice)
    .where(
      and(
        eq(MlsDevice.id, deviceId),
        eq(MlsDevice.userId, userId),
        isNull(MlsDevice.revokedAt),
      ),
    );
  if (!device)
    mlsConflict(
      "This encryption device is unavailable. Register this device before sending or opening whisps.",
      "device_unavailable",
    );
  return device;
}

export function sharingForbidden(): never {
  return MlsFailure.throw(
    "FORBIDDEN",
    "sharing_restricted",
    "Accept the current Terms of Service in Profile before sharing. If you already have, your account may be suspended; contact augie@luebbers.email.",
  );
}

export async function resolveRecipients(
  database: MlsDatabase,
  senderId: string,
  input: { recipients?: string[]; groupId?: string },
) {
  if (input.groupId) {
    // Blocked or suspended members get no keys or delivery for this whisp.
    const members = await database
      .select()
      .from(GroupMember)
      .where(
        and(
          eq(GroupMember.groupId, input.groupId),
          or(
            eq(GroupMember.userId, senderId),
            and(
              Blocking.allowed(senderId, GroupMember.userId),
              ContentAccess.notSuspended(GroupMember.userId),
            ),
          ),
        ),
      );
    if (!members.some((m) => m.userId === senderId))
      mlsConflict(
        "You are no longer a member of this group. Refresh your groups before sending.",
        "recipients_changed",
      );
    const recipients = [
      ...new Set(members.map((m) => m.userId).filter((id) => id !== senderId)),
    ].sort();
    if (!recipients.length || recipients.length > 100)
      mlsConflict("Encrypted whisps require 1 to 100 recipients.");
    return recipients;
  }
  const recipients = [...new Set(input.recipients ?? [])].sort();
  const allowSelfMessages = process.env.ALLOW_SELF_MESSAGES === "true";
  if (recipients.includes(senderId) && !allowSelfMessages)
    mlsConflict(
      "Sending to yourself is disabled on this server. Your whisp is still queued. Reopen whisp after self-send is enabled to retry.",
    );
  if (
    allowSelfMessages &&
    recipients.length === 1 &&
    recipients[0] === senderId
  )
    return recipients;
  const friend = sql`case when ${Friendship.userIdA} = ${senderId} then ${Friendship.userIdB} else ${Friendship.userIdA} end`;
  const friends = await database
    .select()
    .from(Friendship)
    .where(
      and(
        or(eq(Friendship.userIdA, senderId), eq(Friendship.userIdB, senderId)),
        Blocking.allowed(senderId, friend),
        ContentAccess.notSuspended(friend),
      ),
    );
  const friendIds = new Set(
    friends.map((f) => (f.userIdA === senderId ? f.userIdB : f.userIdA)),
  );
  if (allowSelfMessages) friendIds.add(senderId);
  if (
    !recipients.length ||
    recipients.length > 100 ||
    recipients.some((id) => !friendIds.has(id))
  )
    mlsConflict(
      "Choose 1 to 100 current friends before sending a whisp.",
      "recipients_changed",
    );
  return recipients;
}

export async function conversationUsers(
  database: MlsDatabase,
  conversation: typeof MlsConversation.$inferSelect,
) {
  if (!conversation.groupId) return conversation.users;
  const members = await database
    .select()
    .from(GroupMember)
    .where(eq(GroupMember.groupId, conversation.groupId));
  return [...new Set(members.map((m) => m.userId))].sort();
}

export async function conversationRoster(
  database: MlsDatabase,
  users: string[],
) {
  const devices = users.length
    ? await database
        .select()
        .from(MlsDevice)
        .where(
          and(inArray(MlsDevice.userId, users), isNull(MlsDevice.revokedAt)),
        )
    : [];
  return validateRoster(users, devices);
}

function validateRoster(
  users: string[],
  devices: (typeof MlsDevice.$inferSelect)[],
) {
  if (users.some((userId) => !devices.some((d) => d.userId === userId)))
    mlsConflict(
      "A member has not registered an encryption device. Ask them to open the latest whisp app, then retry.",
      "recipient_update_required",
    );
  if (devices.length > 200)
    mlsConflict("This conversation exceeds 200 encryption devices.");
  return devices
    .map((d) => ({
      deviceId: d.id,
      userId: d.userId,
      signatureKey: d.signatureKey,
    }))
    .sort((a, b) => a.deviceId.localeCompare(b.deviceId));
}

/** Direct recipient of a canonical one-to-one (or self) conversation. */
export function directRecipient(users: string[], senderId: string) {
  return users.find((userId) => userId !== senderId) ?? senderId;
}

/**
 * Group drafts deliver only when their single conversation is sealed. Direct
 * drafts deliver to every sealed recipient; unsealed recipients (for example,
 * a friend who has not upgraded yet) are skipped without blocking the rest.
 */
export async function validateDraft(
  database: MlsDatabase,
  senderId: string,
  draftId: string,
) {
  const [row] = await database
    .select({
      draft: MlsDraft,
      device: MlsDevice,
      sharingAllowed:
        sql<boolean>`${ContentAccess.sharingAllowed(senderId)}`.mapWith(
          Boolean,
        ),
    })
    .from(MlsDraft)
    .leftJoin(
      MlsDevice,
      and(
        eq(MlsDevice.id, MlsDraft.senderDeviceId),
        eq(MlsDevice.userId, senderId),
        isNull(MlsDevice.revokedAt),
      ),
    )
    .where(and(eq(MlsDraft.id, draftId), eq(MlsDraft.senderId, senderId)));
  const draft = row?.draft;
  if (!draft || draft.failure || draft.expiresAt <= new Date())
    mlsConflict(
      "This encrypted upload expired or is incomplete. Send the whisp again.",
      "expired",
    );
  if (!row?.device)
    mlsConflict(
      "This encryption device is unavailable. Register this device before sending or opening whisps.",
      "device_unavailable",
    );
  if (!row.sharingAllowed) sharingForbidden();
  const current = await resolveRecipients(database, senderId, {
    recipients: draft.recipients,
    groupId: draft.groupId ?? undefined,
  });
  if (JSON.stringify(current) !== JSON.stringify(draft.recipients))
    mlsConflict(
      "The recipients changed while uploading, for example someone left the group or a block was added. Send again to encrypt for the current recipients.",
      "recipients_changed",
    );
  // Read sealed receipts and current rosters in batches. Every conversation
  // still validates its own users and device limit before delivery is accepted.
  const rows = await database
    .select({ conversation: MlsConversation, sealed: MlsDraftConversation })
    .from(MlsConversation)
    .leftJoin(
      MlsDraftConversation,
      and(
        eq(MlsDraftConversation.conversationId, MlsConversation.id),
        eq(MlsDraftConversation.draftId, draft.id),
      ),
    )
    .where(inArray(MlsConversation.id, draft.conversationIds));
  const groupIds = [
    ...new Set(
      rows.flatMap(({ conversation }) =>
        conversation.groupId ? [conversation.groupId] : [],
      ),
    ),
  ];
  const members = groupIds.length
    ? await database
        .select()
        .from(GroupMember)
        .where(inArray(GroupMember.groupId, groupIds))
    : [];
  const conversations = new Map(
    rows.map((entry) => [
      entry.conversation.id,
      {
        ...entry,
        users: entry.conversation.groupId
          ? [
              ...new Set(
                members
                  .filter(
                    (member) => member.groupId === entry.conversation.groupId,
                  )
                  .map((member) => member.userId),
              ),
            ].sort()
          : entry.conversation.users,
      },
    ]),
  );
  const allUsers = [
    ...new Set([...conversations.values()].flatMap((entry) => entry.users)),
  ];
  const devices = allUsers.length
    ? await database
        .select()
        .from(MlsDevice)
        .where(
          and(inArray(MlsDevice.userId, allUsers), isNull(MlsDevice.revokedAt)),
        )
    : [];
  // Historical ciphertext cannot be recalled. Reject delivery if the active
  // roster changed after sealing, even before another device commits the change.
  const sealedRecipients: string[] = [];
  const pendingRecipients: string[] = [];
  for (const conversationId of draft.conversationIds) {
    const entry = conversations.get(conversationId);
    if (!entry)
      mlsConflict(
        "The encrypted conversation is unavailable. Refresh and retry.",
      );
    const recipient = draft.groupId
      ? undefined
      : directRecipient(entry.users, senderId);
    if (!entry.sealed) {
      if (recipient === undefined)
        mlsConflict(
          "This whisp is not encrypted for every conversation yet. Retry the send.",
        );
      pendingRecipients.push(recipient);
      continue;
    }
    const roster = validateRoster(
      entry.users,
      devices.filter((device) => entry.users.includes(device.userId)),
    );
    if (JSON.stringify(roster) !== JSON.stringify(entry.sealed.members))
      mlsConflict(
        "Recipient devices changed while uploading. Send the whisp again.",
        "recipients_changed",
      );
    if (recipient !== undefined) sealedRecipients.push(recipient);
  }
  if (draft.groupId)
    return {
      ...draft,
      sealedRecipients: draft.recipients,
      pendingRecipients,
    };
  if (!sealedRecipients.length)
    mlsConflict(
      "This whisp is not encrypted for any recipient yet. Retry the send.",
    );
  return {
    ...draft,
    sealedRecipients: sealedRecipients.sort(),
    pendingRecipients: pendingRecipients.sort(),
  };
}
