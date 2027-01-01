import type { MlsDatabase } from "./mls";

import { and, eq, isNull } from "@acme/db";
import { Message, MessageDelivery, user as User } from "@acme/db/schema";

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
      senderAllowReplays: User.allowReplays,
    })
    .from(MessageDelivery)
    .innerJoin(Message, eq(Message.id, MessageDelivery.messageId))
    .innerJoin(User, eq(User.id, Message.senderId))
    .where(
      and(
        eq(MessageDelivery.recipientId, userId),
        isNull(MessageDelivery.readAt),
        Blocking.allowed(userId, Message.senderId),
        ContentAccess.notSuspended(Message.senderId),
      ),
    );
  const sessions = await MlsReadability.receiptsOf(
    database,
    unread
      .filter(
        (d) =>
          deviceId ||
          (!d.groupId && d.mimeType === "application/vnd.whisp.mls.v1"),
      )
      .map((d) => d.messageId),
    deviceId !== undefined,
  );
  const hidden = deviceId
    ? await MlsReadability.unreadable(
        database,
        userId,
        deviceId,
        unread,
        sessions,
      )
    : new Set<string>();
  const deliveries = unread.filter((d) => !hidden.has(d.messageId));
  return deliveries.map((delivery) => {
    const locator: { conversationId?: string } = {};
    if (
      !delivery.groupId &&
      delivery.mimeType === "application/vnd.whisp.mls.v1"
    ) {
      const scope = directScope(delivery.senderId, userId);
      const inScope = sessions.filter(
        (s) =>
          s.draftId === delivery.messageId &&
          hasConversationScope(s.conversation, scope),
      );
      // A reshared whisp is in several; use one this device was in.
      const session =
        inScope.find((s) => s.members.some((m) => m.deviceId === deviceId)) ??
        inScope[0];
      if (session) locator.conversationId = session.conversation.id;
    }
    const { senderAllowReplays, ...rest } = delivery;
    return {
      ...rest,
      ...locator,
      groupId: delivery.groupId ?? undefined,
      mimeType: delivery.mimeType ?? undefined,
      thumbhash: delivery.thumbhash ?? undefined,
      allowReplays:
        !delivery.groupId && delivery.senderId !== userId && senderAllowReplays,
    };
  });
}
