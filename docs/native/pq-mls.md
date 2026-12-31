# Hybrid post-quantum MLS

whisp ships hybrid post-quantum MLS with the native rewrite. Classical clients
(the shipping Expo app) keep working, and every device's existing classical
state stays readable until its pending whisps drain.

## Suite choice

| Role                 | Suite                                             | Codepoint |
| -------------------- | ------------------------------------------------- | --------- |
| Classical (existing) | `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519`    | `0x0001`  |
| Hybrid PQ (0.4.x)    | `MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519` | `0x004F`  |
| CNSA 2.0 (new)       | `MLS_256_MLKEM1024_AES256GCM_SHA512_MLDSA87`      | `0x0906`  |

The CNSA 2.0 suite (`0x0906`) aligns with NSA PP-26-4956 / CNSA 2.0: ML-KEM-1024
HPKE, AES-256-GCM, SHA-512, and ML-DSA-87 signatures. Devices keep their
existing Ed25519 signing identity for `0x0001` and `0x004F` conversations and
register an immutable ML-DSA-87 signing key (`mls_device.pqSignatureKey`,
migration `0022_mls_pq_signature_key.sql`) for `0x0906` conversations. Suite
selection picks the highest suite supported by every device in the scope
(`0x0906` > `0x004F` > `0x0001`).

The X-Wing suite (`0x004F`) uses the X-Wing KEM (ML-KEM-768 + X25519, `XWingKemDraft6`) for
HPKE, and keeps AES-128-GCM, SHA-256 and Ed25519 for compatibility with pre-CNSA
native builds. Reasons:

- **Same signature scheme.** Both suites sign with Ed25519, so one device
  identity (the registered `signatureKey`, the pinned peer keys, the
  `BasicCredential`) serves both suites. No device re-registration, no second
  identity file, no change to `mls.register` or the peer pin format.
- **Hybrid.** Confidentiality holds if either ML-KEM-768 or X25519 holds.
  The pure ML-KEM and ML-DSA suites drop the classical safety net (ML-DSA also
  changes the identity).
- **Same AEAD/hash** as today, so attachment descriptors, message sizes and
  the secret tree behave exactly as before. Only HPKE (KeyPackage init keys,
  path secrets, Welcome) grows: a PQ KeyPackage is about 1.5 KB instead of
  288 bytes, a Welcome grows by roughly 1.1 KB per new member, and commits with
  an update path grow by about 1.1 KB per encrypted path secret. All stay far
  below the 128 KiB KeyPackage and 1.4 MB wire limits.
- It is available in the pinned stack: `openmls =0.9.0` and
  `openmls_rust_crypto =0.6.0` behind the `draft-ietf-mls-pq-ciphersuites`
  feature (`provider.rs` lists it as supported).

**Codepoint risk.** `0x004F` and `XWingKemDraft6` come from IETF drafts, not
the IANA registry. A later library version may change the codepoint or the
X-Wing construction, which would make PQ KeyPackages and groups from different
builds incompatible. Mitigations:

- openmls crates stay pinned exactly (`=0.9.0` / `=0.6.0`); upgrading them is
  a protocol change that needs this document revisited.
- The server stores the numeric codepoint everywhere (devices, KeyPackages,
  conversations), never a boolean, and accepts only an allowlist
  (`MlsCiphersuite.schema`). A final codepoint is added as a new suite, not
  by redefining `0x004F`.
- Moving to a new suite uses the same upgrade path as classical to PQ: new
  conversations, old ones stay readable.

## Capability advertisement

- The server lists the suites it stores KeyPackages for in `mls.capabilities`
  (`{ ciphersuites: [1, 79, 2310] }`). Native clients publish CNSA 2.0 and
  X-Wing KeyPackages only when listed; a server without the procedure (404) is
  classical-only and gets classical KeyPackages only. This is what makes rolling
  the API back safe (see "Rolling the API back").
- Every published KeyPackage is tagged with its suite (`mls_key_package.ciphersuite`).
  `mls.publish` accepts an optional `ciphersuite` per package (default `0x0001`,
  which is what the Expo app sends implicitly) and validates it against the
  bytes (see Validation).
