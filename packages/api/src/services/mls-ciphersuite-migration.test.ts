import { createClient } from "@libsql/client";
import { expect, test } from "bun:test";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

async function migration(name: string) {
  return Bun.file(
    new URL(`../../../db/drizzle/${name}.sql`, import.meta.url),
  ).text();
}

test("ciphersuite migration keeps existing MLS rows classical and the epoch trigger intact", async () => {
  const directory = await mkdtemp(join(tmpdir(), "whisp-suite-migration-"));
  const client = createClient({ url: `file:${join(directory, "test.db")}` });
  try {
    await client.executeMultiple(
      "CREATE TABLE user (id TEXT PRIMARY KEY); INSERT INTO user VALUES ('alice');",
    );
    for (const name of [
      "0003_mls",
      "0004_mls_device_names",
      "0005_mls_application_epochs",
      "0009_mls_last_resort_keys",
    ])
      await client.executeMultiple(await migration(name));
    await client.executeMultiple(`
      INSERT INTO mls_device (id, userId, signatureKey, createdAt)
      VALUES ('device', 'alice', 'key', 0);
      INSERT INTO mls_conversation (id, scope, users, revision, members)
      VALUES ('conversation', 'direct', '[]', 1, '[]');
      INSERT INTO mls_key_package (id, deviceId, data, expiresAt)
      VALUES ('package', 'device', 'AAEABQABAAE=', 0);
      INSERT INTO mls_event (id, conversationId, sequence, entry)
      VALUES ('first', 'conversation', 1, '{"kind":"commit"}');
    `);
    await client.executeMultiple(await migration("0010_mls_ciphersuites"));
    expect(
      (
        await client.execute(
          "SELECT ciphersuite, replacesId, downgrade, epoch FROM mls_conversation",
        )
      ).rows[0],
    ).toMatchObject({
      ciphersuite: 1,
      replacesId: null,
      downgrade: null,
      epoch: 1,
    });
    expect(
      (await client.execute("SELECT ciphersuites FROM mls_device")).rows[0],
    ).toMatchObject({ ciphersuites: "[1]" });
    expect(
      (await client.execute("SELECT ciphersuite FROM mls_key_package")).rows[0],
    ).toMatchObject({ ciphersuite: 1 });
    // An older deployed server inserts without the new columns.
    await client.executeMultiple(`
      INSERT INTO mls_conversation (id, scope, users, revision, members)
      VALUES ('legacy', 'direct-2', '[]', 0, '[]');
      INSERT INTO mls_event (id, conversationId, sequence, entry)
      VALUES ('second', 'conversation', 2, '{"kind":"commit"}');
    `);
    expect(
      (
        await client.execute(
          "SELECT id, ciphersuite, epoch FROM mls_conversation ORDER BY id",
        )
      ).rows,
    ).toMatchObject([
      { id: "conversation", ciphersuite: 1, epoch: 2 },
      { id: "legacy", ciphersuite: 1, epoch: 0 },
    ]);
  } finally {
    client.close();
    await rm(directory, { recursive: true });
  }
});
