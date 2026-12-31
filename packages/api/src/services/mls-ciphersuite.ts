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
const cnsa = 0x0906 satisfies MlsCiphersuiteCode;

function rank(codepoint: MlsCiphersuiteCode): number {
  if (codepoint === cnsa) return 2;
  if (codepoint === postQuantum) return 1;
  return 0;
}

/** First bytes of a base64 MLSMessage, enough for its fixed-position header. */
function header(data: string, length: number) {
  const bytes = Buffer.from(data.slice(0, Math.ceil(length / 3) * 4), "base64");
  return bytes.length >= length ? bytes : undefined;
}

function supported(codepoint: number): MlsCiphersuiteCode | undefined {
  return codepoint === classical ||
    codepoint === postQuantum ||
    codepoint === cnsa
    ? codepoint
    : undefined;
}

/**
 * Conversation ciphersuites (docs/native/pq-mls.md). The server never runs
 * MLS; it reads the suite from the TLS-encoded headers and picks the strongest
 * suite every current device supports, refusing unexplained downgrades.
 */
export const MlsCiphersuite = {
  classical,
  postQuantum,
  cnsa,
  schema: z.union([
    z.literal(classical),
    z.literal(postQuantum),
    z.literal(cnsa),
  ]),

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
   * Picks the strongest suite every device supports (`cnsa` > `postQuantum` >
   * `classical`). Replacing a conversation with a lower suite is refused if
   * any device that already belonged to the replaced conversation now claims
   * to lack its suite. Dropping all the way to classical because of newly
   * added classical-only devices is recorded in `downgrade` for the UI.
   * Missing KeyPackages never downgrade: capability is set by publishing one,
   * so a capable device without keys fails `begin` until top-up.
   */
  select(input: {
    devices: MlsSuiteDevice[];
    replacing?: Replaced;
  }): MlsSuiteSelection {
    const { devices, replacing } = input;
    const selected: MlsCiphersuiteCode = devices.every((device) =>
      device.ciphersuites.includes(cnsa),
    )
      ? cnsa
      : devices.every((device) => device.ciphersuites.includes(postQuantum))
        ? postQuantum
        : classical;

    if (replacing && rank(selected) < rank(replacing.ciphersuite)) {
      const previous = new Set(replacing.members.map((m) => m.deviceId));
      const lacking = devices
        .filter(
          (device) => !device.ciphersuites.includes(replacing.ciphersuite),
        )
        .map((device) => device.deviceId);
      const stale = lacking.filter((id) => previous.has(id));
      if (stale.length) return { kind: "refused", deviceIds: stale };
      if (selected === classical) {
        const classicalOnly = devices
          .filter((device) => !device.ciphersuites.includes(postQuantum))
          .map((device) => device.deviceId);
        return {
          kind: "selected",
          ciphersuite: classical,
          downgrade: {
            previousConversationId: replacing.id,
            previousCiphersuite: replacing.ciphersuite,
            classicalDeviceIds: classicalOnly,
          },
        };
      }
    }
    return { kind: "selected", ciphersuite: selected, downgrade: null };
  },
} as const;
