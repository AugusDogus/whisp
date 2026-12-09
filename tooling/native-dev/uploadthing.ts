// Local stand-in for UploadThing v7 (ingest, callbacks, file storage, UTApi).
//
// Flow, matching uploadthing@7.7.4 with `isDev: false`:
// 1. The API's upload action signs `<ingest>/<key>?expires=...&x-ut-*=...` with
//    HMAC-SHA256(apiKey) and POSTs `/route-metadata` (fileKeys, metadata,
//    callbackUrl, callbackSlug) here with `x-uploadthing-api-key`.
// 2. The device PUTs a multipart body (part `file`) to the presigned URL. We
//    verify the signature and expiry, store the bytes, and POST the signed
//    `uploadthing-hook: callback` request to the API's callback URL.
// 3. The API runs `onUploadComplete` and POSTs `/callback-result` back here; the
//    pending PUT then answers with the file data (and `serverData`).
// Stored files are served from `/f/<key>` on a plain HTTP port.
import { createHash, createHmac, timingSafeEqual } from "node:crypto";
import { existsSync, mkdirSync, rmSync } from "node:fs";
import { join } from "node:path";

export type IngestOptions = {
  apiKey: string;
  appId: string;
  /** Origin embedded in presigned URLs (what devices connect to). */
  publicIngestOrigin: string;
  /** Origin the API process uses to reach this server for `/callback-result`. */
  loopbackIngestOrigin: string;
  /** Origin of the file server, used for `ufsUrl`. */
  publicFilesOrigin: string;
  uploadsDir: string;
  callbackTimeoutMs?: number;
  log?: (message: string) => void;
};

type Registration = {
  metadata: unknown;
  callbackUrl: string;
  callbackSlug: string;
  awaitServerData: boolean;
  registeredAt: number;
};

type StoredFile = { name: string; type: string; size: number };

/**
 * The `file` part of a multipart body, read from the raw bytes. Bun 1.2's
 * `Request.formData()` returns an empty file for some binary parts (for
 * example all-zero bytes), and encrypted uploads are arbitrary binary.
 */
export function multipartFilePart(
  body: Uint8Array,
  contentType: string,
): Uint8Array | undefined {
  const match = /boundary=(?:"([^"]+)"|([^;\s]+))/i.exec(contentType);
  const boundary = match?.[1] ?? match?.[2];
  if (!boundary) return undefined;
  const bytes = Buffer.from(body.buffer, body.byteOffset, body.byteLength);
  const delimiter = Buffer.from(`--${boundary}`);
  const nextDelimiter = Buffer.from(`\r\n--${boundary}`);
  const headerEnd = Buffer.from("\r\n\r\n");
  let at = bytes.indexOf(delimiter);
  while (at !== -1) {
    const headersStart = at + delimiter.length + 2;
    const headersStop = bytes.indexOf(headerEnd, headersStart);
    if (headersStop === -1) return undefined;
    const contentStart = headersStop + headerEnd.length;
    const contentStop = bytes.indexOf(nextDelimiter, contentStart);
    if (contentStop === -1) return undefined;
    const headers = bytes
      .subarray(headersStart, headersStop)
      .toString("latin1");
    if (/content-disposition:[^\r\n]*\bname="file"/i.test(headers))
      return new Uint8Array(bytes.subarray(contentStart, contentStop));
    at = contentStop + 2;
  }
  return undefined;
}

type Pending = {
  resolve: (callbackData: unknown) => void;
  reject: (error: Error) => void;
};

const KEY_PATTERN = /^[A-Za-z0-9_-]{8,128}$/;
const SIGNATURE_PREFIX = "hmac-sha256=";

export const sign = (payload: string, apiKey: string) =>
  `${SIGNATURE_PREFIX}${createHmac("sha256", apiKey).update(payload).digest("hex")}`;

const signatureMatches = (expected: string, actual: string) => {
  const a = Buffer.from(expected);
  const b = Buffer.from(actual);
  return a.length === b.length && timingSafeEqual(a, b);
};

const error = (status: number, message: string) =>
  Response.json({ error: message }, { status });