- A PQ-capable device publishes **both** classical and PQ KeyPackages, keeping
  each suite's inventory topped up separately (`mls.inventory` takes an optional
  `ciphersuite`, default classical, and the 64 unused key cap applies per suite).
  The classical inventory keeps the device reachable from classical
  conversations (any conversation that includes an Expo device).
- Last-resort KeyPackages (`mls_key_package.lastResort`, from `main`'s
  `0009_mls_last_resort_keys`) are per suite too. A device keeps one
  unexpired last-resort key for every suite it supports: `mls.publish` takes at
  most one `lastResort` package per suite and expires only the previous
  last-resort key of that suite, and `mls.lastResortKey` takes an optional
  `ciphersuite` (default classical). `mls.inventory` never counts last-resort
  keys. `begin` spends one-time keys first, then claims a single-use copy of the
  last-resort key of the conversation's suite (the copy keeps its suite and
  `sourceId`), so a PQ conversation never claims a classical last-resort key.
- A device's capability set (`mls_device.ciphersuites`, JSON array of
  codepoints, default `[1]`) is the union of the suites it has ever published.
  It only grows: a device identity cannot lose a capability (reinstalling
  creates a new device), which is what makes downgrade checks meaningful.
- Classical KeyPackages and leaf nodes advertise exactly the classical
  capability list the pre-PQ build advertised (`0x0001`, `0x0002`, `0x0003`),
  so enabling the feature does not change classical bytes. PQ KeyPackages
  advertise that list plus `0x004F`.

## Conversation suite selection

Each conversation has a fixed suite (`mls_conversation.ciphersuite`); MLS
groups cannot change suite in place. In `mls.prepare` the server selects a
suite for every scope, over the current roster (every non-revoked device of
every user in the scope, including the sender's devices). When the active
conversation's suite differs from the selection (an upgrade, or a newly added
classical-only device), the active conversation is replaced exactly like
new-device recovery. A classical-only sender skips the capability reads, so the
Expo app pays no extra queries.

