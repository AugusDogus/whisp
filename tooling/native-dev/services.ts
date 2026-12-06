// Long-running fake services for the native dev stack: the Upstash REST shim,
// the UploadThing ingest (HTTPS), and the UploadThing file server (HTTP).
// Started by `cli.ts up`; run directly only for debugging.
import { bindHost, fakes, paths, ports, urls } from "./config";
import { createIngest } from "./uploadthing";
import { upstashHandler } from "./upstash";

const log = (message: string) =>
  console.log(`[native-dev services] ${message}`);

const redis = Bun.serve({
  hostname: "127.0.0.1",
  port: ports.redis,
  fetch: upstashHandler(fakes.redisToken),
});

const ut = createIngest({
  apiKey: fakes.uploadthing.apiKey,
  appId: fakes.uploadthing.appId,
  publicIngestOrigin: urls.ingestPublic,
  loopbackIngestOrigin: urls.ingestLoopback,
  publicFilesOrigin: urls.filesPublic,
  uploadsDir: paths.uploads,
  log,
});

const ingest = Bun.serve({
  hostname: bindHost,
  port: ports.ingest,
  tls: { cert: Bun.file(paths.serverCert), key: Bun.file(paths.serverKey) },
  // Upload bodies can be large videos.
  maxRequestBodySize: 1024 * 1024 * 1024,
  idleTimeout: 120,
  fetch: ut.ingest,
});

const files = Bun.serve({
  hostname: bindHost,
  port: ports.files,
  fetch: ut.files,
});

log(`upstash shim on ${redis.url.href}`);
log(
  `uploadthing ingest on https://${bindHost}:${ingest.port} (public ${urls.ingestPublic})`,
);
log(
  `uploadthing files on http://${bindHost}:${files.port} (public ${urls.filesPublic})`,
);
