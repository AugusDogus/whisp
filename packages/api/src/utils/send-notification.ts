import { z } from "zod/v4";

import { and, eq, isNull, sql } from "@acme/db";
import type { db } from "@acme/db/client";
import {
  FriendRequest,
  MessageDelivery,
  PushToken,
  session,
} from "@acme/db/schema";

import { EXPO_PUSH_URL, NOTIFICATION_TYPE } from "../constants";
import { reportFailure } from "../diagnostics";
import { AppVersion } from "../services/app-version";
import { Blocking } from "../services/blocking";
import { MlsReadability } from "../services/mls-readability";

const ticket = z.object({
  status: z.enum(["ok", "error"]),
  details: z.object({ error: z.string().optional() }).optional(),
});
const pushReply = z.object({ data: z.union([ticket, z.tuple([ticket])]) });

interface NotificationPayload {
  to: string; // Expo push token
  title: string;
  body: string;
  data?: Record<string, unknown>;
  /** Android channel. FCM drops an alert that names one the app never created. */
  channelId?: string;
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
    // Expo defaults Android to normal priority, which Doze delays.
    priority:
      payload.data?.type === NOTIFICATION_TYPE.MESSAGE ? "high" : undefined,
    channelId: payload.channelId,
    // Expo forwards this Android-only tag to FCM. Background alerts bypass
    // WhispMessagingService, so their extras don't contain our delivery ID.
    tag:
      payload.data?.type === NOTIFICATION_TYPE.MESSAGE &&
      typeof payload.data.deliveryId === "string"
        ? `whisp.delivery:${payload.data.deliveryId}`
        : undefined,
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
      // Upload callbacks wait for their pushes, so a stalled request must end.
      signal: AbortSignal.timeout(10_000),
    });

    if (!response.ok) {
      reportFailure("push.response", undefined, { status: response.status });
      return { success: false };
    }
    const data: unknown = await response.json();
    const reply = pushReply.safeParse(data);
    if (!reply.success) {
      reportFailure("push.response");
      return { success: false };
    }
    const result = Array.isArray(reply.data.data)
      ? reply.data.data[0]
      : reply.data.data;
    if (result.status === "ok") return { success: true, data };
    // InvalidCredentials is a provider configuration problem. The device is still valid.
    if (result.details?.error === "DeviceNotRegistered")
      return { success: false, isInvalidToken: true };
    reportFailure(
      result.details?.error === "InvalidCredentials"
        ? "push.credentials"
        : "push.response",
    );
    return { success: false };
  } catch (error) {
    reportFailure("push.transport", error);
    return { success: false };
  }
}

/** Waits for every push. One that fails is reported and never rejects. */
export async function settlePushes(pushes: Promise<unknown>[]) {
  for (const result of await Promise.allSettled(pushes))
    if (result.status === "rejected")
      reportFailure("push.transport", result.reason);
}

export async function sendNotificationToUser(
  database: typeof db,
  userId: string,
  title: string,
  body: string,
  data?: Record<string, unknown>,
  /** Whether a token registered by this encryption device (null: Expo and older clients) gets it. */
  forDevice: (deviceId: string | null, outdated: boolean) => boolean = () =>
    true,
) {
  // Legacy, revoked, and expired sessions are never eligible for delivery.
  const registered = await database
    .select({
      token: PushToken.token,
      deviceId: PushToken.deviceId,
      platform: PushToken.platform,
      appBuild: PushToken.appBuild,
    })
    .from(PushToken)
    .innerJoin(session, eq(PushToken.sessionId, session.id))
    .where(
      and(
        eq(PushToken.userId, userId),
        eq(session.userId, userId),
        sql`${session.expiresAt} > ${Math.floor(Date.now() / 1000)}`,
      ),
    );
  const policy = AppVersion.policy();
  const userTokens = registered
    .map((token) => ({
      ...token,
      outdated: AppVersion.isTokenOutdated(token, policy),
    }))
    .filter((token) => forDevice(token.deviceId, token.outdated));

  if (userTokens.length === 0) {
    return { success: false, reason: "no_tokens" };
  }

  const friendActivity =
    data?.type === NOTIFICATION_TYPE.FRIEND_REQUEST ||
    data?.type === NOTIFICATION_TYPE.FRIEND_ACCEPT;

  // Send notification to all user's devices; outdated builds receive an
  // update prompt instead of a payload they may no longer be able to open.
  const results = await Promise.allSettled(
    userTokens.map((token) => {
      if (token.outdated && data?.type !== NOTIFICATION_TYPE.UPDATE_REQUIRED) {
        const updateBody =
          data?.type === NOTIFICATION_TYPE.MESSAGE
            ? "You have a new whisp. Update whisp to open it."
            : "Your version of whisp is outdated. Update whisp to continue.";
        return sendPushNotification({
          to: token.token,
          title: "Update whisp",
          body: updateBody,
          data: { type: NOTIFICATION_TYPE.UPDATE_REQUIRED },
        });
      }
      return sendPushNotification({
        to: token.token,
        title,
        body,
        data,
        // Only native apps name their device, and all of them create this
        // channel. The Expo app never did.
        channelId:
          friendActivity && token.deviceId !== null
            ? "whisp-friends"
            : undefined,
      });
    }),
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

  const sent = results.filter(
    (r) => r.status === "fulfilled" && r.value.success,
  ).length;
  return {
    success: sent > 0,
    sent,
    failed: results.length - sent,
    invalidTokensRemoved: invalidTokens.length,
  };
}

export async function notifyNewMessage(
  database: typeof db,
  recipientId: string,
  senderId: string,
  senderName: string,
  messageId: string,
  group?: { groupId: string; groupName: string },
  /**
   * Only these encryption devices, which just received the whisp's key
   * (`MlsResharing`). Otherwise every device that can open it, plus tokens of
   * clients that don't name their device.
   */
  reached?: ReadonlySet<string>,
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
        isNull(MessageDelivery.readAt),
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
    deliveryId: delivery.id,
  };
  if (group) {
    data.groupId = group.groupId;
    data.groupName = group.groupName;
  }

  // A device that can't open it yet is told when its key arrives instead.
  const readers = reached
    ? null
    : await MlsReadability.readers(database, recipientId, {
        messageId,
        senderId,
        groupId: group?.groupId,
      });
  return sendNotificationToUser(
    database,
    recipientId,
    title,
    body,
    data,
    (deviceId, outdated) =>
      reached
        ? deviceId !== null && reached.has(deviceId)
        : outdated ||
          deviceId === null ||
          readers === null ||
          readers.has(deviceId),
  );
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

export async function notifyReplayed(
  database: typeof db,
  senderId: string,
  replayerId: string,
  replayerName: string,
) {
  if (!(await Blocking.canContact(database, replayerId, senderId)))
    return { success: false, reason: "unavailable" };
  const sender = await database.query.user.findFirst({
    where: (users, { eq: colEq }) => colEq(users.id, senderId),
    columns: { notifyOnMessages: true },
  });
  if (!sender?.notifyOnMessages) {
    return { success: false, reason: "disabled" };
  }
  return sendNotificationToUser(
    database,
    senderId,
    "Replayed",
    `${replayerName} replayed your whisp`,
    {
      type: NOTIFICATION_TYPE.REPLAY,
      senderId: replayerId,
    },
  );
}
