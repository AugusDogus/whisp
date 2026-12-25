// Not @sentry/nextjs: its client entry also ships replay, feedback and tracing.
import { init } from "@sentry/browser";

import { reportFailure } from "@acme/api/diagnostics";

import { reportingOptions } from "./lib/diagnostics";

const options = reportingOptions();
if (options) {
  init(options);
  window.addEventListener("error", (event) => {
    if (event instanceof ErrorEvent)
      reportFailure("browser.error", event.error);
  });
  window.addEventListener("unhandledrejection", (event) => {
    if (
      !(event.reason instanceof Error && event.reason.name === "AbortError")
    ) {
      reportFailure("browser.rejection", event.reason);
    }
  });
}
