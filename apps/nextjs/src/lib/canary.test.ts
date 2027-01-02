import assert from "node:assert/strict";
import { describe, test } from "node:test";

import { CanaryDocument } from "./canary";

const SAMPLE_PGP_KEY = `-----BEGIN PGP PUBLIC KEY BLOCK-----
mQENBFexample
-----END PGP PUBLIC KEY BLOCK-----`;

const SAMPLE_SIGNED_CANARY = `-----BEGIN PGP SIGNED MESSAGE-----
Hash: SHA512

whisp Warrant Canary
Published: 2027-01-01T12:00:00Z
Expires: 2027-02-05T12:00:00Z
Bitcoin block: 930000 0000000000000000000123456789abcdef
Signing key: 0123 4567 89AB CDEF 0123 4567 89AB CDEF 0123 4567

As of the date above, whisp has not received any secret court order.
-----BEGIN PGP SIGNATURE-----
iQIzBAEBCgAdFiEEexample
-----END PGP SIGNATURE-----`;

describe("CanaryDocument.parse", () => {
  test("parses an active clearsigned canary and public key", () => {
    const doc = CanaryDocument.parse(
      SAMPLE_SIGNED_CANARY,
      SAMPLE_PGP_KEY,
      new Date("2027-01-15T00:00:00Z"),
    );

    assert.equal(doc.status, "signed");
    if (doc.status !== "signed") return;
    assert.equal(doc.expired, false);
    assert.equal(doc.publishedAt, "2027-01-01T12:00:00Z");
    assert.equal(doc.expiresAt, "2027-02-05T12:00:00Z");
    assert.equal(doc.bitcoinBlock, "930000 0000000000000000000123456789abcdef");
    assert.equal(
      doc.keyFingerprint,
      "0123 4567 89AB CDEF 0123 4567 89AB CDEF 0123 4567",
    );
    assert.equal(doc.hasPublicKey, true);
  });

  test("marks a signed canary as expired after its expiry timestamp", () => {
    const doc = CanaryDocument.parse(
      SAMPLE_SIGNED_CANARY,
      SAMPLE_PGP_KEY,
      new Date("2027-02-06T00:00:00Z"),
    );

    assert.equal(doc.status, "signed");
    if (doc.status !== "signed") return;
    assert.equal(doc.expired, true);
  });

  test("returns pending_signature when no PGP clearsignature block exists", () => {
    const doc = CanaryDocument.parse(
      "whisp Warrant Canary\nStatus: Awaiting initial hardware-key signature.",
      "Public key pending.",
      new Date("2027-01-15T00:00:00Z"),
    );

    assert.equal(doc.status, "pending_signature");
    assert.equal(doc.hasPublicKey, false);
  });
});
