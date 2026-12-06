/* eslint-disable unicorn/no-array-sort -- Every sorted array is newly allocated. */
import { and, eq, gt, inArray, isNull } from "@acme/db";
import {
  MlsConversation,
  MlsDevice,
  MlsDraft,
  MlsDraftConversation,
  MlsKeyPackage,
} from "@acme/db/schema";

import { ContentAccess } from "./content-access";
import {
  directRecipient,
  mlsConflict,
  requireDevice,
  resolveRecipients,
  sharingForbidden,
  type MlsDatabase,
} from "./mls";

type Conversation = typeof MlsConversation.$inferSelect;

export function directScope(senderId: string, recipientId: string) {
  return JSON.stringify(["direct", ...[senderId, recipientId].sort()]);
}

function retiredScope(scope: string, id: string) {
  return JSON.stringify(["retired", scope, id]);
}

/** Retiring a session frees its canonical scope, but preserves every old delivery. */
export function hasConversationScope(
  conversation: Conversation,
  scope: string,
) {
  return (
    conversation.scope === scope ||
    conversation.scope === retiredScope(scope, conversation.id)
  );
}

function canSend(conversation: Conversation, deviceId: string) {
  return (
    conversation.revision === 0 ||
    conversation.members.some((m) => m.deviceId === deviceId)
  );
}

/** Caller holds a database transaction across session selection and draft creation. */
export async function prepareMlsDraft(
  tx: MlsDatabase,
  me: string,
  input: {
    deviceId: string;
    draftId?: string;
    recipients?: string[];
    groupId?: string;
  },
) {
  // Independent checks share one pipeline instead of adding a round trip.
  const [, access] = await Promise.all([
    requireDevice(tx, me, input.deviceId),
    ContentAccess.status(tx, me),
  ]);
  if (access.status !== "allowed") sharingForbidden();
  const recipients = await resolveRecipients(tx, me, input);
  const draftId = input.draftId ?? crypto.randomUUID();
  const [draft] = await tx
    .select()
    .from(MlsDraft)
    .where(eq(MlsDraft.id, draftId));
  if (
    draft &&
    (draft.senderId !== me ||
      draft.senderDeviceId !== input.deviceId ||
      draft.groupId !== (input.groupId ?? null) ||
      JSON.stringify([...draft.recipients].sort()) !==
        JSON.stringify([...recipients].sort()) ||
      draft.expiresAt <= new Date())
  )
    mlsConflict(
      "This send ID belongs to another or expired draft. Send the whisp again.",
      "expired",
    );

  const previous = draft?.conversationIds.length
    ? await tx
        .select()
        .from(MlsConversation)
        .where(inArray(MlsConversation.id, draft.conversationIds))
    : [];
  const published = draft
    ? await tx
        .select({ conversationId: MlsDraftConversation.conversationId })
        .from(MlsDraftConversation)
        .where(eq(MlsDraftConversation.draftId, draftId))
    : [];
  const scopes = input.groupId
    ? [
        {
          scope: JSON.stringify(["group", input.groupId]),
          users: [me, ...recipients].sort(),
        },
      ]
    : recipients.map((recipient) => ({
        scope: directScope(me, recipient),
        users: [...new Set([me, recipient])].sort(),
      }));
  const conversationIds: string[] = [];
  for (const scope of scopes) {
    // Keep retries on their original session, including a published operation
    // whose response was lost. A paused, never-joined draft may move to recovery.
    const prior = previous.find((c) => hasConversationScope(c, scope.scope));
    if (
      prior &&
      (canSend(prior, input.deviceId) ||
        published.some((entry) => entry.conversationId === prior.id))
    ) {
      conversationIds.push(prior.id);
      continue;
    }
    const [active] = await tx
      .select()
      .from(MlsConversation)
      .where(eq(MlsConversation.scope, scope.scope));
    if (active && canSend(active, input.deviceId)) {
      conversationIds.push(active.id);
      continue;
    }
    if (active) {
      // The new device has no private group state or Welcome. Establish a new
      // session from registered public KeyPackages instead of requiring an old
      // device online. Old ciphertext and private state remain in the old session.
      await tx
        .update(MlsConversation)
        .set({ scope: retiredScope(scope.scope, active.id) })
        .where(eq(MlsConversation.id, active.id));
    }
    const id = crypto.randomUUID();
    await tx.insert(MlsConversation).values({
      id,
      scope: scope.scope,
      users: scope.users,
      groupId: input.groupId,
      members: [],
    });
    conversationIds.push(id);
  }
  if (draft) {
    if (
      JSON.stringify(draft.conversationIds) !== JSON.stringify(conversationIds)
    )
      await tx
        .update(MlsDraft)
        .set({ conversationIds })
        .where(eq(MlsDraft.id, draftId));
  } else {
    await tx.insert(MlsDraft).values({
      id: draftId,
      senderId: me,
      senderDeviceId: input.deviceId,
      recipients,
      groupId: input.groupId,
      conversationIds,
      expiresAt: new Date(Date.now() + 86400_000),
    });
  }
  return {
    draftId,
    conversations: await conversationReadiness(tx, me, {
      deviceId: input.deviceId,
      conversationIds,
      published: new Set(published.map((entry) => entry.conversationId)),
      group: Boolean(input.groupId),
    }),
  };
}

