import { createClient } from "@libsql/client";
import { expect, test } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const migration = (name: string) =>
  Bun.file(new URL(`../../../db/drizzle/${name}.sql`, import.meta.url)).text();

test("0012 queues leftover background upload test files and keeps the table the running API reads", async () => {
  const directory = mkdtempSync(join(tmpdir(), "whisp-migration-"));
  const client = createClient({ url: `file:${join(directory, "test.db")}` });
  try {
    for (const name of [
      "0000_baseline",
      "0001_discord_cosmetics",
      "0002_push_token_sessions",
      "0003_mls",
      "0004_mls_device_names",
      "0005_mls_application_epochs",
      "0006_account_safety",
      "0007_account_lifecycle",
      "0008_file_deletion_attempts",
      "0009_mls_last_resort_keys",
      "0010_mls_ciphersuites",
      "0011_mls_operation_created_at",
    ]) {
      await client.executeMultiple(await migration(name));
    }
    await client.execute(
      "INSERT INTO user (id, name, email, emailVerified, createdAt, updatedAt) VALUES ('alice', 'alice', 'alice@example.com', 0, 1, 1)",
    );
    await client.execute(
      "INSERT INTO background_upload_test_file (id, userId, fileKey, fileUrl, originalFileName, createdAt) VALUES ('a', 'alice', 'test-file', 'https://test.ufs.sh/f/test-file', 'a.jpg', 1), ('b', 'alice', 'queued-file', 'https://test.ufs.sh/f/queued-file', 'b.jpg', 1)",
    );
    await client.execute(
      "INSERT INTO file_deletion (fileKey, createdAt) VALUES ('queued-file', 5)",
    );

    await client.executeMultiple(
      await migration("0012_queue_background_upload_test_files"),
    );

    const queued = await client.execute(
      "SELECT fileKey, createdAt FROM file_deletion ORDER BY fileKey",
    );
    expect(queued.rows.map((row) => row.fileKey)).toEqual([
      "queued-file",
      "test-file",
    ]);
    // An already queued key keeps its original queue age.
    expect(queued.rows[0]?.createdAt).toBe(5);
    // The API deployed before this migration still selects from the table
    // inside account deletion, so it must exist (empty) until a later drop.
    const remaining = await client.execute(
      "SELECT fileKey FROM background_upload_test_file WHERE userId = 'alice'",
    );
    expect(remaining.rows).toEqual([]);
  } finally {
    client.close();
    rmSync(directory, { recursive: true });
  }
});
