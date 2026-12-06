//! This install's MLS device for the signed-in account, ported from
//! `apps/expo/src/utils/mls-device.ts`: per-account identity on disk, storage
//! key in `SecureStore`, server registration, and KeyPackage maintenance.
use crate::{
    CoreError, DeviceInfo, SecureStore, WhispCore, client::blocking, session::ActiveSession,
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::HashSet,
    fs,
    path::{Path, PathBuf},
    sync::Arc,
    time::{Duration, SystemTime},
};
use whisp_mls::{
    DeviceLease, MlsCiphersuite, MlsClient, decode_base64, encode_base64, generate_storage_key,
    new_id, write_private_file,
};

/// The `uploadthing` package version the server runs (bun.lock); sent as
/// `x-uploadthing-version` with upload authorization and the upload itself.
pub(crate) const UPLOADTHING_VERSION: &str = "7.7.4";
/// Publish KeyPackages of a suite when fewer than this many are unclaimed on
/// the server.
const KEY_PACKAGE_LOW_WATER: usize = 16;
/// Top up each suite to this many unclaimed KeyPackages (`mls.publish` takes at
/// most 32 per call).
const KEY_PACKAGE_TARGET: usize = 32;
/// Suites this device publishes KeyPackages for, in publication order.
/// Classical keeps the device reachable from conversations with classical-only
/// devices; post-quantum lets the server select hybrid PQ conversations
/// (docs/native/pq-mls.md). Classical goes first so a failed PQ publication
/// never leaves the device unreachable.
const KEY_PACKAGE_SUITES: [MlsCiphersuite; 2] =
    [MlsCiphersuite::Classical, MlsCiphersuite::PostQuantum];
/// Unpublished private KeyPackages younger than this survive cleanup, so an
/// interrupted maintenance run never deletes keys the server may hand out.
const KEY_PACKAGE_GRACE: Duration = Duration::from_secs(3_600);

/// Where one account's encryption state lives.
pub(crate) struct AccountPaths {
    /// `app_data_dir/accounts/<base64url(user id)>/mls` (lock file next to it).
    pub root: PathBuf,
    /// `SecureStore` key of the age identity sealing this account's MLS state.
    pub storage_key_name: String,
}

impl AccountPaths {
    pub(crate) fn new(app_data_dir: &Path, user_id: &str) -> Self {
        let account = encode_base64(user_id.as_bytes().to_vec())
            .replace('/', "_")
            .replace('+', "-")
            .replace('=', "");
        Self {
            root: app_data_dir.join("accounts").join(&account).join("mls"),
            storage_key_name: format!("whisp.core.mls.v1.{account}"),
        }
    }
}

/// An opened device. `storage_key` decrypts private MLS state; never log it.
#[derive(Clone)]
pub(crate) struct Device {
    pub user_id: String,
    pub device_id: String,
    pub root: PathBuf,
    pub storage_key: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Manifest {
    device_id: String,
}

/// Whether opening may create a missing identity.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum DeviceAccess {
    /// Foreground: create the identity on first use.
    CreateIfMissing,
    /// Background workers: a missing identity means there is nothing to resume.
    Existing,
}

impl Device {
    pub(crate) fn root_string(&self) -> String {
        self.root.to_string_lossy().into_owned()
    }

    /// The `whisp_mls` send/conversation config for this device and session.
    pub(crate) fn mls_config(&self, cookie: &str, base_url: &str, allow_cleartext: bool) -> String {
        json!({
            "root": self.root_string(),
            "userId": self.user_id,
            "deviceId": self.device_id,
            "storageKey": self.storage_key,
            "cookie": cookie,
            "baseUrl": base_url,
            "uploadthingVersion": UPLOADTHING_VERSION,
            "allowInsecureHttp": allow_cleartext,
        })
        .to_string()
    }

    fn restore_identity(&self) -> Result<MlsClient, CoreError> {
        let text = fs::read_to_string(self.root.join("identity.age"))
            .map_err(|e| CoreError::storage("encryption identity read", e))?;
        Ok(MlsClient::restore_state(
            decode_base64(text)?,
            self.storage_key.clone(),
        )?)
    }
}

/// Reads `device.json`; `None` when this account has no identity yet.
pub(crate) fn manifest_device_id(root: &Path) -> Result<Option<String>, CoreError> {
    let text = match fs::read_to_string(root.join("device.json")) {
        Ok(text) => text,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(error) => return Err(CoreError::storage("device manifest read", error)),
    };
    let manifest: Manifest = serde_json::from_str(&text)
        .ok()
        .filter(|m: &Manifest| uuid::Uuid::parse_str(&m.device_id).is_ok())
        .ok_or_else(|| CoreError::storage("device manifest decoding", "device.json is invalid"))?;
    Ok(Some(manifest.device_id))
}

