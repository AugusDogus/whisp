// In-memory server for the Upstash Redis REST protocol, covering the commands
// the API uses through @upstash/ratelimit (sliding window) plus basic key ops.
// Lua is not interpreted: EVAL/EVALSHA run a TypeScript port of each known
// script and reject any other script with an explicit error.
import { createHash } from "node:crypto";

type Value = string | number | null | Value[];
type Reply = { result: Value } | { error: string };

class CommandError extends Error {}

type Entry = { value: string; expiresAt: number | undefined };

const SLIDING_WINDOW_MARKER = "local requestsInPreviousWindow";
const FIXED_WINDOW_MARKER = 'redis.call("INCRBY", key, incrementBy)';

export class UpstashStore {
  private readonly entries = new Map<string, Entry>();
  private readonly scripts = new Map<string, string>();

  private read(key: string): Entry | undefined {
    const entry = this.entries.get(key);
    if (entry?.expiresAt !== undefined && entry.expiresAt <= Date.now()) {
      this.entries.delete(key);
      return undefined;
    }
    return entry;
  }

  private integer(key: string): number {
    const raw = this.read(key)?.value ?? "0";
    const value = Number(raw);
    if (!Number.isInteger(value))
      throw new CommandError("ERR value is not an integer or out of range");
    return value;
  }

  private incrby(key: string, by: number): number {
    const next = this.integer(key) + by;
    const expiresAt = this.read(key)?.expiresAt;
    this.entries.set(key, { value: String(next), expiresAt });
    return next;
  }

  private pexpire(key: string, ms: number): number {
    const entry = this.read(key);
    if (!entry) return 0;
    entry.expiresAt = Date.now() + ms;
    return 1;
  }

  private runScript(script: string, keys: string[], args: string[]): Value {
    if (script.includes(SLIDING_WINDOW_MARKER) && script.includes("INCRBY")) {
      // Port of @upstash/ratelimit 2.x slidingWindowLimitScript.
      const [currentKey = "", previousKey = ""] = keys;
      const tokens = Number(args[0]);
      const now = Number(args[1]);
      const window = Number(args[2]);
      const incrementBy = Number(args[3]);
      const current = this.integer(currentKey);
      const previousRaw = this.integer(previousKey);
      const percentageInCurrent = (now % window) / window;
      const previous = Math.floor((1 - percentageInCurrent) * previousRaw);
      if (incrementBy > 0 && previous + current >= tokens) return -1;
      const newValue = this.incrby(currentKey, incrementBy);
      if (newValue === incrementBy) this.pexpire(currentKey, window * 2 + 1000);
      return tokens - (newValue + previous);
    }
    if (script.includes(FIXED_WINDOW_MARKER)) {
      // Port of @upstash/ratelimit 2.x fixedWindowLimitScript.
      const [key = ""] = keys;
      const incrementBy = Number(args[1]);
      const value = this.incrby(key, incrementBy);
      if (value === incrementBy) this.pexpire(key, Number(args[0]));
      return value;
    }
    throw new CommandError(
      "ERR native-dev Upstash shim cannot run this Lua script. Add a TypeScript port of it to tooling/native-dev/upstash.ts.",
    );
  }

  private evalArgs(rest: string[]): { keys: string[]; args: string[] } {
    const count = Number(rest[0]);
    if (!Number.isInteger(count) || count < 0)
      throw new CommandError("ERR value is not an integer or out of range");
    return { keys: rest.slice(1, 1 + count), args: rest.slice(1 + count) };
  }

