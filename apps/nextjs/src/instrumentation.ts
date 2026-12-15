import type { Instrumentation } from "next";

import { reportFailure } from "@acme/api/diagnostics";

export async function register() {
  if (process.env.NEXT_PUBLIC_SENTRY_DSN) {
    const { startReporting } = await import("./lib/diagnostics");
    const { vercelWaitUntil } = await import("@sentry/core/server");
    const client = startReporting();
    // Keep the function alive for handled errors, including work queued with after().
    client?.on("beforeSendEvent", () => {
      vercelWaitUntil(Promise.resolve(client.flush(2000)));
    });
  }
}

export const onRequestError: Instrumentation.onRequestError = async (
  error,
  _request,
  context,
) => {
  if (!process.env.NEXT_PUBLIC_SENTRY_DSN) return;
  reportFailure(`server.${context.routeType}`, error);
  const { flush } = await import("@sentry/nextjs");
  await flush(2000);
};
