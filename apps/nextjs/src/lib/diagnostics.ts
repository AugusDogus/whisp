import { scrubEvent } from "@acme/api/diagnostics";

/** Sentry options shared by the browser and the server; undefined without a DSN. */
export function reportingOptions() {
  const dsn = process.env.NEXT_PUBLIC_SENTRY_DSN;
  if (!dsn) return;
  const revision = process.env.NEXT_PUBLIC_VERCEL_GIT_COMMIT_SHA;
  return {
    dsn,
    environment: process.env.NEXT_PUBLIC_VERCEL_ENV ?? process.env.NODE_ENV,
    release: revision ? `whisp-web@${revision}` : undefined,
    defaultIntegrations: false as const,
    maxBreadcrumbs: 0,
    tracePropagationTargets: [],
    beforeSend: scrubEvent,
  };
}
