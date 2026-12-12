import type { MlsDatabase } from "./mls";

import { and, eq, inArray, isNull } from "@acme/db";
import {
  Message,
  MessageDelivery,
  MlsConversation,
  MlsDraftConversation,
} from "@acme/db/schema";

import { Blocking } from "./blocking";
import { ContentAccess } from "./content-access";
import { directScope, hasConversationScope } from "./mls-preparation";
import { MlsReadability } from "./mls-readability";

/** Return unread deliveries and their direct MLS session in the same response.
 * The locator lets clients resolve display metadata without another delivery
 * request. Opening media still requires fresh device/delivery authorization.
 * With `deviceId`, whisps that device cannot open yet are left out: they
 * appear once the sender's device shares their key (`MlsResharing`).
 */
export async function getMessageInbox(
  database: MlsDatabase,
  userId: string,
  deviceId?: string,
) {
  const unread = await database
    .select({
      deliveryId: MessageDelivery.id,
      messageId: Message.id,
      senderId: Message.senderId,
      groupId: MessageDelivery.groupId,
      fileUrl: Message.fileUrl,
      mimeType: Message.mimeType,
      thumbhash: Message.thumbhash,
      createdAt: Message.createdAt,
    })
    .from(MessageDelivery)
    .innerJoin(Message, eq(Message.id, MessageDelivery.messageId))
    .where(
      and(
        eq(MessageDelivery.recipientId, userId),
        isNull(MessageDelivery.readAt),
        Blocking.allowed(userId, Message.senderId),
        ContentAccess.notSuspended(Message.senderId),
      ),
    );
  const hidden = deviceId
    ? await MlsReadability.unreadable(database, userId, deviceId, unread)
    : new Set<string>();
  const deliveries = unread.filter((d) => !hidden.has(d.messageId));
  const encrypted = deliveries.filter(
    (d) => !d.groupId && d.mimeType === "application/vnd.whisp.mls.v1",
  );
  const sessions = encrypted.length
    ? await database
        .select({
          messageId: MlsDraftConversation.draftId,
          members: MlsDraftConversation.members,
          conversation: MlsConversation,
        })
        .from(MlsDraftConversation)
        .innerJoin(
          MlsConversation,
          eq(MlsConversation.id, MlsDraftConversation.conversationId),
        )
        .where(
          inArray(
            MlsDraftConversation.draftId,
            encrypted.map((d) => d.messageId),
          ),
        )
    : [];
  return deliveries.map((delivery) => {
    const locator: { conversationId?: string } = {};
    if (
      !delivery.groupId &&
      delivery.mimeType === "application/vnd.whisp.mls.v1"
    ) {
      const scope = directScope(delivery.senderId, userId);
      const inScope = sessions.filter(
        (s) =>
          s.messageId === delivery.messageId &&
          hasConversationScope(s.conversation, scope),
      );
      // A reshared whisp is in several; use one this device was in.
      const session =
        inScope.find((s) => s.members.some((m) => m.deviceId === deviceId)) ??
        inScope[0];
      if (session) locator.conversationId = session.conversation.id;
    }
    return {
      ...delivery,
      ...locator,
      groupId: delivery.groupId ?? undefined,
      mimeType: delivery.mimeType ?? undefined,
      thumbhash: delivery.thumbhash ?? undefined,
    };
  });
}
