import { afterAll, describe, expect, test } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import {
  createRouteHandler,
  createUploadthing,
  type FileRouter,
} from "uploadthing/server";
import { z } from "zod/v4";

import { createIngest } from "./uploadthing";

const apiKey = "sk_test_native_dev";
const appId = "testapp";
const uploadsDir = mkdtempSync(join(tmpdir(), "native-dev-ut-"));
const completed: {
  metadata: unknown;
  file: { key: string; ufsUrl: string; size: number };
}[] = [];

// Ports are assigned before the router config, so bind placeholders first.
const ingestServer = Bun.serve({
  hostname: "127.0.0.1",
  port: 0,
  fetch: () => new Response(null, { status: 503 }),
});
const filesServer = Bun.serve({
  hostname: "127.0.0.1",
  port: 0,
  fetch: () => new Response(null, { status: 503 }),
});
const apiServer = Bun.serve({
  hostname: "127.0.0.1",
  port: 0,
  fetch: () => new Response(null, { status: 503 }),
});
const ingestOrigin = `http://127.0.0.1:${ingestServer.port}`;
const filesOrigin = `http://127.0.0.1:${filesServer.port}`;
const apiOrigin = `http://127.0.0.1:${apiServer.port}`;

const ut = createIngest({
  apiKey,
  appId,
  publicIngestOrigin: ingestOrigin,
  loopbackIngestOrigin: ingestOrigin,
  publicFilesOrigin: filesOrigin,
  uploadsDir,
  callbackTimeoutMs: 10_000,
});
ingestServer.reload({ fetch: ut.ingest });
filesServer.reload({ fetch: ut.files });

const f = createUploadthing();
const router = {
  imageUploader: f(
    { blob: { maxFileSize: "1GB", maxFileCount: 1 } },
    { awaitServerData: true },
  )
    .input(z.object({ draftId: z.string() }))
    .middleware(({ input }) => ({ userId: "user-1", draftId: input.draftId }))
    .onUploadComplete(({ metadata, file }) => {
      completed.push({ metadata, file });
      return { uploadedBy: metadata.userId };
    }),
} satisfies FileRouter;

const handler = createRouteHandler({
  router,
  config: {
    token: Buffer.from(
      JSON.stringify({
        apiKey,
        appId,
        regions: ["local"],
        ingestHost: "unused",
      }),
    ).toString("base64"),
    ingestUrl: ingestOrigin,
    apiUrl: ingestOrigin,
    callbackUrl: `${apiOrigin}/api/uploadthing`,
    isDev: false,
    logLevel: "Error",
  },
});
apiServer.reload({ fetch: handler });

afterAll(() => {
  for (const server of [ingestServer, filesServer, apiServer])
    server.stop(true);
  rmSync(uploadsDir, { recursive: true, force: true });
});

const multipart = (bytes: Uint8Array) => {
  const boundary = "whisp-test";
  const head = `--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="draft.age"\r\nContent-Type: application/octet-stream\r\n\r\n`;
  const tail = `\r\n--${boundary}--\r\n`;
  return {
    body: Buffer.concat([
      Buffer.from(head),
      Buffer.from(bytes),
      Buffer.from(tail),
    ]),
    contentType: `multipart/form-data; boundary=${boundary}`,
  };
};

const presign = async (size: number) => {
  // Same request whisp_mls send_api.rs makes.
  const response = await fetch(
    `${apiOrigin}/api/uploadthing?actionType=upload&slug=imageUploader`,
    {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "x-uploadthing-version": "7.7.4",
      },
      body: JSON.stringify({
        files: [
          {
            name: "draft.age",
            size,
            type: "application/octet-stream",
            lastModified: 0,
          },
        ],
        input: { draftId: "draft-1" },
      }),
    },
  );
  expect(response.status).toBe(200);
  const [target] = (await response.json()) as { url: string; key: string }[];
  if (!target) throw new Error("no presigned target");
  return target;
};

describe("uploadthing fake", () => {
  test("runs the real uploadthing callback and serves the stored file", async () => {
    const bytes = crypto.getRandomValues(new Uint8Array(4096));
    const target = await presign(bytes.byteLength);
    const { body, contentType } = multipart(bytes);
    const put = await fetch(target.url, {
      method: "PUT",
      headers: { "content-type": contentType },
      body,
    });
    expect(put.status).toBe(200);
    expect(((await put.json()) as { serverData: unknown }).serverData).toEqual({
      uploadedBy: "user-1",
    });

    const done = completed.find((entry) => entry.file.key === target.key);
    expect(done?.metadata).toEqual({ userId: "user-1", draftId: "draft-1" });
    expect(done?.file.ufsUrl).toBe(`${filesOrigin}/f/${target.key}`);
    const download = await fetch(`${filesOrigin}/f/${target.key}`);
    expect(new Uint8Array(await download.arrayBuffer())).toEqual(bytes);
  });

  test("rejects a tampered presigned URL without calling back", async () => {
    const target = await presign(16);
    const tampered = target.url.replace(
      "x-ut-file-size=16",
      "x-ut-file-size=17",
    );
    const before = completed.length;
    const { body, contentType } = multipart(new Uint8Array(17));
    const put = await fetch(tampered, {
      method: "PUT",
      headers: { "content-type": contentType },
      body,
    });
    expect(put.status).toBe(403);
    expect(completed.length).toBe(before);
  });

  test("deleteFiles removes stored files", async () => {
    const target = await presign(8);
    const { body, contentType } = multipart(new Uint8Array(8));
    expect(
      (
        await fetch(target.url, {
          method: "PUT",
          headers: { "content-type": contentType },
          body,
        })
      ).status,
    ).toBe(200);
    const response = await fetch(`${ingestOrigin}/v6/deleteFiles`, {
      method: "POST",
      headers: {
        "x-uploadthing-api-key": apiKey,
        "content-type": "application/json",
      },
      body: JSON.stringify({ fileKeys: [target.key] }),
    });
    expect(await response.json()).toEqual({ success: true, deletedCount: 1 });
    expect((await fetch(`${filesOrigin}/f/${target.key}`)).status).toBe(404);
  });
});
