import type { ErrorEvent } from "@sentry/core";

import { captureException, captureMessage, getClient } from "@sentry/core";

const operations = [
  "browser.error",
  "browser.rejection",
  "browser.render",
  "browser.request",
  "server.render",
  "server.route",
  "server.action",
  "server.middleware",
  "trpc",
  "auth",
  "upload",
  "health.database",
  "cleanup.database",
  "cleanup.files",
  "push.transport",
  "push.response",
  "push.credentials",
  "report.alert",
  "message.delete",
  "browser.signin",
  "discord.details",
] as const;
type Operation = (typeof operations)[number];

// Only pass code-defined procedure names, never a request path or query string.
export function reportFailure(
  operation: Operation,
  error?: unknown,
  details: { status?: number; procedure?: string } = {},
) {
  if (!getClient()) {
    if (!("window" in globalThis) && process.env.NODE_ENV !== "test") {
      console.error("whisp operation failed", operation, details.status);
    }
    return;
  }
  const tags = { operation, ...details };
  if (error instanceof Error) captureException(error, { tags });
  else captureMessage(operation, { tags, level: "error" });
}

// Rebuild the event instead of guessing which SDK or provider fields hold
// cookies, SQL parameters, OAuth credentials, signed URLs or user content.
export function scrubEvent(event: ErrorEvent): ErrorEvent {
  const { operation, procedure, status } = event.tags ?? {};
  const action = operations.find((name) => name === operation) ?? "unhandled";
  const tags: Record<string, string> = { operation: action };
  if (
    action === "trpc" &&
    typeof procedure === "string" &&
    /^[a-zA-Z]+\.[a-zA-Z]+$/.test(procedure)
  )
    tags.procedure = procedure;
  if (
    typeof status === "number" &&
    Number.isInteger(status) &&
    status >= 100 &&
    status <= 599
  )
    tags.status = String(status);
  const message = tags.procedure ? `${action} ${tags.procedure}` : action;
  const values = event.exception?.values?.map((exception) => {
    const type =
      exception.type &&
      /^(?:Error|TypeError|RangeError|SyntaxError|ReferenceError|TRPCError|LibsqlError|ZodError)$/.test(
        exception.type,
      )
        ? exception.type
        : "Error";
    const frames = exception.stacktrace?.frames?.flatMap(
      ({ filename, lineno, colno, in_app }) => {
        const file = filename?.split(/[?#]/, 1)[0]?.split("/").pop();
        return file && /^[\w.-]{1,120}\.[cm]?js$/.test(file)
          ? [{ filename: file, lineno, colno, in_app }]
          : [];
      },
    );
    return {
      type,
      value: message,
      ...(frames?.length ? { stacktrace: { frames } } : {}),
    };
  });
  return {
    type: undefined,
    event_id: event.event_id,
    timestamp: event.timestamp,
    platform: event.platform,
    environment: event.environment,
    release: event.release,
    level: event.level,
    tags,
    message,
    fingerprint: ["whisp-web", message, "{{ default }}"],
    ...(values?.length ? { exception: { values } } : {}),
  };
}
