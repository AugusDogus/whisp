import type { PreviewScope } from "../uploadthing/preview-scope";

import { and, isNotNull, lte, ne } from "drizzle-orm";

import { or, sql } from "@acme/db";
import type { db } from "@acme/db/client";
import {
  AbuseEnforcement,
  AbuseReport,
  AccountSuspension,
} from "@acme/db/schema";

import { FileDeletions } from "./file-deletions";
import { MessageRetention } from "./message-retention";
import { MlsStorageRetention } from "./mls-retention";

export const SafetyCleanup = {
  async run(
    database: typeof db,
    scope: PreviewScope | undefined,
    deleteFile: (key: string) => Promise<{ success: boolean }>,
    now = new Date(),
  ) {
    const messages = await database.transaction(async (tx) => {
      await tx
        .delete(AccountSuspension)
        .where(lte(AccountSuspension.expiresAt, now));
      await tx
        .delete(AbuseEnforcement)
        .where(lte(AbuseEnforcement.expiresAt, now));
      await tx
        .delete(AbuseReport)
        .where(
          or(
            lte(
              AbuseReport.createdAt,
              new Date(now.getTime() - 14 * 86400_000),
            ),
            and(
              ne(AbuseReport.status, "pending"),
              isNotNull(AbuseReport.reviewedAt),
              lte(
                AbuseReport.reviewedAt,
                new Date(now.getTime() - 7 * 86400_000),
              ),
            ),
            sql`${AbuseReport.reporterId} is null or ${AbuseReport.reportedUserId} is null`,
          ),
        );
      const purgedMessages = await MessageRetention.purge(tx, now);
      const purgedMls = await MlsStorageRetention.purge(tx, now);
      return { ...purgedMessages, mls: purgedMls };
    });
    const files = await FileDeletions.run(database, scope, deleteFile, now);
    return { ...files, messages };
  },
} as const;
