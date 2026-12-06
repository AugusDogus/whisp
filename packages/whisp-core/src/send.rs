//! Durable encrypted sends. Rust owns the journal (whisp_mls send jobs),
//! attachment encryption, MLS publication, upload authorization, and delivery
//! confirmation. Native owns compression, OS scheduling, and the HTTP transfer.
use crate::{CoreError, FailureReason, config::ValidatedConfig};
use serde::{Deserialize, Serialize};
use std::{fs, path::PathBuf, time::SystemTime};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
#[serde(rename_all = "lowercase")]
pub enum MediaKind {
    Photo,
    Video,
}

/// Input to `enqueue_send`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SendRequest {
    /// Absolute path of the captured file. Rust copies and fsyncs it before
    /// `enqueue_send` returns, so native may delete the capture afterwards.
    pub source_path: String,
    pub media_kind: MediaKind,
    /// Friend user IDs, 1...100. Each gets the same encrypted file through
    /// their own direct MLS conversation.
    pub recipient_ids: Vec<String>,
}

/// One persisted send job as shown in the outbox.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OutboxItem {
    pub job_id: String,
    pub media_kind: MediaKind,
    pub recipient_ids: Vec<String>,
    pub created_at: SystemTime,
    pub status: OutboxStatus,
    /// Set for group whisps (`enqueue_group_send`); `recipient_ids` is then empty.
    #[uniffi(default)]
    pub group_id: Option<String>,
    /// Per-recipient outcome of a direct send, in `recipient_ids` order. Empty
    /// for group whisps.
    #[uniffi(default)]
    pub recipients: Vec<RecipientDelivery>,
}

/// Messages (`last_error`, `reason`) are diagnostic: log them. Pick the
/// wording from the typed `FailureReason`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum OutboxStatus {
    /// In progress or waiting for an automatic retry. A native worker should be
    /// scheduled for every job in this state.
    Sending {
        last_error: Option<String>,
        /// Why the last attempt failed, when it did (`Offline`, `ServerUnavailable`).
        #[uniffi(default)]
        last_failure: Option<FailureReason>,
    },
    /// Needs user action (sign in again, fix storage, recipient keys missing).
    /// Call `retry_send` after the user acts; the worker then resumes it.
    Blocked {
        reason: String,
        failure: FailureReason,
    },
    /// Uploaded. Recipients that could not receive it are `Skipped` in
    /// `OutboxItem::recipients`. Call `dismiss_send` once the UI has shown it.
    Sent,
    /// Permanently failed (expired after 24 h, rejected, or no recipient could
    /// receive it: `RecipientUpdateRequired`). Call `dismiss_send`.
    Failed {
        reason: String,
        failure: FailureReason,
    },
}

/// One direct recipient of a send job.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct RecipientDelivery {
    pub user_id: String,
    pub status: RecipientStatus,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RecipientStatus {
    /// The job has not finished yet (sending, retrying, or paused).
    Pending,
    /// The whisp was delivered to this recipient.
    Delivered,
    /// The job finished without this recipient: they could not receive
    /// encrypted whisps yet (`Sent`), or the whole send failed (`Failed`, see
    /// its `failure`). After `RecipientUpdateRequired` the server asked them to
    /// update whisp.
    Skipped,
}