1. If any device is classical-only, the conversation is classical.
2. Otherwise it is PQ, whenever every device is PQ-capable. Missing PQ
   KeyPackages never downgrade it: a device becomes PQ-capable only by
   publishing a PQ KeyPackage, so "capable without PQ keys" always means
   exhausted, never "not yet able". Native devices also keep a PQ last-resort
   key, so this only happens when that key is missing or expired. The direct
   conversation is then reported not ready by `prepare` (readiness counts
   unused keys of the conversation's suite only), so the recipient is skipped
   like any friend who cannot receive yet and the rest of the send is
   delivered; a group send (and `begin` itself) fails with
   `recipient_update_required` until that device tops up, just like classical
   exhaustion.

Draining is bounded: `begin` gives one user at most 8 one-time KeyPackages of
one device per day (`MLS_ONE_TIME_CLAIMS_PER_DAY` in
`services/mls-operation.ts`, counted over that user's operations created in
the last day), then only that device's last-resort key, so a peer that keeps
beginning and abandoning operations cannot exhaust another device's one-time
keys. Operations are counted by `mls_operation.createdAt` (migration
`0011_mls_operation_created_at`), which cancelling an operation never rewrites,
so a cancelled operation's claims stay in the quota.

`beginSend`/`begin` return the conversation suite in the operation, and only
claim KeyPackages of that suite. Native clients create the group with that
suite and verify the group they hold matches the declared suite before
encrypting. Old clients never see a PQ conversation: their own classical
device is always in the roster.

## Upgrade path

When every device in an active classical conversation becomes PQ-capable, the
next `mls.prepare` for that scope retires the classical conversation (scope becomes
`["retired", scope, id]`, exactly like new-device recovery) and creates a PQ
replacement with `replacesId` pointing at the old one. The send that triggered
it establishes the PQ group (Welcomes for every device). This is the
"maintenance operation": it happens on the next send, needs no extra round
trip, and needs no old device online.

Retries of a draft stay on the conversation they were prepared for (published
or joined), so an in-flight send is never moved mid-flight. A never-established
conversation (revision 0) is kept only while its suite still matches the
selection; otherwise the retry moves to a new one. Without this, a draft
prepared classical because of a classical-only device that was then revoked
would retry forever into the native downgrade pin. Old conversations
keep their rows, events and Welcomes; deliveries resolve through
`draft.conversationIds`, so retained classical whisps stay readable on every
device until they drain, then follow normal retention.

## Downgrade resistance

A PQ scope can only become classical when a classical-only device is
legitimately added, never silently.

Server (`MlsCiphersuite.select` in `services/mls-ciphersuite.ts`):

- Replacing a PQ conversation with a classical one requires every
  classical-only device to be absent from the replaced conversation's members
  (newly added since it went PQ). Capabilities only grow, so a device that was
  in the PQ group cannot be classical-only; if the data says otherwise the
  server refuses with `PRECONDITION_FAILED` instead of downgrading.
- An allowed downgrade is recorded on the new conversation
  (`mls_conversation.downgrade`: previous conversation, previous suite,
  classical device IDs) and returned by `mls.prepare` (`encryption[]`, one
  `{ conversationId, ciphersuite, downgrade }` per conversation), by
  `mls.sync` (the conversation row), and by `mls.encryption` (input
  `{ userId }` or `{ groupId }`; the active conversation's `{ ciphersuite,
downgrade: { classicalUserIds } | null }`, or `null` before the first send or
  outside the group), so the UI can say whose device lowered protection.
  whisp-core exposes the last one as `conversationEncryption`
  (`NotEstablished` | `Classical` | `PostQuantum` |
  `Downgraded(classicalUserIds)`). The record lives on that conversation only:
  a later replacement that is classical anyway carries no downgrade.
- `append` checks every Welcome's suite against the conversation suite, so a
  client cannot establish a classical group inside a PQ conversation.

Client (`whisp_mls`):

- After it creates or joins a PQ group, a device pins every member device ID
  (`suite-pins.age`, one global set sealed with the device storage key). The
  pin is per device, not per user set or conversation: device capabilities
  only grow, so a pinned device can never legitimately be classical-only,
  whichever users are in the new group (a removed member, or a new group over
  the same devices, does not reopen a downgrade). Pins written by earlier
  builds per user set are read as the union of their device IDs.
- Before creating any classical group, it requires at least one member device
  that is not pinned. Otherwise it fails with
  `MlsError::Protocol { operation: "post-quantum downgrade verification" }`,
  keeps all local state, and does not publish anything.
- It refuses to encrypt when the operation's declared suite and the local
  group's suite disagree, and verifies a joined group's suite against the
  conversation suite returned by `sync`.

The server remains trusted for the roster (as today: it can register a new
device for a user, which every client surfaces through the device list). The
pin removes the server's ability to downgrade without also adding a device.

## Server schema and API changes

Migration `0010_mls_ciphersuites.sql` (additive, compatible with the running
server, which ignores the new columns):

| Table              | Column                         | Default | Meaning                                   |
| ------------------ | ------------------------------ | ------- | ----------------------------------------- |
| `mls_device`       | `ciphersuites text NOT NULL`   | `'[1]'` | capability set, union of published suites |
| `mls_key_package`  | `ciphersuite integer NOT NULL` | `1`     | suite of `data`, validated                |
| `mls_conversation` | `ciphersuite integer NOT NULL` | `1`     | fixed group suite                         |
| `mls_conversation` | `replacesId text`              | `NULL`  | conversation this one replaced            |
| `mls_conversation` | `downgrade text` (JSON)        | `NULL`  | recorded legitimate downgrade             |

Existing rows become classical, which is what they are. The `mls_event_epoch`
trigger from 0005 is untouched: no column it reads or writes changes, and it
fires for every writer regardless of suite. Old deployed servers that insert
conversations or KeyPackages during rollout get classical defaults, which
matches what old clients create.

Migration `0011_mls_operation_created_at.sql` (additive) adds
`mls_operation.createdAt integer NOT NULL DEFAULT 0`, which the daily one-time
claim quota counts by (see "Conversation suite selection"). It backfills live
operations as `expiresAt - 600` (the 600 s operation lifetime) and leaves
already cancelled ones (`expiresAt` 0) at 0. Rows an older deployed server
inserts during rollout get 0, so they are not counted: the quota undercounts
briefly, never blocks a legitimate claim.

API (all additive; old clients send and read nothing new):

- `mls.capabilities` (new query): `{ ciphersuites: number[] }`.
- `mls.encryption` (new query): see "Downgrade resistance".
- `mls.publish`: `packages[].ciphersuite?: 1 | 79`.
- `mls.inventory`: `ciphersuite?: 1 | 79` (default 1).
- `mls.prepare`: response gains `encryption: { conversationId, ciphersuite,
downgrade }[]`. `conversations` keeps its `{ id }` shape for older clients.
- `mls.begin` / `mls.beginSend`: operation gains `ciphersuite`; claimed
  packages match it.
- `mls.append`: rejects a Welcome whose suite differs from the conversation's.

### Validation

The server does not run MLS, but the suite is in fixed positions of the TLS
encoding, so it checks it without a parser dependency:

- KeyPackage: `MLSMessage { version = 0x0001, wire_format = 0x0005,
KeyPackage { version = 0x0001, cipher_suite } }`. Bytes 0..6 must be
  `00 01 00 05 00 01`, bytes 6..8 are the suite. It must be supported and equal
  the declared suite (or `0x0001` when undeclared). Expo KeyPackages already
  satisfy this, so validation is on for every publish.
- Welcome: `MLSMessage { version = 0x0001, wire_format = 0x0003,
Welcome { cipher_suite } }`, bytes 4..6 must equal the conversation suite.

Full signature and structure validation still happens on clients
(`KeyPackageIn::validate`, Welcome processing).

## whisp_mls API

`MlsClient` keeps every existing method and its classical behavior:
`key_package()` and `create_group()` remain classical. New:

- `enum MlsCiphersuite { Classical, PostQuantum }` (UniFFI), with
  `codepoint()` / `from_codepoint()` in Rust.
- `key_package_for(ciphersuite)`, `create_group_with(group_id, ciphersuite)`,
  `ciphersuite()` for the joined group.
- `add_members` rejects KeyPackages of another suite with an explicit error.
- Native send (`conversation.rs`) creates groups with the operation's suite,
  enforces the downgrade pin, and checks suite consistency.

whisp-core (`prepareDevice`, `src/device.rs`) reads `mls.capabilities`, then
queries `mls.inventory` per suite the server lists and tops up each one
separately: classical KeyPackages from
`key_package()` and PQ KeyPackages from
`key_package_for(MlsCiphersuite::PostQuantum)`, published in one
`mls.publish` call per suite with `ciphersuite` set. The PQ batch goes first,
and a failed PQ publish stops before the classical one: the server records
capabilities from what a device publishes, so a classical batch alone would
make a new device briefly classical-only, and a peer preparing in that window
would replace its PQ conversation with a classical one and record a downgrade.
Sends go
through the `whisp_mls` send job above, so native conversations become PQ as
soon as every device in them has published PQ KeyPackages. See
`docs/native/core-contract.md` ("Post-quantum encryption").

## Migration

1. Deploy the migrations (0010, then 0011) and server (selection is inert
   until a device publishes a PQ KeyPackage).
2. Ship native clients that publish both suites. Pairs and groups whose devices
   are all native upgrade on their next send.
3. Expo devices keep their conversations classical. When the Expo state
   migration lands, a migrated device keeps its identity and gains PQ by
   publishing PQ KeyPackages; its conversations then upgrade.

### Rolling the API back

Migration 0010 stays (never down-migrate it), but a pre-PQ API build does not
know the columns: its `begin` can hand a PQ KeyPackage to a classical group
(the Expo app cannot decode `0x004F` and native `add_members` rejects it, so
sends to that device fail), its `inventory` counts PQ KeyPackages toward the
classical top-up, and its `publish` would drop `ciphersuite`. Native clients
stop publishing PQ KeyPackages as soon as `mls.capabilities` answers 404, so
the old API receives no new PQ KeyPackages; only those published before the
rollback need removing. Rollback is also not transparent for
native users: an old `begin` omits the suite, so native clients treat new
groups as classical and the downgrade pin refuses them for devices that were
in PQ groups. Native-to-native sends pause until the PQ API is back.

1. Deploy the pre-PQ API.
2. Immediately remove every unused PQ KeyPackage, matched by its bytes so
   packages mis-tagged by the old `publish` are included (a base64 KeyPackage
   for suite `0x004F` starts `AAEABQABAE`; classical starts `AAEABQABAA`):

   ```sql
   DELETE FROM mls_key_package
   WHERE operationId IS NULL AND substr(data, 1, 10) = 'AAEABQABAE';
   ```

   Once is enough: native clients publish only classical KeyPackages to a
   server without `mls.capabilities`. (Native builds from before that check
   would keep publishing PQ KeyPackages; none shipped, but if one did, repeat
   the `DELETE` while the old API runs and once right after rolling forward.)
   Claimed packages are left alone: they belong to operations and Welcomes.
   Native clients top up both suites again on their first `prepareDevice`
   after the PQ API is back.

Migration 0011 stays as well. A pre-0011 API inserts operations with
`createdAt` 0 and counts claims by `expiresAt` (which cancelling rewrites), so
operations begun during the rollback never count toward the daily quota after
rolling forward; the quota is fully back in force a day later.

The migration follows `main`'s `0009_mls_last_resort_keys` (also on
`mls_key_package`); both are additive `ALTER TABLE ADD` and commute. A pre-PQ
API also ignores the last-resort suite: it may hand a PQ last-resort key to a
classical group and lets a classical last-resort publish expire the PQ one.
The `DELETE` above already removes unused PQ last-resort keys (they are never
claimed directly; claims are copies), and native clients republish one per
suite on their next `prepareDevice`.

## Test plan

Rust (`cargo test` in `packages/whisp-mls`):

- PQ group create/add/send/receive, including removal and a key update.
- Mixed suites: adding a classical KeyPackage to a PQ group (and vice versa)
  fails with an explicit error; classical KeyPackages advertise the exact
  pre-PQ capability list and size.
- Upgrade: a classical group and a PQ replacement coexist on the same devices;
  old ciphertext still decrypts after the replacement exists.
- Classical state still readable: a fixture exported by the pre-PQ build
  (pending Welcome, joined member with an unprocessed commit and application,
  sender) restores and decrypts with the PQ-enabled build.
- Native send honors the operation suite; the downgrade pin blocks a
  classical replacement without a new device and allows it with one, and
  still blocks it after a user is removed from the PQ group.

API (`bun test` in `packages/api`):

- Publish validation: declared suite must match bytes; unsupported suites and
  non-KeyPackage bytes are rejected; capability union is recorded.
- Capabilities: `mls.capabilities` lists both suites.
- Selection: all PQ-capable devices gives PQ; any classical-only device
  gives classical; begin claims only matching KeyPackages.
- Draining: past the daily one-time claim quota a peer gets the last-resort
  key, or `recipient_update_required` when there is none, and the device's
  one-time inventory stays.
- Encryption state: `mls.encryption` reports PQ, a recorded downgrade by user
  for both sides, and `null` before a conversation or outside the group.
- Upgrade: an active classical conversation is replaced by PQ once every
  device is PQ-capable; a device without PQ keys makes begin fail until it
  tops up instead of keeping the scope classical.
- Downgrade: a PQ scope gains a new classical-only device, so it is replaced
  by classical with a recorded `downgrade`; a PQ replacement never silently
  falls back to classical when PQ keys run out; Welcomes with the wrong suite
  are rejected.
- Last resort: each suite keeps its own last-resort key, replacing one suite's
  key leaves the other's, and a PQ conversation claims only the PQ key;
  readiness counts only keys of the conversation's suite.
- Migration: 0010 applies after 0003 to 0009 on existing rows, defaults them to
  classical, and keeps the epoch trigger working; 0011 backfills live
  operations' `createdAt`, leaves cancelled ones at 0, and accepts inserts
  without the column.

whisp-core (`cargo test` in `packages/whisp-core`):

- `prepareDevice` publishes both suites to a server listing PQ, and only
  classical KeyPackages (with a classical last-resort key) to a server whose
  `mls.capabilities` answers 404.
- `conversationEncryption` maps suites and downgrades and rejects unknown
  codepoints.
