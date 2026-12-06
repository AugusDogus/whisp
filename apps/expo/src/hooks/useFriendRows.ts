import { useMemo } from "react";

import type {
  FriendRow,
  FriendRowInput,
  InboxMessage,
} from "~/components/friends/types";
import type { MediaKind } from "~/utils/media-kind";
import { mimeToMediaKind } from "~/utils/media-kind";
import type { OutboxState, OutboxStatus } from "~/utils/outbox-status";

const MS_PER_HOUR = 60 * 60 * 1000;

interface UseFriendRowsParams {
  friends: FriendRowInput[];
  inbox: (InboxMessage | null)[];
  hasMedia: boolean;
  defaultRecipientId: string | undefined;
  outboxStatus: Record<string, OutboxStatus | undefined>;
  selfUserId: string | null;
  mediaKinds?: ReadonlyMap<string, MediaKind>;
  unavailableMedia?: ReadonlySet<string>;
  sentMediaKinds?: ReadonlyMap<string, MediaKind>;
}

export function useFriendRows({
  friends,
  inbox,
  hasMedia,
  defaultRecipientId,
  outboxStatus,
  selfUserId,
  mediaKinds,
  sentMediaKinds,
  unavailableMedia,
}: UseFriendRowsParams) {
  return useMemo<FriendRow[]>(() => {
    const now = Date.now();
    const senderToMessages = new Map<string, number>();
    const senderToLatest = new Map<string, NonNullable<InboxMessage>>();
    for (const m of inbox) {
      if (!m) continue;
      if (m.groupId) continue;
      const count = senderToMessages.get(m.senderId) ?? 0;
      senderToMessages.set(m.senderId, count + 1);

      const current = senderToLatest.get(m.senderId);
      if (!current || m.createdAt > current.createdAt)
        senderToLatest.set(m.senderId, m);
    }

    return friends.map((f) => {
      const isSelf = selfUserId != null && f.id === selfUserId;
      const streak = f.streak;
      const lastActivity = f.lastActivityTimestamp;
      const partnerLastActivity = f.partnerLastActivityTimestamp;
      const lastSentOpened = f.lastSentOpened;
      const hoursRemaining =
        f.isStreakAtRisk && f.streakDayEndsAt
          ? Math.max(new Date(f.streakDayEndsAt).getTime() - now, 0) /
            MS_PER_HOUR
          : null;

      const unreadCount = senderToMessages.get(f.id) ?? 0;
      const hasUnread = unreadCount > 0;

      const outbox = outboxStatus[f.id];
      const rawOutboxState = outbox?.state ?? null;
      const outboxState: OutboxState | null =
        isSelf && rawOutboxState === "sent" ? null : rawOutboxState;
      const isPendingSend =
        outboxState === "uploading" ||
        outboxState === "retrying" ||
        outboxState === "blocked";
      const outboxUpdatedAt =
        outboxState && outbox?.updatedAtMs
          ? new Date(outbox.updatedAtMs)
          : null;

      const incoming = senderToLatest.get(f.id);
      const incomingLatest = incoming?.createdAt ?? null;
      const incomingMs = incomingLatest?.getTime() ?? 0;
      const outgoingMs = lastActivity ? new Date(lastActivity).getTime() : 0;
      const partnerMs = partnerLastActivity
        ? new Date(partnerLastActivity).getTime()
        : 0;
      const outboxMs =
        isPendingSend || outboxState === "sent"
          ? (outboxUpdatedAt?.getTime() ?? 0)
          : 0;

      const effectiveOutgoingMs = Math.max(outgoingMs, outboxMs);
      const latestMs = Math.max(incomingMs, partnerMs, effectiveOutgoingMs);
      const outgoingIsLatest =
        effectiveOutgoingMs > 0 && effectiveOutgoingMs === latestMs;
      const incomingIsLatest = incomingMs > 0 && incomingMs === latestMs;

      let lastMessageStatus: FriendRow["lastMessageStatus"] = null;
      if (isPendingSend || outboxState === "failed") {
        lastMessageStatus = null;
      } else if (outgoingIsLatest) {
        if (isSelf) lastMessageStatus = "opened";
        else if (lastSentOpened === true && outgoingMs >= outboxMs)
          lastMessageStatus = "opened";
        else lastMessageStatus = "sent";
      } else if (incomingIsLatest && hasUnread) {
        lastMessageStatus = "received";
      } else if (partnerLastActivity || incomingLatest) {
        lastMessageStatus = "received_opened";
      }

      const lastMessageAt = latestMs > 0 ? new Date(latestMs) : null;

      let lastMediaKind: MediaKind | null = null;
      if (isPendingSend || (outboxState === "sent" && outgoingIsLatest)) {
        lastMediaKind = outbox?.mediaKind ?? null;
      } else if (incomingIsLatest && hasUnread) {
        lastMediaKind = incoming
          ? (mediaKinds?.get(incoming.deliveryId) ??
            mimeToMediaKind(incoming.mimeType))
          : null;
      } else if (outgoingIsLatest) {
        lastMediaKind =
          (f.lastMessageId ? sentMediaKinds?.get(f.lastMessageId) : null) ??
          mimeToMediaKind(f.lastMimeType);
      } else {
        lastMediaKind = mimeToMediaKind(f.lastMimeType);
      }

      return {
        id: f.id,
        name: f.name,
        image: f.image ?? null,
        discordId: f.discordId ?? null,
        hasUnread,
        unreadCount,
        isSelected:
          hasMedia && defaultRecipientId ? f.id === defaultRecipientId : false,
        streak,
        shouldShowStreak: f.shouldShowStreak,
        lastActivityTimestamp: lastActivity,
        partnerLastActivityTimestamp: partnerLastActivity,
        hoursRemaining,
        lastMessageStatus,
        lastMediaKind,
        incomingMediaState:
          lastMessageStatus === "received" && lastMediaKind === null
            ? incoming?.mimeType === "application/vnd.whisp.mls.v1" &&
              !unavailableMedia?.has(incoming.deliveryId)
              ? "loading"
              : "unavailable"
            : "ready",
        lastMessageAt,
        outboxState,
        outboxUpdatedAt,
        encryptionReady: f.encryptionReady,
      };
    });
  }, [
    friends,
    inbox,
    hasMedia,
    defaultRecipientId,
    outboxStatus,
    selfUserId,
    mediaKinds,
    sentMediaKinds,
    unavailableMedia,
  ]);
}