/// What the native send worker must do next for a job. Returned by
/// `advance_send` and `report_send_interruption`. Each step is checkpointed
/// before it is returned, so a killed worker can resume with `advance_send`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum SendStep {
    /// Compress `source_path` to an oriented, metadata-stripped JPEG (photo) or
    /// MP4 (video). Write `output_path + ".partial"`, fsync, then rename to
    /// `output_path`, and call `advance_send` again. On failure call
    /// `report_send_interruption(Compression)`; the original stays queued.
    Compress {
        media_kind: MediaKind,
        source_path: String,
        output_path: String,
    },
    /// Hand `transfer` to the OS (background `URLSession` upload task /
    /// streaming PUT in a foreground WorkManager worker). When it finishes,
    /// possibly in a later process, call `record_transfer_result(transfer.tag, ...)`
    /// and then `advance_send`.
    Upload { transfer: UploadTransfer },
    /// The upload finished; the server has not confirmed delivery yet. Call
    /// `advance_send` again after a short backoff (250 ms, doubling, ~3 tries),
    /// then hand the job back to OS scheduling.
    AwaitDeliveryConfirmation,
    /// A checkpoint was persisted. Call `advance_send` again immediately.
    Continue,
    /// Transient failure; the job is preserved. Reschedule with OS backoff.
    RetryLater { reason: String },
    /// Needs user action; stop working on this job until `retry_send`.
    Blocked { reason: String },
    /// Delivered. Stop.
    Sent,
    /// Terminal failure. Stop.
    Failed { reason: String },
}

/// A ready-to-run HTTP upload. The body file already contains the complete
/// multipart payload; native streams it verbatim.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UploadTransfer {
    /// Opaque identifier. Store it with the OS transfer (iOS `taskDescription`,
    /// WorkManager input) and pass it to `record_transfer_result`.
    pub tag: String,
    pub job_id: String,
    /// Always `PUT`.
    pub method: String,
    /// Presigned HTTPS URL. Do not log it. Do not follow redirects.
    pub url: String,
    pub headers: Vec<HttpHeader>,
    /// Absolute path of the request body file.
    pub body_path: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct HttpHeader {
    pub name: String,
    pub value: String,
}

/// How an `UploadTransfer` ended, as observed by the native transport.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum TransferOutcome {
    /// An HTTP response arrived. Rust decides success (2xx) or retry.
    Completed { http_status: u16 },
    /// No response: connectivity loss, timeout, or cancellation.
    TransportError,
}

/// Failures in native-owned send work, reported without exception text that
/// could contain signed URLs, credentials, or media paths.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SendInterruption {
    Compression,
    Transfer,
    Storage,
}

/// Upload completion persisted without secret keys, so a background
/// `URLSession` callback can record it while the Keychain is locked. Consumed by
/// `advance_send`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct TransferReceipt {
    pub device_id: String,
    pub job_id: String,
    pub outcome: TransferOutcome,
    pub recorded_at_ms: u64,
}

/// `<device UUID>.<job UUID>`: binds a transfer to the device that created it,
/// so a receipt arriving after an account switch is never applied to another device.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct TransferTag {
    pub device_id: uuid::Uuid,
    pub job_id: uuid::Uuid,
}

impl TransferTag {
    pub(crate) fn parse(tag: &str) -> Result<Self, CoreError> {
        let invalid = || CoreError::input("transfer_tag", "must be the tag from UploadTransfer");
        let (device, job) = tag.split_once('.').ok_or_else(invalid)?;
        let parse = |value: &str| {
            // Only the canonical hyphenated form, so the tag is a safe file name.
            uuid::Uuid::try_parse(value)
                .ok()
                .filter(|id| id.hyphenated().to_string() == value)
                .ok_or_else(invalid)
        };
        Ok(Self {
            device_id: parse(device)?,
            job_id: parse(job)?,
        })
    }

    fn file_name(&self) -> String {
        format!("{}.{}.json", self.device_id, self.job_id)
    }
}

/// The opaque tag handed to native (`UploadTransfer::tag`).
impl std::fmt::Display for TransferTag {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}.{}", self.device_id, self.job_id)
    }
}

