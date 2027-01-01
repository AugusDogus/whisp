//! Account and device management: registered encryption devices
//! (`mls.devices`, `mls.revoke`, Expo `app/devices.tsx`), local encryption
//! reset (Expo `app/encryption-recovery.tsx`, `resetEncryptionDevice`), and
//! account deletion (`auth.deleteAccount`, Expo `app/account.tsx`).
use crate::{
    CoreError, DeviceInfo, WhispCore,
    client::blocking,
    device::{AccountPaths, manifest_device_id},
    session::ActiveSession,
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{fs, path::Path, sync::Arc, time::SystemTime};

/// An encryption device registered to this account.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct RegisteredDevice {
    pub id: String,
    /// `None` for older installs that registered without a name.
    pub name: Option<String>,
    pub created_at: SystemTime,
    /// This install. It cannot be revoked here; use `reset_encryption`.
    pub is_current: bool,
}

/// What `reset_encryption` would discard, shown in its confirmation dialog.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct EncryptionResetPreview {
    /// The encryption device that would be revoked and replaced; `None` when
    /// this install has no encryption identity yet. Pass it back to
    /// `reset_encryption` to confirm.
    pub device_id: Option<String>,
    /// Queued whisps on this device that are not sent yet. They are deleted.
    pub unsent_whisps: u32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct DeviceRow {
    id: String,
    name: Option<String>,
    created_at: i64,
}

#[whisp_core_macros::export]
impl WhispCore {
    /// Active (not revoked) encryption devices of this account, oldest first.
    /// Does not create this install's identity; call `prepare_device` first
    /// so this install is listed.
    pub async fn devices(&self) -> Result<Vec<RegisteredDevice>, CoreError> {
        let session = self.active_session().await?;
        let rows = self
            .api
            .query::<Vec<DeviceRow>>(&session.cookie, "mls.devices", None)
            .await;
        let rows = self.authorized(&session, rows).await?;
        let current = self.local_device_id(&session).await?;
        let mut devices: Vec<RegisteredDevice> = rows
            .into_iter()
            .map(|row| RegisteredDevice {
                is_current: current.as_deref() == Some(row.id.as_str()),
                id: row.id,
                name: row.name,
                created_at: crate::timestamp::system_time(row.created_at),
            })
            .collect();
        devices.sort_by_key(|device| device.created_at);
        Ok(devices)
    }

    /// Revokes another device: it stops receiving new whisps. Whisps it
    /// already downloaded cannot be recalled. This install cannot be revoked
    /// here (`InvalidInput`); use `reset_encryption`.
    pub async fn revoke_device(&self, device_id: String) -> Result<(), CoreError> {
        if uuid::Uuid::try_parse(&device_id).is_err() {
            return Err(CoreError::input(
                "device_id",
                "must be an ID from devices()",
            ));
        }
        let session = self.active_session().await?;
        if self.local_device_id(&session).await?.as_deref() == Some(device_id.as_str()) {
            return Err(CoreError::input(
                "device_id",
                "is this device. Use reset_encryption to replace this device's keys",
            ));
        }
        let result = self
            .api
            .mutate::<Value>(
                &session.cookie,
                "mls.revoke",
                json!({"deviceId": device_id}),
            )
            .await;
        self.authorized(&session, result).await.map(drop)
    }

    /// What `reset_encryption` would discard. No network, no changes.
    pub async fn encryption_reset_preview(&self) -> Result<EncryptionResetPreview, CoreError> {
        let session = self.active_session().await?;
        let device_id = self.local_device_id(&session).await?;
        let unsent = match self.outbox_impl().await {
            Ok(items) => items
                .iter()
                .filter(|item| {
                    !matches!(
                        item.status,
                        crate::OutboxStatus::Sent | crate::OutboxStatus::Failed { .. }
                    )
                })
                .count(),
            // A damaged identity (missing key) is exactly what reset repairs.
            Err(CoreError::Storage { .. } | CoreError::ProtocolFailure { .. }) => 0,
            Err(other) => return Err(other),
        };
        Ok(EncryptionResetPreview {
            device_id,
            unsent_whisps: u32::try_from(unsent).unwrap_or(u32::MAX),
        })
    }

    /// Destructive recovery after the user confirmed the preview: revokes this
    /// install's device on the server, deletes its local encryption state
    /// (identity, keys, unsent whisps) and storage key, then creates and
    /// registers a fresh device. Whisps received before the reset cannot be
    /// opened here; other devices are unaffected.
    ///
    /// `confirmed_device_id` is `EncryptionResetPreview::device_id`. If the
    /// device changed since the preview (another reset, an account switch),
    /// nothing is deleted and the call fails with `AccountChanged`.
    pub async fn reset_encryption(
        &self,
        confirmed_device_id: Option<String>,
    ) -> Result<DeviceInfo, CoreError> {
        {
            // Serialized with `prepare_device`, so no maintenance run sees a
            // half-deleted identity.
            let _maintenance = self.maintenance.lock().await;
            let session = self.active_session().await?;
            let paths = AccountPaths::new(&self.config.app_data_dir, &session.account.id);
            let lease = crate::device::lease(&paths.root).await?;
            let guard = Arc::clone(&lease);
            let root = paths.root.clone();
            let current = blocking(move || {
                let _guard = guard;
                manifest_device_id(&root)
            })
            .await?;
            if current != confirmed_device_id {
                return Err(CoreError::AccountChanged {
                    operation: "encryption reset".into(),
                });
            }
            if let Some(device_id) = &current {
                let result = self
                    .api
                    .mutate::<Value>(
                        &session.cookie,
                        "mls.revoke",
                        json!({"deviceId": device_id}),
                    )
                    .await;
                self.authorized(&session, result).await?;
            }
            self.ensure_account(&session.account.id, "encryption reset")
                .await?;
            let store = Arc::clone(&self.secure_store);
            let receipts = self.config.transfer_receipt_dir();
            blocking(move || {
                remove_dir(&paths.root)?;
                if let Some(device_id) = current {
                    remove_receipts(&receipts, &device_id)?;
                }
                store.delete(paths.storage_key_name.clone())?;
                drop(lease);
                Ok(())
            })
            .await?;
            if let Ok(mut history) = self.history_cache.lock() {
                *history = Default::default();
            }
            if let Ok(mut registered) = self.registered.lock() {
                registered.retain(|(user, _)| user != &session.account.id);
            }
        }
        let device = self.prepare_device_impl().await?;
        // Unsent jobs were deleted with the identity.
        let _ = self.outbox_impl().await;
        Ok(device)
    }

