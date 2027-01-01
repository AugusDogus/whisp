//! This install's MLS device for the signed-in account: per-account identity
//! on disk, storage key in `SecureStore`, server registration, and KeyPackage
//! maintenance. The on-disk layout is the removed Expo app's
//! (`apps/expo/src/utils/mls-device.ts` in git history), which is what lets
//! `migration.rs` move Expo identities verbatim.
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
    DeviceLease, MlsCiphersuite, MlsClient, OpenedState, decode_base64, encode_base64,
    generate_storage_key, new_id, write_private_file, write_private_files,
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
/// CNSA 2.0 (`0x0906`) and hybrid X-Wing (`0x004F`) are published only when
/// `mls.capabilities` lists them; classical keeps the device reachable from
/// conversations with classical-only devices. The server records a device's
/// capabilities from what it publishes and leaves devices without KeyPackages
/// out of suite selection, so the strongest suite goes first: a peer preparing
/// between publications never sees a weaker-only device whose arrival it would
/// record as a downgrade. A failed publication stops the run before weaker
/// suites for the same reason.
const KEY_PACKAGE_SUITES: [MlsCiphersuite; 3] = [
    MlsCiphersuite::Cnsa,
    MlsCiphersuite::PostQuantum,
    MlsCiphersuite::Classical,
];
/// Unpublished private KeyPackages younger than this survive cleanup, so an
/// interrupted maintenance run never deletes keys the server may hand out.
const KEY_PACKAGE_GRACE: Duration = Duration::from_secs(3_600);
/// Renew a suite's last-resort KeyPackage this long before it expires, so an
/// idle device stays reachable until it reopens (Expo `LAST_RESORT_RENEWAL_MS`).
const LAST_RESORT_RENEWAL: Duration = Duration::from_secs(7 * 86_400);

/// Where one account's encryption state lives.
pub(crate) struct AccountPaths {
    /// `app_data_dir/accounts/<base64url(user id)>`, which holds everything below.
    pub directory: PathBuf,
    /// `app_data_dir/accounts/<base64url(user id)>/mls` (lock file next to it).
    pub root: PathBuf,
    /// `SecureStore` key of the age identity sealing this account's MLS state.
    pub storage_key_name: String,
    /// `app_data_dir/accounts/<base64url(user id)>/receipts`: pending view
    /// receipts (`receipts.rs`).
    pub receipts: PathBuf,
    /// `app_data_dir/accounts/<base64url(user id)>/sent-kinds.json`: media
    /// kinds of sent whisps (`sent_kinds.rs`).
    pub sent_kinds: PathBuf,
}

