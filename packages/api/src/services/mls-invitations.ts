import type { MlsDatabase } from "./mls";

import { and, inArray, isNull, sql } from "@acme/db";
import type { SQLWrapper } from "@acme/db";
import { MlsWelcome } from "@acme/db/schema";

import { MlsCiphersuite } from "./mls-ciphersuite";

/**
 * Older joiners omitted the ratchet tree when inviting another device.
 * The server can't decrypt GroupInfo, but it can rule out a tree that
 * cannot possibly fit. Each of at least two leaves alone needs a public
 * encryption key, Ed25519 key and signature (at least 32 + 32 + 64 bytes).
 * This is only a negative check. OpenMLS still authenticates every join.
 */
function tooSmallForTree(prefix: string, base64Length: number) {
  if (!MlsCiphersuite.ofWelcome(prefix)) return false;
  // RFC 9420 Welcome: 6-byte header, EncryptedGroupSecrets<V>, then
  // encrypted_group_info<V>. A single encrypted secret already exceeds 63
  // bytes, so its vector length takes two or four bytes (RFC 9420 §2.1.2).
  const bytes = Buffer.from(prefix, "base64");
  if (bytes.length < 10) return false;
  const width = 1 << (bytes.readUInt8(6) >> 6);
  if (width !== 2 && width !== 4) return false;
  const secrets =
    bytes.readUIntBE(6, width) & (width === 2 ? 0x3fff : 0x3fffffff);
  // Include base64 padding and the GroupInfo length in this upper bound.
  const remaining = (base64Length / 4) * 3 - 6 - width - secrets;
  return remaining > 0 && remaining < 2 * (32 + 32 + 64);
}

/** Only inspect framing, once per batch. Never disqualify an acknowledged join. */
export async function incompleteInvitations(
  database: MlsDatabase,
  /** Conversation IDs, or a subquery selecting them. */
  conversationIds: string[] | SQLWrapper,
) {
  const missing = new Map<string, Set<string>>();
  if (Array.isArray(conversationIds) && !conversationIds.length) return missing;
  const rows = await database
    .select({
      conversationId: MlsWelcome.conversationId,
      deviceId: MlsWelcome.deviceId,
      prefix: sql<string>`substr(${MlsWelcome.data}, 1, 16)`,
      size: sql<number>`length(${MlsWelcome.data})`,
    })
    .from(MlsWelcome)
    .where(
      and(
        inArray(
          MlsWelcome.conversationId,
          Array.isArray(conversationIds)
            ? [...new Set(conversationIds)]
            : conversationIds,
        ),
        isNull(MlsWelcome.acknowledgedAt),
      ),
    );
  for (const row of rows) {
    if (!tooSmallForTree(row.prefix, row.size)) continue;
    const devices = missing.get(row.conversationId) ?? new Set<string>();
    devices.add(row.deviceId);
    missing.set(row.conversationId, devices);
  }
  return missing;
}