    /// Permanently deletes the account on the server. Only after the server
    /// confirms, Rust wipes everything this install holds for the account:
    /// encryption identity and keys, queued whisps, opened plaintext, and the
    /// session; then publishes `SignedOut`. On failure nothing local changes.
    /// Unregister the push token natively before calling (the server drops
    /// it with the account anyway).
    pub async fn delete_account(&self) -> Result<(), CoreError> {
        let session = self.active_session().await?;
        let result = self
            .api
            .mutate::<Value>(&session.cookie, "auth.deleteAccount", json!(null))
            .await;
        self.authorized(&session, result).await?;
        self.wipe_account(&session).await
    }
}

impl WhispCore {
    /// Targeted recovery for one conversation whose local encrypted state was
    /// lost or corrupted. Retires only that conversation on the server (so the
    /// next send establishes a fresh session) and deletes only its local state
    /// file, preserving the device identity, unrelated conversations, and all
    /// queued sends.
    pub async fn recover_conversation(&self, conversation_id: String) -> Result<bool, CoreError> {
        if uuid::Uuid::parse_str(&conversation_id).is_err() {
            return Err(CoreError::input(
                "conversation_id",
                "must be a valid conversation UUID",
            ));
        }
        let session = self.active_session().await?;
        let device = self
            .device(&session, crate::device::DeviceAccess::Existing)
            .await?;
        let config = self.mls_config(&session, &device);
        let lease = crate::device::lease(&device.root).await?;
        let checked = device.clone();
        let result = blocking(move || {
            let _lease = lease;
            checked.check_manifest()?;
            whisp_mls::recover_native_conversation_locked(&_lease, &config, &conversation_id)
                .map_err(CoreError::from)
        })
        .await;
        self.authorized(&session, result).await
    }

    /// This install's device ID for the session's account, without creating it.
    async fn local_device_id(&self, session: &ActiveSession) -> Result<Option<String>, CoreError> {
        let root = AccountPaths::new(&self.config.app_data_dir, &session.account.id).root;
        blocking(move || manifest_device_id(&root)).await
    }

    /// Deletes all local state of `session`'s account and its stored session.
    /// Another account signed in meanwhile keeps its session.
    async fn wipe_account(&self, session: &ActiveSession) -> Result<(), CoreError> {
        let _maintenance = self.maintenance.lock().await;
        let paths = AccountPaths::new(&self.config.app_data_dir, &session.account.id);
        let lease = crate::device::lease(&paths.root).await?;
        let store = Arc::clone(&self.secure_store);
        let receipts = self.config.transfer_receipt_dir();
        blocking(move || {
            if let Some(device_id) = manifest_device_id(&paths.root).ok().flatten() {
                remove_receipts(&receipts, &device_id)?;
            }
            remove_dir(&paths.root)?;
            store.delete(paths.storage_key_name.clone())?;
            drop(lease);
            // The lease's lock file lives next to `mls`; nothing holds it now.
            remove_dir(&paths.directory)
        })
        .await?;
        // The session is gone on the server; delete it if still stored.
        // Deleting publishes `SignedOut` and clears in-memory state and plaintext.
        if !self.expire_session(session).await? {
            // Another account is signed in: only forget the deleted account's
            // per-process registrations.
            if let Ok(mut registered) = self.registered.lock() {
                registered.retain(|(user, _)| user != &session.account.id);
            }
        }
        Ok(())
    }
}

fn remove_dir(path: &Path) -> Result<(), CoreError> {
    match fs::remove_dir_all(path) {
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
            Err(CoreError::storage("local account data removal", error))
        }
        _ => Ok(()),
    }
}

/// Transfer receipts are named `<device id>.<job id>.json`.
fn remove_receipts(directory: &Path, device_id: &str) -> Result<(), CoreError> {
    let entries = match fs::read_dir(directory) {
        Ok(entries) => entries,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(()),
        Err(error) => return Err(CoreError::storage("transfer receipt listing", error)),
    };
    let prefix = format!("{device_id}.");
    for entry in entries {
        let entry = entry.map_err(|e| CoreError::storage("transfer receipt listing", e))?;
        if entry.file_name().to_string_lossy().starts_with(&prefix) {
            match fs::remove_file(entry.path()) {
                Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
                    return Err(CoreError::storage("transfer receipt removal", error));
                }
                _ => (),
            }
        }
    }
    Ok(())
}

#[cfg(test)]
#[path = "account_tests.rs"]
mod tests;
