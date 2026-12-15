import { reportFailure } from "@acme/api/diagnostics";

import { startReporting } from "./lib/diagnostics";

if (process.env.NEXT_PUBLIC_SENTRY_DSN) {
  startReporting();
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
