/* eslint-disable unicorn/no-array-sort -- This package targets ES2022; every sorted array is newly allocated. */
import { z } from "zod/v4";

import type {
  MlsCiphersuiteCode,
  MlsConversation,
  MlsDowngrade,
} from "@acme/db/schema";

/** A roster device as selection sees it. */
export type MlsSuiteDevice = {
  deviceId: string;
  ciphersuites: number[];
  /** Has an unused, unexpired post-quantum KeyPackage. */
  postQuantumKey: boolean;
};

export type MlsSuiteSelection =
  | {
      kind: "selected";
      ciphersuite: MlsCiphersuiteCode;
      downgrade: MlsDowngrade | null;
    }
  /** Devices that were in the post-quantum group now claim classical only. */
  | { kind: "refused"; deviceIds: string[] };

type Replaced = Pick<
  typeof MlsConversation.$inferSelect,
  "id" | "ciphersuite" | "members"
>;

const classical = 0x0001 satisfies MlsCiphersuiteCode;
const postQuantum = 0x004f satisfies MlsCiphersuiteCode;

/** First bytes of a base64 MLSMessage, enough for its fixed-position header. */
function header(data: string, length: number) {
  const bytes = Buffer.from(data.slice(0, Math.ceil(length / 3) * 4), "base64");
  return bytes.length >= length ? bytes : undefined;
}

function supported(codepoint: number): MlsCiphersuiteCode | undefined {
  return codepoint === classical || codepoint === postQuantum
    ? codepoint
    : undefined;
}

/**
 * Conversation ciphersuites (docs/native/pq-mls.md). The server never runs
 * MLS; it reads the suite from the TLS-encoded headers and picks a suite every
 * current device supports, refusing unexplained post-quantum downgrades.
 */
export const MlsCiphersuite = {
  classical,
  postQuantum,
  schema: z.union([z.literal(classical), z.literal(postQuantum)]),

  /** MLSMessage{version=1, wire_format=key_package(5), KeyPackage{version=1, cipher_suite}}. */
  ofKeyPackage(data: string): MlsCiphersuiteCode | undefined {
    const bytes = header(data, 8);
    if (
      !bytes ||
      bytes.readUInt16BE(0) !== 1 ||
      bytes.readUInt16BE(2) !== 5 ||
      bytes.readUInt16BE(4) !== 1
    )
      return undefined;
    return supported(bytes.readUInt16BE(6));
  },

  /** MLSMessage{version=1, wire_format=welcome(3), Welcome{cipher_suite}}. */
  ofWelcome(data: string): MlsCiphersuiteCode | undefined {
    const bytes = header(data, 6);
    if (!bytes || bytes.readUInt16BE(0) !== 1 || bytes.readUInt16BE(2) !== 3)
      return undefined;
    return supported(bytes.readUInt16BE(4));
  },

  /** Capability sets only grow; the result is sorted and distinct. */
  union(current: number[], added: MlsCiphersuiteCode[]): MlsCiphersuiteCode[] {
    return [
      ...new Set(
        [...current, ...added].flatMap((code) => supported(code) ?? []),
      ),
    ].sort((a, b) => a - b);
  },

  /**
   * Post-quantum only when every device supports it. A replacement of a
   * post-quantum conversation stays post-quantum unless a device that was not
   * in it is classical-only; the downgrade is then recorded for the UI.
   */
  select(input: {
    devices: MlsSuiteDevice[];
    senderDeviceId: string;
    replacing?: Replaced;
  }): MlsSuiteSelection {
    const { devices, senderDeviceId, replacing } = input;
    const classicalOnly = devices
      .filter((device) => !device.ciphersuites.includes(postQuantum))
      .map((device) => device.deviceId);
    const wasPostQuantum = replacing?.ciphersuite === postQuantum;
    if (classicalOnly.length) {
      if (!replacing || !wasPostQuantum)
        return { kind: "selected", ciphersuite: classical, downgrade: null };
      const previous = new Set(replacing.members.map((m) => m.deviceId));
      const stale = classicalOnly.filter((id) => previous.has(id));
      if (stale.length) return { kind: "refused", deviceIds: stale };
      return {
        kind: "selected",
        ciphersuite: classical,
        downgrade: {
          previousConversationId: replacing.id,
          previousCiphersuite: postQuantum,
          classicalDeviceIds: classicalOnly,
        },
      };
    }
    // A device that has not topped up post-quantum keys yet must not block a
    // classical send, but never at the cost of an established PQ scope.
    const ready = devices.every(
      (device) => device.deviceId === senderDeviceId || device.postQuantumKey,
    );
    return {
      kind: "selected",
      ciphersuite: wasPostQuantum || ready ? postQuantum : classical,
      downgrade: null,
    };
  },
} as const;