/// Opens (or creates) the identity. The caller holds the device lease.
fn open_locked(
    paths: &AccountPaths,
    store: &dyn SecureStore,
    user_id: &str,
    access: DeviceAccess,
) -> Result<Device, CoreError> {
    let existing = manifest_device_id(&paths.root)?;
    if existing.is_none() && access == DeviceAccess::Existing {
        return Err(CoreError::NotFound {
            what: "This device's encryption identity".into(),
        });
    }
    let stored_key = store
        .get(paths.storage_key_name.clone())?
        .map(String::from_utf8)
        .transpose()
        .map_err(|_| CoreError::storage("encryption key read", "the stored key is not text"))?;
    let storage_key = match (stored_key, &existing) {
        (Some(key), _) => key,
        (None, Some(_)) => {
            return Err(CoreError::Storage {
                operation: "encryption key read".into(),
                reason: "this device's encryption key is missing, so existing whisps cannot be opened here. Reset encryption on this device to receive new whisps".into(),
            });
        }
        (None, None) => {
            let key = generate_storage_key();
            store.set(paths.storage_key_name.clone(), key.clone().into_bytes())?;
            key
        }
    };
    let device_id = match existing {
        Some(id) => id,
        None => {
            let id = new_id();
            let client = MlsClient::new(id.clone())?;
            // Identity first: a manifest must never point at a missing identity.
            write_private_file(
                paths
                    .root
                    .join("identity.age")
                    .to_string_lossy()
                    .into_owned(),
                encode_base64(client.export_state(storage_key.clone())?),
            )?;
            let manifest = serde_json::to_string(&Manifest {
                device_id: id.clone(),
            })
            .map_err(|e| CoreError::storage("device manifest encoding", e))?;
            write_private_file(
                paths
                    .root
                    .join("device.json")
                    .to_string_lossy()
                    .into_owned(),
                manifest,
            )?;
            id
        }
    };
    Ok(Device {
        user_id: user_id.to_owned(),
        device_id,
        root: paths.root.clone(),
        storage_key,
    })
}

/// A KeyPackage ready to publish (`mls.publish` input item).
#[derive(Serialize)]
struct PackageUpload {
    id: String,
    data: String,
    /// MLS codepoint of the suite `data` encodes; the server checks it.
    ciphersuite: u16,
}

/// Deletes stale private KeyPackages and generates new ones for each suite
/// whose server inventory (`available`, unclaimed count per suite) is low.
/// Returns one non-empty batch per suite, in `available` order. Private halves
/// are durable before anything is published. The caller holds the device lease.
fn maintain_packages(
    device: &Device,
    retained: &HashSet<String>,
    available: &[(MlsCiphersuite, usize)],
    now: SystemTime,
) -> Result<Vec<Vec<PackageUpload>>, CoreError> {
    let packages = device.root.join("packages");
    let cutoff = now
        .checked_sub(KEY_PACKAGE_GRACE)
        .unwrap_or(SystemTime::UNIX_EPOCH);
    for entry in
        fs::read_dir(&packages).map_err(|e| CoreError::storage("key package listing", e))?
    {
        let entry = entry.map_err(|e| CoreError::storage("key package listing", e))?;
        let name = entry.file_name().to_string_lossy().into_owned();
        let id = name.strip_suffix(".age").unwrap_or(&name);
        let modified = entry
            .metadata()
            .and_then(|m| m.modified())
            .map_err(|e| CoreError::storage("key package metadata", e))?;
        if !retained.contains(id) && modified < cutoff {
            match fs::remove_file(entry.path()) {
                Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
                    return Err(CoreError::storage("key package cleanup", error));
                }
                _ => (),
            }
        }
    }
    available
        .iter()
        .filter(|(_, count)| *count < KEY_PACKAGE_LOW_WATER)
        .map(|&(suite, count)| {
            (count..KEY_PACKAGE_TARGET)
                .map(|_| {
                    let participant = device.restore_identity()?;
                    let id = new_id();
                    let data = encode_base64(participant.key_package_for(suite)?);
                    write_private_file(
                        packages
                            .join(format!("{id}.age"))
                            .to_string_lossy()
                            .into_owned(),
                        encode_base64(participant.export_state(device.storage_key.clone())?),
                    )?;
                    Ok(PackageUpload {
                        id,
                        data,
                        ciphersuite: suite.codepoint(),
                    })
                })
                .collect()
        })
        .collect()
}

pub(crate) async fn lease(root: &Path) -> Result<Arc<DeviceLease>, CoreError> {
    Ok(whisp_mls::acquire_device_lease(root.to_string_lossy().into_owned()).await?)
}

