# whisp_mls

The MLS and attachment crypto under whisp-core (`packages/whisp-core`), which
depends on it by path. OpenMLS 0.9.0 implements RFC 9420 with the RustCrypto
provider. Conversations use the hybrid post-quantum X-Wing suite (`0x004F`)
when every device supports it, and the mandatory classical suite
`MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519` otherwise; see
`docs/native/pq-mls.md`. The native apps never call this crate directly: they
use whisp-core's UniFFI bindings (`docs/native/core-contract.md`).

## Conversation lifecycle

Each direct account pair has a persistent MLS group containing both accounts'
registered devices. Each whisp group has one persistent MLS group containing
its members' registered devices. Sending to several friends encrypts the media
once and sends its secret descriptor through each existing direct conversation.
Other direct recipients are not exposed through a shared MLS roster.

Ordinary sends reuse the current MLS epoch. Each application uses a fresh key
from the MLS sender ratchet, without a group commit or operation reservation.
The client atomically flushes the advanced ratchet and exact ciphertext before
publication. A timeout retries those same bytes. Definitively rejected attempts
consume their generation; recovery never restores the pre-encryption snapshot.
The server stores immutable accepted or cancelled attempt receipts, preventing
a delayed request from publishing after its ciphertext was abandoned.

Application publication validates the current device, conversation, draft and
complete device roster. Its MLS epoch is separate from the event sequence, so
simultaneous applications from different devices can both succeed. The local
cursor advances only through contiguous events. Own echoes beyond a gap must
match durably recorded ciphertext and context exactly; other applications are
authenticated by OpenMLS. Secret-tree state and cached media descriptors advance
together in one encrypted local record.

Membership changes, first sends and periodic self-updates use the existing
compare-and-append operation. The client synchronizes the ordered log, removes
departed/revoked devices, adds devices using one-time KeyPackages and Welcomes,
and verifies the full MLS roster. Each device refreshes its own key contribution
after 100 consumed application generations or 24 hours, checked before sending.
Rejected attempts count; peer updates do not reset the schedule. Legacy snapshots
and backward clock changes require a refresh. This permits a longer
post-compromise recovery window than updating on every message.

Commit candidates are staged separately. On interruption, the client settles the
operation transactionally: accepted state is promoted; a cancelled operation
cannot be accepted by a delayed request. A failed candidate can be discarded
because its next attempt uses fresh update-path secrets. This rollback rule never
applies to ordinary application sends.
Joining also durably records private KeyPackage retirement, so deletion and
Welcome acknowledgment resume after interruption even when the cursor advanced.

Only private-state operations hold the device queue. Compression, attachment
encryption, downloads, and decryption run outside it; resuming state work and
displaying downloaded media verify that the account and device still match.

Group membership and device changes are enforced before the next encrypted
send. New members cannot decrypt old epochs. A new device without a Welcome can send without an existing device online:
preparation retires the active session and creates a replacement for future
whisps. The sender invites the registered devices using their published
KeyPackages. Subsequent sends reuse that session. Existing drafts that have
already joined keep their original session, and old deliveries still resolve
to their original ciphertext log. Recovery does not grant access to past epochs.
Losing all private device state still prevents decrypting past whisps.

## Opening and send performance

Opening always reauthorizes the delivery with the server. If the descriptor is
already in authenticated private storage, it does not resync the conversation.
Registration and key maintenance coalesce outside the ratchet lease. Only local
private-state changes and ordered MLS synchronization hold that lease. The HTTP
transport shares connections without sharing account cookies, and unchanged
conversation sync avoids rewriting snapshots. Sync includes descriptor retention
IDs, with a fallback to the separate retention endpoint. Deploy the API before
the updated mobile client: delivery authorization now includes the message ID,
and the client rejects missing or mismatched IDs before using a cached descriptor.

whisp-core prefetches up to two encrypted attachments into memory. Prefetching
never decrypts, authorizes a view, or sends read receipts. Others are decrypted
as they stream when a whisp is opened. Only plaintext is written to
disk, in a private temporary file removed after use, account changes, or restart.

Run `cargo run --release --example media_benchmark` in this directory for reproducible attachment timings. These measure local crypto
and file I/O, not server latency, compression, upload, or download time.

## Send jobs

whisp-core enqueues a captured file into this crate's encrypted job journal and
drives it with the send-job commands; the iOS and Android apps only schedule the
work (BGProcessing and a background `URLSession`, or WorkManager) and compress
media. Images become oriented JPEG and videos MP4. Failed compression preserves
the job instead of mislabelling the original file.

This crate owns the job journal, attachment encryption, conversation sync, MLS
publication, upload authorization, and delivery confirmation. Receiving uses the
same conversation implementation. An OS file lock guards shared ratchet state
across the app and its background workers; media work stays outside that lock.

Warm sends reuse the configured local identity and publish directly in the
current epoch. Membership or epoch conflicts take the synchronization and commit
path. Servers advertise application publication support; older servers keep the
previous commit flow. A first upload goes directly to authorization, while
resumed or ambiguous transfers check delivery before retrying. UploadThing waits
for its completion callback to avoid extra status polling; the worker still
confirms durable delivery before reporting success.

Each job copies and flushes its source before enqueue succeeds. Checkpoints
survive process death. Draft creation uses the job's stable ID; recovery settles
pending commits and checks published receipts before appending. Plaintext is
removed after ciphertext and its key are durable. Jobs still awaiting
publication expire after 24 hours. Uploading jobs first reconcile delivery, so a
lost response does not turn a delivered whisp into a failure. Missing or expired
server drafts become terminal failures. Recovery removes incomplete enqueue
directories under their job locks, without deleting a source copy still in
progress. Completed jobs and ciphertext are removed after the app observes their
terminal status.

