//! View receipts: the durable record of a consumed whisp. `confirm_unviewed`
//! writes one after the server grants the claim. It stays on disk until the
//! server confirmed `messages.markRead` and, once no viewer holds the whisp,
//! `messages.cleanupIfAllRead`. While it exists the whisp is consumed on this
//! device: `open_whisp` refuses it without asking the server and inbox
//! listings hide it. So acknowledgment does not depend on the order the viewer
//! acknowledges and releases in, and survives network loss and app kill:
//! `refresh_inbox` (every launch, pull and live poll) delivers what is pending.
use crate::{
    CoreError, FailureReason, WhispCore,
    client::blocking,
    config::ValidatedConfig,
    device::{self, AccountPaths, DeviceAccess},
    session::ActiveSession,
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    fs,
    path::{Path, PathBuf},
};

/// How far delivery of a receipt got.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
enum Stage {
    /// `messages.markRead` is not confirmed yet.
    Unread,
    /// Marked read; `messages.cleanupIfAllRead` follows once no viewer holds it.
    Read,
    /// Cleaned up; only retiring the media key is left.
    Cleaned,
}

/// One shown whisp whose acknowledgment is not fully delivered.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Receipt {
    delivery_id: String,
    message_id: String,
    /// The device whose media key `retire` names.
    device_id: String,
    /// The MLS conversation still holding this whisp's media key: `None` for
    /// legacy whisps and once the key is retired.
    retire: Option<String>,
    stage: Stage,
}

impl Receipt {
    pub(crate) fn new(
        delivery_id: &str,
        message_id: &str,
        device_id: &str,
        conversation_id: Option<&str>,
    ) -> Self {
        Self {
            delivery_id: delivery_id.into(),
            message_id: message_id.into(),
            device_id: device_id.into(),
            retire: conversation_id.map(Into::into),
            stage: Stage::Unread,
        }
    }
}

/// `app_data_dir/accounts/<account>/receipts`, removed with the account.
fn directory(config: &ValidatedConfig, user_id: &str) -> PathBuf {
    AccountPaths::new(&config.app_data_dir, user_id).receipts
}

/// One file per delivery, named by its base64url ID.
fn file(directory: &Path, delivery_id: &str) -> PathBuf {
    let name = whisp_mls::encode_base64(delivery_id.as_bytes().to_vec())
        .replace('/', "_")
        .replace('+', "-")
        .replace('=', "");
    directory.join(format!("{name}.json"))
}

fn read(path: &Path) -> Result<Option<Receipt>, CoreError> {
    let text = match fs::read_to_string(path) {
        Ok(text) => text,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(error) => return Err(CoreError::storage("view receipt read", error)),
    };
    serde_json::from_str(&text)
        .map(Some)
        .map_err(|e| CoreError::storage("view receipt decoding", e))
}

/// Atomic and fsynced (temp file, rename, directory sync).
fn write(directory: &Path, receipt: &Receipt) -> Result<(), CoreError> {
    fs::create_dir_all(directory).map_err(|e| CoreError::storage("view receipt directory", e))?;
    let text = serde_json::to_string(receipt)
        .map_err(|e| CoreError::storage("view receipt encoding", e))?;
    let path = file(directory, &receipt.delivery_id);
    whisp_mls::write_private_file(path.to_string_lossy().into_owned(), text)
        .map_err(|e| CoreError::storage("view receipt write", e))
}

fn remove(path: &Path) -> Result<(), CoreError> {
    match fs::remove_file(path) {
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
            Err(CoreError::storage("view receipt removal", error))
        }
        _ => Ok(()),
    }
}

/// Every receipt of the account, by delivery ID; temp files of interrupted
/// writes are skipped.
fn list(directory: &Path) -> Result<Vec<Receipt>, CoreError> {
    let entries = match fs::read_dir(directory) {
        Ok(entries) => entries,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(Vec::new()),
        Err(error) => return Err(CoreError::storage("view receipt listing", error)),
    };
    let mut receipts = Vec::new();
    for entry in entries {
        let path = entry
            .map_err(|e| CoreError::storage("view receipt listing", e))?
            .path();
        if path
            .extension()
            .is_some_and(|extension| extension == "json")
            && let Some(receipt) = read(&path)?
        {
            receipts.push(receipt);
        }
    }
    receipts.sort_by(|a, b| a.delivery_id.cmp(&b.delivery_id));
    Ok(receipts)
}

/// What `open_whisp` answers for a whisp this device already showed. The
/// same failure the server gives once the receipt is delivered.
pub(crate) fn already_viewed() -> CoreError {
    CoreError::Server {
        operation: "Opening this whisp".into(),
        status: 412,
        reason:
            "This whisp was already viewed on this device. Close the viewer and refresh your inbox."
                .into(),
        failure: Some(FailureReason::AlreadyViewed),
    }
}

impl WhispCore {
    /// Durably records that `receipt`'s whisp was shown to `user_id`. Keeps an
    /// existing receipt, which may already be further along.
    pub(crate) async fn record_receipt(
        &self,
        user_id: &str,
        receipt: Receipt,
    ) -> Result<(), CoreError> {
        let directory = directory(&self.config, user_id);
        blocking(move || {
            if read(&file(&directory, &receipt.delivery_id))?.is_some() {
                return Ok(());
            }
            write(&directory, &receipt)
        })
        .await
    }