export function createIngest(options: IngestOptions) {
  const log = options.log ?? (() => undefined);
  const registrations = new Map<string, Registration>();
  const pending = new Map<string, Pending>();
  const files = new Map<string, StoredFile>();
  const timeoutMs = options.callbackTimeoutMs ?? 60_000;
  mkdirSync(options.uploadsDir, { recursive: true });

  const filePath = (key: string) => join(options.uploadsDir, key);
  const ufsUrl = (key: string) => `${options.publicFilesOrigin}/f/${key}`;

  const authorized = (request: Request) =>
    request.headers.get("x-uploadthing-api-key") === options.apiKey;

  async function routeMetadata(request: Request) {
    if (!authorized(request))
      return error(401, "Invalid x-uploadthing-api-key");
    const body = (await request.json()) as {
      fileKeys?: unknown;
      metadata?: unknown;
      callbackUrl?: unknown;
      callbackSlug?: unknown;
      awaitServerData?: unknown;
    };
    if (
      !Array.isArray(body.fileKeys) ||
      typeof body.callbackUrl !== "string" ||
      typeof body.callbackSlug !== "string"
    )
      return error(
        400,
        "route-metadata needs fileKeys, callbackUrl, and callbackSlug",
      );
    for (const key of body.fileKeys) {
      if (typeof key !== "string" || !KEY_PATTERN.test(key))
        return error(400, `Invalid file key ${String(key)}`);
      registrations.set(key, {
        metadata: body.metadata ?? {},
        callbackUrl: body.callbackUrl,
        callbackSlug: body.callbackSlug,
        awaitServerData: body.awaitServerData !== false,
        registeredAt: Date.now(),
      });
    }
    log(
      `registered ${body.fileKeys.length} upload(s) for ${body.callbackSlug}`,
    );
    return Response.json({ ok: true });
  }

  async function callbackResult(request: Request) {
    if (!authorized(request))
      return error(401, "Invalid x-uploadthing-api-key");
    const body = (await request.json()) as {
      fileKey?: unknown;
      callbackData?: unknown;
      error?: unknown;
    };
    if (typeof body.fileKey !== "string")
      return error(400, "callback-result needs fileKey");
    const waiter = pending.get(body.fileKey);
    if (waiter) {
      pending.delete(body.fileKey);
      if (typeof body.error === "string") waiter.reject(new Error(body.error));
      else waiter.resolve(body.callbackData ?? null);
    }
    return Response.json({ ok: true });
  }

  /** Verifies the presigned URL exactly as UploadThing signs it: the HMAC of the
   * full URL (public origin, path, query) before the trailing `signature`. */
  function verifyPresigned(url: URL) {
    const key = url.pathname.slice(1);
    if (!KEY_PATTERN.test(key))
      return {
        ok: false as const,
        status: 404,
        message: "Unknown upload path",
      };
    const marker = url.search.lastIndexOf("&signature=");
    if (marker < 0)
      return { ok: false as const, status: 403, message: "Missing signature" };
    const signed = `${options.publicIngestOrigin}${url.pathname}${url.search.slice(0, marker)}`;
    const signature = decodeURIComponent(
      url.search.slice(marker + "&signature=".length),
    );
    if (!signatureMatches(sign(signed, options.apiKey), signature))
      return { ok: false as const, status: 403, message: "Invalid signature" };
    const expires = Number(url.searchParams.get("expires"));
    if (!Number.isFinite(expires) || expires < Date.now())
      return {
        ok: false as const,
        status: 403,
        message: "Presigned URL expired",
      };
    if (url.searchParams.get("x-ut-identifier") !== options.appId)
      return {
        ok: false as const,
        status: 403,
        message: "Presigned URL is for another app",
      };
    // UploadThing encodes each value with encodeURIComponent before URLSearchParams.
    const param = (name: string) => {
      const value = url.searchParams.get(name);
      return value === null ? undefined : decodeURIComponent(value);
    };
    return {
      ok: true as const,
      key,
      name: param("x-ut-file-name") ?? key,
      size: Number(param("x-ut-file-size")),
      type: param("x-ut-file-type") ?? "application/octet-stream",
      customId: param("x-ut-custom-id") ?? null,
    };
  }

  async function upload(request: Request) {
    const url = new URL(request.url);
    const presigned = verifyPresigned(url);
    if (!presigned.ok) return error(presigned.status, presigned.message);
    const registration = registrations.get(presigned.key);
    if (!registration)
      return error(404, "No route metadata was registered for this file key");

    let bytes: Uint8Array;
    const contentType = request.headers.get("content-type") ?? "";
    if (contentType.startsWith("multipart/form-data")) {
      const part = multipartFilePart(
        new Uint8Array(await request.arrayBuffer()),
        contentType,
      );
      if (!part) return error(400, "Multipart body has no `file` part");
      bytes = part;
    } else {
      bytes = new Uint8Array(await request.arrayBuffer());
    }
    if (Number.isFinite(presigned.size) && bytes.byteLength !== presigned.size)
      return error(
        400,
        `Uploaded ${bytes.byteLength} bytes; the presigned URL allows exactly ${presigned.size}`,
      );

    await Bun.write(filePath(presigned.key), bytes);
    files.set(presigned.key, {
      name: presigned.name,
      type: presigned.type,
      size: bytes.byteLength,
    });
    const fileUrl = ufsUrl(presigned.key);
    const file = {
      name: presigned.name,
      size: bytes.byteLength,
      type: presigned.type,
      customId: presigned.customId,
      key: presigned.key,
      url: fileUrl,
      appUrl: fileUrl,
      ufsUrl: fileUrl,
      fileHash: createHash("md5").update(bytes).digest("hex"),
      lastModified: Date.now(),
    };
    const payload = JSON.stringify({
      status: "uploaded",
      file,
      origin: options.loopbackIngestOrigin,
      metadata: registration.metadata,
    });

    const result = new Promise<unknown>((resolve, reject) => {
      pending.set(presigned.key, { resolve, reject });
    });
    const timer = setTimeout(() => {
      pending
        .get(presigned.key)
        ?.reject(new Error(`No callback-result within ${timeoutMs} ms`));
      pending.delete(presigned.key);
    }, timeoutMs);

    const callback = new URL(registration.callbackUrl);
    if (!callback.searchParams.has("slug"))
      callback.searchParams.set("slug", registration.callbackSlug);
    let callbackStatus: number;
    try {
      const response = await fetch(callback, {
        method: "POST",
        headers: {
          "content-type": "application/json",
          "uploadthing-hook": "callback",
          "x-uploadthing-signature": sign(payload, options.apiKey),
        },
        body: payload,
      });
      callbackStatus = response.status;
      await response.arrayBuffer();
    } catch (cause) {
      clearTimeout(timer);
      pending.delete(presigned.key);
      log(`callback to ${callback.origin} failed: ${String(cause)}`);
      return error(
        502,
        "The API upload callback could not be reached. The stored file is kept; retry the upload.",
      );
    }
    if (callbackStatus < 200 || callbackStatus >= 300) {
      clearTimeout(timer);
      pending.delete(presigned.key);
      log(`callback for ${presigned.key} returned HTTP ${callbackStatus}`);
      return error(
        502,
        `The API upload callback returned HTTP ${callbackStatus}`,
      );
    }

    if (!registration.awaitServerData) {
      clearTimeout(timer);
      void result.catch(() => undefined);
      return Response.json({ ...file, serverData: null });
    }
    try {
      const serverData = await result;
      log(`upload ${presigned.key} completed (${bytes.byteLength} bytes)`);
      return Response.json({ ...file, serverData });
    } catch (cause) {
      log(
        `upload ${presigned.key} failed in onUploadComplete: ${String(cause)}`,
      );
      return error(500, "onUploadComplete failed on the API. See the API log.");
    } finally {
      clearTimeout(timer);
    }
  }

  async function deleteFiles(request: Request) {
    if (!authorized(request))
      return error(401, "Invalid x-uploadthing-api-key");
    const body = (await request.json()) as { fileKeys?: unknown };
    const keys = Array.isArray(body.fileKeys)
      ? body.fileKeys.filter(
          (key): key is string =>
            typeof key === "string" && KEY_PATTERN.test(key),
        )
      : [];
    let deletedCount = 0;
    for (const key of keys) {
      if (existsSync(filePath(key))) {
        rmSync(filePath(key));
        deletedCount += 1;
      }
      files.delete(key);
      registrations.delete(key);
    }
    return Response.json({ success: true, deletedCount });
  }

  return {
    /** HTTPS ingest + UploadThing API (`/route-metadata`, `/callback-result`, `/v6/deleteFiles`). */
    async ingest(request: Request): Promise<Response> {
      const { pathname } = new URL(request.url);
      if (request.method === "POST" && pathname === "/route-metadata")
        return routeMetadata(request);
      if (request.method === "POST" && pathname === "/callback-result")
        return callbackResult(request);
      if (request.method === "POST" && pathname === "/v6/deleteFiles")
        return deleteFiles(request);
      if (request.method === "PUT") return upload(request);
      if (request.method === "GET" && pathname === "/health")
        return Response.json({ ok: true });
      return error(
        404,
        `The native-dev UploadThing fake does not implement ${request.method} ${pathname}`,
      );
    },
    /** Plain HTTP file server for `ufsUrl`s. */
    async files(request: Request): Promise<Response> {
      const { pathname } = new URL(request.url);
      const key = pathname.startsWith("/f/") ? pathname.slice(3) : "";
      if (request.method === "GET" && pathname === "/health")
        return Response.json({ ok: true });
      if (request.method !== "GET" || !KEY_PATTERN.test(key))
        return error(404, "Not found");
      const stored = Bun.file(filePath(key));
      if (!(await stored.exists()))
        return error(404, "File not found or deleted");
      return new Response(stored, {
        headers: {
          "content-type": files.get(key)?.type ?? "application/octet-stream",
        },
      });
    },
  };
}
