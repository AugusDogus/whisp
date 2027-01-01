import type { PreviewScope } from "../uploadthing/preview-scope";

import { asc } from "drizzle-orm";

import { eq, sql } from "@acme/db";
import type { db } from "@acme/db/client";
import { FileDeletion, PreviewUpload } from "@acme/db/schema";

import { PreviewUploads } from "../uploadthing/preview-uploads";

type DeleteFile = (key: string) => Promise<{ success: boolean }>;

export const FileDeletions = {
  // Legacy messages predate fileKey. Only accept the provider's /f/ URL.
  keyOf(message: { fileKey: string | null; fileUrl: string }) {
    return (
      message.fileKey ??
      /^https:\/\/(?:[^/]+\.)?(?:ufs\.sh|utfs\.io)\/f\/([^/?#]+)(?:[?#].*)?$/.exec(
        message.fileUrl,
      )?.[1]
    );
  },

  /**
   * Attempts an immediate storage deletion for `fileKey`. On failure or throw,
   * queues the key in `FileDeletion` so `SafetyCleanup` retries it instead of
   * leaving viewed media orphaned in storage.
   */
  async deleteOrQueue(
    database: typeof db,
    scope: PreviewScope | undefined,
    fileKey: string,
    deleteFile: DeleteFile,
  ): Promise<
    | { status: "skipped" }
    | { status: "deleted" }
    | { status: "queued"; error?: unknown }
  > {
    if (!(await PreviewUploads.canDelete(database, scope, fileKey))) {
      return { status: "skipped" };
    }
    let failure: unknown;
    let deleted = false;
    try {
      const result = await deleteFile(fileKey);
      deleted = result.success;
    } catch (error) {
      failure = error;
    }
    if (deleted) {
      await database
        .delete(PreviewUpload)
        .where(eq(PreviewUpload.fileKey, fileKey));
      return { status: "deleted" };
    }
    await database
      .insert(FileDeletion)
      .values({ fileKey })
      .onConflictDoNothing();
    return failure === undefined
      ? { status: "queued" }
      : { status: "queued", error: failure };
  },

  async process(
    database: typeof db,
    scope: PreviewScope | undefined,
    fileKey: string,
    deleteFile: DeleteFile,
    now = new Date(),
  ) {
    // Stamp before calling storage so even a terminated worker yields to other jobs.
    const attempt = await database
      .update(FileDeletion)
      .set({ lastAttemptAt: now })
      .where(eq(FileDeletion.fileKey, fileKey));
    if (attempt.rowsAffected === 0) return { status: "skipped" } as const;
    if (!(await PreviewUploads.canDelete(database, scope, fileKey))) {
      await database
        .delete(FileDeletion)
        .where(eq(FileDeletion.fileKey, fileKey));
      return { status: "skipped" } as const;
    }
    try {
      const result = await deleteFile(fileKey);
      if (!result.success) return { status: "failed" } as const;
    } catch {
      // The durable job remains pending, with its original creation date intact.
      return { status: "failed" } as const;
    }
    await database.transaction(async (tx) => {
      await tx.delete(PreviewUpload).where(eq(PreviewUpload.fileKey, fileKey));
      await tx.delete(FileDeletion).where(eq(FileDeletion.fileKey, fileKey));
    });
    return { status: "deleted" } as const;
  },

  async run(
    database: typeof db,
    scope: PreviewScope | undefined,
    deleteFile: DeleteFile,
    now = new Date(),
  ) {
    const pending = await database
      .select({ fileKey: FileDeletion.fileKey })
      .from(FileDeletion)
      .orderBy(
        asc(
          sql`coalesce(${FileDeletion.lastAttemptAt}, ${FileDeletion.createdAt})`,
        ),
        asc(FileDeletion.createdAt),
        asc(FileDeletion.fileKey),
      )
      .limit(100);
    let failed = 0;
    let deleted = 0;
    for (const file of pending) {
      const result = await FileDeletions.process(
        database,
        scope,
        file.fileKey,
        deleteFile,
        now,
      );
      if (result.status === "failed") failed++;
      if (result.status === "deleted") deleted++;
    }
    return { deleted, failed };
  },
} as const;
