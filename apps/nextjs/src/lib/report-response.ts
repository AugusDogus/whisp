import { reportFailure } from "@acme/api/diagnostics";

// Some providers return an error response instead of throwing. Next reports throws separately.
export function reportResponse<T extends Request>(
  operation: "auth" | "upload",
  handler: (request: T) => Promise<Response>,
) {
  return async (request: T) => {
    const response = await handler(request);
    if (response.status >= 500)
      reportFailure(operation, undefined, { status: response.status });
    return response;
  };
}
