import { and, eq, sql } from "@acme/db";
import type { db } from "@acme/db/client";
import {
  FriendRequest,
  MessageDelivery,
  PushToken,
  session,
} from "@acme/db/schema";

import { EXPO_PUSH_URL, NOTIFICATION_TYPE } from "../constants";
import { Blocking } from "../services/blocking";

interface NotificationPayload {
  to: string; // Expo push token
  title: string;
  body: string;
  data?: Record<string, unknown>;
}

interface PushNotificationResult {
  success: boolean;
  isInvalidToken?: boolean;
  data?: unknown;
  error?: unknown;
}

export async function sendPushNotification(
  payload: NotificationPayload,
): Promise<PushNotificationResult> {
  const message = {
    to: payload.to,
    sound: "default",
    title: payload.title,
    body: payload.body,
    data: payload.data,
  };

  try {
    const response = await fetch(EXPO_PUSH_URL, {
      method: "POST",
      headers: {
        Accept: "application/json",
        "Accept-encoding": "gzip, deflate",
        "Content-Type": "application/json",
      },
      body: JSON.stringify(message),
    });

    const data = (await response.json()) as {
      data?: { status?: string; details?: { error?: string } }[];
    };

    // Check if Expo rejected the token as invalid
    // Expo returns errors like "DeviceNotRegistered" or "InvalidCredentials"
    const firstResult = data.data?.[0];
    if (
      firstResult?.status === "error" &&
      (firstResult.details?.error === "DeviceNotRegistered" ||
        firstResult.details?.error === "InvalidCredentials")
    ) {
      console.log(`Invalid push token detected: ${payload.to}`);
      return { success: false, isInvalidToken: true, data };
    }

    return { success: true, data };
  } catch (error) {
    console.error("Error sending push notification:", error);
    return { success: false, error };
  }
}

export async function sendNotificationToUser(
  database: typeof db,
  userId: string,
  title: string,
  body: string,
  data?: Record<string, unknown>,
) {
  // Legacy, revoked, and expired sessions are never eligible for delivery.
  const userTokens = await database
    .select({ token: PushToken.token })
    .from(PushToken)
    .innerJoin(session, eq(PushToken.sessionId, session.id))
    .where(
      and(
        eq(PushToken.userId, userId),
        eq(session.userId, userId),
        sql`${session.expiresAt} > ${Math.floor(Date.now() / 1000)}`,
      ),
    );

  if (userTokens.length === 0) {
    console.log(`No push tokens found for user ${userId}`);
    return { success: false, reason: "no_tokens" };
  }

  // Send notification to all user's devices
  const results = await Promise.allSettled(
    userTokens.map((token) =>
      sendPushNotification({
        to: token.token,
        title,
        body,
        data,
      }),
    ),
  );

  // Clean up invalid tokens
  const invalidTokens: string[] = [];
  results.forEach((result, index) => {
    if (
      result.status === "fulfilled" &&
      result.value.isInvalidToken &&
      userTokens[index]
    ) {
      invalidTokens.push(userTokens[index].token);
    }
  });

  if (invalidTokens.length > 0) {
    console.log(`Removing ${invalidTokens.length} invalid push tokens`);
    await Promise.all(
      invalidTokens.map((token) =>
        database.delete(PushToken).where(eq(PushToken.token, token)),
      ),
    );
  }

  return {
    success: true,
    sent: results.filter((r) => r.status === "fulfilled").length,
    failed: results.filter((r) => r.status === "rejected").length,
    invalidTokensRemoved: invalidTokens.length,
  };
}