Failures have explicit retry, blocked, or terminal dispositions. Connection
failures and commit conflicts retry automatically. Missing keys, authorization
problems, and compression failures keep their recovery reason and wait for a
foreground retry; expiry still applies. Terminal reasons reach the outbox.
Execution remains subject to OS scheduling: iOS preparation pauses before
the first unlock after a restart, and force-quitting iOS can prevent background
work until the app is reopened. Relaunch resumes the durable queue.

## Storage and media

- The device storage key is held in the platform secure store (the iOS
  Keychain, `AfterFirstUnlockThisDeviceOnly`, or Android Keystore-encrypted
  preferences) through whisp-core's `SecureStore`. MLS snapshots and pending operations
  are encrypted with age and written using fsync, atomic rename, and directory
  fsync. Private KeyPackages are persisted before their public halves are sent.
  Android backups are disabled; iOS excludes the MLS state directory from backup.
- Attachments use the age v1 authenticated streaming file format, in a native
  worker with bounded memory. Files are published for viewing only after
  authentication reaches EOF. Tampering and truncation fail closed.
- UploadThing receives ciphertext and an opaque draft ID. The API requires a
  sealed application message in every target conversation and rechecks the
  encryption-time recipient/device roster at upload completion. Callback retries
  cannot replace a file already attached to a message.
- The viewer decrypts into a private temporary file and acknowledges reading
  only after successful image display or video readiness. Closing or backgrounding
  the viewer removes temporary plaintext. Startup removes crash leftovers.
  Consumed descriptors and KeyPackages are retired locally; retained-message and
  retained-key queries also clean up keys consumed on another device.
- Push notifications contain navigation references, without media URLs or
  thumbhashes. Sender/group identity, timing, ciphertext size, and social graph
  remain server-visible metadata.

Device keys are immutable and account-bound by the authenticated server.
Clients pin device/account/public-key bindings on first use. This currently
trusts the directory to introduce new devices. It does not provide key
transparency or independently verified safety numbers. A malicious directory
can introduce a new device, and a compromised account can register one.
This integration has not had an independent security audit.

Profile exposes device revocation and a confirmed local encryption reset. Revocation prevents future delivery;
it cannot recall content a device already received. Reinstallation creates a
new identity and cannot recover old whisps. Existing plaintext whisps are
explicitly treated as legacy, because they cannot be retroactively encrypted.
New sends never fall back to plaintext, including when a recipient has no keys.

## Build and test

```sh
cargo test --locked                       # unit and integration tests
cargo clippy --all-targets --all-features -- -D warnings
cargo run --release --example media_benchmark
```

The crate builds as a library for whisp-core; whisp-core's
`scripts/build-apple.sh` and `scripts/build-android.sh` compile it for the
mobile targets.

## Server rollout

The deployment migration runner applies the registered Drizzle migrations
before building the API. Application publication adds a separate epoch counter
and durable attempt receipts. A database trigger counts inserted commits so
older API deployments sharing the database also maintain the epoch correctly.
Drizzle does not model this trigger; future table-rebuild migrations must
preserve or recreate `mls_event_epoch` from migration
`0005_mls_application_epochs.sql`. Deploy migrations and the API before native
clients (`docs/operations.md`). Recipients need to open the app to register
devices before anyone can send them an encrypted whisp.

The conversation ciphertext log and application retry receipts are retained
for offline catch-up and recovery, including after upload drafts expire. Media
drafts and delivery records follow the existing cleanup lifecycle. Do not
delete log entries while devices may still need them; bounded archival requires
a separate device-expiration policy. Normal local file deletion does not promise
forensic erasure on flash storage. Do not restore MLS state from old backups.

Before release, exercise two physical devices through photo and video sends,
offline catch-up, simultaneous sends, process death during append and upload,
group changes, revocation, and reinstall. Review the app-store encryption
declaration for this native cryptography.

References: [OpenMLS](https://github.com/openmls/openmls).

## Lifecycle design references

These are implementation references, not additional runtime dependencies:

- [Signal view-once completion and linked-device sync](https://github.com/signalapp/Signal-iOS/blob/e5ea0729afc64261119ef232d4b00e8f48f53d3e/SignalServiceKit/Util/ViewOnceMessages.swift): explicit content retirement and durable opened notifications. whisp retains its existing acknowledgment-after-display policy.
- [Signal attachment uploads](https://github.com/signalapp/Signal-Android/blob/7b67f2b3ee88c8319c6093afdbde4137bfd91a9a/app/src/main/java/org/thoughtcrime/securesms/jobs/AttachmentUploadJob.kt): persisted jobs, bounded lifetime, and selective retries. Signal's iOS uploader also serializes by upload identity instead of holding a global transfer lock.
- [Wire MLS lifecycle](https://github.com/wireapp/wire-ios/blob/8bdbb227563cf17536fb83b83651f79020b31a08/wire-ios-data-model/Source/MLS/MLSService.swift): recurring KeyPackage maintenance and recovery selected by failure type.
- [Matrix Rust send queue](https://github.com/matrix-org/matrix-rust-sdk/blob/40f1b540a31d05fe7c08d0816c66c95dc93c18cf/crates/matrix-sdk/src/send_queue/mod.rs): persistent work, observable failures, and blocked requests that require explicit retry. whisp retains its existing draft/MLS/upload protocol.