    /// Whether `user_id` showed `delivery_id` and its receipt is still
    /// pending, or could not be saved in this process.
    pub(crate) async fn receipt_pending(
        &self,
        user_id: &str,
        delivery_id: &str,
    ) -> Result<bool, CoreError> {
        if self
            .unrecorded_views
            .lock()
            .map_err(|_| {
                CoreError::storage("view receipt", "unrecorded view registry is poisoned")
            })?
            .contains(delivery_id)
        {
            return Ok(true);
        }
        let path = file(&directory(&self.config, user_id), delivery_id);
        blocking(move || Ok(read(&path)?.is_some())).await
    }

    /// Delivery IDs of the session account's pending receipts.
    pub(crate) async fn pending_receipts(
        &self,
        session: &ActiveSession,
    ) -> Result<Vec<String>, CoreError> {
        let directory = directory(&self.config, &session.account.id);
        let receipts = blocking(move || list(&directory)).await?;
        Ok(receipts.into_iter().map(|r| r.delivery_id).collect())
    }

    /// Delivers every pending receipt of the session account. A receipt that
    /// fails waits for the next refresh without holding back the others;
    /// failures that would stop them all (offline, session gone) end the
    /// round. Returns the delivery IDs still pending.
    pub(crate) async fn deliver_receipts(
        &self,
        session: &ActiveSession,
    ) -> Result<Vec<String>, CoreError> {
        for delivery_id in self.pending_receipts(session).await? {
            if let Err(
                CoreError::Network { .. }
                | CoreError::Unauthorized
                | CoreError::NotSignedIn
                | CoreError::AccountChanged { .. }
                | CoreError::ProtectedDataUnavailable,
            ) = self.deliver_receipt(session, &delivery_id).await
            {
                break;
            }
        }
        self.pending_receipts(session).await
    }

    /// Advances one receipt as far as it can: retires the media key, marks
    /// the delivery read, and, once no viewer holds the whisp, asks the
    /// server to clean it up, then deletes the receipt. Each step is saved, so
    /// a failure resumes at that step. A key that cannot be retired never
    /// holds back the server steps: its error is returned after them and the
    /// receipt stays until retirement succeeds. Deliveries run one at a time,
    /// so concurrent callers never send a step twice.
    pub(crate) async fn deliver_receipt(
        &self,
        session: &ActiveSession,
        delivery_id: &str,
    ) -> Result<(), CoreError> {
        let _delivering = self.receipt_delivery.lock().await;
        let directory = directory(&self.config, &session.account.id);
        let path = file(&directory, delivery_id);
        let Some(mut receipt) = blocking({
            let path = path.clone();
            move || read(&path)
        })
        .await?
        else {
            return Ok(());
        };
        // First, so the key is gone even while the server is unreachable.
        let retired = match receipt.retire.clone() {
            Some(conversation) => {
                let retired = self.retire_media_key(session, &receipt, conversation).await;
                if retired.is_ok() {
                    receipt.retire = None;
                    self.save_receipt(&directory, &receipt).await?;
                }
                retired
            }
            None => Ok(()),
        };
        if receipt.stage == Stage::Unread {
            let marked = self
                .api
                .mutate::<Value>(
                    &session.cookie,
                    "messages.markRead",
                    json!({"deliveryId": delivery_id}),
                )
                .await;
            self.authorized(session, marked).await?;
            receipt.stage = Stage::Read;
            self.save_receipt(&directory, &receipt).await?;
        }
        if self.is_open(delivery_id)? {
            // `release_whisp` delivers the rest.
            return retired;
        }
        if receipt.stage == Stage::Read {
            let cleaned = self
                .api
                .mutate::<Value>(
                    &session.cookie,
                    "messages.cleanupIfAllRead",
                    json!({"messageId": receipt.message_id}),
                )
                .await;
            match self.authorized(session, cleaned).await {
                // 403/404: no longer a recipient (blocked, expired); nothing to clean up.
                Ok(_)
                | Err(CoreError::Server {
                    status: 403 | 404, ..
                }) => {}
                Err(error) => return Err(error),
            }
            receipt.stage = Stage::Cleaned;
        }
        if let Err(error) = retired {
            self.save_receipt(&directory, &receipt).await?;
            return Err(error);
        }
        blocking(move || remove(&path)).await
    }

    async fn save_receipt(&self, directory: &Path, receipt: &Receipt) -> Result<(), CoreError> {
        let (directory, receipt) = (directory.to_path_buf(), receipt.clone());
        blocking(move || write(&directory, &receipt)).await
    }

    /// Retires the consumed media key (whisp_mls README: consumed descriptors
    /// are retired locally). A reset or missing identity no longer holds it.
    async fn retire_media_key(
        &self,
        session: &ActiveSession,
        receipt: &Receipt,
        conversation: String,
    ) -> Result<(), CoreError> {
        let device = match self.device(session, DeviceAccess::Existing).await {
            Ok(device) if device.device_id == receipt.device_id => device,
            Ok(_) | Err(CoreError::NotFound { .. }) => return Ok(()),
            Err(error) => return Err(error),
        };
        let config = self.mls_config(session, &device);
        let message_id = receipt.message_id.clone();
        let lease = device::lease(&device.root).await?;
        let forgotten = blocking(move || {
            let _lease = lease;
            whisp_mls::forget_native_descriptor_locked(&_lease, &config, &conversation, &message_id)
                .map_err(CoreError::from)
        })
        .await;
        self.authorized(session, forgotten).await
    }

    fn is_open(&self, delivery_id: &str) -> Result<bool, CoreError> {
        Ok(self
            .opened
            .lock()
            .map_err(|_| CoreError::storage("view receipt", "open whisp registry is poisoned"))?
            .contains_key(delivery_id))
    }
}