impl AccountPaths {
    pub(crate) fn new(app_data_dir: &Path, user_id: &str) -> Self {
        let account = encode_base64(user_id.as_bytes().to_vec())
            .replace('/', "_")
            .replace('+', "-")
            .replace('=', "");
        let directory = app_data_dir.join("accounts").join(&account);
        Self {
            root: directory.join("mls"),
            receipts: directory.join("receipts"),
            sent_kinds: directory.join("sent-kinds.json"),
            storage_key_name: format!("whisp.core.mls.v1.{account}"),
            directory,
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

    /// Check while holding this root's device lease, before using device-specific keys.
    pub(crate) fn check_manifest(&self) -> Result<(), CoreError> {
        if manifest_device_id(&self.root)?.as_deref() != Some(&self.device_id) {
            return Err(CoreError::AccountChanged {
                operation: "device key access".into(),
            });
        }
        Ok(())
    }

    fn restore_identity(&self) -> Result<MlsClient, CoreError> {
        Ok(self.open_identity()?.restore()?)
    }

    /// The decrypted identity, for restoring several clients in one operation.
    fn open_identity(&self) -> Result<OpenedState, CoreError> {
        let text = fs::read_to_string(self.root.join("identity.age"))
            .map_err(|e| CoreError::storage("encryption identity read", e))?;
        Ok(OpenedState::open(&decode_base64(text)?, &self.storage_key)?)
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
#[serde(rename_all = "camelCase")]
struct PackageUpload {
    id: String,
    data: String,
    /// MLS codepoint of the suite `data` encodes; the server checks it.
    ciphersuite: u16,
    /// A reusable key, claimed once this suite's one-time keys run out.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    last_resort: bool,
}

/// The server's current last-resort KeyPackage of one suite (`mls.lastResortKey`).
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LastResortKey {
    /// Unix milliseconds (superjson `Date`).
    expires_at: i64,
}

/// `mls.capabilities`: MLS codepoints the server stores KeyPackages for.
#[derive(Deserialize)]
struct ServerCapabilities {
    ciphersuites: Vec<u16>,
    #[serde(default, rename = "receiptSync")]
    receipt_sync: bool,
}

/// What one suite needs: its unclaimed one-time KeyPackage count, and whether
/// its last-resort key is missing or about to expire.
#[derive(Clone, Copy)]
struct SuiteInventory {
    suite: MlsCiphersuite,
    available: usize,
    renew_last_resort: bool,
}

impl SuiteInventory {
    /// `None` when the server predates last-resort keys.
    fn new(
        suite: MlsCiphersuite,
        available: usize,
        last_resort: Option<Option<LastResortKey>>,
        now: SystemTime,
    ) -> Self {
        let renew_by = crate::session::unix_ms(now + LAST_RESORT_RENEWAL);
        let renew_last_resort = match last_resort {
            None => false,
            Some(None) => true,
            Some(Some(key)) => u64::try_from(key.expires_at).unwrap_or(0) < renew_by,
        };
        Self {
            suite,
            available,
            renew_last_resort,
        }
    }

    /// One-time KeyPackages to generate. One publish takes at most
    /// `KEY_PACKAGE_TARGET` keys, including the last-resort key.
    fn one_time_wanted(self) -> usize {
        if self.available >= KEY_PACKAGE_LOW_WATER {
            0
        } else {
            KEY_PACKAGE_TARGET - self.available - usize::from(self.renew_last_resort)
        }
    }
}

/// Deletes stale private KeyPackages and generates, for each suite, one-time
/// KeyPackages when its server inventory is low and a last-resort KeyPackage
/// when its current one is missing or about to expire (one per suite, so a
/// post-quantum conversation always finds a post-quantum key). Returns one
/// non-empty batch per suite, in `suites` order, the last-resort key last.
/// Private halves are durable before anything is published. The caller holds
/// the device lease.
fn maintain_packages(
    device: &Device,
    retained: &HashSet<String>,
    suites: &[SuiteInventory],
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
    // Decrypt the identity once: each KeyPackage gets a fresh client restored
    // from it, so every private file holds the identity plus only its own key,
    // as before. Files are flushed one by one and their directory once.
    let identity = device.open_identity()?;
    let mut files = Vec::new();
    let batches = suites
        .iter()
        .map(|inventory| {
            let one_time = inventory.one_time_wanted();
            (0..one_time + usize::from(inventory.renew_last_resort))
                .map(|index| {
                    let last_resort = index == one_time;
                    let participant = identity.restore()?;
                    let id = new_id();
                    let data = encode_base64(if last_resort {
                        participant.last_resort_key_package_for(inventory.suite)?
                    } else {
                        participant.key_package_for(inventory.suite)?
                    });
                    files.push((
                        packages
                            .join(format!("{id}.age"))
                            .to_string_lossy()
                            .into_owned(),
                        encode_base64(participant.export_state(device.storage_key.clone())?),
                    ));
                    Ok(PackageUpload {
                        id,
                        data,
                        ciphersuite: inventory.suite.codepoint(),
                        last_resort,
                    })
                })
                .collect::<Result<Vec<_>, CoreError>>()
        })
        .filter(|batch| batch.as_ref().map_or(true, |batch| !batch.is_empty()))
        .collect::<Result<Vec<_>, CoreError>>()?;
    // Private halves are durable before anything is published.
    write_private_files(files)?;
    Ok(batches)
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
        let config = self.config.clone();
        blocking(move || {
            let device = match access {
                DeviceAccess::CreateIfMissing => {
                    crate::migration::ensure_not_awaiting_import(&config, &paths.root, &user_id)
                }
                DeviceAccess::Existing => Ok(()),
            }
            .and_then(|()| open_locked(&paths, &*store, &user_id, access));
            drop(lease);
            device
        })
        .await
    }

    /// `{deviceId}` of this install's device, for lists that leave out whisps
    /// it cannot open yet (`messages.inbox`, `groups.list`, `groups.inbox`,
    /// `friends.list`). Reads only the manifest. `None` before the device
    /// exists: those lists then include every unread whisp, as for older
    /// clients. So do they when the manifest cannot be read, and the next poll
    /// loads them again.
    pub(crate) async fn device_input(&self, session: &ActiveSession) -> Option<Value> {
        let root = AccountPaths::new(&self.config.app_data_dir, &session.account.id).root;
        blocking(move || manifest_device_id(&root))
            .await
            .unwrap_or_else(|_| {
                self.lists_updated();
                None
            })
            .map(|device_id| json!({ "deviceId": device_id }))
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
        let guard = lease(&device.root).await?;
        let (signature_key, pq_signature_key, receipt_key) = blocking(move || {
            let _guard = guard;
            opened.check_manifest()?;
            let identity = opened.restore_identity()?;
            if identity.ensure_pq_signer()? {
                write_private_file(
                    opened
                        .root
                        .join("identity.age")
                        .to_string_lossy()
                        .into_owned(),
                    encode_base64(identity.export_state(opened.storage_key.clone())?),
                )?;
            }
            let receipt_key = whisp_mls::history::register(
                &opened.root_string(),
                &opened.storage_key,
                &opened.user_id,
                &opened.device_id,
                &identity,
            )?;
            let pq_signature_key = identity.pq_signature_key()?.map(encode_base64);
            Ok((
                encode_base64(identity.signature_key()?),
                pq_signature_key,
                receipt_key,
            ))
        })
        .await?;
        let name = device_label(&self.config.device_name);
        let mut payload = json!({
            "deviceId": device.device_id,
            "signatureKey": signature_key,
            "receiptKey": receipt_key,
            "name": name,
        });
        if let Some(pq_key) = pq_signature_key {
            payload["pqSignatureKey"] = json!(pq_key);
        }
        let result = self
            .api
            .mutate::<Value>(&session.cookie, "mls.register", payload)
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
        // Slide the 400-day Better Auth session cookie forward once it is 30+
        // days old so active users are never signed out on day 400. Best-effort
        // when offline; a revoked session still clears itself via `authorized`.
        if let Ok(stored) = self.active_stored().await
            && stored.needs_refresh(SystemTime::now())
        {
            let _ = self.current_account_impl().await;
        }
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
        let last_resort = |suite: MlsCiphersuite| {
            self.api.query::<Option<LastResortKey>>(
                &session.cookie,
                "mls.lastResortKey",
                Some(json!({"deviceId": device.device_id, "ciphersuite": suite.codepoint()})),
            )
        };
        let [cnsa, post_quantum, classical] = KEY_PACKAGE_SUITES;
        let (
            capabilities,
            retained,
            classical_ids,
            post_quantum_ids,
            cnsa_ids,
            classical_key,
            post_quantum_key,
            cnsa_key,
        ) = tokio::join!(
            self.api
                .query::<ServerCapabilities>(&session.cookie, "mls.capabilities", None),
            self.api.query::<Vec<String>>(
                &session.cookie,
                "mls.retainedKeys",
                Some(json!({"deviceId": device.device_id})),
            ),
            inventory(classical),
            inventory(post_quantum),
            inventory(cnsa),
            last_resort(classical),
            last_resort(post_quantum),
            last_resort(cnsa),
        );
        let receipt_sync = capabilities.as_ref().is_ok_and(|v| v.receipt_sync);
        let supported_suites = self.server_ciphersuites(&session, capabilities).await?;
        let cnsa_supported = supported_suites.contains(&cnsa.codepoint());
        let post_quantum_supported = supported_suites.contains(&post_quantum.codepoint());
        let retained: HashSet<String> = self
            .authorized(&session, retained)
            .await?
            .into_iter()
            .collect();
        let now = SystemTime::now();
        let mut suites = Vec::with_capacity(KEY_PACKAGE_SUITES.len());
        // A server without support for a suite ignores or rejects it, so only
        // suites advertised by `mls.capabilities` are topped up.
        if cnsa_supported {
            suites.push(SuiteInventory::new(
                cnsa,
                self.authorized(&session, cnsa_ids).await?.len(),
                self.last_resort_key(&session, cnsa_key).await?,
                now,
            ));
        }
        if post_quantum_supported {
            suites.push(SuiteInventory::new(
                post_quantum,
                self.authorized(&session, post_quantum_ids).await?.len(),
                self.last_resort_key(&session, post_quantum_key).await?,
                now,
            ));
        }
        suites.push(SuiteInventory::new(
            classical,
            self.authorized(&session, classical_ids).await?.len(),
            self.last_resort_key(&session, classical_key).await?,
            now,
        ));
        let lease = lease(&device.root).await?;
        let locked = device.clone();
        let batches = blocking(move || {
            let batches = maintain_packages(&locked, &retained, &suites, now);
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
        if receipt_sync {
            self.sync_receipt_copies(&session, &device).await?;
        }
        Ok(DeviceInfo {
            device_id: device.device_id,
        })
    }

    /// `reshare_sent_keys`: under the device lease, like sends.
    pub(crate) async fn reshare_sent_keys_impl(&self) -> Result<u32, CoreError> {
        let session = self.active_session().await?;
        let device = self.device(&session, DeviceAccess::Existing).await?;
        let config = self.mls_config(&session, &device);
        let lease = lease(&device.root).await?;
        let result = blocking(move || {
            let _lease = lease;
            whisp_mls::reshare_held_whisps_locked(&_lease, &config).map_err(CoreError::from)
        })
        .await;
        self.authorized(&session, result).await
    }

    /// Suites the server stores KeyPackages for (`mls.capabilities`). A server
    /// without the procedure (404) predates post-quantum support: classical.
    async fn server_ciphersuites(
        &self,
        session: &ActiveSession,
        result: Result<ServerCapabilities, CoreError>,
    ) -> Result<Vec<u16>, CoreError> {
        match self.authorized(session, result).await {
            Ok(capabilities) => Ok(capabilities.ciphersuites),
            Err(CoreError::Server { status: 404, .. }) => {
                Ok(vec![MlsCiphersuite::Classical.codepoint()])
            }
            Err(error) => Err(error),
        }
    }

    /// `None` when the server predates last-resort keys (no such procedure),
    /// so the device keeps publishing one-time keys only, like before.
    async fn last_resort_key(
        &self,
        session: &ActiveSession,
        result: Result<Option<LastResortKey>, CoreError>,
    ) -> Result<Option<Option<LastResortKey>>, CoreError> {
        match self.authorized(session, result).await {
            Ok(key) => Ok(Some(key)),
            Err(CoreError::Server { status: 404, .. }) => Ok(None),
            Err(error) => Err(error),
        }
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
