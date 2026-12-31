/* eslint-disable unicorn/no-array-sort -- This package targets ES2022; every sorted array is newly allocated. */
import { and, eq, gt, inArray, isNotNull, isNull } from "@acme/db";
import type { db } from "@acme/db/client";
import {
  Message,
  MessageDelivery,
  MlsConversation,
  MlsDevice,
  MlsDraft,
  MlsKeyPackage,
} from "@acme/db/schema";

import { notifyNewMessage, settlePushes } from "../utils/send-notification";
import { conversationUsers, type MlsDatabase } from "./mls";
import {
  directScope,
  groupScope,
  hasConversationScope,
} from "./mls-preparation";
import { MlsReadability } from "./mls-readability";

type Conversation = typeof MlsConversation.$inferSelect;
type Draft = typeof MlsDraft.$inferSelect;

/**
 * Everyone in the conversation either was sent this whisp or was already in
 * the conversation when it was originally published (for example, a blocked
 * group member whose devices were already in the group's MLS tree). A group
 * that gained new members since must never hand old keys to them.
 */
function onlyRecipients(
  draft: Draft,
  users: string[],
  originalMembers: ReadonlySet<string>,
) {
  return users.every(
    (user) =>
      user === draft.senderId ||
      draft.recipients.includes(user) ||
      originalMembers.has(user),
  );
}

/** One sent whisp a recipient's newer device cannot read yet. */
export type MlsReshare = { messageId: string; conversationId: string };

/**
 * Resharing a sent whisp's key (docs/native/core-contract.md, "Resharing
 * keys"). A descriptor reaches the devices in the group when it is published,
 * so a recipient's device added later (a new phone, a reinstall) cannot open
 * it. The sending device keeps the key of each whisp until no recipient has
 * it unread, and publishes it again in the scope's active conversation, which
 * adds the new devices first.
 */
