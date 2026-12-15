import { expect, test } from "bun:test";

import { scrubEvent } from "./diagnostics";

test("web errors retain code locations and discard sensitive request and SDK fields", () => {
  const event = scrubEvent({
    type: undefined,
    message: "private",
    request: {
      url: "https://example.com/private",
      headers: { cookie: "private" },
    },
    extra: { auth: "private" },
    user: { id: "private" },
    tags: {
      operation: "trpc",
      procedure: "mls.delivery",
      status: 503,
      token: "private",
    },
    breadcrumbs: [{ message: "private" }],
    exception: {
      values: [
        {
          type: "TypeError",
          value: "private",
          stacktrace: {
            frames: [
              {
                filename: "https://example.com/private/main.js?token=private",
                lineno: 14,
                vars: { body: "private" },
                context_line: "private",
              },
            ],
          },
        },
      ],
    },
  });
  expect(JSON.stringify(event)).not.toContain("private");
  expect(event.tags).toEqual({
    operation: "trpc",
    procedure: "mls.delivery",
    status: "503",
  });
  expect(event.exception?.values?.[0]?.stacktrace?.frames).toEqual([
    { filename: "main.js", lineno: 14 },
  ]);
});

test("unexpected tags, exception classes and local file paths cannot become issue names", () => {
  const event = scrubEvent({
    type: undefined,
    tags: { operation: "private", procedure: "private.data", status: 999 },
    exception: {
      values: [
        {
          type: "private",
          value: "private",
          stacktrace: {
            frames: [
              { filename: "file:///private/media.jpg" },
              { filename: "file:///private/routes.cjs", lineno: 6 },
            ],
          },
        },
      ],
    },
  });
  expect(event.tags).toEqual({ operation: "unhandled" });
  expect(event.exception?.values?.[0]?.type).toBe("Error");
  expect(JSON.stringify(event)).not.toContain("private");
  expect(event.exception?.values?.[0]?.stacktrace?.frames).toEqual([
    { filename: "routes.cjs", lineno: 6 },
  ]);
});
