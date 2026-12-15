import { NextResponse } from "next/server";

import { UTApi } from "uploadthing/server";

import { reportFailure } from "@acme/api/diagnostics";
import { PreviewScope } from "@acme/api/preview-scope";
import { SafetyCleanup } from "@acme/api/safety-cleanup";
import { and, isNull, lt } from "@acme/db";
import { db } from "@acme/db/client";
import { MlsDraft, MlsKeyPackage } from "@acme/db/schema";

import { env } from "~/env";

/**
 * Cleanup old messages that have been soft-deleted for more than 30 days
 * and their associated delivery records.
 *
 * This endpoint is triggered by Vercel Cron (see vercel.json).
 */
export async function GET(request: Request) {
  // Verify the request is from Vercel Cron
  const authHeader = request.headers.get("authorization");
  const cronSecret = env.CRON_SECRET;

  if (!cronSecret || authHeader !== `Bearer ${cronSecret}`) {
    return NextResponse.json({ error: "Unauthorized" }, { status: 401 });
  }

  try {
    const { messages, ...safety } = await SafetyCleanup.run(
      db,
      PreviewScope.fromEnvironment(process.env),
      // Instantiate storage lazily so configuration/provider failures cannot skip expiry.
      (key) => new UTApi().deleteFiles(key),
    );
    // Abandoned encrypted uploads and unreserved expired KeyPackages.
    await db
      .delete(MlsDraft)
      .where(
        and(isNull(MlsDraft.completedAt), lt(MlsDraft.expiresAt, new Date())),
      );
    await db
      .delete(MlsKeyPackage)
      .where(
        and(
          isNull(MlsKeyPackage.operationId),
          lt(MlsKeyPackage.expiresAt, new Date()),
        ),
      );
    if (safety.failed > 0) reportFailure("cleanup.files");
    return NextResponse.json(
      {
        success: safety.failed === 0,
        safety,
        ...messages,
        ...(safety.failed > 0
          ? {
              error:
                "Some account files could not be deleted. Database expiry completed; file jobs remain queued for retry.",
            }
          : {}),
        timestamp: new Date().toISOString(),
      },
      { status: safety.failed > 0 ? 503 : 200 },
    );
  } catch (error) {
    reportFailure("cleanup.database", error);
    console.error("Error cleaning up messages");
    return NextResponse.json(
      {
        error: "Failed to cleanup messages",
      },
      { status: 500 },
    );
  }
}
