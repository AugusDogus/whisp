import { QueryClient, QueryCache, MutationCache } from "@tanstack/react-query";
import { TRPCClientError } from "@trpc/client";

import { reportFailure } from "@acme/api/diagnostics";

// A tRPC response is handled on the server. Only report client transport failures here.
function requestFailed(error: Error) {
  if (typeof window === "undefined" || error.name === "AbortError") return;
  if (
    error instanceof TRPCClientError &&
    (error.data || error.cause?.name === "AbortError")
  )
    return;
  reportFailure("browser.request", error);
}

export const createQueryClient = () =>
  new QueryClient({
    queryCache: new QueryCache({ onError: requestFailed }),
    mutationCache: new MutationCache({ onError: requestFailed }),
    defaultOptions: {
      queries: {
        // With SSR, we usually want to set some default staleTime
        // above 0 to avoid refetching immediately on the client
        staleTime: 30 * 1000,
      },
    },
  });
