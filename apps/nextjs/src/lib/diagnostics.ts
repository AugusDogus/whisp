import * as Sentry from "@sentry/nextjs";

import { scrubEvent } from "@acme/api/diagnostics";

export function startReporting() {
  const dsn = process.env.NEXT_PUBLIC_SENTRY_DSN;
  if (!dsn) return;
  const revision = process.env.NEXT_PUBLIC_VERCEL_GIT_COMMIT_SHA;
  return Sentry.init({
    dsn,
    environment: process.env.NEXT_PUBLIC_VERCEL_ENV ?? process.env.NODE_ENV,
    release: revision ? `whisp-web@${revision}` : undefined,
    defaultIntegrations: false,
    maxBreadcrumbs: 0,
    tracePropagationTargets: [],
    beforeSend: scrubEvent,
  });
}