  execute(command: unknown): Value {
    if (!Array.isArray(command) || command.length === 0)
      throw new CommandError("ERR command must be a non-empty JSON array");
    const [name, ...rest] = command.map((part) =>
      part === null ? "" : String(part),
    );
    switch ((name ?? "").toUpperCase()) {
      case "PING":
        return rest[0] ?? "PONG";
      case "GET":
        return this.read(rest[0] ?? "")?.value ?? null;
      case "SET": {
        const [key = "", value = "", ...options] = rest;
        const upper = options.map((option) => option.toUpperCase());
        const exists = this.read(key) !== undefined;
        if (
          (upper.includes("NX") && exists) ||
          (upper.includes("XX") && !exists)
        )
          return null;
        let expiresAt: number | undefined;
        const ex = upper.indexOf("EX");
        const px = upper.indexOf("PX");
        if (ex >= 0) expiresAt = Date.now() + Number(options[ex + 1]) * 1000;
        if (px >= 0) expiresAt = Date.now() + Number(options[px + 1]);
        this.entries.set(key, { value, expiresAt });
        return "OK";
      }
      case "DEL":
        return rest.filter((key) => {
          const existed = this.read(key) !== undefined;
          this.entries.delete(key);
          return existed;
        }).length;
      case "EXISTS":
        return rest.filter((key) => this.read(key) !== undefined).length;
      case "INCR":
        return this.incrby(rest[0] ?? "", 1);
      case "INCRBY":
        return this.incrby(rest[0] ?? "", Number(rest[1]));
      case "DECR":
        return this.incrby(rest[0] ?? "", -1);
      case "DECRBY":
        return this.incrby(rest[0] ?? "", -Number(rest[1]));
      case "PEXPIRE":
        return this.pexpire(rest[0] ?? "", Number(rest[1]));
      case "EXPIRE":
        return this.pexpire(rest[0] ?? "", Number(rest[1]) * 1000);
      case "PTTL":
      case "TTL": {
        const entry = this.read(rest[0] ?? "");
        if (!entry) return -2;
        if (entry.expiresAt === undefined) return -1;
        const ms = entry.expiresAt - Date.now();
        return name?.toUpperCase() === "PTTL" ? ms : Math.ceil(ms / 1000);
      }
      case "FLUSHALL":
      case "FLUSHDB":
        this.entries.clear();
        return "OK";
      case "SCRIPT": {
        if (rest[0]?.toUpperCase() !== "LOAD")
          throw new CommandError("ERR only SCRIPT LOAD is supported");
        const script = rest[1] ?? "";
        const hash = createHash("sha1").update(script).digest("hex");
        this.scripts.set(hash, script);
        return hash;
      }
      case "EVAL": {
        const [script = "", ...tail] = rest;
        this.scripts.set(
          createHash("sha1").update(script).digest("hex"),
          script,
        );
        const { keys, args } = this.evalArgs(tail);
        return this.runScript(script, keys, args);
      }
      case "EVALSHA": {
        const [hash = "", ...tail] = rest;
        const script = this.scripts.get(hash.toLowerCase());
        if (script === undefined)
          throw new CommandError(
            "NOSCRIPT No matching script. Please use EVAL.",
          );
        const { keys, args } = this.evalArgs(tail);
        return this.runScript(script, keys, args);
      }
      default:
        throw new CommandError(
          `ERR unknown command '${name}'. The native-dev Upstash shim implements only what the API uses; extend tooling/native-dev/upstash.ts.`,
        );
    }
  }

  reply(command: unknown): Reply {
    try {
      return { result: this.execute(command) };
    } catch (error) {
      if (error instanceof CommandError) return { error: error.message };
      throw error;
    }
  }
}

const encode = (value: Value): Value =>
  typeof value === "string"
    ? Buffer.from(value).toString("base64")
    : Array.isArray(value)
      ? value.map(encode)
      : value;

const encodeReply = (reply: Reply, base64: boolean): Reply =>
  base64 && "result" in reply ? { result: encode(reply.result) } : reply;

/** Fetch handler for the Upstash REST API (`/`, `/pipeline`, `/multi-exec`). */
export function upstashHandler(token: string) {
  const store = new UpstashStore();
  return async (request: Request): Promise<Response> => {
    if (request.headers.get("authorization") !== `Bearer ${token}`)
      return Response.json(
        {
          error:
            "Unauthorized: use UPSTASH_REDIS_REST_TOKEN from tooling/native-dev/config.ts",
        },
        { status: 401 },
      );
    if (request.method !== "POST")
      return Response.json(
        {
          error:
            "The native-dev Upstash shim accepts only POST with a JSON command body.",
        },
        { status: 405 },
      );
    const base64 =
      request.headers.get("upstash-encoding")?.toLowerCase() === "base64";
    let body: unknown;
    try {
      body = await request.json();
    } catch {
      return Response.json(
        { error: "ERR request body is not JSON" },
        { status: 400 },
      );
    }
    const path = new URL(request.url).pathname.replace(/\/+$/, "");
    if (path === "/pipeline" || path === "/multi-exec") {
      if (!Array.isArray(body))
        return Response.json(
          { error: "ERR pipeline body must be an array of commands" },
          { status: 400 },
        );
      return Response.json(
        body.map((command) => encodeReply(store.reply(command), base64)),
      );
    }
    if (path !== "")
      return Response.json(
        {
          error: `ERR path ${path} is not supported; send commands as a JSON body to /`,
        },
        { status: 404 },
      );
    const reply = store.reply(body);
    return Response.json(encodeReply(reply, base64), {
      status: "error" in reply ? 400 : 200,
    });
  };
}