export async function notifyNewMessage(
  database: typeof db,
  recipientId: string,
  senderId: string,
  senderName: string,
  messageId: string,
  _fileUrl?: string,
  _mimeType?: string,
  deliveryId?: string,
  _thumbhash?: string,
  group?: { groupId: string; groupName: string },
) {
  if (!(await Blocking.canContact(database, senderId, recipientId)))
    return { success: false, reason: "unavailable" };
  const [delivery] = await database
    .select({ id: MessageDelivery.id })
    .from(MessageDelivery)
    .where(
      and(
        eq(MessageDelivery.messageId, messageId),
        eq(MessageDelivery.recipientId, recipientId),
      ),
    );
  if (!delivery) return { success: false, reason: "unavailable" };
  const recipient = await database.query.user.findFirst({
    where: (users, { eq: colEq }) => colEq(users.id, recipientId),
    columns: {
      notifyOnMessages: true,
    },
  });

  if (!recipient?.notifyOnMessages) {
    console.log(`User ${recipientId} has message notifications disabled`);
    return { success: false, reason: "disabled" };
  }

  const title = "New whisp";
  const body = group
    ? `${senderName} sent a whisp to ${group.groupName}`
    : `${senderName} sent you a whisp`;

  const data: Record<string, unknown> = {
    type: NOTIFICATION_TYPE.MESSAGE,
    messageId,
    senderId,
    deliveryId,
  };
  if (group) {
    data.groupId = group.groupId;
    data.groupName = group.groupName;
  }

  return sendNotificationToUser(database, recipientId, title, body, data);
}

/** Asks a friend on an app version without encryption to update. */
export async function notifyUpdateRequired(
  database: typeof db,
  recipientId: string,
  senderId: string,
  senderName: string,
) {
  if (!(await Blocking.canContact(database, senderId, recipientId)))
    return { success: false, reason: "unavailable" };
  const recipient = await database.query.user.findFirst({
    where: (users, { eq: colEq }) => colEq(users.id, recipientId),
    columns: { notifyOnMessages: true },
  });
  if (!recipient?.notifyOnMessages)
    return { success: false, reason: "disabled" };
  return sendNotificationToUser(
    database,
    recipientId,
    "Update whisp",
    `${senderName} tried to send you a whisp. Update whisp to receive it.`,
    { type: NOTIFICATION_TYPE.UPDATE_REQUIRED, senderId },
  );
}

export async function notifyFriendRequest(
  database: typeof db,
  recipientId: string,
  senderName: string,
  requestId: string,
) {
  const [request] = await database
    .select()
    .from(FriendRequest)
    .where(
      and(
        eq(FriendRequest.id, requestId),
        eq(FriendRequest.toUserId, recipientId),
      ),
    );
  if (
    !request ||
    !(await Blocking.canContact(database, request.fromUserId, recipientId))
  )
    return { success: false, reason: "unavailable" };
  // Check if user has friend activity notifications enabled
  const recipient = await database.query.user.findFirst({
    where: (users, { eq: colEq }) => colEq(users.id, recipientId),
    columns: {
      notifyOnFriendActivity: true,
    },
  });

  if (!recipient?.notifyOnFriendActivity) {
    console.log(
      `User ${recipientId} has friend activity notifications disabled`,
    );
    return { success: false, reason: "disabled" };
  }

  return sendNotificationToUser(
    database,
    recipientId,
    "New Friend Request",
    `${senderName} sent you a friend request`,
    {
      type: NOTIFICATION_TYPE.FRIEND_REQUEST,
      requestId,
    },
  );
}

export async function notifyFriendAccept(
  database: typeof db,
  recipientId: string,
  accepterName: string,
  accepterId: string,
) {
  if (!(await Blocking.canContact(database, accepterId, recipientId)))
    return { success: false, reason: "unavailable" };
  // Check if user has friend activity notifications enabled
  const recipient = await database.query.user.findFirst({
    where: (users, { eq: colEq }) => colEq(users.id, recipientId),
    columns: {
      notifyOnFriendActivity: true,
    },
  });

  if (!recipient?.notifyOnFriendActivity) {
    console.log(
      `User ${recipientId} has friend activity notifications disabled`,
    );
    return { success: false, reason: "disabled" };
  }

  return sendNotificationToUser(
    database,
    recipientId,
    "Friend Request Accepted",
    `${accepterName} accepted your friend request`,
    {
      type: NOTIFICATION_TYPE.FRIEND_ACCEPT,
    },
  );
}
