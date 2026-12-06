import type { QueryClient } from "@tanstack/react-query";

import { toast } from "sonner-native";

import type { FriendsListOutput } from "~/utils/api";
import { whispMediaKindKey, type MediaKind } from "~/utils/media-kind";
import {
  markWhispFailed,
  markWhispPending,
  markWhispSent,
  markWhispUploading,
} from "~/utils/outbox-status";

import { authClient } from "./auth";
import {
  type SendJob,
  enqueueNativeSend,
  listNativeSends,
  acknowledgeNativeSend,
  retryNativeSendsForRecipient,
} from "./native-send";

interface UploadMediaParams {
  queryClient: QueryClient;
  uri: string;
  type: "photo" | "video";
  recipients: string[];
  groupId?: string;
}

function invalidateUploadRelatedQueries(
  queryClient: QueryClient,
  isGroupSend: boolean,
  groupId?: string,
) {
  void queryClient.invalidateQueries({
    queryKey: [["friends", "list"]] as const,
  });
  if (isGroupSend && groupId) {
    void queryClient.invalidateQueries({
      queryKey: [["groups", "list"]] as const,
    });
    void queryClient.invalidateQueries({
      predicate: (query) => {
        const key = query.queryKey as [string[], ...unknown[]];
        return (
          Array.isArray(key[0]) &&
          key[0][0] === "groups" &&
          key[0][1] === "inbox"
        );
      },
    });
  }
}

function applySuccessfulUploadSideEffects(params: {
  queryClient: QueryClient;
  recipients: string[];
  mediaKind: MediaKind;
  messageId: string;
  isGroupSend: boolean;
  groupId?: string;
}) {
  const { queryClient, recipients, mediaKind, isGroupSend, groupId } = params;

  toast.success("whisp sent");
  if (!isGroupSend && recipients.length > 0) {
    markWhispSent(queryClient, recipients, mediaKind);
  }

  if (!isGroupSend) {
    const friendsKeyPrefix = [["friends", "list"]] as const;
    queryClient.setQueriesData<FriendsListOutput>(
      { queryKey: friendsKeyPrefix },
      (old) => {
        if (!old) return old;
        const now = new Date();
        const recipientSet = new Set(recipients);
        return old.map((f) => {
          if (!recipientSet.has(f.id)) return f;
          return {
            ...f,
            lastActivityTimestamp: now,
            lastSentOpened: false,
            lastMessageId: params.messageId,
          };
        });
      },
    );
  }

  invalidateUploadRelatedQueries(queryClient, isGroupSend, groupId);
}

function applyFailedUploadSideEffects(params: {
  queryClient: QueryClient;
  recipients: string[];
  isGroupSend: boolean;
  message?: string;
}) {
  const { recipients, isGroupSend, message } = params;

  if (!isGroupSend && recipients.length > 0) {
    markWhispFailed(params.queryClient, recipients);
  }
  toast.error(message ?? "Upload failed");
}