/**
 * A direct conversation is ready when its descriptor is already published, or
 * when every user has an active device and every device that must join has an
 * unused KeyPackage. Clients send only to ready conversations, so a friend who
 * has not upgraded stays pending instead of pausing the whole send. Readiness
 * is advisory: begin still enforces it, and a lost race is retried.
 */
async function conversationReadiness(
  tx: MlsDatabase,
  me: string,
  input: {
    deviceId: string;
    conversationIds: string[];
    published: ReadonlySet<string>;
    group: boolean;
  },
) {
  if (input.group)
    return input.conversationIds.map((id) => ({
      id,
      recipientId: null,
      ready: true,
    }));
  const conversations = await tx
    .select()
    .from(MlsConversation)
    .where(inArray(MlsConversation.id, input.conversationIds));
  const users = [...new Set(conversations.flatMap((c) => c.users))];
  const devices = await tx
    .select({ id: MlsDevice.id, userId: MlsDevice.userId })
    .from(MlsDevice)
    .where(and(inArray(MlsDevice.userId, users), isNull(MlsDevice.revokedAt)));
  const joining = (conversation: Conversation) =>
    devices.filter(
      (device) =>
        conversation.users.includes(device.userId) &&
        device.id !== input.deviceId &&
        !conversation.members.some((m) => m.deviceId === device.id),
    );
  const needKeys = [
    ...new Set(conversations.flatMap((c) => joining(c).map((d) => d.id))),
  ];
  // Each joining device spends one KeyPackage per conversation, so a device
  // shared by several new conversations (for example, the sender's other
  // phone) is counted down. A last-resort key never runs out.
  const keys = new Map<string, number>();
  if (needKeys.length)
    for (const row of await tx
      .select({
        deviceId: MlsKeyPackage.deviceId,
        lastResort: MlsKeyPackage.lastResort,
      })
      .from(MlsKeyPackage)
      .where(
        and(
          inArray(MlsKeyPackage.deviceId, needKeys),
          isNull(MlsKeyPackage.operationId),
          gt(MlsKeyPackage.expiresAt, new Date()),
        ),
      ))
      keys.set(
        row.deviceId,
        row.lastResort ? Infinity : (keys.get(row.deviceId) ?? 0) + 1,
      );
  return input.conversationIds.map((id) => {
    const conversation = conversations.find((c) => c.id === id);
    if (!conversation)
      mlsConflict(
        "The encrypted conversation is unavailable. Refresh and retry.",
      );
    const recipientId = directRecipient(conversation.users, me);
    if (input.published.has(id)) return { id, recipientId, ready: true };
    const newcomers = joining(conversation);
    const ready =
      conversation.users.every((userId) =>
        devices.some((device) => device.userId === userId),
      ) && newcomers.every((device) => (keys.get(device.id) ?? 0) > 0);
    if (ready)
      for (const device of newcomers)
        keys.set(device.id, (keys.get(device.id) ?? 0) - 1);
    return { id, recipientId, ready };
  });
}