export const MlsResharing = {
  /**
   * Whisps `deviceId` sent that a recipient still has unread (`held`: the
   * device keeps exactly these keys), and those a recipient's current device
   * cannot read (`reshare`). A device only counts once it can join: it is
   * already in the active conversation or has a KeyPackage of its suite.
   */
  async pending(
    tx: MlsDatabase,
    userId: string,
    deviceId: string,
    draftIds?: string[],
  ) {
    const unread = await tx
      .select({ draft: MlsDraft, recipientId: MessageDelivery.recipientId })
      .from(MlsDraft)
      .innerJoin(
        Message,
        and(eq(Message.id, MlsDraft.id), isNull(Message.deletedAt)),
      )
      .innerJoin(
        MessageDelivery,
        and(
          eq(MessageDelivery.messageId, MlsDraft.id),
          isNull(MessageDelivery.readAt),
        ),
      )
      .where(
        and(
          eq(MlsDraft.senderId, userId),
          eq(MlsDraft.senderDeviceId, deviceId),
          isNotNull(MlsDraft.completedAt),
          draftIds ? inArray(MlsDraft.id, draftIds) : undefined,
        ),
      );
    const drafts = new Map<string, { draft: Draft; recipients: string[] }>();
    for (const { draft, recipientId } of unread) {
      const entry = drafts.get(draft.id) ?? { draft, recipients: [] };
      entry.recipients.push(recipientId);
      drafts.set(draft.id, entry);
    }
    const held = [...drafts.keys()].sort();
    if (!held.length) return { held, reshare: [] as MlsReshare[] };

    // Every scope a held whisp was sent in, with its unread recipients.
    const scopes = [...drafts.values()].flatMap(({ draft, recipients }) =>
      draft.groupId
        ? [{ draft, scope: groupScope(draft.groupId), recipients }]
        : recipients.map((recipient) => ({
            draft,
            scope: directScope(userId, recipient),
            recipients: [recipient],
          })),
    );
    const [receipts, active, devices] = await Promise.all([
      MlsReadability.receiptsOf(tx, held),
      tx
        .select()
        .from(MlsConversation)
        .where(
          inArray(MlsConversation.scope, [
            ...new Set(scopes.map((s) => s.scope)),
          ]),
        ),
      tx
        .select({ id: MlsDevice.id, userId: MlsDevice.userId })
        .from(MlsDevice)
        .where(
          and(
            inArray(MlsDevice.userId, [
              ...new Set(scopes.flatMap((s) => s.recipients)),
            ]),
            isNull(MlsDevice.revokedAt),
          ),
        ),
    ]);
    const keys = devices.length
      ? await tx
          .select({
            deviceId: MlsKeyPackage.deviceId,
            ciphersuite: MlsKeyPackage.ciphersuite,
          })
          .from(MlsKeyPackage)
          .where(
            and(
              inArray(
                MlsKeyPackage.deviceId,
                devices.map((d) => d.id),
              ),
              isNull(MlsKeyPackage.operationId),
              gt(MlsKeyPackage.expiresAt, new Date()),
            ),
          )
      : [];
    const users = new Map<string, string[]>();
    const usersOf = async (conversation: Conversation) => {
      const known = users.get(conversation.id);
      if (known) return known;
      const current = await conversationUsers(tx, conversation);
      users.set(conversation.id, current);
      return current;
    };

    const reshare: MlsReshare[] = [];
    for (const { draft, scope, recipients } of scopes) {
      const conversation = active.find((c) => c.scope === scope);
      // Only a member (or the creator of a new group) can publish in it. A
      // sender whose own device was replaced reshares from that device.
      if (
        !conversation ||
        // Republishing into the same broken session cannot fix its Welcome.
        receipts.some(
          (r) => r.conversation.id === conversation.id && r.incomplete,
        ) ||
        (conversation.revision > 0 &&
          !conversation.members.some((m) => m.deviceId === deviceId))
      )
        continue;
      if (
        reshare.some(
          (r) =>
            r.messageId === draft.id && r.conversationId === conversation.id,
        )
      )
        continue;
      const scopeReceipts = receipts.filter(
        (r) =>
          r.draftId === draft.id && hasConversationScope(r.conversation, scope),
      );
      const readers = new Set(
        scopeReceipts.flatMap((r) => r.members.map((m) => m.deviceId)),
      );
      const originalMembers = new Set(
        scopeReceipts.flatMap((r) => r.members.map((m) => m.userId)),
      );
      const current = await usersOf(conversation);
      if (!onlyRecipients(draft, current, originalMembers)) continue;
      const waiting = devices.some(
        (device) =>
          recipients.includes(device.userId) &&
          current.includes(device.userId) &&
          !readers.has(device.id) &&
          (conversation.members.some((m) => m.deviceId === device.id) ||
            keys.some(
              (k) =>
                k.deviceId === device.id &&
                k.ciphersuite === conversation.ciphersuite,
            )),
      );
      if (waiting)
        reshare.push({ messageId: draft.id, conversationId: conversation.id });
    }
    // Only the sending device knows which keys survived an upgrade. It
    // limits the work after matching these candidates against its local keys.
    return { held, reshare };
  },

  /**
   * The draft a reshare publishes in `conversation`, or null when the device
   * does not hold it, the conversation is not one of a scope the whisp is
   * still unread in, or it includes someone the whisp was not sent to. Publishing it again is harmless, so this does
   * not require a waiting device (a reshare may race a recipient opening it).
   */
  async draft(
    tx: MlsDatabase,
    userId: string,
    deviceId: string,
    draftId: string,
    conversation: Conversation,
  ) {
    const unread = await tx
      .select({ draft: MlsDraft, recipientId: MessageDelivery.recipientId })
      .from(MlsDraft)
      .innerJoin(
        Message,
        and(eq(Message.id, MlsDraft.id), isNull(Message.deletedAt)),
      )
      .innerJoin(
        MessageDelivery,
        and(
          eq(MessageDelivery.messageId, MlsDraft.id),
          isNull(MessageDelivery.readAt),
        ),
      )
      .where(
        and(
          eq(MlsDraft.id, draftId),
          eq(MlsDraft.senderId, userId),
          eq(MlsDraft.senderDeviceId, deviceId),
          isNotNull(MlsDraft.completedAt),
        ),
      );
    const draft = unread[0]?.draft;
    if (!draft) return null;
    const inScope = draft.groupId
      ? conversation.scope === groupScope(draft.groupId)
      : unread.some(
          ({ recipientId }) =>
            conversation.scope === directScope(userId, recipientId),
        );
    if (!inScope) return null;
    const scope = draft.groupId
      ? groupScope(draft.groupId)
      : conversation.scope;
    const receipts = await MlsReadability.receiptsOf(tx, [draft.id], false);
    const originalMembers = new Set(
      receipts
        .filter((r) => hasConversationScope(r.conversation, scope))
        .flatMap((r) => r.members.map((m) => m.userId)),
    );
    return onlyRecipients(
      draft,
      await conversationUsers(tx, conversation),
      originalMembers,
    )
      ? draft
      : null;
  },

  /**
   * Devices in `roster` that never received this whisp's key before. Call
   * before recording the reshare's receipt.
   */
  async newlyReached(
    tx: MlsDatabase,
    draftId: string,
    roster: { deviceId: string }[],
  ) {
    const receipts = await MlsReadability.receiptsOf(tx, [draftId]);
    const reached = new Set(
      receipts.flatMap((r) => r.members.map((m) => m.deviceId)),
    );
    return roster.map((m) => m.deviceId).filter((id) => !reached.has(id));
  },

  /**
   * Tells the recipients' devices a reshare reached that they have a new
   * whisp: for them it just arrived. Runs after the reshare committed,
   * so callers pass it through `settlePushes`.
   */
  async announce(database: typeof db, draftId: string, deviceIds: string[]) {
    if (!deviceIds.length) return;
    const reached = new Set(deviceIds);
    const rows = await database
      .select({
        draft: MlsDraft,
        recipientId: MessageDelivery.recipientId,
      })
      .from(MlsDraft)
      .innerJoin(
        MessageDelivery,
        and(
          eq(MessageDelivery.messageId, MlsDraft.id),
          isNull(MessageDelivery.readAt),
        ),
      )
      .where(eq(MlsDraft.id, draftId));
    const draft = rows[0]?.draft;
    if (!draft) return;
    const sender = await database.query.user.findFirst({
      where: (u, { eq: columnEq }) => columnEq(u.id, draft.senderId),
      columns: { name: true },
    });
    if (!sender) return;
    await settlePushes(
      rows.map((row) =>
        notifyNewMessage(
          database,
          row.recipientId,
          draft.senderId,
          sender.name,
          draft.id,
          draft.groupId
            ? { groupId: draft.groupId, groupName: "your group" }
            : undefined,
          reached,
        ),
      ),
    );
  },
} as const;
