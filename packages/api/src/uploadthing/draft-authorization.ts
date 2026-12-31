import { TRPCError } from "@trpc/server";
import { UploadThingError } from "uploadthing/server";

import { and, eq, isNull, sql } from "@acme/db";
import type { db as database } from "@acme/db/client";
import { MlsDraft } from "@acme/db/schema";

import { validateDraft } from "../services/mls";
import { MlsFailure } from "../services/mls-failure";

/**
 * Draft checks before an upload URL is issued. UploadThing answers every other
 * error with a 500, which native senders retry until the draft expires, so
 * refusals that a retry cannot fix need their own status.
 */
export const DraftAuthorization = {
  async require(db: typeof database, senderId: string, draftId: string) {
    try {
      return await validateDraft(db, senderId, draftId);
    } catch (error) {
      if (!(error instanceof TRPCError)) throw error;
      switch (MlsFailure.reasonOf(error)) {
        case "recipients_changed":
        case "expired": {
          // The upload callback refuses this draft from now on, so failing the
          // send can never hide a delivery. A draft that a callback completed
          // meanwhile is not matched and keeps the retryable error: the sender
          // then finds the delivery through `uploadStatus`.
          const [failed] = await db
            .update(MlsDraft)
            .set({
              failure: sql`coalesce(${MlsDraft.failure}, ${error.message})`,
            })
            .where(
              and(
                eq(MlsDraft.id, draftId),
                eq(MlsDraft.senderId, senderId),
                isNull(MlsDraft.completedAt),
              ),
            )
            .returning({ id: MlsDraft.id });
          if (!failed) throw error;
          throw new UploadThingError({
            code: "BAD_REQUEST",
            message: error.message,
            cause: error,
          });
        }
        // The sender can fix these, then retry the same draft.
        case "sharing_restricted":
        case "device_unavailable":
          throw new UploadThingError({
            code: "FORBIDDEN",
            message: error.message,
            cause: error,
          });
        default:
          throw error;
      }
    }
  },
} as const;