// Native jobs are the durable source of truth. JS only enqueues and observes.
// A direct job can deliver to some friends while others still wait (for
// example, friends who have not upgraded), so feedback is per recipient.
interface Observation {
  status: string;
  delivered: ReadonlySet<string>;
}
const observations = new WeakMap<QueryClient, Map<string, Observation>>();
function deliveredTo(job: SendJob) {
  return job.status === "sent" ? job.recipients : job.delivered;
}
export async function reconcileNativeSends(queryClient: QueryClient) {
  let observed = observations.get(queryClient);
  if (!observed) {
    observed = new Map();
    observations.set(queryClient, observed);
  }
  const cookie = authClient.getCookie();
  const jobs = await listNativeSends();
  if (cookie !== authClient.getCookie()) return;
  for (const job of jobs) {
    if (cookie !== authClient.getCookie()) return;
    // Restore known types before publishing inbox invalidations, including jobs
    // recovered after process death. This caches no keys or viewing permission.
    if (job.status !== "failed" || job.delivered.length)
      queryClient.setQueryData(whispMediaKindKey(job.id), job.kind);
    const delivered = deliveredTo(job);
    const previous = observed.get(job.id);
    // Observations are in memory. An in-progress job seen first (for example,
    // after a restart) was already announced for its delivered friends.
    const inProgress = job.status === "uploading" || job.status === "blocked";
    const newlyDelivered =
      !previous && inProgress
        ? []
        : delivered.filter((id) => !previous?.delivered.has(id));
    const waiting = job.recipients.filter((id) => !delivered.includes(id));
    const status = `${job.status}:${job.error ?? ""}`;
    const isGroupSend = Boolean(job.groupId);
    const announce = isGroupSend
      ? job.status === "sent" && previous?.status !== status
      : newlyDelivered.length > 0;
    if (announce) {
      // Keep the pending row until the inbox includes the delivery. Clearing
      // it first briefly renders the empty "Tap to send" state for self-sends.
      // Refresh cached inactive inboxes too, so returning from camera is ready.
      await queryClient.invalidateQueries(
        { queryKey: [["messages", "inbox"]], refetchType: "all" },
        { throwOnError: true },
      );
      if (cookie !== authClient.getCookie()) return;
      applySuccessfulUploadSideEffects({
        queryClient,
        recipients: newlyDelivered,
        mediaKind: job.kind,
        messageId: job.id,
        isGroupSend,
        groupId: job.groupId ?? undefined,
      });
    }
    if (previous?.status !== status) {
      if (job.status === "failed" && (isGroupSend || waiting.length))
        applyFailedUploadSideEffects({
          queryClient,
          recipients: waiting,
          isGroupSend,
          message: job.error ?? undefined,
        });
      else if (job.status === "blocked")
        toast.info(job.error ?? "This send is paused. Reopen whisp to retry.");
    }
    observed.set(job.id, { status, delivered: new Set(delivered) });
    if (job.status === "sent" || job.status === "failed")
      await acknowledgeNativeSend(job.id);
  }
  // A completed older send must not hide another queued send to the same person.
  for (const job of jobs) {
    if (cookie !== authClient.getCookie()) return;
    if ((job.status !== "uploading" && job.status !== "blocked") || job.groupId)
      continue;
    markWhispPending(
      queryClient,
      job.recipients.filter((id) => !job.delivered.includes(id)),
      job.status === "blocked"
        ? "blocked"
        : job.error
          ? "retrying"
          : "uploading",
      job.kind,
    );
  }
}
export async function uploadMedia(params: UploadMediaParams): Promise<void> {
  const isGroupSend = Boolean(params.groupId?.trim());
  const cookie = authClient.getCookie();
  try {
    if (!isGroupSend)
      markWhispUploading(params.queryClient, params.recipients, params.type);
    const messageId = await enqueueNativeSend({
      ...params,
      groupId: params.groupId?.trim() || undefined,
    });
    if (cookie === authClient.getCookie())
      params.queryClient.setQueryData(
        whispMediaKindKey(messageId),
        params.type,
      );
  } catch (error) {
    applyFailedUploadSideEffects({
      queryClient: params.queryClient,
      recipients: params.recipients,
      isGroupSend,
      message:
        error instanceof Error
          ? error.message
          : "The whisp could not be queued. Retry sending.",
    });
  }
}

export async function retryMedia(
  queryClient: QueryClient,
  recipientId: string,
) {
  const cookie = authClient.getCookie();
  try {
    const jobs = await retryNativeSendsForRecipient(recipientId);
    if (cookie !== authClient.getCookie()) return;
    // Report the retried status again, but never re-announce delivered friends.
    const observed = observations.get(queryClient);
    for (const job of jobs) {
      const previous = observed?.get(job.id);
      if (previous) observed?.set(job.id, { ...previous, status: "" });
    }
  } catch (error) {
    if (cookie !== authClient.getCookie()) return;
    toast.error(
      error instanceof Error
        ? error.message
        : "The queued whisp could not be retried. Try again.",
    );
  }
}