impl TransferReceipt {
    /// Durably records `outcome`, replacing an earlier receipt for the same tag.
    pub(crate) fn record(
        config: &ValidatedConfig,
        tag: &str,
        outcome: TransferOutcome,
        now: SystemTime,
    ) -> Result<(), CoreError> {
        let tag = TransferTag::parse(tag)?;
        let directory = config.transfer_receipt_dir();
        fs::create_dir_all(&directory)
            .map_err(|e| CoreError::storage("transfer receipt directory creation", e))?;
        let receipt = Self {
            device_id: tag.device_id.to_string(),
            job_id: tag.job_id.to_string(),
            outcome,
            recorded_at_ms: crate::session::unix_ms(now),
        };
        let text = serde_json::to_string(&receipt)
            .map_err(|e| CoreError::storage("transfer receipt encoding", e))?;
        whisp_mls::write_private_file(path_string(directory.join(tag.file_name())), text)
            .map_err(|e| CoreError::storage("transfer receipt write", e))
    }

    /// Where the receipt for `tag` lives (it may not exist).
    pub(crate) fn path(config: &ValidatedConfig, tag: &TransferTag) -> PathBuf {
        config.transfer_receipt_dir().join(tag.file_name())
    }

    /// True when the receipt belongs to `tag` and the upload got a 2xx response.
    /// Anything else (including an unreadable receipt) means "retry the upload".
    pub(crate) fn succeeded(text: &str, tag: &TransferTag) -> bool {
        serde_json::from_str::<Self>(text).is_ok_and(|receipt| {
            receipt.device_id == tag.device_id.to_string()
                && receipt.job_id == tag.job_id.to_string()
                && matches!(
                    receipt.outcome,
                    TransferOutcome::Completed { http_status } if (200..300).contains(&http_status)
                )
        })
    }
}

fn path_string(path: PathBuf) -> String {
    path.to_string_lossy().into_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEVICE: &str = "6f0f8a4e-5d0b-4c51-9a55-0d6f3c1f2a10";
    const JOB: &str = "1b4e28ba-2fa1-41d2-883f-0016d3cca427";

    #[test]
    fn tag_parsing_accepts_only_canonical_uuid_pairs() {
        let tag = TransferTag::parse(&format!("{DEVICE}.{JOB}")).expect("valid tag");
        assert_eq!(tag.job_id.to_string(), JOB);
        for invalid in [
            "",
            DEVICE,
            "../../etc.passwd",
            &format!("{DEVICE}.{}", JOB.to_uppercase()),
            &format!("{DEVICE}.{JOB}.extra"),
            &format!("{}.{JOB}", DEVICE.replace('-', "")),
        ] {
            assert!(
                matches!(
                    TransferTag::parse(invalid),
                    Err(CoreError::InvalidInput { .. })
                ),
                "{invalid} should be rejected"
            );
        }
    }

    #[test]
    fn receipts_are_written_privately_and_replaced() {
        let root = tempfile::tempdir().expect("temp dir");
        let config =
            ValidatedConfig::validate(&crate::config::tests::config(root.path())).expect("config");
        let tag = format!("{DEVICE}.{JOB}");
        let now = SystemTime::UNIX_EPOCH + std::time::Duration::from_millis(42);
        TransferReceipt::record(&config, &tag, TransferOutcome::TransportError, now)
            .expect("first receipt");
        TransferReceipt::record(
            &config,
            &tag,
            TransferOutcome::Completed { http_status: 200 },
            now,
        )
        .expect("replacement receipt");
        let path = config
            .transfer_receipt_dir()
            .join(format!("{DEVICE}.{JOB}.json"));
        let receipt: TransferReceipt =
            serde_json::from_str(&fs::read_to_string(&path).expect("read")).expect("decode");
        assert_eq!(
            receipt,
            TransferReceipt {
                device_id: DEVICE.into(),
                job_id: JOB.into(),
                outcome: TransferOutcome::Completed { http_status: 200 },
                recorded_at_ms: 42,
            }
        );
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(&path).expect("metadata").permissions().mode();
            assert_eq!(
                mode & 0o077,
                0,
                "receipt must not be group/world accessible"
            );
        }
        assert_eq!(
            fs::read_dir(config.transfer_receipt_dir())
                .expect("list")
                .count(),
            1,
            "no temporary files remain"
        );
    }
}
