import type { MlsDatabase } from "./mls";

import { and, eq, inArray, isNull } from "@acme/db";
import {
  MessageDelivery,
  MlsConversation,
  MlsDevice,
  MlsDraft,
  MlsDraftConversation,
} from "@acme/db/schema";

import { MlsCiphersuite } from "./mls-ciphersuite";
import { incompleteInvitations } from "./mls-invitations";
import {
  directScope,
  groupScope,
  hasConversationScope,
} from "./mls-preparation";

/** A sent whisp no device of its recipient can open yet. */
export type MlsSentDelivery =
  /** The sending device will share its key (`MlsResharing`) when it next runs. */
  | "waiting"
  /** Nothing can share its key any more. */
  | "undeliverable";

type Receipt = {
  id: string;
  incomplete: boolean;
  draftId: string;
  members: { deviceId: string }[];
  conversation: typeof MlsConversation.$inferSelect;
};

async function receiptsOf(
  database: MlsDatabase,
  draftIds: string[],
  checkInvitations = true,
): Promise<Receipt[]> {
  if (!draftIds.length) return [];
  const published = inArray(MlsDraftConversation.draftId, draftIds);
  // Both name the conversations by draft, so neither waits for the other.
  const [rows, incomplete] = await Promise.all([
    database
      .select({
        id: MlsDraftConversation.id,
        draftId: MlsDraftConversation.draftId,
        members: MlsDraftConversation.members,
        conversation: MlsConversation,
      })
      .from(MlsDraftConversation)
      .innerJoin(
        MlsConversation,
        eq(MlsConversation.id, MlsDraftConversation.conversationId),
      )
      .where(published),
    incompleteInvitations(
      database,
      checkInvitations
        ? database
            .select({ id: MlsDraftConversation.conversationId })
            .from(MlsDraftConversation)
            .where(published)
        : [],
    ),
  ]);
  return rows.map((row) => {
    const missing = incomplete.get(row.conversation.id);
    return {
      ...row,
      incomplete: Boolean(missing),
      members: missing
        ? row.members.filter((m) => !missing.has(m.deviceId))
        : row.members,
    };
  });
}

/** Devices that received the key of `draftId` in `scope`, or null before any did. */
function readers(receipts: Receipt[], draftId: string, scope: string) {
  const published = receipts.filter(
    (r) => r.draftId === draftId && hasConversationScope(r.conversation, scope),
  );
  if (!published.length) return null;
  return new Set(published.flatMap((r) => r.members.map((m) => m.deviceId)));
}

/**
 * Whether a whisp's key reached a device. A device can only open a whisp whose
 * key (MLS descriptor) was published while it was in the conversation, either
 * when it was sent or when the sender's device shared it again
 * (`MlsResharing`). Whisps without published keys (sent before encryption)
 * count as readable.
 */
export const MlsReadability = {
  receiptsOf,
  /**
   * Devices that can open a whisp sent to `recipientId`, or null when every
   * device can (its key was never published through MLS).
   */
  async readers(
    database: MlsDatabase,
    recipientId: string,
    whisp: { messageId: string; senderId: string; groupId?: string | null },
  ) {
    return readers(
      await receiptsOf(database, [whisp.messageId]),
      whisp.messageId,
      whisp.groupId
        ? groupScope(whisp.groupId)
        : directScope(whisp.senderId, recipientId),
    );
  },

  /** Of a recipient's unread whisps, those `deviceId` cannot open yet. */
  async unreadable(
    database: MlsDatabase,
    recipientId: string,
    deviceId: string,
    whisps: { messageId: string; senderId: string; groupId?: string | null }[],
    knownReceipts?: Receipt[],
  ) {
    const receipts =
      knownReceipts ??
      (await receiptsOf(
        database,
        whisps.map((w) => w.messageId),
      ));
    return new Set(
      whisps
        .filter((w) => {
          const scope = w.groupId
            ? groupScope(w.groupId)
            : directScope(w.senderId, recipientId);
          const reached = readers(receipts, w.messageId, scope);
          return reached !== null && !reached.has(deviceId);
        })
        .map((w) => w.messageId),
    );
  },

  /**
   * Of the last direct whisp `recipientId` received from each friend (by
   * friend), the friends whose whisp is unread and `deviceId` cannot open yet.
   * The device's friend row leaves those whisps out, as its inbox does.
   */
  async hiddenReceived(
    database: MlsDatabase,
    recipientId: string,
    deviceId: string,
    last: Map<string, string>,
  ) {
    const messageIds = [...last.values()];
    if (!messageIds.length) return new Set<string>();
    const unread = await database
      .select({ messageId: MessageDelivery.messageId })
      .from(MessageDelivery)
      .where(
        and(
          inArray(MessageDelivery.messageId, messageIds),
          eq(MessageDelivery.recipientId, recipientId),
          isNull(MessageDelivery.readAt),
        ),
      );
    const hidden = await MlsReadability.unreadable(
      database,
      recipientId,
      deviceId,
      [...last]
        .filter(([, messageId]) =>
          unread.some((d) => d.messageId === messageId),
        )
        .map(([senderId, messageId]) => ({ messageId, senderId })),
    );
    return new Set(
      [...last]
        .filter(([, messageId]) => hidden.has(messageId))
        .map(([friendId]) => friendId),
    );
  },

  /**
   * For direct whisps `me` sent (by recipient), the unread ones none of the
   * recipient's current devices can open yet. Opened or readable whisps are
   * left out. "waiting" while the sending device is active on an app that
   * shares keys (native devices are the ones that publish post-quantum keys);
   * "undeliverable" once it was removed or reset, or for the Expo app.
   */
  async sent(
    database: MlsDatabase,
    me: string,
    sent: Map<string, string>,
  ): Promise<Map<string, MlsSentDelivery>> {
    const states = new Map<string, MlsSentDelivery>();
    const messageIds = [...new Set(sent.values())];
    if (!messageIds.length) return states;
    const [unread, drafts, receipts, devices] = await Promise.all([
      database
        .select({
          messageId: MessageDelivery.messageId,
          recipientId: MessageDelivery.recipientId,
        })
        .from(MessageDelivery)
        .where(
          and(
            inArray(MessageDelivery.messageId, messageIds),
            isNull(MessageDelivery.readAt),
          ),
        ),
      database
        .select({ draft: MlsDraft, device: MlsDevice })
        .from(MlsDraft)
        .innerJoin(MlsDevice, eq(MlsDevice.id, MlsDraft.senderDeviceId))
        .where(
          and(inArray(MlsDraft.id, messageIds), eq(MlsDraft.senderId, me)),
        ),
      receiptsOf(database, messageIds),
      database
        .select({ id: MlsDevice.id, userId: MlsDevice.userId })
        .from(MlsDevice)
        .where(
          and(
            inArray(MlsDevice.userId, [...sent.keys()]),
            isNull(MlsDevice.revokedAt),
          ),
        ),
    ]);
    for (const [recipientId, messageId] of sent) {
      if (
        !unread.some(
          (d) => d.messageId === messageId && d.recipientId === recipientId,
        )
      )
        continue;
      const sender = drafts.find((d) => d.draft.id === messageId);
      if (!sender) continue;
      const reached = readers(
        receipts,
        messageId,
        directScope(me, recipientId),
      );
      if (
        reached === null ||
        devices.some((d) => d.userId === recipientId && reached.has(d.id))
      )
        continue;
      const canShare =
        sender.device.revokedAt === null &&
        sender.device.ciphersuites.includes(MlsCiphersuite.postQuantum);
      states.set(recipientId, canShare ? "waiting" : "undeliverable");
    }
    return states;
  },
} as const;
