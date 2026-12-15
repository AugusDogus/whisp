"use client";

import { useEffect } from "react";

import { reportFailure } from "@acme/api/diagnostics";

export default function GlobalError({
  error,
  reset,
}: {
  error: Error & { digest?: string };
  reset: () => void;
}) {
  useEffect(() => {
    // Next already reports server component failures on the server.
    if (!error.digest) reportFailure("browser.render", error);
  }, [error]);
  return (
    <html lang="en">
      <body>
        <main>
          <h1>whisp couldn’t display this page</h1>
          <button onClick={reset}>Try again</button>
        </main>
      </body>
    </html>
  );
}
