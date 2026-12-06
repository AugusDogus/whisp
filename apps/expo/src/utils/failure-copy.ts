import type { SendJob } from "./native-send";

import { SendUpdateRequiredError } from "react-native-whisp-mls";

import { isTRPCClientError } from "@trpc/client";

import {
  EncryptionDeviceChangedError,
  EncryptionSignInRequiredError,
} from "./mls-device";

/**
 * Short, plain wording for failures people see. Server and native messages are
 * diagnostic: they are logged, never shown, and only stable reasons pick copy.
 */
const SIGNED_OUT = "Sign in again to finish sending this whisp.";
const SEND_REASONS = new Map<string, string>([
  ["offline", "No connection. whisp will send it when you're back online."],
  ["signed_out", SIGNED_OUT],
  [
    "sharing_restricted",
    "You can't send whisps right now. Check Profile for details.",
  ],
  [
    "device_unavailable",
    "whisp is still setting up on this phone. Reopen whisp, then try again.",
  ],
  [
    "recipients_changed",
    "Someone you picked can't get whisps from you right now. Try sending it again.",
  ],
  ["expired", "This whisp expired before it could send. Take it again."],
  ["rejected", "This whisp couldn't be uploaded. Take it again."],
  [
    "server_unavailable",
    "whisp is having trouble right now. It will keep trying.",
  ],
  ["compression", "This photo or video couldn't be prepared. Take it again."],
  [
    "storage",
    "Your phone is low on storage. Free up some space, then try again.",
  ],
]);

function list(names: string[]) {
  return names.length <= 2
    ? names.join(" and ")
    : `${names.slice(0, -1).join(", ")}, and ${names.at(-1)}`;
}

function log(context: string, detail: unknown) {
  console.warn(
    `${context}:`,
    detail instanceof Error ? detail.message : detail,
  );
}

export const FailureCopy = {
  /** `names` are known when every listed friend is affected. */
  needsUpdate(names: string[]) {
    if (!names.length) return "Someone you picked needs to update whisp first.";
    return `${list(names)} ${names.length === 1 ? "needs" : "need"} to update whisp before they can get whisps.`;
  },

  /** A paused or failed native send. */
  send(
    job: Pick<SendJob, "id" | "status" | "reason" | "error">,
    names: string[] = [],
  ) {
    if (job.error) log(`whisp send ${job.id} ${job.status}`, job.error);
    if (job.reason === "recipient_update_required")
      return FailureCopy.needsUpdate(names);
    const known = job.reason ? SEND_REASONS.get(job.reason) : undefined;
    if (known) return known;
    return job.status === "blocked"
      ? "This whisp is paused. Tap retry on your friend to try again."
      : "This whisp couldn't be sent. Try sending it again.";
  },

  /** A send that could not be queued or retried on this phone. */
  queue(error: unknown, action: "send" | "retry") {
    log(`whisp ${action} could not be queued`, error);
    if (error instanceof EncryptionSignInRequiredError) return SIGNED_OUT;
    if (error instanceof EncryptionDeviceChangedError)
      return "Your account changed while sending. Try sending it again.";
    if (error instanceof SendUpdateRequiredError)
      return "Update whisp to retry this send.";
    return action === "retry"
      ? "This whisp couldn't be retried. Try again in a moment."
      : "This whisp couldn't be sent. Try again.";
  },

  /** A received whisp that could not be opened. It stays unread. */
  open(error: unknown) {
    log("whisp could not be opened", error);
    if (isTRPCClientError(error) && error.data?.reason === "already_viewed")
      return "You already opened this whisp.";
    return "This whisp couldn't be opened. Close it and try again. It stays unread.";
  },
} as const;
