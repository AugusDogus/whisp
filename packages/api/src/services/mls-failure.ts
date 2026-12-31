import { TRPCError } from "@trpc/server";

/**
 * Stable reasons clients turn into plain wording. Error messages stay
 * diagnostic and are logged rather than shown.
 */
export type MlsFailureReason =
  | "recipient_update_required"
  | "recipients_changed"
  | "expired"
  | "device_unavailable"
  | "sharing_restricted"
  | "already_viewed"
  /** The whisp was sent before this device joined; its key is not here yet. */
  | "sent_before_device"
  /** This client build is below the server's minimum supported version. */
  | "update_required";

class MlsFailureCause extends Error {
  readonly reason: MlsFailureReason;
  constructor(reason: MlsFailureReason) {
    super(reason);
    this.reason = reason;
  }
}

export const MlsFailure = {
  throw(
    code: "PRECONDITION_FAILED" | "FORBIDDEN",
    reason: MlsFailureReason,
    message: string,
  ): never {
    throw new TRPCError({ code, message, cause: new MlsFailureCause(reason) });
  },
  /** Exposed to clients as `error.data.reason` by the tRPC error formatter. */
  reasonOf(error: TRPCError): MlsFailureReason | null {
    return error.cause instanceof MlsFailureCause ? error.cause.reason : null;
  },
} as const;
