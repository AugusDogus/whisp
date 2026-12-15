import {
  defaultShouldDehydrateQuery,
  QueryClient,
  QueryCache,
  MutationCache,
} from "@tanstack/react-query";
import { TRPCClientError } from "@trpc/client";
import SuperJSON from "superjson";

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
      dehydrate: {
        serializeData: SuperJSON.serialize,
        shouldDehydrateQuery: (query) =>
          defaultShouldDehydrateQuery(query) ||
          query.state.status === "pending",
        shouldRedactErrors: () => {
          // We should not catch Next.js server errors
          // as that's how Next.js detects dynamic pages
          // so we cannot redact them.
          // Next.js also automatically redacts errors for us
          // with better digests.
          return false;
        },
      },
      hydrate: {
        deserializeData: SuperJSON.deserialize,
      },
    },
  });
