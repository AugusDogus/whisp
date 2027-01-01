export const DISCORD_PROVIDER_ID = "discord";

export const FRIEND_REQUEST_STATUS = {
  PENDING: "pending",
  ACCEPTED: "accepted",
  DECLINED: "declined",
  CANCELLED: "cancelled",
} as const;

export const NOTIFICATION_TYPE = {
  MESSAGE: "message",
  REPLAY: "replay",
  FRIEND_REQUEST: "friend_request",
  FRIEND_ACCEPT: "friend_accept",
  // Older apps ignore unknown types on tap, so this only opens the app.
  UPDATE_REQUIRED: "update_required",
} as const;

export const EXPO_PUSH_URL = "https://exp.host/--/api/v2/push/send";