impl WhispCore {
    /// Opens this account's device under the cross-process device lease.
    pub(crate) async fn device(
        &self,
        session: &ActiveSession,
        access: DeviceAccess,
    ) -> Result<Device, CoreError> {
        let paths = AccountPaths::new(&self.config.app_data_dir, &session.account.id);
        let root = paths.root.clone();
        let exists = blocking(move || {
            if access == DeviceAccess::CreateIfMissing {
                for directory in ["packages", "conversations"] {
                    fs::create_dir_all(root.join(directory))
                        .map_err(|e| CoreError::storage("encryption directory creation", e))?;
                }
            }
            Ok(root.is_dir())
        })
        .await?;
        if !exists {
            return Err(CoreError::NotFound {
                what: "This device's encryption identity".into(),
            });
        }
        let lease = lease(&paths.root).await?;
        let store = Arc::clone(&self.secure_store);
        let user_id = session.account.id.clone();
        blocking(move || {
            let device = open_locked(&paths, &*store, &user_id, access);
            drop(lease);
            device
        })
        .await
    }

    /// Fails with `AccountChanged` unless `device` still belongs to the signed-in
    /// account and its identity was not reset (media work runs without the lease).
    pub(crate) async fn ensure_device_current(
        &self,
        device: &Device,
        operation: &str,
    ) -> Result<(), CoreError> {
        self.ensure_account(&device.user_id, operation).await?;
        let root = device.root.clone();
        let current = blocking(move || manifest_device_id(&root)).await?;
        if current.as_deref() != Some(device.device_id.as_str()) {
            return Err(CoreError::AccountChanged {
                operation: operation.into(),
            });
        }
        Ok(())
    }

    /// Registers the device once per process and account (`registerDevice`).
    pub(crate) async fn register_device(
        &self,
        session: &ActiveSession,
        device: &Device,
    ) -> Result<(), CoreError> {
        let key = (device.user_id.clone(), device.device_id.clone());
        if self
            .registered
            .lock()
            .map_err(|_| registry())?
            .contains(&key)
        {
            return Ok(());
        }
        let opened = device.clone();
        let signature_key =
            blocking(move || Ok(encode_base64(opened.restore_identity()?.signature_key()?)))
                .await?;
        let name = device_label(&self.config.device_name);
        let result = self
            .api
            .mutate::<Value>(
                &session.cookie,
                "mls.register",
                json!({"deviceId": device.device_id, "signatureKey": signature_key, "name": name}),
            )
            .await;
        self.authorized(session, result).await?;
        self.registered.lock().map_err(|_| registry())?.insert(key);
        Ok(())
    }

    /// `prepareEncryptionDevice`: open/create, register, replenish KeyPackages.
    pub(crate) async fn prepare_device_impl(&self) -> Result<DeviceInfo, CoreError> {
        // Serialize maintenance runs; a concurrent caller waits and then finds
        // the inventory already topped up.
        let _maintenance = self.maintenance.lock().await;
        let session = self.active_session().await?;
        let device = self.device(&session, DeviceAccess::CreateIfMissing).await?;
        self.register_device(&session, &device).await?;
        let inventory = |suite: MlsCiphersuite| {
            self.api.query::<Vec<String>>(
                &session.cookie,
                "mls.inventory",
                Some(json!({"deviceId": device.device_id, "ciphersuite": suite.codepoint()})),
            )
        };
        let [classical, post_quantum] = KEY_PACKAGE_SUITES;
        let (retained, classical_ids, post_quantum_ids) = tokio::join!(
            self.api.query::<Vec<String>>(
                &session.cookie,
                "mls.retainedKeys",
                Some(json!({"deviceId": device.device_id})),
            ),
            inventory(classical),
            inventory(post_quantum),
        );
        let retained: HashSet<String> = self
            .authorized(&session, retained)
            .await?
            .into_iter()
            .collect();
        let available = [
            (
                classical,
                self.authorized(&session, classical_ids).await?.len(),
            ),
            (
                post_quantum,
                self.authorized(&session, post_quantum_ids).await?.len(),
            ),
        ];
        let lease = lease(&device.root).await?;
        let locked = device.clone();
        let batches = blocking(move || {
            let batches = maintain_packages(&locked, &retained, &available, SystemTime::now());
            drop(lease);
            batches
        })
        .await?;
        for packages in batches {
            self.ensure_device_current(&device, "encryption key publication")
                .await?;
            let result = self
                .api
                .mutate::<Value>(
                    &session.cookie,
                    "mls.publish",
                    json!({"deviceId": device.device_id, "packages": packages}),
                )
                .await;
            self.authorized(&session, result).await?;
        }
        Ok(DeviceInfo {
            device_id: device.device_id,
        })
    }
}

/// The server accepts at most 100 UTF-16 code units (zod `.max(100)`).
fn device_label(name: &str) -> String {
    let mut units = 0;
    name.chars()
        .take_while(|c| {
            units += c.len_utf16();
            units <= 100
        })
        .collect::<String>()
        .trim_end()
        .to_owned()
}

fn registry() -> CoreError {
    CoreError::storage(
        "device registration",
        "the registration registry is poisoned",
    )
}

#[cfg(test)]
#[path = "device_tests.rs"]
mod tests;
