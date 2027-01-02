import { existsSync, readFileSync } from "node:fs";
import path from "node:path";

export type CanaryDocument =
  | {
      readonly status: "signed";
      readonly raw: string;
      readonly publishedAt: string | null;
      readonly expiresAt: string | null;
      readonly expired: boolean;
      readonly bitcoinBlock: string | null;
      readonly keyFingerprint: string | null;
      readonly hasPublicKey: boolean;
    }
  | {
      readonly status: "pending_signature";
      readonly raw: string;
      readonly hasPublicKey: boolean;
    };

function extractField(raw: string, prefix: string): string | null {
  const escaped = prefix.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const match = new RegExp(`^${escaped}\\s*(.+)$`, "m").exec(raw);
  const value = match?.[1]?.trim();
  return value && value.length > 0 ? value : null;
}

function isExpired(expiresAt: string | null, now: Date): boolean {
  if (!expiresAt) return false;
  const parsed = Date.parse(expiresAt);
  if (Number.isNaN(parsed)) return false;
  return now.getTime() > parsed;
}

function readPublicFile(filename: string): string {
  const candidates = [
    path.join(process.cwd(), "public", filename),
    path.join(process.cwd(), "apps", "nextjs", "public", filename),
  ];
  for (const filePath of candidates) {
    if (existsSync(filePath)) {
      return readFileSync(filePath, "utf8");
    }
  }
  return "";
}

export const CanaryDocument = {
  parse(
    raw: string,
    publicKeyRaw: string,
    now: Date = new Date(),
  ): CanaryDocument {
    const hasPublicKey =
      publicKeyRaw.includes("-----BEGIN PGP PUBLIC KEY BLOCK-----") &&
      publicKeyRaw.includes("-----END PGP PUBLIC KEY BLOCK-----");

    const hasClearsig =
      raw.includes("-----BEGIN PGP SIGNED MESSAGE-----") &&
      raw.includes("-----BEGIN PGP SIGNATURE-----") &&
      raw.includes("-----END PGP SIGNATURE-----");

    if (!hasClearsig) {
      return {
        status: "pending_signature",
        raw: raw.trim(),
        hasPublicKey,
      };
    }

    const publishedAt = extractField(raw, "Published:");
    const expiresAt = extractField(raw, "Expires:");
    const bitcoinBlock = extractField(raw, "Bitcoin block:");
    const keyFingerprint = extractField(raw, "Signing key:");

    return {
      status: "signed",
      raw: raw.trim(),
      publishedAt,
      expiresAt,
      expired: isExpired(expiresAt, now),
      bitcoinBlock,
      keyFingerprint,
      hasPublicKey,
    };
  },

  load(now: Date = new Date()): CanaryDocument {
    const raw = readPublicFile("canary.asc.txt");
    const publicKeyRaw = readPublicFile("pgp.asc");
    return CanaryDocument.parse(raw, publicKeyRaw, now);
  },
} as const;
